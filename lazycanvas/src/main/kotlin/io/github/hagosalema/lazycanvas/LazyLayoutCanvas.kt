package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayout
import androidx.compose.foundation.lazy.layout.LazyLayoutItemProvider
import androidx.compose.foundation.lazy.layout.LazyLayoutMeasurePolicy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

private val TopLeftOrigin = TransformOrigin(0f, 0f)

/**
 * The `LazyLayout`-backed twin of [LazyCanvas], with identical semantics.
 *
 * **This exists only to settle the M1 decision gate**: whether to build the
 * canvas on `LazyLayout` (composition reuse and prefetch, but
 * `@ExperimentalFoundationApi` — and one of its two overloads is already
 * deprecated, so the API is visibly churning) or on `SubcomposeLayout` (stable
 * public API, reuse via `SubcomposeSlotReusePolicy`, no prefetch).
 *
 * Whichever loses on measured frame timing gets deleted. Do not build on this.
 */
@ExperimentalLazyCanvasApi
@OptIn(ExperimentalFoundationApi::class)
@Composable
public fun LazyLayoutCanvas(
    modifier: Modifier = Modifier,
    state: CanvasState = rememberCanvasState(),
    content: LazyCanvasScope.() -> Unit,
) {
    val provider = CanvasItemProvider(LazyCanvasScopeImpl().apply(content).intervals)
    val holder = remember { SpatialIndexHolder() }
    val nodeScope = remember(state) { LazyLayoutNodeScope(state) }
    val itemProvider = remember(provider, nodeScope) {
        CanvasLazyLayoutItemProvider(provider, nodeScope)
    }

    LazyLayout(
        itemProvider = { itemProvider },
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                val currentZoom = state.zoom
                scaleX = currentZoom
                scaleY = currentZoom
                translationX = -state.offset.x * currentZoom
                translationY = -state.offset.y * currentZoom
                transformOrigin = TopLeftOrigin
            },
        measurePolicy = remember(state, provider) {
            LazyLayoutMeasurePolicy { constraints ->
                require(constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
                    "LazyLayoutCanvas needs bounded constraints, e.g. Modifier.fillMaxSize()."
                }
                val viewportWidth = constraints.maxWidth
                val viewportHeight = constraints.maxHeight
                state.updateViewportSize(IntSize(viewportWidth, viewportHeight))

                holder.ensureBuilt(provider)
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
                    val position = IntOffset(
                        bounds.left.roundToInt(),
                        bounds.top.roundToInt(),
                    )
                    val measurables = compose(itemIndex)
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
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
private class CanvasLazyLayoutItemProvider(
    private val provider: CanvasItemProvider,
    private val nodeScope: NodeScope,
) : LazyLayoutItemProvider {

    override val itemCount: Int get() = provider.itemCount

    override fun getKey(index: Int): Any = provider.key(index)

    @Composable
    override fun Item(index: Int, key: Any) {
        provider.Content(index, nodeScope)
    }
}

private class LazyLayoutNodeScope(private val state: CanvasState) : NodeScope {
    override val zoom: Float get() = state.zoom
}
