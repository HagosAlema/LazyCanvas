package io.github.hagosalema.lazycanvas

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * How many scrolled-out node compositions to retain for reuse. Reuse is what keeps
 * panning cheap: a node leaving the viewport hands its composition to the next one
 * entering, instead of being discarded and rebuilt.
 */
private const val MaxRetainedSlots = 32

private val TopLeftOrigin = TransformOrigin(0f, 0f)

/** Neutral blue, so the marquee reads as a system affordance rather than brand colour. */
private val DefaultMarqueeColor = Color(0xFF3F72AF)

/**
 * Visible-edge count above which edges are batched into shared paths. Chosen from
 * measurement, not taste: see `drawEdges`.
 */
private const val MinEdgesToBatch = 64

/**
 * Once the node budget engages, it holds until the visible count drops to this fraction of
 * it. Pure hysteresis: the gap is what stops a pan from oscillating across the threshold.
 */
private const val BudgetReleaseFraction = 0.75f

/**
 * A virtualized, infinitely pannable and zoomable canvas.
 *
 * Only nodes intersecting the viewport are composed. Nodes declare canvas-space
 * bounds up front (see [LazyCanvasScope]), so the canvas can decide what to compose
 * by intersecting rects rather than by measuring content.
 *
 * ## Why zoom is cheap
 *
 * Magnification is a **draw-time layer transform**, not a re-layout. Nodes are
 * always measured at their canvas-space size, and the whole scene is scaled by one
 * layer. Three consequences, all good: zooming never re-measures the scene; text
 * and vectors are rendered at final resolution instead of being rasterized at 1×
 * and scaled up; and Compose inverts the layer transform for hit-testing, so
 * pointer input lands on the right node for free.
 *
 * The one thing this breaks is content that must *not* scale — selection handles,
 * labels. Those read [NodeScope.zoom] and counter-scale.
 *
 * Panning and zooming re-run the measure pass (to recompute the visible set) but do
 * not re-measure individual nodes, whose constraints are unchanged.
 *
 * ## Level of detail
 *
 * Zoomed out past [LodThresholds.drawOnlyBelow], nodes that supplied a
 * `placeholder` are drawn in a single batched pass and **not composed at all**.
 * Between that and [LodThresholds.simplifiedBelow] they compose with
 * [NodeScope.detail] reporting [NodeDetail.Simplified].
 *
 * @param state camera position and magnification. Hoist it to drive the canvas
 *   programmatically, e.g. [CanvasState.animateZoomToFit].
 * @param gesturesEnabled pan, pinch-zoom, fling, double-tap-zoom, and wheel zoom.
 *   Turn off to drive the camera exclusively from code, or to supply your own input
 *   handling via [Modifier.canvasGestures].
 * @param lod zoom levels at which nodes drop to cheaper rendering.
 * @param selection which nodes are selected. Supplying it enables tap-to-select and,
 *   with [dragMode], marquee selection. Nodes read [NodeScope.isSelected].
 * @param dragMode what a one-finger drag on empty canvas does.
 * @param onNodeDrag called while a node is dragged, with the canvas-space delta and
 *   the keys being moved — the whole selection when the dragged node is part of it.
 *   The canvas does **not** own node positions: it reports the delta and you update
 *   your own state, which is the only design that works when bounds come from your
 *   data. Supplying this is what enables node dragging.
 * @param onNodeDragEnd called once when a node drag finishes, for committing an undo
 *   step or persisting positions.
 * @param onEdgeTap called when a tap lands on an edge and not on a node. Nodes win
 *   ties: an edge running under a node is unreachable, which matches what the user
 *   sees.
 * @param edgeTapTolerance how close a tap must be to an edge, in screen pixels. A
 *   2px stroke is far too thin to hit reliably, so the target is widened.
 * @param accessibility describes the canvas to assistive technology and adds camera
 *   controls that are not gestures — the part that decides whether a screen-reader or
 *   keyboard user can reach content beyond the first viewport at all. Null leaves the
 *   canvas undescribed and gesture-only.
 * @param marqueeColor colour of the marquee rectangle.
 * @param content node declarations. Re-evaluated when the caller recomposes.
 */
@Composable
public fun LazyCanvas(
    modifier: Modifier = Modifier,
    state: CanvasState = rememberCanvasState(),
    gesturesEnabled: Boolean = true,
    lod: LodThresholds = LodThresholds(),
    selection: SelectionState? = null,
    dragMode: CanvasDragMode = CanvasDragMode.Pan,
    onNodeDrag: ((keys: Set<Any>, canvasDelta: Offset) -> Unit)? = null,
    onNodeDragEnd: (() -> Unit)? = null,
    onEdgeTap: ((edgeKey: Any) -> Unit)? = null,
    edgeTapTolerance: Float = 12f,
    accessibility: CanvasAccessibility? = null,
    marqueeColor: Color = DefaultMarqueeColor,
    content: LazyCanvasScope.() -> Unit,
) {
    val declared = LazyCanvasScopeImpl().apply(content)
    val provider = CanvasItemProvider(declared.intervals)
    val edgeProvider = EdgeProvider(declared.edgeIntervals)
    val holder = remember { CanvasMeasureHolder() }
    val subcomposeState = remember {
        SubcomposeLayoutState(SubcomposeSlotReusePolicy(MaxRetainedSlots))
    }
    val marquee = remember { MarqueeState() }

    // These are pointerInput keys, so they must be stable across recompositions:
    // a new identity restarts the gesture coroutine and drops the gesture in flight.
    // The caller's callbacks and drag mode change every recomposition, so they are
    // read through rememberUpdatedState rather than captured.
    val latestDragMode by rememberUpdatedState(dragMode)
    val latestOnNodeDrag by rememberUpdatedState(onNodeDrag)
    val latestOnNodeDragEnd by rememberUpdatedState(onNodeDragEnd)
    val latestOnEdgeTap by rememberUpdatedState(onEdgeTap)

    val interactions = remember(state, holder, selection, marquee) {
        CanvasInteractions(
            hitTest = { point -> holder.index.topmostAt(point.x, point.y) },
            keyOf = { index -> holder.keyOf(index) },
            keysIn = { rect -> holder.keysIn(rect) },
            selection = selection,
            marquee = marquee,
            edgeAt = { point, zoom ->
                // Tolerance is given in screen pixels, so it converts to canvas units
                // by dividing by zoom: a fixed screen target, whatever the camera does.
                holder.edgeAt(point, edgeTapTolerance / zoom)
                    ?.let { holder.edgeProvider?.key(it) }
            },
            onEdgeTap = { latestOnEdgeTap },
            dragMode = { latestDragMode },
            onNodeDrag = { latestOnNodeDrag },
            onNodeDragEnd = { latestOnNodeDragEnd },
        )
    }
    val flingSpec = remember {
        exponentialDecay<Offset>(
            frictionMultiplier = CanvasGestureDefaults.FlingFriction,
            absVelocityThreshold = CanvasGestureDefaults.FlingVelocityThreshold,
        )
    }

    // One scope per node rather than one shared instance, because isSelected is
    // per-node: a shared mutable scope would report whichever node was composed last.
    val makeContent: (Int) -> @Composable () -> Unit = { index ->
        val key = holder.keyOf(index)
        val scope = NodeScopeImpl(state, lod, key, selection)
        val nodeContent: @Composable () -> Unit = if (accessibility == null) {
            { provider.Content(index, scope) }
        } else {
            {
                // Only wrapped when accessibility is on, so the common path keeps one
                // layout node per node rather than two.
                Box(
                    Modifier.semantics {
                        accessibility.nodeLabel(key)?.let { contentDescription = it }
                        if (selection != null) selected = scope.isSelected
                    },
                ) {
                    provider.Content(index, scope)
                }
            }
        }
        nodeContent
    }

    SubcomposeLayout(
        state = subcomposeState,
        modifier = modifier
            .clipToBounds()
            .then(
                if (accessibility == null) {
                    Modifier
                } else {
                    Modifier.canvasAccessibility(state, accessibility)
                },
            )
            .canvasInput(
                state = state,
                enabled = gesturesEnabled,
                flingSpec = flingSpec,
                interactions = interactions,
            )
            .graphicsLayer {
                // Reading camera state here defers pan/zoom to the layer phase: no
                // recomposition, and no re-layout of node content.
                val currentZoom = state.zoom
                scaleX = currentZoom
                scaleY = currentZoom
                translationX = -state.offset.x * currentZoom
                translationY = -state.offset.y * currentZoom
                transformOrigin = TopLeftOrigin
            }
            // Placed after graphicsLayer so it draws inside the camera transform,
            // which means placeholders draw in canvas coordinates like nodes do.
            .drawBehind {
                drawEdges(holder, state.zoom)

                val drawOnly = holder.drawOnly
                if (drawOnly.size == 0) return@drawBehind
                // One scope, mutated per node: the whole point of the draw-only tier
                // is that thousands of nodes cost no allocations.
                val scope = holder.placeholderScope(this)
                for (n in 0 until drawOnly.size) {
                    val itemIndex = drawOnly[n]
                    scope.moveTo(
                        left = holder.index.leftOf(itemIndex),
                        top = holder.index.topOf(itemIndex),
                        width = holder.index.widthOf(itemIndex),
                        height = holder.index.heightOf(itemIndex),
                    )
                    provider.drawPlaceholder(scope, itemIndex)
                }
            }
            // On top of the nodes, and inside the camera transform so the rectangle
            // tracks the content it is selecting.
            .drawWithContent {
                drawContent()
                val rect = marquee.rect ?: return@drawWithContent
                // Stroke width is divided by zoom so the outline stays one physical
                // pixel wide however far in or out the camera is.
                val strokeWidth = 1.5f / state.zoom
                drawRect(
                    color = marqueeColor.copy(alpha = 0.15f),
                    topLeft = rect.topLeft,
                    size = rect.size,
                )
                drawRect(
                    color = marqueeColor,
                    topLeft = rect.topLeft,
                    size = rect.size,
                    style = Stroke(width = strokeWidth),
                )
            },
    ) { constraints ->
        require(constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            "LazyCanvas needs bounded constraints: it fills a viewport and cannot " +
                "size itself to its (unbounded) content. Give it a size, e.g. " +
                "Modifier.fillMaxSize()."
        }

        val viewportWidth = constraints.maxWidth
        val viewportHeight = constraints.maxHeight
        state.updateViewportSize(IntSize(viewportWidth, viewportHeight))

        holder.ensureBuilt(provider, edgeProvider)
        // Reading visibleCanvasRect subscribes this measure pass to the camera, so
        // panning and zooming recompute the visible set.
        val visibleRect = state.visibleCanvasRect
        holder.index.query(visibleRect, holder.visible)
        holder.cullEdges(visibleRect)

        val visible = holder.visible
        // Either trigger drops to draw-only: too far out to read, or too many nodes to
        // afford. The second is what makes mid zoom survivable — see LodThresholds.
        //
        // The budget latches, with a lower release point than engage point. Without that
        // hysteresis a pan that nudges the visible count back and forth across the
        // threshold tears down and rebuilds hundreds of compositions every few frames,
        // which measured *worse* than never engaging at all (P90 29.4ms against 23.3ms).
        val budget = lod.maxComposedNodes
        holder.budgetEngaged = when {
            visible.size > budget -> true
            holder.budgetEngaged -> visible.size > budget * BudgetReleaseFraction
            else -> false
        }
        val drawOnlyTier = state.zoom < lod.drawOnlyBelow || holder.budgetEngaged
        holder.drawOnly.clear()
        holder.beginPlacement(visible.size)

        for (n in 0 until visible.size) {
            val itemIndex = visible[n]

            if (drawOnlyTier && provider.hasPlaceholder(itemIndex)) {
                // Not composed at all — the draw pass above renders it.
                holder.drawOnly.add(itemIndex)
                continue
            }

            val nodeConstraints = Constraints.fixed(
                width = holder.index.widthOf(itemIndex).roundToInt().coerceAtLeast(0),
                height = holder.index.heightOf(itemIndex).roundToInt().coerceAtLeast(0),
            )
            // Nodes are placed at canvas coordinates. All pan/zoom lives in the
            // layer transform above, in float precision, so rounding here can never
            // make panning judder.
            val x = holder.index.leftOf(itemIndex).roundToInt()
            val y = holder.index.topOf(itemIndex).roundToInt()

            val measurables = subcompose(
                slotId = holder.keyOf(itemIndex),
                content = holder.contentOf(itemIndex, makeContent),
            )
            for (m in measurables.indices) {
                holder.addPlacement(measurables[m].measure(nodeConstraints), x, y)
            }
        }

        layout(viewportWidth, viewportHeight) {
            for (n in 0 until holder.placementCount) {
                holder.placeableAt(n).place(IntOffset(holder.xAt(n), holder.yAt(n)))
            }
        }
    }
}

/**
 * Per-canvas scratch space that survives recomposition.
 *
 * Everything here exists to keep the measure pass allocation-free: it runs on every
 * frame of every pan, so a fresh `ArrayList` per frame is 60+ garbage lists a second
 * at exactly the moment the frame budget is tightest.
 */
internal class CanvasMeasureHolder {
    val index: SpatialIndex = SpatialIndex()
    val visible: IndexBuffer = IndexBuffer()

    /** Visible nodes in the draw-only tier, consumed by the draw pass. */
    val drawOnly: IndexBuffer = IndexBuffer()

    private var lastProvider: CanvasItemProvider? = null

    /** Latched state of the node budget; see the hysteresis note in the measure block. */
    var budgetEngaged: Boolean = false

    /** Node key to node index, so edges can resolve their endpoints. */
    private var keyToIndex: HashMap<Any, Int> = HashMap()

    var edgeProvider: EdgeProvider? = null
        private set
    var edgeGeometry: EdgeGeometry? = null
        private set

    /** Visible edges, recomputed per frame; edge geometry itself is cached. */
    val visibleEdges: IndexBuffer = IndexBuffer()

    /** Reused across edges and frames so drawing a graph does not allocate per edge. */
    val edgePath: Path = Path()

    /**
     * Resolves every edge's endpoints and bounds. Done on rebuild rather than per
     * frame: endpoints only move when node positions do, and node positions only move
     * when the caller recomposes.
     */
    fun buildEdges(edges: EdgeProvider) {
        edgeProvider = edges
        if (edges.edgeCount == 0) {
            edgeGeometry = null
            return
        }
        val geometry = EdgeGeometry(edges.edgeCount)
        for (edge in 0 until edges.edgeCount) {
            val sourceIndex = keyToIndex[edges.from(edge)]
            val targetIndex = keyToIndex[edges.to(edge)]
            // Dangling endpoints are skipped, not fatal: graph data routinely outlives
            // the nodes it points at.
            if (sourceIndex == null || targetIndex == null) continue

            val sourceRect = index.boundsOf(sourceIndex)
            val targetRect = index.boundsOf(targetIndex)
            val anchor = edges.anchor(edge)
            val a = anchorPoint(sourceRect, targetRect.center, anchor)
            val b = anchorPoint(targetRect, sourceRect.center, anchor)
            geometry.set(edge, a, b, edges.routing(edge))
        }
        edgeGeometry = geometry
    }

    /** Fills [visibleEdges] with the edges whose bounds intersect [rect]. */
    fun cullEdges(rect: Rect) {
        visibleEdges.clear()
        val geometry = edgeGeometry ?: return
        val edges = edgeProvider ?: return
        for (edge in 0 until edges.edgeCount) {
            if (!geometry.resolved[edge]) continue
            if (geometry.intersects(edge, rect)) visibleEdges.add(edge)
        }
    }

    /** The topmost visible edge within [tolerance] canvas units of [point], or null. */
    fun edgeAt(point: Offset, tolerance: Float): Int? {
        val geometry = edgeGeometry ?: return null
        val edges = edgeProvider ?: return null
        var best: Int? = null
        var bestDistance = tolerance
        for (n in 0 until visibleEdges.size) {
            val edge = visibleEdges[n]
            val distance = distanceToEdge(
                point,
                geometry.start(edge),
                geometry.end(edge),
                edges.routing(edge),
            )
            if (distance <= bestDistance) {
                bestDistance = distance
                best = edge
            }
        }
        return best
    }

    /**
     * Node keys, resolved once per rebuild rather than per frame. `subcompose`
     * needs an `Any` slot id, so an `Int` key would box on every visible node on
     * every frame.
     */
    private var keys: Array<Any?> = emptyArray()

    /**
     * Per-node content lambdas, cached so each slot keeps receiving the *same*
     * lambda instance across frames.
     *
     * This is load-bearing, not a micro-optimisation. `SubcomposeLayout` compares
     * the content lambda by identity and re-runs the slot's composition when it
     * differs, so allocating `{ provider.Content(i, scope) }` inside the measure
     * pass — which runs on every frame of every pan — recomposed every visible node
     * on every frame. Measured at ~0.11ms per visible node per frame before this
     * cache; see DEVELOPMENT_PLAN.md §6.3.
     */
    private var contents: Array<(@Composable () -> Unit)?> = emptyArray()

    private var placeables: Array<Placeable?> = arrayOfNulls(64)
    private var xs = IntArray(64)
    private var ys = IntArray(64)

    var placementCount: Int = 0
        private set

    fun ensureBuilt(provider: CanvasItemProvider, edges: EdgeProvider) {
        if (lastProvider !== provider) {
            index.rebuild(provider.itemCount) { provider.bounds(it) }
            keys = Array(provider.itemCount) { provider.key(it) }
            keyToIndex = HashMap(provider.itemCount)
            for (i in 0 until provider.itemCount) {
                keyToIndex[keys[i] ?: i] = i
            }
            // The cached lambdas close over the previous provider, so they must go
            // when it does — otherwise nodes would render stale content.
            contents = arrayOfNulls(provider.itemCount)
            lastProvider = provider
            buildEdges(edges)
        }
    }

    fun keyOf(index: Int): Any = keys[index] ?: index

    /** A stable content lambda for [index]. Created on first use, reused thereafter. */
    fun contentOf(index: Int, factory: (Int) -> @Composable () -> Unit): @Composable () -> Unit {
        contents[index]?.let { return it }
        return factory(index).also { contents[index] = it }
    }

    /** Keys of every node intersecting [rect]. Used to resolve a completed marquee. */
    fun keysIn(rect: Rect): List<Any> {
        val hits = IndexBuffer()
        index.query(rect, hits)
        return List(hits.size) { keyOf(hits[it]) }
    }

    fun beginPlacement(expected: Int) {
        placementCount = 0
        if (placeables.size < expected) {
            placeables = arrayOfNulls(expected)
            xs = IntArray(expected)
            ys = IntArray(expected)
        }
    }

    fun addPlacement(placeable: Placeable, x: Int, y: Int) {
        if (placementCount == placeables.size) {
            // A slot can emit more than one measurable, so the visible count is a
            // lower bound rather than a cap.
            placeables = placeables.copyOf(placementCount * 2)
            xs = xs.copyOf(placementCount * 2)
            ys = ys.copyOf(placementCount * 2)
        }
        placeables[placementCount] = placeable
        xs[placementCount] = x
        ys[placementCount] = y
        placementCount++
    }

    fun placeableAt(slot: Int): Placeable = placeables[slot]!!
    fun xAt(slot: Int): Int = xs[slot]
    fun yAt(slot: Int): Int = ys[slot]

    private var placeholderScope: MutableNodeDrawScope? = null

    /** The single placeholder scope for this canvas, rebound to [delegate] per draw. */
    fun placeholderScope(delegate: DrawScope): MutableNodeDrawScope {
        val existing = placeholderScope
        if (existing != null && existing.isDelegatingTo(delegate)) return existing
        return MutableNodeDrawScope(delegate).also { placeholderScope = it }
    }
}

/**
 * A [NodeDrawScope] whose geometry is moved from node to node during one draw pass,
 * so drawing N placeholders allocates one scope rather than N.
 */
internal class MutableNodeDrawScope(
    private val delegate: DrawScope,
) : NodeDrawScope, DrawScope by delegate {

    override var left: Float = 0f
        private set
    override var top: Float = 0f
        private set
    override var width: Float = 0f
        private set
    override var height: Float = 0f
        private set

    fun moveTo(left: Float, top: Float, width: Float, height: Float) {
        this.left = left
        this.top = top
        this.width = width
        this.height = height
    }

    fun isDelegatingTo(candidate: DrawScope): Boolean = delegate === candidate
}

/**
 * Draws every visible edge, accumulating consecutive edges that share a colour and width
 * into **one** path and therefore one draw call.
 *
 * This is the difference between "one draw pass" and "one draw call". Previously each edge
 * built its own path and issued its own `drawPath`; at mid zoom that is several hundred
 * draw calls per frame, which measured as the single worst case in the whole benchmark
 * suite. Style comes from the `edges()` interval, so in practice every edge in a run shares
 * one — the batch flushes only where the caller actually changed style, and a uniform graph
 * costs exactly one call.
 *
 * Run-length batching rather than grouping into buckets, because it needs no map, no
 * sorting, and no allocation, and edges are already visited in declaration order.
 */
private fun DrawScope.drawEdges(holder: CanvasMeasureHolder, zoom: Float) {
    val edges = holder.edgeProvider ?: return
    val geometry = holder.edgeGeometry ?: return
    val visible = holder.visibleEdges
    if (visible.size == 0) return

    // Batching is not free: one path spanning many widely-spread edges has enormous
    // bounds, and when only a handful of edges are visible that measured *worse* than a
    // draw call each (at 1x zoom, ~1.2ms at P50). Above this count the amortisation wins
    // decisively — the 10,000-node case improved ~1.7ms at P90. So the count decides.
    if (visible.size < MinEdgesToBatch) {
        drawEdgesIndividually(holder, zoom)
        return
    }

    val path = holder.edgePath
    path.reset()

    var batchColor = Color.Unspecified
    var batchWidth = Float.NaN
    var batchStroke: Stroke? = null
    var batched = 0

    for (n in 0 until visible.size) {
        val edge = visible[n]
        val color = edges.color(edge)
        val declaredWidth = edges.strokeWidth(edge)
        // A stroke that should stay one width on screen has to shrink in canvas units as
        // the camera zooms in, because the whole scene is scaled by the layer.
        val width = if (edges.scaleStroke(edge)) declaredWidth else declaredWidth / zoom

        if (batched > 0 && (color != batchColor || width != batchWidth)) {
            drawPath(path = path, color = batchColor, style = batchStroke!!)
            path.reset()
            batched = 0
        }
        if (batched == 0) {
            batchColor = color
            batchWidth = width
            batchStroke = Stroke(width = width)
        }

        appendEdgePath(path, geometry.start(edge), geometry.end(edge), edges.routing(edge))
        batched++
    }

    if (batched > 0) {
        drawPath(path = path, color = batchColor, style = batchStroke!!)
    }
}

/**
 * One path and one draw call per edge. Cheaper than batching when few edges are visible,
 * because each path's bounds stay tight to its own edge.
 */
private fun DrawScope.drawEdgesIndividually(holder: CanvasMeasureHolder, zoom: Float) {
    val edges = holder.edgeProvider ?: return
    val geometry = holder.edgeGeometry ?: return
    val visible = holder.visibleEdges
    val path = holder.edgePath
    var stroke: Stroke? = null
    var strokeWidth = Float.NaN

    for (n in 0 until visible.size) {
        val edge = visible[n]
        path.reset()
        appendEdgePath(path, geometry.start(edge), geometry.end(edge), edges.routing(edge))

        val declaredWidth = edges.strokeWidth(edge)
        val width = if (edges.scaleStroke(edge)) declaredWidth else declaredWidth / zoom
        if (stroke == null || width != strokeWidth) {
            stroke = Stroke(width = width)
            strokeWidth = width
        }
        drawPath(path = path, color = edges.color(edge), style = stroke)
    }
}

private class NodeScopeImpl(
    private val state: CanvasState,
    private val lod: LodThresholds,
    private val key: Any,
    private val selection: SelectionState?,
) : NodeScope {
    override val zoom: Float get() = state.zoom

    override val detail: NodeDetail
        get() = if (state.zoom < lod.simplifiedBelow) NodeDetail.Simplified else NodeDetail.Full

    override val isSelected: Boolean get() = selection?.isSelected(key) ?: false
}
