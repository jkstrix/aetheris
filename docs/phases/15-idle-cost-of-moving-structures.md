# What moving structures and the Flywheel backend cost where there are none (E11)

Date: 2026-11-30. Open item E11: with `movingStructures`, `flywheelBackend` and `flywheelShadows` on, and nothing of
Create's or Sable's in view, the world pass took about 0.35 ms more CPU than with them off (148 against 155 frames a
second over a lake at 3840x2160). Branch `opt-a`. **Nothing here has run in the game or on the graphics card**: the
figures below are CPU measurements on the fake device, or reasoning from the code and from figures measured earlier on
the owner's machine, and each is marked as one or the other. "To check on the card" at the end says how to settle it.

## In short

Two different things were being paid for, and only one of them is "nothing there".

1. **Truly nothing of theirs loaded.** Every frame still went through the whole of Flywheel's G-buffer path: the engine
   put back the graphics state its scope had saved, saved it again with some forty queries of the driver, bound its
   G-buffer, two textures and a storage buffer, set a memory barrier and unbound it all, to draw nothing; and the renderer
   sent the frame's numbers again and bound the atlases for moving structures there were none of. That is in the order of
   ten to fifteen microseconds a frame (reasoned, below). It is now gone: with nothing for the G-buffer and no structure,
   no graphics state is touched.
2. **Flywheel's things loaded but out of sight.** Flywheel makes a visual for every block entity it can draw in every
   loaded chunk, in sight or not (`BlockEntityStorage.willAccept` has no test of distance or view), and the engine's
   backend draws all of them every frame (instancing, no culling, as Flywheel's own instancing backend; Flywheel's indirect
   backend, which it chooses when `flywheelBackend` is off, culls them on the GPU). With Flywheel Shadows on, every vertex
   of all of it is written down, read back, and made into quads for the tracer on the CPU, at **35 ns a quad (measured)**,
   for every result that comes back, and the tracer copies them and rebuilds its structure of them each time. Ten thousand
   quads of Create's machines anywhere within the render distance is 0.35 ms a result. This is the most likely bulk of the
   owner's 0.35 ms (a world with a few thousand to ten thousand quads of Create's within the loaded chunks; results come
   every frame or every other frame), but it is not proven: the new report line says how many quads there are. What does
   not move now comes back as the same bytes and is **neither made into quads again nor given to the tracer again: 372 µs
   down to 19 µs a result for 10,000 quads standing still (measured)**. What turns still costs what it did.

## The frame, step by step, with the three settings on and nothing of theirs in view

Every step that runs each frame because of these settings, in the order a frame meets them. "Before" and "after" are per
frame. CPU figures on the fake device are from `IdleStructuresMeasurements` (best of 25 trials; see below); they leave out
what the driver does with the calls.

| # | Step | Where | Before | After | Kind |
|---|---|---|---|---|---|
| 1 | Sable's sub-levels read | `SableStructures.update` | a hash set and a `RenderRegionCache` made, the container's empty list gone through, a `removeIf` | returns at once when there are no sub-levels | reasoned: well under a microsecond (two small allocations) |
| 2 | Create's contraptions looked for | `CreateStructures.update` | a hash set made, every entity the game draws tested with `instanceof`, a `removeIf` | the set kept from frame to frame, no `removeIf` when nothing is kept; the look through the entities stays | measured, stand-in for the game's entity list: 3.0 µs for 300 entities, 32.5 µs for 3,000 |
| 3 | Moving structures' update | `MovingStructures.beginUpdate/endUpdate` | 0.004 µs | the same | measured |
| 4 | Flywheel's frame context | `FlywheelFeed.frame`, `FrameContext.of` | four small matrices | the same | reasoned: well under a microsecond |
| 5 | Renderer's pass for structures and the guest | `TerrainRenderer.drawStructuresAndGuest` | the frame's numbers sent whole a third time (3,264 bytes), the atlas list built, a debug group, an empty structures pass | only the guest is called when there are no structures | measured: 0.40 µs down to 0.07 µs on the fake device; plus one `glNamedBufferSubData` of 3,264 bytes no longer made (reasoned: a microsecond or two in the driver) |
| 6 | Flywheel into the G-buffer | `GbufferEngine.drawGbuffer`, `Gl46Device.drawForeign` | the scope's saved state put back (the owner measured a scope's restore at 3.0 µs), a fresh state saved (a scope's save, measured at 6.2 µs: 34 texture and sampler queries for 17 units and nine more), the G-buffer framebuffer, viewport, two textures, two samplers and the capture buffer bound, a memory barrier, everything unbound, one more query | not done when nothing can go into the G-buffer: Flywheel's work is finished (as before) and its preparing is left to its own draw | reasoned: about 10 to 15 µs, from the owner's measured scope figures (docs/reviews/2026-11-29-fixes.md, E14) |
| 7 | Flywheel's preparing (uniforms, embeddings, instancers, meshes, light) | `GbufferDrawManager.prepare` | at the G-buffer pass | at Flywheel's own draw, with the same context: the same work, done once, as Flywheel's own backend does it | moved, not removed |
| 8 | Flywheel's own draw | `GbufferEngine.render` | the rest of Flywheel's draws (none) | the same | none |
| 9 | Parts for the tracer | `ShapeCapture` | nothing written down; but the last parts given stayed in the tracer (see "One thing that does change") | an empty result, with no copy and no fence; the tracer told once | none |
| 10 | Block entities' shapes | `BlockEntityCapture` → `FlywheelFeed.shapeFromFlywheel` | per block entity in reach: Flywheel's current backend and its visualiser asked | the same | reasoned: well under a microsecond each; few over a lake |
| 11 | Sub-levels' block entities | `MovingStructureFeed.forEachSubLevelBlockEntity` | the container asked, two small arrays, Sable's camera override cleared | the same | reasoned: well under a microsecond |

With Flywheel's things loaded but out of sight, three steps grow with how much of it there is:

| Step | Before | After | Kind |
|---|---|---|---|
| Parts made into quads for the tracer, each result | 35 ns a quad: 32 µs for 1,000 quads, 350 µs for 10,000, 2.1 ms for 60,000 | the same for parts that moved since the last result; for parts standing still the result is copied and compared, 1.6 µs for 1,000 quads, 19 µs for 10,000, 153 µs for 60,000 | measured |
| A result through `ShapeCapture` to a tracer, whole (copy from the read-back, compare, make, give) | 34 µs (1,000 quads) and 372 µs (10,000) a result, standing still or moving | standing still 2.8 µs and 18.8 µs; moving 33 µs and 357 µs | measured on the code before and after, same test, same machine |
| The tracer given the parts: corners and looks copied, its structure of them rebuilt (`TracedSun.Shapes`) | every result | only when they changed, or a new tracer is to have them | reasoned (the tracer cannot run here) |
| Flywheel's G-buffer draws: per draw a program bound, seven uniforms set by name (more for a contraption's or a sub-level's embedding), material state, a draw | every loaded visual, every frame | the same | not measured; see "Not done" |

## What changed

- `terrain/ShapeCapture`: a frame with nothing written down asks for neither a copy nor a fence; its empty result is
  there at the next poll. Each result is copied once from the read-back into memory of its own and compared with the one
  the quads were last made from (same vertices, same draws, same place); when it is the same it is not made into quads
  again, and the tracer is not given it again unless it is a tracer that has not had it (a new tracer is given the quads
  already made). Two buffers, grown to need, under 4 MB each at the most. `describe()` for the report.
- `compat/flywheel/GbufferEngine`: Flywheel's work for the frame is finished first, outside the engine's graphics state
  (it is CPU work), then `GbufferDrawManager.mayDrawIntoGbuffer()` is asked. When it says no, nothing of the G-buffer pass
  is done: the context is kept, and at Flywheel's own draw the preparing is done with it, followed by the same
  `drawForward(false)` as always. The capture is given an empty frame whether the pass was left out or the preparing left
  nothing to draw.
- `compat/flywheel/GbufferDrawManager`: `mayDrawIntoGbuffer()` (any G-buffer draw, or any instancer waiting to be set up)
  and `describe()`.
- `terrain/TerrainRenderer`: the frame's numbers, the atlases and the structures' pass only when there are structures; a
  timing stage "structures" over the whole pass (structures and guest), shown in the report's terrain stages.
- `compat/sable/SableStructures`, `compat/create/CreateStructures`: nothing made each frame when there is nothing.
- `integration/MovingStructureFeed.describe`, `FlywheelFeed.describe`, `AetherisBackend.describe`,
  `FlywheelGuest.describeParts`, and a line in the dev remote's `report` (`DevScreenshots.report`): what there is of
  moving structures and of Flywheel, what the tracer is given, how many results were the same, and the CPU time of
  telling the renderer of them each frame (timed in `AetherisClient` around `MovingStructureFeed.update` and
  `FlywheelFeed.frame`).

Tried and dropped: making the quads faster. Reading each vertex once and working the look out from the numbers read (the
same sums in the same order, the same bytes) measured 31 ns a quad against 35: the look's arithmetic (`ShapeLooks`) is
most of it, not the reading. Not worth a second version of that code.

## Why the picture is the same

- **An unchanged result not given again.** The quads are a function of the bytes that came back, the draws and the place
  they were drawn from; all three are compared, so the quads would be the same, and the tracer keeps what it was given
  (`TracedSun.Shapes.set` copies it; its structure is self-contained once built; how the quads look is copied into each
  frame's region every frame from its own copy, given anew or not). A tracer made since is given them. `ShapeCaptureTest`
  holds this: still parts given once, a new tracer given them, a moved vertex, another place and other draws each given.
- **The G-buffer pass left out.** It is left out only when Flywheel has no G-buffer draw and no instancer waiting to be
  set up. Draws are made only by setting up waiting instancers, and every G-buffer draw made is in the G-buffer list from
  the end of the preparing that made it (the draws are sorted there and then); preparing otherwise only takes draws away.
  So the pass would have drawn nothing. The preparing is the same calls with the same context, later in the frame, and
  what follows it is the same `drawForward(false)`, so Flywheel draws exactly what it drew. An instancer that appeared
  between the G-buffer pass and Flywheel's draw (nothing makes one there: Flywheel's work is finished at the pass) would be
  set up there and, being solid, left for the next frame's G-buffer, as it was before.
- **The structures' numbers not sent.** With no structure and no guest the renderer already sent nothing there; a guest
  draws with its own programs and Flywheel's uniforms. The frame with a guest and no structure now sends exactly what the
  frame with neither sends, which is the frame every test of the renderer runs (`RendererFrameTest`, new test).
- **Sable and Create.** The early return does what the loop and `removeIf` did with no sub-levels; the kept set is cleared
  at the start of each update.

### One thing that does change

When Flywheel's last G-buffer draw went (the last cog broken, or the player gone far from every machine), the frame no
longer wrote anything down, so the parts last given stayed in the tracer: a traced shadow of something no longer there,
until Flywheel drew something again. Now an empty frame is written down (with no GPU work) and the tracer loses them,
once. That is a fix, found here.

## Tests

`./gradlew test`: **733 tests, 0 failures, 7 skipped** (726 and 3 skipped before; the skipped are the measurement classes,
run on request). New:

- `ShapeCaptureTest.whatComesBackUnchangedIsNotGivenAgainButANewTracerIsGivenIt`,
  `ShapeCaptureTest.aFrameWithNothingWrittenDownAsksNothingOfTheGpu` (counts fences and copies through the device);
  the existing "told once when the shapes go" test passes unchanged.
- `RendererFrameTest.aGuestWithNoStructuresAddsNothingToTheFrameButItsOwnCall`: two whole sendings of the frame's numbers
  with a guest as without, no draws, no "moving structures" debug group.
- `IdleStructuresMeasurements` (on request, asserts nothing):
  `AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.terrain.IdleStructuresMeasurements"`. Run once
  on this branch and once on `main` at 0e603b4 (the same file copied into a scratch worktree) for the before figures.

Not testable without a card or the mods: the `compat` classes (Flywheel's engine needs OpenGL to be made), `drawForeign`.

## Risks

- **Flywheel's internals.** `mayDrawIntoGbuffer` reads `DrawManager.initializationQueue` (protected, Flywheel 1.0.6) and
  relies on how `GbufferDrawManager.prepare` (the engine's own copy of Flywheel's) builds its lists. A Flywheel that made
  draws somewhere else would make the skip leave a frame's solid draws out of the G-buffer; they would then be drawn by
  Flywheel's own draw that frame (`drawForward(false)` leaves solid draws out, so they would be missing for one frame, not
  wrong). Written against 1.0.6, as the rest of the backend.
- **Memory**: up to two 3.84 MB direct buffers for the comparison, held while Flywheel Shadows are on, grown only as
  needed.
- **Moving parts pay a little more**: the copy and the comparison, 19 µs a result for 10,000 quads, on top of 350. In the
  measurement this was lost in the noise (357 µs against 366).

## Not done

- **Drawing and writing down only what can matter.** The bulk that remains with Create's machines loaded and turning out
  of sight is drawing every loaded visual into the G-buffer and making every vertex of it into quads. Culling Flywheel's
  instances (as its indirect backend does on the GPU) needs their bounds, which Flywheel keeps only in its instance
  buffers and its GLSL; and leaving distant parts out of the tracer would change what casts traced shadows. The way to
  take the CPU out of it entirely is to have the vertex shader write the tracer's corners and looks itself, into memory
  the tracer reads: a change to Flywheel's shader and to the tracer that cannot be tested here. Left for a pass that can
  run on the card.
- **Create's look through every entity** (step 2) stays: 3 µs for 300 entities. Create keeps its own list of contraptions
  (`ContraptionHandler.loadedContraptions`), but fills it at the client tick, a tick behind the game's entity list, so a
  new contraption's shadow would come a tick later.

## To check on the card

First where E11 was measured (over the lake, 3840x2160, DLSS quality, rays on), so the figures compare with E11's; then
at the optimisation pass's worst case (open-items.md: native 3840x2160, no DLSS and no frame generation, every feature
on and at its highest, a heavy scene of lamps, glass, water and mirrors, only one game on the card), where the figures
are to be given. With the dev remote:

1. `report base`, then `set movingStructures false`, `set flywheelBackend false`, `set flywheelShadows false`,
   `wait 5` (switching the backend rebuilds the world's drawing once), `report off`, then all three `true`, `wait 5`,
   `report on`; six times, as before. Read in each report:
   - `world pass N ms CPU` (the figure E11 compared);
   - the terrain stages line's `structures X / Y` (CPU / GPU of the structures-and-guest pass; it is 0 with the settings
     off);
   - the new line `moving structures: ...`: whether Flywheel draws in the G-buffer, how many instancers and draws it has,
     `parts for the tracer: N quads given; K of M results the same as the one before`, and `told of in X us CPU a frame`.
2. **If the line says 0 instancers and 0 quads** (nothing of Create's loaded): the world pass with the settings on should
   now be within the noise of it with them off (the structures stage well under 0.01 ms CPU). If it is not, the cost is
   somewhere this note does not account for: say so in E11.
3. **If it shows thousands of quads**: note N and whether K is close to M (machines standing still) or close to 0
   (machines turning). Standing still, the world pass should have fallen by roughly N × 35 ns for each result (a result
   every frame or every other frame). Turning, this change saves nothing for them; then `set flywheelShadows false` alone
   shows what the read-back costs, and `set flywheelBackend false` alone what drawing everything into the G-buffer costs.
4. **Look, with Create's machines in view** (nothing here should change how anything looks): a machine standing still
   casts its traced shadow as before; a turning cog's shadow turns, a frame or two behind; switching Flywheel Shadows off
   and on takes those shadows away and brings them back.
5. **The fix**: break the last Create block entity near the player (or fly far away from every machine), rays on: its
   traced shadow goes with it, where it used to stay.
6. The log has no "Aetheris's Flywheel backend failed" line.
