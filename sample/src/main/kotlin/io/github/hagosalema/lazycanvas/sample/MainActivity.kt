package io.github.hagosalema.lazycanvas.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.github.hagosalema.lazycanvas.CanvasState
import io.github.hagosalema.lazycanvas.canvasViewport
import io.github.hagosalema.lazycanvas.rememberCanvasState
import kotlin.math.ceil
import kotlin.math.floor

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CoordinateSpaceDemo()
                }
            }
        }
    }
}

/**
 * M0 smoke test for [CanvasState]'s coordinate math: three fixed canvas-space
 * boxes plus a 100-unit grid, drawn by converting canvas coordinates to viewport
 * coordinates. Pan and zoom are wired here in the sample rather than in the
 * library — real gesture handling is M2.
 */
@Composable
private fun CoordinateSpaceDemo() {
    val state = rememberCanvasState(initialZoom = 1f)

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .canvasViewport(state)
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoomChange, _ ->
                        state.pan(pan)
                        state.zoomBy(zoomChange, centroid)
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCanvasGrid(state, spacing = 100f)
                DemoContent.boxes.forEach { (bounds, color) ->
                    val onScreen = state.canvasToViewport(bounds)
                    drawRect(
                        color = color,
                        topLeft = onScreen.topLeft,
                        size = onScreen.size,
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(16.dp)) {
            val visible = state.visibleCanvasRect
            Text("zoom  ${"%.2f".format(state.zoom)}×", style = MaterialTheme.typography.bodyMedium)
            Text(
                "offset  ${"%.1f".format(state.offset.x)}, ${"%.1f".format(state.offset.y)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "visible canvas  ${"%.0f".format(visible.width)} × ${"%.0f".format(visible.height)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { state.zoomToFit(DemoContent.bounds, padding = 32f) }) {
                    Text("Fit all")
                }
                Button(onClick = { state.snapTo(Offset.Zero, zoom = 1f) }) {
                    Text("Reset")
                }
            }
        }
    }
}

private object DemoContent {
    val boxes: List<Pair<Rect, Color>> = listOf(
        Rect(0f, 0f, 200f, 120f) to Color(0xFF3F72AF),
        Rect(600f, 380f, 900f, 560f) to Color(0xFFDD7373),
        Rect(-400f, 500f, -150f, 700f) to Color(0xFF6C9A8B),
    )

    /** Canvas-space bounding box of everything in [boxes]. */
    val bounds: Rect = boxes
        .map { it.first }
        .reduce { acc, rect -> acc.expandToInclude(rect) }

    private fun Rect.expandToInclude(other: Rect): Rect = Rect(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCanvasGrid(
    state: CanvasState,
    spacing: Float,
) {
    val visible = state.visibleCanvasRect
    if (visible.width <= 0f) return

    val gridColor = Color(0x22000000)
    var x = floor(visible.left / spacing) * spacing
    while (x <= ceil(visible.right / spacing) * spacing) {
        val screenX = state.canvasToViewport(Offset(x, 0f)).x
        drawLine(gridColor, Offset(screenX, 0f), Offset(screenX, size.height))
        x += spacing
    }
    var y = floor(visible.top / spacing) * spacing
    while (y <= ceil(visible.bottom / spacing) * spacing) {
        val screenY = state.canvasToViewport(Offset(0f, y)).y
        drawLine(gridColor, Offset(0f, screenY), Offset(size.width, screenY))
        y += spacing
    }
}
