# LazyCanvas — Development Plan

*A virtualized, infinitely pannable and zoomable 2D canvas primitive for Jetpack Compose.*

---

## 1. Goal and positioning

Ship the only Compose canvas that survives 10,000 nodes, proven by a benchmark
suite rather than asserted.

Prior art exists but at toy scale:
[XingRay/compose-infinite-canvas](https://github.com/XingRay/compose-infinite-canvas)
(Maven Central, 0.2.0, 12 stars) already does pan/zoom, composable node content,
bezier connections, and box select — but has **no viewport culling**, which is the
entire hard part. So the concept is validated and unclaimed; the moat is the
engineering nobody has done, not the idea.

**Non-goals for v1**, listed so they can't creep in: ink/stylus drawing, shape
recognition, real-time collaboration, image/PDF export, minimap, alignment guides
and snapping, undo/redo. Each is a legitimate v1.x or companion artifact.

## 2. Locked decisions

| Decision | Value | Consequence |
|---|---|---|
| Platform | **Android only** | Desktop/web — where node editors are most common — are out of scope, and the existing competitor is multiplatform. Mitigation: `lazycanvas` must stay free of Android-specific APIs (no `android.graphics`, no `Context`), so a later CMP port is a build-file change plus input handling, not a rewrite. **Enforced as an architectural rule.** |
| Performance claim | **Headline feature** | The benchmark module is built in M1, not M7. The proof cannot be an afterthought. |
| Connections/edges | **In v1** | Roughly three extra weeks and a harder architecture: edge culling differs from node culling, edges need a node-geometry registry, hit-testing needs distance-to-curve math. Kept in the single `lazycanvas` artifact — edges add no new dependencies, so splitting would buy cosmetics and cost API plumbing. Layered internally so it can be extracted later without breaking callers. |
| Coordinates | `io.github.hagosalema:lazycanvas` | `io.github.*` is the fastest path through Sonatype Central Portal verification. |
| Name | LazyCanvas | No Maven Central or GitHub collision. Slight overload with Compose's `Canvas` (drawing) accepted, because the `Lazy*` prefix communicates virtualization instantly. |

## 3. Architecture

### 3.1 Coordinate spaces

Two explicit spaces, never converted implicitly — the most common source of bugs
in canvas UIs:

- **Canvas space** — unbounded content coordinates, where data lives.
- **Viewport space** — pixels on screen, where pointer input arrives.

`viewport = (canvas - offset) * zoom`, `canvas = viewport / zoom + offset`.
`CanvasState` owns `offset`/`zoom` and exposes conversions plus
`visibleCanvasRect` as public API. **Implemented in M0.**

### 3.2 Item model — declared bounds

Culling cannot require measurement, so nodes declare canvas-space bounds up
front. This is acceptable because node position and size are already application
state — that's what dragging mutates.

```kotlin
LazyCanvas(state = canvasState, modifier = Modifier.fillMaxSize()) {
    nodes(
        items = graph.nodes,
        key = { it.id },
        bounds = { Rect(it.x, it.y, it.x + it.w, it.y + it.h) },
    ) { node ->                       // NodeScope: zoom, detail, isSelected
        NodeCard(node)
    }

    edges(
        items = graph.edges,
        from = { it.sourceId }, to = { it.targetId },
        anchor = EdgeAnchor.Auto,
        routing = EdgeRouting.Bezier,
    )
}
```

The DSL takes `items` plus lambdas rather than eagerly building 10,000
descriptors per recomposition — the same interval model `LazyColumn` uses. Content
that must self-size may pass an unspecified size: it measures once, caches, and
reports back through state.

### 3.3 Culling

Uniform spatial grid hash keyed by canvas-space cells; the visible set is the
cells intersecting `visibleCanvasRect`. O(visible), not O(total), rebuilt
incrementally as nodes move. An R-tree is the upgrade path if profiling demands
it — a grid hash is the right call for scattered nodes and far easier to keep
correct under mutation.

### 3.4 Zoom strategy

Zoom is a **draw-time layer transform, not a re-layout**. Consequences, all
favorable: zooming never re-measures 10k nodes; text and vectors render crisp at
final resolution instead of being rasterized at 1× and scaled; Compose already
inverts layer transforms for hit-testing, so pointer input lands correctly for
free. The one thing this breaks is affordances that must not scale (selection
handles, labels), so `NodeScope` exposes `zoom` plus a `Modifier.constantSize()`
counter-scale helper.

### 3.5 Level of detail — the feature that makes 10k work

1. **Full** — normal subcomposition, interactive.
2. **Simplified** — composed, but the node opts into cheaper content via
   `NodeScope.detail`.
3. **Draw-only** — below a zoom threshold, nodes are **not composed at all**;
   they render as draw commands in one batched pass.

Tier 3 is the real lever: composition, not drawing, is what kills every existing
implementation, and at low zoom the difference is imperceptible.

### 3.6 Gestures

Pan; pinch-zoom anchored to the centroid; fling with momentum and friction;
rubber-banding at zoom limits; double-tap zoom; mouse/trackpad wheel zoom
(tablets, ChromeOS, desktop mode); `zoomToFit`/`zoomToNode`; animated camera
moves. Plus the conflict every canvas gets wrong: **node drag vs canvas pan vs
marquee select** arbitration, and nested-scroll interop inside a scrollable
parent.

### 3.7 Selection and edges

Selection: click, toggle, shift-range, marquee via spatial-index intersection,
`selectAll`, drag-move of a multi-selection.

Edges: straight / orthogonal / bezier routing; bbox culling that correctly keeps
offscreen-endpoint edges crossing the viewport; **batched into a single draw
pass** rather than one composable per edge; distance-to-curve hit-testing;
optional composable labels culled independently. Interactive edge *creation*
ships as primitives (anchor positions, drag callbacks); the full gesture is
deferred to 1.1, since every app wants different semantics.

### 3.8 Accessibility

Semantics per node, keyboard pan/zoom, and non-gesture camera actions, plus
TalkBack announcements for selection. Scoped modestly, not skipped — it's a
credibility marker. *Spatially-ordered focus traversal was dropped rather than
half-built; see §6.6 for why.*

## 4. Performance targets

Contractual, since performance is the headline. Measured on a physical device,
tracked in CI from M1:

- 10,000 nodes, **`frameOverrunMs` P50 ≤ 0** while panning and zooming — the median frame
  meets its deadline ✅ *(met on the reference device; §6.8)*
- 10,000 nodes, **`frameOverrunMs` P90 ≤ 0** — ✗ *not met; see §6.8*
- Cull + layout **under 2ms** per frame at 10k
- **Zero allocations** in the steady-state pan loop
- Composition count bounded by the visible set, **asserted in tests** ✅ *(M1)*

> **Revised again in M8 prep.** The single P90 target was split because P50 is met and P90
> is not, and conflating them let a passing median hide a failing tail. Three runs on the
> reference device put P90 in a 0.5ms band, so the ~+2ms miss is a real shortfall in the
> code rather than measurement noise — the work outstanding is optimisation, not
> instrumentation. P95 *is* thermally unreliable (a 6ms spread across the same runs) and no
> claim should rest on it. Details in §6.8.

> **Revised in M1.** The original target was "P90 frame time under 16ms", which
> is the wrong target: it silently assumes a 60Hz panel. The M1 test device runs
> at 120Hz, where the budget is ~8.3ms, so a 12ms frame passes the old target
> while visibly dropping frames. `frameOverrunMs` is measured against the actual
> deadline and is therefore refresh-rate independent — the only honest way to
> state this claim.

## 5. Toolchain

Verified working as of M0:

| Component | Version | Note |
|---|---|---|
| AGP | 9.3.1 | Built-in Kotlin; **no Kotlin plugin applied anywhere** |
| Kotlin | 2.4.10 | Via AGP's built-in compilation |
| Gradle | 9.6.1 | Config cache + build cache on |
| Compose BOM | 2026.06.01 | `api(platform(...))` so consumers inherit versions |
| compileSdk | 37 | Floor imposed by `androidx.core` 1.19+ |
| minSdk | 24 | |
| JDK | 21 | Pinned via `gradle/gradle-daemon-jvm.properties` |
| Docs | Dokka 2.2.0 | Javadoc jar wired into the publication |
| Publishing | vanniktech 0.37.0 | Central Portal |
| Benchmarks | androidx.benchmark 1.4.1 | Macrobenchmark + baseline profiles |

**Toolchain gotchas discovered in M0** (each cost a build failure, so they're
recorded rather than rediscovered):

1. AGP 9's new DSL is **incompatible** with `org.jetbrains.kotlin.android`.
   Applying it fails with a class-cast error. Built-in Kotlin is mandatory, and
   `android.builtInKotlin=false` is not a viable escape hatch. The `kotlin { }`
   extension still exists for configuration.
2. `androidx.core` 1.19+ requires `compileSdk = 37`.
3. **`LazyLayout` is churning.** It is `@ExperimentalFoundationApi`, one of its
   two `LazyLayout(...)` overloads is already `@Deprecated`, and
   `LazyLayoutMeasureScope.measure(index, constraints)` is deprecated in favour
   of `compose(index)` + `Measurable.measure(...)`. Relevant to the M1 decision:
   building the library's core on it means tracking that churn release to
   release.
4. **Public-ABI tracking** — *resolved in M6, see §6.6.* The original finding: the
   standalone `binary-compatibility-validator` plugin registers no tasks (it keys
   off the Kotlin plugin being applied), and KGP's experimental `abiValidation`
   fails with "provider has no value" because its Android variant wiring is
   incomplete. Both need re-evaluating before the API freeze.

## 6. Milestones

| # | Milestone | Exit criteria | State |
|---|---|---|---|
| **M0** | Scaffolding, CI, publishing pipeline | Library/sample/benchmark all build; `CanvasState` + 19 unit tests green; `publishToMavenLocal` produces AAR + sources + Dokka javadoc + POM + module metadata | **done** |
| **M1** | Culling spike + benchmark harness | 10k static nodes rendering; `SubcomposeLayout` vs `LazyLayout` decided **by measurement**; frame-timing benchmark running on device | **done** — see §6.1 |
| **M2** | Viewport + gestures | Pan/zoom/fling/limits/focal anchoring; animated camera moves | **done** — see §6.2 |
| **M3** | LOD tiers + perf pass | §4 targets met and locked into CI | **done** — see §6.3 |
| **M4** | Interaction | Node drag, selection incl. marquee, gesture arbitration | **done** — see §6.4. Nested-scroll interop deferred |
| **M5** | Edges | Three routing modes, edge culling, batched draw, hit-testing | **done** — see §6.5. Edge labels deferred |
| **M6** | A11y + API freeze | Semantics, keyboard nav, ABI tracking working, baseline committed | **done** — see §6.6 |
| **M7** | Docs + samples | Node editor and mind-map samples; Dokka site; README media | in progress |
| **M8** | 1.0.0 | Maven Central release, announce | |

### 6.1 M1 decision gate: measured result

**Device:** Samsung Galaxy S20 FE (SM-G781B), Android 13 / API 33, 120Hz panel
(~8.3ms frame budget). CPU clocks *not* locked, sustained-performance mode off —
so treat these as indicative, not lab-grade.

**Workload:** 10,000 nodes declared, 6 diagonal UiAutomator swipes per iteration,
10 iterations, `StartupMode.WARM`.

| Metric | SubcomposeLayout | LazyLayout |
|---|---|---|
| `frameDurationCpuMs` P50 | 6.09 | **5.07** |
| `frameDurationCpuMs` P90 | 12.28 | **11.45** |
| `frameDurationCpuMs` P99 | **15.51** | 15.82 |
| `frameOverrunMs` P50 | +0.39 | **−0.64** |
| `frameOverrunMs` P90 | +5.62 | **+4.80** |
| `frameOverrunMs` P99 | **+8.82** | +9.28 |

**Decision: build on `SubcomposeLayout`.**

The two are within ~1ms of each other. `LazyLayout` is marginally ahead at P50 and
P90 (~7% at P90, ~17% at P50, helped by prefetch); `SubcomposeLayout` is marginally
ahead at P99. With clocks unlocked, a sub-millisecond gap is not a decisive
performance result, so this is effectively a tie — and a tie goes to the stable
API. `LazyLayout` is `@ExperimentalFoundationApi` with an already-deprecated
overload and a deprecated `measure(index, constraints)`; adopting it means
tracking that churn through every Compose release, in the one file the whole
library rests on. Not worth ~1ms.

The `LazyLayoutCanvas` spike stays in the tree for this commit so the measurement
is reproducible from history, and is removed at the start of M2 — carrying two
implementations would double the surface every later milestone has to support.

**The performance target is not met yet, and that was expected at M1.**
`frameOverrunMs` P90 is ~+5ms against an 8.3ms budget: the 90th-percentile frame
misses its deadline on a 120Hz panel. Known headroom, all deferred by design:

1. **No level-of-detail yet (M3).** The draw-only tier — where zoomed-out nodes
   are not composed at all — is the single biggest lever, and none of it exists.
2. **Per-frame allocations.** The measure pass allocates two `ArrayList`s per
   frame, and the grid's `HashMap<Long, _>` boxes a key per cell visited. Both
   violate the zero-allocation target and are M3 work.
3. **Index rebuild granularity.** The spatial index rebuilds wholesale whenever
   the caller recomposes, even if one node moved.

### 6.2 M2 notes

Gestures moved into the library: `LazyCanvas` now handles its own input, and
`Modifier.canvasGestures` is public for anyone driving a `CanvasState` from their
own layout. The `LazyLayoutCanvas` spike was deleted, so only one implementation
is carried forward.

**Camera ownership is arbitrated by a `MutatorMutex`.** Every camera mover — a
fling, an `animateZoomToFit`, a finger on the screen — goes through it. Touch takes
`MutatePriority.UserInput`, so a new touch cancels an animation in flight instead of
fighting it, and two `animateTo` calls can't interleave into a garbled path.

**Two API constraints shaped the implementation** and are worth recording:

1. `AwaitPointerEventScope` is `@RestrictsSuspension`, so the pointer loop cannot
   suspend on the camera mutex. Instead a coroutine launched at gesture start holds
   the camera at user-input priority and is cancelled in a `finally` — a leaked
   holder would starve every later animation, since `MutatorMutex` refuses lower
   priorities.
2. Camera animations call `withFrameNanos`, so host-side tests need a
   `TestMonotonicFrameClock` in context; `runTest` alone throws. Coroutines started
   with `TestScope.async` also need the clock passed explicitly, since the scope's
   context is not the caller's.

**Zoom interpolates geometrically** (each animation step multiplies rather than
adds), because magnification is perceived as a ratio — a linear 1×→16× animation
spends most of its time looking zoomed in. The test asserts this against `offset`
as a progress oracle rather than against wall-clock samples, so it does not depend
on easing curve or frame cadence.

**Deferred from M2:** zoom rubber-banding at the range limits. Overshoot would
require `CanvasState.zoom` to hold an out-of-range value mid-gesture, which breaks
the invariant that `zoom` is always within `zoomRange` — a documented, tested
guarantee worth more than the bounce. Revisit with a separate overshoot value if it
proves worth the complexity.

**Re-measured after moving gestures into the library** (same device and workload
as §6.1, so the columns are comparable):

| Metric | M1 (sample-side pan, no fling) | M2 (library gestures + fling) |
|---|---|---|
| `frameDurationCpuMs` P50 | 6.09 | 6.47 |
| `frameDurationCpuMs` P90 | 12.28 | 12.87 |
| `frameOverrunMs` P90 | +5.62 | +5.97 |
| frame count (median) | 97 | 105.5 |

Gestures cost roughly 0.4–0.6ms at P50/P90. The ~9% rise in frame count is the
fling doing its job — the camera keeps moving (and keeps culling) after the finger
lifts, which is frames that previously did not exist. Still short of the
`frameOverrunMs` P90 ≤ 0 target; the fix is M3, not tuning here.

Verified on the device by hand as well as by benchmark: panning moves the camera
*further* than the raw swipe distance (fling coasting), new nodes compose as the
camera enters fresh territory, and zoom stays at exactly 1.00× throughout a pan.

**Known debt:** the test suite still uses the deprecated `createComposeRule`; the
v2 replacement switches to `StandardTestDispatcher` and may need explicit
synchronization, so migrating is its own task.

### 6.3 M3 results

**Level of detail, three tiers.** Below `LodThresholds.drawOnlyBelow`, nodes that
supplied a `placeholder` are not composed at all and render in one batched draw
pass; between the thresholds they compose with `NodeScope.detail == Simplified`;
above, `Full`. The draw-only tier is opt-in via `placeholder`, so a node with
nothing to draw can never silently vanish.

**The spatial index became compressed-sparse-row over flat `IntArray`s.** The
previous `HashMap<Long, IndexBuffer>` boxed a `Long` on every cell lookup, so a
query touching 40 cells allocated 40 objects *per frame of every pan*. CSR queries
allocate nothing and walk contiguous memory. Cell size now adapts so grid memory
stays bounded however far apart content is spread. All 13 pre-existing index tests
passed against the rewrite unchanged.

**Allocations removed from the measure pass:** reusable placeable/position buffers
instead of two fresh `ArrayList`s per frame, and node keys resolved once per rebuild
rather than per frame (`subcompose` needs an `Any` slot id, so an `Int` key boxed on
every visible node on every frame).

**An API correction worth recording:** the first draft of the placeholder API handed
callers a `Rect`. At fit-zoom that is 10,000 `Rect` allocations per frame — it would
have undone the entire allocation effort. The API now passes a reusable
`NodeDrawScope` exposing `left`/`top`/`width`/`height` as primitives, because
`Offset` and `Size` are inline value classes and therefore free, while `Rect` is not.
A `bounds` convenience property remains for cold paths, documented as allocating.

#### The bug the diagnostic found

`SubcomposeLayout` compares a slot's content lambda **by identity** and re-runs that
slot's composition when it differs. The measure pass allocated a fresh
`{ provider.Content(i, scope) }` per node — and the measure pass runs on every frame
of every pan. So every visible node was *recomposed on every frame*.

It was invisible in the 10k draw-only case (nothing composes there, so nothing can
recompose) and mild at 1× zoom (~20 nodes). It took the middle tier — ~125 composed
nodes at 0.4× — to expose it, which is exactly the regime a real node editor lives
in. The fix caches one stable lambda per node index, dropped when the provider
changes so content cannot go stale.

Worth recording how it was found: the working hypothesis was that per-node `Text`
explained the slow frames, and the measurement refuted it — panning with *no text at
all* was 2.5× worse. The distinguishing variable was composed-node count, and the
implied ~0.11ms per node per frame was the tell, since a node that is already composed
and merely re-placed should cost almost nothing.

#### Measured (Galaxy S20 FE, 120Hz, ~8.3ms budget)

| Case | frameDuration P90 | frameOverrun P90 | Before the lambda fix |
|---|---|---|---|
| `panZoomedOut` — 10k nodes on screen, draw-only tier | 3.74ms | **−3.81ms** | −2.66ms |
| `pan` — 1× zoom, ~20 nodes at Full detail | 9.96ms | +3.39ms | +5.31ms |
| `panSimplified` — 0.4× zoom, ~125 nodes, no text | 12.47ms | +6.35ms | **+31.24ms** |

**The §4 target is met.** At 10,000 nodes — the number the target names — every
percentile beats the deadline, P99 included (−1.40ms). The canvas's own per-frame
overhead is therefore comfortably inside budget: culling 10,000 nodes and drawing
10,000 batched rects costs 3.74ms at P90.

**The composing tiers still exceed the deadline at P90 on this device**, and that
should not be hidden behind the headline. Marginal cost is now ~0.024ms per composed
node (from the 20-node and 125-node cases), which is reasonable; the stubborn part is
a ~10ms floor at only 20 nodes. Arithmetic across the two cases points at the
sample's per-node `Text` (~0.3ms each, ~6ms for 20 nodes) rather than canvas
overhead — but that is an **inference from two data points, not a measurement**.
Confirming it needs a run with labels disabled at 1× zoom.

**Measurement caveats:** CPU clocks are unlocked and sustained-performance mode is
off, and `frameCount` variance was high in this run (CoV 0.39 for `pan`, and the
whole suite took 11.5 minutes versus 2.5 earlier, suggesting thermal effects). Treat
single-millisecond differences as noise.

**CI gap:** none of this runs in CI. GitHub-hosted runners have no device, and
emulator frame timing is not evidence. The benchmark is currently a local gate,
which means performance regressions can land unnoticed. Options for later: a
self-hosted runner with a device attached, or Firebase Test Lab.

### 6.4 M4 results

**Selection** is keyed by node key, not index, because indices shift when the caller
inserts or reorders items and a selection that silently jumps to other nodes is worse
than none. Nodes read `NodeScope.isSelected`, which required one scope object per node
rather than one shared instance — a shared mutable scope would report whichever node
composed last.

**Node dragging reports deltas; it does not own positions.** `onNodeDrag(keys, delta)`
hands back a canvas-space delta and the caller updates their own data. That is the only
arrangement that works when bounds come from caller lambdas, and it keeps the canvas
out of the business of owning application state. Dragging a selected node moves the
whole selection; dragging an unselected one selects just it first.

**Arbitration**, decided once when the pointer passes touch slop:

| Gesture | Outcome |
|---|---|
| One finger, starting on a node, `onNodeDrag` supplied | moves the node(s) |
| One finger, starting on a node, no `onNodeDrag` | pans the camera |
| One finger on empty canvas, `dragMode = Pan` | pans the camera |
| One finger on empty canvas, `dragMode = Marquee` | draws a marquee, selects what it touches |
| Two fingers, anywhere | always the camera — pinching while dragging a node is nobody's intent |
| Tap | selects the node under it, or clears the selection |

**One gesture loop owns everything, taps included.** The obvious structure — a
`detectTapGestures` modifier beside the drag modifier — did not work: with both on the
canvas node, the tap detector never received its down, and swapping which one was
inner changed nothing. A single loop is also the right shape, since deciding between
"drag a node", "pan the camera" and "draw a marquee" needs one place that sees the
whole gesture. Taps are therefore detected as "gesture that never passed touch slop",
and double-taps by comparing pointer uptimes.

**Two bugs worth recording:**

1. `pointerInput` keys must be stable. `interactions` and `flingSpec` were being
   rebuilt every recomposition, which restarts the gesture coroutine and silently
   drops the gesture in flight. Callbacks and drag mode are now read through
   `rememberUpdatedState` so the key object itself can stay stable.
2. The double-tap baseline started at `0L`, and pointer uptimes start near zero on
   some devices and under Robolectric — so the *first* tap looked like the second half
   of a double tap and fired a stray zoom. Now a `Long.MIN_VALUE` sentinel, checked
   before the subtraction to avoid overflow.

**A benchmark correctness fix:** once the sample gained node dragging, its swipes
started dragging nodes instead of panning, so the frame benchmark was measuring the
wrong workload. The sample gained a "Lock" toggle that disables node dragging, and
every pan benchmark now presses it during setup. Worth noting as a general hazard:
a benchmark can keep reporting healthy numbers for a workload it is no longer running.

**Verified on device** (Galaxy S20 FE), not just in tests: tapping a node shows
"1 selected" and a white border, dragging moves that node out of its grid slot, and
the camera stays at 1.00× throughout.

#### Unresolved: the M4 benchmark run regressed at high percentiles

| Case | frameOverrun P50 | P90 | P95 | M3 P90 |
|---|---|---|---|---|
| `panZoomedOut` | −3.61 | **+16.38** | +22.95 | −3.81 |
| `pan` | −0.75 | +7.87 | +11.86 | +3.39 |
| `panSimplified` | +2.38 | +10.24 | +53.56 | +6.35 |

P50 is essentially unchanged and still beats the deadline zoomed out, but the tail
blew up. That shape — healthy median, exploding P90–P99, a P95 of 53ms in one case —
looks like thermal throttling or background interference rather than a systematic
per-frame cost, and the device had been running benchmarks back-to-back on charge.
Against that, M4 did add work to the draw path (a `drawWithContent` pass for the
marquee) and to composition (`isSelected` subscribes each visible node to the
selection map), so a real regression cannot be ruled out from one noisy run.

**This is explicitly unresolved.** Distinguishing the two needs a controlled re-run:
cooled device, locked clocks, nothing else installed or running. Until then the M3
numbers stand as the last trustworthy measurement, and the performance claim should
not be restated on the basis of this run. It is also a second argument for getting
benchmarks onto dedicated hardware rather than a phone that happens to be plugged in.

**Known limitation:** a dragged node draws in declaration order, so it can slide
*behind* later nodes. Editors normally bring the dragged or selected node to the
front; that needs per-node z-order control, which is not built.

**Deferred: nested-scroll interop.** Making the canvas cooperate with a scrollable
parent means implementing a `NestedScrollConnection` and deciding when the canvas
should hand back an unconsumed pan — a design question in its own right (does a canvas
inside a vertical scroller ever release the gesture, and on which axis?). Shipping it
half-considered would bake in the wrong answer, so it is its own task rather than a
tail-end of M4.

### 6.5 M5 results

**Edges are drawn, never composed.** A graph's edges outnumber its nodes — the sample
has 19,800 against 10,000 — and a composable per edge would spend the frame budget on
things that are only ever a stroke. A test asserts this directly: 5,000 edges between
two nodes still produce exactly two compositions.

**Endpoints are node keys**, resolved against the nodes declared in the same canvas via
a key-to-index map built during rebuild. An edge naming a key no node claims is
**skipped, not fatal** — graph data routinely outlives the nodes it points at, and
throwing would turn a stale reference into a crash.

**Culling is by edge bounds, not endpoints.** This is the case that makes edge culling
genuinely different from node culling: an edge whose *endpoints are both offscreen* can
still cross the viewport, so culling on endpoints would make it vanish mid-pan. Bounds
include bezier control points, since a cubic lies inside its control hull — conservative
on purpose, because over-reporting costs a wasted stroke and under-reporting is a
visible bug. Both cases are tested.

**Geometry is resolved once per rebuild, not per frame.** Anchor points only move when
node positions do, and node positions only move when the caller recomposes; panning and
zooming just re-test cached bounds. At 19,800 edges that is ~20k float comparisons per
frame, which is cheap but still O(edges) — indexing edges spatially is the next step if
it ever shows up in a profile.

**Three routings** — `Straight`, `Orthogonal`, `Bezier` — plus two anchor modes. `Auto`
scales the centre-to-centre ray until it meets the node border, so edges touch borders
instead of disappearing under nodes; `Center` runs them underneath.

**`scaleStrokeWithZoom`** exists because both answers are right: an edge that is part of
the artwork should scale with the camera, and a hairline connector should stay a hairline
at every zoom. When false the width is divided by zoom to cancel the layer transform.

**Hit-testing** measures true distance to the routed path — per-segment for orthogonal,
16 samples for bezier — with tolerance given in *screen* pixels and converted to canvas
units, so the target stays the same physical size at any zoom. Nodes win ties: an edge
running under a node is unreachable, which matches what the user sees.

**Allocation care in the draw pass:** one `Path` reused across edges and frames, and the
`Stroke` object reused whenever consecutive edges share a width — the common case, since
most graphs stroke every edge alike. Without that, a graph allocates a `Stroke` per edge
per frame.

**Verified on device:** 19,800 edges render as hairlines attached to node borders, and
tapping a node still selects it. Also fixed a sample bug this exposed — Android 15+
draws edge-to-edge by default, so the header was sliding under the status bar.

**Not re-benchmarked.** The Galaxy S20 FE used for every previous measurement was
disconnected and a different phone (SM-S936N, API 36) is attached now, so any new frame
numbers would not be comparable with §6.1–6.4. The §6.3 numbers remain the last
trustworthy measurement, and the §6.4 high-percentile regression is still unresolved.
Both want the same thing: a controlled re-run on known hardware.

**Deferred: edge labels.** Composable labels anchored to an edge midpoint need their own
culling pass (a label can be onscreen while most of its edge is not) and would reintroduce
per-edge composition, which is exactly what this milestone avoided. It deserves a
deliberate design rather than a tail-end addition.

### 6.6 M6 results

#### Public ABI tracking now works

The blocker recorded in §5 is resolved, and the cause turned out to be mundane: KGP's
`abiValidation.binariesSource` has **no default value**, so the "provider has no value"
failure was an unset choice rather than broken Android wiring. Setting it, however, still
fails for all three enum values (`MAIN_COMPILATION`, `NON_TEST_COMPILATIONS`,
`MAVEN_PUBLICATIONS`) — its compilation lookup finds nothing under AGP 9's built-in
Kotlin. The standalone `binary-compatibility-validator` plugin remains unusable for the
original reason: it keys off the Kotlin plugin being *applied*, which AGP 9 forbids.

So the dump is hand-rolled: `javap` over the release AAR's classes, filtered and sorted
into `lazycanvas/api/lazycanvas.api`, with `checkPublicApi` wired into `check` and into
CI. Tasks: `dumpPublicApi` to regenerate, `checkPublicApi` to verify.

**The filtering was the whole difficulty**, and getting it wrong would have produced a
gate nobody trusts:

1. Kotlin `internal` **classes** compile to public JVM classes, so `SpatialIndex`,
   `EdgeProvider` and friends appeared as API. Filtered by scanning sources for
   `internal` type declarations.
2. Internal top-level **functions and properties** are not name-mangled either, so
   `canvasInput` and `panStepDelta` looked like API too. Same scan, extended to
   callables plus their generated `get`/`set` accessors.
3. Functions taking an inline value class get a `-HASH` suffix (`Offset` is a `long`
   underneath), so `edgeBounds` appears as `edgeBounds-Wko1d7g` and name matching
   missed it. Identifiers cannot contain `-`, so anything after one is mangling and is
   stripped *for matching* — the printed signature keeps it, because the mangled name
   is the ABI.
4. Kotlin `private` classes compile to package-private, and javap reports visibility, so
   they filter themselves out by requiring `public`.
5. File facades left with nothing public in them are dropped as noise.

**The gate was verified to actually fail**, by adding a throwaway public function and
watching `checkPublicApi` reject it, then reverting. A gate that cannot fail is worse
than no gate, and this session already produced one benchmark that was silently
measuring the wrong workload.

Result: 22 public types, no implementation detail. The scan is a heuristic; the tidier
alternative is moving implementation types into an `.internal` subpackage and filtering
on that, which also warns off Java consumers. That is a whole-codebase move and was not
worth doing in the same breath as freezing the API.

#### Accessibility

The point of this work is not decoration: a pannable, zoomable canvas is **unreachable**
for a screen-reader or switch user, because panning is a gesture they cannot perform, so
everything past the first viewport may as well not exist. `CanvasAccessibility` therefore
adds, in order of importance:

- **Camera controls that are not gestures** — pan and zoom as custom accessibility
  actions, plus keyboard control (arrows pan, `+`/`-` zoom, `0` resets). Tests assert the
  actions *actually move the camera*, not merely that they are present.
- A canvas description that states what can be done, not just what the widget is.
- Per-node labels and `selected` state, so selection is announced.

It is opt-in via a nullable parameter, and the per-node semantics wrapper is only added
when enabled — so the common path keeps one layout node per node instead of two.

**Deliberately not built:** custom traversal ordering. A first draft had
`NodeTraversalOrder` and a reading-order sort, then hit a real conflict: Compose derives
both draw order and semantics order from placement order, so placing in reading order
would change z-order. Resolving it properly means per-node `traversalIndex`, which
changes every frame as the camera moves and would need a recomposition path of its own.
Shipping the enum without that would have frozen dead API into 1.0, so it was removed
rather than left half-wired; Compose's own spatial semantics ordering applies in the
meantime.

### 6.7 M7 notes

**Three samples** behind a chip switcher: `StressDemo` (10,000 nodes, 19,800 edges — kept
first in the list because the macrobenchmark launches the activity cold and drives this
screen by button label), `NodeEditorDemo` (a 7-node pipeline with bezier edges on node
borders, node dragging, marquee, and edge taps), and `MindMapDemo` (radial, with two
`edges()` calls at different routings to show routing is per-call rather than per-canvas).

**Dokka** now sets a module name, links every declaration back to its source line, and has
`reportUndocumented` on — which found 12 undocumented public declarations. All documented;
the docs build is clean.

#### The bug only a screenshot could find: canvas units are pixels

Both samples originally authored node sizes as raw numbers (`96f` tall), which is ~27dp on
a 3.5×-density screen. Labels clipped to invisible marks. **Nothing in the test suite could
catch this** — host-side tests run at density 1.0, where the same numbers look fine. It
took rendering on a real screen and looking at it.

The samples now author layout in dp and multiply by density, and the README documents the
rule, because a caller will hit it exactly once and be confused for an hour.

#### Process notes worth keeping

- A `str.replace` in a patch script **fails silently** when the search text does not match.
  Two edits this milestone appeared to succeed and changed nothing; both were caught only
  by grepping for the result afterwards. Prefer tools that error on a missed match.
- The shell's working directory reset mid-session, so relative paths briefly pointed at a
  different repository. Nothing was corrupted, but absolute paths are the fix.
- In zsh, a command stored in a variable is not word-split, so `$ADB shell ...` tries to
  exec the whole string as one filename. Scripts belong in a file run with `bash`.

#### Media was captured on an emulator

Screenshots and the README recording come from a Pixel 9 Pro XL emulator, which is fine
for showing what the library draws and useless for frame timing. See §6.8 for the
measurement work, which is on hardware.

### 6.8 Settling the performance question

**Reference device, from here on: Samsung Galaxy S25+ (SM-S936N), Android 16, 120Hz
(~8.3ms budget), on battery** — not charging, so no charging heat — with no emulator
running. The Galaxy S20 FE used for §6.1–6.4 is gone, so **those numbers are historical
and do not compare**: cross-device frame timing says nothing useful.

Three runs of identical code, `panZoomedOut` (all 10,000 nodes on screen, draw-only tier):

| Run | `frameOverrun` P50 | P90 | P95 |
|---|---|---|---|
| 1 — first of the session | −3.96 | +1.90 | +10.92 |
| 2 — immediately after run 1 | −3.33 | +2.39 | +16.72 |
| 3 — after 6 minutes idle | −3.70 | +2.11 | +11.46 |

And the other two cases (run 1 → run 2), for scale:

| Case | overP90 run 1 | run 2 |
|---|---|---|
| `pan` — 1× zoom, ~20 nodes | +3.69 | +7.26 |
| `panSimplified` — 0.4×, ~hundreds of nodes | +14.44 | +24.20 |

#### What this establishes

1. **P50 is met and reproducible.** The median frame is 3.3–4.0ms *inside* the deadline
   with 10,000 nodes on screen. That is the claim the README makes.
2. **P90 misses by ~2ms, and it is not noise.** Three runs land in a 0.5ms band
   (1.90 / 2.39 / 2.11). This is a genuine shortfall in the code, so the outstanding work
   is optimisation, not better instrumentation.
3. **P95 is thermally unreliable** — a 6ms spread across the same three runs, with partial
   recovery after idling. No claim should rest on it.
4. **The worst case is mid zoom, not the biggest scene.** `panSimplified` at 0.4× is 6–10×
   worse at P90 than the 10,000-node draw-only case, because hundreds of nodes are
   *composed* there. That is the regime a real node editor sits in, and it is the same tier
   that concealed the lambda-identity bug in §6.3 — the next optimisation target should be
   there, not in the headline case.

#### Corrections to earlier claims in this document

- §6.4 attributed the high-percentile regression to probable thermal throttling. Thermal
  drift is real but, at P90, small (±0.25ms here) — far too small to explain that
  excursion. The honest position is that **the M3-vs-M4 comparison is unanswerable**: the
  hardware it was measured on is gone. It is not resolved in the code's favour.
- An earlier draft of §4 claimed P90 could not be measured precisely enough to judge. That
  was wrong, and stated before the third run existed to check it. P90 is repeatable; the
  code simply does not meet it.

#### Methodology limits worth stating

Clocks are not locked (that needs root or a lab rig), there is no cooldown between the
three benchmark tests within a run, and 10 iterations is thin for tail percentiles. Those
limits are why P95 is untrustworthy here. They do **not** undermine the P50 result or the
P90 shortfall, both of which reproduce. Fixing them properly means a device with locked
clocks or Firebase Test Lab, which is the same infrastructure the CI gap needs.

### 6.9 Fixing the P90 tail

Four hypotheses, two wrong, one wrong in an instructive way. Every number below is a
*within-run* comparison — variants measured minutes apart in one thermal window — because
cross-run comparisons on this hardware drift far more than the effects being measured.

#### 1. Edge draw calls — right, but not where expected

Edges claimed to batch "into one draw pass", and did: one pass with **one `drawPath` per
edge**. Consecutive edges sharing a colour and width now accumulate into a single path and
a single call, which for a uniform graph is one call instead of hundreds.

Measured on battery: the 10,000-node case improved from P90 +1.90ms to **+0.23ms**, P50
−3.96 to −5.68. Mid zoom — the target — did not move. Right diagnosis, wrong case.

Batching is gated on visible-edge count (`MinEdgesToBatch`), because with few edges visible
it measured *worse*: one path spanning widely separated edges has enormous bounds. The gate
lets each regime take the cheaper route.

#### 2. The accessibility wrapper — refuted

M6 wraps each node in a `Box` to carry semantics, which doubles layout nodes when
accessibility is on, and the benchmark's demo has it on. Disabling it changed nothing at any
zoom. The wrapper is not a measurable cost, and the M6 concern was unfounded.

#### 3. The node budget — right idea, harmful first attempt

Zoom is only a proxy for how much a frame costs; the node count is the cost. So
`LodThresholds.maxComposedNodes` drops to the draw-only tier when too many nodes are
visible, whatever the zoom.

The first attempt **made mid zoom worse**: P90 29.37ms with the budget on against 23.90ms
with it off. The default (256) sat almost exactly on the ~264 nodes mid zoom produces, so
panning oscillated across the threshold, tearing down and rebuilding hundreds of
compositions every few frames. A hard threshold placed at a typical value is the worst
possible setting.

That result did not disprove the idea — it meant the idea had never run. A three-way
comparison in one window separated the two:

| mid zoom | P50 | P90 |
|---|---|---|
| budget firmly engaged (10) | −0.96 | **7.75** |
| budget at the boundary (256) | 2.53 | 29.37 |
| budget off | 1.82 | 23.25 |

Drawing rather than composing is worth **~15ms at P90**. The threshold was the problem.

#### 4. Hysteresis — the fix

The budget now latches: it engages above `maxComposedNodes` and releases only below 75% of
it, so a pan cannot oscillate it. The default moved to 128, well clear of the counts that
produced the numbers above.

| mid zoom, shipping config | P50 | P90 | P95 |
|---|---|---|---|
| budget off | +1.87 | 21.11 | 31.45 |
| **budget 128 + hysteresis** | **−2.24** | **6.77** | 13.26 |
| budget 10 (firmly engaged) | −1.47 | 6.63 | 12.67 |

The shipped setting matches the firmly-engaged case, so the thrash is gone, and beats
budget-off by ~14ms at P90. Mid zoom now meets the P50 target as well (+1.87 → −2.24).

#### What this leaves

Mid zoom is no longer the worst case; it is now comparable to the others. P90 still exceeds
zero everywhere, so the split target in §4 stands: **P50 met, P90 not**. The remaining tail
is Compose's own per-node cost for caller content, which the library can bound — that is
what the budget does — but cannot make cheaper.

**A note on process.** The first budget attempt would have shipped as a regression on the
strength of a principled-sounding argument. What caught it was measuring the *shipping
configuration* rather than assuming it inherited a related result, and comparing variants
inside one run rather than across runs. Both are cheap; neither is optional.

M0 put publishing first deliberately. Signing keys, Sonatype verification, and CI
secrets are where solo library projects stall, and discovering that in M8 is how a
project dies at 0.9.

## 7. Publishing

Mechanics live in [`PUBLISHING.md`](PUBLISHING.md). Summary:

- `com.vanniktech.maven.publish` → Sonatype Central Portal, GPG-signed
- Release triggered by a `v*` tag; the workflow refuses a tag that disagrees with
  `VERSION_NAME`, and refuses SNAPSHOTs
- Upload lands as a staging deployment; **releasing is manual**, so a bad tag
  never becomes an immutable public artifact
- SemVer: `0.x` through M7 signalling API churn, `1.0.0` at M8
- Consumer hygiene: consumer ProGuard rules, baseline profile in the artifact,
  Dokka API docs on GitHub Pages
- Launch: README GIFs above the fold (highest-leverage asset for a visual
  library), then r/androiddev, Android Weekly, jetc.dev, Kotlin Slack `#compose`

## 8. Risks

1. **The `LazyLayout` vs `SubcomposeLayout` choice** — highest technical risk.
   `LazyLayout` offers prefetch and composition reuse but is experimental and can
   break across Compose versions; `SubcomposeLayout` is stable and offers reuse
   via `SubcomposeSlotReusePolicy`. M1 is a spike with a **measured** decision
   gate, not an assumption.
2. **Gesture arbitration** (node drag vs pan vs marquee) — most likely piece to
   feel subtly wrong. Needs physical-device testing, not emulator.
3. **Edge culling correctness** — the offscreen-endpoints case is easy to get
   wrong and produces visible popping.
4. **Scope creep** — mitigated by the §1 non-goals list.

## 9. Open items

- Benchmark target device not yet chosen; the performance claim is only as
  credible as the hardware it's measured on.
- Sonatype Central Portal account, namespace verification, and GPG key are not
  set up yet — see [`PUBLISHING.md`](PUBLISHING.md). Needed before M8, but worth
  doing early since it's the classic stall point.
- GitHub repo not created yet. **Decided: it lives under the personal account
  `HagosAlema`**, not a dedicated org — an org named `hagosalema` is impossible
  because GitHub shares one namespace between users and orgs and that name is
  already the personal account. An org remains available later: GitHub transfers
  repos and sets up redirects automatically, so this doesn't foreclose anything.
  Coordinates stay `io.github.hagosalema`, verified against that account.
