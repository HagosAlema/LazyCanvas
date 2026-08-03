package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EPSILON = 0.001f

private fun assertOffsetEquals(expected: Offset, actual: Offset) {
    assertEquals("x", expected.x, actual.x, EPSILON)
    assertEquals("y", expected.y, actual.y, EPSILON)
}

private fun state(
    offset: Offset = Offset.Zero,
    zoom: Float = 1f,
    viewport: IntSize = IntSize(1000, 800),
    zoomRange: ClosedFloatingPointRange<Float> = CanvasDefaults.ZoomRange,
): CanvasState = CanvasState(offset, zoom, zoomRange).apply { updateViewportSize(viewport) }

class CanvasStateTest {

    @Test
    fun `coordinate conversion round trips`() {
        val state = state(offset = Offset(137f, -42.5f), zoom = 2.5f)
        val canvasPoint = Offset(500f, 250f)

        val roundTripped = state.viewportToCanvas(state.canvasToViewport(canvasPoint))

        assertOffsetEquals(canvasPoint, roundTripped)
    }

    @Test
    fun `canvasToViewport applies offset then zoom`() {
        val state = state(offset = Offset(100f, 50f), zoom = 2f)

        // (200 - 100) * 2 = 200, (150 - 50) * 2 = 200
        assertOffsetEquals(Offset(200f, 200f), state.canvasToViewport(Offset(200f, 150f)))
    }

    @Test
    fun `viewport origin maps to offset`() {
        val state = state(offset = Offset(12f, 34f), zoom = 3f)

        assertOffsetEquals(state.offset, state.viewportToCanvas(Offset.Zero))
    }

    @Test
    fun `pan moves content with the pointer regardless of zoom`() {
        val state = state(zoom = 4f)

        state.pan(Offset(40f, 0f))

        // Dragging 40px right at 4x zoom moves the camera 10 canvas units left.
        assertOffsetEquals(Offset(-10f, 0f), state.offset)
    }

    @Test
    fun `pan then inverse pan returns to origin`() {
        val state = state(offset = Offset(5f, 5f), zoom = 1.75f)

        state.pan(Offset(31f, -17f))
        state.pan(Offset(-31f, 17f))

        assertOffsetEquals(Offset(5f, 5f), state.offset)
    }

    @Test
    fun `zoomTo keeps the canvas point under the focus pinned`() {
        val state = state(offset = Offset(200f, 100f), zoom = 1f)
        val focus = Offset(300f, 400f)
        val canvasUnderFocusBefore = state.viewportToCanvas(focus)

        state.zoomTo(3.2f, focus)

        assertEquals(3.2f, state.zoom, EPSILON)
        assertOffsetEquals(canvasUnderFocusBefore, state.viewportToCanvas(focus))
    }

    @Test
    fun `zoomBy is anchored at the viewport centre by default`() {
        val state = state(zoom = 1f, viewport = IntSize(1000, 800))
        val center = Offset(500f, 400f)
        val canvasUnderCenterBefore = state.viewportToCanvas(center)

        state.zoomBy(2f)

        assertEquals(2f, state.zoom, EPSILON)
        assertOffsetEquals(canvasUnderCenterBefore, state.viewportToCanvas(center))
    }

    @Test
    fun `zoom is clamped to zoomRange`() {
        val state = state(zoomRange = 0.5f..2f)

        state.zoomTo(100f)
        assertEquals(2f, state.zoom, EPSILON)

        state.zoomTo(0.001f)
        assertEquals(0.5f, state.zoom, EPSILON)
    }

    @Test
    fun `visibleCanvasRect shrinks as zoom increases`() {
        val state = state(offset = Offset(10f, 20f), zoom = 2f, viewport = IntSize(800, 600))

        val rect = state.visibleCanvasRect

        assertEquals(10f, rect.left, EPSILON)
        assertEquals(20f, rect.top, EPSILON)
        assertEquals(410f, rect.right, EPSILON) // 10 + 800/2
        assertEquals(320f, rect.bottom, EPSILON) // 20 + 600/2
    }

    @Test
    fun `visibleCanvasRect is empty before the viewport is measured`() {
        val unmeasured = CanvasState()

        assertEquals(Rect.Zero, unmeasured.visibleCanvasRect)
    }

    @Test
    fun `centerOn puts the point at the viewport centre`() {
        val state = state(zoom = 1.5f, viewport = IntSize(1000, 800))
        val target = Offset(4200f, -900f)

        state.centerOn(target)

        assertOffsetEquals(Offset(500f, 400f), state.canvasToViewport(target))
    }

    @Test
    fun `zoomToFit frames the bounds and centres them`() {
        val state = state(viewport = IntSize(1000, 800))
        val bounds = Rect(left = 0f, top = 0f, right = 2000f, bottom = 800f)

        state.zoomToFit(bounds)

        // Width is the binding constraint: 1000/2000 = 0.5, versus 800/800 = 1.0.
        assertEquals(0.5f, state.zoom, EPSILON)
        assertOffsetEquals(Offset(500f, 400f), state.canvasToViewport(bounds.center))
        assertTrue(
            "fitted bounds should be fully visible",
            state.visibleCanvasRect.contains(bounds.topLeft) &&
                state.visibleCanvasRect.contains(Offset(bounds.right - 1f, bounds.bottom - 1f)),
        )
    }

    @Test
    fun `zoomToFit respects padding`() {
        val state = state(viewport = IntSize(1000, 800))
        val bounds = Rect(left = 0f, top = 0f, right = 1000f, bottom = 800f)

        state.zoomToFit(bounds, padding = 100f)

        // Padding costs 200px on both axes, so the available box is 800 x 600.
        // Height binds: 600/800 = 0.75, versus 800/1000 = 0.8 for width.
        assertEquals(0.75f, state.zoom, EPSILON)
    }

    @Test
    fun `zoomToFit ignores an unmeasured viewport`() {
        val state = CanvasState(initialZoom = 1f)

        state.zoomToFit(Rect(0f, 0f, 100f, 100f))

        assertEquals(1f, state.zoom, EPSILON)
    }

    @Test
    fun `zoomToFit clamps to zoomRange for tiny bounds`() {
        val state = state(viewport = IntSize(1000, 800), zoomRange = 0.5f..2f)

        state.zoomToFit(Rect(0f, 0f, 10f, 10f))

        assertEquals(2f, state.zoom, EPSILON)
    }

    @Test
    fun `saver preserves camera position across restore`() {
        val original = state(offset = Offset(321.5f, -88.25f), zoom = 2.75f)
        val saver = CanvasState.Saver()

        val saved = with(saver) { SaverScope { true }.save(original) }
        val restored = saver.restore(saved!!)!!

        assertOffsetEquals(original.offset, restored.offset)
        assertEquals(original.zoom, restored.zoom, EPSILON)
    }

    @Test
    fun `saver clamps a restored zoom that falls outside the range`() {
        val wide = state(zoom = 4f, zoomRange = 0.1f..5f)
        val saved = with(CanvasState.Saver()) { SaverScope { true }.save(wide) }

        val restored = CanvasState.Saver(zoomRange = 0.5f..2f).restore(saved!!)!!

        assertEquals(2f, restored.zoom, EPSILON)
    }

    @Test
    fun `construction rejects a non-positive zoom range`() {
        assertThrows(IllegalArgumentException::class.java) {
            CanvasState(zoomRange = 0f..2f)
        }
    }

    @Test
    fun `construction rejects an initial zoom outside the range`() {
        assertThrows(IllegalArgumentException::class.java) {
            CanvasState(initialZoom = 10f, zoomRange = 0.5f..2f)
        }
    }
}
