package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect

/**
 * Receiver scope for a node's content.
 *
 * Reading [zoom] here makes the node recompose when magnification changes, which
 * is what zoom-dependent content wants and what everything else should avoid.
 */
@Stable
public interface NodeScope {
    /** Current canvas magnification. */
    public val zoom: Float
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
     */
    public fun <T> nodes(
        items: List<T>,
        bounds: (item: T) -> Rect,
        key: ((item: T) -> Any)? = null,
        content: @Composable NodeScope.(item: T) -> Unit,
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
)

/** Identity used when a caller declares nodes without supplying a key. */
internal data class DefaultNodeKey(val interval: Int, val index: Int)

internal class LazyCanvasScopeImpl : LazyCanvasScope {
    val intervals: MutableList<CanvasInterval> = mutableListOf()

    override fun node(
        key: Any,
        bounds: Rect,
        content: @Composable NodeScope.() -> Unit,
    ) {
        intervals += CanvasInterval(
            size = 1,
            key = { key },
            bounds = { bounds },
            content = { scope, _ -> scope.content() },
        )
    }

    override fun <T> nodes(
        items: List<T>,
        bounds: (item: T) -> Rect,
        key: ((item: T) -> Any)?,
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
