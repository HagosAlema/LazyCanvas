package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CanvasTag = "canvas"

private class GraphNode(val id: String, val bounds: Rect)
private class GraphEdge(val id: String, val from: String, val to: String)

@RunWith(AndroidJUnit4::class)
class EdgeTest {

    @get:Rule
    val rule = createComposeRule()

    private val composedNodes = mutableSetOf<String>()
    private var tappedEdge: Any? = null

    // Two nodes side by side with a horizontal gap: at 1x zoom the edge between them
    // runs along y = 60 through the gap from x = 100 to x = 220.
    private val nodes = listOf(
        GraphNode("a", Rect(20f, 20f, 100f, 100f)),
        GraphNode("b", Rect(220f, 20f, 300f, 100f)),
    )

    private fun setContent(
        edges: List<GraphEdge>,
        selection: SelectionState? = null,
        routing: EdgeRouting = EdgeRouting.Straight,
    ) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(300.dp, 300.dp).testTag(CanvasTag),
                selection = selection,
                onEdgeTap = { key -> tappedEdge = key },
            ) {
                nodes(items = nodes, bounds = { it.bounds }, key = { it.id }) { node ->
                    DisposableEffect(node.id) {
                        composedNodes += node.id
                        onDispose { composedNodes -= node.id }
                    }
                    Box(Modifier.fillMaxSize())
                }
                edges(
                    items = edges,
                    from = { it.from },
                    to = { it.to },
                    key = { it.id },
                    routing = routing,
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `edges are drawn without composing anything`() {
        // Far more edges than nodes, which is the normal shape of a graph.
        val many = List(5_000) { GraphEdge("e$it", "a", "b") }

        setContent(many)

        assertEquals(
            "only the two nodes may compose; edges must never add compositions",
            setOf("a", "b"),
            composedNodes,
        )
    }

    @Test
    fun `tapping an edge reports its key`() {
        setContent(listOf(GraphEdge("e1", "a", "b")))

        // Midway through the gap, on the line between the two anchors.
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 60f)) }
        rule.waitForIdle()

        assertEquals("e1", tappedEdge)
    }

    @Test
    fun `tapping well away from an edge reports nothing`() {
        setContent(listOf(GraphEdge("e1", "a", "b")))

        // Same x, far below the edge's y — outside the tap tolerance.
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 200f)) }
        rule.waitForIdle()

        assertNull(tappedEdge)
    }

    @Test
    fun `nodes win ties against edges`() {
        val selection = SelectionState()
        setContent(listOf(GraphEdge("e1", "a", "b")), selection = selection)

        // Inside node a, where the edge's anchor also sits.
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(60f, 60f)) }
        rule.waitForIdle()

        assertEquals(setOf<Any>("a"), selection.selectedKeys.toSet())
        assertNull("the node absorbed the tap, so no edge should fire", tappedEdge)
    }

    @Test
    fun `tapping empty space with edges present still clears the selection`() {
        val selection = SelectionState()
        selection.select("a")
        setContent(listOf(GraphEdge("e1", "a", "b")), selection = selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 250f)) }
        rule.waitForIdle()

        assertTrue(selection.isEmpty)
        assertNull(tappedEdge)
    }

    @Test
    fun `an edge referring to a missing node is skipped rather than fatal`() {
        setContent(
            listOf(
                GraphEdge("good", "a", "b"),
                GraphEdge("dangling", "a", "nonexistent"),
            ),
        )

        // Rendering completed, and the surviving edge still answers taps.
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 60f)) }
        rule.waitForIdle()

        assertEquals("good", tappedEdge)
    }

    @Test
    fun `an orthogonal edge is hit along its own route`() {
        setContent(listOf(GraphEdge("e1", "a", "b")), routing = EdgeRouting.Orthogonal)

        // Both anchors sit at y = 60, so the orthogonal route is also a straight run.
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 60f)) }
        rule.waitForIdle()

        assertEquals("e1", tappedEdge)
    }

    @Test
    fun `a bezier edge is hit near its curve`() {
        setContent(listOf(GraphEdge("e1", "a", "b")), routing = EdgeRouting.Bezier)

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 60f)) }
        rule.waitForIdle()

        assertEquals("e1", tappedEdge)
    }

    @Test
    fun `no edges declared is fine`() {
        setContent(emptyList())

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(160f, 60f)) }
        rule.waitForIdle()

        assertNull(tappedEdge)
        assertEquals(setOf("a", "b"), composedNodes)
    }
}
