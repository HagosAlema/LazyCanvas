package io.github.hagosalema.lazycanvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EPSILON = 0.01f

class EdgeGeometryTest {

    private val square = Rect(0f, 0f, 100f, 100f)

    @Test
    fun `center anchor returns the node centre`() {
        val point = anchorPoint(square, Offset(1000f, 50f), EdgeAnchor.Center)

        assertEquals(50f, point.x, EPSILON)
        assertEquals(50f, point.y, EPSILON)
    }

    @Test
    fun `auto anchor lands on the right border for a node to the right`() {
        val point = anchorPoint(square, Offset(1000f, 50f), EdgeAnchor.Auto)

        assertEquals(100f, point.x, EPSILON)
        assertEquals(50f, point.y, EPSILON)
    }

    @Test
    fun `auto anchor lands on the top border for a node above`() {
        val point = anchorPoint(square, Offset(50f, -900f), EdgeAnchor.Auto)

        assertEquals(50f, point.x, EPSILON)
        assertEquals(0f, point.y, EPSILON)
    }

    @Test
    fun `auto anchor hits the corner on an exact diagonal`() {
        val point = anchorPoint(square, Offset(1000f, 1000f), EdgeAnchor.Auto)

        assertEquals(100f, point.x, EPSILON)
        assertEquals(100f, point.y, EPSILON)
    }

    @Test
    fun `auto anchor stays on the border for a non-square node`() {
        val wide = Rect(0f, 0f, 400f, 50f)

        val point = anchorPoint(wide, Offset(200f, 5000f), EdgeAnchor.Auto)

        // Directly below the centre, so it exits through the bottom edge.
        assertEquals(200f, point.x, EPSILON)
        assertEquals(50f, point.y, EPSILON)
    }

    @Test
    fun `auto anchor degenerates to the centre when the target is the centre`() {
        val point = anchorPoint(square, square.center, EdgeAnchor.Auto)

        assertEquals(50f, point.x, EPSILON)
        assertEquals(50f, point.y, EPSILON)
    }

    @Test
    fun `straight bounds are the endpoint box`() {
        val bounds = edgeBounds(Offset(10f, 20f), Offset(200f, 5f), EdgeRouting.Straight)

        assertEquals(10f, bounds.left, EPSILON)
        assertEquals(5f, bounds.top, EPSILON)
        assertEquals(200f, bounds.right, EPSILON)
        assertEquals(20f, bounds.bottom, EPSILON)
    }

    @Test
    fun `bezier bounds include the control points`() {
        val a = Offset(0f, 0f)
        val b = Offset(300f, 0f)
        val bounds = edgeBounds(a, b, EdgeRouting.Bezier)

        // Controls pull horizontally by half the run, which stays inside the endpoint
        // box here, but the bounds must never be narrower than the endpoints.
        assertTrue(bounds.left <= 0f)
        assertTrue(bounds.right >= 300f)
    }

    @Test
    fun `bezier bounds widen for a short vertical edge`() {
        // Control offset has a floor, so a vertical edge bulges sideways.
        val bounds = edgeBounds(Offset(0f, 0f), Offset(0f, 100f), EdgeRouting.Bezier)

        assertTrue("expected sideways bulge, got $bounds", bounds.width >= 40f)
    }

    @Test
    fun `orthogonal bounds stay inside the endpoint box`() {
        val bounds = edgeBounds(Offset(0f, 0f), Offset(100f, 200f), EdgeRouting.Orthogonal)

        assertEquals(0f, bounds.left, EPSILON)
        assertEquals(0f, bounds.top, EPSILON)
        assertEquals(100f, bounds.right, EPSILON)
        assertEquals(200f, bounds.bottom, EPSILON)
    }

    @Test
    fun `distance to a straight edge is zero on the line`() {
        val distance = distanceToEdge(
            Offset(50f, 50f),
            Offset(0f, 0f),
            Offset(100f, 100f),
            EdgeRouting.Straight,
        )

        assertEquals(0f, distance, EPSILON)
    }

    @Test
    fun `distance to a straight edge is perpendicular`() {
        val distance = distanceToEdge(
            Offset(0f, 10f),
            Offset(0f, 0f),
            Offset(100f, 0f),
            EdgeRouting.Straight,
        )

        assertEquals(10f, distance, EPSILON)
    }

    @Test
    fun `distance clamps to the segment rather than the infinite line`() {
        val distance = distanceToEdge(
            Offset(-30f, 0f),
            Offset(0f, 0f),
            Offset(100f, 0f),
            EdgeRouting.Straight,
        )

        assertEquals(30f, distance, EPSILON)
    }

    @Test
    fun `distance to an orthogonal edge follows its corners`() {
        val a = Offset(0f, 0f)
        val b = Offset(100f, 100f)
        // The route goes (0,0) -> (50,0) -> (50,100) -> (100,100).
        assertEquals(0f, distanceToEdge(Offset(50f, 50f), a, b, EdgeRouting.Orthogonal), EPSILON)
        // Far from every segment: the straight diagonal would have passed through here.
        assertTrue(distanceToEdge(Offset(20f, 80f), a, b, EdgeRouting.Orthogonal) > 20f)
    }

    @Test
    fun `distance to a bezier is small near its midpoint`() {
        val a = Offset(0f, 0f)
        val b = Offset(200f, 0f)

        // A symmetric horizontal bezier passes through (100, 0).
        val distance = distanceToEdge(Offset(100f, 0f), a, b, EdgeRouting.Bezier)

        assertTrue("expected near zero, was $distance", distance < 1f)
    }

    @Test
    fun `distance to a bezier is large far away`() {
        val distance = distanceToEdge(
            Offset(100f, 500f),
            Offset(0f, 0f),
            Offset(200f, 0f),
            EdgeRouting.Bezier,
        )

        assertTrue(distance > 400f)
    }
}

class EdgeCullingTest {

    /**
     * The case that makes edge culling different from node culling: both endpoints are
     * outside the viewport, but the edge crosses it. Culling on endpoints alone would
     * make the edge vanish.
     */
    @Test
    fun `an edge with both endpoints offscreen still intersects a viewport it crosses`() {
        val geometry = EdgeGeometry(1)
        geometry.set(Offset(-1000f, 500f), Offset(1000f, 500f))

        val viewport = Rect(0f, 0f, 800f, 600f)

        assertTrue(geometry.intersects(0, viewport))
    }

    @Test
    fun `an edge entirely off to one side does not intersect`() {
        val geometry = EdgeGeometry(1)
        geometry.set(Offset(-1000f, -1000f), Offset(-900f, -900f))

        assertTrue(!geometry.intersects(0, Rect(0f, 0f, 800f, 600f)))
    }

    @Test
    fun `an edge passing diagonally through the viewport intersects`() {
        val geometry = EdgeGeometry(1)
        geometry.set(Offset(-500f, -500f), Offset(1500f, 1500f))

        assertTrue(geometry.intersects(0, Rect(0f, 0f, 800f, 600f)))
    }

    @Test
    fun `unresolved edges are marked as such`() {
        val geometry = EdgeGeometry(2)
        geometry.set(Offset.Zero, Offset(10f, 10f))

        assertTrue(geometry.resolved[0])
        assertTrue("an edge that was never set must not be treated as real", !geometry.resolved[1])
    }

    private fun EdgeGeometry.set(a: Offset, b: Offset) =
        set(0, a, b, EdgeRouting.Straight)
}
