package io.github.hagosalema.lazycanvas

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/** Tuning for canvas gestures. */
public object CanvasGestureDefaults {
    /**
     * How aggressively a fling decelerates. Higher stops sooner. Tuned to feel
     * like a map rather than a list: a canvas fling should coast.
     */
    public const val FlingFriction: Float = 1.1f

    /** Below this speed (px/s) a fling is over. */
    public const val FlingVelocityThreshold: Float = 40f

    /** Zoom multiplier applied per double-tap. */
    public const val DoubleTapZoomFactor: Float = 2.5f

    /**
     * Scroll-wheel sensitivity. One wheel notch reports ~1 unit of scroll delta,
     * which becomes a `e^0.15 ≈ 1.16×` zoom step — small enough to aim with.
     */
    public const val WheelZoomSensitivity: Float = 0.15f
}

/**
 * Pan, pinch-zoom, fling, double-tap-zoom, and scroll-wheel zoom for a
 * [CanvasState].
 *
 * `LazyCanvas` applies this by default; use it directly only when driving a
 * [CanvasState] from your own layout.
 *
 * A whole touch sequence — drag through the fling that follows it — holds the
 * camera at user-input priority, so a new touch cancels an in-flight fling or
 * `animateTo` instead of fighting it.
 *
 * @param enabled when false, no pointer input is consumed at all.
 * @param flingSpec deceleration curve for the post-drag fling. Pass a spec with
 *   high friction to effectively disable coasting.
 */
public fun Modifier.canvasGestures(
    state: CanvasState,
    enabled: Boolean = true,
    flingSpec: DecayAnimationSpec<Offset> = exponentialDecay(
        frictionMultiplier = CanvasGestureDefaults.FlingFriction,
        absVelocityThreshold = CanvasGestureDefaults.FlingVelocityThreshold,
    ),
): Modifier = if (!enabled) this else composed {
    val scope = rememberCoroutineScope()
    val velocityTracker = remember { VelocityTracker() }

    this
        .pointerInput(state, enabled) {
            detectTapGestures(
                onDoubleTap = { position ->
                    scope.launch {
                        // Double-tap toggles: zoom in unless already near the top
                        // of the range, in which case go back out.
                        val nearMax = state.zoom >= state.zoomRange.endInclusive * 0.95f
                        val target = if (nearMax) {
                            state.zoomRange.start
                        } else {
                            state.zoom * CanvasGestureDefaults.DoubleTapZoomFactor
                        }
                        state.animateZoomTo(target, focus = position)
                    }
                },
            )
        }
        .pointerInput(state, enabled, flingSpec) {
            // AwaitPointerEventScope is @RestrictsSuspension, so the pointer loop
            // cannot suspend on the camera mutex itself. Instead a launched
            // coroutine owns the camera for the duration of the gesture, which is
            // also what makes a new touch cancel an in-flight animation.
            coroutineScope {
                val gestureScope = this
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    velocityTracker.resetTracking()
                    velocityTracker.addPointerInputChange(down)

                    var pastTouchSlop = false
                    var accumulatedPan = 0f
                    var accumulatedZoom = 1f
                    val touchSlop = viewConfiguration.touchSlop

                    // Claiming the camera at user-input priority cancels any
                    // animateTo/fling already running.
                    val hold = gestureScope.launch {
                        state.withUserGesture { awaitCancellation() }
                    }

                    var event: PointerEvent
                    try {
                        do {
                            event = awaitPointerEvent()
                            if (event.changes.any { it.isConsumed }) break

                            if (event.type == PointerEventType.Scroll) {
                                applyWheelZoom(state, event)
                                continue
                            }

                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)

                            if (!pastTouchSlop) {
                                accumulatedPan += panChange.getDistance()
                                accumulatedZoom *= zoomChange
                                val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                val zoomMotion = abs(1 - accumulatedZoom) * centroidSize
                                if (accumulatedPan > touchSlop || zoomMotion > touchSlop) {
                                    pastTouchSlop = true
                                }
                            }

                            if (pastTouchSlop) {
                                if (zoomChange != 1f) state.zoomBy(zoomChange, centroid)
                                if (panChange != Offset.Zero) state.pan(panChange)
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                                // Velocity comes from the primary pointer only:
                                // during a pinch the centroid barely moves, and
                                // flinging out of a pinch feels wrong anyway.
                                event.changes.firstOrNull { it.id == down.id }
                                    ?.let(velocityTracker::addPointerInputChange)
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        // Must always release: a stuck user-input holder would
                        // starve every later camera animation.
                        hold.cancel()
                    }

                    if (pastTouchSlop) {
                        val velocity = velocityTracker.calculateVelocity()
                        gestureScope.launch {
                            state.withUserGesture { flingPan(state, velocity, flingSpec) }
                        }
                    }
                }
            }
        }
}

/**
 * Coasts the camera to a stop from [velocity], applying each animation step as a
 * pan delta so the camera's own clamping and coordinate handling still apply.
 */
private suspend fun flingPan(
    state: CanvasState,
    velocity: Velocity,
    flingSpec: DecayAnimationSpec<Offset>,
) {
    if (velocity.x == 0f && velocity.y == 0f) return

    var previous = Offset.Zero
    AnimationState(
        typeConverter = Offset.VectorConverter,
        initialValue = Offset.Zero,
        initialVelocityVector = AnimationVector2D(velocity.x, velocity.y),
    ).animateDecay(flingSpec) {
        state.pan(value - previous)
        previous = value
    }
}

/**
 * Scroll wheel and trackpad zoom, anchored at the pointer. Relevant on tablets,
 * ChromeOS, and desktop mode — a canvas is one of the few Android UIs where a
 * mouse is a first-class input.
 */
private fun AwaitPointerEventScope.applyWheelZoom(state: CanvasState, event: PointerEvent) {
    val change = event.changes.firstOrNull() ?: return
    val scrollY = change.scrollDelta.y
    if (scrollY == 0f) return
    // Scrolling up (negative) zooms in.
    state.zoomBy(
        factor = exp(-scrollY * CanvasGestureDefaults.WheelZoomSensitivity),
        focus = change.position,
    )
    change.consume()
}

