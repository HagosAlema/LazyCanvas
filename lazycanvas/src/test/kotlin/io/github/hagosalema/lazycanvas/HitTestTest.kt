package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class HitTestTest {
    private val bounds = listOf(
        Rect(20f, 20f, 100f, 100f),
        Rect(200f, 20f, 280f, 100f),
        Rect(20f, 200f, 100f, 280f),
    )
    private val index = SpatialIndex().apply { rebuild(bounds.size) { bounds[it] } }

    @Test fun `hits the node under the point`() = assertEquals(0, index.topmostAt(60f, 60f))
    @Test fun `misses empty space inside the grid`() = assertEquals(-1, index.topmostAt(150f, 150f))
    @Test fun `misses far outside the grid`() = assertEquals(-1, index.topmostAt(350f, 350f))
    @Test fun `misses far negative`() = assertEquals(-1, index.topmostAt(-9000f, -9000f))
    @Test fun `hits the third node`() = assertEquals(2, index.topmostAt(60f, 240f))

    @Test
    fun `topmost wins when nodes overlap`() {
        val overlapping = listOf(Rect(0f, 0f, 100f, 100f), Rect(50f, 50f, 150f, 150f))
        val overlap = SpatialIndex().apply { rebuild(overlapping.size) { overlapping[it] } }
        assertEquals(1, overlap.topmostAt(75f, 75f))
        assertEquals(0, overlap.topmostAt(25f, 25f))
    }

    @Test
    fun `empty index hit tests safely`() {
        assertEquals(-1, SpatialIndex().apply { rebuild(0) { Rect.Zero } }.topmostAt(0f, 0f))
    }
}
