package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CanvasTag = "canvas"

class PanStepTest {

    @Test
    fun `panning right moves the camera right by a quarter viewport`() {
        val delta = panStepDelta(PanDirection.Right, viewportWidth = 800, viewportHeight = 600)

        // Negative viewport delta, because looking further right drags content left.
        assertEquals(-200f, delta.x, 0.01f)
        assertEquals(0f, delta.y, 0.01f)
    }

    @Test
    fun `panning down moves along y only`() {
        val delta = panStepDelta(PanDirection.Down, 800, 600)

        assertEquals(0f, delta.x, 0.01f)
        assertEquals(-150f, delta.y, 0.01f)
    }

    @Test
    fun `opposite directions cancel`() {
        val left = panStepDelta(PanDirection.Left, 800, 600)
        val right = panStepDelta(PanDirection.Right, 800, 600)

        assertEquals(0f, (left + right).x, 0.01f)
    }

    @Test
    fun `a step moves the camera into the scene`() {
        val state = CanvasState().apply { updateViewportSize(IntSize(800, 600)) }

        state.panStep(PanDirection.Right)

        // Camera offset increases: the viewport now starts further right in canvas space.
        assertEquals(200f, state.offset.x, 0.01f)
    }

    @Test
    fun `an unmeasured canvas cannot step`() {
        val state = CanvasState()

        state.panStep(PanDirection.Right)

        assertEquals(Offset.Zero, state.offset)
    }
}

@RunWith(AndroidJUnit4::class)
class AccessibilityTest {

    @get:Rule
    val rule = createComposeRule()

    private val nodes = listOf(
        "a" to Rect(20f, 20f, 100f, 100f),
        "b" to Rect(150f, 20f, 230f, 100f),
    )

    private fun setContent(
        state: CanvasState = CanvasState(),
        accessibility: CanvasAccessibility? = CanvasAccessibility(
            nodeLabel = { key -> "Node $key" },
        ),
        selection: SelectionState? = null,
    ) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(300.dp, 300.dp).testTag(CanvasTag),
                state = state,
                selection = selection,
                accessibility = accessibility,
            ) {
                nodes(items = nodes, bounds = { it.second }, key = { it.first }) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `the canvas describes itself and how to move it`() {
        setContent()

        val description = rule.onNodeWithTag(CanvasTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

        assertNotNull(description)
        // The description has to say what can be done, not just name the widget.
        assertTrue(description!!.contains("Pan"))
        assertTrue(description.contains("zoom", ignoreCase = true))
    }

    @Test
    fun `nodes carry their labels`() {
        setContent()

        rule.onNodeWithContentDescription("Node a").assertExists()
        rule.onNodeWithContentDescription("Node b").assertExists()
    }

    @Test
    fun `a node reports its selected state`() {
        val selection = SelectionState()
        selection.select("a")
        setContent(selection = selection)

        rule.onNodeWithContentDescription("Node a").assertIsSelected()
    }

    @Test
    fun `pan and zoom are exposed as accessibility actions`() {
        setContent()

        val actions = rule.onNodeWithTag(CanvasTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .map { it.label }

        // Without these, a screen-reader or switch user cannot reach anything beyond
        // the first viewport, since panning is otherwise gesture-only.
        assertTrue("got $actions", actions.containsAll(listOf("Pan left", "Pan right", "Zoom in", "Zoom out")))
    }

    @Test
    fun `a pan action actually moves the camera`() {
        val state = CanvasState()
        setContent(state)

        val panRight = rule.onNodeWithTag(CanvasTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .first { it.label == "Pan right" }

        rule.runOnIdle { panRight.action() }
        rule.waitForIdle()

        assertTrue("expected the camera to move, got ${state.offset}", state.offset.x > 0f)
    }

    @Test
    fun `a zoom action actually changes zoom`() {
        val state = CanvasState()
        setContent(state)

        val zoomIn = rule.onNodeWithTag(CanvasTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .first { it.label == "Zoom in" }

        rule.runOnIdle { zoomIn.action() }
        rule.waitForIdle()

        assertTrue("expected zoom above 1, got ${state.zoom}", state.zoom > 1f)
    }

    @Test
    fun `without accessibility the canvas stays undescribed`() {
        setContent(accessibility = null)

        val config = rule.onNodeWithTag(CanvasTag).fetchSemanticsNode().config

        assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(config.getOrNull(SemanticsActions.CustomActions))
    }
}
