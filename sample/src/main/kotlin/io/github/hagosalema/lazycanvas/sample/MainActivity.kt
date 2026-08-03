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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.LazyCanvas
import io.github.hagosalema.lazycanvas.LazyCanvasScope
import io.github.hagosalema.lazycanvas.NodeDetail
import io.github.hagosalema.lazycanvas.NodeScope
import io.github.hagosalema.lazycanvas.rememberCanvasState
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
 * 10,000 nodes on one canvas, switchable between the two M1 implementations.
 *
 * Pan and zoom are wired here rather than in the library on purpose: gesture
 * handling is M2. This screen exists to prove culling works and to give the
 * macrobenchmark something to drag.
 */
@Composable
private fun CanvasStressDemo() {
    val nodes = remember { buildNodes() }
    val state = rememberCanvasState(initialZoom = 1f, zoomRange = 0.02f..4f)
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
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "$NodeCount nodes · ${"%.2f".format(state.zoom)}×",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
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
        }

        // Pan, pinch, fling, double-tap zoom, and wheel zoom all come from the
        // library now — the canvas handles its own input.
        LazyCanvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            state = state,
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
            .border(1.dp, Color.White.copy(alpha = 0.35f)),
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
