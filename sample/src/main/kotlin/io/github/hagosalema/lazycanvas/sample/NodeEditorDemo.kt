package io.github.hagosalema.lazycanvas.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.CanvasAccessibility
import io.github.hagosalema.lazycanvas.CanvasDragMode
import io.github.hagosalema.lazycanvas.EdgeAnchor
import io.github.hagosalema.lazycanvas.EdgeRouting
import io.github.hagosalema.lazycanvas.LazyCanvas
import io.github.hagosalema.lazycanvas.NodeDetail
import io.github.hagosalema.lazycanvas.NodeScope
import io.github.hagosalema.lazycanvas.rememberCanvasState
import io.github.hagosalema.lazycanvas.rememberSelectionState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// Canvas units are *pixels*, not dp. A node sized in raw units is tiny on a
// high-density screen — 96 units is ~27dp at 3.5x — and its text gets clipped. So the
// layout is authored in dp and scaled by density when the model is built.
private const val NodeWidthDp = 150f
private const val NodeHeightDp = 68f

private data class EditorNode(
    val id: String,
    val title: String,
    val subtitle: String,
    val accent: Color,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    val bounds: Rect get() = Rect(x, y, x + width, y + height)
}

private data class EditorLink(val id: String, val from: String, val to: String)

/** Positions in dp, scaled to canvas units (pixels) by [density]. */
private fun pipelineNodes(density: Float): List<EditorNode> = listOf(
    Triple("source", "Camera", "source") to (0f to 130f),
    Triple("decode", "Decode", "transform") to (210f to 30f),
    Triple("meta", "Read EXIF", "transform") to (210f to 240f),
    Triple("filter", "Colour grade", "effect") to (420f to 30f),
    Triple("overlay", "Overlay", "effect") to (420f to 240f),
    Triple("encode", "Encode", "transform") to (630f to 130f),
    Triple("sink", "File", "sink") to (840f to 130f),
).map { (meta, position) ->
    val (id, title, subtitle) = meta
    val accent = when (subtitle) {
        "source" -> Color(0xFF3F72AF)
        "effect" -> Color(0xFFDD7373)
        "sink" -> Color(0xFF7C6BA8)
        else -> Color(0xFF6C9A8B)
    }
    EditorNode(
        id = id,
        title = title,
        subtitle = subtitle,
        accent = accent,
        x = position.first * density,
        y = position.second * density,
        width = NodeWidthDp * density,
        height = NodeHeightDp * density,
    )
}

private val pipelineLinks = listOf(
    EditorLink("l1", "source", "decode"),
    EditorLink("l2", "source", "meta"),
    EditorLink("l3", "decode", "filter"),
    EditorLink("l4", "meta", "overlay"),
    EditorLink("l5", "filter", "encode"),
    EditorLink("l6", "overlay", "encode"),
    EditorLink("l7", "encode", "sink"),
)

/**
 * A node-graph editor: drag nodes, select them, tap an edge.
 *
 * This is the shape of app LazyCanvas exists for, so it exercises the parts that only
 * matter in a real editor — bezier edges anchored to node borders, dragging a
 * multi-selection, and edges that answer taps.
 */
@Composable
fun NodeEditorDemo(modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    val nodes = remember(density) { pipelineNodes(density).toMutableStateList() }
    val state = rememberCanvasState(initialZoom = 1f, zoomRange = 0.2f..3f)
    val selection = rememberSelectionState()
    var dragMode by remember { mutableStateOf(CanvasDragMode.Pan) }
    var status by remember { mutableStateOf("Drag a node, or tap an edge.") }
    val scope = rememberCoroutineScope()

    val sceneBounds = remember(nodes.toList()) {
        nodes.map { it.bounds }.reduce { acc, rect ->
            Rect(
                minOf(acc.left, rect.left),
                minOf(acc.top, rect.top),
                maxOf(acc.right, rect.right),
                maxOf(acc.bottom, rect.bottom),
            )
        }
    }

    // Centre the graph at 1x rather than fitting it. An editor wants nodes at working
    // size, and fitting a wide graph onto a phone drops the zoom below the Simplified
    // threshold, hiding exactly the detail this demo exists to show — "Fit graph" is one
    // tap away. Waits for a measured viewport, since centreOn needs one.
    LaunchedEffect(state) {
        snapshotFlow { state.viewportSize }.first { it.width > 0 }
        state.centerOn(sceneBounds.center)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = status,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = { scope.launch { state.animateZoomToFit(sceneBounds, padding = 48f) } }) {
                Text("Fit graph")
            }
            Button(
                onClick = {
                    dragMode = if (dragMode == CanvasDragMode.Pan) {
                        CanvasDragMode.Marquee
                    } else {
                        CanvasDragMode.Pan
                    }
                },
            ) {
                Text(if (dragMode == CanvasDragMode.Pan) "Drag: pan" else "Drag: select")
            }
            Button(onClick = { selection.clear() }) { Text("Deselect") }
        }

        LazyCanvas(
            modifier = Modifier.fillMaxSize(),
            state = state,
            selection = selection,
            dragMode = dragMode,
            onNodeDrag = { keys, delta ->
                nodes.forEachIndexed { index, node ->
                    if (node.id in keys) {
                        nodes[index] = node.copy(x = node.x + delta.x, y = node.y + delta.y)
                    }
                }
            },
            onNodeDragEnd = { status = "Moved ${selection.size.coerceAtLeast(1)} node(s)." },
            onEdgeTap = { key -> status = "Edge $key selected." },
            accessibility = remember(nodes) {
                CanvasAccessibility(
                    canvasLabel = "Pipeline editor. " + CanvasAccessibility.DefaultCanvasLabel,
                    nodeLabel = { key -> nodes.firstOrNull { it.id == key }?.title },
                )
            },
        ) {
            nodes(items = nodes, bounds = { it.bounds }, key = { it.id }) { node ->
                EditorNodeCard(node)
            }
            edges(
                items = pipelineLinks,
                from = { it.from },
                to = { it.to },
                key = { it.id },
                routing = EdgeRouting.Bezier,
                anchor = EdgeAnchor.Auto,
                strokeWidth = { 2f },
                scaleStrokeWithZoom = false,
            )
        }
    }
}

@Composable
private fun NodeScope.EditorNodeCard(node: EditorNode) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(10.dp))
            .background(node.accent.copy(alpha = if (isSelected) 1f else 0.85f))
            .border(
                width = if (isSelected) 3.dp else 1.dp,
                color = if (isSelected) Color.White else Color.Black.copy(alpha = 0.2f),
                shape = RoundedCornerShape(10.dp),
            )
            .padding(12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Below Full detail the subtitle is unreadable, so it is simply not drawn.
        Column {
            Text(
                text = node.title,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
            )
            if (detail == NodeDetail.Full) {
                Text(
                    text = node.subtitle,
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}
