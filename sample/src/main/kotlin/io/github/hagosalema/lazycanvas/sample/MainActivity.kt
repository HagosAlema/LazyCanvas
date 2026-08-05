package io.github.hagosalema.lazycanvas.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.CanvasAccessibility
import io.github.hagosalema.lazycanvas.CanvasDragMode
import io.github.hagosalema.lazycanvas.EdgeRouting
import io.github.hagosalema.lazycanvas.LazyCanvas
import io.github.hagosalema.lazycanvas.LazyCanvasScope
import io.github.hagosalema.lazycanvas.NodeDetail
import io.github.hagosalema.lazycanvas.NodeScope
import io.github.hagosalema.lazycanvas.rememberCanvasState
import io.github.hagosalema.lazycanvas.rememberSelectionState
import kotlinx.coroutines.launch

private const val GridSide = 100
private const val NodeCount = GridSide * GridSide
private const val Pitch = 220f
private const val NodeExtent = 160f

/** Canvas-space bounds of the whole scene, for zoom-to-fit. */
private val SceneBounds = Rect(
    left = 0f,
    top = 0f,
    right = (GridSide - 1) * Pitch + NodeExtent,
    bottom = (GridSide - 1) * Pitch + NodeExtent,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CanvasStressDemo()
                }
            }
        }
    }
}

private data class DemoNode(
    val id: Int,
    val x: Float,
    val y: Float,
    val color: Color,
)

/** Grid neighbours: each node joins the one to its right and the one below. */
private class DemoEdge(val id: Int, val from: Int, val to: Int)

private fun buildEdges(): List<DemoEdge> = buildList {
    var id = 0
    for (index in 0 until NodeCount) {
        val column = index % GridSide
        val row = index / GridSide
        if (column < GridSide - 1) add(DemoEdge(id++, index, index + 1))
        if (row < GridSide - 1) add(DemoEdge(id++, index, index + GridSide))
    }
}

private fun buildNodes(): List<DemoNode> = List(NodeCount) { index ->
    val row = index / GridSide
    val column = index % GridSide
    DemoNode(
        id = index,
        x = column * Pitch,
        y = row * Pitch,
        // Deterministic colour so screenshots and traces are comparable run to run.
        color = Color(
            red = 0.25f + 0.5f * (column.toFloat() / GridSide),
            green = 0.35f + 0.4f * (row.toFloat() / GridSide),
            blue = 0.6f,
            alpha = 1f,
        ),
    )
}

/**
 * 10,000 nodes on one canvas: culling, level-of-detail, gestures, selection, and
 * node dragging, all driven by the library. Also the workload the macrobenchmark
 * measures.
 */
@Composable
private fun CanvasStressDemo() {
    // A snapshot list so dragging a node re-measures the canvas. Node ids are also
    // their indices, which keeps the drag callback O(1).
    val nodes = remember { buildNodes().toMutableStateList() }
    // ~19,800 edges against 10,000 nodes, which is the normal shape of a graph and
    // the reason edges are drawn rather than composed.
    val edges = remember { buildEdges() }
    val state = rememberCanvasState(initialZoom = 1f, zoomRange = 0.02f..4f)
    val selection = rememberSelectionState()
    var dragMode by remember { mutableStateOf(CanvasDragMode.Pan) }
    // Lets the benchmark measure camera panning: with node dragging live, a swipe
    // that happens to start on a node moves the node instead of the camera.
    var nodeDragEnabled by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    val declareContent: LazyCanvasScope.() -> Unit = {
        nodes(
            items = nodes,
            bounds = { Rect(it.x, it.y, it.x + NodeExtent, it.y + NodeExtent) },
            key = { it.id },
            // Zoomed far out, all 10,000 of these draw in one batched pass and are
            // never composed. Offset and Size are inline value classes, so this
            // allocates nothing per node.
            placeholder = { node ->
                drawRect(
                    color = node.color,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                )
            },
        ) { node ->
            NodeCard(node)
        }
        edges(
            items = edges,
            from = { it.from },
            to = { it.to },
            key = { it.id },
            // Straight reads best on a grid; Bezier is the default for node editors.
            routing = EdgeRouting.Straight,
            strokeWidth = { 1.5f },
            // Hairlines that stay hairlines however far the camera zooms in.
            scaleStrokeWithZoom = false,
        )
    }

    // Android 15+ draws apps edge-to-edge by default, so without this the header
    // slides under the status bar.
    Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        // Status on its own line: with four buttons beside it, a weighted Text gets
        // squeezed to a single character per line.
        Text(
            text = "$NodeCount nodes · ${edges.size} edges · " +
                "${"%.2f".format(state.zoom)}× · ${selection.size} selected",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { scope.launch { state.animateZoomToFit(SceneBounds, padding = 24f) } }) {
                Text("Fit")
            }
            Button(onClick = { scope.launch { state.animateTo(Offset.Zero, targetZoom = 1f) } }) {
                Text("Reset")
            }
            // Lands in the Simplified tier: nodes still compose, but without labels.
            // Used by the benchmark to separate canvas cost from node-content cost.
            Button(onClick = { state.snapTo(Offset.Zero, zoom = 0.4f) }) {
                Text("Mid")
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
                Text(if (dragMode == CanvasDragMode.Pan) "Pan" else "Select")
            }
            Button(onClick = { nodeDragEnabled = !nodeDragEnabled }) {
                Text(if (nodeDragEnabled) "Lock" else "Free")
            }
        }

        // Pan, pinch, fling, double-tap zoom, and wheel zoom all come from the
        // library now — the canvas handles its own input.
        LazyCanvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            state = state,
            selection = selection,
            dragMode = dragMode,
            // Without this the canvas is gesture-only, which means unreachable for a
            // screen-reader or keyboard user beyond the first viewport.
            accessibility = remember {
                CanvasAccessibility(nodeLabel = { key -> "Node $key" })
            },
            // The canvas reports the delta; the app owns node positions. That is the
            // only arrangement that works when bounds come from app data.
            onNodeDrag = if (!nodeDragEnabled) null else { keys, delta ->
                keys.forEach { key ->
                    val id = key as Int
                    val node = nodes[id]
                    nodes[id] = node.copy(x = node.x + delta.x, y = node.y + delta.y)
                }
            },
            content = declareContent,
        )
    }
}

@Composable
private fun NodeScope.NodeCard(node: DemoNode) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(node.color)
            .border(
                width = if (isSelected) 4.dp else 1.dp,
                color = if (isSelected) Color.White else Color.White.copy(alpha = 0.35f),
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Reading detail here means labels recompose when the tier changes —
        // deliberate: a label that can't be read is pure cost.
        if (detail == NodeDetail.Full) {
            Text(
                text = node.id.toString(),
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
