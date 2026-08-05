# LazyCanvas

A virtualized, infinitely pannable and zoomable 2D canvas for Jetpack Compose.

<img src="docs/media/lazycanvas.gif" width="270" align="right" alt="Panning a canvas of 10,000 nodes: labels drop away as the camera pulls back, then the whole scene renders as flat rectangles.">

**10,000 nodes and 19,800 edges on one canvas.** Only what's on screen is composed —
and zoomed out, nodes stop being composed at all and render as draw commands instead.

- **Viewport culling** — nodes declare canvas-space bounds; composition is bounded by
  what's visible, not by what exists.
- **Level of detail** — full, simplified, and draw-only tiers, by zoom or by load.
- **Zoom without re-layout** — magnification is a draw-time transform; text stays crisp.
- **Edges** — three routings, correct culling, hit-testing, batched drawing.
- **Selection and dragging** — tap, marquee, multi-node drag.
- **Accessibility** — non-gesture camera controls, keyboard support, node semantics.

<br clear="right">

| Stress: 10k nodes | Node editor | Mind map |
|---|---|---|
| <img src="docs/media/stress.png" width="230" alt="A grid of 10,000 numbered nodes connected by hairline edges."> | <img src="docs/media/editor.png" width="230" alt="A seven-node processing pipeline joined by curved edges."> | <img src="docs/media/mindmap.png" width="230" alt="A radial mind map with curved branch edges and straight leaf edges."> |

## Install

```kotlin
dependencies {
    implementation("io.github.hagosalema:lazycanvas:0.1.0")
}
```

Requires minSdk 24. Compose versions come in transitively through a BOM.

## Usage

```kotlin
val state = rememberCanvasState(zoomRange = 0.05f..4f)

LazyCanvas(modifier = Modifier.fillMaxSize(), state = state) {
    nodes(
        items = graph.nodes,
        bounds = { Rect(it.x, it.y, it.x + it.width, it.y + it.height) },
        key = { it.id },
    ) { node ->
        // Only composed while this node intersects the viewport.
        NodeCard(node)
    }
}
```

Nodes declare their canvas-space bounds up front — that's what makes culling possible
without measuring. Inside a node, `zoom`, `detail`, and `isSelected` are available.

Pan, pinch-zoom, fling, double-tap zoom, and wheel zoom are built in. The camera can
also be driven from code:

```kotlin
state.animateZoomToFit(contentBounds, padding = 32f)
state.animateZoomTo(2f, focus = tapPosition)
```

## Edges

```kotlin
LazyCanvas(state = state, onEdgeTap = { key -> inspect(key) }) {
    nodes(items = graph.nodes, bounds = { ... }, key = { it.id }) { NodeCard(it) }

    edges(
        items = graph.edges,
        from = { it.sourceId },          // node keys, resolved against the nodes above
        to = { it.targetId },
        key = { it.id },
        routing = EdgeRouting.Bezier,    // or Straight, Orthogonal
        anchor = EdgeAnchor.Auto,        // attach to node borders, not centres
        scaleStrokeWithZoom = false,     // hairline at every zoom level
    )
}
```

Edges are **drawn, never composed**, and batched into shared paths. Culling uses each
edge's bounds, so an edge whose endpoints are both offscreen still draws when its curve
crosses the viewport. A dangling node key is skipped, not fatal. Edge taps hit-test
against the routed path with a fixed screen-pixel tolerance; nodes win ties.

## Selection and dragging

```kotlin
val selection = rememberSelectionState()

LazyCanvas(
    state = state,
    selection = selection,
    dragMode = CanvasDragMode.Pan,      // or Marquee, for rubber-band select
    onNodeDrag = { keys, delta ->
        // The canvas reports a canvas-space delta; you own node positions.
        keys.forEach { key -> graph.move(key, delta) }
    },
) {
    nodes(items = graph.nodes, bounds = { ... }, key = { it.id }) { node ->
        NodeCard(node, highlighted = isSelected)
    }
}
```

Dragging a selected node moves the whole selection. Gesture arbitration:

| Gesture | Result |
|---|---|
| Drag from a node (with `onNodeDrag`) | moves the node(s) |
| Drag from empty canvas, `dragMode = Pan` | pans the camera |
| Drag from empty canvas, `dragMode = Marquee` | rubber-band selects |
| Two fingers, anywhere | always the camera |
| Tap | selects that node, or clears the selection |

## Level of detail

```kotlin
nodes(
    items = graph.nodes,
    bounds = { ... },
    key = { it.id },
    placeholder = { node ->
        // Zoomed out: drawn in one batched pass, never composed.
        drawRect(node.color, Offset(left, top), Size(width, height))
    },
) { node ->
    // Zoomed in: a real composable, with state and input.
    if (detail == NodeDetail.Full) Text(node.label)
    NodeBody(node)
}
```

Supplying `placeholder` opts a node into the draw-only tier. It engages past a zoom
threshold, and also past `LodThresholds.maxComposedNodes` visible nodes — so dense
scenes stay cheap at any zoom. Tune both via the `lod` parameter.

## Accessibility

```kotlin
LazyCanvas(
    state = state,
    accessibility = remember {
        CanvasAccessibility(nodeLabel = { key -> "Node $key" })
    },
) { /* ... */ }
```

Adds pan and zoom as accessibility actions, keyboard controls (arrows pan, `+`/`-`
zoom, `0` resets), a canvas description, per-node labels, and `selected` state — so
the canvas is usable without touch gestures.

## Good to know

**Canvas units are pixels**, not dp. For device-independent node sizes, scale by
density once when building your layout:

```kotlin
val density = LocalDensity.current.density
val nodes = remember(density) {
    graph.nodes.map { it.copy(width = 150f * density, height = 68f * density) }
}
```

**Two coordinate spaces.** Canvas space is where your data lives; viewport space is
screen pixels. `CanvasState` exposes `viewportToCanvas` / `canvasToViewport` and
`visibleCanvasRect`, so you never do the arithmetic by hand.

## Performance

Measured with a macrobenchmark suite on a physical device (Galaxy S25+, 120Hz):
panning with all 10,000 nodes on screen keeps the median frame well inside the frame
budget; the 90th-percentile frame still misses by a few milliseconds. Full numbers and
methodology, including what failed, are in
[`DEVELOPMENT_PLAN.md`](DEVELOPMENT_PLAN.md).

## Building

```bash
./gradlew :lazycanvas:test
```

Needs JDK 21 and Android SDK platform 37. Note: no Kotlin Gradle plugin is applied
anywhere — AGP 9 compiles Kotlin itself, and its new DSL rejects the standalone
plugin.

## Modules

| Module | Purpose |
|---|---|
| `lazycanvas` | The published library. |
| `sample` | Demo app: stress test, node editor, mind map. |
| `benchmark` | Macrobenchmark suite behind the performance numbers. |

## License

Apache 2.0 — see [`LICENSE`](LICENSE).
