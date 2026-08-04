package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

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
 * Uniform grid over canvas space: maps a viewport rect to the nodes that might
 * intersect it in time proportional to the *visible* count rather than the total
 * count.
 *
 * A grid was chosen over an R-tree deliberately. Nodes on a canvas are usually
 * scattered at broadly similar scales, which is the case a uniform grid handles
 * well, and a grid stays correct under mutation with far less code — an R-tree's
 * rebalancing is where spatial-index bugs live. If profiling later shows
 * pathological distributions, [query] is the seam an R-tree would slot into.
 *
 * ## Layout
 *
 * The grid is stored in compressed-sparse-row form over flat `IntArray`s
 * ([cellOffsets] plus [cellItems]) rather than a `HashMap<Long, List<Int>>`. That
 * matters because culling runs on every frame of every pan: a map keyed by packed
 * cell coordinates boxes a `Long` on every lookup, so a query touching 40 cells
 * allocated 40 objects per frame. CSR queries allocate nothing and walk
 * contiguous memory.
 *
 * Two escape hatches keep worst cases bounded:
 * - A node spanning more than [MaxCellsPerItem] cells goes in an "oversized" list
 *   that every query checks, instead of being written into thousands of cells.
 * - Cell size adapts so the grid never exceeds [MaxCells] cells, however far apart
 *   the content is spread. Sparse-but-huge scenes get coarser cells rather than
 *   gigabytes of grid.
 */
internal class SpatialIndex {

    /** Flat [left, top, right, bottom] per item, so queries never re-invoke user lambdas. */
    private var boundsData = FloatArray(0)
    private var itemCount = 0

    private var cellSize = 1f
    private var gridWidth = 0
    private var gridHeight = 0
    /** Cell coordinate of the grid's left/top edge, so cell indices start at zero. */
    private var originCellX = 0
    private var originCellY = 0

    /** CSR: item indices for cell `c` live in `cellItems[cellOffsets[c] until cellOffsets[c + 1]]`. */
    private var cellOffsets = IntArray(1)
    private var cellItems = IntArray(0)

    private val oversized = IndexBuffer()

    /**
     * Per-item stamp of the query that last visited it, so a node spanning several
     * cells is tested — and emitted — once. Cheaper than a hash set, and
     * allocation-free.
     */
    private var stamps = IntArray(0)
    private var generation = 0

    fun rebuild(itemCount: Int, boundsOf: (Int) -> Rect) {
        this.itemCount = itemCount
        oversized.clear()
        generation = 0

        if (boundsData.size < itemCount * 4) boundsData = FloatArray(itemCount * 4)
        if (stamps.size < itemCount) {
            stamps = IntArray(itemCount)
        } else {
            stamps.fill(0, 0, itemCount)
        }

        if (itemCount == 0) {
            gridWidth = 0
            gridHeight = 0
            cellOffsets = IntArray(1)
            return
        }

        var minLeft = Float.MAX_VALUE
        var minTop = Float.MAX_VALUE
        var maxRight = -Float.MAX_VALUE
        var maxBottom = -Float.MAX_VALUE
        var extentSum = 0.0

        for (i in 0 until itemCount) {
            val rect = boundsOf(i)
            val base = i * 4
            boundsData[base] = rect.left
            boundsData[base + 1] = rect.top
            boundsData[base + 2] = rect.right
            boundsData[base + 3] = rect.bottom

            if (rect.left < minLeft) minLeft = rect.left
            if (rect.top < minTop) minTop = rect.top
            if (rect.right > maxRight) maxRight = rect.right
            if (rect.bottom > maxBottom) maxBottom = rect.bottom
            extentSum += max(rect.width, rect.height).toDouble()
        }

        // Cells sized around the typical node: small enough that a query touches
        // few nodes it doesn't need, large enough that one node spans few cells.
        val averageExtent = (extentSum / itemCount).toFloat()
        cellSize = max(averageExtent * 2f, MinCellSize)

        val spanX = (maxRight - minLeft).coerceAtLeast(0f)
        val spanY = (maxBottom - minTop).coerceAtLeast(0f)

        // Widen cells until the grid fits in MaxCells. Solving for the scale factor
        // directly avoids iterating, and the +1 guards the boundary cell.
        val projected = (spanX / cellSize + 1.0) * (spanY / cellSize + 1.0)
        if (projected > MaxCells) {
            cellSize *= sqrt(projected / MaxCells).toFloat()
        }

        originCellX = floorDiv(minLeft)
        originCellY = floorDiv(minTop)
        gridWidth = (ceil(spanX / cellSize).toInt() + 1).coerceAtLeast(1)
        gridHeight = (ceil(spanY / cellSize).toInt() + 1).coerceAtLeast(1)

        val cellTotal = gridWidth * gridHeight
        if (cellOffsets.size < cellTotal + 1) cellOffsets = IntArray(cellTotal + 1)
        cellOffsets.fill(0, 0, cellTotal + 1)

        // Pass 1: count insertions per cell (offset by one, so the prefix sum below
        // lands each cell's start in cellOffsets[cell]).
        var insertions = 0
        for (i in 0 until itemCount) {
            val base = i * 4
            val fromX = clampCellX(floorDiv(boundsData[base]))
            val fromY = clampCellY(floorDiv(boundsData[base + 1]))
            val toX = clampCellX(floorDiv(boundsData[base + 2]))
            val toY = clampCellY(floorDiv(boundsData[base + 3]))

            val cells = (toX - fromX + 1).toLong() * (toY - fromY + 1).toLong()
            if (cells > MaxCellsPerItem) {
                oversized.add(i)
                continue
            }
            for (cx in fromX..toX) {
                for (cy in fromY..toY) {
                    cellOffsets[cellIndex(cx, cy) + 1]++
                    insertions++
                }
            }
        }

        for (c in 0 until cellTotal) {
            cellOffsets[c + 1] += cellOffsets[c]
        }

        // Pass 2: place item indices. `cursor` walks each cell's slice as it fills.
        if (cellItems.size < insertions) cellItems = IntArray(insertions)
        val cursor = cellOffsets.copyOf(cellTotal + 1)
        for (i in 0 until itemCount) {
            val base = i * 4
            val fromX = clampCellX(floorDiv(boundsData[base]))
            val fromY = clampCellY(floorDiv(boundsData[base + 1]))
            val toX = clampCellX(floorDiv(boundsData[base + 2]))
            val toY = clampCellY(floorDiv(boundsData[base + 3]))

            val cells = (toX - fromX + 1).toLong() * (toY - fromY + 1).toLong()
            if (cells > MaxCellsPerItem) continue
            for (cx in fromX..toX) {
                for (cy in fromY..toY) {
                    val cell = cellIndex(cx, cy)
                    cellItems[cursor[cell]++] = i
                }
            }
        }
    }

    /**
     * Fills [out] with the indices of nodes intersecting [rect], in ascending index
     * order (which is declaration order, and therefore draw order).
     *
     * Allocates nothing.
     */
    fun query(rect: Rect, out: IndexBuffer) {
        out.clear()
        if (itemCount == 0 || rect.width <= 0f || rect.height <= 0f) return

        generation++

        val fromX = clampCellX(floorDiv(rect.left))
        val fromY = clampCellY(floorDiv(rect.top))
        val toX = clampCellX(floorDiv(rect.right))
        val toY = clampCellY(floorDiv(rect.bottom))

        val cellsCovered = (toX - fromX + 1).toLong() * (toY - fromY + 1).toLong()

        // Walking cells only pays off while there are fewer cells than items;
        // a zoomed-way-out viewport covers the whole grid, where scanning items
        // directly is both simpler and faster.
        if (cellsCovered > MaxQueryCells || cellsCovered > itemCount) {
            for (i in 0 until itemCount) {
                if (intersects(i, rect)) out.add(i)
            }
            return
        }

        for (cx in fromX..toX) {
            for (cy in fromY..toY) {
                val cell = cellIndex(cx, cy)
                var slot = cellOffsets[cell]
                val end = cellOffsets[cell + 1]
                while (slot < end) {
                    val i = cellItems[slot++]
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

    /**
     * The topmost node containing the canvas-space point ([x], [y]), or `-1`.
     *
     * "Topmost" is the highest index, because nodes draw in declaration order — so
     * the last one declared is the one visually on top and therefore the one a
     * pointer should hit.
     */
    fun topmostAt(x: Float, y: Float): Int {
        if (itemCount == 0) return -1
        var best = -1

        if (gridWidth > 0 && gridHeight > 0) {
            val cell = cellIndex(clampCellX(floorDiv(x)), clampCellY(floorDiv(y)))
            var slot = cellOffsets[cell]
            val end = cellOffsets[cell + 1]
            while (slot < end) {
                val i = cellItems[slot++]
                if (i > best && contains(i, x, y)) best = i
            }
        }
        for (n in 0 until oversized.size) {
            val i = oversized[n]
            if (i > best && contains(i, x, y)) best = i
        }
        return best
    }

    private fun contains(index: Int, x: Float, y: Float): Boolean {
        val base = index * 4
        return x >= boundsData[base] && x < boundsData[base + 2] &&
            y >= boundsData[base + 1] && y < boundsData[base + 3]
    }

    /** Cached canvas-space bounds of [index]. Allocates; prefer the accessors below on hot paths. */
    fun boundsOf(index: Int): Rect {
        val base = index * 4
        return Rect(
            boundsData[base],
            boundsData[base + 1],
            boundsData[base + 2],
            boundsData[base + 3],
        )
    }

    fun leftOf(index: Int): Float = boundsData[index * 4]
    fun topOf(index: Int): Float = boundsData[index * 4 + 1]
    fun widthOf(index: Int): Float = boundsData[index * 4 + 2] - boundsData[index * 4]
    fun heightOf(index: Int): Float = boundsData[index * 4 + 3] - boundsData[index * 4 + 1]

    private fun intersects(index: Int, rect: Rect): Boolean {
        val base = index * 4
        return boundsData[base] < rect.right &&
            boundsData[base + 2] > rect.left &&
            boundsData[base + 1] < rect.bottom &&
            boundsData[base + 3] > rect.top
    }

    private fun floorDiv(coordinate: Float): Int = floor(coordinate / cellSize).toInt()

    private fun clampCellX(cell: Int): Int =
        (cell - originCellX).coerceIn(0, (gridWidth - 1).coerceAtLeast(0))

    private fun clampCellY(cell: Int): Int =
        (cell - originCellY).coerceIn(0, (gridHeight - 1).coerceAtLeast(0))

    private fun cellIndex(x: Int, y: Int): Int = y * gridWidth + x

    internal companion object {
        /** Guards against a degenerate cell size when every node is tiny. */
        const val MinCellSize: Float = 1f
        const val MaxCellsPerItem: Long = 64
        const val MaxQueryCells: Long = 4096

        /** Grid memory ceiling: two ints per cell, so ~2MB at this bound. */
        const val MaxCells: Double = 262_144.0
    }
}
