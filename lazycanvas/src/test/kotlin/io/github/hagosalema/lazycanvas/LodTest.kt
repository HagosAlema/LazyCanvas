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
