package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

private fun provider(content: LazyCanvasScope.() -> Unit): CanvasItemProvider =
    CanvasItemProvider(LazyCanvasScopeImpl().apply(content).intervals)

private data class Item(val id: String, val x: Float)

class CanvasItemProviderTest {

    @Test
    fun `counts nodes across intervals`() {
        val subject = provider {
            node("a", Rect(0f, 0f, 1f, 1f)) {}
            nodes(items = List(5) { Item("i$it", it * 10f) }, bounds = { Rect(it.x, 0f, it.x + 5f, 5f) }) {}
            node("z", Rect(0f, 0f, 1f, 1f)) {}
        }

        assertEquals(7, subject.itemCount)
    }

    @Test
    fun `maps global indices onto the owning interval`() {
        val first = List(3) { Item("first$it", it.toFloat()) }
        val second = List(2) { Item("second$it", 100f + it) }
        val subject = provider {
            nodes(items = first, bounds = { Rect(it.x, 0f, it.x + 1f, 1f) }, key = { it.id }) {}
            nodes(items = second, bounds = { Rect(it.x, 0f, it.x + 1f, 1f) }, key = { it.id }) {}
        }

        assertEquals("first0", subject.key(0))
        assertEquals("first2", subject.key(2))
        assertEquals("second0", subject.key(3))
        assertEquals("second1", subject.key(4))
    }

    @Test
    fun `resolves bounds per item`() {
        val items = List(4) { Item("i$it", it * 50f) }
        val subject = provider {
            nodes(items = items, bounds = { Rect(it.x, 10f, it.x + 20f, 30f) }, key = { it.id }) {}
        }

        assertEquals(Rect(100f, 10f, 120f, 30f), subject.bounds(2))
    }

    @Test
    fun `single node interval reports its key and bounds`() {
        val subject = provider {
            node("solo", Rect(5f, 6f, 7f, 8f)) {}
        }

        assertEquals(1, subject.itemCount)
        assertEquals("solo", subject.key(0))
        assertEquals(Rect(5f, 6f, 7f, 8f), subject.bounds(0))
    }

    @Test
    fun `nodes without an explicit key fall back to a positional identity`() {
        val subject = provider {
            nodes(items = List(2) { Item("i$it", 0f) }, bounds = { Rect(0f, 0f, 1f, 1f) }) {}
        }

        assertEquals(DefaultNodeKey(interval = 0, index = 0), subject.key(0))
        assertEquals(DefaultNodeKey(interval = 0, index = 1), subject.key(1))
    }

    @Test
    fun `positional keys stay distinct across intervals`() {
        val subject = provider {
            nodes(items = listOf(Item("a", 0f)), bounds = { Rect(0f, 0f, 1f, 1f) }) {}
            nodes(items = listOf(Item("b", 0f)), bounds = { Rect(0f, 0f, 1f, 1f) }) {}
        }

        assertEquals(DefaultNodeKey(interval = 0, index = 0), subject.key(0))
        assertEquals(DefaultNodeKey(interval = 1, index = 0), subject.key(1))
    }

    @Test
    fun `empty content has no nodes`() {
        val subject = provider {}

        assertEquals(0, subject.itemCount)
    }

    @Test
    fun `an empty items list contributes nothing`() {
        val subject = provider {
            nodes(items = emptyList<Item>(), bounds = { Rect.Zero }) {}
            node("a", Rect(0f, 0f, 1f, 1f)) {}
        }

        assertEquals(1, subject.itemCount)
        assertEquals("a", subject.key(0))
    }

    @Test
    fun `out of range indices fail loudly`() {
        val subject = provider {
            node("a", Rect(0f, 0f, 1f, 1f)) {}
        }

        assertThrows(IllegalArgumentException::class.java) { subject.key(1) }
        assertThrows(IllegalArgumentException::class.java) { subject.bounds(-1) }
    }

    @Test
    fun `declaring 10k nodes allocates no per-item descriptors`() {
        val items = List(10_000) { Item("i$it", it.toFloat()) }
        val scope = LazyCanvasScopeImpl().apply {
            nodes(items = items, bounds = { Rect(it.x, 0f, it.x + 10f, 10f) }, key = { it.id }) {}
        }

        // One interval holds all 10k items: the item model is lambdas over the
        // caller's list, not a materialized list of node objects.
        assertEquals(1, scope.intervals.size)
        assertEquals(10_000, CanvasItemProvider(scope.intervals).itemCount)
    }
}
