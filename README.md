# LazyCanvas

A virtualized, infinitely pannable and zoomable 2D canvas for Jetpack Compose.

> **Status: M3 — culling, gestures, level-of-detail.** Not published yet. On a
> Galaxy S20 FE at 120Hz, 10,000 nodes all on screen at once pan with ~2.7ms of
> frame budget to spare at P90. Selection (M4) and edges (M5) are not built yet.
> See [`DEVELOPMENT_PLAN.md`](DEVELOPMENT_PLAN.md).

## Why

Compose has no primitive for a pannable, zoomable canvas that renders arbitrary
composable content. Anyone building a whiteboard, node or graph editor, mind map,
diagram tool, floor plan, or seat picker hand-rolls one — and the hand-rolled
version composes every node eagerly, which is fine at 50 nodes and falls over at
5,000.

LazyCanvas is built around that one problem, and the performance claim is measured
on a physical device rather than asserted — see
[`DEVELOPMENT_PLAN.md`](DEVELOPMENT_PLAN.md) §6.3 for the numbers, the hardware, and
the case that still misses its target.

- **Real viewport culling.** Nodes declare their bounds in canvas space, so only
  what's actually visible gets composed — the same contract `LazyColumn` items
  have, in two dimensions.
- **Level of detail.** Zoomed far out, nodes drop to a single batched draw pass
  and are not composed at all. Composition, not drawing, is what kills naive
  implementations.
- **Zoom that doesn't re-layout.** Magnification is a draw-time transform, so
  zooming never re-measures the scene and text stays crisp instead of being
  rasterized at 1× and scaled up.
- **Connections included.** Edge routing, culling that correctly keeps
  offscreen-endpoint edges crossing the viewport, and hit-testing.

The performance claim is meant literally and is tracked by a benchmark suite in
CI, not asserted in a README.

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

Nodes declare their canvas-space bounds up front. That's what makes culling
possible without measuring: the canvas decides what to compose by intersecting
rects. It costs nothing in practice, because a node's position and size are
already application state — that's exactly what dragging a node mutates.

Inside a node, `zoom` and `detail` are available for content that should change with
magnification (labels, detail, counter-scaled handles).

## Level of detail

The single largest lever the canvas has. Composition — not drawing — is what makes
large scenes janky, so past a zoom threshold nodes stop being composed entirely and
render as draw commands instead:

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

Supplying `placeholder` is what opts a node into that tier — without one it keeps
composing at every zoom, which is correct but slower. Geometry arrives as primitives
rather than a `Rect` because this path can run for thousands of nodes per frame, and
`Offset`/`Size` are inline value classes while `Rect` is not.

## Two coordinate spaces

The one concept worth reading before using the library:

- **Canvas space** — unbounded content coordinates. Where your data lives. A
  node's position does not change when the user pans or zooms.
- **Viewport space** — pixels on screen. Where pointer input arrives.

```
viewport = (canvas - offset) * zoom
canvas   = viewport / zoom + offset
```

`CanvasState` owns `offset` and `zoom` and exposes `viewportToCanvas` /
`canvasToViewport` for both points and rects, so you never do this arithmetic by
hand. `visibleCanvasRect` is the region culling is computed against.

```kotlin
val state = rememberCanvasState()   // survives config change and process death

// Immediate, for driving from your own input handling.
state.pan(dragDelta)                // content follows the pointer at any zoom
state.zoomBy(pinchChange, centroid) // anchored: the point under your fingers stays put

// Animated, from a coroutine. Zoom interpolates geometrically, because
// magnification is perceived as a ratio rather than a distance.
state.animateZoomToFit(contentBounds, padding = 32f)
state.animateZoomTo(2f, focus = tapPosition)
```

Every camera mover shares a `MutatorMutex`, so a touch cancels an in-flight
animation instead of fighting it, and two animations can't interleave.

## Modules

| Module | Purpose |
|---|---|
| `lazycanvas` | The published library. Camera, culling, layout, gestures, edges. |
| `sample` | Demo app. |
| `benchmark` | Macrobenchmark suite backing the performance claims. |

## Building

```bash
./gradlew :lazycanvas:test
```

Requirements:

- **JDK 21.** Pinned via `gradle/gradle-daemon-jvm.properties`, because AGP 9.x
  and Kotlin 2.4 don't support JDK 26 (which is Homebrew's current default).
- **Android SDK platform 37** — the floor imposed by `androidx.core` 1.19+.
- A `local.properties` with `sdk.dir`, or `ANDROID_HOME` set.

### On the AGP 9 toolchain

This project applies **no Kotlin Gradle plugin anywhere**. That's deliberate: AGP
9 compiles Kotlin itself, and its new DSL is incompatible with the standalone
`org.jetbrains.kotlin.android` plugin — applying it fails the build. Kotlin is
still configured through the `kotlin { }` extension (explicit API mode, JVM
target); only the plugin application is gone.

## Roadmap

[`DEVELOPMENT_PLAN.md`](DEVELOPMENT_PLAN.md) has the full M0–M8 breakdown.
Current milestone: **M0 complete → M1 (culling spike + benchmark harness)**.

## License

Apache 2.0 — see [`LICENSE`](LICENSE).
