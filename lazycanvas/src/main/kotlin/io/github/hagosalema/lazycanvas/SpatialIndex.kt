package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Rect
import kotlin.math.floor
import kotlin.math.max

/**
 * A growable int list. Exists so the per-frame culling path never boxes an
 * `Integer`; `MutableList<Int>` would allocate on every visible node, every
 * frame.
 */
internal class IndexBuffer(initialCapacity: Int = 64) {
    private var data = IntArray(initialCapacity.coerceAtLeast(1))

    var size: Int = 0
        private set

    fun clear() {
        size = 0
    }

    fun add(value: Int) {
        if (size == data.size) {
            data = data.copyOf(size * 2)
        }
        data[size++] = value
    }

    operator fun get(index: Int): Int = data[index]

    /** Restores declaration order, which is also draw order. */
    fun sort() {
        java.util.Arrays.sort(data, 0, size)
    }

    fun toList(): List<Int> = List(size) { data[it] }
}

/**
 * Uniform grid hash over canvas space: maps a viewport rect to the nodes that
 * might intersect it in time proportional to the *visible* count rather than the
 * total count.
 *
 * A grid was chosen over an R-tree deliberately. Nodes on a canvas are usually
 * scattered at broadly similar scales, which is the case a uniform grid handles
 * well, and a grid stays correct under mutation with far less code — an R-tree's
 * rebalancing is where spatial-index bugs live. If profiling later shows
 * pathological distributions (dense clusters plus vast empty space), the query
 * interface here is the seam an R-tree would slot into.
 *
 * Two escape hatches keep worst cases bounded:
 * - A node spanning more than [MaxCellsPerItem] cells goes in an "oversized" list
 *   that every query checks, rather than being written into thousands of cells.
 * - A query covering more than [MaxQueryCells] cells falls back to a linear scan,
 *   which is cheaper than walking a huge, mostly-empty cell range.
 */
internal class SpatialIndex {

    private val cells = HashMap<Long, IndexBuffer>()
    private val oversized = IndexBuffer()

    /** Flat [left, top, right, bottom] per item, so queries never re-invoke user lambdas. */
    private var boundsData = FloatArray(0)
    private var itemCount = 0
    private var cellSize = 1f

    /**
     * Per-item stamp of the query that last visited it, so a node spanning
     * several cells is only tested — and emitted — once. Cheaper than a hash set
     * and allocation-free.
     */
    private var stamps = IntArray(0)
    private var generation = 0

    fun rebuild(itemCount: Int, boundsOf: (Int) -> Rect) {
        this.itemCount = itemCount
        cells.clear()
        oversized.clear()
        generation = 0

        if (boundsData.size < itemCount * 4) {
            boundsData = FloatArray(itemCount * 4)
        }
        if (stamps.size < itemCount) {
            stamps = IntArray(itemCount)
        } else {
            stamps.fill(0, 0, itemCount)
        }
        if (itemCount == 0) return

        var extentSum = 0.0
        for (i in 0 until itemCount) {
            val rect = boundsOf(i)
            val base = i * 4
            boundsData[base] = rect.left
            boundsData[base + 1] = rect.top
            boundsData[base + 2] = rect.right
            boundsData[base + 3] = rect.bottom
            extentSum += max(rect.width, rect.height).toDouble()
        }

        // Cells sized around the typical node: small enough that a query touches
        // few nodes it doesn't need, large enough that one node spans few cells.
        val averageExtent = (extentSum / itemCount).toFloat()
        cellSize = (averageExtent * 2f).coerceAtLeast(MinCellSize)

        for (i in 0 until itemCount) {
            val base = i * 4
            val minCellX = cellOf(boundsData[base])
            val minCellY = cellOf(boundsData[base + 1])
            val maxCellX = cellOf(boundsData[base + 2])
            val maxCellY = cellOf(boundsData[base + 3])

            val spanX = (maxCellX - minCellX + 1).toLong()
            val spanY = (maxCellY - minCellY + 1).toLong()
            if (spanX * spanY > MaxCellsPerItem) {
                oversized.add(i)
                continue
            }
            for (cx in minCellX..maxCellX) {
                for (cy in minCellY..maxCellY) {
                    cells.getOrPut(pack(cx, cy)) { IndexBuffer(8) }.add(i)
                }
            }
        }
    }

    /**
     * Fills [out] with the indices of nodes intersecting [rect], in ascending
     * index order (which is declaration order, and therefore draw order).
     */
    fun query(rect: Rect, out: IndexBuffer) {
        out.clear()
        if (itemCount == 0 || rect.width <= 0f || rect.height <= 0f) return

        generation++

        val minCellX = cellOf(rect.left)
        val minCellY = cellOf(rect.top)
        val maxCellX = cellOf(rect.right)
        val maxCellY = cellOf(rect.bottom)

        val cellsCovered =
            (maxCellX - minCellX + 1).toLong() * (maxCellY - minCellY + 1).toLong()

        if (cellsCovered > MaxQueryCells) {
            for (i in 0 until itemCount) {
                if (intersects(i, rect)) out.add(i)
            }
            return
        }

        for (cx in minCellX..maxCellX) {
            for (cy in minCellY..maxCellY) {
                val bucket = cells[pack(cx, cy)] ?: continue
                for (n in 0 until bucket.size) {
                    val i = bucket[n]
                    if (stamps[i] == generation) continue
                    stamps[i] = generation
                    if (intersects(i, rect)) out.add(i)
                }
            }
        }
        for (n in 0 until oversized.size) {
            val i = oversized[n]
            if (stamps[i] == generation) continue
            stamps[i] = generation
            if (intersects(i, rect)) out.add(i)
        }

        out.sort()
    }

    /** Cached canvas-space bounds of [index]. */
    fun boundsOf(index: Int): Rect {
        val base = index * 4
        return Rect(
            boundsData[base],
            boundsData[base + 1],
            boundsData[base + 2],
            boundsData[base + 3],
        )
    }

    private fun intersects(index: Int, rect: Rect): Boolean {
        val base = index * 4
        return boundsData[base] < rect.right &&
            boundsData[base + 2] > rect.left &&
            boundsData[base + 1] < rect.bottom &&
            boundsData[base + 3] > rect.top
    }

    private fun cellOf(coordinate: Float): Int = floor(coordinate / cellSize).toInt()

    private fun pack(x: Int, y: Int): Long =
        (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)

    internal companion object {
        /** Guards against a degenerate cell size when every node is tiny. */
        const val MinCellSize: Float = 1f
        const val MaxCellsPerItem: Long = 64
        const val MaxQueryCells: Long = 4096
    }
}
