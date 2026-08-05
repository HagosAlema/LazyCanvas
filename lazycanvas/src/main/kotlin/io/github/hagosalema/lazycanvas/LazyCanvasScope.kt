package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * How much detail a node should render, derived from the current zoom.
 *
 * The third tier — not composing the node at all — cannot appear here, because a
 * node in that tier has no composition to ask. See the `placeholder` parameter on
 * [LazyCanvasScope.nodes].
 */
public enum class NodeDetail {
    /** Interactive size. Render everything. */
    Full,

    /** Small on screen. Drop text, icons, and anything that won't read. */
    Simplified,
}

/**
 * Receiver scope for a node's content.
 *
 * Reading [zoom] or [detail] here makes the node recompose when magnification
 * changes, which is what zoom-dependent content wants and what everything else
 * should avoid.
 */
@Stable
public interface NodeScope {
    /** Current canvas magnification. */
    public val zoom: Float

    /** How much detail to render at the current [zoom]. */
    public val detail: NodeDetail

    /**
     * Whether this node is in the canvas's [SelectionState]. Always false when the
     * canvas was given no selection.
     */
    public val isSelected: Boolean
}

/**
 * Draw scope for a node's placeholder, carrying the node's canvas-space geometry.
 *
 * Coordinates are canvas-space, matching how composed nodes are positioned — draw
 * into the rect described here, not at the origin.
 *
 * The geometry is exposed as primitives rather than a [Rect] on purpose. The
 * draw-only tier can render thousands of nodes per frame, and a `Rect` per node per
 * frame is hundreds of kilobytes of garbage a second at exactly the moment the frame
 * budget is tightest. `Offset` and `Size` are inline value classes, so
 * `drawRect(color, Offset(left, top), Size(width, height))` allocates nothing.
 */
public interface NodeDrawScope : DrawScope {
    /** Canvas-space left edge of the node. */
    public val left: Float

    /** Canvas-space top edge of the node. */
    public val top: Float

    /** Canvas-space width of the node. */
    public val width: Float

    /** Canvas-space height of the node. */
    public val height: Float

    /** Convenience view of the node's bounds. Allocates; prefer the primitives above. */
    public val bounds: Rect get() = Rect(left, top, left + width, top + height)
}

/**
 * Zoom levels at which nodes drop to cheaper rendering.
 *
 * @param simplifiedBelow below this zoom, [NodeScope.detail] reports
 *   [NodeDetail.Simplified].
 * @param drawOnlyBelow below this zoom, nodes that supplied a `placeholder` are
 *   **not composed at all** and are drawn in one batched pass instead. This is the
 *   single largest performance lever the canvas has: composition, not drawing, is
 *   what makes large scenes janky, and at low zoom the difference is invisible.
 * @param maxComposedNodes when more than this many nodes are visible, the draw-only tier
 *   engages regardless of zoom.
 *
 *   Zoom is only a *proxy* for how much work a frame costs; the node count is the work
 *   itself. Benchmarking found the worst case was neither the closest nor the widest view
 *   but the middle — a few hundred composed nodes, which is where the per-node cost
 *   (~0.024ms each, measured) adds up to more than the frame budget while the zoom
 *   thresholds still say "compose". This bounds that directly.
 *
 *   It engages for a whole frame rather than composing the first N, so the scene stays
 *   visually consistent, and only affects nodes that supplied a `placeholder` — a node
 *   with nothing cheap to draw is never dropped. It also latches, releasing only once the
 *   count falls appreciably below the budget, because a threshold that a pan can oscillate
 *   across costs more than it saves.
 *
 *   Measured on the reference device at mid zoom: firmly engaged, P90 frame overrun was
 *   7.75ms against 23.25ms with the budget off — the largest single win of the project.
 *   The default is set well below the counts that produced those numbers so that it
 *   engages decisively rather than hovering.
 */
@Immutable
public class LodThresholds(
    public val simplifiedBelow: Float = 0.6f,
    public val drawOnlyBelow: Float = 0.25f,
    public val maxComposedNodes: Int = 128,
) {
    init {
        require(drawOnlyBelow <= simplifiedBelow) {
            "drawOnlyBelow ($drawOnlyBelow) must not exceed simplifiedBelow " +
                "($simplifiedBelow): a node cannot be draw-only without also being simplified"
        }
        require(maxComposedNodes > 0) {
            "maxComposedNodes must be positive but was $maxComposedNodes"
        }
    }

    /** Equal when every threshold matches. */
    override fun equals(other: Any?): Boolean =
        other is LodThresholds &&
            other.simplifiedBelow == simplifiedBelow &&
            other.drawOnlyBelow == drawOnlyBelow &&
            other.maxComposedNodes == maxComposedNodes

    /** Consistent with [equals]. */
    override fun hashCode(): Int {
        var result = simplifiedBelow.hashCode()
        result = 31 * result + drawOnlyBelow.hashCode()
        result = 31 * result + maxComposedNodes
        return result
    }

    /** All thresholds, for logging and debugging. */
    override fun toString(): String =
        "LodThresholds(simplifiedBelow=$simplifiedBelow, drawOnlyBelow=$drawOnlyBelow, " +
            "maxComposedNodes=$maxComposedNodes)"
}

/**
 * Receiver scope for declaring `LazyCanvas` content.
 *
 * Nodes declare their **canvas-space bounds up front**, which is what makes
 * culling possible without measuring: the canvas can decide what to compose by
 * intersecting rects, before any content exists. This is workable in practice
 * because a node's position and size are already application state — that is
 * exactly what dragging a node mutates.
 */
public interface LazyCanvasScope {
    /**
     * Declares a single node.
     *
     * @param key stable identity for this node, used for composition reuse.
     *   Must be unique within the canvas.
     * @param bounds canvas-space rect the node occupies. Must have positive
     *   width and height, or the node can never intersect the viewport.
     */
    public fun node(
        key: Any,
        bounds: Rect,
        placeholder: (NodeDrawScope.() -> Unit)? = null,
        content: @Composable NodeScope.() -> Unit,
    )

    /**
     * Declares one node per item in [items].
     *
     * The item list and the lambdas are stored as-is; no per-item object is
     * allocated, so declaring 10,000 nodes costs one interval, not 10,000
     * descriptors.
     *
     * @param bounds canvas-space rect for an item.
     * @param key stable identity for an item. Strongly recommended — without it
     *   nodes are keyed by position, so inserting or reordering items throws away
     *   composition state for everything after the insertion point.
     * @param placeholder draws the item when zoomed out past
     *   [LodThresholds.drawOnlyBelow], in place of composing it. See [NodeDrawScope]
     *   for the geometry it receives. Supplying this is what opts a node into the
     *   draw-only tier — without it, the node keeps being composed at every zoom,
     *   which is correct but slower.
     */
    public fun <T> nodes(
        items: List<T>,
        bounds: (item: T) -> Rect,
        key: ((item: T) -> Any)? = null,
        placeholder: (NodeDrawScope.(item: T) -> Unit)? = null,
        content: @Composable NodeScope.(item: T) -> Unit,
    )

    /**
     * Declares connections between nodes, drawn beneath them.
     *
     * Edges are **drawn, never composed** — a graph's edges outnumber its nodes, and a
     * composable per edge would spend the frame budget on things that are only ever a
     * stroke. They are batched into one draw pass and culled by their own bounds,
     * which correctly keeps an edge whose endpoints are both offscreen but whose curve
     * crosses the viewport.
     *
     * Endpoints are node **keys**, resolved against the nodes declared in this same
     * canvas. An edge referring to a key that no node claims is skipped rather than
     * throwing, since graph data routinely outlives the nodes it points at.
     *
     * @param from key of the source node.
     * @param to key of the target node.
     * @param key stable identity for the edge, used by [LazyCanvas]'s `onEdgeTap`.
     *   Defaults to positional identity.
     * @param routing how the edge gets from one node to the other.
     * @param anchor where on the nodes the edge attaches.
     * @param strokeWidth stroke width in canvas units.
     * @param scaleStrokeWithZoom when true (the default) the stroke scales with the
     *   camera, like everything else on the canvas. Pass false for a hairline that
     *   stays one width on screen at every zoom level.
     */
    public fun <E> edges(
        items: List<E>,
        from: (edge: E) -> Any,
        to: (edge: E) -> Any,
        key: ((edge: E) -> Any)? = null,
        routing: EdgeRouting = EdgeRouting.Bezier,
        anchor: EdgeAnchor = EdgeAnchor.Auto,
        color: (edge: E) -> Color = { DefaultEdgeColor },
        strokeWidth: (edge: E) -> Float = { 2f },
        scaleStrokeWithZoom: Boolean = true,
    )
}

/**
 * A contiguous run of nodes sharing one set of lambdas — the canvas equivalent of
 * a lazy list interval. Indices within an interval are *local*; the provider maps
 * global indices onto them.
 */
internal class CanvasInterval(
    val size: Int,
    val key: (localIndex: Int) -> Any,
    val bounds: (localIndex: Int) -> Rect,
    /**
     * The scope is a parameter rather than a receiver: a receiver-typed property
     * can't be invoked through a qualified reference like `interval.content(i)`,
     * so the public API's `NodeScope.(T) -> Unit` is adapted to this shape once,
     * here, instead of at every call site.
     */
    val content: @Composable (scope: NodeScope, localIndex: Int) -> Unit,
    /** Null when the caller did not opt this run into the draw-only tier. */
    val placeholder: (NodeDrawScope.(localIndex: Int) -> Unit)? = null,
)

/** Identity used when a caller declares nodes without supplying a key. */
internal data class DefaultNodeKey(val interval: Int, val index: Int)

/** Identity used when a caller declares edges without supplying a key. */
internal data class DefaultEdgeKey(val interval: Int, val index: Int)

internal class LazyCanvasScopeImpl : LazyCanvasScope {
    val intervals: MutableList<CanvasInterval> = mutableListOf()
    val edgeIntervals: MutableList<EdgeInterval> = mutableListOf()

    override fun <E> edges(
        items: List<E>,
        from: (edge: E) -> Any,
        to: (edge: E) -> Any,
        key: ((edge: E) -> Any)?,
        routing: EdgeRouting,
        anchor: EdgeAnchor,
        color: (edge: E) -> Color,
        strokeWidth: (edge: E) -> Float,
        scaleStrokeWithZoom: Boolean,
    ) {
        val intervalIndex = edgeIntervals.size
        edgeIntervals += EdgeInterval(
            size = items.size,
            key = if (key != null) {
                { local -> key(items[local]) }
            } else {
                { local -> DefaultEdgeKey(intervalIndex, local) }
            },
            from = { local -> from(items[local]) },
            to = { local -> to(items[local]) },
            routing = routing,
            anchor = anchor,
            color = { local -> color(items[local]) },
            strokeWidth = { local -> strokeWidth(items[local]) },
            scaleStrokeWithZoom = scaleStrokeWithZoom,
        )
    }

    override fun node(
        key: Any,
        bounds: Rect,
        placeholder: (NodeDrawScope.() -> Unit)?,
        content: @Composable NodeScope.() -> Unit,
    ) {
        intervals += CanvasInterval(
            size = 1,
            key = { key },
            bounds = { bounds },
            content = { scope, _ -> scope.content() },
            placeholder = placeholder?.let { draw -> { _ -> draw() } },
        )
    }

    override fun <T> nodes(
        items: List<T>,
        bounds: (item: T) -> Rect,
        key: ((item: T) -> Any)?,
        placeholder: (NodeDrawScope.(item: T) -> Unit)?,
        content: @Composable NodeScope.(item: T) -> Unit,
    ) {
        val intervalIndex = intervals.size
        intervals += CanvasInterval(
            size = items.size,
            key = if (key != null) {
                { local -> key(items[local]) }
            } else {
                { local -> DefaultNodeKey(intervalIndex, local) }
            },
            bounds = { local -> bounds(items[local]) },
            content = { scope, local -> scope.content(items[local]) },
            placeholder = placeholder?.let { draw ->
                { local -> draw(items[local]) }
            },
        )
    }
}

/**
 * Flattens intervals into one global index space, so the measure pass can talk
 * about "node 4,271" without caring which `nodes()` call it came from.
 */
internal class CanvasItemProvider(private val intervals: List<CanvasInterval>) {

    /** Global index at which each interval starts. */
    private val starts = IntArray(intervals.size)

    val itemCount: Int

    init {
        var total = 0
        intervals.forEachIndexed { i, interval ->
            starts[i] = total
            total += interval.size
        }
        itemCount = total
    }

    fun key(index: Int): Any {
        val interval = intervalOf(index)
        return intervals[interval].key(index - starts[interval])
    }

    fun bounds(index: Int): Rect {
        val interval = intervalOf(index)
        return intervals[interval].bounds(index - starts[interval])
    }

    @Composable
    fun Content(index: Int, scope: NodeScope) {
        val interval = intervalOf(index)
        intervals[interval].content(scope, index - starts[interval])
    }

    /** True when [index] opted into the draw-only tier by supplying a placeholder. */
    fun hasPlaceholder(index: Int): Boolean =
        intervals[intervalOf(index)].placeholder != null

    /** Draws [index]'s placeholder into [drawScope]. Caller must check [hasPlaceholder]. */
    fun drawPlaceholder(drawScope: NodeDrawScope, index: Int) {
        val interval = intervalOf(index)
        val placeholder = intervals[interval].placeholder ?: return
        drawScope.placeholder(index - starts[interval])
    }

    /** Index of the interval owning this global [index]. */
    private fun intervalOf(index: Int): Int {
        require(index in 0 until itemCount) {
            "index $index out of bounds for itemCount $itemCount"
        }
        // Binary search for the last start <= index.
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (starts[mid] <= index) low = mid else high = mid - 1
        }
        return low
    }
}
