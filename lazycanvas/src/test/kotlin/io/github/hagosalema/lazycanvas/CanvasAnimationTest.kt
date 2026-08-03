package io.github.hagosalema.lazycanvas

import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TestMonotonicFrameClock
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

private const val EPSILON = 0.01f

/**
 * Camera animations call `withFrameNanos`, which needs a [TestMonotonicFrameClock]
 * in context — `runTest` alone has no frame clock and every animation would throw.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
private fun animationTest(block: suspend TestScope.() -> Unit) = runTest {
    withContext(TestMonotonicFrameClock(this)) { block() }
}

private fun measuredState(
    zoom: Float = 1f,
    zoomRange: ClosedFloatingPointRange<Float> = CanvasDefaults.ZoomRange,
): CanvasState = CanvasState(initialZoom = zoom, zoomRange = zoomRange)
    .apply { updateViewportSize(IntSize(1000, 800)) }

@OptIn(ExperimentalCoroutinesApi::class)
class CanvasAnimationTest {

    @Test
    fun `animateTo reaches the target offset and zoom`() = animationTest {
        val state = measuredState()

        state.animateTo(Offset(500f, -250f), targetZoom = 2f, animationSpec = snap())

        assertEquals(500f, state.offset.x, EPSILON)
        assertEquals(-250f, state.offset.y, EPSILON)
        assertEquals(2f, state.zoom, EPSILON)
    }

    @Test
    fun `animateTo clamps the target zoom to the range`() = animationTest {
        val state = measuredState(zoomRange = 0.5f..2f)

        state.animateTo(Offset.Zero, targetZoom = 99f, animationSpec = snap())

        assertEquals(2f, state.zoom, EPSILON)
    }

    @Test
    fun `animateZoomTo keeps the focal point pinned throughout`() = animationTest {
        val state = measuredState()
        val focus = Offset(250f, 600f)
        val canvasUnderFocus = state.viewportToCanvas(focus)

        state.animateZoomTo(3f, focus = focus, animationSpec = tween(durationMillis = 32))

        assertEquals(3f, state.zoom, EPSILON)
        val after = state.viewportToCanvas(focus)
        assertEquals(canvasUnderFocus.x, after.x, EPSILON)
        assertEquals(canvasUnderFocus.y, after.y, EPSILON)
    }

    @Test
    fun `animateZoomToFit frames the bounds`() = animationTest {
        val state = measuredState()
        val bounds = Rect(0f, 0f, 2000f, 800f)

        state.animateZoomToFit(bounds, animationSpec = snap())

        assertEquals(0.5f, state.zoom, EPSILON)
        val center = state.canvasToViewport(bounds.center)
        assertEquals(500f, center.x, EPSILON)
        assertEquals(400f, center.y, EPSILON)
    }

    @Test
    fun `animateZoomToFit ignores an unmeasured viewport`() = animationTest {
        val state = CanvasState()

        state.animateZoomToFit(Rect(0f, 0f, 100f, 100f), animationSpec = snap())

        assertEquals(1f, state.zoom, EPSILON)
    }

    @Test
    fun `a second animation cancels the first instead of interleaving`() = animationTest {
        val state = measuredState()

        val first = async(currentCoroutineContext()) {
            state.animateTo(Offset(10_000f, 0f), animationSpec = tween(durationMillis = 5_000))
        }
        // Let the long animation take the camera before overriding it.
        testScheduler.advanceTimeBy(100)
        state.animateTo(Offset(42f, 42f), animationSpec = snap())
        first.join()

        assertTrue("the superseded animation should have been cancelled", first.isCancelled)
        assertEquals(42f, state.offset.x, EPSILON)
        assertEquals(42f, state.offset.y, EPSILON)
    }

    @Test
    fun `zoom interpolates geometrically while offset interpolates linearly`() = animationTest {
        // A range wide enough for a 16x target; the default tops out at 5x.
        val state = measuredState(zoom = 1f, zoomRange = 0.1f..20f)
        val samples = mutableListOf<Pair<Float, Float>>()

        // Offset is the progress oracle: it moves linearly from 0 to 1000, so
        // offsetX/1000 is the animation's eased fraction at that instant. Asserting
        // against it makes this independent of easing curve and frame cadence.
        val animation = async(currentCoroutineContext()) {
            state.animateTo(
                targetOffset = Offset(1000f, 0f),
                targetZoom = 16f,
                animationSpec = tween(durationMillis = 500),
            )
        }
        repeat(40) {
            testScheduler.advanceTimeBy(16)
            samples += state.offset.x to state.zoom
        }
        animation.join()

        val midProgress = samples.filter { it.first in 100f..900f }
        assertTrue("expected samples mid-animation, got $samples", midProgress.isNotEmpty())
        midProgress.forEach { (offsetX, zoom) ->
            val fraction = offsetX / 1000f
            val expected = 16f.pow(fraction)
            assertEquals(
                "at fraction $fraction zoom should be geometric ($expected), was $zoom",
                expected,
                zoom,
                0.25f,
            )
        }
        assertEquals(16f, state.zoom, 0.1f)
    }
}
