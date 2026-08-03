package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/**
 * How many scrolled-out node compositions to retain for reuse. Reuse is what
 * keeps panning cheap: a node leaving the viewport hands its composition to the
 * next one entering, instead of being discarded and rebuilt.
 */
private const val MaxRetainedSlots = 32

private val TopLeftOrigin = TransformOrigin(0f, 0f)

/**
 * A virtualized, infinitely pannable and zoomable canvas.
 *
 * Only nodes intersecting the viewport are composed. Nodes declare canvas-space
 * bounds up front (see [LazyCanvasScope]), so the canvas can decide what to
 * compose by intersecting rects rather than by measuring content.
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
 * Panning and zooming re-run the measure pass (to recompute the visible set) but
 * do not re-measure individual nodes, whose constraints are unchanged.
 *
 * @param state camera position and magnification. Hoist it to drive the canvas
 *   programmatically, e.g. [CanvasState.animateZoomToFit].
 * @param gesturesEnabled pan, pinch-zoom, fling, double-tap-zoom, and wheel zoom.
 *   Turn off to drive the camera exclusively from code, or to supply your own
 *   input handling via [Modifier.canvasGestures].
 * @param content node declarations. Re-evaluated when the caller recomposes.
 */
@Composable
public fun LazyCanvas(
    modifier: Modifier = Modifier,
    state: CanvasState = rememberCanvasState(),
    gesturesEnabled: Boolean = true,
    content: LazyCanvasScope.() -> Unit,
) {
    val provider = CanvasItemProvider(LazyCanvasScopeImpl().apply(content).intervals)
    val holder = remember { SpatialIndexHolder() }
    val nodeScope = remember(state) { NodeScopeImpl(state) }
    val subcomposeState = remember {
        SubcomposeLayoutState(SubcomposeSlotReusePolicy(MaxRetainedSlots))
    }

    SubcomposeLayout(
        state = subcomposeState,
        modifier = modifier
            .clipToBounds()
            .canvasGestures(state, enabled = gesturesEnabled)
            .graphicsLayer {
                // Reading camera state here defers pan/zoom to the layer phase:
                // no recomposition, and no re-layout of node content.
                val currentZoom = state.zoom
                scaleX = currentZoom
                scaleY = currentZoom
                translationX = -state.offset.x * currentZoom
                translationY = -state.offset.y * currentZoom
                transformOrigin = TopLeftOrigin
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

        holder.ensureBuilt(provider)
        // Reading visibleCanvasRect subscribes this measure pass to the camera,
        // so panning and zooming recompute the visible set.
        holder.index.query(state.visibleCanvasRect, holder.visible)

        val visible = holder.visible
        val placeables = ArrayList<Placeable>(visible.size)
        val positions = ArrayList<IntOffset>(visible.size)

        for (n in 0 until visible.size) {
            val itemIndex = visible[n]
            val bounds = holder.index.boundsOf(itemIndex)
            val nodeConstraints = Constraints.fixed(
                width = bounds.width.roundToInt().coerceAtLeast(0),
                height = bounds.height.roundToInt().coerceAtLeast(0),
            )
            // Nodes are placed at canvas coordinates. All pan/zoom lives in the
            // layer transform above, in float precision, so rounding here can
            // never make panning judder.
            val position = IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt())

            val measurables = subcompose(provider.key(itemIndex)) {
                provider.Content(itemIndex, nodeScope)
            }
            for (m in measurables.indices) {
                placeables += measurables[m].measure(nodeConstraints)
                positions += position
            }
        }

        layout(viewportWidth, viewportHeight) {
            for (n in placeables.indices) {
                placeables[n].place(positions[n])
            }
        }
    }
}

/**
 * Holds the spatial index across recompositions and rebuilds it when the declared
 * content changes. Rebuilding is O(nodes), so it deliberately happens in the
 * measure pass on provider identity change rather than on every recomposition.
 */
internal class SpatialIndexHolder {
    val index: SpatialIndex = SpatialIndex()
    val visible: IndexBuffer = IndexBuffer()
    private var lastProvider: CanvasItemProvider? = null

    fun ensureBuilt(provider: CanvasItemProvider) {
        if (lastProvider !== provider) {
            index.rebuild(provider.itemCount, provider::bounds)
            lastProvider = provider
        }
    }
}

private class NodeScopeImpl(private val state: CanvasState) : NodeScope {
    override val zoom: Float get() = state.zoom
}
