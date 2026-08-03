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
 * Verifies the central claim of M1 — that composition is bounded by the *visible*
 * set, not the declared set — host-side, so it holds CI honest without a device.
 */
@RunWith(AndroidJUnit4::class)
class LazyCanvasCullingTest {

    @get:Rule
    val rule = createComposeRule()

    /** Nodes currently composed, maintained by each node's DisposableEffect. */
    private val live = mutableSetOf<Int>()

    private fun setCanvasContent(state: CanvasState) {
        rule.setContent {
            LazyCanvas(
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
    fun `composes a tiny fraction of 10k declared nodes`() {
        setCanvasContent(CanvasState())

        rule.waitForIdle()

        assertTrue("expected some nodes to be composed", live.isNotEmpty())
        assertTrue(
            "expected far fewer than $TotalNodes compositions, got ${live.size}",
            live.size < 100,
        )
    }

    @Test
    fun `composed nodes are the ones intersecting the viewport`() {
        val state = CanvasState()
        setCanvasContent(state)
        rule.waitForIdle()

        val visible = state.visibleCanvasRect
        val composed = live.toSet()

        // Every composed node must actually overlap the viewport.
        composed.forEach { index ->
            assertTrue(
                "node $index was composed but does not intersect $visible",
                nodeBounds(index).overlaps(visible),
            )
        }
        // And nothing overlapping the viewport may be missing.
        val expected = (0 until TotalNodes).filter { nodeBounds(it).overlaps(visible) }.toSet()
        assertEquals(expected, composed)
    }

    @Test
    fun `panning to a far region composes that region and discards the old one`() {
        val state = CanvasState()
        setCanvasContent(state)
        rule.waitForIdle()
        val initial = live.toSet()

        // Jump to the far corner of the scene, far beyond any retained slots.
        rule.runOnIdle { state.snapTo(Offset(GridSide * Pitch - 400f, GridSide * Pitch - 400f)) }
        rule.waitForIdle()

        val afterPan = live.toSet()
        assertTrue("expected new nodes after panning", afterPan.isNotEmpty())
        assertTrue(
            "expected the far region to be different nodes entirely",
            afterPan.intersect(initial).isEmpty(),
        )
        assertTrue(
            "expected composition to stay bounded after panning, got ${afterPan.size}",
            afterPan.size < 100,
        )
    }

    @Test
    fun `zooming out composes more nodes but still not all of them`() {
        val state = CanvasState(zoomRange = 0.05f..4f)
        setCanvasContent(state)
        rule.waitForIdle()
        val atOneX = live.size

        rule.runOnIdle { state.zoomTo(0.1f) }
        rule.waitForIdle()

        val zoomedOut = live.size
        assertTrue(
            "zooming out should reveal more nodes ($atOneX -> $zoomedOut)",
            zoomedOut > atOneX,
        )
        assertTrue(
            "even zoomed out, composition should not reach $TotalNodes (got $zoomedOut)",
            zoomedOut < TotalNodes,
        )
    }

    @Test
    fun `an empty canvas composes nothing`() {
        rule.setContent {
            LazyCanvas(modifier = Modifier.size(400.dp, 300.dp)) {
                nodes(items = emptyList<Int>(), bounds = { Rect.Zero }) {}
            }
        }

        rule.waitForIdle()

        assertTrue(live.isEmpty())
    }
}
