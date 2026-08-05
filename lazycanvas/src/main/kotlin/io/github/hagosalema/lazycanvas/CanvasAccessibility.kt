package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset

/**
 * How far the camera moves per keyboard press or accessibility action, as a fraction of
 * the viewport. A quarter-viewport step makes progress without losing your place.
 */
internal const val CanvasStepFraction = 0.25f

/** Zoom multiplier applied per keyboard press or accessibility action. */
internal const val CanvasZoomStep = 1.25f

/**
 * Accessibility support for the canvas.
 *
 * A pannable, zoomable canvas is close to unusable for assistive technology unless it
 * describes itself: its content sits in a transformed layer, arranged in two dimensions
 * rather than a reading order, and is reachable only through gestures that a switch or
 * keyboard user cannot perform. Supplying this adds a description of the canvas, labels
 * for its nodes, and — the part that actually matters — camera controls that are not
 * gestures.
 *
 * Pass it to [LazyCanvas] to enable:
 * - a spoken description of the canvas and each node,
 * - `selected` state on nodes, so a screen reader announces selection,
 * - accessibility actions for panning and zooming, usable without touch gestures,
 * - keyboard control: arrow keys pan, `+`/`-` zoom, `0` resets.
 *
 * @param canvasLabel spoken description of the canvas as a whole.
 * @param nodeLabel spoken description of a node, given its key. Return null to leave the
 *   node's own content to describe itself.
 */
@Immutable
public class CanvasAccessibility(
    public val canvasLabel: String = DefaultCanvasLabel,
    public val nodeLabel: (key: Any) -> String? = { null },
) {
    /** Holds [DefaultCanvasLabel]. */
    public companion object {
        /**
         * Describes the interaction model, not just the widget: "canvas" alone tells a
         * screen-reader user nothing about what they can do here.
         */
        public const val DefaultCanvasLabel: String =
            "Canvas. Pan and zoom to explore. Arrow keys pan, plus and minus zoom, " +
                "zero resets the view."
    }
}

/** Which way a pan action moves the view. */
internal enum class PanDirection { Left, Right, Up, Down }

/**
 * Camera movement for one pan step, in viewport pixels.
 *
 * Returned as a delta rather than applied directly, so the camera stays owned by
 * [CanvasState] and this stays testable without a composition.
 *
 * The signs are inverted relative to the direction name: panning *right* means looking
 * further right, which moves content left under the viewport.
 */
internal fun panStepDelta(
    direction: PanDirection,
    viewportWidth: Int,
    viewportHeight: Int,
): Offset {
    val dx = viewportWidth * CanvasStepFraction
    val dy = viewportHeight * CanvasStepFraction
    return when (direction) {
        PanDirection.Left -> Offset(dx, 0f)
        PanDirection.Right -> Offset(-dx, 0f)
        PanDirection.Up -> Offset(0f, dy)
        PanDirection.Down -> Offset(0f, -dy)
    }
}
