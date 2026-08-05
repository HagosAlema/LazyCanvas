package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.focusable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch

/**
 * Keyboard and assistive-technology control of the camera.
 *
 * This is the part of accessibility that changes whether the canvas is usable at all: a
 * screen-reader or switch user cannot pinch or drag, so without non-gesture camera
 * controls the content beyond the initial viewport is simply unreachable.
 *
 * The canvas becomes focusable so it can receive key events, exposes pan and zoom as
 * custom accessibility actions, and handles arrow keys, `+`/`-`, and `0`.
 */
internal fun Modifier.canvasAccessibility(
    state: CanvasState,
    accessibility: CanvasAccessibility,
): Modifier = composed {
    val scope = rememberCoroutineScope()

    val actions = remember(state, accessibility) {
        listOf(
            CustomAccessibilityAction("Pan left") { state.panStep(PanDirection.Left); true },
            CustomAccessibilityAction("Pan right") { state.panStep(PanDirection.Right); true },
            CustomAccessibilityAction("Pan up") { state.panStep(PanDirection.Up); true },
            CustomAccessibilityAction("Pan down") { state.panStep(PanDirection.Down); true },
            CustomAccessibilityAction("Zoom in") { state.zoomBy(CanvasZoomStep); true },
            CustomAccessibilityAction("Zoom out") { state.zoomBy(1f / CanvasZoomStep); true },
        )
    }

    this
        .semantics {
            contentDescription = accessibility.canvasLabel
            customActions = actions
        }
        .focusable()
        .onKeyEvent { event ->
            // Only act on key-down: acting on both down and up would double every step.
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (event.key) {
                Key.DirectionLeft -> state.panStep(PanDirection.Left)
                Key.DirectionRight -> state.panStep(PanDirection.Right)
                Key.DirectionUp -> state.panStep(PanDirection.Up)
                Key.DirectionDown -> state.panStep(PanDirection.Down)
                Key.Equals, Key.Plus, Key.NumPadAdd -> state.zoomBy(CanvasZoomStep)
                Key.Minus, Key.NumPadSubtract -> state.zoomBy(1f / CanvasZoomStep)
                Key.Zero, Key.NumPad0 -> scope.launch {
                    state.animateTo(Offset.Zero, targetZoom = 1f)
                }
                else -> return@onKeyEvent false
            }
            true
        }
}

/** Moves the camera one step in [direction], sized to the current viewport. */
internal fun CanvasState.panStep(direction: PanDirection) {
    pan(panStepDelta(direction, viewportSize.width, viewportSize.height))
}
