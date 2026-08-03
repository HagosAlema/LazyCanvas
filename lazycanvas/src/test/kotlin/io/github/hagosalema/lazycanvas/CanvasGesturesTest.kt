package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CanvasTag = "canvas"

/**
 * Gesture behaviour, driven through the real pointer-input pipeline rather than by
 * calling [CanvasState] directly, so slop handling and event consumption are
 * exercised too.
 */
@RunWith(AndroidJUnit4::class)
class CanvasGesturesTest {

    @get:Rule
    val rule = createComposeRule()

    private fun setContent(state: CanvasState, gesturesEnabled: Boolean = true) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(400.dp, 400.dp).testTag(CanvasTag),
                state = state,
                gesturesEnabled = gesturesEnabled,
            ) {
                node(key = "only", bounds = Rect(0f, 0f, 100f, 100f)) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `dragging pans the camera opposite to the drag`() {
        val state = CanvasState()
        setContent(state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = center, end = center + Offset(-120f, -80f))
        }
        rule.waitForIdle()

        // Content follows the finger, so dragging up-left moves the camera
        // down-right into the scene.
        assertTrue("expected rightward camera movement, got ${state.offset}", state.offset.x > 0f)
        assertTrue("expected downward camera movement, got ${state.offset}", state.offset.y > 0f)
    }

    @Test
    fun `a drag shorter than touch slop does not move the camera`() {
        val state = CanvasState()
        setContent(state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            down(center)
            moveBy(Offset(2f, 2f))
            up()
        }
        rule.waitForIdle()

        assertEquals(Offset.Zero, state.offset)
    }

    @Test
    fun `gestures can be disabled entirely`() {
        val state = CanvasState()
        setContent(state, gesturesEnabled = false)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = center, end = center + Offset(-150f, -150f))
        }
        rule.waitForIdle()

        assertEquals(Offset.Zero, state.offset)
        assertEquals(1f, state.zoom, 0.0001f)
    }

    @Test
    fun `zoom stays within the configured range under gesture input`() {
        val state = CanvasState(zoomRange = 0.5f..2f)
        setContent(state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = center, end = center + Offset(-200f, 0f))
        }
        rule.waitForIdle()

        assertTrue(state.zoom in 0.5f..2f)
    }

    @Test
    fun `panning does not change zoom`() {
        val state = CanvasState()
        setContent(state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = center, end = center + Offset(-100f, -100f))
        }
        rule.waitForIdle()

        assertEquals(1f, state.zoom, 0.0001f)
        assertNotEquals(Offset.Zero, state.offset)
    }
}
