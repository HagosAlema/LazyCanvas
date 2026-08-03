package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TotalNodes = 10_000
private const val GridSide = 100
private const val Pitch = 200f
private const val NodeExtent = 100f

private fun nodeBounds(index: Int): Rect {
    val left = (index % GridSide) * Pitch
    val top = (index / GridSide) * Pitch
    return Rect(left, top, left + NodeExtent, top + NodeExtent)
}

/**
 * The `LazyLayout` spike must cull identically to [LazyCanvas], or the M1
 * frame-timing comparison would be measuring two different behaviours and the
 * decision would be worthless.
 */
@OptIn(ExperimentalLazyCanvasApi::class)
@RunWith(AndroidJUnit4::class)
class LazyLayoutCanvasParityTest {

    @get:Rule
    val rule = createComposeRule()

    private val live = mutableSetOf<Int>()

    private fun setCanvasContent(state: CanvasState) {
        rule.setContent {
            LazyLayoutCanvas(
                modifier = Modifier.size(400.dp, 300.dp),
                state = state,
            ) {
                nodes(
                    items = List(TotalNodes) { it },
                    bounds = ::nodeBounds,
                    key = { it },
                ) { index ->
                    DisposableEffect(index) {
                        live += index
                        onDispose { live -= index }
                    }
                    Box(Modifier.fillMaxSize())
                }
            }
        }
    }

    @Test
    fun `composes exactly the nodes intersecting the viewport`() {
        val state = CanvasState()
        setCanvasContent(state)
        rule.waitForIdle()

        val visible = state.visibleCanvasRect
        val expected = (0 until TotalNodes).filter { nodeBounds(it).overlaps(visible) }.toSet()

        assertEquals(expected, live.toSet())
        assertTrue("expected composition to stay bounded, got ${live.size}", live.size < 100)
    }

    @Test
    fun `panning swaps the composed region`() {
        val state = CanvasState()
        setCanvasContent(state)
        rule.waitForIdle()
        val initial = live.toSet()

        rule.runOnIdle { state.snapTo(Offset(GridSide * Pitch - 400f, GridSide * Pitch - 400f)) }
        rule.waitForIdle()

        val afterPan = live.toSet()
        assertTrue(afterPan.isNotEmpty())
        assertTrue(
            "expected a disjoint set of nodes in the far corner",
            afterPan.intersect(initial).isEmpty(),
        )
    }
}
