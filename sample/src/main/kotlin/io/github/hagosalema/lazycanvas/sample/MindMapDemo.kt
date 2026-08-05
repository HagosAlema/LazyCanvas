package io.github.hagosalema.lazycanvas.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.CanvasAccessibility
import io.github.hagosalema.lazycanvas.EdgeAnchor
import io.github.hagosalema.lazycanvas.EdgeRouting
import io.github.hagosalema.lazycanvas.LazyCanvas
import io.github.hagosalema.lazycanvas.NodeScope
import io.github.hagosalema.lazycanvas.rememberCanvasState
import io.github.hagosalema.lazycanvas.rememberSelectionState
import kotlinx.coroutines.flow.first
import kotlin.math.cos
import kotlin.math.sin

private data class MindNode(
    val id: String,
    val label: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val depth: Int,
) {
    val bounds: Rect get() = Rect(x, y, x + width, y + height)
}

private data class MindLink(val id: String, val from: String, val to: String, val depth: Int)

private val branches = listOf(
    "Culling" to listOf("Grid index", "Visible set"),
    "Level of detail" to listOf("Simplified", "Draw-only"),
    "Gestures" to listOf("Pan & fling", "Pinch zoom"),
    "Selection" to listOf("Tap", "Marquee"),
    "Edges" to listOf("Routing", "Hit-testing"),
    "Accessibility" to listOf("Actions", "Keyboard"),
)

private class MindMap(val nodes: List<MindNode>, val links: List<MindLink>)

/**
 * Radial layout: the root at the origin, branches on a circle, leaves further out.
 *
 * Everything is authored in dp and multiplied by [density], because canvas units are
 * pixels — a node sized in raw units is unreadably small on a high-density screen.
 */
private fun buildMindMap(density: Float): MindMap {
    val nodes = mutableListOf(
        MindNode("root", "LazyCanvas", -80f * density, -30f * density, 160f * density, 60f * density, depth = 0),
    )
    val links = mutableListOf<MindLink>()

    branches.forEachIndexed { index, (branch, leaves) ->
        val angle = (index.toFloat() / branches.size) * 2f * Math.PI.toFloat() - Math.PI.toFloat() / 2f
        val bx = (cos(angle) * 300f - 65f) * density
        val by = (sin(angle) * 230f - 24f) * density
        val branchId = "b$index"
        nodes += MindNode(branchId, branch, bx, by, 130f * density, 48f * density, depth = 1)
        links += MindLink("r$index", "root", branchId, depth = 1)

        leaves.forEachIndexed { leafIndex, leaf ->
            val spread = if (leafIndex == 0) -0.28f else 0.28f
            val lx = (cos(angle + spread) * 540f - 58f) * density
            val ly = (sin(angle + spread) * 400f - 20f) * density
            val leafId = "b$index-l$leafIndex"
            nodes += MindNode(leafId, leaf, lx, ly, 116f * density, 44f * density, depth = 2)
            links += MindLink("e$index-$leafIndex", branchId, leafId, depth = 2)
        }
    }
    return MindMap(nodes, links)
}

/**
 * A mind map: two edge sets with different routing, to show that routing is per-`edges()`
 * call rather than per-canvas. Branch edges curve; leaf edges are straight.
 */
@Composable
fun MindMapDemo(modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    val map = remember(density) { buildMindMap(density) }
    val state = rememberCanvasState(initialZoom = 0.7f, zoomRange = 0.15f..3f)
    val selection = rememberSelectionState()
    val sceneBounds = remember(map) {
        map.nodes.map { it.bounds }.reduce { acc, rect ->
            Rect(
                minOf(acc.left, rect.left),
                minOf(acc.top, rect.top),
                maxOf(acc.right, rect.right),
                maxOf(acc.bottom, rect.bottom),
            )
        }
    }

    // A radial layout centred on the origin is half off-screen if the camera starts
    // there, so frame the whole map once the viewport has been measured.
    LaunchedEffect(state) {
        snapshotFlow { state.viewportSize }.first { it.width > 0 }
        state.zoomToFit(sceneBounds, padding = 48f)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = "Two edge sets: curved for branches, straight for leaves.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyCanvas(
            modifier = Modifier.fillMaxSize(),
            state = state,
            selection = selection,
            accessibility = remember {
                CanvasAccessibility(
                    canvasLabel = "Mind map. " + CanvasAccessibility.DefaultCanvasLabel,
                    nodeLabel = { key -> map.nodes.firstOrNull { it.id == key }?.label },
                )
            },
        ) {
            nodes(items = map.nodes, bounds = { it.bounds }, key = { it.id }) { node ->
                MindNodeCard(node)
            }
            edges(
                items = map.links.filter { it.depth == 1 },
                from = { it.from },
                to = { it.to },
                key = { it.id },
                routing = EdgeRouting.Bezier,
                anchor = EdgeAnchor.Auto,
                color = { Color(0xFF4B5563) },
                strokeWidth = { 2.5f },
                scaleStrokeWithZoom = false,
            )
            edges(
                items = map.links.filter { it.depth == 2 },
                from = { it.from },
                to = { it.to },
                key = { it.id },
                routing = EdgeRouting.Straight,
                anchor = EdgeAnchor.Auto,
                color = { Color(0xFF9CA3AF) },
                strokeWidth = { 1.5f },
                scaleStrokeWithZoom = false,
            )
        }
    }
}

@Composable
private fun NodeScope.MindNodeCard(node: MindNode) {
    val fill = when (node.depth) {
        0 -> Color(0xFF3F3D56)
        1 -> Color(0xFF3F72AF)
        else -> Color(0xFF6C9A8B)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(if (node.depth == 0) 16.dp else 8.dp))
            .background(fill)
            .border(
                width = if (isSelected) 3.dp else 0.dp,
                color = if (isSelected) Color.White else Color.Transparent,
                shape = RoundedCornerShape(if (node.depth == 0) 16.dp else 8.dp),
            )
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = node.label,
            color = Color.White,
            textAlign = TextAlign.Center,
            style = if (node.depth == 0) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.labelMedium
            },
        )
    }
}
