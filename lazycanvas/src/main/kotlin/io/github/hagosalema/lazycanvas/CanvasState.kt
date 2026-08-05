package io.github.hagosalema.lazycanvas

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.pow

/** Default values used by [CanvasState] and `LazyCanvas`. */
public object CanvasDefaults {
    /**
     * Zoom bounds applied when none are supplied: from 10% (a wide overview) to
     * 500% (well past 1:1 detail).
     */
    public val ZoomRange: ClosedFloatingPointRange<Float> = 0.1f..5f
}

/**
 * The camera over an unbounded 2D plane: which part of the canvas is on screen,
 * and how magnified it is.
 *
 * ## Two coordinate spaces
 *
 * Mixing these up is the most common source of bugs in canvas UIs, so LazyCanvas
 * keeps them explicitly separate and never converts implicitly:
 *
 * - **Canvas space** — unbounded content coordinates. This is where your data
 *   lives; a node's position is a canvas-space value and does not change when
 *   the user pans or zooms.
 * - **Viewport space** — pixels on screen, origin at the top-left of the
 *   composable. This is where pointer input arrives.
 *
 * The two are related by [offset] and [zoom]:
 *
 * ```
 * viewport = (canvas - offset) * zoom
 * canvas   = viewport / zoom + offset
 * ```
 *
 * Use [viewportToCanvas] and [canvasToViewport] rather than doing the arithmetic
 * yourself.
 *
 * @param initialOffset the canvas-space point shown at the viewport's top-left corner.
 * @param initialZoom initial magnification; `1f` means one canvas unit per pixel.
 * @param zoomRange hard bounds on [zoom]. Must be strictly positive.
 */
@Stable
public class CanvasState(
    initialOffset: Offset = Offset.Zero,
    initialZoom: Float = 1f,
    public val zoomRange: ClosedFloatingPointRange<Float> = CanvasDefaults.ZoomRange,
) {
    init {
        require(zoomRange.start > 0f) {
            "zoomRange must be strictly positive but was $zoomRange"
        }
        require(initialZoom in zoomRange) {
            "initialZoom ($initialZoom) must lie within zoomRange ($zoomRange)"
        }
    }

    private var _offset by mutableStateOf(initialOffset)
    private var _zoom by mutableFloatStateOf(initialZoom)
    private var _viewportSize by mutableStateOf(IntSize.Zero)

    /**
     * The canvas-space point currently displayed at the viewport's top-left
     * corner. Panning changes this; the content itself never moves.
     */
    public val offset: Offset get() = _offset

    /** Current magnification, always within [zoomRange]. */
    public val zoom: Float get() = _zoom

    /**
     * Size of the canvas viewport in pixels, or [IntSize.Zero] before the first
     * layout pass. Reported by `LazyCanvas`, or by [Modifier.canvasViewport] if
     * you are driving a [CanvasState] yourself.
     */
    public val viewportSize: IntSize get() = _viewportSize

    /**
     * The region of canvas space currently visible. Empty until the viewport has
     * been measured.
     *
     * This is what culling is computed against: anything whose bounds do not
     * intersect this rect does not need to exist.
     */
    public val visibleCanvasRect: Rect
        get() {
            val size = _viewportSize
            if (size.width == 0 || size.height == 0) return Rect.Zero
            return Rect(
                left = _offset.x,
                top = _offset.y,
                right = _offset.x + size.width / _zoom,
                bottom = _offset.y + size.height / _zoom,
            )
        }

    /** Converts a point from viewport (screen) space to canvas space. */
    public fun viewportToCanvas(point: Offset): Offset = point / _zoom + _offset

    /** Converts a point from canvas space to viewport (screen) space. */
    public fun canvasToViewport(point: Offset): Offset = (point - _offset) * _zoom

    /** Converts a rect from viewport (screen) space to canvas space. */
    public fun viewportToCanvas(rect: Rect): Rect = Rect(
        offset = viewportToCanvas(rect.topLeft),
        size = rect.size / _zoom,
    )

    /** Converts a rect from canvas space to viewport (screen) space. */
    public fun canvasToViewport(rect: Rect): Rect = Rect(
        offset = canvasToViewport(rect.topLeft),
        size = rect.size * _zoom,
    )

    /**
     * Pans by a viewport-space delta, moving content with the pointer: dragging
     * right by 10px moves the content right by 10px at any zoom level.
     */
    public fun pan(viewportDelta: Offset) {
        _offset -= viewportDelta / _zoom
    }

    /**
     * Sets [zoom] to [targetZoom] (clamped to [zoomRange]) while keeping the
     * canvas point currently under [focus] pinned to that same screen position —
     * the behaviour a pinch gesture needs.
     *
     * @param focus the viewport-space point to zoom around. Defaults to the
     *   centre of the viewport.
     */
    public fun zoomTo(targetZoom: Float, focus: Offset = viewportCenter()) {
        val clamped = targetZoom.coerceIn(zoomRange.start, zoomRange.endInclusive)
        if (clamped == _zoom) return
        val canvasAtFocus = viewportToCanvas(focus)
        _zoom = clamped
        _offset = canvasAtFocus - focus / clamped
    }

    /** Multiplies the current [zoom] by [factor], anchored at [focus]. */
    public fun zoomBy(factor: Float, focus: Offset = viewportCenter()) {
        zoomTo(_zoom * factor, focus)
    }

    /** Moves the camera so that [canvasPoint] sits at the centre of the viewport. */
    public fun centerOn(canvasPoint: Offset) {
        _offset = canvasPoint - viewportCenter() / _zoom
    }

    /**
     * Frames [bounds] in the viewport: zooms so the whole rect fits (respecting
     * [zoomRange]) and centres it.
     *
     * No-ops when the viewport has not been measured yet or [bounds] is empty.
     *
     * @param padding viewport-space padding to leave on each side, in pixels.
     */
    public fun zoomToFit(bounds: Rect, padding: Float = 0f) {
        val size = _viewportSize
        if (size.width == 0 || size.height == 0) return
        if (bounds.width <= 0f || bounds.height <= 0f) return

        val availableWidth = (size.width - 2 * padding).coerceAtLeast(1f)
        val availableHeight = (size.height - 2 * padding).coerceAtLeast(1f)

        val fitted = minOf(availableWidth / bounds.width, availableHeight / bounds.height)
        _zoom = fitted.coerceIn(zoomRange.start, zoomRange.endInclusive)
        centerOn(bounds.center)
    }

    /** Sets camera position and magnification directly, without animation. */
    public fun snapTo(offset: Offset, zoom: Float = _zoom) {
        _zoom = zoom.coerceIn(zoomRange.start, zoomRange.endInclusive)
        _offset = offset
    }

    /**
     * Serializes everything that moves the camera, so a fling, a `zoomToFit`
     * animation, and a finger on the screen can't fight over it. Touch input uses
     * [MutatePriority.UserInput], which cancels any animation in flight.
     */
    private val cameraMutex = MutatorMutex()

    /**
     * Animates the camera to [targetOffset] and [targetZoom].
     *
     * Zoom interpolates geometrically (each step multiplies rather than adds),
     * because magnification is perceived as a ratio: linear interpolation from 1×
     * to 8× spends most of its time looking zoomed-in.
     *
     * Cancels any camera animation already running, and is itself cancelled by
     * touch input.
     */
    public suspend fun animateTo(
        targetOffset: Offset,
        targetZoom: Float = zoom,
        animationSpec: AnimationSpec<Float> = spring(),
    ) {
        val clampedZoom = targetZoom.coerceIn(zoomRange.start, zoomRange.endInclusive)
        cameraMutex.mutate {
            val startOffset = _offset
            val startZoom = _zoom
            val zoomRatio = clampedZoom / startZoom
            animate(initialValue = 0f, targetValue = 1f, animationSpec = animationSpec) { t, _ ->
                _zoom = startZoom * zoomRatio.pow(t)
                _offset = Offset(
                    x = startOffset.x + (targetOffset.x - startOffset.x) * t,
                    y = startOffset.y + (targetOffset.y - startOffset.y) * t,
                )
            }
        }
    }

    /**
     * Animates [zoom] to [targetZoom] while keeping the canvas point under [focus]
     * pinned to that screen position — the animated counterpart of [zoomTo], and
     * what double-tap-to-zoom uses.
     */
    public suspend fun animateZoomTo(
        targetZoom: Float,
        focus: Offset = viewportCenter(),
        animationSpec: AnimationSpec<Float> = spring(),
    ) {
        val clampedZoom = targetZoom.coerceIn(zoomRange.start, zoomRange.endInclusive)
        cameraMutex.mutate {
            val startZoom = _zoom
            if (clampedZoom == startZoom) return@mutate
            val canvasAtFocus = viewportToCanvas(focus)
            val zoomRatio = clampedZoom / startZoom
            animate(initialValue = 0f, targetValue = 1f, animationSpec = animationSpec) { t, _ ->
                val currentZoom = startZoom * zoomRatio.pow(t)
                _zoom = currentZoom
                // Recomputed every frame, so the focal point stays put for the
                // whole animation rather than only at its endpoints.
                _offset = canvasAtFocus - focus / currentZoom
            }
        }
    }

    /** Animated counterpart of [zoomToFit]. No-ops on an unmeasured viewport. */
    public suspend fun animateZoomToFit(
        bounds: Rect,
        padding: Float = 0f,
        animationSpec: AnimationSpec<Float> = spring(),
    ) {
        val size = _viewportSize
        if (size.width == 0 || size.height == 0) return
        if (bounds.width <= 0f || bounds.height <= 0f) return

        val availableWidth = (size.width - 2 * padding).coerceAtLeast(1f)
        val availableHeight = (size.height - 2 * padding).coerceAtLeast(1f)
        val fitted = minOf(availableWidth / bounds.width, availableHeight / bounds.height)
            .coerceIn(zoomRange.start, zoomRange.endInclusive)

        animateTo(
            targetOffset = bounds.center - Offset(size.width / 2f, size.height / 2f) / fitted,
            targetZoom = fitted,
            animationSpec = animationSpec,
        )
    }

    /**
     * Runs [block] with user-input priority, cancelling any camera animation in
     * flight. Gesture handling wraps a whole touch sequence — drag through fling —
     * in this, so a new touch always wins.
     */
    internal suspend fun <R> withUserGesture(block: suspend () -> R): R =
        cameraMutex.mutate(MutatePriority.UserInput) { block() }

    private fun viewportCenter(): Offset =
        Offset(_viewportSize.width / 2f, _viewportSize.height / 2f)

    internal fun updateViewportSize(size: IntSize) {
        _viewportSize = size
    }

    /** Camera position, magnification and viewport size, for logging and debugging. */
    override fun toString(): String =
        "CanvasState(offset=$offset, zoom=$zoom, viewportSize=$viewportSize)"

    /** Holds [Saver], for persisting a camera across configuration change. */
    public companion object {
        /**
         * A [Saver] for [CanvasState], preserving camera position and zoom across
         * configuration change and process death. [zoomRange] is supplied by the
         * caller rather than saved, since it comes from code, not user state.
         */
        public fun Saver(
            zoomRange: ClosedFloatingPointRange<Float> = CanvasDefaults.ZoomRange,
        ): Saver<CanvasState, Any> = listSaver(
            save = { listOf(it.offset.x, it.offset.y, it.zoom) },
            restore = { saved ->
                CanvasState(
                    initialOffset = Offset(saved[0], saved[1]),
                    initialZoom = saved[2].coerceIn(zoomRange.start, zoomRange.endInclusive),
                    zoomRange = zoomRange,
                )
            },
        )
    }
}

/**
 * Creates a [CanvasState] that survives recomposition, configuration change, and
 * process death.
 */
@Composable
public fun rememberCanvasState(
    initialOffset: Offset = Offset.Zero,
    initialZoom: Float = 1f,
    zoomRange: ClosedFloatingPointRange<Float> = CanvasDefaults.ZoomRange,
): CanvasState = rememberSaveable(saver = CanvasState.Saver(zoomRange)) {
    CanvasState(
        initialOffset = initialOffset,
        initialZoom = initialZoom,
        zoomRange = zoomRange,
    )
}

/**
 * Reports the measured size of this composable to [state], which needs it to
 * compute [CanvasState.visibleCanvasRect].
 *
 * `LazyCanvas` applies this internally. Use it only when driving a [CanvasState]
 * from your own layout.
 */
public fun Modifier.canvasViewport(state: CanvasState): Modifier =
    onSizeChanged { state.updateViewportSize(it) }
