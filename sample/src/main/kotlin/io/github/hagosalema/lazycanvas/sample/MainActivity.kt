package io.github.hagosalema.lazycanvas.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.ExperimentalLazyCanvasApi
import io.github.hagosalema.lazycanvas.LazyCanvas
import io.github.hagosalema.lazycanvas.LazyCanvasScope
import io.github.hagosalema.lazycanvas.LazyLayoutCanvas
import io.github.hagosalema.lazycanvas.NodeScope
import io.github.hagosalema.lazycanvas.rememberCanvasState

/** Which implementation to exercise. The benchmark selects this via intent extra. */
private const val ExtraImplementation = "impl"
private const val ImplLazyLayout = "lazylayout"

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
        val startWithLazyLayout =
            intent?.getStringExtra(ExtraImplementation) == ImplLazyLayout
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CanvasStressDemo(startWithLazyLayout = startWithLazyLayout)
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
@OptIn(ExperimentalLazyCanvasApi::class)
@Composable
private fun CanvasStressDemo(startWithLazyLayout: Boolean) {
    val nodes = remember { buildNodes() }
    val state = rememberCanvasState(initialZoom = 1f, zoomRange = 0.02f..4f)
    var useLazyLayout by remember { mutableStateOf(startWithLazyLayout) }

    val declareContent: LazyCanvasScope.() -> Unit = {
        nodes(
            items = nodes,
            bounds = { Rect(it.x, it.y, it.x + NodeExtent, it.y + NodeExtent) },
            key = { it.id },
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
            Button(onClick = { useLazyLayout = !useLazyLayout }) {
                Text(if (useLazyLayout) "LazyLayout" else "Subcompose")
            }
            Button(onClick = { state.zoomToFit(SceneBounds, padding = 24f) }) {
                Text("Fit")
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoomChange, _ ->
                        state.pan(pan)
                        state.zoomBy(zoomChange, centroid)
                    }
                },
        ) {
            if (useLazyLayout) {
                LazyLayoutCanvas(
                    modifier = Modifier.fillMaxSize(),
                    state = state,
                    content = declareContent,
                )
            } else {
                LazyCanvas(
                    modifier = Modifier.fillMaxSize(),
                    state = state,
                    content = declareContent,
                )
            }
        }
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
        // Reading zoom here means labels recompose on zoom — deliberate, and a
        // preview of the level-of-detail work in M3.
        if (zoom > 0.5f) {
            Text(
                text = node.id.toString(),
                color = Color.White,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
