package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grid of `size` x `size` nodes, each 100x100 with 100 units of gap. */
private fun grid(size: Int, step: Float = 200f, extent: Float = 100f): List<Rect> =
    buildList {
        for (row in 0 until size) {
            for (column in 0 until size) {
                val left = column * step
                val top = row * step
                add(Rect(left, top, left + extent, top + extent))
            }
        }
    }

private fun SpatialIndex.queryList(rect: Rect): List<Int> {
    val out = IndexBuffer()
    query(rect, out)
    return out.toList()
}

private fun indexOf(bounds: List<Rect>): SpatialIndex =
    SpatialIndex().apply { rebuild(bounds.size) { bounds[it] } }

class SpatialIndexTest {

    @Test
    fun `query returns only intersecting nodes`() {
        val bounds = listOf(
            Rect(0f, 0f, 100f, 100f),
            Rect(1000f, 1000f, 1100f, 1100f),
            Rect(50f, 50f, 150f, 150f),
        )
        val index = indexOf(bounds)

        assertEquals(listOf(0, 2), index.queryList(Rect(0f, 0f, 200f, 200f)))
        assertEquals(listOf(1), index.queryList(Rect(900f, 900f, 1200f, 1200f)))
    }

    @Test
    fun `query result is in ascending index order so draw order is stable`() {
        val index = indexOf(grid(10))

        val result = index.queryList(Rect(0f, 0f, 2000f, 2000f))

        assertEquals(result.sorted(), result)
    }

    @Test
    fun `a node spanning several cells is reported once`() {
        // 400 units wide against a ~200 unit cell size: spans multiple cells.
        val bounds = listOf(Rect(0f, 0f, 400f, 400f), Rect(0f, 0f, 100f, 100f))
        val index = indexOf(bounds)

        val result = index.queryList(Rect(-50f, -50f, 500f, 500f))

        assertEquals(listOf(0, 1), result)
    }

    @Test
    fun `an oversized node is still found`() {
        // Deliberately spans far more than MaxCellsPerItem cells.
        val bounds = listOf(
            Rect(0f, 0f, 100f, 100f),
            Rect(-100_000f, -100_000f, 100_000f, 100_000f),
        )
        val index = indexOf(bounds)

        assertEquals(listOf(0, 1), index.queryList(Rect(0f, 0f, 50f, 50f)))
        assertEquals(listOf(1), index.queryList(Rect(50_000f, 50_000f, 50_100f, 50_100f)))
    }

    @Test
    fun `a query covering a huge area falls back to a scan and stays correct`() {
        val bounds = grid(20)
        val index = indexOf(bounds)

        // Far exceeds MaxQueryCells, forcing the linear-scan path.
        val result = index.queryList(Rect(-1_000_000f, -1_000_000f, 1_000_000f, 1_000_000f))

        assertEquals(bounds.size, result.size)
        assertEquals(result.sorted(), result)
    }

    @Test
    fun `query away from all content returns nothing`() {
        val index = indexOf(grid(10))

        assertEquals(emptyList<Int>(), index.queryList(Rect(-5000f, -5000f, -4000f, -4000f)))
    }

    @Test
    fun `edge contact does not count as intersection`() {
        val index = indexOf(listOf(Rect(100f, 100f, 200f, 200f)))

        // Rect ends exactly where the node begins.
        assertEquals(emptyList<Int>(), index.queryList(Rect(0f, 0f, 100f, 100f)))
        assertEquals(listOf(0), index.queryList(Rect(0f, 0f, 100.5f, 100.5f)))
    }

    @Test
    fun `empty and degenerate queries return nothing`() {
        val index = indexOf(grid(5))

        assertEquals(emptyList<Int>(), index.queryList(Rect.Zero))
        assertEquals(emptyList<Int>(), index.queryList(Rect(10f, 10f, 10f, 500f)))
    }

    @Test
    fun `empty index answers queries without failing`() {
        val index = indexOf(emptyList())

        assertEquals(emptyList<Int>(), index.queryList(Rect(0f, 0f, 1000f, 1000f)))
    }

    @Test
    fun `rebuild replaces previous content`() {
        val index = SpatialIndex()
        index.rebuild(1) { Rect(0f, 0f, 100f, 100f) }
        assertEquals(listOf(0), index.queryList(Rect(0f, 0f, 50f, 50f)))

        index.rebuild(1) { Rect(5000f, 5000f, 5100f, 5100f) }

        assertEquals(emptyList<Int>(), index.queryList(Rect(0f, 0f, 50f, 50f)))
        assertEquals(listOf(0), index.queryList(Rect(5000f, 5000f, 5050f, 5050f)))
    }

    @Test
    fun `culling at 10k nodes visits a small fraction of them`() {
        // 100 x 100 grid, nodes 100 units wide on a 200 unit pitch.
        val bounds = grid(100)
        assertEquals(10_000, bounds.size)
        val index = indexOf(bounds)

        // A 1000x800 viewport at 1x zoom covers 5 columns and 4 rows.
        val result = index.queryList(Rect(0f, 0f, 1000f, 800f))

        assertEquals(20, result.size)
        assertTrue("expected a tiny fraction of 10k", result.size < 50)
    }

    @Test
    fun `bounds are cached and readable by index`() {
        val index = indexOf(listOf(Rect(1f, 2f, 3f, 4f), Rect(10f, 20f, 30f, 40f)))

        assertEquals(Rect(10f, 20f, 30f, 40f), index.boundsOf(1))
    }

    @Test
    fun `repeated queries do not leak state between generations`() {
        val index = indexOf(grid(10))

        val first = index.queryList(Rect(0f, 0f, 400f, 400f))
        val second = index.queryList(Rect(0f, 0f, 400f, 400f))
        // A different region of the same grid; grid(10) spans 0..1900.
        val third = index.queryList(Rect(1000f, 1000f, 1400f, 1400f))

        assertEquals(first, second)
        assertEquals(4, first.size)
        assertEquals(4, third.size)
    }
}

class IndexBufferTest {

    @Test
    fun `grows past initial capacity`() {
        val buffer = IndexBuffer(initialCapacity = 2)

        repeat(100) { buffer.add(it) }

        assertEquals(100, buffer.size)
        assertEquals(99, buffer[99])
    }

    @Test
    fun `clear resets size without discarding capacity`() {
        val buffer = IndexBuffer()
        repeat(10) { buffer.add(it) }

        buffer.clear()

        assertEquals(0, buffer.size)
        buffer.add(42)
        assertEquals(listOf(42), buffer.toList())
    }

    @Test
    fun `sort orders only the live region`() {
        val buffer = IndexBuffer()
        listOf(5, 3, 9, 1).forEach(buffer::add)

        buffer.sort()

        assertEquals(listOf(1, 3, 5, 9), buffer.toList())
    }
}
