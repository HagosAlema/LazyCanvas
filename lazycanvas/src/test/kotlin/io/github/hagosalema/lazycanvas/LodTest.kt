package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
 * The level-of-detail tiers: the draw-only tier is the largest performance lever the
 * canvas has, so its central promise — *not composing at all* — is asserted rather
 * than assumed.
 */
@RunWith(AndroidJUnit4::class)
class LodTest {

    @get:Rule
    val rule = createComposeRule()

    private val live = mutableSetOf<Int>()
    private val details = mutableMapOf<Int, NodeDetail>()

    private fun setContent(
        state: CanvasState,
        lod: LodThresholds = LodThresholds(),
        withPlaceholder: Boolean = true,
    ) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(400.dp, 300.dp),
                state = state,
                lod = lod,
            ) {
                nodes(
                    items = List(TotalNodes) { it },
                    bounds = ::nodeBounds,
                    key = { it },
                    placeholder = if (!withPlaceholder) {
                        null
                    } else {
                        { _ ->
                            drawRect(
                                color = Color.Blue,
                                topLeft = Offset(left, top),
                                size = Size(width, height),
                            )
                        }
                    },
                ) { index ->
                    DisposableEffect(index) {
                        live += index
                        onDispose { live -= index }
                    }
                    details[index] = detail
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `below the draw-only threshold nothing is composed`() {
        val state = CanvasState(zoomRange = 0.02f..4f)
        setContent(state, LodThresholds(simplifiedBelow = 0.6f, drawOnlyBelow = 0.25f))
        assertTrue("expected nodes composed at 1x", live.isNotEmpty())

        rule.runOnIdle { state.zoomTo(0.1f) }
        rule.waitForIdle()

        assertEquals(
            "draw-only tier must compose nothing at all",
            emptySet<Int>(),
            live.toSet(),
        )
    }

    @Test
    fun `zooming back in re-composes nodes`() {
        val state = CanvasState(zoomRange = 0.02f..4f)
        setContent(state)

        rule.runOnIdle { state.zoomTo(0.1f) }
        rule.waitForIdle()
        assertTrue(live.isEmpty())

        rule.runOnIdle { state.zoomTo(1f) }
        rule.waitForIdle()

        assertTrue("expected composition to resume above the threshold", live.isNotEmpty())
    }

    @Test
    fun `without a placeholder the draw-only tier is skipped and nodes still compose`() {
        val state = CanvasState(zoomRange = 0.02f..4f)
        setContent(state, withPlaceholder = false)

        rule.runOnIdle { state.zoomTo(0.1f) }
        rule.waitForIdle()

        // Opt-in by design: a node with nothing to draw must not vanish.
        assertTrue(
            "nodes without a placeholder must keep composing when zoomed out",
            live.isNotEmpty(),
        )
    }

    @Test
    fun `between the thresholds nodes compose as simplified`() {
        val state = CanvasState(zoomRange = 0.02f..4f)
        setContent(state, LodThresholds(simplifiedBelow = 0.8f, drawOnlyBelow = 0.2f))

        rule.runOnIdle { state.zoomTo(0.5f) }
        rule.waitForIdle()

        val composed = live.toSet()
        assertTrue(composed.isNotEmpty())
        composed.forEach { index ->
            assertEquals(NodeDetail.Simplified, details[index])
        }
    }

    @Test
    fun `above the simplified threshold nodes compose at full detail`() {
        val state = CanvasState(zoomRange = 0.02f..4f)
        setContent(state, LodThresholds(simplifiedBelow = 0.8f, drawOnlyBelow = 0.2f))

        rule.runOnIdle { state.zoomTo(1.5f) }
        rule.waitForIdle()

        val composed = live.toSet()
        assertTrue(composed.isNotEmpty())
        composed.forEach { index ->
            assertEquals(NodeDetail.Full, details[index])
        }
    }

    @Test
    fun `thresholds must be ordered`() {
        assertThrows(IllegalArgumentException::class.java) {
            LodThresholds(simplifiedBelow = 0.2f, drawOnlyBelow = 0.8f)
        }
    }

    @Test
    fun `equal thresholds are allowed`() {
        val thresholds = LodThresholds(simplifiedBelow = 0.5f, drawOnlyBelow = 0.5f)

        assertEquals(0.5f, thresholds.drawOnlyBelow, 0.0001f)
        assertEquals(thresholds, LodThresholds(0.5f, 0.5f))
    }
}

/**
 * The node budget: the tier that engages on *load* rather than zoom. Benchmarking found
 * the worst frames were at mid zoom, where a few hundred nodes compose while the zoom
 * thresholds still say "compose" — this bounds that directly.
 */
@RunWith(AndroidJUnit4::class)
class NodeBudgetTest {

    @get:Rule
    val rule = createComposeRule()

    private val live = mutableSetOf<Int>()

    private fun setContent(state: CanvasState, budget: Int, withPlaceholder: Boolean = true) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(400.dp, 400.dp),
                state = state,
                lod = LodThresholds(maxComposedNodes = budget),
            ) {
                nodes(
                    items = List(TotalNodes) { it },
                    bounds = ::nodeBounds,
                    key = { it },
                    placeholder = if (!withPlaceholder) null else { _ -> drawRect(Color.Blue) },
                ) { index ->
                    DisposableEffect(index) {
                        live += index
                        onDispose { live -= index }
                    }
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `a generous budget leaves nodes composed`() {
        setContent(CanvasState(), budget = 10_000)

        assertTrue("expected nodes composed at 1x", live.isNotEmpty())
    }

    @Test
    fun `exceeding the budget drops the whole frame to draw-only`() {
        val state = CanvasState()
        setContent(state, budget = 2)

        // The viewport holds far more than two nodes, so the budget engages even though
        // the zoom is 1x and would otherwise compose.
        assertEquals(emptySet<Int>(), live.toSet())
    }

    @Test
    fun `the budget cannot drop nodes that have no placeholder`() {
        setContent(CanvasState(), budget = 2, withPlaceholder = false)

        // Nothing cheap to draw instead, so dropping them would make them vanish.
        assertTrue(live.isNotEmpty())
    }

    @Test
    fun `zooming in below the budget restores composition`() {
        val state = CanvasState(zoomRange = 0.02f..8f)
        // A 400dp viewport at density 1 shows a 2x2 block of this grid, so the budget has
        // to sit below four to engage at 1x, and at or above one to release at 6x.
        setContent(state, budget = 2)
        assertEquals(emptySet<Int>(), live.toSet())

        // Zoom in *and* aim at a node. At 6x the viewport covers 400/6 = 67 canvas units,
        // which is smaller than the 100-unit gap between nodes in this grid — zooming
        // alone can land entirely in empty space, which is what caught this test out.
        // Centred on (50,50) the visible rect is (17,17)-(83,83), which overlaps node 0.
        rule.runOnIdle {
            state.zoomTo(6f)
            state.centerOn(Offset(50f, 50f))
        }
        rule.waitForIdle()

        assertTrue("fewer nodes fit, so the budget should no longer bite", live.isNotEmpty())
    }

    @Test
    fun `budget must be positive`() {
        assertThrows(IllegalArgumentException::class.java) {
            LodThresholds(maxComposedNodes = 0)
        }
    }
}
