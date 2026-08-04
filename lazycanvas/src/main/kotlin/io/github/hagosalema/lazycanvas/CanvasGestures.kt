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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import kotlin.math.max
import kotlin.math.min

/** Tuning for canvas gestures. */
public object CanvasGestureDefaults {
    /**
     * How aggressively a fling decelerates. Higher stops sooner. Tuned to feel like
     * a map rather than a list: a canvas fling should coast.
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
 * [CanvasState] from your own layout. Node dragging and selection are not included
 * here, because they need the canvas's own hit-testing.
 *
 * A whole touch sequence — drag through the fling that follows it — holds the camera
 * at user-input priority, so a new touch cancels an in-flight fling or `animateTo`
 * instead of fighting it.
 *
 * @param enabled when false, no pointer input is consumed at all.
 * @param flingSpec deceleration curve for the post-drag fling. Pass a spec with high
 *   friction to effectively disable coasting.
 */
public fun Modifier.canvasGestures(
    state: CanvasState,
    enabled: Boolean = true,
    flingSpec: DecayAnimationSpec<Offset> = exponentialDecay(
        frictionMultiplier = CanvasGestureDefaults.FlingFriction,
        absVelocityThreshold = CanvasGestureDefaults.FlingVelocityThreshold,
    ),
): Modifier = canvasInput(state, enabled, flingSpec, interactions = null)

/**
 * Everything the interaction layer needs that only `LazyCanvas` can provide: hit
 * testing against the spatial index, key lookup, and the selection to mutate.
 */
internal class CanvasInteractions(
    val hitTest: (canvasPoint: Offset) -> Int,
    val keyOf: (index: Int) -> Any,
    val keysIn: (canvasRect: Rect) -> List<Any>,
    val selection: SelectionState?,
    val marquee: MarqueeState,
    /** Resolves a canvas-space point to the key of the edge under it, if any. */
    val edgeAt: (canvasPoint: Offset, zoom: Float) -> Any?,
    val onEdgeTap: () -> ((edgeKey: Any) -> Unit)?,
    /**
     * The caller's mutable inputs are read through providers rather than captured.
     *
     * This object is a `pointerInput` key, so it has to be stable: a new instance per
     * recomposition restarts the gesture coroutine and silently drops whatever
     * gesture was in flight. Callbacks and drag mode change on every recomposition,
     * so they are read at use time instead of being baked in.
     */
    val dragMode: () -> CanvasDragMode,
    val onNodeDrag: () -> ((keys: Set<Any>, canvasDelta: Offset) -> Unit)?,
    val onNodeDragEnd: () -> (() -> Unit)?,
)

/** The in-progress marquee rectangle, in canvas space. Snapshot-backed so it draws. */
internal class MarqueeState {
    var rect: Rect? by mutableStateOf(null)
}

/** What a gesture turned out to be. Decided once, when the pointer passes touch slop. */
private enum class GestureMode { Undecided, Camera, NodeDrag, Marquee }

internal fun Modifier.canvasInput(
    state: CanvasState,
    enabled: Boolean,
    flingSpec: DecayAnimationSpec<Offset>,
    interactions: CanvasInteractions?,
): Modifier = if (!enabled) this else composed {
    val scope = rememberCoroutineScope()
    val velocityTracker = remember { VelocityTracker() }

    // One pointer loop owns every gesture, taps included.
    //
    // The obvious structure — a detectTapGestures modifier alongside a drag modifier
    // — does not work here: with both on this node, the tap detector never received
    // its down, and arbitration between them was unobservable either way. A single
    // loop is also the right shape for the job, since deciding between "drag a node",
    // "pan the camera" and "draw a marquee" needs one place that sees the whole
    // gesture.
    pointerInput(state, enabled, flingSpec, interactions) {
        // AwaitPointerEventScope is @RestrictsSuspension, so this loop cannot suspend
        // on the camera mutex. A launched coroutine owns the camera for the duration
        // of a gesture instead, which is what makes a new touch cancel an in-flight
        // animation.
        coroutineScope {
            val gestureScope = this
            // Sentinel, not 0: pointer uptimes start near zero on some devices and
            // in Robolectric, so a zero baseline makes the very first tap look like
            // the second half of a double tap.
            var previousTapUptime = Long.MIN_VALUE

            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                velocityTracker.resetTracking()
                velocityTracker.addPointerInputChange(down)

                val downCanvas = state.viewportToCanvas(down.position)
                val hitIndex = interactions?.hitTest(downCanvas) ?: -1
                val canDragNode = interactions?.onNodeDrag?.invoke() != null && hitIndex >= 0

                var mode = GestureMode.Undecided
                var pastTouchSlop = false
                var accumulatedPan = 0f
                var accumulatedZoom = 1f
                var draggedKeys: Set<Any> = emptySet()
                val touchSlop = viewConfiguration.touchSlop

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

                        val pressedCount = event.changes.count { it.pressed }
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
                                mode = decideMode(pressedCount, canDragNode, interactions)
                                if (mode == GestureMode.NodeDrag && interactions != null) {
                                    draggedKeys = draggedKeysFor(interactions, hitIndex)
                                }
                            }
                        }

                        // A second finger always means "move the camera", even if the
                        // first one landed on a node: pinching to zoom while dragging
                        // a node is nobody's intent.
                        if (pressedCount > 1 && mode != GestureMode.Camera) {
                            if (mode == GestureMode.NodeDrag) {
                                interactions?.onNodeDragEnd?.invoke()?.invoke()
                            }
                            if (mode == GestureMode.Marquee) interactions?.marquee?.rect = null
                            mode = GestureMode.Camera
                        }

                        if (!pastTouchSlop) continue

                        when (mode) {
                            GestureMode.Camera -> {
                                if (zoomChange != 1f) state.zoomBy(zoomChange, centroid)
                                if (panChange != Offset.Zero) state.pan(panChange)
                                // Velocity comes from the primary pointer only: during
                                // a pinch the centroid barely moves, and flinging out
                                // of a pinch feels wrong anyway.
                                event.changes.firstOrNull { it.id == down.id }
                                    ?.let(velocityTracker::addPointerInputChange)
                            }

                            GestureMode.NodeDrag ->
                                // Viewport pixels to canvas units: dragging 10px at 4x
                                // zoom moves a node 2.5 canvas units.
                                interactions?.onNodeDrag?.invoke()
                                    ?.invoke(draggedKeys, panChange / state.zoom)

                            GestureMode.Marquee -> {
                                val current = event.changes.firstOrNull { it.pressed }
                                if (current != null) {
                                    interactions?.marquee?.rect = rectBetween(
                                        downCanvas,
                                        state.viewportToCanvas(current.position),
                                    )
                                }
                            }

                            GestureMode.Undecided -> Unit
                        }

                        event.changes.forEach { change ->
                            if (change.positionChanged()) change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                } finally {
                    // Must always release: a stuck user-input holder would starve
                    // every later camera animation.
                    hold.cancel()
                }

                when (mode) {
                    GestureMode.Camera -> {
                        val velocity = velocityTracker.calculateVelocity()
                        gestureScope.launch {
                            state.withUserGesture { flingPan(state, velocity, flingSpec) }
                        }
                    }

                    GestureMode.NodeDrag -> interactions?.onNodeDragEnd?.invoke()?.invoke()

                    GestureMode.Marquee -> if (interactions != null) {
                        interactions.marquee.rect?.let { rect ->
                            interactions.selection?.replaceWith(interactions.keysIn(rect))
                        }
                        interactions.marquee.rect = null
                    }

                    GestureMode.Undecided -> {
                        // Never passed touch slop, so this was a tap.
                        val doubleTap = previousTapUptime != Long.MIN_VALUE &&
                            down.uptimeMillis - previousTapUptime <=
                            viewConfiguration.doubleTapTimeoutMillis
                        previousTapUptime =
                            if (doubleTap) Long.MIN_VALUE else down.uptimeMillis

                        // Selection is applied immediately rather than waiting out the
                        // double-tap timeout: a delayed selection feels broken, and
                        // "select then zoom to it" is a sensible reading of a double
                        // tap anyway.
                        if (hitIndex >= 0) {
                            interactions?.selection?.selectOnly(interactions.keyOf(hitIndex))
                        } else {
                            // Nodes win ties, so edges are only consulted on a miss.
                            val edgeKey = interactions?.edgeAt?.invoke(downCanvas, state.zoom)
                            val onEdgeTap = interactions?.onEdgeTap?.invoke()
                            if (edgeKey != null && onEdgeTap != null) {
                                onEdgeTap(edgeKey)
                            } else {
                                interactions?.selection?.clear()
                            }
                        }

                        if (doubleTap) {
                            val focus = down.position
                            scope.launch {
                                // Zoom in, unless already near the top of the range,
                                // in which case go back out.
                                val nearMax =
                                    state.zoom >= state.zoomRange.endInclusive * 0.95f
                                val target = if (nearMax) {
                                    state.zoomRange.start
                                } else {
                                    state.zoom * CanvasGestureDefaults.DoubleTapZoomFactor
                                }
                                state.animateZoomTo(target, focus = focus)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun decideMode(
    pressedCount: Int,
    canDragNode: Boolean,
    interactions: CanvasInteractions?,
): GestureMode = when {
    pressedCount > 1 -> GestureMode.Camera
    canDragNode -> GestureMode.NodeDrag
    interactions?.dragMode?.invoke() == CanvasDragMode.Marquee && interactions.selection != null ->
        GestureMode.Marquee
    else -> GestureMode.Camera
}

/**
 * Dragging an already-selected node moves the whole selection; dragging an
 * unselected one selects just it first, which is what every editor does.
 */
private fun draggedKeysFor(interactions: CanvasInteractions, hitIndex: Int): Set<Any> {
    val key = interactions.keyOf(hitIndex)
    val selection = interactions.selection ?: return setOf(key)
    if (selection.isSelected(key)) return selection.selectedKeys.toSet()
    selection.selectOnly(key)
    return setOf(key)
}

private fun rectBetween(a: Offset, b: Offset): Rect = Rect(
    left = min(a.x, b.x),
    top = min(a.y, b.y),
    right = max(a.x, b.x),
    bottom = max(a.y, b.y),
)

/**
 * Coasts the camera to a stop from [velocity], applying each animation step as a pan
 * delta so the camera's own clamping and coordinate handling still apply.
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
 * ChromeOS, and desktop mode — a canvas is one of the few Android UIs where a mouse
 * is a first-class input.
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
