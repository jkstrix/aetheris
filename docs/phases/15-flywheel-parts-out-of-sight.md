# Flywheel's parts out of sight: drawn only in view, written down only within reach (E12), and nothing done with nothing there (E14)

Date: 2026-11-30. Open items E12 ("Flywheel's parts out of sight are all drawn and read back") and E14 ("Flywheel's pass
into the G-buffer costs half a millisecond with nothing of Flywheel's there"). Branch `opt-f`, merged with `main` at
96ef00e. **Nothing here has run in the game or on the graphics card.** Every figure below is marked as measured (on the
CPU, in a unit test, on this machine), counted (from the code, for a made-up base) or reasoned. "To check on the card" at
the end says how to settle what is not.

## In short

- **Drawing.** The engine's Flywheel backend (`aetheris:gbuffer`) drew every instance of every loaded block entity visual
  into the G-buffer every frame. Now each instance has a sphere that holds it, worked out on the CPU from the bytes it is
  sent to the GPU as; the instances are listed once a frame against the four side planes of the view Flywheel draws with,
  and those in view are tested on the GPU against the depth pyramid the terrain built this frame from what it drew. The
  vertex shader draws by the list: an instance out of view, or hidden behind the terrain, is not drawn. An instancer
  with nothing listed is not drawn at all.
- **Writing down for the tracer.** Only instances within 256 blocks of the camera are written down and read back, in
  view or not: the reach the entities and the game's own block entities are given to the tracer within. Drawing and
  writing down still share one pass: an instance written down and not to be drawn is written down and put outside the
  picture by its vertex shader.
- **Nothing there (E14).** With nothing of Flywheel's that can go into the G-buffer, the pass used to wait for Flywheel's
  frame work (`FlwTaskExecutor.syncPoint`) before it found that out, and wrote an empty frame down for the tracer every
  frame (the "573 results in 573 frames"). Now it asks first, without waiting, and does nothing at all: no wait, no state
  saved or put back, no capture, no fence, no result. The tracer is told once, when it still has parts to lose.
- **Second round, after the card** (at the end: "Second round"): the culling was right but the cost did not move, and
  `syncPoint` was 1 µs. The cost followed what was written down for the tracer, every frame, in reach or not in view. Now
  a draw is written down only when its parts changed (moved by themselves, changed, came into reach, or are not held);
  still lamps, signs and machines cost nothing after their first capture; with nothing in view and nothing to write down,
  the pass is left out. Its pieces are now in the whole-frame report, each on its own line.

## How Flywheel culls, and what an instancing backend can take of it

Read in Flywheel 1.0.6's decompiled sources and Create 6.0.10's jar:

- **Flywheel's instancing backend** (`InstancedDrawManager`, which the engine's `GbufferDrawManager` is a split copy of)
  culls nothing: each draw is `glDrawElementsInstancedBaseVertex` of the instancer's whole count.
- **Flywheel's indirect backend** (`IndirectDrawManager.render`) builds a depth pyramid of its own from the main target's
  depth at its own draw (`DepthPyramid.generate`), then runs a compute shader per instance type
  (`flywheel:internal/indirect/cull.glsl`, compiled with the type's cull shader by `IndirectPrograms.createCullingCompiler`).
  For each instance it takes the model's bounding sphere (`Model.boundingSphere()`, kept in its model descriptor), turns it
  by the instance type's `flw_transformBoundingSphere` (the cull shader each `InstanceType.cullShader()` names: e.g.
  `create:instance/cull/rotating.glsl` adds the distance of the sphere's centre from the block's middle to the radius and
  moves it by `pos`), then by the embedding's matrix (a contraption's or sub-level's) from its matrix buffer, tests it
  against six packed frustum planes, projects it and compares with four texels of its pyramid; survivors are compacted
  into an instance list and drawn indirect.
- **What can be reused.** Not the GPU programs: the cull compute shaders are assembled against the indirect backend's own
  storage layout (pages, model descriptors, `SsboInstanceComponent`), which an instancing backend does not have, and
  building programs of Flywheel's from outside would mean more reflection into its package-private compiler. What carries
  over is the method and its data: the model sphere (public API), and what each type's cull shader does with the instance's
  fields, worked here on the CPU from the very bytes the type's writer makes (`InstanceType.writer()`, `layout()`). And the
  pyramid need not be built again: the terrain already has one of this frame, made before Flywheel's parts are drawn.
- **Where Flywheel's own spheres fall short** (found while checking them against the vertex shaders, and held by tests):
  Create's rotating and scrolling spheres are centred on the model's sphere moved by `pos`, while the vertex shader turns
  about the block's middle; for a model whose sphere is not about the middle the turned tip can leave the sphere
  (`createsOwnSphereForATurningPartCanLeaveItsTipOutWhichTheEnginesDoesNot`). Flywheel's `transformBoundingSphere` scales
  the radius by the longest column, which is less than a shear can stretch. Create's fluid sphere leaves out the height
  squeeze by `progress`. The engine's spheres hold in every case (below).

## What was built

| Part | Where | What it does |
|---|---|---|
| Spheres and lists | `terrain/PartCulling.java` (engine, no game classes) | A sphere for each kind of instance, made sure to hold whatever its vertex shader does: turned about the block's middle (Create's rotating and scrolling), placed by a matrix with a stretch bound that holds for shears (Flywheel's transformed and posed, Create's scrolling-transformed), squeezed then placed (Create's fluid), turned by any quaternion, unit or not (Flywheel's oriented), stretched flat (Flywheel's shadows). The four side planes of a view; the reach; the lists (for each instancer: entries for the tracer first, in index order, then those only in view; the top bit of an entry says "draw it"); and the pyramid test written again for the CPU, for the tests |
| Which types | `compat/flywheel/InstanceBounds.java` | A type is known by its cull shader and vertex shader resource names together, and its layout must have the expected element at the expected kind (`pos` vec3 float, `pose` mat4 float, and so on), read from `Layout.asMap()`. No class of Create's is named. Unknown types, other mods' or a later version's, have no reader |
| The spheres kept | `compat/flywheel/CullingInstancer.java` | Flywheel's `InstancedInstancer`, made by the backend's `create` in its place, keeping a sphere per instance: worked out again for each instance marked changed, by writing it with its type's writer into memory of its own and reading the sphere off, just before Flywheel writes the same instance to its buffer (`updateBuffer`) and also when the frame is listed. Listed only when its type is known, it is in Flywheel's world space (not an embedding), its model's sphere makes sense, and every mesh's material vertex shader is one of Flywheel's that leave the place alone (`default`, `wireframe`, `glint`); otherwise drawn whole as before |
| The listing | `GbufferDrawManager.cull` | After Flywheel's frame work and before its preparing: every instancer with a G-buffer mesh, listed or counted as drawn whole. The view is Flywheel's own `flw_viewProjection` (the frame context's matrix translated by the camera's place relative to the render origin, as `FrameUniforms.update` makes it); the reach is 256 when Flywheel Shadows are on and there is a tracer, none otherwise |
| The GPU's side | `terrain/PartOcclusion.java`, `shaders/cull/parts.comp` | The entries sent to a buffer the vertex shader reads (binding 6); the spheres in view sent as tests, run against the terrain's pyramid with the matrix Flywheel draws with (the terrain's own `hidden` test from `cull/sections.comp`, the same sums), which clears the "draw it" bit of a hidden part; how many it hid read back a frame or two later for the report, one count in flight, nothing waiting. Made when first given something. With no pyramid this frame (no sections drawn) the parts in view are all drawn |
| The frame given the pyramid | `TerrainRenderer` (three small changes), `GbufferGuest.Frame` | The renderer makes the `PartOcclusion`, tells it each solid pass whether the pyramid was built this frame, and hands it to the guest in the frame |
| Drawing by the list | `GbufferDrawManager.drawGbuffer`, `assets/aetheris/flywheel/gbuffer.vert` | A listed instancer's draws draw its entries (`PooledMesh.draw(count)` after `InstancedInstancer.bind`, which is what Flywheel's `InstancedDraw.render` does with the whole count); the shader reads its entry, unpacks that instance, and leaves out what is neither drawn nor written down before any of Flywheel's work. One with no entries is not drawn, no program bound. The capture reserves only the entries for the tracer |
| E14 | `GbufferEngine.wantsGbuffer`, `FlywheelGuest`, `ShapeCapture.idle` | Asked before waiting for Flywheel's work: the G-buffer draws the last preparing left and the instancers queued to be set up (a concurrent queue). With neither, nothing is done; Flywheel's own draw does the frame as Flywheel's own engine does (its preparing and all its draws, solid ones among them). The capture is made only when first there is something to write down, and an idle frame writes nothing unless the tracer has parts to lose |
| Everything culled | `GbufferDrawManager.nothingListed` | With Flywheel's things loaded but none in view or reach, the G-buffer pass is left out after the listing (no state saved or put back); the preparing is done at Flywheel's draw, as E11 did it when there was nothing |
| Report | `GbufferDrawManager.describe`, `GbufferEngine.describe` | The "moving structures:" line now goes on: `instances into the G-buffer: N, of them V in view (W of a kind drawn whole), C written down for the tracer; behind the terrain H of T in view (counted a frame or two late); waited X us for Flywheel's frame work` |
| Test plumbing | `build.gradle` | The test task gets the paths of Flywheel's and Create's jars (as files, for their GLSL: no class of theirs is loaded) |

### Why this design

- **Spheres on the CPU, the pyramid on the GPU.** The CPU knows the view exactly, this frame; it can skip whole draws (and
  their program binds and uniforms) when an instancer has nothing listed, and it decides what is written down for the
  tracer, so the capture's layout (which instances, in what order) is known before the draw, as `ShapeCapture` needs it,
  with no count to read back. The pyramid is on the GPU, and a read-back of it would be a frame late; so the parts in view
  are tested there, in one small dispatch, and the result is only a cleared bit the vertex shader reads.
- **Kept up to date by Flywheel's own changed marks.** A sphere is worked out again only for instances Flywheel itself
  writes to the GPU again, from the same bytes. A base standing still costs the listing alone each frame, measured at 8 µs
  for 2,000 instances (below); a turning cog's instance is not changed by turning (the turning is in its shader).
- **A part hidden or out of view returns before Flywheel's vertex work**, so its cost is one read of its entry. Compacting
  further with indirect draws was weighed: it would save that read but needs a count on the GPU per draw and draws the
  engine's device does not offer to foreign code (OpenGL may not be named outside `gfx.gl46`), for a saving of one word a
  vertex.
- **One pass for drawing and writing down.** The two sets differ now, and the entries say for each instance which it is
  for. A second pass for the tracer would double the draws' CPU cost (program, uniforms, draw) for nothing.
- **Conservative everywhere.** Every sphere holds every point its vertex shader can make of the model (tested by sampling
  thousands of random instances against the shaders' sums); the view test leaves out only what is wholly outside a side
  plane, with a sixteenth of a block to spare; the near and far planes are not used (the side planes meet at the eye, so
  nothing they leave out is in the picture whatever the depth range or depth clamping); the pyramid is of this frame's
  drawn terrain, so what it hides is behind something drawn this frame; nothing is carried from the frame before, so a
  fast turn cannot leave anything out. Whatever is not understood (an unknown type, an embedding, a material that moves
  vertices) is drawn whole.

### The tracer's reach, and why 256 blocks

What can meet a part, from `gfx/vk/TracedSun.java`: the sun's and moon's rays go 1,024 blocks from every pixel of the
picture (`blocked(..., 1024.0, ...)`); mirrored rays 256 blocks; bounced light 48 blocks and terrain only; a lamp's ray
only from the lamp to the pixel, within the lamp's reach (a few blocks to tens); the sun's traced maps cover the shadow
maps' reach. A part therefore matters to the picture where its shadow falls on something seen, where it is seen in a
mirror, and under the lamps near it. Flywheel's parts are block entities' visuals; the game's own block entities and the
entities are already given to the tracer only within `AetherisClient.ENTITY_RAY_REACH`, 256 blocks every way, the
owner's choice for entities (16 chunks) and the reach of a mirrored ray from a pixel near the camera. Flywheel's parts
take the same reach (the part's own size added), so the three kinds of shape the tracer is given end at the same place.

Within 256 blocks nothing changes: every part there is written down as before, in view or not. Beyond it a part casts no
traced shadow and is not seen in traced reflections; it is still drawn and lit where it is in view, receiving shadows as
before. (Beyond the reach an entity keeps the game's round shadow; a Flywheel part never had a drawn shadow of its own,
with rays off or on: `docs/phases/13-create-and-sub-levels.md`, technical debt.) What that can show: a windmill more than
256 blocks off, looked at, without the shadow of its sails on the ground under it, and a far machine's own parts not
shading each other. Before this, a base of more than 60,000 quads lost its parts past the capture's limit in the order of
the draws, near or far alike; within the reach that limit is now reached later.

### Writing the tracer's format in the vertex shader: weighed, not built

The note of E11 named having the vertex shader write the tracer's corners and looks itself, so nothing is made into quads
on the CPU (35 ns a quad, measured). Weighed against reading back less:

- The tracer is Vulkan, beside the game's OpenGL; it takes the parts as CPU memory (`SunTracer.setParts` copies them and
  builds a bottom-level structure). Writing them from OpenGL's vertex shader into memory the tracer builds from means a
  buffer shared between the two APIs and handed over each frame with semaphores (as the terrain's arena is), and a build
  from a GPU-written count. A quad's look is the mean of its four corners and which way it faces, which one vertex
  invocation cannot know without its neighbours: another pass would be needed.
- None of it can be run or seen here, and the code it would change (`CapturedShapes`, `ShapeLooks`, the look word the
  vertex shader writes) is being changed at this moment by another branch (opt-b).
- Reading back less is sound and testable now: the reach takes out of the read-back and out of the CPU's making every part
  beyond 256 blocks, and E11 already skips results that did not change. So that is what was built; the shared-memory path
  stays open, and would now carry only what is within reach.

## Counts before and after, for a made-up base

A base of 2,000 instances in 40 instancers (models) of 50 each, one G-buffer mesh a model, 100 vertices (25 quads) an
instance; 200 instances in view, of which 60 are behind walls. Counted from the code, per frame. "Recording" is a frame
the capture writes down (one result in flight at a time: about every other frame).

| | Before (E11) | After, base within 256 blocks, shadows on | After, base within 256, shadows off | After, base spread over a 32-chunk view (about 400 within 256), shadows on |
|---|---|---|---|---|
| G-buffer draws issued | 40 | 40 | those with any in view (≤ 40) | those with any in view or reach |
| Instances doing Flywheel's vertex work, recording frame | 2,000 | 2,000 (all written down) | 140 | about 500 (400 in reach and 100 more in view) |
| The same, frame not recording | 2,000 | 140 | 140 | 140 |
| Instances rasterised (in view, not hidden) | 200 (and 1,800 clipped) | 140 | 140 | 140 |
| Instances returning at once (one read) | 0 | 1,860 on a frame not recording | 60 | about 400 on a recording frame |
| Written down and read back, recording frame | 2,000 instances, 200,000 vertices, 3.2 MB | the same | none | about 400 instances, 40,000 vertices, 0.64 MB |
| Quads made on the CPU when parts turn | 50,000: 1.75 ms a result (35 ns, measured) | the same | none | about 10,000: 0.35 ms |
| Added: listing (CPU) | — | 8 µs (measured, 2,000 instances; 7.2 to 8.0 µs) | the same | the same |
| Added: entries and tests written (CPU) | — | 1.8 µs (measured) | the same | the same |
| Added: upload, dispatch and fence | — | 8 KB of entries, 4 KB of tests, 96 bytes of numbers; one dispatch of 4 groups; a fence every other frame: reasoned some 10 µs CPU, a few µs GPU | the same | the same |

Measured with `PartCullingMeasurements` (on request: `AETHERIS_MEASURE=1 ./gradlew test --tests
"com.comedymonkey.aetheris.terrain.PartCullingMeasurements"`), best of 25 trials: 2,000 parts listed in 7.2 µs over 128
blocks and 7.7 µs over 512; 20,000 in 114 µs; a changed instance's sphere 1.4 ns (turning), 7.6 ns (by a matrix), 10.6
ns (oriented), plus the writer's bytes. With 2,000 spread over 512 blocks, 1,566 were within the reach and 563 in view.

So, honestly: with Flywheel Shadows on and the whole base within 256 blocks, the GPU's vertex work on recording frames
does not fall (every part in reach must be written down, which runs its vertex shader), and the read-back and the CPU's
quads do not fall. What falls there: rasterising what is hidden, and on frames the capture is not recording, all vertex
work but the visible parts'. With shadows off, or a base reaching beyond 256 blocks, the drawing falls with the view and
the read-back with the reach. How much the drawing cost before was never measured on the card (E11 could not); the report
line now says what is drawn, so the card can tell.

### E14: what the empty case cost and costs now

Read from the whole path, `TerrainRenderer.drawStructuresAndGuest` down. With no moving structure that stage is the guest
alone. Over the lake (0 instancers) it did, every frame: `FlwTaskExecutor.get().syncPoint()` (the render thread runs
Flywheel's queued tasks and spins, `WaitGroup.await` with `Thread.onSpinWait`, until every task submitted to Flywheel's
workers is done; Flywheel's own draw waits only at the block entities, much later in the frame, by when its frame work
is done); then `mayDrawIntoGbuffer()`, false; then an empty frame written down, whose result was taken at the next poll
(which is the result every frame the report showed: no GPU work, but a result). Nothing else in that path takes time:
the timer, the debug group (off), the config read, the backend check and the poll are field reads. With no GPU work in
the stage, its GPU figure is the time between the two timestamps, which follows the CPU's time when the card is waiting,
as the near equal figures showed. So the half millisecond is, by reasoning, the wait for Flywheel's frame work; it could
not be measured here (no Flywheel workers run in the tests).

Now the question is asked before any wait. Over the lake the stage does: a field read of the backend, the shadow setting,
two lists asked whether they are empty, and returns. No wait, no state saved, no capture made (none is made until there
is something to write down), no frame, no result, no fence. When there is something, the wait is still there (Flywheel's
work must be finished before its instances are drawn), and the report now says how long it was.

What changes with it: a solid instancer Flywheel makes in the very frame the first of its kind appears, in a world that
had none that frame, is drawn that one frame as Flywheel draws it (into the frame, relit as what the engine did not
draw, as with "Flywheel in Lighting" off) instead of into the G-buffer; from the next frame it is in the G-buffer. It is
never missing. Before, the wait made it go into the G-buffer in its first frame.

## Tests

`./gradlew test` on the branch merged with main at 96ef00e: **796 tests, 0 failures, 9 skipped** (768 and 7 skipped without
this work; the skipped are the measurement classes, run on request). New, 28:

- `PartCullingTest` (15): each kind's sphere holds 20 sampled points of each of 1,000 to 2,000 random instances, by the
  vertex shaders' own sums written again (Create's turning about the block's middle by two random turns; matrices with and
  without shear; fluid squeezed by any progress; oriented by quaternions of any length; shadows stretched); Create's own
  sphere shown to leave a turned tip out where the engine's holds it; Flywheel's longest column shown short of a shear's
  stretch, and the engine's bound not; a matrix of perspective holds anything; the view test never leaves out a sphere any
  of 400 sampled points of which is in the picture, over 3,000 random views and spheres; the edges: touching a side, within
  the margin, beyond it, behind the camera, at the eye, beyond the far plane; the reach; the lists' order, bits, bases,
  tests and counts as sent, and growth; the depth test never hides a sphere any sampled point of which is in front of what
  was drawn at its pixel, over 1,200 made-up pictures of six sizes (odd and even, down to 1 by 1) with pyramids built as
  `cull/pyramid.comp` builds them; and a wall, a sphere in front, through, round the camera, and seen through a hole.
- `PartOcclusionTest` (4), on the fake device: nothing made before anything is sent; with no pyramid only the entries go;
  with one, the dispatch binds tests, entries and count at 0, 1 and 2, the pyramid at texture 0, the numbers as the
  shader's block lays them out, the vertex shader reads the entries the test cleared, and the count comes back a frame
  later; the buffer grows.
- `ShapeCaptureTest.anIdleFrameDoesNothingUnlessTheTracerHasPartsToLose`: no results, copies or fences while idle; one
  empty frame to take parts away, then nothing.
- `PartCullShaderTest` (3): `cull/parts.comp` compiles for OpenGL with shaderc (the terrain's culling shader beside it);
  its tests are 20 bytes apart and its entries 4, as sent; it shares the "draw it" bit, the nearest w and the block's
  order with the CPU.
- `FlywheelShaderTest` (3): **the backend's vertex shader compiles**, put together as Flywheel's pipeline compiler puts it
  together for its instancing backend: Flywheel's own files read out of Flywheel's jar (`api_impl.vert` and all it
  includes, the default material, `vertex_input.vert`), Create's `rotating.vert` out of Create's jar, includes expanded
  deepest first and each once as `ShaderCache.expand` does, the light smoothness define, with and without `FLW_EMBEDDED`;
  and Flywheel's own `instancing/main.vert` put together the same way, to show the check is sound. Checked to fail on a
  broken shader. Also: the entries and capture bindings in the shader are the numbers in `GbufferEngine` and
  `GbufferPrograms`.
- `PartCullingMeasurements` (2, on request): the figures above.

**What remains unverified in the shaders**: the two places Flywheel generates GLSL from a layout (the instance struct and
its unpacking) are this test's own writing of what Flywheel's generators make for Create's rotating layout, not their
output; the other instance types were not put together; the fragment shader (`gbuffer.frag`, unchanged here) is still
not compiled (Flywheel generates its fog and cutout parts from the materials in use); nothing is linked; OpenGL's driver
compiler is not shaderc.

## Risks

- **Flywheel's internals, 1.0.6.** `CullingInstancer` subclasses `InstancedInstancer`, reads its protected `instances`
  and `changed`, and overrides `updateBuffer`; the backend draws with `InstancedInstancer.bind` and `PooledMesh.draw`. A
  Flywheel that changed them fails to link or to compile, which is caught: Flywheel then chooses its own backend.
- **Types known by name.** A later Create that changed a type's layout keeps its cull and vertex shader names but would
  fail the layout check and be drawn whole; one that changed what a vertex shader does without changing its name would be
  culled by the old sums. Written against Create 6.0.10's shaders.
- **A visual that changes an instance without marking it changed.** Flywheel then draws the old values until the
  instancer's buffer grows and is written whole; the sphere follows the marks, so for that while it is of the old values
  too, except after such a whole writing, when the sphere may be older than the drawing. That breaks Flywheel's own
  contract (`Instance.setChanged`), and Flywheel's indirect culling would cull such an instance wrongly as well.
- **The pyramid and Flywheel's matrix.** The test projects with the matrix Flywheel draws with into the same G-buffer the
  pyramid was built from, so it compares the pixels the part covers with the depth already there; it takes the same depth
  convention as the terrain's own test. If Flywheel's matrix and the G-buffer's ever differed by more than the box round
  the sphere, a part could be hidden that shows; they are the same frame's matrices (`FlywheelGuest.frame`).
- **The one-frame look difference** when the first solid Flywheel instancer appears in a world with none (E14, above).
- **Contraptions and sub-levels are drawn whole**, as before: their instances are in their embedding's space, whose
  matrix Flywheel keeps private (`EmbeddedEnvironment.poseComposed`). Their parts are few against a base's.
- **Memory**: the entries, tests and numbers buffers, a few tens of kilobytes for a large base; the capture's 7.7 MB is
  now not made until there is something to write down.

## Card check list

With the dev remote, in the owner's usual world and mods, rays on. First where E11 and E14 were measured (over the lake,
3840x2160, DLSS quality), then at the optimisation pass's worst case (native 3840x2160, no DLSS or frame generation,
everything on and at its highest, a heavy scene, only one game on the card), where figures are to be given.

1. **Over the lake (E14).** `report`: the "moving structures:" line says 0 instancers and `waited 0 us` (falling towards
   0 if it waited before); `engine stage: structures N / N` should be about 0.00 ms CPU and GPU (was 0.55 / 0.68). The
   "K of M results" no longer grows each frame. If the stage still costs, the cost is elsewhere than this note says: say so
   in E14.
2. **In the street (34 instancers).** `report` a few times: `engine stage: structures`, and on the moving structures line
   `instances into the G-buffer: N, of them V in view`, `behind the terrain H of T`, `C written down for the tracer`, and
   `waited X us`. Turn to face away from every machine: V falls to 0 or near it, and the structures stage's GPU time should
   fall. If `waited` is most of the stage, Flywheel's frame work is what the pass waits for, and is a separate matter.
3. **A large base** (or `-PdevCreate` with many machines placed): note the stage and the line looking at it, away from it,
   and from behind a hill; then `set flywheelShadows false` and again (C goes to 0, and the vertex work with it).
4. **Nothing missing.** Turn the camera fast across machines, in both directions, and spin on the spot: no machine, cog,
   belt or shaft is missing for a frame at the edges. Walk round a corner towards machines behind a wall: they are there
   the moment they show. Look through a one-block window into a room of machines: they show through it.
5. **Shadows from behind.** Low sun behind a turning machine that is behind the player: its traced shadow still turns on
   the ground in front. A machine seen in water or glass behind the player within 256 blocks: still seen.
6. **Beyond 256 blocks.** A turning windmill (or large cog) more than 256 blocks off, looked at: drawn and turning, with no
   traced shadow of its sails (expected, as above); fly towards it: its shadow comes in at about 256 blocks.
7. **First of its kind (E14).** In a world with nothing of Flywheel's near, place a Create shaft or cog: it appears at once
   and looks right; at most its first frame is lit as with Flywheel in Lighting off (should not be seen).
8. **Contraptions** (a bearing, a minecart contraption, an airship's block entities): drawn and shadowed as before.
9. **The log** has no "Aetheris's Flywheel backend failed" and no "The parts' depth test could not be made" line.

## Second round, after the card

The first round ran on the card (3840x2160, DLSS quality) and was merged. The culling was right: a line of Create cogs
and the street's lamps drew as before, with nothing missing while turning at 200 degrees a second or 0.12 s after
snapping round. The cost had not moved (the coordinator's readings, measured on the card):

| Where | engine stage: structures, CPU / GPU | What the report line said |
|---|---|---|
| Over the lake | 0.42 / 0.39 ms | 20 instancers, 48 instances, 0 in view, 48 written down (the street's lamps 120 blocks overhead, within the reach); waited 1 µs; 912 quads; 584 of 587 results the same |
| Facing six cogs | 0.67 / 0.63 | 97 instances, 16 in view |
| Facing away from them | 0.93 / 0.55 | 210 instances, 79 in view (the street came into view) |
| In the street | 0.91 / 0.69 | 235 instances, 95 in view |
| In the street, facing away | 0.75 / 0.73 | 236, 85 in view, 78 behind the terrain |

So `syncPoint` was not it (1 µs), the lake was not an empty case, and the cost followed what was written down, not what
was drawn.

### What the wait was

The whole path was read again end to end (`FlywheelGuest`, `GbufferEngine`, `GbufferDrawManager`, `terrain/ShapeCapture`,
`CapturedShapes`, `PartOcclusion`, and `Gl46Device`'s buffers, copies, fences and `drawForeign`). Findings:

1. **No call in it waits for the GPU by its own definition.** A fence is only asked whether it has passed
   (`Gl46Fence.isSignaled`: `glClientWaitSync` with no flags and a timeout of 0); the read-back buffer is persistently
   mapped; nothing calls `glFinish`, `glGetBufferSubData` or `glMapBuffer`, and no query's result is fetched here.
2. **But every frame, everything within reach was written down**, whether it had moved or not: each part's vertex shader
   wrote every vertex, a barrier, a copy into the read-back buffer and a fence; the next frame the fence was asked, the
   whole result copied out of the mapped memory and compared with the last (584 of 587 the same); and the pass, with its
   state saved and put back and Flywheel's preparing, ran even with nothing in view, because the 48 lamps were "for the
   tracer".
3. **Two of those calls are of the kind a threaded OpenGL driver answers only after its own thread has caught up** with
   everything queued before them (NVIDIA's "threaded optimisation", on by default): asking a fence (`glClientWaitSync`),
   and the `glGet` queries with which `drawForeign` takes up the state the foreign code left (`SavedState`, after the
   draw). Queued before them is the whole terrain pass. A wait for the driver's thread is CPU time during which the stage
   gives the card nothing, which makes the stage's GPU time (between its two timestamps) follow its CPU time: what was
   seen. This is reasoned from how such drivers behave, not measured: the new marks below show which piece the time is in.
4. **A fault found on the way**: buffers read by the CPU are mapped without `MAP_COHERENT_BIT`, and OpenGL makes what the
   GPU copies into such a buffer visible to the mapping only after a `glMemoryBarrier(GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT)`
   before the fence (OpenGL 4.6, section 6.2). There was none, so the CPU could read stale bytes (which would also have
   looked "the same as the one before"). `Gl46Device.copyBuffer` now issues it after any copy into such a buffer. It does
   not wait. (It serves the exposure meter's, frame generation's and the parts' depth test's read-backs too.)

So the fix is to stop doing the work in the frames where nothing has changed, and to stop asking fences every frame.

### What is written down when now

Each G-buffer draw of a listed instancer is written down under its own key (the draw), and what came back of it is kept
by `ShapeCapture` with its quads. Each frame the capture can record (no result on its way back), each listed instancer
with anything within the reach is **written down** when, and only when:

- an instance of it within the reach moves by itself: a Create rotating instance with a speed (it turns by
  `flw_renderSeconds` in `create:instance/rotating.vert`), a scrolling or scrolling-transformed one with a speed (its
  texture moves by `flw_renderTicks`, which changes the colour written down), read from the instance's bytes
  (`InstanceBounds.motionOf`), or a mesh's material is Flywheel's glint; or
- an instance of it has changed since it was last written down: Flywheel's own changed marks, which every add, removal,
  move by a removal and change of numbers sets (a part that starts or stops turning changes its speed, so it is written
  down that frame); or
- the instances of it within the reach are not those it was last written down with (one came into reach or left it); or
- what came back of one of its draws is not held (never written down, let go of, written down from another render origin,
  or there was no room for it last time).

Otherwise its draws are **kept**: the tracer has them as last written down, and nothing of them is drawn for the tracer.
A frame's plan is the draws whose parts the tracer is to have, in order. A frame whose plan is the last one again and
writes nothing down does nothing at all: no copy, no fence, no result. A draw that leaves the plan (out of reach, gone) is
taken out of the tracer without anything written down (a result with no copy and no fence). When a result comes, the
draws written down are made into quads again only if what came back differs from what is held for them; the kept ones
are copied from what is held; only the draws made again are copied into place when nothing else moved. A new tracer is
given what is held at once (`offer`). With nothing in view and nothing to write down, the G-buffer pass is left out, and
Flywheel's preparing is done at Flywheel's own draw (the game's block entities stage), where Flywheel's own backends do it.

The places are relative to Flywheel's render origin, which moves only when the camera has gone 256 blocks from it (and
then Flywheel clears and makes again every instance), so no cell of its own is needed.

**Per instancer: built.** A base of turning machines costs only the instancers that turn. **Per instance: not built.**
Within one instancer (all of one model, a shaft say) the still instances are written down with the turning ones. Keeping
them apart would need what is held to be kept per instance and joined again in the order of each frame's in-reach
instances, whose indices Flywheel shifts on every removal; it is possible, but more to get wrong for a smaller saving, and
it was left.

**Still written down every frame the capture can record**, as before: instancers not listed (a type the backend does
not know, a contraption's or sub-level's embedding), shown in the line as "of a kind drawn whole". What comes back of them
is compared per draw, and the same is not made into quads again.

**The parts' depth test's count** (for the report) is read back once in 32 tests, and its fence asked only three frames
after, so that no fence is asked every frame.

### Per-frame counts, counted from the code

| | Before (first round) | Now, from the second frame on |
|---|---|---|
| **Over the lake** (48 still instances in 20 instancers, all within the reach, none in view) | wait for Flywheel's work; the 48 listed; their entries sent; the state saved and put back; Flywheel's preparing; 20 draws, every vertex of the 48 written down (912 quads, 58 KB); a copy and a fence; the next frame the fence asked, 58 KB copied out of the mapped memory and compared | wait for Flywheel's work (1 µs on the card); the 48 listed and 20 instancers decided (all still, all held); the plan of 20 kept draws compared with the last, the same: nothing more. No entries sent, no state saved, no draws, no copy, no fence, no fence asked, no read-back. Flywheel's preparing at Flywheel's own draw |
| **In the street** (235 still instances, 95 in view) | as above for 235, the 95 in view drawn | wait; 235 listed and decided; 95 entries sent and one test of 95 against the pyramid; the state saved and put back; Flywheel's preparing; the draws of the instancers with something in view, only those in view doing the vertex work; the plan kept, compared, the same: no copy, no fence, no read-back. A fence asked once in 32 frames for the report |
| **Six turning cogs** | everything within reach written down each frame | only the cogs' instancer(s) written down each frame the capture can record; everything else kept |

Not measured: none of this has run. The targets were the lake's stage at about 0.00 ms and the street's at its draws
alone, well under 0.2 ms.

### The pass in the whole-frame report

New parts of the whole-frame ledger (`diag/WholeFrame`, after "engine: moving structures and Flywheel into the
G-buffer"), each with its CPU and GPU time on its own line:

| Part | What is in it |
|---|---|
| Flywheel: waiting for its frame work at the G-buffer pass | `syncPoint` |
| Flywheel: choosing what is drawn and written down | the listing, the decisions, a plan of kept draws |
| Flywheel: parts' entries sent and tested against the depth pyramid | `PartOcclusion.send` |
| Flywheel: graphics state saved, bound and put back round its drawing | `drawForeign`, but what is inside the two parts below |
| Flywheel: its preparing (uniforms, instance buffers, meshes, light) | `Uniforms.update`, `environmentStorage().flush()`, `prepare` |
| Flywheel: draws into the G-buffer | the draws, and the plan (written down or kept) |
| Flywheel's parts for the tracer: copied for the CPU, fenced | `endFrame`'s copy and fence |
| Flywheel's parts for the tracer: read back | the copy out of the mapped memory |
| Flywheel's parts for the tracer: compared and made into quads | the comparing and making |
| Flywheel's parts for the tracer: handed to the tracer | laying out and `setParts` |

(The ledger's limit of parts went from 128 to 192 to take them, with the stages the tests define.)

### What changes in the picture

Within the reach, nothing that is drawn or moves. One thing does change: a still part with an animated texture (a sprite
that changes frame by frame in the atlas) keeps, in traced reflections only, the colour it had when last written down (a
mean over a small mip level); before, it was written down every frame. Its shadows and its drawing are unchanged.

### Tests

`./gradlew test` on the branch merged with main at 2d612dc: **819 tests, 0 failures, 13 skipped** (the skipped are
measurement classes, run on request). New or changed in this round:

- `ShapeCaptureTest.whatIsKeptIsGivenAsItWasAndAFrameThatOnlyKeepsWhatItKeptDoesNothing`: a lamp kept beside a cog
  written down again; the lamp as first written down, the cog as now; three frames that only keep: no result, no fence,
  no copy, the tracer told nothing; a new tracer given what is held; the cog let go of with no fence; the lamp written down
  again from the same bytes not given again; held only for the origin it was drawn from.
- `ShapeCaptureTest.aFrameCannotWriteDownWhileAResultIsOnItsWayBack`.
- `ShapeCaptureTest.aFrameWithNothingWrittenDownAsksNothingOfTheGpu`, changed: the first empty frame gives its result at
  once; the same empty plan again gives none (E11's version gave an empty result every frame, which E14 removes).
- `PartCullingTest.anInstancerNotWrittenDownThisFrameListsOnlyWhatIsInViewAndTheDeciderIsToldWhatIsInReachAndWhetherItMoves`.
- `PartOcclusionTest`: the count read back only after three frames, and once in 32.

The decisions in `compat/flywheel` (which instancer is written down) cannot be run without Flywheel's classes; they are
the rules above, in `GbufferDrawManager.cull` and `CullingInstancer`.

### Risks of this round

- **A part whose look changes without its instance changing** (an animated texture) keeps its reflected colour (above).
- **A visual that changes an instance without marking it changed** was already wrong on the GPU; now its traced shadow
  also stays as it was until something marks it.
- **Flywheel's marks**: the decision reads Flywheel 1.0.6's `changed` bits through `CullingInstancer`; the marks seen by
  the listing are not counted twice when Flywheel's writing clears them in the same frame.
- **The barrier** now issued after every copy into a CPU-read buffer: it does not wait; it is what OpenGL asks for.
- **If point 3 is the cause in the street**, the state queries after the foreign draw remain (the street must draw); the
  report's "graphics state saved, bound and put back" line will say so, and the cure would be in `drawForeign` itself.

### Card check list, second round

1. **Over the lake**, lamps overhead, nothing in view: `report`. "engine stage: structures" about 0.00 ms CPU and GPU.
   The moving structures line: `48 within the tracer's reach, 0 written down for it this frame`, and in the parts' text
   `written down in N frames, K frames only kept or let go of`, with N no longer growing from frame to frame. In the
   whole-frame report, every "Flywheel..." line about 0 but the wait and the choosing (a few µs).
2. **In the street**: the stage should be about its draws: read "Flywheel: draws into the G-buffer", "...its preparing"
   and "...graphics state saved, bound and put back" (if the last is large, it is the driver catching up at the state
   queries: point 3 above). The "parts for the tracer" lines about 0. Target: well under 0.2 ms for the stage.
3. **Facing six turning cogs**: "written down for it this frame" is the cogs' instancer(s) only; the read-back and quads
   lines show their cost; the cogs' traced shadows turn smoothly, a frame or two behind as before.
4. **Start and stop a machine** (a lever on a motor): its cogs' shadows stop where they stop, and start turning when it
   starts, the same frame or the next.
5. **Walk 256 blocks away from a still machine and back**: its traced shadow goes and comes back.
6. **Place and break a lamp or a cog within reach**: its traced shadow appears and goes at once.
7. **A contraption** (a bearing, an airship): drawn and shadowed as before ("of a kind drawn whole" in the line).
8. **The log**: no "backend failed", no "depth test could not be made".
