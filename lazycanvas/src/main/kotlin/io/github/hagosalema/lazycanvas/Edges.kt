package io.github.hagosalema.lazycanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Default edge colour: neutral grey, readable on light and dark backgrounds. */
internal val DefaultEdgeColor: Color = Color(0xFF6B7280)

/** How an edge gets from one node to the other. */
public enum class EdgeRouting {
    /** A straight line between anchors. */
    Straight,

    /**
     * Right-angled: out horizontally, across, then in horizontally. What flowcharts
     * and circuit-style diagrams expect.
     */
    Orthogonal,

    /** A cubic curve with horizontal tangents. The usual node-editor look. */
    Bezier,
}

/** Where on a node an edge attaches. */
public enum class EdgeAnchor {
    /**
     * The point on the node's border facing the other node, so edges touch borders
     * instead of disappearing under the node.
     */
    Auto,

    /** The node's centre. Edges run under the nodes they connect. */
    Center,
}

/**
 * Minimum horizontal pull on a bezier's control points, so short edges still curve
 * instead of collapsing to a line.
 */
private const val MinBezierControlOffset = 40f

/** How many segments a bezier is sampled into for hit-testing. */
private const val BezierHitSamples = 16

/**
 * A contiguous run of edges sharing one set of lambdas — the edge counterpart of
 * [CanvasInterval].
 */
internal class EdgeInterval(
    val size: Int,
    val key: (localIndex: Int) -> Any,
    val from: (localIndex: Int) -> Any,
    val to: (localIndex: Int) -> Any,
    val routing: EdgeRouting,
    val anchor: EdgeAnchor,
    val color: (localIndex: Int) -> Color,
    val strokeWidth: (localIndex: Int) -> Float,
    val scaleStrokeWithZoom: Boolean,
)

/** Flattens edge intervals into one global index space, like [CanvasItemProvider]. */
internal class EdgeProvider(private val intervals: List<EdgeInterval>) {

    private val starts = IntArray(intervals.size)

    val edgeCount: Int

    init {
        var total = 0
        intervals.forEachIndexed { i, interval ->
            starts[i] = total
            total += interval.size
        }
        edgeCount = total
    }

    fun key(index: Int): Any = withInterval(index) { interval, local -> interval.key(local) }
    fun from(index: Int): Any = withInterval(index) { interval, local -> interval.from(local) }
    fun to(index: Int): Any = withInterval(index) { interval, local -> interval.to(local) }
    fun color(index: Int): Color = withInterval(index) { interval, local -> interval.color(local) }
    fun strokeWidth(index: Int): Float =
        withInterval(index) { interval, local -> interval.strokeWidth(local) }

    fun routing(index: Int): EdgeRouting = withInterval(index) { interval, _ -> interval.routing }
    fun anchor(index: Int): EdgeAnchor = withInterval(index) { interval, _ -> interval.anchor }
    fun scaleStroke(index: Int): Boolean =
        withInterval(index) { interval, _ -> interval.scaleStrokeWithZoom }

    private inline fun <R> withInterval(index: Int, block: (EdgeInterval, Int) -> R): R {
        require(index in 0 until edgeCount) {
            "edge index $index out of bounds for edgeCount $edgeCount"
        }
        var low = 0
        var high = starts.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (starts[mid] <= index) low = mid else high = mid - 1
        }
        return block(intervals[low], index - starts[low])
    }
}

/**
 * Where an edge meets a node: for [EdgeAnchor.Auto], the point on [rect]'s border in
 * the direction of [toward], found by scaling the centre-to-centre ray until it hits
 * the nearer pair of edges.
 */
internal fun anchorPoint(rect: Rect, toward: Offset, anchor: EdgeAnchor): Offset {
    val center = rect.center
    if (anchor == EdgeAnchor.Center) return center

    val dx = toward.x - center.x
    val dy = toward.y - center.y
    if (dx == 0f && dy == 0f) return center

    val halfWidth = rect.width / 2f
    val halfHeight = rect.height / 2f
    val scaleX = if (dx != 0f) halfWidth / abs(dx) else Float.MAX_VALUE
    val scaleY = if (dy != 0f) halfHeight / abs(dy) else Float.MAX_VALUE
    val t = min(scaleX, scaleY)
    return Offset(center.x + dx * t, center.y + dy * t)
}

/** Horizontal pull applied to a bezier's control points. */
internal fun bezierControlOffset(a: Offset, b: Offset): Float =
    max(MinBezierControlOffset, abs(b.x - a.x) * 0.5f)

/**
 * Canvas-space bounds containing the whole routed edge.
 *
 * Deliberately conservative: a cubic bezier lies inside the convex hull of its
 * control points, so including the control points cannot under-report. Culling has to
 * err this way — an edge whose *endpoints* are both offscreen can still cross the
 * viewport, and clipping it away is a visible bug.
 */
internal fun edgeBounds(a: Offset, b: Offset, routing: EdgeRouting): Rect {
    var left = min(a.x, b.x)
    var top = min(a.y, b.y)
    var right = max(a.x, b.x)
    var bottom = max(a.y, b.y)

    if (routing == EdgeRouting.Bezier) {
        val offset = bezierControlOffset(a, b)
        left = min(left, min(a.x + offset, b.x - offset))
        right = max(right, max(a.x + offset, b.x - offset))
    }
    // Straight and Orthogonal both stay inside the endpoint box: the orthogonal
    // midpoint shares x with one endpoint and y with the other.
    return Rect(left, top, right, bottom)
}

/**
 * Appends [routing] from [a] to [b] to [path], **without** resetting it.
 *
 * Appending rather than replacing is what lets many edges share one path and therefore
 * one draw call. A `Path` holding disjoint sub-paths draws in a single operation, so a
 * graph with one edge style costs one `drawPath` instead of one per edge.
 */
internal fun appendEdgePath(path: Path, a: Offset, b: Offset, routing: EdgeRouting) {
    path.moveTo(a.x, a.y)
    when (routing) {
        EdgeRouting.Straight -> path.lineTo(b.x, b.y)

        EdgeRouting.Orthogonal -> {
            val midX = (a.x + b.x) / 2f
            path.lineTo(midX, a.y)
            path.lineTo(midX, b.y)
            path.lineTo(b.x, b.y)
        }

        EdgeRouting.Bezier -> {
            val offset = bezierControlOffset(a, b)
            path.cubicTo(a.x + offset, a.y, b.x - offset, b.y, b.x, b.y)
        }
    }
}

/** Shortest distance from [point] to the routed edge, in canvas units. */
internal fun distanceToEdge(point: Offset, a: Offset, b: Offset, routing: EdgeRouting): Float =
    when (routing) {
        EdgeRouting.Straight -> distanceToSegment(point, a, b)

        EdgeRouting.Orthogonal -> {
            val midX = (a.x + b.x) / 2f
            val corner1 = Offset(midX, a.y)
            val corner2 = Offset(midX, b.y)
            min(
                distanceToSegment(point, a, corner1),
                min(
                    distanceToSegment(point, corner1, corner2),
                    distanceToSegment(point, corner2, b),
                ),
            )
        }

        EdgeRouting.Bezier -> {
            val offset = bezierControlOffset(a, b)
            val c1 = Offset(a.x + offset, a.y)
            val c2 = Offset(b.x - offset, b.y)
            var best = Float.MAX_VALUE
            var previous = a
            for (step in 1..BezierHitSamples) {
                val t = step.toFloat() / BezierHitSamples
                val current = cubicAt(a, c1, c2, b, t)
                best = min(best, distanceToSegment(point, previous, current))
                previous = current
            }
            best
        }
    }

private fun cubicAt(a: Offset, c1: Offset, c2: Offset, b: Offset, t: Float): Offset {
    val inverse = 1f - t
    val w0 = inverse * inverse * inverse
    val w1 = 3f * inverse * inverse * t
    val w2 = 3f * inverse * t * t
    val w3 = t * t * t
    return Offset(
        x = w0 * a.x + w1 * c1.x + w2 * c2.x + w3 * b.x,
        y = w0 * a.y + w1 * c1.y + w2 * c2.y + w3 * b.y,
    )
}

private fun distanceToSegment(point: Offset, a: Offset, b: Offset): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0f) return (point - a).getDistance()
    var t = ((point.x - a.x) * dx + (point.y - a.y) * dy) / lengthSquared
    t = t.coerceIn(0f, 1f)
    return (point - Offset(a.x + t * dx, a.y + t * dy)).getDistance()
}

/** Per-edge geometry, resolved once per rebuild rather than per frame. */
@Immutable
internal class EdgeGeometry(edgeCount: Int) {
    /** [ax, ay, bx, by] per edge. */
    val endpoints: FloatArray = FloatArray(edgeCount * 4)

    /** [left, top, right, bottom] per edge, for culling. */
    val bounds: FloatArray = FloatArray(edgeCount * 4)

    /** False when an endpoint key matched no node, in which case the edge is skipped. */
    val resolved: BooleanArray = BooleanArray(edgeCount)

    fun start(index: Int): Offset = Offset(endpoints[index * 4], endpoints[index * 4 + 1])
    fun end(index: Int): Offset = Offset(endpoints[index * 4 + 2], endpoints[index * 4 + 3])

    fun intersects(index: Int, rect: Rect): Boolean {
        val base = index * 4
        return bounds[base] <= rect.right &&
            bounds[base + 2] >= rect.left &&
            bounds[base + 1] <= rect.bottom &&
            bounds[base + 3] >= rect.top
    }

    fun set(index: Int, a: Offset, b: Offset, routing: EdgeRouting) {
        val base = index * 4
        endpoints[base] = a.x
        endpoints[base + 1] = a.y
        endpoints[base + 2] = b.x
        endpoints[base + 3] = b.y
        val box = edgeBounds(a, b, routing)
        bounds[base] = box.left
        bounds[base + 1] = box.top
        bounds[base + 2] = box.right
        bounds[base + 3] = box.bottom
        resolved[index] = true
    }
}
