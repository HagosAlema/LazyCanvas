package io.github.hagosalema.lazycanvas

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val CanvasTag = "canvas"

/**
 * Node bounds in canvas space. At 1× zoom with the camera at the origin these are
 * also viewport pixels, which keeps the gesture coordinates in these tests readable.
 */
private class MovableNode(val id: String, var x: Float, var y: Float) {
    val bounds: Rect get() = Rect(x, y, x + 80f, y + 80f)
}

@RunWith(AndroidJUnit4::class)
class InteractionTest {

    @get:Rule
    val rule = createComposeRule()

    private val nodes = mutableStateListOf(
        MovableNode("a", 20f, 20f),
        MovableNode("b", 200f, 20f),
        MovableNode("c", 20f, 200f),
    )
    private var dragEndCount = 0

    private fun setContent(
        selection: SelectionState,
        state: CanvasState = CanvasState(),
        dragMode: CanvasDragMode = CanvasDragMode.Pan,
        draggable: Boolean = true,
    ) {
        rule.setContent {
            LazyCanvas(
                modifier = Modifier.size(300.dp, 300.dp).testTag(CanvasTag),
                state = state,
                selection = selection,
                dragMode = dragMode,
                onNodeDrag = if (!draggable) {
                    null
                } else {
                    { keys, delta ->
                        nodes.forEachIndexed { index, node ->
                            if (node.id in keys) {
                                nodes[index] = MovableNode(node.id, node.x + delta.x, node.y + delta.y)
                            }
                        }
                    }
                },
                onNodeDragEnd = { dragEndCount++ },
            ) {
                nodes(
                    items = nodes.toList(),
                    bounds = { it.bounds },
                    key = { it.id },
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `tapping a node selects only it`() {
        val selection = SelectionState()
        setContent(selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(60f, 60f)) }
        rule.waitForIdle()

        assertEquals(setOf<Any>("a"), selection.selectedKeys.toSet())
    }

    @Test
    fun `tapping empty canvas clears the selection`() {
        val selection = SelectionState()
        selection.select("a")
        setContent(selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(290f, 150f)) }
        rule.waitForIdle()

        assertTrue(selection.isEmpty)
    }

    @Test
    fun `tapping a second node replaces the selection`() {
        val selection = SelectionState()
        setContent(selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(60f, 60f)) }
        rule.waitForIdle()
        rule.onNodeWithTag(CanvasTag).performTouchInput { click(Offset(240f, 60f)) }
        rule.waitForIdle()

        assertEquals(setOf<Any>("b"), selection.selectedKeys.toSet())
    }

    @Test
    fun `dragging a node moves it and leaves the camera alone`() {
        val selection = SelectionState()
        val state = CanvasState()
        setContent(selection, state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(60f, 60f), end = Offset(160f, 60f))
        }
        rule.waitForIdle()

        val moved = nodes.first { it.id == "a" }
        assertTrue("expected node a to move right, x=${moved.x}", moved.x > 20f)
        assertEquals("camera must not pan while dragging a node", Offset.Zero, state.offset)
        assertEquals(1, dragEndCount)
    }

    @Test
    fun `dragging empty canvas pans the camera and leaves nodes alone`() {
        val selection = SelectionState()
        val state = CanvasState()
        setContent(selection, state)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(290f, 150f), end = Offset(200f, 150f))
        }
        rule.waitForIdle()

        assertNotEquals(Offset.Zero, state.offset)
        assertEquals(20f, nodes.first { it.id == "a" }.x, 0.01f)
        assertEquals(0, dragEndCount)
    }

    @Test
    fun `dragging a node moves the whole selection when it is part of it`() {
        val selection = SelectionState()
        selection.replaceWith(listOf("a", "b"))
        setContent(selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(60f, 60f), end = Offset(160f, 60f))
        }
        rule.waitForIdle()

        assertTrue("a should move", nodes.first { it.id == "a" }.x > 20f)
        assertTrue("b should move with it", nodes.first { it.id == "b" }.x > 200f)
        assertEquals("c was not selected", 20f, nodes.first { it.id == "c" }.x, 0.01f)
    }

    @Test
    fun `dragging an unselected node selects just that one`() {
        val selection = SelectionState()
        selection.replaceWith(listOf("b", "c"))
        setContent(selection)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(60f, 60f), end = Offset(160f, 60f))
        }
        rule.waitForIdle()

        assertEquals(setOf<Any>("a"), selection.selectedKeys.toSet())
        assertEquals("b must stay put", 200f, nodes.first { it.id == "b" }.x, 0.01f)
    }

    @Test
    fun `without onNodeDrag a drag over a node pans the camera instead`() {
        val selection = SelectionState()
        val state = CanvasState()
        setContent(selection, state, draggable = false)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(60f, 60f), end = Offset(160f, 160f))
        }
        rule.waitForIdle()

        assertNotEquals(Offset.Zero, state.offset)
        assertEquals(20f, nodes.first { it.id == "a" }.x, 0.01f)
    }

    @Test
    fun `marquee mode selects the nodes it covers`() {
        val selection = SelectionState()
        setContent(selection, dragMode = CanvasDragMode.Marquee)

        // From empty space above-left of node a, down past node c but not node b.
        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(5f, 5f), end = Offset(150f, 290f))
        }
        rule.waitForIdle()

        assertEquals(setOf<Any>("a", "c"), selection.selectedKeys.toSet())
    }

    @Test
    fun `marquee mode does not pan the camera`() {
        val selection = SelectionState()
        val state = CanvasState()
        setContent(selection, state, dragMode = CanvasDragMode.Marquee)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(5f, 5f), end = Offset(150f, 290f))
        }
        rule.waitForIdle()

        assertEquals(Offset.Zero, state.offset)
    }

    @Test
    fun `marquee covering nothing clears the selection`() {
        val selection = SelectionState()
        selection.select("a")
        setContent(selection, dragMode = CanvasDragMode.Marquee)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(150f, 150f), end = Offset(180f, 180f))
        }
        rule.waitForIdle()

        assertTrue(selection.isEmpty)
    }

    @Test
    fun `in marquee mode a drag starting on a node still moves the node`() {
        val selection = SelectionState()
        setContent(selection, dragMode = CanvasDragMode.Marquee)

        rule.onNodeWithTag(CanvasTag).performTouchInput {
            swipe(start = Offset(60f, 60f), end = Offset(160f, 60f))
        }
        rule.waitForIdle()

        assertTrue("node drag must win over marquee", nodes.first { it.id == "a" }.x > 20f)
    }
}

class SelectionStateTest {

    @Test
    fun `select and deselect`() {
        val selection = SelectionState()

        selection.select("a")
        assertTrue(selection.isSelected("a"))
        assertEquals(1, selection.size)

        selection.deselect("a")
        assertTrue(selection.isEmpty)
    }

    @Test
    fun `toggle flips membership`() {
        val selection = SelectionState()

        selection.toggle("a")
        assertTrue(selection.isSelected("a"))

        selection.toggle("a")
        assertTrue(!selection.isSelected("a"))
    }

    @Test
    fun `selectOnly discards the previous selection`() {
        val selection = SelectionState()
        selection.replaceWith(listOf("a", "b", "c"))

        selection.selectOnly("d")

        assertEquals(setOf<Any>("d"), selection.selectedKeys.toSet())
    }

    @Test
    fun `addAll keeps existing keys`() {
        val selection = SelectionState()
        selection.select("a")

        selection.addAll(listOf("b", "c"))

        assertEquals(setOf<Any>("a", "b", "c"), selection.selectedKeys.toSet())
    }

    @Test
    fun `replaceWith swaps the whole set`() {
        val selection = SelectionState()
        selection.replaceWith(listOf("a", "b"))

        selection.replaceWith(listOf("c"))

        assertEquals(setOf<Any>("c"), selection.selectedKeys.toSet())
    }
}
