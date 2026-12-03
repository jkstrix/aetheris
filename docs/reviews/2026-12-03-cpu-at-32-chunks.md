# Where the CPU goes at 32 chunks (2026-12-03)

Measurement and proposals only; nothing in the engine was changed.

## How it was measured

The dev test game (`tools/dev-game.sh`, folder `run-lead`, world "Water Test", 1920x1080, DLSS off, render scale 100;
the config was put back to DLSS on and 67 afterwards), on `65f4329`. Figures from the dev remote's `bench` (600 frames;
`cpuMs` is the render thread's own CPU time a frame) and `report` (the whole-frame ledger, `diag.WholeFrame`), the
camera still unless said. A 30-second Java Flight Recorder recording was taken at 32 chunks with `jcmd <pid> JFR.start
settings=profile`.

**A caution on JFR here.** Its native sampler takes one thread every 20 ms, in turn, from the threads in native code, and
four Netty threads and a file watcher are always there: the render thread's time inside the OpenGL driver is
undercounted about six times. Its Java samples are complete (489 samples in vanilla's section loops come to 1.85 ms a
frame; the ledger's parts for the same loops add up to 1.76 ms). So the times below are the ledger's, and JFR says only
what is inside a part.

## The figures

| | fps | CPU ms a frame | GPU ms (frame to frame) |
|---|---|---|---|
| 12 chunks | 235 | 4.09 | 4.25 |
| 32 chunks, still | 84 to 91 | 10.8 to 11.7 | 11.1 to 11.9 |
| 32 chunks, render scale 25 | 85 | 11.5 | 11.8 |
| 32 chunks, turning 30°/s | 75 | 13.1 | 13.3 |
| 32 chunks, mirrored and bounced rays off | 104 | 9.4 | 9.7 |
| 32 chunks, traced shadows off (no rays) | 151 | 6.5 | 6.6 |

Render scale 25 changes nothing, so nothing that scales with pixels is holding the frame back.

What grew from 12 to 32 chunks (ledger, ms CPU a frame, still camera; 27,673 solid sections against 4,145, 1,952 blended
sections in view against 374):

| part | 12 | 32 | growth |
|---|---|---|---|
| engine: rays, outside the tracer | 0.12 | 2.30 to 2.50 | +2.3 |
| engine: late rays, outside the tracer | 0.05 | 2.15 to 2.20 | +2.1 |
| game: terrain setup, section compiling, its empty solid layer | 0.17 | 0.61 to 0.77 | +0.5 |
| game: its empty cutout layers | 0.09 | 0.43 to 0.50 | +0.4 |
| game: lines, tripwire (its empty tripwire layer) | 0.05 | 0.20 | +0.15 |
| other mods at the game's stage events (Veil's extra block layer) | 0.13 | 0.27 | +0.15 |
| game: block entities | 0.05 | 0.25 | +0.2 |
| game: client tick | 0.15 | 0.52 | +0.4 |
| engine stages draw 1 + draw 2 (solid terrain) | 0.01 | 0.65 | +0.6 |
| engine stage: blended | 0.07 | 0.40 to 0.42 | +0.35 |
| entities (game's, and into the ray scene) | 0.71 | 0.94 | +0.2 |
| **whole frame** | **4.16** | **11.16** | **+7.0** |

(The 32-chunk figures are the range of two runs a few minutes apart, so the parts do not add up exactly to the whole.)

The tracer itself is not the cause (as RT-A9 found): recording, submitting and placing structures are under 0.2 ms at 32
chunks.

## Where the time goes

### 1. The blended sections drawn one call at a time in the two ray parts: about 4.3 ms of the 7

The "rays" part is almost all of one thing: with mirrored or bounced rays on, `FrameRays.trace` draws the blended terrain
depth only, to say where the water's rays start (`drawBlendedUncounted` into `waterDepthTarget`). Switching mirrored and
bounced rays off takes that part from 2.50 ms to 0.07 and the frame from 11.2 ms to 9.2. The "late rays" part is the
same draw again (`FrameRays.traceLate`, the see-through surfaces into `mirrorWaysTarget`), 2.2 ms.

The main blended pass draws the same 1,952 sections with the same `TerrainRenderer.submit` in 0.40 ms. The difference is
order. `submit` makes one `drawIndexedIndirect` for each run of sections in the same blended arena buffer (32 MB each),
and each call binds everything again (framebuffer, program, vertex array, buffers, samplers, textures:
`Gl46Device.beginIndirect`). The main pass sorts its sections farthest first before drawing, and since meshes stream in
nearest first the arena's buffers follow distance, so the sorted list falls into a few runs. The two ray passes draw the
list as gathered, in `Long2ObjectOpenHashMap` order, where the buffers are interleaved: a call for nearly every section.
At 12 chunks there are 374 sections and the arena has fewer buffers, so it cost 0.1 ms. JFR's native samples on the render
thread are mostly these calls (`glMultiDrawElementsIndirect` and the binds before it under `drawBlendedUncounted`). The
number of calls was not counted directly (it is shown only on the full overlay); the rest of this account rests on the
order of the list and on the switch-off above.

Turning makes it worse (3.4 + 3.3 ms), since more sections come into view.

The solid terrain is drawn the same way, one `drawIndexedIndirectCount` for each ring, kind and arena block, each with
every binding again: 18 arena blocks at 32 chunks against 4 at 12, and "draw 1" and "draw 2" grew from 0.01 to 0.65 ms.

### 2. Vanilla walking its 27,733 visible sections, though they have no geometry: about 1.8 ms

The game still keeps its list of visible sections (the engine lets it build them without geometry, for block entities
and its visibility graph) and walks the whole list several times a frame:

- `LevelRenderer.renderSectionLayer`, once for each layer: solid, cutout mipped, cutout, translucent, tripwire, and once
  more for Veil's own block layer (`veil$drawBlockLayer`). Each walk calls `getCompiled().isEmpty(layer)` on every
  section and finds nothing to draw: about 0.2 ms a walk at 32 chunks, 1.25 ms in all by JFR's Java samples (line 1313).
- `LevelRenderer.compileSections`, which looks at every visible section for one to build: 0.37 ms.
- The block entities' walk in `renderLevel` (lines 1049 to 1050): 0.23 ms. This one is needed.

While turning, the game's setup also works out its visible list again for the new view: "terrain setup" rises from about
0.7 to 1.8 ms.

### 3. The blended sections gathered from all of them every frame: about 0.5 ms

`TerrainRenderer.gatherTranslucent` runs once a frame over every blended section held (`TerrainStreamer
.forEachTranslucent`, a hash map's entries), tests each against the view and pools the rest. With mirrored rays off the
gather moved from the rays part into the late rays part, which grew by 0.5 ms. JFR: 98 samples (about 0.37 ms) under
`gatherBlended`, 70 of them on the map's iteration itself.

### Smaller, and not proposed now

Client tick (0.52 ms) and entities (0.49 ms, and 0.45 ms into the ray scene) grow a little with the entities that a
32-chunk world holds. Far terrain stays about 0.2 ms. Terrain streaming is 0.001 ms a frame once loaded (not measured in
flight here; the `flight` bench scene covers that).

## The changes most worth making

| | change | expected gain at 32 chunks (CPU a frame) | risk |
|---|---|---|---|
| A | Draw the blended sections in the ray passes grouped by arena buffer | about 3.5 to 4 ms still, more turning | Low |
| B | Vanilla's layer walks skipped where the game has nothing to draw | about 1.2 ms; up to 1.6 with `compileSections` | Medium |
| C | Blended sections gathered without walking all of them | about 0.4 ms | Low to medium |

**A. Group the ray passes' blended draws by buffer.** Sort the gathered list once, in `gatherTranslucent`, farthest
first, as the main pass already does (the main pass's own sort then finds it in order and costs almost nothing), so all
three passes draw in a few calls. The depth-only water pass does not depend on order at all; whether the see-through
pass blends anything into its ways target, which would need the far-first order, should be checked, but far first is what
the main pass draws in anyway. With that, each of the two parts should come down to about what the main pass costs
(0.4 ms). Beside it, in `Gl46Device`, bind only what changed since the last indirect draw (the framebuffer, program,
vertex array, samplers and textures are the same from one call to the next within a pass), which also takes most of the
0.65 ms of the solid draws' calls. Expected: the frame at 32 chunks from about 11.2 ms to about 7.3, other things equal;
nothing at 12 chunks beyond 0.1 ms. The picture is unchanged.

**B. Let vanilla's layer walks see only the sections it still draws.** While the engine draws terrain, the only sections
the game has geometry for are Sable's plot sections where the engine does not draw them (`MovingStructureFeed.hollows`).
`renderSectionLayer` could walk a short list of those, kept as they are built, in place of `visibleSections` (a wrap of
the list's iterator in that method; the HEAD injection, which Veil, Dailies and others rely on, stays as it is, and the
visible list itself is untouched for the block entities and every other reader). Six walks of 27,733 sections become six
walks of a handful: about 1.2 ms. `compileSections` could likewise be given only the sections marked dirty (the engine
already hears of every one through `ViewAreaMixin` and `setSectionDirty`), for about 0.35 ms more; that one changes the
game's own scheduling, so it is the riskier half and can wait. It needs checking with Sable's sub-levels and with Create's
contraptions in view.

**C. Gather blended sections without testing every one.** Either cull them on the GPU as the solid sections are
(`cull/sections.comp`), or keep them in regions (say 8x8x8 sections) tested against the view first, so that the sections
of regions out of view are never touched. About 0.4 ms at 32 chunks, nothing at 12.

Together, A and B should take the CPU at 32 chunks from about 11.2 ms to about 6 ms with the camera still, and C a little
more. What the GPU then needs cannot be read off the ledger, whose GPU total is from one frame's start to the next and so
follows whichever side is slower: with traced shadows off the frame was 6.0 ms, and the rays' own Vulkan work is 1.3 ms,
so expect the GPU to become the limit somewhere near 7 to 8 ms (125 to 140 fps) at 32 chunks and 1080p. That is worth
measuring after A, with the camera still and turning.

## Built and measured (2026-12-03)

Each its own commit on this branch; unit tests pass after each. Measured with all three in, in the same game, place and
settings as above (the branch built from its worktree, run in `run-lead`):

| | before: fps | before: CPU ms | after: fps | after: CPU ms |
|---|---|---|---|---|
| 12 chunks | 235 | 4.09 | 240 | 3.96 |
| 32 chunks, still | 84 to 91 | 10.8 to 11.7 | 177 | 5.60 |
| 32 chunks, turning 30°/s | 75 | 13.1 | 181 | 5.42 |

The parts that were the trouble (ledger, ms CPU a frame, 32 chunks, still; before, then after):

| part | before | after |
|---|---|---|
| engine: rays, outside the tracer | 2.30 to 2.50 | 0.40 |
| engine: late rays, outside the tracer | 2.15 to 2.20 | 0.09 |
| game: its empty cutout layers | 0.43 to 0.50 | 0.03 |
| game: lines, tripwire | 0.20 | 0.02 |
| other mods at the game's stage events (Veil's layer) | 0.27 | 0.09 |
| engine stages draw 1 + draw 2 | 0.65 | 0.22 |
| engine stage: blended (the gather, now by region, is in the rays part) | 0.40 | 0.27 |
| game: terrain setup, section compiling, its empty solid layer | 0.61 to 0.77 | 0.50 (1.08 turning) |

The frame at 32 chunks is now 5.2 to 5.6 ms on both sides of the ledger. What is left of the 1.5 ms more than at 12
chunks is mostly the game's own: its setup and `compileSections` (0.5 ms, 1.1 turning, the half of B left out), its block
entities' walk (0.3 to 0.5 ms), and entities, which varied from 0.14 to 1.15 ms between runs with whatever was nearby.

Pictures at 32 chunks look as before (water, far hills, the portal tower). The engine switched off and on again draws the
same scene before and after; the first frame after switching on shows the sky alone, as the game's `allChanged` replaces
every section with an empty one then (not compared against the build before these changes).

- **A** (`9be65a3`): `GfxDevice.drawIndexedIndirectRuns`, several indirect draws with what they share bound once and
  only their vertex buffer, records and commands changing; the culled solid sections drawn with it (one draw of runs per
  ring and kind), and the blended sections too, the two ray passes' a mesh buffer at a time (`submit`, `byBuffer`). The
  main blended pass keeps its farthest-first order. The device-level "bind only what changed" was done this way, as an
  explicit draw of runs, rather than as a record of what is bound that every other call would have to keep true.
- **B**: `integration.GameSectionWalk` and a wrap of the `listIterator` call in `LevelRenderer.renderSectionLayer`:
  while the engine draws the terrain, the visible sections with any geometry at all are found once a frame and every
  layer's walk is given those. This is wider than the Sable plots alone, so it is right whatever has geometry (the
  moment after the engine switches on, before the game has rebuilt its sections, included), and the game still asks each
  about each layer. `compileSections` was left as it is.
- **C**: `terrain.SectionRegions`, the blended sections kept also in regions of 8x8x8 sections; the gather tests each
  region's box and looks only at the sections of those in view.
- **D** (built after the measurements above, off by default until measured: `-Daetheris.compileDirtyOnly=true`, given
  to the dev game as `tools/dev-game.sh start -PdevProps=aetheris.compileDirtyOnly=true`): the other half of B, for
  `compileSections`, which walked every visible section each frame (a `SectionPos` made for each, its mark read) to
  find the few marked dirty. `integration.DirtySectionWalk` keeps each section's place in the visible list, stamped as
  the graph adds it (`applyFrustum`, and the update's additions to the end in `setupRender`), with every mark the game
  sets (`setDirty`, `reset`); a wrap of the walk's `iterator` call gives it the visible sections that are dirty, in the
  order of their places, so it builds and schedules exactly what it did. Where it cannot vouch for that (another list in
  the game's place, as Veil's other camera puts there; the list emptied; a section in it twice) the game walks its own
  list until the list is next made again. `CompileWalkTargetsTest` holds the game's bytecode to those being the only
  places it changes the list and the marks. To measure: the script below, still and turning, with and without the
  switch, the ledger's "game: terrain setup, section compiling, its empty solid layer".

## To measure again

Dev remote, in a running game (`tools/dev-game.sh run <name>` with these on standard input):

```
set dlss false
set renderScale 100
view 32
wait 120
bench v32 600
report v32
set tracedReflections false
set tracedBounce 0
wait 5
bench noMirror 600
report noMirror
```

and for the profile, while it runs at 32 chunks: `jcmd <game pid> JFR.start settings=profile duration=30s filename=...`.
