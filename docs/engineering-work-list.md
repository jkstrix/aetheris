# Engineering work list

The one list of engineering work that came out of the review of 2026-12-01: every finding of the
[engineering review](reviews/2026-12-01-engineering-review.md) and every item of the optimisation roadmap (the generic
Vulkan and RTX recommendations in [engine-optimisation-reccomendations.md](engine-optimisation-reccomendations.md),
checked against the engine), and every item still open from the old open-items list (sections 9 to 11), in the order
they are to be done. It replaces the remediation tracker, the optimisation roadmap and `docs/open-items.md`. The old
open items that were ticked or obsolete were not carried over; their records are in the phase notes under
`docs/phases/` and in git history (`docs/open-items.md` as of commit `c0e4561`). Ids from there (B1, O7, RT30, ...) are
kept where an item carries one.

Tick an item when it is done and its tests pass, and say where and what it measured. Java paths are under
`src/main/java/com/comedymonkey/aetheris/`, shaders under `src/main/resources/assets/aetheris/shaders/`. In the
roadmap's text `TS` is `gfx/vk/TracedSun.java`, `VD` is `gfx/vk/VulkanDevice.java`, `TR` is
`terrain/TerrainRenderer.java`.

## Batches: how the work is done and tested

Testing each item on its own was costing more time than the work itself. So from 2026-12-01 the open work is done in
batches. A batch holds changes that touch the same part of the engine and are checked by the same test, so one test
session covers the whole batch. The owner accepts the risk that comes with that: a fault found at the end of a batch
costs more to trace than one found item by item.

**The rules:**
- **One commit per item** inside a batch, each one undoable on its own: it builds and passes the unit tests by itself,
  and `git revert` of it leaves the rest of the batch working. If the batch's test fails, find the commit with
  `git bisect` over the batch's commits (or revert the likeliest ones), then revert just that item and keep the rest.
  Don't go back to testing item by item.
- **Where two items in a batch touch the same code** (for example RT30's dead-code removal and LMP5 in batch 1), do
  the shared ground first, and say in the second commit's message which commit it builds on. Then a revert is done in
  the right order and doesn't conflict.
- **Nothing else goes into an item's commit**: no tidy-ups or fixes to other items mixed in, or a revert takes them out
  too.
- **Unit tests** run after each item, as before. They are cheap.
- **One test session at the end of the batch:** the batch's test below, in one sitting, in one game.
- **The owner looks only at picture batches** (11 to 14), once each, at the end. Neutral batches pass on stills and
  figures: stills at fixed places must match the stills taken before the batch to within 2 of 255, and the figures
  must be no worse than before.
- **A failed batch loses only the item that broke it.** That commit is reverted, the batch's test is run again to
  confirm, and the item is fixed and committed again later or set aside.
- Each item's own section below still holds its detail. Tick it when its batch passes.

| Batch | What | Items | The one test |
|---|---|---|---|
| **1** | Baseline, then the neutral lamp and ray wins | item 1 (baseline, taken first on the current build), item 2 with LMP13, item 3 (LMP5, RT-A3, LMP11, LMP14, SH4), RT30 with LMP16 and TD10 (the dead lamp code; LMP5 is part of it), SH9, RT-A10, LMP10, LMP2, LMP3 | The street of lights at native: `report` and stills before and after, three alternations; the five bench scenes; one run under the validation layer |
| **2** | Terrain drawing on the GPU (OpenGL side) | item 5 (TR6, TR7, early-Z), item 18 (precise barriers), SH5, SH6, SH7, SH8, TR8, TR4, FAR17 | Five bench scenes; stills of the lake, the street, a forest, water, glass, and clouds seen from high up (B14 must stay cured); fast turns, looking for holes |
| **3** | Render-thread CPU and streaming | item 7 (profile the flight first, in the same session), INT-8, FAR8, FAR5, FAR9, TD3, INT-6, TR12, INT-5, INT-4, FAR7, INT-9, FAR15 | The `flight` scene (1% low and worst frame) and the five bench scenes |
| **4** | Vulkan, video memory, DLSS and presenting | item 6 (TR9, RT-A8, RT-A7, and what is left of VK8), INT-10, TR10, FAR11, FAR12, VK6, VK7, VK10, VK11, VK13 with R-V.5, VK14 | `vkmem` across toggling each feature; the rescale scenes; twenty window resizes; DLSS, frame generation and presenting off and on; leaving and rejoining a world; engine off and on; quitting; all under the validation layer |
| **5** | Correctness and guards | INT-3, INT-1, TD19, FAR4, TR2, LMP1, RT-A1, TD1, TD2, FAR18, TR14, E7, FAR19, INT-15 | Unit tests, then the check's `toggles` place under the validation layer (frame generation on and off) with no finding and no error in the log |
| **6** | Far terrain on a server, and its storage | FS1, FS2, FS3, FS4, FS5, FS6, FS8, FG4, FG5, FAR6, FT1, FT2, FT3, FT5, FT6 | Unit tests, then one dedicated-server start with one client joining. No game test of its own, so it can run beside any other batch |
| **7** | The release build | item 4 (B1, R-V.6, VK12, TD6, TD8), TD11 and LMP17 (the same move of shader text out of Java into files), TD9, TD15, TD17, TD7 (the LICENSE file) | The built jar started in a normal launcher, with ray tracing and DLSS on; dev-run stills match batch 1's |
| **8** | Code structure, no change in behaviour | TD12, TR13, TD16, TD18, INT-14, SH22, TD13, TD14, TD21 | Unit tests; the stills match; the five bench scenes are no worse |
| **9** | Ray structures (answers the same to the bit) | item 15 (RT-A4), item 16 (LMP7, RT-A6), item 17 (RT-A2) | The street, the lake and a forest at native: `report` before and after; stills identical |
| **10** | Vulkan overlapping OpenGL | item 14 (VK5) | The street at native, `report` before and after; one run under the validation layer |
| **11** | Picture: cheaper lamps | item 8 (LMP6, LMP4, SH13), LMP12, LMP9, LMP15 | Stills against exact rays in the street; the owner watches the street in motion |
| **12** | Picture: sun, grain and anti-aliasing | item 9 (RT-A5, RT-A12), SH16, SH17, SH18, SH20, SH21, VK9 | Stills by day and while moving; the owner watches by day, with DLSS off and on |
| **13** | Picture: shading and the far look | SH2, SH3, SH10, SH11, SH12, SH19, INT-11, FAR10, FAR16, FR2, FR3, FG1, FG2, FG3 | Stills of near and far terrain, the sky, and creatures; the owner flies over hills at dusk and at noon |
| **14** | Picture: one denoiser, and resampled lamps and bounce | item 10, item 11 (LMP8), item 12 (RT-A11) | XL; the owner watches the street and the lake in motion. Likely more than one sitting |
| **15** | Data formats | item 19 (TR11, SH14, RT-A9), SH15 | Five bench scenes, video memory, the stills match (SH15 changes the picture: the owner looks) |

### Batch 1: passed 2026-12-01

Each item below is committed on its own with its unit tests passing, and the batch's test passed; the done ones are ticked
in their sections. The
check is `tools/bench/check.ps1` (native 3840x2160, a pristine copy of the test world, four places in the street of
lights, a report, a still and three timed runs at each) and `tools/bench/check-compare.py` (added for this; commit
`4a79672`). `EngineShadersTest` (`d515976`) now compiles every OpenGL program the terrain renderer builds, so a shader
mistake fails the unit tests.

**Before** (`batch1-before`, at `afe39c6`, 2026-12-01), medians of three runs of 600 frames:

| Place | fps | 1% low | GPU ms | Vulkan's frame rays ms | Sun maps ms |
|---|---|---|---|---|---|
| Street at night, west end looking east (63 lamps) | 92.9 | 33.2 | 10.79 | 2.90 | 0.16 |
| Street at night, east end looking west | 78.1 | 27.7 | 12.88 | 4.53 | 0.18 |
| Street at noon, west end | 94.5 | 32.4 | 10.67 | 2.94 | 0.15 |
| High over the street at noon | 140.5 | 33.8 | 7.12 | 0.73 | 0.15 |

| Item | State | Commit |
|---|---|---|
| item 1 (baseline) | Partly: the whole-frame baseline above. The table of each traced feature switched off and on is still to take | `4a79672` |
| item 2, LMP13 | Done: the section table, lights, far terrain's frame, the sun maps' views and the lamps' frame block in the card's own memory where Resizable BAR offers it; the log says which memory they got | `fc3205e` |
| SH4 | Done for (a) to (c); (d), the lamp reads, left: the flag they set also lights far lamps, so it is not a pure reorder | `f35aa6a` |
| SH9 | The exact half done (far lamps' costliest sums after their cheap tests); the lamp record decoded once is left for LMP14 | `ab69ba3` |
| LMP11 | Done: one texel drawn by the blend's weights | `88332d6`, test `a4422b9` |
| LMP10 | Done: the air's answers in two 32-bit whole numbers (16.6 MB less at native) | `b1b9e2b` |
| LMP3 | Done: a section stored again with the same shape no longer redraws shadow pictures | `02029fb` |
| RT30, LMP16, TD10, LMP5 | Done: the lamps' volumes, the counting, `lampMeasure` and the comparing switches out (1,728 lines out, 230 in; the pipelines' table 3 by 2, not 3 by 128); `lampRaysEveryPixel` and the walk kept, the walk's grids fed only in a frame that reads them (Faint Lamp Rays 2 or `lampWalk`) and made afresh when fed again. The default ray shader does what it did: its SPIR-V differed only by four unused constants with the compiled-out families gone, and optimises to the same module with the never-set switch bits read as nought | `58d94f5` |
| LMP2 | Done: the terrain's lights kept from the last walk (2 blocks wider) and chosen among again from there; the same choice | `e4ea5c2` |
| LMP14 | The steadying pass's half done (each lamp taken apart once a group, in shared memory). The lighting pass's half, with SH9's record decoded on the CPU, is left: it widens the frame's uniform block, which the tracer copies too, for 0.03 to 0.1 ms | `38d4269` |
| RT-A10 | Done: no lamp list gathered by a group in a frame with no lamps, nor where none of its pixels has a ray start | `2eb530a` |
| RT-A3 | **Set aside.** Its exact part (no maps when nothing reads them) almost never applies: entities, water, glass and the hand fall back to them. Its real part (traced again only when the scene changes) needs a whole-scene change signal, and gains nothing in the street, where the turning beacon changes the scene every frame. To be taken up with item 17 (refitting), which needs the same signal | |

**The batch's test.** The first comparison of stills could not decide: two runs of the same build differed by clouds,
water and flicker, which move with the game's clock. The check now holds that clock still (`prop aetheris.devClock`,
`3c8a186`), and the before build was `afe39c6` with only that change. Medians of three runs of 600 frames at native
3840x2160, before against after:

| Place | Still, mean difference of 255 | fps | GPU ms | CPU ms | Worst frame ms |
|---|---|---|---|---|---|
| Street at night, looking east | 0.74 | 89.6 to 90.6 (+1.1%) | 11.16 to 11.06 | 7.06 to 6.98 | 32.9 to 33.2 |
| Street at night, looking west | 0.82 | 74.9 to 76.7 (+2.5%) | 13.36 to 13.10 | 7.81 to 7.06 | 54.8 to 41.3 |
| Street at noon | 0.82 | 90.4 to 92.6 (+2.4%) | 11.06 to 10.85 | 7.37 to 6.90 | 44.3 to 30.4 |
| High over the street at noon | 1.81 | 138.6 to 139.6 (+0.8%) | 7.26 to 7.16 | 5.05 to 4.95 | 25.3 to 24.6 |

Every still within 2 of 255 (two runs of one build differ by 0.8 to 2.0). Between sessions the same build's figures
move by 3 to 4%, so the gains are small and within that, but none is a loss. Under Khronos's validation layer
(`-Validation`, the street at night and high at noon): the layer on every Vulkan instance, no finding.

### Batch 2: passed 2026-12-01

Each item committed on its own with the unit tests passing, and the batch's test passed; the done ones are ticked in
their sections (TR4, FAR17 and SH6 stay open for what is left of them). The check gained two
places for this batch (`f3351d8`): the lake beside the street from above, and the hills west of it.

| Item | State | Commit |
|---|---|---|
| SH8 | Done: the shadow shaders declare `depth_greater` (the signs' text `depth_less`), so depth can be tested before them | `121f0f3` |
| SH5 | Done: the clouds' walk stops where the line meets terrain | `1d8406b` |
| SH7 | Done: terrain depth in place of the albedo's alpha in bloom, the relight, the motion vectors and the heat taps; bloom reads nothing it throws away while the hand is relit. The second run of the whole bloom chain for a held light is left | `afb21ec` |
| TR8 | Done: the clouds drawn into a colour-only framebuffer, reading the frame's depth directly; one full-screen copy and 31.6 MB fewer at native 4K | `51dce10` |
| TR4 | In part: the blended sections gathered once a frame for a view, and counted once. The three uploads of the same list and the "level fluid tops only" mark are left | `4fa4ac0` |
| FAR17 | The first part: far quads' distance from the matrix's fourth row. The far shadow map's bias by polygon offset is left (it matters only while the far map is drawn with rays off) | `c707ae5` |
| item 18 | OpenGL's part: a dispatch's barrier names what it can have written, not every bit. The Vulkan device's generic path is left (it serves only the start-up check, VK11) | `5db87c0` |
| SH6 | In part: the light shafts transform the line of sight once a pixel, not once a step; the relight reads its lightmap texel once. The rest is left: the driver likely hoists most of it already | `b45134c` |
| item 5 (TR6, TR7, early-Z) | Done in three commits: quads that never discard drawn with the G-buffer shader built without `discard` (the End portal's surface counts with those that may); three rings of distance drawn nearest first; quads grouped by facing (six directions and the rest, by the rasteriser's own winding rule), the groups that cannot face the camera not sent, by a conservative test against the section's box. Shadow passes draw every group. New tests: `CulledListsTest`, `QuadGroupsTest`, `FacingCullTest` (1,500 random sections: every quad facing an eye near the camera drawn exactly once). For the owner, when they will: leaves, panes, plants, vines, grass block sides, End portals and gateways, faces seen edge-on with view bobbing, caves, 32 chunks along an axis | `1a432fb`, `da8a9d0`, `57bc28b` |

**The batch's test.** Before: `dfa1c3d` (batch 1's end); after: `e6a37e5`. Medians of three runs of 600 frames at
native 3840x2160:

| Place | Still, mean difference of 255 | fps | GPU ms | CPU ms |
|---|---|---|---|---|
| Street at night, looking east | 0.51 | 94.6 to 94.6 | 10.57 to 10.63 | 6.88 to 6.59 |
| Street at night, looking west | 0.62 | 79.5 to 79.6 | 12.58 to 12.56 | 7.06 to 6.88 |
| Street at noon | 0.79 | 96.7 to 97.1 | 10.39 to 10.32 | 6.30 to 6.56 |
| High over the street at noon | 1.51 | 143.9 to 146.4 (+1.8%) | 6.96 to 6.83 | 4.95 to 4.71 |
| The lake from above | 3.09; 0.80 allowing one pixel | 123.8 to 124.6 | 8.13 to 8.05 | 4.74 to 4.97 |
| The hills | 1.54 | 136.1 to 137.9 (+1.3%) | 7.36 to 7.29 | 4.58 to 4.56 |

The lake's still differs by a line along every block edge, which is the jitter's phase at the moment of the shot: with
each pixel allowed to match one a pixel off, every place is 0.37 to 0.80, and no 16-pixel square anywhere has more than
26 pixels off by more than 48 but one in the street, a torch's flame particle (particles come and go). By stage, GPU
ms: bloom 0.04 to 0.10 less at every place (SH7), the clouds 0.02 to 0.06 less at five of six (SH5, TR8). "draw 1"
(item 5): the hills 0.60 to 0.52, the lake **0.34 to 0.53** (one reading each; the lake's whole frame was still 1%
less), the street within a few hundredths. To watch: whether the rings and groups cost more draws than they save
looking down on open ground. Under Khronos's validation layer: no finding.

### Batch 3: passed 2026-12-01

**Item 7, the flight's worst frames, profiled first** (Java Flight Recorder over the `flight` scene; `-PdevJfr=file`
added for it). Two findings, both cured:
1. **Far terrain's capture read the average colour of every block texture again at every game tick, on the render
   thread.** NeoForge's `TextureAtlas.getTextures()` returns a new `Collections.unmodifiableMap` wrapper at each call,
   and the test for a resource reload compared it by identity, so it always said "reloaded". It was about a fifth of the
   render thread's time in the flight, in stretches of up to 164 ms, and it ran in every scene, not only while flying. A
   reload is now known by the atlas's missing-texture sprite, which the game makes anew only then (`9460ee8`). The
   flight, one run each: 116.5 to 153 to 168 fps, 1% low 9.5 to 16 to 19, worst frame 363 to 82 to 126 ms.
2. **The terrain mesher pushed a new pose (two matrices) for every block and layer**: about 3 GB of garbage in 14
   seconds of flight. One pose is set to each block's place, the same matrix (`5780c20`).

What is left in the flight: young collections of 18 to 26 ms (the game's own chunk building and generation allocate
most: 2.75 GB a second in all), and far terrain's per-frame CPU work (FAR8 and the profile's hot methods, below).

| Item | State | Commit |
|---|---|---|
| item 7 | Done: the two findings above | `9460ee8`, `5780c20` |
| TR12 | Done (its third point; the rest is in other items or sound): the section table sends its changed slots in runs, not one range | `f7adffe` |
| INT-6 | Done: the whole-frame ledger runs for the full report and in development runs, not for the summary | `055a239` |
| TD3 | Done outside far terrain and the capture: run-constant switches read once. The live comparing switches stay for TD9 | `aa544ff` |
| FAR8 | Done in two commits: patches hold their parent and children; switches read once a frame; no occlusion buffers or uploads while that test is off; tile requests made on a worker; the cover kept in plain int arrays (FarCover), tested 32 chunks at a time and worked out only for what changed | `fd22134`, `77031bf` |
| FAR7 | Done: a patch's ray mesh allocates nothing but its result (packed pieces, a stable radix sort); byte for byte the old output (FarRayMeshMergeTest keeps the old code as the reference) | `dbd744d` |
| FAR5 | Done for the close and the kinds: a tile's kind kept beside its present bits, so `kind` never reads; a store closed on a thread of its own at a dimension change. The opening (Medium) is left: new tiles' numbers must follow the last on disk | `7b1cc9f` |
| FAR9 | Done: no far terrain kept for a dimension with no sky (`FarServerLimits.KEEP_WITHOUT_SKY` turns it back on for O4/O6) | `642ae53` |
| FAR15 | Done: the default subscription ceiling 16,384; an existing config keeps its value | `f49689c` |
| INT-8 | Done: parts keep their world box while the structure stays put, the structure's box tested first, no small allocations a part | `5bc2d75` |
| INT-4 | Done on the CPU: block entities walked and all drawn at the first capture of a tick, only the changing ones between. Still one set in the tracer, so its structure is still rebuilt while anything moves (a second set left: buffers and the quad limit split two ways) | `4ef1f4e` |
| INT-5 | Its exact parts done (changes and place worked out once; the entity list walked once a frame for all three users). The near-entity time budget is a picture change, for batch 11 | `d3fa1cb` |
| TD3, the capture's | Done: two switches read once a frame into fields | `5ae9668` |
| INT-9 | Done: textures' colours read on a worker (a DynamicTexture's image) or by a GPU copy into a mapped buffer collected after a fence; nothing read back on the render thread | `84ac5df` |

**The batch's test.** Before `5077117` (batch 2's end), after `f49689c`. The five bench scenes and the flight, three
runs of 1,000 frames each (2560x1440), medians:

| Scene | Avg fps | 1% low fps | 99th ms | CPU ms | GPU ms | Video memory |
|---|---|---|---|---|---|---|
| empty | 805 to 1,051 (+31%) | 69 to 395 | 13.4 to 2.3 | 1.17 to 0.89 | 1.25 to 0.96 | +1% |
| typical | 211 to 249 (+18%) | 45 to 126 | 19.5 to 6.5 | 3.86 to 2.47 | 4.75 to 4.01 | +3% |
| lights64 | 176 to 193 (+9%) | 42 to 106 | 21.1 to 7.5 | 4.05 to 2.47 | 5.68 to 5.19 | +4% |
| longdraw | 245 to 295 (+21%) | 48 to 151 | 18.8 to 6.0 | 3.14 to 2.16 | 4.09 to 3.39 | +5% |
| stress | 36.7 to 60.8 (+66%) | 18 to 25 | 51.8 to 36.5 | 27.0 to 16.3 | 27.3 to 16.4 | +6% |
| flight | 130 to 169 (+30%) | 26 to 42 | 31.8 to 20.2 | 7.39 to 5.31 | 7.72 to 5.95 | +5% |

Most of it is item 7's first finding, the textures read again every tick. The street of lights at native 3840x2160
(the stills check) is GPU-bound and moved within the noise (-0.3% to +3.2%). Stills: all within 2 of 255, 0.39 to
0.69 allowing the jitter's pixel; the street's one patch is a torch's flame particle and a block's animated fire,
which run on the game's ticks. Video memory is 16 to 270 MB higher after; not yet explained (more far terrain held as
it now arrives faster, or INT-9's read buffers): for batch 4, the memory batch, to look at. Under Khronos's validation
layer: no finding.

### Batch 4: passed 2026-12-01

| Item | State | Commit |
|---|---|---|
| TR9 | Done: the tracer's frame-sized targets made when rays are first sent, the bounce pair when bounce is gathered, the relight copy only with `-Daetheris.relightCopy` (about 380 MB with rays off at native 4K) | `fc33553` |
| RT-A8 | Done: staging 32 MB and build scratch 16 MB (from 96 and 48), one scratch for the shapes, the mirror and lamps' colours images made when first wanted; a structure larger than its share is built alone with a buffer of its own (`TracedSun.room`) | `82cd1ce` |
| RT-A7 | Done: far patches keep an 8-byte record a quad and let go of their vertices after the build; the rays read the same numbers from the records (about 84 MB) | `65142d9` |
| FAR12 | Done: a region file gives back its free end when closed or let go idle | `ee58e60` |
| INT-10 | Done: the world left is no longer kept by the mod's static fields; the captures' writers made only once there has been a tracer | `3ec3e28` |
| TR10 | What batch 2 left: the lists shrink again once a quarter is used; the 64-buffer limit is said in the log | `a8d4235` |
| item 6, the budget | Done: `VK_EXT_memory_budget` enabled where offered, each heap's budget and use in the full report and the dev report. Eviction by `MemoryBudget.isOver` left: its limits are not the driver's budget, and letting go of terrain changes what is drawn | `77b9a7a` |
| FAR11 | Done: level-0 patches deep under loaded terrain are not asked for, meshed or held; the coarser patch is held in their place, not drawn. **For the owner to judge**: when loaded terrain goes all at once (render distance turned down sharply) the coarse level shows until the fine patches are meshed again. `-Daetheris.farKeepCovered=true` puts the old behaviour back | `a3d24ba` |
| VK13, R-V.5 | Done: `MemoryStack.TLS` by plain reflection, `Unsafe` only as a second try, a warning naming the cause if both fail | `3aee697` |
| VK10 | Done: the start-up sharing check runs once a card and driver build (`aetheris/cross-api-check.txt`); `-Daetheris.crossApiCheck=always` forces it | `d1cf8af` |
| VK11 | Done: its faults cured (a full staging buffer no longer waits for the GPU mid-frame, StagingPool; closing an object is one look-up, DispatchSets) | `fe93e4a` |
| VK7 | Parts (a) and (b) done: frame generation switched on after DLSS no longer remakes the device and restarts NGX; the settings screen no longer hashes the 59 MB file at every click. Part (c), DLSS started on a worker, left: the device and the OpenGL imports must stay on the render thread, and NGX would need one lock round every call; time the start first to see whether NGX's start or the first feature is the seconds | `814bfbd`, `de86f64` |
| VK14 | Done for the shared device: made once with the union of what DLSS, presenting and frame generation can ask for; the remaking kept as a fall-back. The tracer keeps a device of its own (not low risk) | `5aa89ca` |
| VK6 | Done for the back buffer: while Vulkan presents, the game's blit into the never-swapped back buffer is left out (made at the swap in a frame OpenGL swaps after all; `-Daetheris.backBufferAlways=true` as before). Merging frame generation's two kept depth textures left (not simple) | `0743cf7` |
| VK8's leftovers | Not done: frame generation's pictures and DLSS's output at a change of window size need their subrects passed by the native bridge (`generationEvaluate` in `native/aetheris_dlss.cpp` leaves FG's subrect fields at nought; the SDK has them), so a rebuild of the bridge | |
| batch 3's higher video memory | Looked into: no leak and no buffer held for nothing; most likely more far terrain held (FAR15, FAR8), which TR9, RT-A7 and FAR11 more than give back | |

**The batch's test.** Before `b8d7050` (batch 3's end), after `0743cf7`. Bench scenes at 2560x1440, three runs of 600
frames, medians:

| Scene | Avg fps | 1% low fps | GPU ms | Video memory MB |
|---|---|---|---|---|
| typical | 250 to 256 | 102 to 145 | 3.99 to 3.91 | 4,370 to 4,174 (-4.5%) |
| longdraw | 292 to 293 | 108 to 155 | 3.43 to 3.41 | 4,370 to 4,107 (-6.0%) |
| dlss | 254 to 257 | 143 to 142 | 3.93 to 3.90 | 4,588 to 4,383 (-4.5%) |
| rescale (DLSS) | 256 to 257 | 138 to 150 | 3.90 to 3.90 | 4,690 to 4,461 (-4.9%) |
| rescale-taa | 320 to 315 | 176 to 154 | 3.13 to 3.18 | 4,690 to 3,933 (-16.1%) |

Stills: all within the noise allowing the jitter's pixel, but for the hills in the before run, which was taken from
another place (it differs by 36 from both batch 3's and batch 4's hills, which agree to 0.6 to 0.9). The street at
native 4K read 1.7 to 2.5% slower on the GPU, within the 3 to 4% the same build moves between sessions. The first after
run's game ended at once in rescale-taa (exit -1, no crash report, no Java error, no event in Windows' logs); run again
it passed, the same scene first. Under Khronos's validation layer, with the new `toggles` place (traced shadows,
DLSS, frame generation, presenting, twenty window sizes, the engine off and on twice): batch 4 adds no finding. **30
findings, the same before batch 4,** all while frame generation runs: see INT-15 in section 4.

### Batch 6: passed 2026-12-02

All fifteen items, one commit each, merged (`56c3144` to `945c06b` on the agent's branch; on main from FT5 to FT2):
FT5 the store's cache a setting; FG4 generation's settings in the server config; FG5 a 600-tick quiet period for saved
chunks (captured at once when one unloads); FS8 a rough tile known as rough; FS6 a pruned status the client re-asks
after; FS3 a cap over all players; FS4 limits reloaded while the server runs; FS5 the permission `aetheris.far.generate`;
FS2 coarse generation for remote players out to `generationRadius`; FS1 palette identities sent so clients recolour
with their own textures (`PaletteIdentities`; blocks sharing one map colour all take the commonest); FAR6 a flush
written one batch a region (records before slots kept); FT6 measured; FT1 region files compacted when idle with a
quarter or more of holes; FT3 tiles listed by area; FT2 removing by area, all, or by age, with `/aetheris far count |
remove | remove all | age`. The protocol stays version 1: the new status and message go only to a client that asks
by a hello flag. FT6, tiles a second at 4 files: 1 worker 15k to 18k, 4 workers 49k to 64k, 8 workers 49k to 109k,
16 workers 56k to 128k (writing into a few files no longer stops scaling at four workers). Test: 1,086 unit tests
pass; the dev game's stills match batch 4's. Not yet run: a dedicated server with a client (the agent's list of what
to look at is in its report: texture colours on far terrain, generation out to 64 chunks, a live config change, the
permission, a prune and re-ask, the commands, compaction leaving no `.compacting` files). **Decided by the owner, 2026-12-02, and done (FS9):** generation round players is opt-in (`generationRadius` 0 by
default), with an operator-only command to generate chunks instead. Was: `generationRadius` defaults to 64 chunks, which on a server with new-chunk generation on adds real chunks to the save
round every player whose client asks (the client asks by default). Left: config labels in `en_us.json` (far
terrain's settings have none, old or new); a coarse tile a client was sent and cannot rebuild is lost if an area
removed reaches into it.

### Batch 5: passed 2026-12-02

| Item | State | Commit |
|---|---|---|
| INT-15 | Done: the buffer NGX asks the address of (each set's "interpolation left out") made with that usage, and addressed buffers allowed wherever the feature is on; the barrier after the evaluate no longer names the back buffer as shader-read (NGX leaves it general); the third, NGX's own images, which the mod cannot reach, logged at INFO as NGX's. With the layer on, buffers, images and views are named `aetheris: <label>` | `1c81eb9` |
| INT-3 | Done: each draw caught on its own, its partial quads taken back, and only the renderer that threw left out (logged once) | `7b6372b` |
| INT-1 | Done: the Flywheel backend registered only with the Flywheel tested (1.0.6), a LinkageError anywhere Flywheel calls it standing it down to Flywheel's own | `4d4840c`, `27f9c5d` |
| TD19 | Done: the versions read (Create 6.0.10, Sable 2.0.6, Veil 4.3.2, Flywheel 1.0.6) said at start, with a warning for any other; the optional dependencies accept any version, so an update never keeps the game from starting | `44e04fd`, `27f9c5d` |
| FAR4 | Done: ray quads from tiles older than the drawn mesh not given to the tracer | `86db0ff` |
| TR2 | Done: the block atlas imported again and the tracer's copy dropped when the atlas is stitched again | `4d37796` |
| LMP1 | Done: a lamp's key snapped to a 4096th of a block before rounding, so it keeps one key while the camera moves | `0a573bc` |
| RT-A1 | Covered by batch 4's RT-A8 (`TracedSun.room`); a note only | `921ef8d` |
| TD1 | Done: Distant Horizons keeps the engine off | `3c10e18` |
| TD2 | Done: `-Daetheris.farGenTest` starts FarGenDev in a dev run | `2c7b303` |
| FAR18 | Done: a tile's largest size below the codec's, so `STATUS_TOO_LARGE` can happen, and is tested | `c16469f` |
| TR14, E7 | Done: the streamer answers "all drawn" and "how many drawn"; the game's two answers (and so Dailies' and F3's) take the engine's in | `e0f4325`, `c66757a` |
| FAR19 | Done: far terrain's measuring switches, the second form of the hand-over and the whole occlusion test (FR1 measured it a loss) taken out | `81b9c2f` |

The test: 1,120 unit tests pass. The toggles place under Khronos's validation layer (traced shadows, DLSS, frame
generation on and off, presenting, twenty window sizes, the engine off and on twice): **no finding**; NGX's own images
reported ten times at INFO. Stills against batches 6 and 7: 0.32 to 0.95 of 255 allowing the jitter's pixel, far
terrain the same; the street's patches the torch's flame and a block's animated fire. The start says "Mods whose
insides Aetheris reads: Create 6.0.10, Flywheel 1.0.6, Sable 2.0.6, Veil 4.3.2". Left: the side effects INT-3 suspects
(a renderer drawing by itself during the capture) were not shown and are not touched.

### Far terrain's rest, 2026-12-03: merged, to be tested with the presenting fixes

The owner's decisions on batch 13's unfinished parts. FG3 reverted (`e9dca1e`): far terrain is not to show block
entities at all. Blocks drawn by their block entities (render shape not a model: chests, beds, signs, banners, heads,
shulker boxes, most of Create's machines) are left out of far tiles, the ground showing (`35a1c1b`,
`-Daetheris.farBlockEntities=true` keeps them); furnaces, hoppers and barrels stay; stored tiles keep them until
recaptured. FG1's rest (`801c044`, `-Daetheris.farRecolourStored`, on): a table of each far colour's block and biome by
name (`aetheris/far/palette-names.bin`, tens of KB) recolours all stored far terrain after a pack change, on reading,
and patches are meshed again; tiles stored before this, and server tiles without identities, recolour when recaptured.
FAR16's part 2 left for the quality slider (O7).

### Presenting fixes, 2026-12-03: built, to be tested with the far-terrain changes

The owner's reports: the window's frame and the taskbar vanish when the game is maximised (not full screen) until the
Windows key; the red loading screen sometimes stays frozen until switching away and back. Done: swapchains refuse
exclusive full screen where offered (`18ca963`, `-Daetheris.allowFullScreenExclusive=true` leaves it to the driver);
presenting through Vulkan starts once the loading screen is gone (`71e0f73`, `-Daetheris.presentAfterLoading=false`);
the presenting window shown at once when made (`7717f85`). Test: a validation run, then the owner maximises and starts
the game a few times.
Tested 2026-12-03: validation clean; the owner: "window sizing and title bar is fixed". The freeze remained, and the
owner found it repeats on switching to vanilla and back: the presenting check at every switch on made its own device and
presented 30 frames at some 150 ms each, four to five seconds still. Now once a game, 3 frames (`PresentCheck`,
`-Daetheris.presentCheckEveryTime=true`); to be seen.
Then, 2026-12-03 (the owner's tests): the freeze happens only in full screen (the game's full screen is OpenGL's
exclusive full screen), never in a window; the screen captured through the compositor had the new picture while the
monitor kept OpenGL's last one. NVIDIA's "Vulkan/OpenGL present method" set to "Prefer layered on DXGI swapchain" cures
it; "Prefer native" does not; Auto (the default) freezes. Tried and not curing it on Auto: nudges (`presentNudge`:
parentframe, childcycle, redraw, dwmflush, overlay, cover; resize untried), VK6 back, the full-screen-exclusive extension
off, and every recent switch back at once (which also left vanilla drawing only the sky: to look into). Exclusive full
screen is now refused only while the game is not full screen (`b60a503`; the maximised window keeps its frame). Still
to try: a reboot (the owner's machine after four days of this), then the build from before VK8 (`ffe8bf0^`, VK8 has no
switch), and Vulkan's application-controlled exclusive full screen. Leaving full screen with F11 once left the window
without its frame until resized.
Undone at the owner's word, as they did not cure it: the nudges and the repro harness (reverted `8be8405`, `309ac34`,
`00a3fa0`, `ce44f78`), the presenting window shown at once (`7717f85`), presenting started after loading (`71e0f73`).
Kept: exclusive full screen refused while not full screen (`18ca963`, `b60a503`; the frame fixed), the presenting check
once a game with 3 frames (`f7d92d5`; the stall at every switch on gone).
Bisected with the owner, 2026-12-03, on Auto: a build of 2 December 06:03 freezes; the build before VK8 (`e77fe01`)
freezes; the end of 30 November (`e2f6487`) freezes; the first presenting build (`d9636cc`) was too early to judge
(stripes). So full screen with presenting through Vulkan has never worked with NVIDIA's present method on Auto: not a
regression. To decide: OpenGL presents while the game is full screen (simple; frame generation then only windowed or
borderless), or exclusive full screen taken by the application (VK_EXT_full_screen_exclusive, application-controlled).
The owner chose the second. Built (`a84c1cd` on the agent's branch, merged): while the game is full screen the Vulkan
swapchain is made application-controlled on the game's monitor and acquires exclusive full screen; whenever it is not
held (refused, lost, let go of on losing the focus) OpenGL presents that frame, so the picture can never freeze;
released in the frame the game leaves full screen, before the swapchain is remade to refuse it, and before closing;
retried on regaining the focus and after 1, 2, 4, at most 8 s. One log line per acquire, loss, release, refusal.
`-Daetheris.presentExclusive=false` leaves it to the driver as before. The state before it is tagged `before-fse-app`.
To test with the owner (NVIDIA at Auto): full screen start-up, F10, alt-tab, F11 out and in, windowed and maximised as
now, then with frame generation on. Risks: the acquire refused for the child window (then OpenGL presents in full
screen); the acquire taking the focus (an acquire/release loop).
Tested 2026-12-03: the driver refused to make the swapchain application-controlled (Vulkan error -3): the presenting
window is a child of the game's, and Windows lets only a top-level window hold exclusive full screen. A follow-up kept
Vulkan in a window and OpenGL in full screen (`dd34bd9`), so frame generation would not run in exclusive full screen,
which was not what was promised. Both reverted at the owner's word (back to `before-fse-app` in the code); the owner
will look at the hand-over themselves. Left open: exclusive full screen with Vulkan presenting on NVIDIA's Auto (a
top-level presenting window, or borderless full screen, are the routes found).
Fixed 2026-12-03, the owner's own fix (`676c004`, tested by them): in the game's full screen the monitor is handed from
OpenGL's picture to the compositor, which shows the Vulkan window (`FullScreenHandover`), so the picture no longer
freezes on NVIDIA's Auto. The review's findings fixed on top (`6fe151f`): retried after a failed hand-over, decided by the
window being on a monitor, handed over again when GLFW puts the popup style back, the game always brought back to the
front, only the popup bit restored, frame generation's presenting let finish first. The owner, after `6fe151f`: "Still
works".
The two small bugs, looked into 2026-12-03:
- Vanilla drawing only the sky after the switches set at once: not reproduced on today's code. With
  `presentCheckEveryTime=true`, `allowFullScreenExclusive=true`, `backBufferAlways=true` and `raysWaitLate=false`
  (`presentAfterLoading` is gone), vanilla after switching off matched a run without them in stills 1 to 24 s after,
  terrain from the first second. The owner believes it was an earlier version's. The 378 "Depth formats do not match"
  errors in that run's log were Veil's light pass in the first seconds of vanilla before the engine came on (see
  `VeilCalls.stencil`), not this. Closed.
- The window frame missing after leaving full screen with F11: not Aetheris's, and not `RenderSize` (it sets only the
  framebuffer size; the windowed size is saved from GLFW's window size). The dev game starts in full screen
  (`run/options.txt`), so Minecraft's windowed size is the size NeoForge's loading window was made at, from
  `run/config/fml.toml`: 3840x2160, left there by a run with `-PdevSize=3840x2160` (NeoForge writes `--width` and
  `--height` back into that file). Leaving full screen restores that as the window's inside, so on a 4K monitor the
    frame is off the screen. The same happens in vanilla Minecraft started full screen with a 4K window size. The owner's
  choice: the dev game's `fml.toml` set to 1920x1080, no change in Aetheris (a `-PdevSize=3840x2160` run puts it back).

### Batch 14, 2026-12-03: built, switches off, for the owner to see in motion

Design (read-only review): LMP8 and ReSTIR GI judged unlikely to pay on the old figures, RT-A11 as written a no-op at the
default, item 10 worth it for the picture, DLSS RR possible but a batch of its own. Built, merged into main, all OFF
by default: 14.0 measuring (stage timers "sun steady", "bounce gather", "steady distance"; Vulkan parts "lamp pictures",
"mirrored and bounced", "sun and lamps"; `-Daetheris.devNoLampRays`; check places `street-night-turn`, `lake-fly`;
`-Steady` and tools/bench/steady-compare.py, run with `python -P`); RT-A11 (`bounceTile`, the gather in shared memory);
10a/10b/10c the shared steadying for the sun, bounce and lamps (`sharedSteadying`, sub-switches `.sun`, `.bounce`,
`.lamps`; history kept with screen reflections off too, which today it is not); LMP20 (`blurredSpinners`: fast-spinning
parts cast a blurred part shadow through a cylinder tested in the ray shader; with it on the ray shader is compiled
at run time, so dev runs only for now). Measured (alternated in one sitting, `b14-off1/2` against `b14-on1/2` with
`sharedSteadying` and `bounceTile` on): high noon and the street level, the lake 2 to 6% down; the bounce gather 0.24 to
0.31 ms (so RT-A11 passes its 0.1 ms bar; with the tile and bounce steadying on 0.22 to 0.24); the sun's steadying
0.08-0.11 to 0.26-0.33 ms plus 0.025 for the distance picture: over the batch's 0.1 ms budget, to bring down before it
could be on. Steadiness by the new tool: flicker standing the same (lake 2.80, street 0.66-0.67); settling after a turn
not measurable that way (moving water, clouds and jitter swamp it): for the owner's eye in motion. **Lamps reproduced
(LMP8's bar):** with `devNoLampRays` the street at night (west) goes 77.2 to 110.0 fps, GPU 12.97 to 9.11 ms, Vulkan's
rays 4.34 to 0.89 ms (sun and lamps 3.33 to 0.21): lamps cost about 3.4 ms of rays and 0.5 of OpenGL, far past the 1.5 ms
bar, so LMP8 is being built after all (behind a switch). Merged with it (`54dd8bd`): TR4 (one upload of the blended
list, level water tops never re-sorted), VK7 (c) (DLSS's 1.75-1.8 s start on a worker, `dlssStartAside`, on: to be
proved safe under the validation layer), INT-5 (`nearEntityBudget`, off), RT-A3 (`sunMapsWhenChanged`, off), SH3
(`linearDistance`, off). Being built: opacity micromaps (the forest reading: leaves with holes cost up to 1.3 ms of
rays), LMP8, a DLSS Ray Reconstruction spike.
**LMP8 built** (`9586aee`, `a174be6`; `-Daetheris.resampledLamps`, off by default; `.exact` 0 to 3, 2 by default, `.rays`
1 or 2, 1 by default). Why LMP4 and LMP6 saved nothing: a warp walks its group's lamp list together, one step a lamp
however few of its pixels ask it, and a ray to one lamp from 8 pixels side by side takes about as long as from 32; so the
lamps' cost goes with the lamps a warp asks, not the rays. So each pixel now chooses before it asks: its 2 strongest by
`lampWeight` exact, up to 3 lamps glass lately coloured exact (RT18, marked by the frame in the keeping's words, held 8
frames), and one drawn from all the rest by weight through a reservoir; then it asks only those, so the loop is as long
as the most any pixel of the warp chose (a model street: 14.3 steps a warp to 3.0). A lamp not asked takes the drawn
lamp's answer, so the answers stay a bit a lamp and every pass after reads them unchanged, the light let through being
the light that arrives in expectation (the haze's per-lamp bit is fed so too). No reservoir kept between frames or
pixels: every candidate is weighed at every pixel, so the draw is already exactly by weight, and the steadying (3 by 3,
5 by 5 bounds, 10c over time) is the reuse; a kept-reservoir pass would cost 0.2 to 0.4 ms for nothing. Expected about
1.5 to 2.3 ms of the 3.4 (reasoned, not measured: the drawn step is divergent, and the choice's walk costs some 0.1 to 0.2
ms); the OpenGL 0.5 ms and the pictures' 0.25 stay. With the switch off the ray shader is the one shipped, to the
character; with it on it is compiled at run time (dev runs, as LMP20). Not yet run on the card: to measure (the street
at night, west, with and without), run under the validation layer, and for the owner's eye in motion.

### Batch 14's second sitting, 2026-12-03: LMP8 pays; the rest for the owner

Merged into main (`8bed15b`, pushed), switches off by default, measured alternated in one sitting:
- **LMP8, resampled lamps** (`-Daetheris.resampledLamps`; `.exact` 0-3, default 2; `.rays` 1-2, default 1): each pixel
  keeps exact rays for its two strongest lamps and for lamps recently seen through coloured glass, and draws one more by
  weight from the rest, so a warp asks about 3 lamps where it asked 9 to 13 (why LMP4/LMP6 saved nothing: a warp's 32
  pixels walk the list in step). Street at night, west: 79.3 to 93.5 fps (+18%), GPU 12.63 to 10.70 ms, sun and lamp
  rays 3.29 to 1.25 ms; east: 83.5-87.3 to 89.9. Validation: nothing of it (only NGX's own frame-generation images, as
  known, INT-15 part 3). With it on the ray shader is compiled at run time (dev runs only for now). **For the owner's
  eye** (grain and how it settles); the strongest candidate of the day to switch on.
- **The sun's shared steadying, made cheaper** (`dfeda8b`): 0.08 ms off, 0.23 on (0.26-0.33 before the change): 0.15 ms
  over the old pass, still a touch over the batch's 0.1. For the owner's eye in motion.
- **DLSS Ray Reconstruction spike** (`7a1d7c5`; `-Daetheris.dlssRayReconstruction` runs only a self-test; bridge ABI 4,
  DLL rebuilt from the local SDK): the self-test **passed on the owner's RTX 5090** (started in 1.65 s; a noisy pattern
  denoised and brought up over 64 jittered frames, every judged pixel within 20 of 255 against noise of 24).
  `nvngx_dlssd.dll` copied from the local SDK into `run-lead/aetheris/nvidia/` for it (release hash b49435ae...); no
  download is offered for it. The full integration's plan, costs (about +1 to +1.8 ms a frame for the same rays, paying
  only by cutting rays) and its effect on the approved looks: `docs/analysis/2026-12-03-dlss-ray-reconstruction.md`.
- **Opacity micromaps: broken when on**, off by default so harmless: the device was made without VK_KHR_synchronization2,
  which the extension needs (API 1.2), and without the validation layer the device was lost about 3 s in, the tracer
  then switching itself off (which made the switch-on runs look twice as fast). Being debugged.
- One check run died at start-up in NeoForge's own mod loading ("Trying to access unbound value: ResourceKey
  [minecraft:attribute / neoforge:swim_speed]", Aetheris not in the trace); the next run on the same code started: a
  one-off of the loader's.

### Lava on the move and item lights, 2026-12-03: merged, on by default

The owner's brief, done in its own session (branch `claude/lava-fall-item-lights-9a68cf`, merged as `5e81392`; write-up
with the before and after figures and the validation in `docs/analysis/2026-12-03-lava-falls-and-item-lights.md`).
Lava on the move (`lavaFall`): the sides of falls, streams and the spread at their foot hot, bright and moving with the
flow, still lava's top unchanged (a unit test holds its code); lava in traced reflections (`lavaInMirrors`); dropped
items that are light-giving blocks light their surroundings, renderer-side only, nearest first within a budget
(`itemLights`; no game light level, relighting or spawning touched); torches and lanterns golden (`warmTorches`). The
owner, in their own game: "Looks good"; on by default at their word, each `-Daetheris.<name>=false` gives the old
picture. INT-11 (more creatures giving light, off by default) overlaps the item lights: to settle when the owner
looks at batch 13's switches.

### Batch 15: done 2026-12-03; SH15 on by default, its cost to bring down

Before figures: the check on `2f53c3e` (`run/check-results/batch15-before`): street at night 87 to 96 fps, west 85,
noon 96, high noon 155, lake 137, hills 151; engine video memory about 1,600 MB, the card's heap 4,450 to 4,500 MB.
- **RT-A9: measured, not built.** At a real 32 chunks (the dev remote's `view` now sends the options, `f86a37a`: it
  never reached the server before, so earlier "32 chunk" runs stayed at 12) the ray scene holds 27,673 sections against
  4,145 at 12, as the review counted; Vulkan's top-level build is 0.194 ms against 0.106, the frame's rays 0.767 against
  0.675, placing structures on the CPU 0.004 ms. The review's bar was a build near 1 ms: at 0.19 grouping sections could
  save 0.1 to 0.2 ms at 32 chunks and nothing at 12. Left in section 7.
- **Found by that run, for later:** at 32 chunks the frame falls to 78 fps with **12.7 ms of CPU a frame** (3.9 at 12
  chunks); the GPU is 12.9 ms. Long view distances are CPU-bound somewhere outside the tracer: to profile.
- **SH14: not repacked**, as the review concludes ("the layout should stay"): the spare bits went to SH2 and SH7, and
  SH3 is set aside.
- **The check was at 12 chunks, not 16.** Its `view 16` never reached the server until `f86a37a`, so every check
  baseline before it, this batch's first before run and earlier batches' included, loaded 12 chunks of terrain. The
  before run was made again at a real 16 on `f86a37a` (`run/check-results/batch15-before16`): street at night 93.4 fps,
  west 83.1, noon 95.4, high noon 143.0, lake 129.7, hills 144.6; engine video memory 1,775 MB, the card's heap 4,897
  MB. Later batches compare against that.
- **TR11: done.** Part 1 (`5232010`): CPU meshes freed the moment they are uploaded (MeshMemory). Part 2 (`04a6169`,
  the owner chose to do it): a 20-byte vertex and a 16-byte record a quad (normals of corners 0 and 2, tangent, texture
  bounds) in an OpenGL buffer beside each arena block, read by `gl_VertexID / 4`; the vertex's first five words are as
  before, so Vulkan changes only its stride. Measured (`tr11-after` against `batch15-before16`, same order): every place
  within 1% (lake 129.7 to 130.7, street at noon 95.4 to 95.9, the rest level); engine video memory 1,775 to 1,718 MB,
  the card's heap 4,897 to 4,698 MB (-199). Stills within the runs' own spread; the before run's street-at-night still
  had the pause menu open (the focus bug below), so that one comparison is void. One intermittent native crash (exit
  -805306369, no hs_err) in a first check run on `04a6169`, not repeated in three runs since nor under the validation
  layer (no message): to watch in the batch test.
- **Focus in the full screen** (the owner's report: the pause menu comes back each time it is closed, until alt-tab):
  the hand-over hid a focus given back from the game, or told it the focus was lost on a mid-change reading. Fixed
  (`ceb8df0`): the game is told the window's real focus after the hand-over, and corrected (one log line) if it ever
  believes otherwise while the compositor shows the full screen. The owner, after playing in full screen: "it's fixed".
- **SH15:** the owner chose the full change, both stages in this batch, behind switches, off by default. Stage 1
  (`-Daetheris.sceneFloat`): the engine's passes keep finished colour in an RGBA16F target of their own, rounded to 8
  bits with one grain at the end of the engine's passes (no steps in reflections, no banding in haze, deep water and
  bloom; the look otherwise the same). Stage 2 (`-Daetheris.sceneLight`): that target holds light, so reflections and
  bloom keep the real brightness of lamps, lava and the sun; glass and ice then blend in light, which changes the
  approved glass look while it is on (a fallback keeps glass on finished colour). Unquantised colour into DLSS, the
  temporal upscaler and motion blur with them. Design: the fit after bloom, before the game's particles and hand, the
  crossing and frame generation (their looks are defined on finished colour). Built: Stage 1 (`a922046`, `e55f19b`,
  `a151113`), Stage 2 (`c1064aa` unquantised colour into DLSS, the temporal upscaler and motion blur; `c0e3b6c` the
  float scene holds light; `2c68d66` the light above the screen's white; `d9770da` bloom in light, strength 0.75 a
  first choice). The owner, in play with Stage 2 on: "a much more natural bloom and feel, I love it"; on by default
  since (`d709f69`); `-Daetheris.sceneLight=false` gives the picture as before SH15 (unit tests run so). Known: by day
  with the look on, a white the grade did not make (glare, cloud tops, snow) comes back with up to 18 steps less blue.
- **Measuring switches read once: use `-LaunchProps`, not `-Props`.** The check's `-Props` sets a property in the
  running game; SH15's switches are read when the renderer's class loads, so the "switch on" runs `sh15s1-on` and
  `sh15s2-on` had it only partly on, and the 1 to 2% read from them was wrong.
- **The batch test** (`batch15-after2` on `d709f69`, SH15 on by default, against `batch15-before16`; a first run after
  the rebuild, `batch15-after`, read the same): high noon 143.0 to 132.7 fps (-7.2%), hills 144.6 to 133.7 (-7.5%), lake
  129.7 to 120.3 (-7.2%), street at night 93.4 to 88.8 (-4.9%), west 83.1 to 81.1 (-2.4%), noon 95.4 to 91.2 (-4.4%);
  the engine's GPU time at high noon 4.31 to 4.85 ms, of which the sky 0.05 to 0.45 ms (the fit undone at every pixel
  of a full-screen pass: several evaluations of the grade), the lighting pass +0.10, clouds +0.07, haze +0.09, the
  history copy 0.09; the card's heap 4,897 to 5,288 MB (+391; TR11's -199 inside it). TR11 alone was level (above).
  So SH15 Stage 2 costs about 0.5 ms at 4K and 400 MB: to bring down (the sky first) against the 4K 200 fps budget.
  Also seen in these runs: the first check after a rebuild reads about 5% slow (shader caches); run twice.
- **SH15's cost, being brought down** (the owner: sky first). Found by experiment at 4K, high noon: of the float sky's
  0.4 ms, about 0.2 was the fit undone and the light above white, and about 0.18 writing the float scene beside the frame
  (the sky with the fit arithmetic skipped: 0.23 ms). Part 1 (`0ecee58`): the look's grade undone by a table filled once
  a frame (terrain.LookTable, unit 20; `-Daetheris.lookTable=false` for the sums): about 0.1 ms over the frame, the sky
  0.46 to 0.43. Part 2 (`944e413`): no light above white looked for below the curve's white, where the round trip's
  rounding sent half the pixels down the dear path for nothing: the sky 0.35-0.37 to 0.28-0.29 ms, the frame 0.1 to 0.2
  ms, high noon about 2%. Stills unchanged within the runs' spread. Left: the second output's 0.18 ms (a plain 4K write
  of eight bytes a pixel should be about 0.05).
- **The merged CPU work (PR #1, 32 chunks to 177 fps) checked at 16 chunks:** the GPU read about 5% slower in four runs
  after the merge, but evenly across every pass including ones it does not touch (far terrain, the world border's
  drawing, Vulkan's rays): the card running slower late in a day of 4K runs, not the change; the engine's CPU 0.28 ms
  lower. Comparisons across a merge want runs of both close together.
- **SH15's real cost, measured properly** (on `5e33b0b`: SH15 off with `-LaunchProps aetheris.sceneLight=false` and on,
  alternated in one sitting after a warm-up run, two runs each): high noon 149.6 to 141.7 fps (6.72 to 7.08 ms, -5.3%),
  lake 132.8 to 124.5 (7.55 to 8.06 ms, -6.3%), street at night 89.7 and 89.8 (level); the card's heap +175 MB. The
  earlier -7% and +391 MB compared runs hours apart: **today's runs drifted 5 to 6% between sittings** (high noon 133.5
  in one sitting, 142.3 on the same code two hours later), as much as the effects measured, so only alternated runs in
  one sitting are to be believed; per-pass timings within a run hold. A clear of the float scene before the sky did not
  cut the second output's cost (tried, taken out). Next: the lake's extra half millisecond (water in light, its
  reflections), and the sky's second output.
- **SH15's cost, closed for now.** Per pass, SH15 off against on in the same sitting (`ab-off1/2`, `ab-on1/2`): the
  sky's "extra" was largely work moved into its timer, not added (with SH15 on the frame's clear drops 0.24 to 0.01 ms at
  the lake and far terrain 0.87 to 0.58 at high noon, the sky taking the difference); counted together the sky adds 0.04
  to 0.08 ms. The 0.4 ms is spread thinly: haze overlay +0.06 to 0.11, lighting pass +0.07 to 0.08, clouds +0.055,
  relight +0.05 to 0.06, the reflection history's copy +0.05, blended +0.03. No single target left; batch 14 rewrites
  the lighting passes, and the rest is for then.
- **Decided by the owner, 2026-12-03:** not now: the settings screen (O7, and with it FR4 and FAR16's part 2) and the
  Nether's and End's art direction (O4, O6). The intermittent native crash after TR11 counts as fixed (not seen since).
- **For the owner, from the dedicated-server check:** with `generationRadius` 0 a server still makes real chunks round
  players, through their far-tile requests (`generation` true, `generationLevel` 2, `generationPermissionLevel` 0, and
  the client asks by default): 16 minutes at spawn wrote 64 region files out to about 2,000 blocks. FS9 made only the
  walk round players opt-in. Turning the rest off (generation off by default, or level 3 to ask) trades the far view of
  land nobody has visited for save files that do not grow: the owner's call. Also seen: pale flat oblongs on the sea round
  20000, 0 in far terrain (`run-join/screenshots/join-generated-area-2.png`), not looked into.
- **Decided by the owner, 2026-12-03:** servers keep generating real chunks round players for their far tiles, as now
  (settled, no change). Full DLSS Ray Reconstruction: later, not for the first release. The pale oblongs on the sea are
  where far terrain stops at the end of the render distance: under water and over the sea it should fade into fog
  there (to do). H1: a copy of the test world is kept off this disk (trimmed; taken out of the repository and its history on 2026-12-04, when the repository went public).

**Open items, sorted 2026-12-03:** every box still unticked once the batch records were read against each one;
the rest are ticked above as done or settled from those records.
- Section 2, next in order:
  - item 1: the table of each traced feature switched off and on, three alternations (the whole-frame part is taken).
    Taken 2026-12-03, under item 1
  - item 3: open while RT-A3 and LMP14 are
  - RT-A3: set aside in batch 1; needs a whole-scene change signal, to be taken up with refitting
  - LMP14: the lighting pass's half (SH9's record decoded on the CPU; widens the frame's uniform block)
- Section 3, the review's neutral findings:
  - TR4: the three uploads of the same list and the "level fluid tops only" mark
  - SH6: the rest of the whole-frame numbers worked out at every pixel
  - SH9: the lamp record decoded once (with LMP14)
  - FAR17: the far shadow map's bias by polygon offset
  - INT-5: the near-entity time budget (a picture change)
  - VK7: part (c), DLSS started on a worker (time the start first)
  - SH3: a linear distance in the G-buffer, not done (medium risk, effect unproven)
- Section 5, changes to the picture:
  - LMP20: fast-spinning parts cast a blurred, part shadow (with item 10)
  - item 10: one denoising framework, DLSS Ray Reconstruction as an option (batch 14)
  - item 11: resampled lamp selection (ReSTIR DI) as a setting (batch 14)
  - LMP8: a few lamps a pixel chosen by weight, with resampling (item 11)
  - item 12: spatiotemporal reuse for bounce (batch 14)
  - RT-A11: bounce's 75-texel gather (item 12)
- Section 6, larger structural work:
  - item 16: opacity micromaps, done 2026-12-05 (on by default where the card builds them), LMP7 and RT-A6 with it
  - LMP7: set aside in batch 9; a forest reading first, then a micromap per texture mapping if it pays. The reading,
    2026-12-03 (under item 16): it pays, up to 1.2 ms of the frame's rays in a dense forest
  - RT-A6: the same as LMP7
- Section 7, low value now: all eight settled 2026-12-03 (the reasons and figures under each)
- Section 8, technical debt:
  - H1: where the test world `run/saves/RT Test` is kept (the owner's decision)
- Section 10, research (looked at again 2026-12-03: R-1.2, R-9.2 and R-10.3 ticked there):
  - R-9.1: Veil's shader rewriting order, a question for lane B only, which nothing on this list builds
- Section 11, later by the owner's decision (brought up to date 2026-12-05):
  - O4, O6, O7 and FR4: done (O4 and O6 built and approved 2026-12-04; O7 and FR4 merged into main in `6ee768d`)
  - O8: what O7 left open (the slider's positions from the cost table and FAR16's part 2; the target frame rate built
    2026-12-05 on `claude/ray-reconstruction-micromaps`)
- After the first release, by the owner's decision: opacity micromaps (item 16) and full DLSS Ray Reconstruction

### Dedicated server, 2026-12-03: checked

`runServer -PdevGameDir=run-server` with one dev client joining it (`runClientWorld -PdevJoin=localhost:25565
-PdevGameDir=run-join -PdevRemote`); commands from the server's console by RCON, and from the player by the dev remote.
1. Start: failed at first, `Module org.lwjgl not found, required by org.lwjgl.vulkan` (the dev server has no LWJGL and
   the binding is on every run's class path). Fixed (`6f3c955`: the dev server run alone gets LWJGL's classes); then
   "Far terrain on (reach 8192 blocks, 500 KiB/s a player, underground not sent)", up in 3.7 s.
2. Joining and serving: the client "Far terrain from the server: reach 8192 blocks, 500 KiB/s, generation on"; the
   server at its stop "70723 tiles and 54058 KiB sent in 4829 messages, ... 15038 refused, 0 dropped as flood"; the
   client 70,372 tiles received, all recoloured, none bad. Far terrain in its proper colours (forest, sand, snowy peaks,
   sea) in `run-join/screenshots/join-horizon.png`. Seen too, for the owner: pale flat oblongs on the sea round
   20000, 0 (no frozen ocean there; none under the player looking down), `join-generated-area-2.png`.
3. Generation: `generate minecraft:overworld 20000 0 64` "12853 to look at", status 3245, 9601, then "Far terrain
   generation done: ... 12853 of 12853 chunks looked at" in 41 s, the region files made; `generate stop` on a radius
   of 128 "Gave up 1 far terrain generation request(s)", status then "Nothing is being generated"; 600 refused (most
   512). **Left open: with `generationRadius` 0 chunks are still generated round the player**, by players' tile
   requests (`generation` true, `generationLevel` 2, `generationPermissionLevel` 0, and the client asks by default):
   standing at spawn for 16 minutes made real chunks in 64 region files out to about 2,000 blocks, and the server
   counted 142,100 chunks asked for. FS9 closed only the walk round players; a default for the owner to decide.
4. Live config: `maxDistance` 8192 to 2048 and `bytesPerSecond` 512000 to 256000 saved while running: "the server's
   settings were reloaded (reach 2048 blocks, 250 KiB/s a player)" at once, and back again the same. The client takes
   the new welcome without a log line; its subscriptions fell from 9708 to 5584.
5. Permission: a non-operator's `/aetheris far generate ...` and `... status` answered "Incorrect argument for
   command"; after `op Dev` both ran from the player; after `deop` refused again.
6. Prune and re-ask: teleported to 20000, 0 and back; the subscriptions dropped and came back, with new requests and
   tiles each way (1152 to 1279 requests and 2,900 tiles on coming back). Stored tiles: `remove` of an area near the
   player, count 4818 to 772, then 5195 again within 40 s, and the client received 1,400 tiles more.
7. Compaction: removing 20838 tiles round 20000, 0 with the player away, the files there shrank (r.0.37.0 5.6 MB to
   192 kB) within 15 s; no `.compacting` file seen polling five times a second for a minute, and none after the stop.

Also: the server's config is `<server>/config/aetheris-server.toml`, not the world's `serverconfig` as the docs said
(corrected, `e94feac`). For the check: `-PdevGameDir` for the server run (`a433a2e`), `-PdevJoin` (`6b51493`), the dev
remote's `cmd` joined to a server and `far` (`5d5e19d`), the run folders ignored (`5a10cae`).

### Batch 13: merged and measured 2026-12-03

**Reviewed by the owner, 2026-12-03:** "The game currently looks great": batch 13's look switches (SH19, SH2, FR2,
FR3, FG2, FAR16, SH12, INT-11) marked reviewed with the game as it is, so they stay off by default; likewise FAR11 and
INT-15 part 3 (batches 4 and 5) stay as built, and LMP15 (batch 11) stays off. Nothing owed on them.


Measured on `9049432` (the check's new hills-at-dusk place): the five default-on items switched back against the
defaults, frames a second: lake 138.1 to 137.3, hills 151.0 to 150.3, hills at dusk 142.3 to 143.4, street at night
91.8 to 93.1, all within their spread; the street at noon's before run was taken from the wrong place (the teleport
did not land: nearby chunks unloaded), void; after, 95.9 (batch 12's 90.0). SH10 makes the clouds pass 0.05 to 0.08 ms
faster. SH11 on: the sky pass 0.22 to 0.33 ms at noon, 0.11 to 0.09 at dusk, 0.87 to 0.88 at night, frames a second the
same: no gain, left off. Validation (hills at dusk, toggles): **no finding**.


Two agents, sky and shading, and far terrain; merged with two conflicts (the lighting pass's defines, the relight's
bindings), both kept. On by default: the cloud shadows' softer edges (the owner's request, `softCloudShadows`), SH10's
cloud pattern from a texture (`cloudPattern`, the same picture), FAR10's far shadow map freed while rays answer
(`farShadowRelease`, 128 MB), FG1's recapture after a resource reload (`farRecaptureOnReload`), far water's opacity from
the texture (`farWaterFromTexture`). Off for measuring or for the owner to see: SH11 the sky shaded only where seen
(`skyWhereSeen`), SH12 the light round a creature from an average (`lightAround`), SH2 ambient on outlines
(`outlineAmbient`), SH19 far haze from the sky's colour (`hazeFromSky`), INT-11 more creatures giving light
(`moreCreatureLights`), FR2 far mountains' shadows near by (`farShadowsNear`), FR3 far shadows on water and creatures
(`farShadowsWaterEntities`), FG2 tint blending (`farTintBlend`), FG3 beds' and chests' colours (`farEntityBlockColours`),
FAR16's levels by height (`farLevelsByHeight`). Not done: SH3 (a linear distance in the G-buffer: medium risk, effect
unproven); FAR16's part 2 (coarser patches for rays, with O7); FG1 for stored tiles not loaded; FG3 for other mods.
All `-Daetheris.<name>`.

### Batch 12: six merged and measured 2026-12-02; the owner looked ("everything else looked amazing")

Measured (with the glass fix below, `50ca994`, `4ee056c`): all default-on switches back against the defaults, frames a
second and Vulkan's frame rays: street at noon 89.2 to 90.0 (rays 2.88 to 2.65 ms), lake 132.8 to 132.8 (1.31 to
1.20), hills 145.5 to 146.1 (1.17 to 1.10), street at night 87.8 to 87.6 (2.77 to 2.63); the lighting pass 0.01 to
0.07 ms more (the grain). RT-A5 saves 0.06 to 0.23 ms of rays; the batch costs nothing. Stills within the usual run to
run differences. SH17 on (`airByDepth`): no measurable cost (94.4 and 152.4 against 90.0 and 146.1, a run apart).
Validation: the first run found 16 errors, all invalid SPIR-V from LMP6's shared arrays (batch 11, which had no
validation run), fixed (`df9fa05`, spirv-val passes on all ten shaders); run again on `df9fa05`: **no finding**.

The owner's report while looking: rectangles of the wrong scene in stained glass, since their maps made glass smooth.
Fixed: traced reflections for glass (`50ca994`, `-Daetheris.glassMirrors=false`), the blended pass's screen search
tightened (`4ee056c`, `-Daetheris.tightReflections=false`). Plain glass is a solid block and was never affected.

The owner's decisions: SH17 on by default; SH18 on by default (they will report anything strange under DLSS); SH21 not
wanted (the temporal upscaler stays a choice). VK9 merged (`9b6a6c1`, the bridge rebuilt by the build), validated
with DLSS and VK9 on (no finding), looked at by the owner and approved: on by default (`-Daetheris.dlssBiasMask=false`
gives DLSS no mask). Batch 12 done.
The glass fix looked at by the owner on their glass ceiling: "it's perfect".


| Item | State | Switch (default) | Commit |
|---|---|---|---|
| RT-A12 | Done: the sun's disc sampled in a sequence over frames, not white noise; same rays | `-Daetheris.sunDiscSequence=false` (on) | `e95d721` |
| RT-A5 | Done: the edge ray left out where last frame's steadied sun, reprojected, was settled over a 4×4; the same still picture but the outermost fringe of a wide soft edge up to 0.5% brighter; a moving shadow's soft edge found 1 to 2 frames late | `-Daetheris.settledSunRays=false` (on) | `728cf1b` |
| SH16 | Done: the sky's still grain (half a step) added where lit terrain, water, glass, the light in the air and bloom are written to eight bits | `-Daetheris.screenGrain=false` (on) | `eccce49` |
| SH17 | Done: the half-size light in the air laid over by depth; 9 reads a pixel in place of 1 | `-Daetheris.airByDepth=true` (off) | `86663e5` |
| SH18 | Done: the still grains move with the jitter's phase under DLSS or the temporal upscaler; risk of DLSS flicker on far terrain's dissolve | `-Daetheris.movingGrains=true` (off) | `7afca6c` |
| SH20 | Done: a solid block's roughness widened where its normal map turns within a pixel; no change without a normal-mapped pack | `-Daetheris.normalRoughness=false` (on) | `fc33ec6` |
| VK9 | Built on the agent's branch, **not merged**: it changes the native DLSS bridge (version 2 to 3, rebuilt with the build); waiting for the owner. Off by default (`-Daetheris.dlssBiasMask=true`) | | |
| SH21 | Not done: making the temporal upscaler the default anti-aliasing adds motion vectors and a temporal pass; one line (`temporalUpscaler`) if the owner wants it | | |

All costs are the agent's estimates. To measure: by day (street at noon, lake, hills) the defaults against all four
default-on switches back (RT-A5's Vulkan frame rays the main figure), the street at night, SH17 on for its cost; stills
standing still within 2 of 255.

### Batch 11: measured 2026-12-02; LMP12 and LMP9 kept, the rest off or out

The owner saw the frame rate drop with the batch's defaults. Measured in the street at night (from the east end;
frames a second; GPU ms): the old behaviour (all six switched back) 82.0, lighting pass 1.48, light shafts 0.64, Vulkan's
frame rays 3.90; the batch's defaults 75.4 (-8%), 2.30, 0.83, 4.02; with Faint in Turn 79.9, 2.11, 0.83, 3.79; then
with Faint in Turn and one switched off: LMP15 off 79.2, lighting **1.47**; SH13 off 75.3, shafts **0.63**; LMP4 off
74.4. Vulkan's frame rays vary by about 0.4 ms between runs, so frames a second jump; the stages are steadier. Found:
LMP15 costs the lighting pass 0.25 to 0.65 ms; SH13 makes the shafts 0.2 ms slower on the card and 0.1 ms on the CPU;
LMP4, LMP6 and LMP12 save no measurable ray time (3.8 to 4.2 ms against 3.9), not the 1 to 1.8 ms estimated. The
owner's decision: SH13 reverted (`bda0089`); LMP4 off by default (`9598589`; its revert conflicts with LMP12 and LMP9,
built on it); LMP15 off by default until the owner has seen its light (`d0dfa9b`); LMP6 stays off (Faint Lamp Rays at
All, its default); LMP12 (the same picture) and LMP9 (12.6 MB less video memory) kept.
Confirmed on `4f2f624`: the new defaults against the old behaviour, 90.5 against 89.6 and 82.0 against 82.0 frames a
second, lighting pass 1.48 (1.48), shafts 0.63 (0.64), frame rays 3.90 (3.90); stills within 0.4 to 0.7 of 255.
LMP15: the owner's decision of 2026-12-02, left off for now, unseen.


| Item | State | Switch back | Commit |
|---|---|---|---|
| LMP6 | Done: Faint Lamp Rays' second value, now "Faint in Turn": a faint lamp (under a fiftieth of a rough surface's unshadowed lamp light) asked at one pixel of each 2×2 a frame, turning over four frames; the other three copy that ray's answer where it asked and is on the same surface, else ask themselves, so every pixel has a real answer every frame and the steadying (LMP18) is untouched. The old walk only under `aetheris.lampWalk` | the setting at 1 (All, the default) | `fed4900` |
| LMP4 | Done: lamps the pixel's grid cell does not list (read only by the light in the air) asked the same way; cells' lists sent as masks | `-Daetheris.unlistedLampsInTurn=false` | `e2f6024` |
| LMP12 | Done: a kept lamp's picture read before its ray is formed beyond 1.18 blocks; no ray formed where it says stopped; the same answers to the bit. Hashes not merged (would change the grain) | `-Daetheris.lampPictureFirst=false` | `a5ff996` |
| LMP9 | Done: picture shares in 8 bits, 12.6 MB saved | `-Daetheris.lampPictures16=true` | `ac55980` |
| SH13 | Done: (a) the light in the air goes through only the lamps a 32×32 tile can see (exact); (b) the drift noise read at five anchors along the near 32 blocks (a slight change) | `-Daetheris.airLampTiles=false`, `-Daetheris.hazeDriftAnchors=false` | `ca61ae4` |
| LMP15 | Done: lamps past a full cell's eight lit by the far rule (no rays) in place of no light; adds light in crowded places | `-Daetheris.crowdedLampsFarRule=false` | `0f4cbd4` |

The switches are read at the start (the check's new `-LaunchProps`). Its test: stills of the street at night against
exact rays (all switches back, Faint Lamp Rays All), timings; one run under the validation layer; then the owner
watches the street at night in motion with Faint in Turn on: faint lamps' shadow edges (blocky 2×2s, flicker), grain
in the lamps' glow in the air, seams along the 4-block cells, the added light where cells are crowded (LMP15), no
lamp's pool vanishing. LMP6 is off by default (Faint Lamp Rays at All) until the owner has seen it.

### Batch 10: passed 2026-12-02

The test (all five runs on `6ca4b45`; the check script's new `-Sets` for Traced Far Terrain off): average frames a
second, the old order (`-Props aetheris.raysWaitLate=false`) to the new, and what OpenGL is held for the frame rays.

| Place | Frames a second | OpenGL held for the frame rays, ms GPU |
|---|---|---|
| street at night | 88.4 to 90.8 (+2.8%) | 3.465 to 3.246 |
| street at noon | 91.5 to 93.7 (+2.4%) | 3.493 to 3.276 |
| hills | 147.1 to 150.3 (+2.1%) | 1.901 to 1.791 |
| street at noon, far terrain drawn | 93.0 to 93.4 (+0.4%, within the spread) | 3.208 to 3.135 |
| hills, far terrain drawn | 151.1 to 153.0 (+1.3%) | 1.786 to 1.659 |

More than the agent's estimate: the wait taken after a flush of its own is held for less, even with little moved into
the window. Stills: the streets within 0.58 to 1.31 of 255; the hills differ along every edge by 3.3 to 4.3 of 255
(10 to 13% of pixels), as any two runs there do (batch 9's run without the far top level against batch 10's old order,
none of batch 10 in either, 13.4%). Under Khronos's validation layer (the street, the hills and the toggles place,
Traced Far Terrain off): **no finding**. No error of Aetheris's in any run's log. Not covered: a light carried and
moving (the check cannot move the camera), where the lamps' pictures redraw in the window every frame.

| Change | State | Commit |
|---|---|---|
| 1. OpenGL waits for the rays later | Done: the hand-over split in two (the signal and submission, then a flush and OpenGL's wait just before the first pass that reads the rays); the lamps' shadow pictures and the sun's drawn maps now drawn while Vulkan traces. Left out: far terrain's shadow map (drawn with the solid pass's numbers; not drawn while far terrain is traced), the see-through depth draw (moving structures' placements may change in the entity pass), sorting and gathering (CPU only), clouds (need the blended depth). `-Daetheris.raysWaitLate=false` | `96dc293` |
| 2. Late rays folded into the frame rays' hand-over | Not done: their starts come from the game's depth after entities, block entities and other mods have drawn, after the frame rays; their answers are read at once by the foreign relight and the blended pass, before DLSS; a queue slot of their own still needs a hand-over | |
| 3. Two top levels, a precise barrier | Not done: the start-of-frame barrier never waits (each submission waits on OpenGL's signal, given only after OpenGL waited for the previous submission), and it also guards the bottom levels' scratch, the refitted shapes, compaction, LampKeeping's buffers and the late groups. It would pay only with the builds in a submission of their own ahead of the G-buffer, which needs one more hand-over | |

Expected gain is small in a still street (only frames that redraw a lamp's picture or draw sun maps have anything in the
window): perhaps 0.1 to 0.3 ms with a light carried and moving. Its test: the street at night against
`-Props aetheris.raysWaitLate=false`, with a light carried and moving and with Traced Far Terrain off (so drawn sun maps
fall in the window); one run under the validation layer; lamps' shadow edges and the light in the air near lamps
should not change.

### Batch 9: passed 2026-12-02

The test (the owner's go, 2026-12-02; all six runs on `b3a6b9b`, the switches set by the check script's new `-Props`,
which remakes the tracer after setting them): street at night, lake, hills, average frames a second.

| Run | Street | Lake | Hills | Vulkan's rays on the street, ms (top level; entities' and parts' structures) |
|---|---|---|---|---|
| after (all on) | 89.3 | 134.5 | 148.1 | 2.95 (0.106; 0.028) |
| before (all three off) | 87.2 (-2.4%) | 128.4 (-4.6%) | 140.5 (-5.2%) | 3.22 (0.199; 0.104) |
| far top level off | 89.9 (+0.6%) | 133.1 (-1.1%) | 145.6 (-1.7%) | |
| top level refit off | 88.0 (-1.4%) | 130.2 (-3.2%) | 144.5 (-2.5%) | 3.07 (0.159) |
| shapes refit off | 87.6 (-1.9%) | 130.0 (-3.3%) | 143.3 (-3.2%) | 3.12 (; 0.107) |

The frame rays are faster with the refits, not slower (2.66 ms against 2.76 on the street): ALLOW_UPDATE costs
tracing nothing measurable, so RT-A2 stays. RT-A4 gains most where far terrain fills the view (hills, lake) and nothing
measurable on the street. Stills: the street within 0.36 to 0.79 of 255 in every pair; the lake and hills differ along
every edge by 2.3 to 4.1 of 255 (6 to 11% of pixels) between any two runs, those with the same switches as much as any,
which is where the jitter falls when the still is taken in daylight: batch 8 (a rearrangement that draws the same)
showed 7.6 and 7.7% there. Under Khronos's validation layer (the street and the toggles place): **no finding**.

| Item | State | Commit |
|---|---|---|
| RT-A4 | Done: far patches in a top level of their own (up to 16,384 instances, built each frame beside the main one, binding 12 `farWorld`, read by the three far queries only); the table and instance numbers as before. `-Daetheris.farTopLevel=false` puts them back | `008a68c` |
| RT-A2 | Done: the main top level refitted in place while no slot changed what it holds (`Refits`; built in full every 60th frame, on any change, built with ALLOW_UPDATE), and the entities', block entities' and Flywheel parts' structures refitted while their quad count holds. `-Daetheris.tlasRefit=false`, `-Daetheris.shapesRefit=false` | `078364e`, `1d9824d` |
| LMP7, RT-A6 | **Set aside.** Done as briefed (a micromap per sprite) it changes what rays hit: the shader passes light sources' own quads for the sun, a lamp's own cut-out fitting for its rays, holed glass as glass (tint, bent light) and lava by a rule; a micromap saying "solid" or "clear" would overrule each. Done right it needs a micromap per distinct texture mapping of a triangle, the "unknown" index for every such case, indices from the mesher (the tracer never sees holed quads on the CPU), conservative classing of micro-triangles, and a rebuild on every atlas change. The gain is unproven (0.2 ms bound for lamps); take a forest reading first. The owner was told 2026-12-02 | |

Its test, when the owner says go: the street, the lake and the hills, before (`-Daetheris.farTopLevel=false
-Daetheris.tlasRefit=false -Daetheris.shapesRefit=false`) against after, plus one run with each switched off; the
frame rays line decides RT-A2 (ALLOW_UPDATE may slow tracing more than refitting saves); stills identical; one run
under the validation layer (the in-place updates and the second top level's build and barrier are new).

### Batch 8: passed 2026-12-02

Three agents in worktrees, by the files each owns; merged with one conflict (a comment beside a constant one of them
had moved). Sizes, before to after (lines): TerrainRenderer 3,669 to 1,994 (with GbufferTargets 164, FrameUniforms 89,
SunShadowMaps 304, ChosenLights 568, FrameRays 731, PostChain 311, PassBindings 34, RendererSettings 129);
FarTerrainRenderer 1,871 to 1,471 (FarRays 244, FarShadowMap 294); TracedSun 2,887 to 1,130 (RayScene 2,036);
LampKeeping 1,594 to 857 (LampBook 546, LampArithmetic 246); VulkanDevice 2,822 to 2,138 (VulkanPresentation 161,
VulkanChecks 131, 18 resource classes 551 in all); AetherisClient 1,356 to 821 (Upscaling, VeilCalls, HandRelight,
GameFog, TerrainChanges, KeyPresses).

| Item | State |
|---|---|
| TD12 | Done for all six classes, along the seams the review named |
| INT-14 | Done: one `RendererSettings` record a frame in place of 26 setters, applied only when it changes; `SettingsReachTest` holds every config value to the record. The settings screen and the frame's order in static fields are not in it |
| SH22 | Done for water, the depth-pyramid test, lamps' shadow pictures and lamps' marks, each one shared include; every changed OpenGL program compared before and after as the same computation. Left: far water's opacity is still the constant 0.7 where the texture's alpha is 0.706 (a picture change, for batch 13); the Fresnel line's two copies round differently |
| TD13 | Done: timing tests run only when asked to measure, sleeps replaced by waiting for the state, one shaderc helper, every stage file compiled by some test (`EveryShaderCompilesTest`) |
| TD14 | Done: other mods' packages forbidden outside the integration layer, comments ignored, the server jar read class by class |
| TD21 | Done: the docs index and the architecture documents say what was built and what differs; superseded documents marked |
| TR13 | In part: the uniform block's offsets named in one place (`FrameUniforms`, held to the GLSL block by `FrameUniformsTest`); texture-unit numbers not named; the rays' flags behind accessors, the motion vectors' still in the renderer |
| TD16 | In part: core and diag, diag and terrain, core and terrain untangled; `PackageLayersTest` holds every package to a layer with its known exceptions listed. Left: the ray tracer, DLSS and presenting still in `gfx.vk`, and terrain and far.render still depend on each other (done 2026-12-03: section 8) |
| TD18 | In part: the sky's per-frame statics one record, SignTexts' state one object made anew with its renderer. The captures and the exposure meter keep their own working resets |

The test. Before `0592670` (batch 5's end), after `23de76a`. The five bench scenes at 2560x1440: avg fps -1.2% to -0.1%
but stress -4.4% (its own runs spread 4 to 8%), GPU within 0% to +4%. At native 4K in the street, the lake and the
hills: -1.3% to -0.3%, the same engine video memory to the MB (1,675 to 1,776 MB by its own count) and the driver's
heaps within 10 MB. Stills: 0.39 to 0.91 of 255 allowing the jitter's pixel; the street's patches the torch's flame and
the block's animated fire. Under Khronos's validation layer with the toggles: no finding. The log's 16 errors are other
mods' mixins and a missing subtitle, the same 16 as before.

### Batch 7: passed 2026-12-02

| Item | State | Commit |
|---|---|---|
| TD11, LMP17 | Done: the ray shader and the lamps' shaders in `assets/aetheris/shaders/vk/`, filled by name from Java; their SPIR-V byte-identical to before | `a06a5a6` |
| VK12, B1 | Done: the build compiles the Vulkan shaders to SPIR-V (`compileSpirv`, the `src/spirv` source set, shaderc fetched for the build machine) and ships them; `ShippedSpirv` loads them by the hash of their text; shaderc is not in the jar | `1fc942f` |
| VK12 | Done: the first frame's pipelines built when the tracer starts; the pipeline cache saved after the first traced frame and on close | `fa3ebf4` |
| TD9 | Done: the dev tools left out of both jars (`gradle/dev-only.txt`), the frame reaching them through `DevHooks` | `6cf5392` |
| TD7 | Done: `LICENSE`, MIT, in both jars | `ddf1e1c` |
| TD8 | Done: the DLSS SDK's path out of the project (now `dlssSdk` in `~/.gradle/gradle.properties`); a jar's manifest says whether the DLSS bridge is in it; `-Prelease` stops a build without it | `8c34507` |
| TD6, R-V.6 | The build half done: `ClientJarTest` inspects the jar the build made. The other half is the owner's test below | `93bc60e` |
| TD15 | Done: the version assumptions written down (`docs/architecture/05-compatibility-layer.md`, section 9) and checked; the build fails if the game's LWJGL differs from the bundled Vulkan binding | `876e82a` |
| TD17 | Done for the words: comments and documents say a shader edit needs a restart; making reload recompile is left | `35f0a51` |

`./gradlew build -Prelease` passes and makes `build/libs/aetheris-1.21.1-0.1.0-client.jar` (7.8 MB) with
`Aetheris-DLSS-Bridge: included`. In the dev game the stills match batch 4's, no shader is missing, and the toggles run
under the validation layer shows only INT-15's 30 findings. **The test that ticks it, the owner's:** that jar alone in a
normal NeoForge 1.21.1 profile; traced shadows, DLSS and frame generation on; `latest.log` without "Traced shadows
could not start" or "has no SPIR-V built with the mod". **Passed 2026-12-02:** the jar rebuilt from `44e01bc`, alone in a new
NeoForge 1.21.1 instance of the owner's Modrinth App, with traced shadows, DLSS and frame generation on: "works
perfectly, no notes" (the owner). Ray tracing and DLSS work outside the dev game: B1 and R-V.6 are closed.

**Not in a batch:**
- **Section 7 (low value now):** each is taken up with whichever batch touches the same code.
- **Research** (R-9.1; R-1.2, R-9.2 and R-10.3 closed 2026-12-03): closes when its subject is built or tried. R-10.3's
  levitite look, built behind `-Daetheris.levititeLook` (off), is for the owner to see in the next picture batch.
- **H1:** the owner's decision.
- **Section 11:** O4, O6, O7 and FR4 done. Left: O8, whose quality slider positions are chosen from the costs
  measured in batches 1 and 11 to 14.

**The order:** 1, 2, 3, 4, 7, 8, 9, 10, then the picture batches 11 to 15 with the owner, then section 11. Batches 5 and
6 need no game test and are done between the others, whenever a test session is running.

## How it is ordered

The numbers 1 to 19 below are this list's own. Inside the text carried over from the roadmap, "item N" still means
the roadmap's item N, which is shown in brackets after each title (its item 0, the baseline, is item 1 here).

1. **Done**: ticked, kept for what each measured.
2. **Next, in order**: picture-neutral work first, by gain at the worst case and by what it unblocks. The baseline
   comes first, because every later figure is read against it.
3. **The rest of the review's neutral findings**, by the phase the tracker gave them.
4. **Correctness findings left**: low risk; most have an unproven effect and want a reproduction first.
5. **Changes to the picture**: built as settings for the quality slider (O7), never a default until the owner has
   passed them on stills and in motion.
6. **Larger structural work** worth doing when the baseline justifies it.
7. **Low value now**.
8. **Technical debt**.
9. **Before a public release or the server**: not needed for the engine to work (old open items).
10. **Good to have**: far-terrain refinements and research left open (old open items).
11. **Later, by the owner's decision**: the new settings screen, the Nether and the End (all done), and O8, what the
    settings screen left open.

**The basis is the owner's worst case** (the owner, 2026-11-30): native 3840x2160, no DLSS, no frame generation,
every feature at its highest, in a heavy scene: the street of lights at night (63 traced lamps, gold floor, water and
stained glass). The 200 fps target is a 5 ms frame. Figures measured on the RTX 5090:

| Where | What | ms |
|---|---|---|
| Street, native | The frame's rays (Vulkan GPU) | **8.4–8.8** (aim 4.5) |
| Street, native | The same, with no lamp queries sent | 4.3–4.4 |
| Street, native | The same, with no lamps at all | 2.7 |
| Street, native | Lamp queries (about 77 million a frame) | 2.0–2.3 |
| Street, native | Per-lamp ray set-up / reading lamps' pictures / walking the lists | 0.8 / 0.7 / 0.4 |
| Street, DLSS quality | The frame's rays | 3.95 |
| Lake, native | Sun rays and the tracer's base / bounce / far terrain in rays / lamps / mirrors | 2.3 / 1.4 / 1.0 / 0.4 / 0.3 |
| Street, native | OpenGL held for Vulkan / Vulkan's own work | 14.4 / 13.8 (RT26) |

**Neutral** items keep the picture the same to within noise. **Changes** items alter grain, settling or edges and are
settings. Estimates are per scene and must not be added together. Effort: S (a day or less), M (a few days), L (a week
or two), XL (more).

**Measuring.** The street of lights at night, west end, native 3840x2160, every feature on, with the whole-frame
ledger (`report <name>` through the dev remote); the lake at DLSS quality as the everyday case. Alternate a change on
and off at least three times in one session (figures are not to be compared across sessions), wait 8 seconds after
each change, and read pacing items by 1% low and the worst frame over a scripted flight (`flight` scene), not the
median. Run anything touching Vulkan once under the validation layer (`-PvkValidation`). Items that change the picture
are compared on stills against the exact path and then given to the owner to watch in motion.

---

## 1. Done

- [x] **VK1** With DLSS on, one Vulkan command buffer is allocated every frame and never freed (Correctness; risk Low, difficulty Low)
  Checked: Yes: with DLSS on for four minutes RAM grew 4.4 GB and video memory 1.45 GB before, nothing after
  Frame time: None outside noise (stress -3.3%, spread 3-7%; DLSS soak 219 fps before and after). Five-scene FPS baselines taken before `waitfarsettled` may be slightly low on typical/longdraw; cheap to redo, not re-run here
- [x] **TR1** A mesh begun before a section was emptied can land after it, and stays (Correctness; risk Low, difficulty Low)
  Checked: Yes: stale mesh test
  Frame time: Bench typical/longdraw/stress 500f, flat vs prior runs (TR1 is rare-path correctness)
- [x] **FAR1** The client stores any tile a server sends, asked for or not (Correctness; risk Low, difficulty Low)
  Checked: Yes: unsolicited/stamp tests in FarClientLinkTest
  Frame time: Network-only: five-scene 500f flat vs b14-after (typical 206 vs 211, longdraw 253 vs 245)
- [x] **INT-2** The three 60,000-quad limits fail silently, in an order that is not nearest first, and past the entities' limit every left-out entity is drawn again every frame with no shadow of either kind (Correctness; risk Low, difficulty Medium)
  Checked: Yes: EntityCaptureTest, full suite
  Frame time: Stress 500f +142% avg FPS (14.95→36.35); typical +3%; five-scene flat else vs far1-after
- [x] **SH1** Far terrain's grain, water's wind, the haze and lava re-roll when the camera crosses a 1024-block line (Correctness; risk Low, difficulty Low-Med)
  Checked: Yes: shader compile + suite
  Frame time: Five-scene 500f flat vs int2-after (typical 205 vs 212, longdraw 249 vs 238)
- [x] **FAR3** A chunk the server cannot capture at the moment it is saved is never captured (Correctness; risk Low, difficulty Medium)
  Checked: Yes: ServerCapturePendingTest
  Frame time: Server-only capture retry; client longdraw/typical 500f flat vs sh1-after
- [x] **FAR2** Nothing stops two games opening one far-terrain folder, and two clients on one server do share one (Correctness; risk Low, difficulty Low)
  Checked: Yes: FarStoreTest
  Frame time: Client longdraw/typical 500f flat vs far3-after (lock is cross-process)
- [x] **VK2** The Vulkan card is chosen as "the first discrete one", not as the card the OpenGL context is on (Correctness; risk Low, difficulty Low)
  Checked: Yes: VulkanOpenGlDeviceMatchTest (device, driver, LUID cases); dev game on the RTX 5090 logs the match by device UUID, driver UUID and LUID, cross-API check passed, traced shadows on, DLSS 310.9.16 in use, presenting on, no OpenGL error. Not tried: a two-card or laptop machine (the refusal path was seen in game while the match was broken: tracing, DLSS and presenting each fell back with the named reason)
  Frame time: Start-up only (one property query per device made); no frame cost
- [x] **VK3** The device enables no core features, and the tracer's shader needs one; there is no way to run the validation layers from the mod (Correctness; risk Low, difficulty Low)
  Checked: Yes: run under Khronos's validation layer (SDK 1.4.363, `-PvkValidation`, new `gfx/vk/VulkanValidation`): 38 findings before, none after, layer on all five instances, rays, hand-over check, DLSS and presenting on. Worse than the review said: no device feature was enabled at all (bufferDeviceAddress, accelerationStructure, rayQuery), because LWJGL's struct form of `pNext` prepends and cut each chain off; the same trap dropped the dedicated-allocation struct on exported memory (latent on this card, which asks for none). Also enabled shaderStorageImageExtendedFormats and shaderStorageImageWriteWithoutFormat; a LampKeeping barrier named a transfer access with only the compute stage. Validation runs need a JDK with msvcp140 14.40+: Temurin 21.0.4 crashed inside the layer, so the machine's JDK is now Temurin 21.0.13 (JAVA_HOME and PATH), checked under the layer with no finding. Queue-family transfers to EXTERNAL not added (the layer does not ask; NVIDIA's samples omit them)
  Frame time: None: normal run on 21.0.4 as before (rays on, DLSS 3.1 s start); features change nothing NVIDIA did not already do
- [x] **VK4** After a Vulkan failure, letting go of things throws part of the way through (Correctness; risk Low, difficulty Low)
  Checked: Partly: the failure paths cannot be provoked on this card; the normal close paths were run in the dev game (DLSS off and on, frame generation on and off, render scale 67 to 50 and back, rays off and on, engine off and on, quit) with no warning, no leak report and no crash. The wait before letting go (`waitIdleUnlessClosing`) no longer throws; DLSS's and frame generation's features are not released into NGX after it has shut down; `DlssUpscaling` lets go of each thing whatever the one before did. Native bridge lines named in the review not changed
  Frame time: None: close and restart paths only
- [x] **VK8** Windows handles of shared images and semaphores stay open until the device closes, which keeps their video memory (Memory; risk Low, difficulty Medium)
  State: Fixed (render-scale changes)
  Checked: Yes: four rounds of five render-scale changes, video memory r1 to r4: DLSS with rays 6,480 to 11,544 MB before, 4,587 to 4,587 after; DLSS without rays 4,219 to 6,059 before, 3,407 to 3,400 after; temporal upscaler with rays 4,937 to 8,168 before, 4,119 to 4,112 after. Stills at render scale 50 reached by shrinking match images made fresh at 50 within the natural difference of two stills (rays 1.8 against 1.3 of 255; DLSS 1.36 against 1.26). Cause: NVIDIA's OpenGL (621.40) keeps about the whole of each texture made on memory imported from Vulkan after it is deleted (`sharecheck`: Vulkan alone frees, the memory object alone frees, a texture on it does not, whatever the order, tiling, dedicated memory or finishing). Cure: the tracer's three images and DLSS's four inputs are kept at the largest size asked for and answered in their corner (the rays dispatched, and filled by OpenGL, over the current extent; DLSS told the render subrect, which the bridge already passed). Also: shared images' Windows handles closed when destroyed (they leaked about five a change). Window size (twenty changes between 1600x900 and 1920x1080, DLSS and Vulkan presenting on): 1,052 MB before; with the presenter's picture kept at the largest window size (frame written into its corner; exact size while frame generation is on, which sizes its pictures by it), DLSS's inputs kept apart from its output, and shared semaphores' Windows handles closed with them (they leaked two a change and held memory): presenting alone 3,020 to 2,993 MB, DLSS alone about 21 MB a change (its output, made again for each window size, and NGX's own allocations for a new output size; keeping the output larger needs DLSS's output subrect and a rebuild of the native bridge). The window as captured from the screen after shrinking matches the game's picture (0.36 of 255). Left: DLSS's output at a window change; frame generation's pictures at a window change
  Frame time: Render-scale rescale: DLSS with rays 211-225 fps against 217-226 before; DLSS without rays 322-345 against 284-340; temporal upscaler with rays 241-258 against 265-269 (one session each; readings drift between sessions)
- [x] **Spikes while moving** (roadmap item 4): TR3, TR5, FAR13, FAR14 below. The worst frames of the flight (55 to 265
  ms) are something else and are item 10 of the next section.
- [x] **TR3** Every section announced walks every section waiting at the world's edge: 24 walks a chunk (CPU; risk Low, difficulty Low)
  Checked: Yes: WaitingSectionsTest; sections waiting for a neighbour kept by column, nine look-ups an arrival
  Frame time: new bench scene `flight` (east at 100 blocks/s, view 32, 2000 frames, one pass each, before at `6c9b262`): run 1 (new ground) 1% low 8.4 to 9.7 fps, p99 65.9 to 51.3 ms, worst 313 to 265 ms; run 2 22.8 to 25.3 fps, p99 31.6 to 30.3, worst 72 to 59; run 3 25.8 to 27.4, p99 31.6 to 28.9, worst 54 to 55. Together with TR3, TR5, FAR13, FAR14; smaller than the review's estimate, and the worst frames are something else (to profile)
- [x] **TR5** Streaming has a fixed 1.5 ms a frame for copies and no limit at all for taking meshes in (CPU; risk Low, difficulty Low-Med)
  Checked: Yes: suite; the three scans of a mesh done by its worker, storing and snapshots under one 1.5 ms budget (storing first, snapshots at least 0.25 ms)
  Frame time: See TR3 (measured together)
- [x] **FAR13** A tile captured again with nothing changed is treated as a change, all the way to the GPU (View distance; risk Low, difficulty Low)
  State: Fixed (cached tiles)
  Checked: Yes: two FarStoreTest cases; a tile with the held tile's content refreshes its stamp only (no write beyond what was owed, no reduction, no announcement). A tile held only on disk is still compared by stamp (needs a content hash in the slot)
  Frame time: See TR3 (measured together)
- [x] **FAR14** A patch is meshed again for each tile that arrives, with no wait for the rest (View distance; risk Low, difficulty Low)
  Checked: Partly: suite; a drawn patch is meshed again 0.3 s after its tiles go quiet (2 s at most), a patch with nothing drawn at once. Not yet watched for late far terrain while flying
  Frame time: See TR3 (measured together)
- [x] **TD5** H1 is still true: the only copy of the work is one disk (Debt; risk Low, difficulty Low)
  State: Fixed (the remote)
  Checked: Yes: pushed to the private GitHub repository `jkstrix/aetheris` on 2026-12-01, `main` (308 commits) and `e3-region-culling`; the test worlds and the DLSS SDK are still on this disk only
  Frame time: n/a

---

## 2. Next, in order

- [x] **1. A baseline table at the worst case** (roadmap item 0)
  Done 2026-12-03: the whole frame in batch 1's table, and below each traced feature off and on. One game on `3970a5e`
  at native 3840x2160, the street at night from its west end looking east (the check's `street-night` place and common
  settings), everything on; a warm-up of two benches first, then for each setting a dev-remote script of `set` off,
  `wait 6`, `report`, `bench 600`, `set` on, the same, three times over (`waitfarsettled 60` after each change of
  `tracedShadows` and `tracedFarTerrain`, which remake structures). Means of three; within each three the whole-frame
  GPU time spread 0.04 ms or less, but for one `tracedShadows` on run with a hitch (0.69). Everything on: 91.4 fps, GPU
  10.94 ms, Vulkan's work 3.05 ms (frame rays 2.38, late rays 0.35, sun maps 0.16, top level 0.12), the rays' OpenGL
  passes 0.49 ms. Recorded here, not in `docs/phases/`.

  | Setting, off against on | fps off / on | GPU ms off / on | What it costs on | Where it goes |
  |---|---|---|---|---|
  | Traced Shadows (`tracedShadows`; off is the shadow maps) | 164.2 / 90.4 | 6.09 / 11.16 | **5.07 ms** | Vulkan's work 3.09 (frame rays 2.44, late rays 0.35, sun maps 0.16, top level 0.12); the rays' OpenGL passes 0.48; OpenGL held for Vulkan 3.75 in all |
  | Bounced light (`tracedBounce` 0 against 100) | 96.8 / 91.3 | 10.33 / 10.94 | **0.61 ms** | frame rays 0.35; the bounce's OpenGL passes 0.21; resolve 0.03 |
  | Light Through Glass (`tracedRefraction`) | 96.0 / 91.3 | 10.40 / 10.95 | **0.55 ms** | frame rays 0.41, late rays 0.12 |
  | Flywheel's traced shadows (`flywheelShadows`) | 93.6 / 91.4 | 10.67 / 10.95 | **0.27 ms** | frame rays 0.24 (the street's Create machines) |
  | Traced Far Terrain (`tracedFarTerrain`) | 93.0 / 91.4 | 10.75 / 10.95 | **0.20 ms** | frame rays 0.11, top level 0.06, late rays 0.02 |
  | Traced reflections (`tracedReflections`) | 92.9 / 91.5 | 10.76 / 10.94 | **0.18 ms** | late rays 0.16 (0.20 to 0.35), frame rays 0.02 |
  | Bounced Light Rays (`tracedBounceRays` 4 against 1) | 92.6 / 91.4 | 10.82 / 10.93 | 0.11 ms | frame rays 0.13 |
  | Lamp Rays (`tracedLampRays` 2 against 1) | 91.3 / 91.5 | 10.96 / 10.92 | -0.04 ms: 2 saves nothing | at 2 the frame rays are 0.12 less, but the lamps' pass 0.06 and resolve 0.09 more |
  | Faint Lamp Rays (`tracedFaintLamps` 2 against 1) | 90.2 / 91.5 | 11.06 / 10.93 | -0.12 ms: 2 costs more | at 2 the frame rays are 0.13 more (as RT30 found) |

  So at the worst case the tracer is 5.1 of the frame's 10.9 ms. Of its parts that can be switched off, bounce and light
  through glass are the dearest (0.6 and 0.55 ms), and the two settings meant to thin the lamps' rays do not pay here.
  What OpenGL is held for is about 0.6 ms more than Vulkan's own work (item 14). In a dense forest by day the bounce
  costs 1.3 to 1.4 ms and the whole tracer 4.2 to 4.3 (item 16's reading).
  - **Now.** No whole-frame report has been recorded at native 3840x2160 since the optimisation pass. Spot figures for
    the frame's rays exist, but there is no table of the whole frame, part by part, on both clocks. The RT28 note says
    figures drift by 2 ms and more between sessions.
  - **Change.** Write a dev-remote script for the street of lights at night, west end, native, everything on. It should:
    - take `report` twice;
    - switch each traced feature off and on again, with `report` after each, three alternations in one session;
    - record the result as a table in `docs/phases/` for this plan and for O7.
  - **Why first.** Every gain below is quoted against figures this table replaces. Item 1 in particular may move them.
- [x] **2. Put host-written ray data in video memory** (roadmap item 1)
  Done `fc3205e`: the section table, lights, far terrain's frame, the sun maps' views and the lamps' frame block were in system memory (type 2, the 48 GB heap) and are in the card's own (type 4, Resizable BAR, 32 GB). The frame's rays did not move measurably (2.92 to 2.98 ms in the street at night, 0.74 to 0.73 high over it): the card's caches hid the bus.
  - **Now.** `VD.createBuffer` asks a buffer the CPU writes for `HOST_VISIBLE | HOST_COHERENT` and takes the first memory
    type that has both (`VD:1146`, `VD:2612-2618`). On NVIDIA under Windows the first such type is usually system memory.
    The DEVICE_LOCAL type the CPU can also write (Resizable BAR) is listed after it. The tracer makes these buffers that
    way (`TS:595-612`, `TS:690`, `TS:821`):
    - the section table, which the ray shader reads for **every candidate hit** (`TS:2932`);
    - the instance buffer the TLAS is built from;
    - the lights, far terrain's frame data and the sun maps' views;
    - the entity, block-entity and Flywheel corners, which are build input and are also read by the shader.
    - The review found the same for the lamp buffers, read for every lamp at every pixel (LMP13: `Lights` and
      `KeptFrames`, about 12 KB a frame). This item widens it to the section table, which is read far more often (once per
      candidate hit of every ray, not once per lamp) and is far larger, so caches are less likely to hide it.
  - **Change.**
    1. Log each buffer's chosen type flags at start-up to confirm.
    2. Then prefer `DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT` when it exists and is large enough. Fall back to the
       present choice. Alternatively, write to staging and copy into device-local memory in the frame's command buffer.
       Staging is already done for meshes.
    3. Keep the staging buffers themselves in host memory.
  - **Gain.** Not known until item 0 and the log. If the table really is in system memory, every hit test in every ray
    reads across PCIe, and the gain could be a sizeable part of the 2.5 ms of "everything but lamps". If it is already in
    video memory, the gain is nothing and the check costs an hour.
  - **Risk.** Low. ReBAR memory is limited on some systems, which the fallback covers.
  - [x] **LMP13** What every pixel reads about the lamps lives in system memory, not on the card (Shader; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
- [x] **3. Picture-neutral ray and shader quick wins** (roadmap item 3) (closed 2026-12-04: RT-A3 and LMP14 done)
  Each is small, cheap and changes nothing in the picture; measure each against item 1's table. Reasoned at 0.2 to
  0.6 ms together in the street.
  - [x] **LMP5** The grids of blocks are still made every frame, though the walk that read them is off (Ray tracing; risk Low, difficulty Low)
  - [x] **RT-A3** The sun's maps are traced every frame, 2.1 million texels, whether or not anything changed or reads them (Ray tracing; risk Low, difficulty Medium) (done 2026-12-03, `408e10e`: the sun's maps kept while nothing they show changed, behind `-Daetheris.sunMapsWhenChanged`, off; helps only while the camera stands still)
  - [x] **LMP11** The picture is read at four texels and blended; one texel chosen by the same weights gives the same answer (Shader; risk Low, difficulty Low)
  - [x] **LMP14** Each lamp's own numbers are taken apart again at every pixel (Shader; risk Low, difficulty Low) (done 2026-12-03 with SH9, `4c47dbd`: the lamps decoded once a frame on the CPU, terrain/LampRecords)
  - [x] **SH4** Fast win: water walks the screen for a reflection and then discards it, and three more results are thrown away (Shader; risk Low, difficulty Low)
  - [x] **RT30 with LMP16**: the dead walk, volume and comparison code (about 1,480 lines of `LampKeeping.java`), It waited on the owner seeing S9; the owner removed S9 as obsolete on 2026-12-01, so it waits on nothing. It makes items 8 and 11 easier to build.
    RT30 as it stood: the setting Faint Lamp Rays (`tracedFaintLamps` 2) took a faint lamp's ray as stopped where the
    walk could not prove it clear. The walk is gone from the default, so the setting costs more than it saves (6.64 ms
    against 6.49 in the street at native). Either a new rule that sends fewer rays (a picture change, item 8 in
    section 5), or the setting taken out. With it go the lamps' volumes (`prop aetheris.lampVolumes`) and the
    properties that put old behaviour back for comparing (`lampWalk`, `lampMoversInPicture`, `lampsAsFirstRound`,
    `lampMeasure` and the rest, and far terrain's and the signs').
  - [x] **LMP16** RT30's dead code, confirmed: what is dead, where, and how much (Debt; risk Low, difficulty Low)
- [x] **4. SPIR-V at build time, and pipelines built before they are needed** (roadmap item 2)
  Closes B1 and R-V.6 without shipping shaderc.
  - [x] **B1** shaderc is not in the built jar: `build.gradle` jar-in-jars `lwjgl-vulkan` only, and `lwjgl-shaderc` and
    its Windows natives are on the dev classpath only. Outside a dev run the tracer cannot compile its shader, catches
    the `LinkageError` and falls back to shadow maps (`TracerSwitch.java:35`).
  - [x] **R-V.6** Natives from a built jar in a normal launcher: untried (see B1, TD6).
  - **Now.**
    - The ray shaders are GLSL text in `TS` and `gfx/vk/LampKeeping.java`, compiled at run time by shaderc, which is not
      in the built jar (B1). So ray tracing cannot start outside a dev run.
    - Variants come from string replacement (`%PART%`, `%WALK%`, ...; `TS:1401-1410`).
    - The variant the frame actually uses by default is variant 4, "no walk" (`TS:1413-1416`). It is compiled and built
      lazily, in the middle of the first traced frame (`TS:1424-1434`). At start-up only variant 0 is built, and only the
      late rays use it.
    - The pipeline cache is written only when the device closes, so a crash loses it.
  - **Change.**
    1. Move the shader sources to files and compile them to SPIR-V in Gradle, one file per variant that ships (VK12).
       This closes B1 without shipping shaderc. Keep shaderc on the dev classpath for the measuring variants.
    2. Build the default variants when the tracer starts.
    3. Save the pipeline cache after the first traced frame as well as on close.
    4. Where a variant only switches code paths, use specialisation constants. `computePipeline` needs a
       `VkSpecializationInfo` parameter (`docs/phases/15-cost-of-the-frames-rays.md:101-103` notes its absence).
    5. On the OpenGL side, try program binaries (`glGetProgramBinary`) and `GL_KHR_parallel_shader_compile`, which is
       detected but not used (`Gl46Device.java:101`).
  - **Gain.** Removes the first-trace hitch and the hitch on changing a setting that selects a variant. It is the shipping
    blocker for ray tracing. No steady-state ms.
  - [x] **VK12** The ray shaders are compiled from text at run time, which is the whole of B1 (Debt; risk Low, difficulty Medium)
  - [x] **TD6** The release path is unproven: the last jar built is two days and most of the engine old, and ray tracing cannot work from it (Debt; risk Low, difficulty Medium)
  - [x] **TD8** The build depends on this machine and on the network, and what is in the jar changes silently with it (Debt; risk Low, difficulty Low)
- [x] **5. Early-Z for solid terrain, draw order, back faces** (roadmap item 9)
  - **Now.**
    - Solid and cutout terrain share one G-buffer program that can `discard` (`terrain/gbuffer.frag:61, 153`). A shader
      that can discard loses early depth testing on most hardware, at 8.3 million pixels plus overdraw.
    - The solid/cutout split exists, but only the tracer uses it (`TR:2184`).
    - Draw order is whatever order the compute groups finish in (TR7).
    - Back-facing quads are vertex-shaded (TR6).
  - **Change.**
    - Draw opaque-solid meshes with a variant compiled without `discard`, and cutout meshes with the present one. This
      needs separate indirect lists per class: the cull shader already writes lists per pass and per buffer.
    - Sort coarsely front to back: by distance band in the cull shader, or nearest regions first.
    - Cull faces turned away per section by grouping quads by facing, as far terrain does in FR5.
  - **Gain.** 0.1–0.4 ms GPU at 4K by estimate, more at 32 chunks. Neutral, and S to M effort.
  - [x] **TR6** Every quad of every visible section is vertex-shaded, facing the camera or not (GPU; risk Medium, difficulty Medium)
  - [x] **TR7** Solid sections are drawn in no order of distance (GPU; risk Low, difficulty Low-Med)
- [x] **6. Memory budget, and the targets nothing reads** (roadmap item 15)
  VK8 is now cured for changes of render scale and, for presenting, of window size (section 1). Left of it: DLSS's output and NGX's allocations at a change of window size (about 21 MB a change; the output's cure needs DLSS's output subrect and a rebuild of the native bridge), and frame generation's pictures at a change of window size. FAR10 (the far shadow map kept while rays answer) is listed under the picture changes, as the tracker had it.
  - **Now.**
    - `VK_EXT_memory_budget` is not used, and the engine's own `MemoryBudget.isOver` has no caller, so nothing is
      evicted.
    - The review lists memory held for nothing:
      - about 380 MB of frame-sized targets made whatever is switched on (TR9);
      - 128 MB of far shadow map kept while rays answer for it (FAR10);
      - about 84 MB of far vertices the rays do not read (RT-A7);
      - up to 100 MB of build memory held for good (RT-A8).
    - VK8 (shared-image memory growing about 1.7 GB per rescale round) is blocked, under investigation.
  - **Change.**
    - Enable the budget extension on both Vulkan devices and report heap budget and usage in the overlay beside the
      engine's own counts.
    - Call `isOver` from the streamers and evict the farthest first.
    - Free the four groups above when their feature does not read them.
  - **Gain.** No steady ms. It prevents the sudden drop when video memory is oversubscribed, at 32 chunks with far
    terrain, DLSS and frame generation all on. The figure to watch is 1% low, not the median.
  - [x] **TR9** About 380 MB of frame-sized targets are made at 3840x2160 whether or not their feature is on (Memory; risk Low, difficulty Low)
  - [x] **RT-A8** Some 150 MB of build memory is held for good, and three frame-sized images are made whatever is switched on (Memory; risk Low, difficulty Low)
  - [x] **RT-A7** Far terrain's vertices are kept whole in video memory, and the rays read six bytes a quad of them (Memory; risk Low, difficulty Medium)
- [x] **7. The worst frames while flying**: after TR3, TR5, FAR13 and FAR14 the flight's worst frames are still 55 to
  265 ms (one pass each, `flight` scene). Profile them (render thread stack samples over a scripted flight) before
  changing anything: the integrated server generating chunks, garbage collection, the game's own chunk work and
  shader or pipeline creation are the candidates.

---

## 3. The rest of the review's neutral findings

Picture-neutral, in the tracker's phases (2 before 3); measure each against the baseline.

### Phase 2

- [x] **TR4** Blended sections are walked on the CPU two or three times a frame, drawn three times with rays, and flat water is still re-sorted (CPU; risk Low, difficulty Low) (done 2026-12-03, `fa699fe`: one upload of the blended list's positions, level water tops never re-sorted; neutral)
- [x] **INT-8** Moving structures work out every part's box again in every pass (CPU; risk Low, difficulty Low)
- [x] **FAR8** What the render thread does for far terrain every frame that it need not (CPU; risk Low, difficulty Low)
- [x] **FAR5** Opening a store, closing one and asking a tile's kind all do file work on the thread that calls (CPU; risk Low, difficulty Low)
- [x] **INT-6** The two-line overlay keeps the whole frame ledger and every stage timer running (CPU; risk Low, difficulty Low)
- [x] **FAR9** Dimensions with no sky are captured, stored and reduced, and never drawn (CPU; risk Low, difficulty Low)
- [x] **TD3** About fifty system properties are read on the render thread every frame (CPU; risk Low, difficulty Low)
- [x] **TR8** A whole-frame depth copy is made each frame only so the clouds may read depth (GPU; risk Low, difficulty Low)
- [x] **LMP10** The lamps' answers for the air are kept as four 32-bit floats a pixel (Memory; risk Low, difficulty Low)
- [x] **INT-10** Static fields keep the last world alive after it is left, and some of the capture's memory is taken with the engine never on (Memory; risk Low, difficulty Low)
- [x] **FAR12** Region files: a cheap part of FT1 is to give back the free end of a file when it is closed (Memory; risk Low, difficulty Low)
- [x] **TR12** What still grows with loaded sections, not visible ones, at 32 chunks and more (View distance; risk Low, difficulty Low)
- [x] **FAR15** The server's default ceiling on subscriptions is about what one client wants at the default reach (View distance; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
- [x] **SH5** Fast win: the clouds' walk goes on through empty cells behind terrain (Shader; risk Low, difficulty Low)
- [x] **SH6** Fast win: numbers that are the same for the whole frame are worked out at every pixel (Shader; risk Low, difficulty Low) (done 2026-12-03, `d209577`: the rest of the frame-wide numbers on the CPU, terrain/FrameTerms; alternated runs 2-5% faster with SH9)
- [x] **SH7** Fast win: bloom's first pass reads up to seven textures at each of sixteen places, most of them for nothing (Shader; risk Low, difficulty Low)
- [x] **SH8** Fast win: the shadow shaders write depth without saying which way, which turns the early depth test off (Shader; risk Low, difficulty Low)
- [x] **SH9** Medium win: each lamp is taken apart again at every pixel it might light, and the far lamps do their dearest sums before their cheapest tests (Shader; risk Low, difficulty Low) (done 2026-12-03, `4c47dbd`, with LMP14; the far lamps still decoded per pixel, from their own texture)
- [x] **RT-A10** Every group of pixels gathers its lamps even when the frame has none, and sky and padding groups do it too (Shader; risk Low, difficulty Low)
- [x] **FAR17** Two small things in far terrain's shaders (Shader; risk Low, difficulty Low) (done 2026-12-03, `950b7d3`: the far shadow map's bias by polygon offset behind `-Daetheris.farShadowOffset`, off: not the shader's bias to the bit)

### Phase 3

- [x] **INT-5** Nothing bounds what the entities' capture costs near the camera (CPU; risk Low-Med, difficulty Medium) (done 2026-12-03, `828ec96`: a near-entity time budget behind `-Daetheris.nearEntityBudget=<microseconds>`, off)
- [x] **INT-4** One block entity that never stops moving makes the whole block entity capture run every frame, and all of it is handed to the tracer again (CPU; risk Medium, difficulty Medium)
- [x] **LMP2** One glow squid or one flickering Veil light makes the lights be chosen again every frame (CPU; risk Low, difficulty Low-Med)
- [x] **FAR7** Making a patch's quads for the tracer allocates an array for every side and sorts them four times (CPU; risk Low, difficulty Medium)
- [x] **FAR6** Why writing stops scaling at four workers: every tile is two writes to one file, behind three locks (CPU; risk Medium, difficulty Medium). Effect unproven: reproduce before fixing.
- [x] **LMP3** The OpenGL shadow pictures of lights are drawn again whenever a section near them is stored, changed or not (GPU; risk Low, difficulty Medium)
- [x] **INT-9** Textures' colours for the rays are read back from the GPU on the render thread, up to two a frame and up to 64 MB each (GPU; risk Low, difficulty Medium)
- [x] **VK6** Presenting through Vulkan copies the whole frame more often than it needs to (GPU; risk Low, difficulty Low-Med)
- [x] **VK7** Starting DLSS freezes the render thread for seconds, and switching frame generation on afterwards does it again (Vulkan; risk Medium, difficulty Medium) (done 2026-12-03, `6e5aba2`: DLSS started on a worker (`dlssStartAside`, on): 1.75-1.8 s no longer on the render thread; proved under the validation layer with Vulkan presenting on)
- [x] **TR10** The culled-command buffer is sized lists x mesh buffers x slots, and nothing about culling ever shrinks (Memory; risk Medium, difficulty Medium)
- [x] **FAR11** Patches wholly under the game's own terrain are meshed, held and meshed again (Memory; risk Medium, difficulty Medium)
- [x] **SH3** Positions rebuilt from depth are a block coarse at 1000 blocks and worse beyond (View distance; risk Medium, difficulty Medium) (done 2026-12-03, `2307031`: the distance ahead kept in the G-buffer beside depth, positions rebuilt from it, behind `-Daetheris.linearDistance`, off)

---

## 4. Correctness findings left

- [x] **FS9** The owner's decision of 2026-12-02 on batch 6's FS2: a server generates chunks round players only when
  asked (`generationRadius` 0 by default), and an operator-only command generates chunks on demand (round a point, to
  a radius, in a dimension), beside `/aetheris far count | remove | age`.
  Done 2026-12-02: `generationRadius` defaults to 0; `/aetheris far generate <dimension> <centre> <radius>` (operators of
  level 3, radius up to 512 chunks), `... generate status` and `... generate stop`. A request goes through every chunk
  round the centre nearest first, has those neither generated nor seen generated, shares the generator's room with
  players' requests (theirs first, then the operator's, then any walk round players) and runs whether or not
  generation for players is on; it says when it is done. Tested by `FarServingTest` (an area nearest first with
  generation for players off, the default walking nobody, a request given up). Not yet run on a dedicated server.

- [x] **INT-15** Found 2026-12-01 by batch 4's `toggles` run under Khronos's validation layer, and the same in the build
  before batch 4: while frame generation runs, (1) `vkGetBufferDeviceAddress` on a buffer made without
  `SHADER_DEVICE_ADDRESS` usage (made `TRANSFER_DST | STORAGE_BUFFER`), (2) a barrier on a colour image from
  `SHADER_READ_ONLY_OPTIMAL` where the layer knows it as `GENERAL`, (3) in `nv.ngx.dlssg.Evaluate` an NGX resource
  expected in `GENERAL` found `UNDEFINED`. Each reported ten times and then muted. No earlier validation run switched
  frame generation on during a session. To find which of the mod's objects each is (name the buffers and images) and
  correct the usages and layouts (gfx/vk/GeneratedFrames.java, FrameGeneration, the presenter). For batch 5.
  Found from batch 4's log: (1) is each set's "interpolation left out" buffer, whose address NGX asks at every
  evaluation: now made with `SHADER_DEVICE_ADDRESS` where the device has the feature (NGX asks for its extension). (2) is
  the backbuffer (the presenter's frame), which NGX itself moves to `GENERAL` inside the evaluation: the barrier after it
  no longer names `SHADER_READ_ONLY_OPTIMAL` for that image. (3) is about NGX's own images, which NGX names
  `nv.ngx.dlssg.resource` and first uses in `GENERAL` without moving them out of `UNDEFINED`, once each at a feature's
  first evaluation; the mod has no handle on them, so it cannot move them, and the finding is now logged as information
  about NGX, not as an error. With the layer on, the device names its buffers, images and views by their labels.

- [x] **INT-3** One renderer that throws switches the capture off for every entity (or block entity) for the session, and other mods' renderers are run outside the pass they were written for (Correctness; risk Low, difficulty Low-Med)
- [x] **INT-1** The Flywheel backend extends Flywheel's internal classes, with no version pin and no guard where Flywheel calls it (Correctness; risk Low, difficulty Low)
- [x] **FAR4** A patch's quads for the ray scene can be replaced by older ones (Correctness; risk Low, difficulty Low)
- [x] **SH2** The lighting pass darkens ambient light by a face direction taken from depth differences, which is wrong along every outline (Correctness; risk Low, difficulty Low) (batch 13, `3291c2a`; `-Daetheris.outlineAmbient`, off by default, reviewed 2026-12-03)
- [x] **TD2** `FarGenDev` is documented as a working measuring switch and is wired to nothing (Correctness; risk Low, difficulty Low)
- [x] **TR2** The tracer's copy of the block atlas is not taken again when the game re-stitches the atlas (Correctness; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
- [x] **LMP1** A lamp is known to the keeping by a place rebuilt from single-precision numbers (Correctness; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
- [x] **RT-A1** A structure too large for the build scratch would stall every build behind it, silently (Correctness; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
  Checked in batch 5: covered by RT-A8 (559e796). `TracedSun.room` meets a build's scratch need as it meets its staging:
  one larger than the frame's whole share waits only until it is first in a frame, and is then built alone with scratch
  of its own (`outsized`), so the head of a line can no longer wait for ever. `TracedSunTest` holds `room` to that.
  Nothing left to do.
- [x] **TD1** Distant Horizons is not treated as incompatible, though far terrain is now the engine's own (Correctness; risk Low, difficulty Low). Effect unproven: reproduce before fixing.

---

## 5. Changes to the picture: settings for the quality slider (O7)

Each is built as a setting, compared on stills against the exact path, and offered to the owner in motion. None becomes
a default without the owner.

- [x] **8. Faint lamps asked in turn (the cheaper step)** (roadmap item 6) (batch 11: LMP6 and LMP4 built as settings, SH13 measured and reverted)
  - **Now.** RT30: Faint Lamp Rays at its second value now costs more than it saves, because it relied on the walk.
  - **Change (LMP6).**
    - A lamp that gives a rough surface less than a fiftieth of its lamps' unshadowed light is asked one frame in four,
      in a turning pattern.
    - Strong lamps are asked every frame.
    - The masking is already there for Half in Turn (`askedIn` in `trace/lamps.comp` and `lib/lighting.glsl`).
    - LMP4 adds the same treatment for lamps the pixel's lighting cell does not list. Those answers are read only by the
      haze.
  - **Gain.** 1–1.5 ms in the street (reasoned; faint lamps hold about 70% of a rough pixel's queries in the model
    street). It overlaps item 5 and is not to be added to it.
  - **Why P1 although 5 is larger.** It is M effort, it reuses existing machinery, it fixes a dead setting (RT30), and it
    gives O7 a position before item 5 exists. If item 5 lands, this rule can stay as the fallback for its exact lamps.
  - [x] **LMP6** A rule for Faint Lamp Rays that saves rays: faint lamps asked in turn (Ray tracing; risk Medium, difficulty Medium) (batch 11, `237419e`; the setting Faint Lamp Rays at Faint in Turn, All by default at the owner's decision of 2026-12-02)
  - [x] **LMP4** Every pixel asks every lamp in reach, though the lighting reads at most eight of them there (Ray tracing; risk Medium, difficulty High) (batch 11, `7e7eb74`; `-Daetheris.unlistedLampsInTurn`, off by default at the owner's decision, `9598589`: no measurable ray time saved)
  - [x] **SH13** Medium win: the light in the air asks all 63 lamps at every pixel, and reads its drift noise at steps far closer than the drifts (Shader; risk Low, difficulty Medium) (settled in batch 11: measured 0.2 ms slower on the card, reverted at the owner's decision, `bda0089`)
- [x] **9. Settled sun pixels skip the edge ray** (roadmap item 7) (batch 12: RT-A5 and RT-A12 on by default)
  - **Now.** Every sunlit pixel sends the middle ray and an edge ray every frame, plus two more on a disagreement, and
    each arriving ray asks far terrain as well (`TS:3480-3499`). Up to four queries are spent to learn "lit".
  - **Change (RT-A5).** Send the edge ray only where last frame's steadied answer, reprojected, is not wholly lit or
    wholly dark within a few pixels, or is unknown. Carry the bit in the spare integer of the start's fourth value
    (`trace/depth.comp`).
  - **Gain.** 0.3–0.7 ms at native by day, in every daytime scene, not just the street (reasoned).
  - **Picture.** The same standing still. The leading edge of a fast-moving shadow is found a frame or a few late. That
    is small, but it is a change to an approved look, so it is a setting unless the owner passes it.
  - **Pairs with.** The sun disc is sampled with white noise (RT-A12). Blue noise or a low-discrepancy sequence would
    let the temporal filter converge faster for the same rays.
  - [x] **RT-A5** Every sunlit pixel sends two sun rays (and two far rays) every frame, settled or not (Ray tracing; risk Medium, difficulty Medium) (batch 12, `483be8d`; `-Daetheris.settledSunRays`, on by default)
  - [x] **RT-A12** The sun's disc is sampled with white noise in time; a sequence would steady the edges sooner for nothing (Quality; risk Low, difficulty Low) (batch 12, `bb54e8d`; `-Daetheris.sunDiscSequence`, on by default)
- [x] **LMP18** Reported by the owner on 2026-12-02, and there "for a very long time, way before today" (not from the
  batches): in the street of lights, a lamp's soft shadow and pool flicker a lot in motion. Seen on a pillar's face beside
  a red lamp: the band from lit to shaded is a coarse speckle that changes from frame to frame, and the red pool on the
  floor beside it changes shape between frames. The lamps' steadying (`trace/lamps.comp`, the share of a lamp's light
  that arrives, steadied with its neighbours) is not holding the few rays a pixel get in motion. To look at with item 10,
  the shared denoiser (history kept per pixel, reprojection by motion vectors, a neighbourhood clamp fitted to the
  grain), or sooner on its own if the owner wants: first find whether it is the rays' grain, the steadying letting go on
  camera motion, or lamps changing between the traced ones and the far ones (the hand-over band).
  Done 2026-12-02 (`b8cb5b4`): the history's bounds from the 5 by 5 round a pixel, not the 3 by 3 (all nine agreeing by
  chance snapped a pixel's history to fully lit, a bright speckle every frame). The owner looked: the lamps are stable;
  the flicker left is a machine's own lights beside its spinning parts (LMP19).
- [x] **LMP19** The owner's report of 2026-12-02: a Create-style machine's own lights (a lamp on its side, the fire in its
  window) flicker, because its spinning parts' shadows sweep faster than the steadying can follow. The owner's choice,
  option 1: Flywheel's moving parts cast no shadow from a light within 2 blocks of it (creatures, block entities,
  terrain and parts farther off still cast); `-Daetheris.ownMoversCast=true` as before. Done 2026-12-02 (`68d1768`);
  the owner looked: works.
- [x] **Built-in PBR pack** (the owner's request of 2026-12-02): the LabPBR specular maps the owner generated in a
  separate repo (206 blocks: metals, ores, gems, polished blocks) are a resource pack inside the mod
  (`resourcepacks/aetheris_pbr`, `integration.material.BuiltInPbr`), always active at the bottom of the packs so a
  player's own PBR pack wins where it has maps. The setting Built-in PBR (on) leaves its maps unread and the specular
  atlas is built again when it is switched. Done (`b921c08`); the owner had looked at the pack loaded as a zip.
- [x] **SPBR in place of the built-in maps** (the owner's request of 2026-12-05, not happy with the generated ones):
  the built-in pack is now SPBR by ShulkerSakura (based on VNR by Poudingue), GPL-3.0 and bundled kept GPL (the
  owner's choice; the code stays MIT), `resourcepacks/spbr` with its LICENSE, NOTICE and credits; credited in the
  resource pack screen and the mods list. From SPBR Legacy 261030 (1.17-1.21.8), only the `_n`/`_s` maps that line up
  with 1.21.1's own textures (1,697): no colour textures or models, nothing of water, sky or clouds (the owner's word),
  none for blocks 1.21.1 lacks or SPBR repaints in another shape; lava keeps our own specular maps. SPBR's GlowingOre
  patch is `resourcepacks/spbr_glowing_ore`, off until turned on in the resource pack screen. The owner looked, glowing
  ores on too: "those look amazing" (2026-12-05).
- [x] **LMP21** Set aside for good (the owner's decision of 2026-12-02: Veil's lights stay Veil's; not to be fixed).
  The owner's report of 2026-12-02: with Veil Lights on, Flight Goggles Compat's lamps (Veil point lights)
  in the engine's lighting stop short at a block's edge a few blocks away, where Veil drawing them itself fades them
  smoothly; with it off they all look right and steady. The owner's decision: off, and no longer a setting (the
  setting and its strength taken out of the config and the screen); `-Daetheris.veilLights=true` brings them in again
  to work on this. To find: whatever cuts the light short of its reach (where the lights are sorted to the parts of the
  screen they light, or a limit on an added light's reach), then whether it is steady (the lamps' steadying, LMP18).
- [x] **LMP20** Option 3 of the same report, for later (with item 10): fast-spinning parts cast a blurred, part shadow, (done 2026-12-03, `c2e1cb7`: fast-spinning parts cast a blurred part shadow through a cylinder tested in the ray shader, behind `-Daetheris.blurredSpinners`, off; dev runs only while on)
  as the eye sees one (the tracer knowing each part's speed and averaging its shadow over a turn), in place of LMP19's
  rule.
- [x] **10. One denoising framework; DLSS Ray Reconstruction as an option** (roadmap item 11) (built 2026-12-03 as batch 14: the shared steadying for the sun, bounce and lamps, `-Daetheris.sharedSteadying`, off, for the owner in motion; Ray Reconstruction's self-test passed, the full integration after the first release)
  - **Now.**
    - Four separate filters with different rules: the sun (3×3 and a 0.12 blend), lamps (3×3 per lamp vote, 0.15),
      bounce (5×5, 0.07) and late rays (3×3, spatial only).
    - Mirror reflections are not denoised.
    - Reprojection uses camera matrices only, so moving entities smear.
  - **Change.**
    - Build one shared temporal accumulation step with variance-guided à-trous filtering (SVGF-style), with a history
      length per pixel and disocclusion detection.
    - Use the existing motion vectors (U2) where they cover entities.
    - Then offer DLSS Ray Reconstruction, listed as "later, not planned" in `docs/architecture/13-upscaling-and-frame-generation.md`,
      through the NGX bridge that already runs DLSS. RR replaces the engine's denoisers when DLSS is on.
  - **Gain.** None by itself. It is what lets items 5, 7 and 8 send fewer rays without visible grain.
  - **Picture.** Changes, so it is a setting. RR in particular changes the look and needs the owner's eye.
  - **RR spike** (2026-12-03, not run on the card): the bridge's ray reconstruction calls (ABI 4; DLSS and frame
    generation as they were), `gfx.vk.RayReconstruction`, `nvngx_dlssd.dll` pinned by hash but in no download box, and a
    self-test behind `-Daetheris.dlssRayReconstruction` (off; it does nothing else). The plan for the whole of it, with
    costs guessed (about +1 to +1.8 ms at 4K for the same rays, paid back only by cutting rays) and what to measure:
    `docs/analysis/2026-12-03-dlss-ray-reconstruction.md`.
  - **Full ray reconstruction and the settings** (2026-12-05, branch `claude/ray-reconstruction-micromaps`, at the
    owner's word; not merged, for the owner's look):
    - The settings screen: **Denoiser** under Ray tracing (Separate, each kind of light on its own filter as before, the
      default; Shared, batch 14's shared steadying, now switchable at any frame, `terrain.SharedSteadying`;
      `-Daetheris.sharedSteadying` still holds it either way), greyed while ray reconstruction runs; **Ray
      Reconstruction** under Upscaling (off by default; needs DLSS, rays and NVIDIA's `nvngx_dlssd.dll`, offered for
      download with the player's consent as DLSS's own is) (`a95224d`).
    - Plan steps 1 and 2: the guides (`upscale/rr_guides.frag`: diffuse albedo, specular albedo by Karis's fit, world
      normals with roughness), ray reconstruction's feature in DLSS's place, the jitter at 32 phases or more
      (`45f3597`); given the camera's own turn and projection, split out of the steady view-projection (`6a0c169`).
    - Plan step 4: while it runs, the sun's, the bounced light's and the lamps' separate passes are built with `RAW`
      and keep nothing from frame to frame (`terrain.RawRays`); the shared steadying stands aside. Built without `RAW`
      every file is as before to the character (`SteadyingTest`) (`6a0c169`).
    - On the card (street, 4K, 67%): in use through both places, 2.8 ms GPU for ray reconstruction, about 98 fps
      against DLSS's 136; the stills standing still match DLSS's (mean difference 0.2 of 255). Its look in motion is
      for the owner. The raw passes compile at its first frame (about 0.3 s, once).
    - Plan step 3 (`529a917`): ray reconstruction reads the float scene's light with its HDR flag, before bloom's glow
      and the fit; bloom gathers and spreads as ever and keeps its glow aside (`bloom/glow_aside.frag`), laid on what ray
      reconstruction made at the window's size with the fit (`util/fit.frag` with `FINISH_LIGHT`), by the place on the
      screen, so it spreads as before (no radius to scale). The particles and hand go through it with the rest, as through
      DLSS (drawing them after would mean reordering the game's own draws; RR's transparency layer is the remedy if they
      smear). `composite.frag` untouched. On the card (4K, 67%): 2.84 ms; street at night 97 fps against DLSS with the
      engine's denoisers 122, the lake 118 against 162; stills match.
    - Plan step 5, the hit distance (`9d237e8`): the tracer's mirrored answers carry how far each ray went (alpha 1 +
      blocks / 8192, which every reader still takes as 1), written into a fourth guide where the ray started from the
      G-buffer's surface; 65504 under water and glass and for the sky. Not done: water's and glass's own guides, leaning
      to the transparent surface with its depth and motion: for a session with the owner and NVIDIA's overlay.
    - Switching it on and off in play (`rr-toggles` in the check): DLSS's feature and ray reconstruction's made in turn,
      no failure, the picture right after.
    - Plan step 6, the ray budget sweep (2026-12-05, street at night and the lake, 4K, 67%, one run each): half the lamps
      (`tracedLampRays=2`) 92 / 113 fps, bounce at one pixel in four 93 / 114, both with faint lamps skipped 93 / 113,
      against ray reconstruction with every ray 97 / 118; DLSS with the engine's denoisers and the same cuts 119 / 156
      against 122 / 162. No gain: at 67% the tracer's whole GPU work is about 1.7 ms of a 10.5 ms frame in the street and
      did not fall with the cuts; the runs' spread (some 4%) is drift. So ray reconstruction is a picture option at about
      +2.2 ms, not a way to the frame budget at this scale; the plan's premise (lamps 4.3 to 6 ms) was measured at native.
      Standing still, the cut picture holds under it; in motion it is for the owner.
- [x] **11. Resampled lamp selection (ReSTIR DI), as a setting** (roadmap item 5) (done 2026-12-03 as LMP8, `-Daetheris.resampledLamps`, off: +18% in the street at night, for the owner's eye)
  - **Now.**
    - Each pixel walks its 8×8 group's lamp list and sends one ray to each lamp it faces (`TS:3824-3979`).
    - The answers are steadied in `trace/lamps.comp`.
    - The lamps cost 4.3–6 ms of the 8.4–8.8 in the street. With no lamp queries at all the frame's rays are still
      4.3 ms, because the per-lamp set-up, picture reads and list walks are done for every listed lamp.
    - RT28 concludes the 4.5 ms aim "cannot be reached with the approved picture by this design".
  - **Change.**
    1. At each pixel, take a few candidate lamps from the group list, weighted by their unshadowed contribution
       (`lampWeight` exists).
    2. Combine them with the pixel's reservoir from last frame, reprojected, and with two or three neighbours' reservoirs,
       checked on depth and normal (resampled importance sampling).
    3. Then send **one or two** shadow rays, where today there are about nine per pixel.
    4. The steadied quantity stays what it is today: the share of the lamps' unshadowed light that arrives. So the
       lighting pass and the lamps' kept pictures (RT27) still work.
  - **Keeping the look.** Use a hybrid rule so the approved picture survives where it is most seen:
    - Each 4-block cell's strongest two or three lamps keep exact rays, as now.
    - The lamps that carry their own colour through glass (RT18, up to three a pixel) keep exact rays.
    - Only the rest, the many faint and overlapping lamps that make up most of the 77 million queries, go through
      reservoirs.
    - The haze's per-lamp bit (`airReach`) needs a per-lamp answer. Feed it from the exact lamps plus the chosen lamp, or
      keep its half-size per-lamp rays.
  - **Gain.** 2.5–4 ms in the street at native (LMP8, reasoned from the query counts). It is the only item that reaches
    the 4.5 ms aim. Smaller at DLSS quality, roughly in proportion to the pixel count.
  - **Effort and risk.** XL and high. It needs a new steadying pass (reservoir validity, the boiling and correlation
    artifacts ReSTIR is known for) and a switch back to exact rays for comparison.
  - **Picture.** Changes: different grain, and settling after lamps move. It is offered as a setting, Lamp Sampling:
    Exact or Resampled, and judged by the owner in motion before it becomes any default.
  - [x] **LMP8** Choosing a few lamps per pixel by weight, with resampling (the ReSTIR family) (Ray tracing; risk High, difficulty High). Effect unproven: reproduce before fixing. (Reproduced 2026-12-03 at 3.4 ms; built in batch 14, `9586aee`, `a174be6`; `-Daetheris.resampledLamps`, off by default, not yet run on the card: see the batch 14 record)
- [x] **12. Spatiotemporal reuse for bounce (ReSTIR GI style)** (roadmap item 8) (settled 2026-12-03: ReSTIR GI not built, the bounce's whole frame rays being about 1.2-1.3 ms; the reuse that pays is the bounce steadying (10b) with Bounced Light Rays at 1 in 2, which item 1's table bounds at under 0.11 ms: for the owner's eye)
  - **Now.**
    - One bounce ray per non-mirror pixel (48 blocks, terrain only), plus up to two sun rays at the hit.
    - A 5×5 gather at stride 2 and a 0.07 blend (`trace/bounce.frag`). RT-A11 notes 75 texel reads a pixel.
    - Bounce costs 1.2–1.4 ms. The only existing knob, Bounced Light Rays 1-in-N, shows as grain.
  - **Change.**
    1. Store each bounce sample (hit point, normal, radiance) in a reservoir.
    2. Reuse it temporally and from neighbours with a validity check, so a ray every second or fourth pixel gives a
       stable result.
    3. Replace the wide gather with a smaller filter on reservoirs.
  - **Gain.** Guessed at half to two thirds of the bounce cost. It also makes lamp bounce affordable later, which the
    engine does not have today.
  - **Picture.** Changes the look of bounce light, so it is a setting. Build it after item 5, so the reservoir code and
    its tests are shared.
  - [x] **RT-A11** Gathering bounced light reads 75 texels a pixel at full size (Shader; risk Low, difficulty Low). Effect unproven: reproduce before fixing. (done 2026-12-03, `c37b429`: the gather in shared memory, `-Daetheris.bounceTile`, off until a still shows it identical; the gather measured 0.24-0.31 ms)
- [x] **13. The other findings that change the picture** (batches 11 to 13: each built or settled, below)
  - [x] **FAR10** The far shadow map is 128 MB that is kept while rays answer for it (Memory; risk Low, difficulty Low) (batch 13, `b1f389c`; `-Daetheris.farShadowRelease`, on by default)
  - [x] **FAR16** How the scheme scales, and the two places it spends more than the picture needs (View distance; risk Medium, difficulty Low) (batch 13, `757e343`; `-Daetheris.farLevelsByHeight`, off by default, reviewed 2026-12-03; part 2, coarser patches for rays, left to O7 at the owner's decision, now O8)
  - [x] **SH10** Medium win: the clouds' pattern is sixteen hashes wherever it is asked, and it never changes (Shader; risk Low, difficulty Medium) (batch 13, `2932053`; `-Daetheris.cloudPattern`, on by default)
  - [x] **SH11** Medium win: the sky is shaded at every pixel and then covered by terrain (Shader; risk Medium, difficulty Medium) (settled in batch 13, `def0ded`: measured no gain; `-Daetheris.skyWhereSeen`, left off)
  - [x] **SH12** Medium win: every pixel of a creature reads fifty scattered places to guess its light level (Shader; risk Low-Med, difficulty Medium) (batch 13, `a919af4`; `-Daetheris.lightAround`, off by default, reviewed 2026-12-03)
  - [x] **LMP12** Forming each lamp's ray does work the answer often does not need (Shader; risk Low, difficulty Low-Med) (batch 11, `0b23651`; `-Daetheris.lampPictureFirst`, on by default)
  - [x] **LMP9** A lamp's picture uses 32 bits a texel for shares known to a forty-eighth (Memory; risk Low, difficulty Low) (batch 11, `6a4cf0a`; on by default, `-Daetheris.lampPictures16=true` for the old)
  - [x] **SH15** Architectural win: the picture is fitted to the screen in the lighting pass, so everything after it works on eight bits of finished colour (Shader; risk High, difficulty High)
  - [x] **SH16** Terrain, water, the haze and bloom are written to eight bits with no grain; only the sky has one (Quality; risk Low, difficulty Low) (batch 12, `ff50d4e`; `-Daetheris.screenGrain`, on by default)
  - [x] **SH17** The half-size light in the air is stretched over the frame without regard to depth (Quality; risk Low, difficulty Low-Med) (batch 12, `e3274bc`, `11d8db8`; `-Daetheris.airByDepth`, on by default at the owner's decision)
  - [x] **SH18** With DLSS or the temporal upscaler on, the engine's grains stand still, so the filter cannot smooth them (Quality; risk Low-Med, difficulty Low) (batch 12, `e9f1c13`, `2e3cef7`; `-Daetheris.movingGrains`, on by default at the owner's decision)
  - [x] **SH19** Far haze is one colour whatever the direction, and its thickness follows the view-distance setting (Quality; risk Medium, difficulty Medium) (batch 13, `5f8f5a8`; `-Daetheris.hazeFromSky`, off by default, reviewed 2026-12-03)
  - [x] **SH20** Normal-mapped smooth surfaces have nothing to stop their highlights sparkling at a distance (Quality; risk Low, difficulty Low) (batch 12, `1b2a646`; `-Daetheris.normalRoughness`, on by default)
  - [x] **SH21** With DLSS off there is no anti-aliasing unless the temporal upscaler is switched on by hand (Quality; risk Low, difficulty Low) (settled in batch 12: not wanted by the owner; the temporal upscaler stays a choice, `temporalUpscaler`)
  - [x] **LMP15** A ninth lamp reaching a cell gives it no light at all (Quality; risk Medium, difficulty Medium) (batch 11, `5f2fc53`; `-Daetheris.crowdedLampsFarRule`, off by default, `d0dfa9b`, reviewed 2026-12-03)
  - [x] **VK9** DLSS can be told which pixels have only the camera's motion (Quality; risk Low, difficulty Low) (batch 12, `9b6a6c1`, `15c1e8b`; `-Daetheris.dlssBiasMask`, on by default, approved by the owner)
  - [x] **INT-11** Creatures that give light are glow squids only (Quality; risk Low, difficulty Low) (dropped light-giving items now light their surroundings: `itemLights`, on by default since 2026-12-03) (batch 13, `899207b`; `-Daetheris.moreCreatureLights`, off by default, reviewed 2026-12-03)

---

## 6. Larger structural work, when the baseline justifies it

- [x] **14. Overlap Vulkan with OpenGL, and fewer hand-overs** (roadmap item 10)
  - **Now.**
    - OpenGL's queue is held for the whole of Vulkan's ray work: 14.4 ms held against 13.8 ms of Vulkan work in the
      street (RT26). In effect the two run one after the other.
    - There are four hand-overs a frame: frame rays, late rays, DLSS and presenting. Each costs about 0.07 ms of CPU, and
      together they cost 0.4–0.7 ms of GPU beyond Vulkan's own work.
    - Each tracer frame begins with an all-commands barrier, because the TLAS, its scratch and the build scratch exist
      once (`TS:1520-1528`).
  - **Change.**
    1. Measure what OpenGL work between the rays' signal and their wait does not depend on the rays. Candidates are the
       light shadow maps, far terrain's shadow map, the blended pass's depth-only gather, translucent sorting and the
       clouds' set-up. Move the `glWaitSemaphoreEXT` to just before the first pass that reads a traced image, and the
       signal to as early as the G-buffer allows.
    2. Fold the late rays into the frame rays' submission where their starts are known in time, or give them their own
       small queue slot, to remove one hand-over (VK5, RT21).
    3. Double-buffer the TLAS and scratch so the start-of-frame barrier can become a precise one.
  - **Gain.** 0.1–0.2 ms per hand-over removed (VK5). The overlap is unknown: it is only as large as the independent
    OpenGL work, which item 0's table will show. This is the engine's form of the generic doc's "async compute". A
    Vulkan compute-only queue would not help on its own, because the OpenGL side is the one waiting.
  - [x] **VK5** Where the hand-over's time goes, and how little of it can be cut from this layer (GPU; risk Medium, difficulty High)
- [x] **15. A top level of its own for far terrain** (roadmap item 12)
  - **Change (RT-A4).** Far patches are instances in the main TLAS under mask `0x20`, which no other ray asks for. Build
    a second, small TLAS for them and bind it to the three far queries.
  - **Gain.** Some part of the 1.0 ms far terrain costs in the rays over the lake, and a smaller main TLAS. The answers
    are the same to the bit.
  - **Effort.** M: one more binding and a second build. A cheap experiment with a clear yes or no.
  - [x] **RT-A4** Far terrain shares the top level with everything else, though no ray ever asks for both (Ray tracing; risk Low, difficulty Medium). Effect unproven: reproduce before fixing.
- [x] **16. Opacity micromaps for quads with holes** (roadmap item 13)
  **Done 2026-12-05: on by default where the card builds them** (`-Daetheris.opacityMicromaps=false` for off). The
  device loss was ours (`usageCountsCount` left at 0); what follows is the history, and the last bullets of "The run
  that was approved" give the fix, the level-6 rule and the final tests.
  **After the first release, at the owner's word (2026-12-03).** What micromaps do: each leaf or plant texture is cut into
  tiny triangles marked solid, clear or edge and handed to the ray-tracing hardware, so a ray meeting a solid or clear
  part is answered without running the shader's alpha test; only the edges still are. Worth it by the forest reading
  (leaves with holes cost up to 1.3 ms of rays in a dense forest, `forest-above` 108 against 134 fps with leaves solid;
  expected back 0.4 to 0.9 ms; nothing in the street). Built behind `-Daetheris.opacityMicromaps` (`3c33ada`, `8160f0d`;
  per atlas sprite, 16 variants for a quad's two triangles; the level 5 in practice, 5,378 of 6,025 regions, 86,051
  micromaps, 21.5 MB, built in 0.5 to 2 s; conservative classing so the picture cannot change). **Held off** (it logs
  and stays off when asked; `-Daetheris.opacityMicromaps.unsafe=true` as well lets it on): on the RTX 5090 the device is
  lost about 2 s after the micromaps are attached and traversed (Vulkan error -4; the driver logs nvlddmkm event 153).
  Fixed on the way: the device lacked VK_KHR_synchronization2, which the extension needs under Vulkan 1.2, and the
  barrier after the build now names the micromap stages (`007cde9`); validation is clean. Ruled out by trial (switches in
  `-Daetheris.omm.debug`, `RayScene.DBG`): the API use (validation clean), synchronisation (a full barrier fails too),
  indices out of range (clamped, still fails), structure and scratch sizes, compaction, the level, the
  unknown-transparent state, the shader's reads of hit data (fails with sun shadows only and no reads). It fails only
  when structures use the non-constant per-region micromaps (built but not attached passes; the three constant ones
  alone pass), and which index bands fail is erratic, not a threshold: corrupt micromap data, something writing over
  their storage, or a driver fault with ray queries and micromaps. A second trigger: confirming hits on lamp rays inside
  the lamp's own block faulted even with all-unknown micromaps. To resume: the `guard` switch on branch `micromaps-wip`
  (`4bd5197`, pushed: is the storage overwritten?); copy the micromap storage back after the build and some
  frames later and compare; give micromaps only to sprites with real holes (most regions count as mixed only through a
  one-texel ring of their neighbours); a newer NVIDIA driver; a minimal repro in TraceSpike. The debug switches come out
  when the fault is found. Trial script used: a dev-game run that waits for the build (`trial.sh` in that session's
  scratchpad, not kept).
  **2026-12-05, more trials, all failed the same way** (device lost about 2 s after the build, error -4, the tracer
  off; switches uncommitted on `claude/ray-reconstruction-micromaps`): `guard` (64 MB before the micromap: nothing
  writes over the start of its storage), `tail` (twice the size and 64 MB after: the card does not read past the size
  it asked for), `noterminate` (no TerminateOnFirstHit anywhere: not the stop at a confirmed hit), `fastbuild` (built
  for a fast build). Read and ruled out in the code: the storage is memory of its own (no shared buffer at offset 0);
  far patches carry no quads with holes (their 8-byte vertices never reach the index job); the plan's data, offsets
  and usage counts agree. A minimal repro (`trace/OmmRepro`, `-Daetheris.devOmmRepro`: one structure of quads with
  holes, random micromaps, a ray query confirming candidates) **hung the whole machine** (black screen, the owner
  had to reset) before it reported. No micromap run without the owner's go-ahead from now on. Driver 621.40.
  **What the hang was (Windows' event log, read 2026-12-05):** every micromap failure that night is the same GPU
  fault, an NVIDIA graphics exception (nvlddmkm event 13, ESR ...0017, the same registers each time, about 35 lines at
  once) and then the driver's reset (event 153). In the game's trials the reset worked after two or three 153s and only
  the Vulkan device was lost. In the repro's run (log `run/logs/2026-12-05-10.log.gz`, ending at 02:20:28 with
  micromaps on, 1.3 s before the fault at 02:20:30) the fault was the same but the reset did not succeed: 153s went on
  for a minute (02:20:30 to 02:21:24, some 40), then nothing until the owner reset at 02:22 (Kernel-Power 41, no
  bugcheck: a hang, not a blue screen). So the repro reproduces the fault itself; what made the recovery fail is not
  known (it ran inside the start-up check, while OpenGL was being set up on the same card, 240 waited 1080p
  dispatches, half the rays starting on the quads, the lamp trigger).

  **2026-12-05, review of the layout against the spec. Nothing was run on the GPU.** The CPU-side layout matches
  `VK_EXT_opacity_micromap` as the current Vulkan spec states it, and it matches the way NVIDIA's own samples lay the
  same structures out. The split the trials found (uniform maps pass, mixed maps lose the device) is what a traversal
  fault in the driver looks like. It is not a "must" the code breaks.
  - **What was checked, and where it matches.**
    - `VkMicromapTriangleEXT` is 8 bytes: `dataOffset` as a uint32, then the level and the format as uint16s
      (`MicromapArray.java:82-86`). The spec describes that exact memory order. The format written is
      `VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT`, whose value is 2, not 0.
    - Four-state texels are two bits each, packed from the low bits of each byte (`OpacityMicromaps.java:169-171` and
      the write at `263-265`). The spec says the same, LSB to MSB. Values are 0 transparent, 1 opaque, 2
      unknown-transparent, 3 unknown-opaque (`OpacityMicromaps.java:55`), which is the spec's table. A level-5 map is
      1024 micro-triangles, 256 bytes (`bytesOf`, `OpacityMicromaps.java:164-166`). NVIDIA's `vk_mini_samples`
      `mm_process.cpp` uses the same size for level 5. (Their allocator uses 2 bytes for level 0 and level 1, where
      this code uses the spec's round-up to one byte. The maps that fault are level 5, where the two sizes are the
      same 256 bytes.)
    - Micro-triangle order is the spec's space-filling curve. `OpacityMicromaps.microIndex` (`141-154`) is the spec's
      integer form of `BarycentricsToSpaceFillingCurveIndex`, and `OpacityMicromapsTest` holds it to the spec's float
      reference for every micro-triangle through level 8.
    - `dataOffset` is `i * bytesOf(level)` (`MicromapArray.java:83`). The spec calls that offset byte-aligned. At
      level 5 the stride is 256, which is also a multiple of 8 bytes. NVIDIA's sample comments that each triangle's
      data starts on a 64-bit boundary; level 5 does.
    - The micromap's usage count is one entry: every micromap, this level, four-state (`MicromapArray.java:91-92`).
      The triangle array has that many entries, all with that level and format. The geometry's usage count is one
      entry: every triangle of that geometry, the same level and format (`RayScene.java:2180-2182`). The spec requires
      that count to equal the number of triangles of that format and level after special-index handling. This code
      never writes the special indices -1..-4 (`VK_OPACITY_MICROMAP_SPECIAL_INDEX_*`). It uses real micromaps 0, 1 and
      2 for the three constants, so a geometry can say "all of my triangles, one level" before the index shader runs
      (`OpacityMicromaps.java:56-61`). That satisfies the count rule.
    - The index buffer is `VK_INDEX_TYPE_UINT32`, stride 4, `baseTriangle` 0 (`RayScene.java:2181-2183`). Stride 4 is a
      multiple of the index size, which is the spec's rule. `baseTriangle` is added to the index value, not used as a
      byte offset into the buffer; 0 means the uint32 stored is the micromap index. The address passed is the first
      index of that geometry (`2178`), and the count is that geometry's triangles only.
    - The micromap struct is chained on the triangle geometry (`RayScene.java:2185`). Holed geometry is
      non-opaque with `NO_DUPLICATE_ANY_HIT` (`2168`). The device enables `VK_EXT_opacity_micromap` and
      synchronization2 (`VulkanDevice.java:644-665`, `730-733`). With the EXT extension enabled, the spec says
      `OpRayQueryProceedKHR` uses micromap data without the shader declaring `OpacityMicromapIdKHR`. The ray shader
      adds `GL_EXT_opacity_micromap` only for the debug flag `ext` (`TracedSun.java:888-889`). That is what the EXT
      rule asks for. The KHR-only rule (the shader must declare the mode, and skipping it is undefined) applies when
      EXT is not enabled.
    - Scratch for the micromap build is rounded up to 256 bytes (`MicromapArray.java:122`). The spec requires a
      multiple of `minAccelerationStructureScratchOffsetAlignment`. 256 meets that when the property is 256 or a
      divisor of it. The storage offset is 0, which is a multiple of the 256 the create-info rule requires. Host
      writes go to host-coherent memory (`VulkanDevice.createBuffer`) and the build is submitted after those writes.
    - The barrier after the index shader uses `VK_ACCESS_SHADER_READ_BIT` into the acceleration-structure build
      (`RayScene.java:2318-2320`). That is the access the spec names for index and vertex reads during a build. A full
      barrier was already tried and the device was still lost, so this is recorded as compliant rather than as the
      cause.
  - **The one place the code does not apply a "must" itself.** `VUID-vkCmdBuildMicromapsEXT-pInfos-07515`: the device
    addresses of the micromap's `data` and `triangleArray` must be multiples of 256. `MicromapArray.java:101-102`
    passes `buffer.deviceAddress()` with no rounding. The spec warns that a buffer's own address is not guaranteed to
    be that aligned and the application rounds it up. Validation on the faulting machine was clean, which means the
    addresses this driver handed back were already multiples of 256. Uniform maps and mixed maps are built from those
    same addresses, so an alignment miss would have failed both. The new probe prints the address modulo 256 before it
    builds anything (`off`), and the mode `aligned` rounds the addresses up, so a later run can settle it on this card
    rather than by the validation result alone.
  - **NVIDIA's samples and notes, read 2026-12-05.** No NVIDIA note was found that says ray queries
    (`rayQueryEXT` in a compute shader) plus non-uniform four-state micromaps fault on Blackwell or on a 621 driver.
    The 621.35 hotfix notes excessive writes to `nvlog.nvlgstg`, not micromaps.
    - `nvpro-samples/vk_mini_samples` `samples/mm_opacity` is a ray-tracing pipeline (`mm_opacity.rgen.glsl`,
      `.rahit.glsl`, `.rchit.glsl`), not a ray query. Its EXT path is the same shape as this engine: uint32 indices,
      stride 4, `baseTriangle` 0, one usage-count entry when every triangle shares a level, two-bit LSB packing,
      `PREFER_FAST_TRACE`. The sample prefers `VK_KHR_opacity_micromap` when the driver offers it and falls back to
      EXT. This game's LWJGL is 3.3.3, which has the EXT types and not the KHR ones, so the engine cannot switch to
      the KHR build path without a binding the game does not ship. The probe prints whether the driver offers the KHR
      name.
    - The Opacity Micromap SDK (`github.com/NVIDIA-RTX/OMM`, samples in `NVIDIA-RTX/OMM-Samples`) bakes maps and
      demonstrates them with DXR 1.2. Its Vulkan helper (`OmmHelperVK.cpp`) fills the same build structs, with a
      256-byte placement alignment for the storage. It is not a ray-query sample.
    - The closest public report is NVIDIA's own RTX Remix toolkit, pull request 12 (open as of this reading): on an
      RTX 5090, building opacity micromaps lost the device (`VK_ERROR_DEVICE_LOST`) seconds later, with an Aftermath
      dump, and their mitigation is to disable micromaps. They describe it as the GPU working set being overrun by
      thousands of small maps. That does not fit this fault. Here the three constant maps in the same array pass, and
      a build that is not attached passes. The loss is on traversal of a non-uniform map, and separately on a lamp ray
      that starts on its own triangle and confirms the hit.
  - **The probe (its runs are below).** `trace/OmmFaultProbe` (left out of the jars, `gradle/dev-only.txt`). Nothing
    in the game calls it. `gradlew ommFaultProbe` does nothing unless `-PommFaultProbeConfirm=yes`. The program then
    refuses to start without `--i-saved-my-work`, which that task adds. One triangle, one dispatch, one wait, then it
    stops. No window. It asks whether an OpenGL context is current, finds none, and takes the discrete card; it does
    not create a context. The device is created with `VK_NV_device_diagnostics_config` (shader debug info, resource
    tracking, automatic checkpoints, shader error reporting) and `VK_NV_device_diagnostic_checkpoints` when the card
    offers them. Checkpoints are set around the build and the dispatch, and on device loss (`Vulkan error -4`) it
    prints the last checkpoint and exits. The shader is compiled with debug line numbers so an Nsight Aftermath dump
    can name a shader line when the fault is in the shader; a fault inside the traversal hardware will still name the
    dispatch. The log is `build/omm-probe-work/omm-fault-probe.log`, flushed on every line.
    The first `off` run (2026-12-05, 10:36) reached the RTX 5090, driver packing 621.40, Vulkan 1.4.357, four-state and
    two-state levels both 12, scratch alignment 128, and then died listing the device's extensions: a few hundred
    260-byte entries on LWJGL's stack (`OmmFaultProbe.offers`). No micromap command had been recorded. The list is
    now taken off the stack, as `VulkanDevice.extensions` already does.
    The same `off` run, after that fix, printed `PASSED off`: the bottom level, the top level and the one ray all waited out,
    one hit and one candidate. The micromap-input address was a multiple of 256, so the 256-byte address rule holds on this card
    without the probe rounding it. `VK_KHR_opacity_micromap` is offered. No micromap was built.
    `constant` then printed `PASSED constant` (10:42) and `opaque` printed `PASSED opaque` (10:45). Both built the three uniform
    maps. The ray that hit in `off` came back with no candidate and no committed hit for the all-unknown map (`0xFF`) and again
    for the all-opaque map (`0x55`). Those two bytes are not clear in the four-state encoding, so the build was not reading them.
    LWJGL's `pUsageCounts` stores the pointer and leaves `usageCountsCount` at 0, and every build and every attach did that
    (`MicromapArray`, `RayScene`, the probe, `OmmRepro`). A count of 0 tells the driver the usage array is absent. The count is
    now set. The 21.5 MB in the log above is the input, not the device micromap. After `usageCountsCount` was set, `opaque` printed `PASSED opaque` (10:53): 1280 bytes on the device, 1 hit, 0 candidates.
    `constant` printed `PASSED constant` (10:53): 1280 bytes, 1 hit, 1 candidate. The uniform maps are read, and the earlier misses
    were the missing count. `mixed` printed `PASSED mixed` (10:54): one non-uniform level-5 map, 1536 bytes, one ray, 1 hit, 1 candidate. No device loss.
    A single mixed ray does not reproduce the fault. `mixed32` printed `PASSED mixed32` (10:54): 1024 rays, 756 hits, 501 candidates.
    The split fits opaque, unknown and clear microtriangles of one mixed map. No device loss.
    `onsurface` printed `PASSED onsurface` (10:56) once the ray started just in front of the triangle and pointed through it, with `NoOpaque`:
    1 hit, 1 candidate, all-unknown map. The first attempt pointed off the triangle and missed without touching the map. None of these
    one-triangle runs lost the device. The earlier device losses were against builds whose `usageCountsCount` was 0.
    Modes, each a separate process: `off` (device and one ray, no micromap built or attached); `constant` (the three
    uniform maps, the triangle on the all-unknown one); `mixed` (those three plus one non-uniform level-5 map, the
    triangle on that map, the ray confirming the hit); `onsurface` (uniform unknown map, the ray starting on the
    triangle with `NoOpaque`, the lamp trigger); `mixed-nocommit` (mixed map, the ray never confirms); `aligned`
    (mixed map with the 256-byte address rounding); `mixed32` (32 by 32 rays in one dispatch, only if a single ray
    comes back clean).
    **Run on 2026-12-05, each passing:** `off`, `constant`, `opaque` (added that day: the triangle on the all-opaque
    map), `mixed`, `mixed32` and `onsurface`. **Not run:** `mixed-nocommit` and `aligned`. Running a mode that builds a
    micromap still needs the owner's go-ahead.
  - **The fault, found 2026-12-05: `usageCountsCount` was 0.** With the count set in `MicromapArray` (the build),
    `RayScene` and `OmmRepro` (the attach), the two runs that used to fail were made again, at the owner's word, in one
    dev game (`gradlew runClient` with `aetheris.devOmmRepro`, `aetheris.opacityMicromaps` and `.unsafe`; output kept
    for now in `build/omm-repro-run.out`). Driver 621.40, as before.
    - **The repro, which had hung the machine, passed every case** (11:02): 8,195 micromaps at level 5 over 16,384
      quads, 240 full-HD dispatches a case. `none` 1067 ms, 760,622 of 2,073,600 rays of the last dispatch meeting a
      quad; `constants` 1063 ms, 549,202; `regions` 1083 ms, 570,235; `regions, no confirm` 546 ms, 0;
      `regions, plain sun rays` 1070 ms, 633,955.
    - **In the game, no device loss.** The owner went on into the check world. Traced shadows came on at 11:03:12 and
      the micromaps were built at 11:03:14 (4,595 of the atlas's 5,082 regions, 73,523 micromaps at level 5, 18,380 kB,
      717 ms). Every earlier trial lost the device about 2 s after that build. This one ran until the owner quit at
      11:05:40, through ray reconstruction at performance, native and quality, and the game closed cleanly.
    - **Still to do before micromaps come off their hold** (see the batch check below for what has been done): find
      why they give back so little; settle the picture from above. The debug switches (`-Daetheris.omm.debug`) and
      the hold itself (`OpacityMicromapSwitch`) are as they were.
    - **The batch check with micromaps off and on, 2026-12-05 (11:08 to 11:38), on `79001d6`.** Four games at
      3840x2160 and 12 chunks (`tools/bench/check.ps1`, results in `run/check-results/`): `omm-off` and `omm-on` at
      lake, forest-above, forest-floor, street-night, street-night-west and street-noon; `omm-off2` at the first
      three, to see how much two games alike differ; `omm-on2` at forest-floor, forest-above, lake in that order.
      - **No device loss in either game with micromaps on,** the street of lamps by night included (the lamp trigger:
        63 traced lamps, their rays starting in the lamps' own blocks). 73,523 micromaps built each time, in 496 and
        1390 ms.
      - **The stall did not come back.** None of the four games went 10 s without a frame, so the 31 s below was a
        first compile of the ray shader with micromaps, kept by the driver since.
      - **Frame rate: little gained, far less than the 0.4 to 0.9 ms expected.** Medians of three runs of 600 frames;
        Vulkan's rays from the report. `omm-on2` visited the places in another order, which by itself moved its
        figures (its forest floor was the first place of the game), so `omm-on` is the like-for-like one.

        | Place | fps off / off2 | fps on / on2 | rays ms off / off2 | rays ms on / on2 |
        |---|---|---|---|---|
        | Lake | 129.3 / 129.2 | 132.7 / 121.5 | 1.45 / 1.47 | 1.24 / 1.20 |
        | Forest from above | 114.6 / 114.9 | 115.3 / 115.4 | 2.63 / 2.67 | 2.61 / 2.45 |
        | Forest floor | 134.6 / 134.4 | 137.0 / 142.8 | 2.59 / 2.57 | 2.46 / 2.13 |
        | Street, night | 87.7 | 87.3 | 3.24 | 3.25 |
        | Street, night, west | 78.5 | 80.0 | 4.47 | 4.50 |
        | Street, noon | 90.1 | 89.6 | 3.18 | 3.19 |

        From above, where leaves with holes cost the most (1.2 ms of rays on 2026-12-03), the like-for-like gain is
        0.02 ms. On the floor it is 0.13 ms and at the lake 0.2 ms (its hills are covered in grass tufts, so it is
        not a control for this). The sun and lamps line barely moves (from above 1.13 to 1.11 ms). Why so little is
        not known; how many micro-triangles are classed unknown, and so still go to the shader, has not been counted.
      - **The picture: the same where the stills can tell, not settled from above.** Forest floor: `omm-on` against
        `omm-off2` differs by 0.01 of 255 (no pixel by more than 16), less than the two games without micromaps
        differ from each other (0.36). The three street stills pass (0.16, 0.47, 1.24). Lake and forest from above
        read 3.2 to 4.1 against 1.2 and 1.8 between the two games without, which is over the bar of 2. At the lake
        that is not leaves: in `omm-on` sections of near terrain were not yet drawn when the still was taken (the lake
        is the first place of the game; `omm-off2` has a smaller hole of the kind), and in `omm-on2` the far shore was
        drawn at another level of detail and the lava at another frame. From above no difference can be seen by eye
        in the crops; the numbers are leaf texels shimmering between games. One pair of games is too few to say what
        two games alike differ by, so this wants the owner's eye, or stills taken in one game.
    - **How the micro-triangles are classed, counted 2026-12-05** (off the card: `OpacityMicromaps.classify` run over
      the game's own 16-texel textures, side by side in a 2048 atlas, all 16 variants; solid / clear / unknown, in
      per cent).

      | Texture | Level 5 (in use) | Level 6 | Level 7 |
      |---|---|---|---|
      | Dark oak leaves | 29 / 1 / 70 | 49 / 13 / 39 | 59 / 21 / 20 |
      | Oak leaves | 25 / 1 / 74 | 45 / 15 / 40 | 56 / 23 / 21 |
      | Birch leaves | 11 / 2 / 87 | 32 / 21 / 47 | 44 / 32 / 25 |
      | Spruce leaves | 15 / 1 / 84 | 37 / 16 / 47 | 49 / 26 / 25 |
      | Short grass | 23 / 15 / 62 | 39 / 29 / 32 | 47 / 37 / 16 |
      | Fern | 15 / 43 / 42 | 25 / 54 / 21 | 30 / 60 / 11 |

      At level 5 a micro-triangle is half a texel, and its box grown by the reach (0.098 of a texel) always crosses a
      texel's edge, so it is settled only where two by two texels agree: seven in ten of a leaf's are left to the
      shader, and almost none are clear (a leaf's holes are single texels). Level 8 counts the same as level 7: what
      is left there is the reach's band round each texel's edge. The level is 5 and not 6 because of `MOST_BYTES`:
      4,595 regions count as mixed (most only through the one-texel ring of their neighbours), and at level 6 their
      16 variants would be 75 MB against the 64 MB allowed. **Which micromap the triangles are in fact given, counted in a dev game (11:43 to 11:47,
      `run/check-results/omm-count`, `-Daetheris.omm.debug=count`: the indices the card wrote, read back a frame
      slot later):** of 23,156,592 triangles of quads with holes in 25,672 structures over lake, forest-above and
      forest-floor, 19,793,190 (85%) were given a region's own micromap and 3,363,402 (15%) the one unknown all
      over; none solid or clear all over, and none left out for want of room (`MICROMAP_INDEX_BYTES`). At the two
      forest places alone 88% were given their own; at the lake 62%. So the triangles do get their micromaps, and
      what holds the gain down is the classing at level 5 above. A reading, not measured: a micro-triangle settled
      solid saves the shader's test at that hit and nothing of the traversal, where the 0.4 to 0.9 ms expected came
      from leaves made solid all over, which stop every ray at the first leaf. Next to try: level 6 or 7 for the
      regions quads with holes use (count as mixed only regions with holes of their own, so the data fits
      `MOST_BYTES`), and the forest places read again.
    - **Level 6 tried, 2026-12-05 (11:55 to 12:12): the gain expected is there.** Two trial switches in
      `-Daetheris.omm.debug`, uncommitted: `ownholes` (a region whose own texels are all solid or all clear, mixed
      only through its neighbours' ring, is given the micromap unknown all over, as without micromaps; 2,781 regions
      are then mapped where 4,595 were, 44,499 micromaps, 44.5 MB) and `finer` (one level more). Two games,
      `omm-l6` (`ownholes`) and `omm-l7` (`ownholes+finer`), at lake, forest-above, forest-floor as `omm-off`. **Both
      were built at level 6:** level 7 for 2,781 regions is 182 MB and `MOST_BYTES` brought it back, so they are two
      readings of one thing. No device loss, no stall.

      | Place | fps off / off2 | fps level 5 | fps level 6, twice | rays ms off / off2 | rays ms level 5 | rays ms level 6, twice |
      |---|---|---|---|---|---|---|
      | Lake | 129.3 / 129.2 | 132.7 | 140.3 / 133.7 | 1.45 / 1.47 | 1.24 | 1.08 / 1.19 |
      | Forest from above | 114.6 / 114.9 | 115.3 | 128.6 / 120.4 | 2.63 / 2.67 | 2.61 | 1.79 / 1.99 |
      | Forest floor | 134.6 / 134.4 | 137.0 | 152.1 / 151.7 | 2.59 / 2.57 | 2.46 | 1.84 / 1.85 |

      Rays: 0.65 to 0.85 ms back from above and 0.73 ms on the floor, where level 5 gave 0.02 and 0.13. The two
      level 6 games differ from above by 8 fps, which is not explained. The picture: forest floor within what two
      games alike differ by (0.17 to 0.51 of 255 against the games without, which differ by 0.36 from each other);
      from above nothing to see by eye, and the numbers cannot tell (the two level 6 games differ by 5.7 from each
      other there). Still for the owner's eye. **Made the rule the same day, at the owner's word:** `ownholes` is
      what `OpacityMicromaps.plan` now does (`RING_ONLY`), both trial switches are out, and `OpacityMicromapsTest`
      holds it (a solid region whose ring is not solid is given the unknown micromap; the level is 6). The whole
      suite passes. **The owner looked (12:11 to 12:16, the check world, micromaps on by the rule with no debug
      switch: 2,781 regions, level 6, 44.5 MB): "Looks the same."** No device loss in that game either. Left: whether level 7 is worth its memory (it would need micromaps for fewer regions, those quads with
      holes in fact use).
    - **The hold lifted, 2026-12-05, at the owner's word.** `OpacityMicromapSwitch` no longer asks for
      `-Daetheris.opacityMicromaps.unsafe` and no longer warns of a lost device: `-Daetheris.opacityMicromaps=true`
      alone switches them on. Still off by default, and where the paragraph at the head of this item says "Held
      off" it is history. What stands between this and a player: the indices' shader and the ray shader's text for
      micromaps are compiled only in a dev run (`ShippedSpirv`), so a released jar asked for them warns and tests
      quads with holes in the ray shader as before; and they have run on one card and driver only (RTX 5090,
      621.40). A card that does not offer `VK_EXT_opacity_micromap` is made its device without them
      (`VulkanDevice.opacityMicromapLevels`). Left as they were: the debug switches (`-Daetheris.omm.debug`), and
      the build that took 6.3 s in the owner's game where the check's took half a second.
    - **On by default, 2026-12-05, at the owner's word ("On where supported").** `OpacityMicromapSwitch` is on
      unless `-Daetheris.opacityMicromaps=false`; a card without `VK_EXT_opacity_micromap` in four states is made
      its device without them, as before. The shaders are now built with the mod (`core.ShippedShaders`: each of
      the six ray shaders with micromaps and without, and the indices' shader; 17 shipped in place of 10, and
      `ClientJarTest` holds the jar to them), so a released jar has them. The debug switches that changed what was
      built or traced are out (`RayScene.DBG`, `MicromapArray`'s, `OpacityMicromaps`', `TracedSun`'s);
      `-Daetheris.omm.debug=count` and `OmmRepro` stay. `micromap_indices.comp` itself is untouched (the
      atmosphere tests hold its text), so its comment "compiled only ... in a dev run" is history.
      **Tested the same day, final code, RTX 5090, driver 621.40:** the suite (1,442 tests, none failing) and the
      jar build; the batch check at six places, off (`omm-final-off`) against on (`omm-final-on`): lake 130.6 to
      133.6 fps, forest-above 116.2 to 119.6, forest-floor 136.1 to 141.6, the three street places within 0.6%;
      stills of forest-floor and the street within the usual noise, lake and forest-above differing as they do
      between any two games (water and leaves moving; the owner's "Looks the same" stands). The gain is less than
      the level-6 trial's (0.3 ms of GPU at forest-floor against 0.65 to 0.85 ms of rays then); games differ by
      that much and it was not chased. Under the validation layer (`omm-final-validation`, three places): 0
      messages. One game of six minutes: three resource reloads, each remaking the micromaps without a fault (328,
      332 and 678 ms; 843 ms at the start, 713 and 1,141 ms in the checks: the 6.3 s of the owner's game did not
      come again and is unexplained), the Nether at two places and back; no device loss. The count of regions
      mapped fell by one a reload (2,781, 2,780, 2,779: not looked into; an animated texture's frame at the moment
      of capture is the guess). Not tested: any other card or driver. Seen in that game and not ours: the menus'
      look for `ProgressScreen` failed on leaving the world after the reloads ("Image is not allocated", a font
      glyph), and the game's own screen was shown.
    - **Seen in the same run:** 31 s without a frame on entering the world (11:02:42 to 11:03:13), the
      render thread in `vkCreateComputePipelines` for the traced sun's pipeline (`TracedSun.pipeline`). Whether that is
      a first compile with the micromap extension on, or happens every time, is not known.
  - **The run that was approved first (kept for the record; all of it has now printed).** Save work. No game running, and no other gradle. Close
    other GPU programs. Optional, and the useful one if `mixed` faults: start Nsight Aftermath Monitor, or Nsight
    Graphics with GPU crash dumps, first, so the dump names the faulting instruction. Then, from the repo:

    `gradlew ommFaultProbe -PommFaultProbeConfirm=yes -PommFaultProbeMode=off`

    `off` creates the device with the extension and traces one ray against a triangle with no micromap. It does not
    call `vkCmdBuildMicromapsEXT`. If that prints `PASSED off`, the next approval to ask for is the same command with
    `ommFaultProbeMode=constant`, and only after that prints `PASSED constant`, `ommFaultProbeMode=mixed`. Stop at the
    first `DEVICE LOST` or hang and keep `build/omm-probe-work/omm-fault-probe.log` and any `.nv-gpudmp` Aftermath
    wrote. Do not chain the three in one sitting past a failure.
  - **Change (LMP7, RT-A6).**
    - Leaves, plants, bars and lanterns are a non-opaque geometry alpha-tested in the shader (`TS:2894-2912`).
    - `VK_EXT_opacity_micromap` lets the card settle fully solid and fully open parts itself. Use one micromap per
      cut-out sprite of the atlas, baked once per resource pack.
    - Use the four-state form, so edge texels still call the shader and the answers do not change.
  - **Gain.** Up to 0.2 ms for the lamps (the project's own `lampMeasure 8` bound). The gain for sun and bounce rays in
    forests is unmeasured, so take a forest reading first.
  - **Also free.** `NO_DUPLICATE_ANY_HIT` is needed for stained glass but not for quads with holes.
  - **The forest reading, 2026-12-03.** A dark forest in the check world (found from the region files' leaves: x -500 to
    -1000, z 0 to -650), at noon: from above (`tp -552.5 110 -40.5 90 35`, canopy filling the view)
    and on the floor under the canopy (`tp -867.5 70 -599.5 90 5`). There is no switch that counts leaves as solid, so
    the game's own one was used: Fast graphics draws leaves in the solid layer, so the tracer gets them as quads
    without holes, met as opaque and never sent to the shader. Two games on `b0cad7e`, one after the other: Fast
    (`graphicsMode:0`), then Fancy as played. At each place far terrain settled, 30 s more, a warm-up bench, `report`,
    two benches of 600 frames, `report`; the means. The lake, which has next to no leaves in view, is the control: it
    read the same in both games, so the difference is the leaves alone.

    | Place | Leaves | fps | GPU ms | Vulkan's work ms | Frame rays ms | Sun maps ms |
    |---|---|---|---|---|---|---|
    | Lake (control) | with holes / solid | 122.9 / 123.5 | 8.15 / 8.12 | 1.89 / 1.87 | 1.34 / 1.33 | 0.17 / 0.17 |
    | Forest from above | with holes / solid | 108.2 / 134.4 | **9.19 / 7.44** | 2.68 / 1.36 | **2.12 / 0.92** | 0.26 / 0.12 |
    | Forest floor | with holes / solid | 131.5 / 148.7 | **7.62 / 6.74** | 2.63 / 1.81 | **2.09 / 1.42** | 0.28 / 0.13 |

    Switched off and on three times in each game (means; Fancy against Fast): traced shadows cost 4.26 against 2.95 ms
    of GPU from above and 4.16 against 3.47 on the floor; bounced light 1.35 against 0.88 from above and 1.42 against
    1.06 on the floor, its rays 0.91 against 0.47 and 0.94 against 0.63 ms.
  - **Verdict: it pays, by RT-A6's own bar.** RT-A6 said to leave it "if the frame's rays there are no dearer than over
    the lake". They are 0.8 ms dearer (2.12 and 2.09 against 1.34 ms), and with the leaves solid the excess is gone
    (0.92 and 1.42). Quads with holes cost the tracer 1.3 ms of Vulkan's work from above and 0.8 on the floor (frame rays
    1.2 and 0.7, sun maps 0.14 and 0.15), 1.75 and 0.9 ms of the whole frame: from above the gap between 108 and 134
    fps. That is far beyond the 0.2 ms bound for the lamps in the street. It is an upper bound for micromaps: solid
    leaves also stop a ray at the first leaf, where with micromaps it still passes through the clear parts, and the
    four-state form still asks the shader at edge texels. So micromaps would get a part of 0.8 to 1.3 ms at 4K in a
    forest, nothing in the street. Worth building, measured at these two places, with batch 9's conditions kept (a
    micromap per distinct texture mapping, "unknown" wherever the shader has a rule of its own, indices from the
    mesher, rebuilt on an atlas change); judged by the forest's frame rays and sun maps lines.
  - [x] **LMP7** Quads with holes could be answered by the acceleration structure itself (opacity micromaps) (Ray tracing; risk Medium, difficulty High)
  - [x] **RT-A6** Leaves and plants are alpha-tested in the ray loop, seven buffer reads and an atlas read a candidate (Ray tracing; risk Medium, difficulty High). Effect unproven: reproduce before fixing. (Reproduced 2026-12-03: in a dense forest at noon quads with holes cost up to 1.2 ms of the frame's rays at 4K; the reading above.)
- [x] **17. Refit the TLAS and the entity sets** (roadmap item 14)
  - **TLAS (RT-A2).**
    - It is built in full every frame with `PREFER_FAST_TRACE`: 0.17–0.20 ms at about 4,400 instances, probably near
      1 ms at 28,000.
    - Refit on frames with no new key and no removal since the last build. `PlacedRun` can report that. Force a full
      build every N frames.
    - Judge it by the frame-rays line, not the TLAS line: `ALLOW_UPDATE` may slow traversal, and 2% of 8 ms is more than
      the saving.
  - **Entity, block-entity and Flywheel sets.** Each is rebuilt in full whenever it changes (`TS:889-909`), at up to
    60,000 quads, often every frame. With `ALLOW_UPDATE`, a frame where only positions changed and the quad count did not
    could be an update.
  - **Gain.** 0.1–0.15 ms at usual view distances, more at 32 chunks. It does not improve the worst frame while streaming.
  - [x] **RT-A2** The top level is built in full every frame: the refit left over from RT25, assessed (Ray tracing; risk Medium, difficulty Medium)
- [x] **18. Precise barriers** (roadmap item 16)
  - **Change.**
    - Every GL compute dispatch issues `glMemoryBarrier(GL_ALL_BARRIER_BITS)` (`Gl46Device.java:305, 323`): about 11
      pyramid levels and 2–10 culling dispatches a frame. Pass the bits the next consumer needs (shader storage, command,
      texture fetch).
    - The VD generic path's all-commands barriers after each dispatch and layout change (`VD:1695-1698`, `VD:2434`)
      can name the real next stage.
  - **Gain.** Small, likely under 0.1 ms, but it is the generic doc's rule and costs little.
- [x] **19. Major findings of the review** (batch 15: TR11 done, SH14 and RT-A9 settled)
  - [x] **TR11** A terrain vertex is 28 bytes, 11 of them the same at all four corners; mesh buffers on the CPU side are left to the collector (Memory; risk Medium, difficulty Med-High)
  - [x] **SH14** (settled 2026-12-03: the layout stays, as the review concludes) Architectural win: the G-buffer's layout, and what is spare in it (Shader; risk High, difficulty High)
  - [x] **RT-A9** One structure and one instance a section: the ray scene's per-frame cost grows with every loaded section (View distance; risk Medium, difficulty High). Effect unproven: reproduce before fixing. (settled in batch 15: measured at a real 32 chunks, the top-level build 0.19 ms against the review's bar of about 1 ms; not built, left in section 7)

---

## 7. Low value now (the roadmap's P3), in rough order

Swept 2026-12-03 by the review's own rule for this section: each was weighed against the code and the measurements
already taken (the batch records, item 1's table, `docs/reviews/2026-12-03-cpu-at-32-chunks.md`) before anything was
built. None pays enough to build now; each is ticked as settled with its reason and figure, and can be opened again if a
later measurement says otherwise.

- [x] **One structure per region of sections (RT-A9)** instead of per section, for long view distances. The per-frame TLAS
  cost grows with every loaded section. (settled 2026-12-03, from batch 15's measurement: at a real 32 chunks, 27,673
  sections in the ray scene, the top-level build is 0.194 ms against 0.106 at 12 chunks and placing structures 0.004 ms,
  against the review's bar of a build near 1 ms; grouping could save 0.1 to 0.2 ms at 32 chunks and nothing at 12. RT-A2
  has since refitted the top level in place on most frames. Not built.)
- [x] **Blended-terrain occlusion.** 327 sections were measured drawn behind a wall (`docs/phases/01c-terrain-drawing-step3.md`).
  (settled 2026-12-03: what those hidden sections cost was measured in the same place at 0.066 ms, and most of that was
  then the calls, since cut: the blended sections are drawn a run of a buffer at a time (change A of the 32-chunk report,
  `9be65a3`), and the whole blended stage is 0.27 ms of CPU at 32 chunks, its gather by region included. Their hidden
  fragments are thrown away by the depth test before shading. Culling them would need the depth pyramid on the GPU with
  an indirect count, in the farthest-first order the blending needs, or a read-back a frame late that can leave out a
  section that shows; the gather it would change is TR4's. Not worth it for well under 0.1 ms.)
- [x] **Far terrain's commands built on the GPU.** `choose` rewrites every command every frame on the CPU, though FR5
  measured commands as nearly free on the GPU. (settled 2026-12-03: far terrain's whole stage was 0.075 ms of CPU at 176
  patches (`docs/phases/15-far-terrain-culling-and-shader.md`), about 0.2 ms at 32 chunks in the 32-chunk report, and its
  commands cost 0.008 ms on the card with every one drawn no times; FAR8 has since taken the waste out of `choose`
  (parents and children held, switches read once, no occlusion buffers while that test is off). Building them on the GPU
  would save part of a tenth of a millisecond for a compute pass, a count buffer and a second path to keep in step.)
- [x] **Compacting hidden Flywheel instances.** Today they are moved off screen in the vertex shader (`flywheel/gbuffer.vert:58-67`).
  (settled 2026-12-03: a part hidden or out of view returns before Flywheel's vertex work, so it costs one read of its
  entry a vertex (`docs/phases/15-flywheel-parts-out-of-sight.md`, which weighed compaction then); compaction would save
  that read for an indirect count a draw, which the engine's device does not offer to foreign code. Listing 2,000
  instances costs 8 µs of CPU. Flywheel's 0.27 ms in item 1's table is all in the frame's rays, which this does not touch.)
- [x] **Moving render-thread CPU work to workers:** far `choose`, light gathering and sorting into cells (`TR:1331-1489`),
  `findBending`, translucent re-sort scans. Also remove the per-frame `System.getProperty` calls and small
  allocations in far terrain and moving structures. (settled 2026-12-03, part by part: far terrain's stage is about
  0.2 ms at 32 chunks, `choose` a part of it (above); choosing lights and sorting them into cells, now
  `terrain.ChosenLights`, runs only when a lit section is stored or released or the camera has moved two blocks, and the
  grid is neither made nor sent again when the choice comes out as before (E19), which is most times: the efficiency
  review put it at 0.2 to 0.4 ms on the frames it ran before that; `findBending` walks only the sections with heat or
  portal marks and needs this frame's jittered matrix; the translucent re-sort scans are TR4's, open on another branch;
  the property reads were TD3 (about 0.003 ms a frame, done but for the live comparing switches TD9 keeps) and the small
  allocations FAR8 and INT-8, both done. What is left would come to about a tenth of a millisecond, and each move to a
  worker hands its result over a frame late or waits for it: not worth the risk. The CPU at 32 chunks is 5.2 to 5.6 ms
  after the report's changes, the rest of it mostly the game's own.)
- [x] **A 20-byte terrain vertex (TR11).** 28 bytes today, 11 of them the same at all four corners. This saves memory and
  bandwidth; the GPU gain is unmeasured. (Done in batch 15 as TR11, `5232010`, `04a6169`: level speed, 199 MB less on the card.)
- [x] **A material ID table and bindless textures on the OpenGL side.** Entities are drawn by vanilla, so the CPU gain is
  small. Worth it later if mirrored rays are to show textured entities instead of each quad's mean colour. (settled
  2026-12-03 as a speed-up: the terrain's draws already bind their atlases once for each draw of runs (`9be65a3`), and the
  two terrain stages are 0.22 ms of CPU at 32 chunks with everything bound in them; entities are vanilla's. It stays a
  means to a picture change, textured entities in mirrors, to be weighed with that change if it is wanted.)
- [x] **A general suballocator in VD.** The tracer's `Slab` already covers the busy path. (settled 2026-12-03: the
  memory made and let go of while playing, the sections' vertices and structures, is `RayScene`'s `Slab`s; the rest of
  `VulkanDevice.createBuffer`'s callers make frame targets, uniforms, read-backs and staging at start, on a resize or when
  a feature is switched, never in a frame. Nothing to gain in frame time.)
- [x] **Skipping vanilla's `SectionCompiler` walk** where its visibility graph and block-entity list are not needed. It
  saves CPU on the mesher threads only. (settled 2026-12-03: change B of the 32-chunk report (`750b63d`) took the game's
  layer walks on the render thread, about 1 ms at 32 chunks (its empty cutout layers 0.43 to 0.50 ms to 0.03, tripwire
  0.20 to 0.02, Veil's layer 0.27 to 0.09); it left `SectionCompiler` itself alone, which runs on the game's section
  workers, not the render thread. Skipping its walk is not neutral: the visibility graph decides the game's list of
  visible sections, which its block entities and change B's walk both read, and the block-entity list is needed wherever
  there are any. No frame-time gain to set against that. What is left of the game's on the render thread is
  `compileSections` (0.37 ms at 32 chunks by JFR; with the game's setup 0.50 ms, 1.08 turning), the half of change B
  the report left out: it could walk only the sections marked dirty, in the same order, by a wrap of its iterator as B
  does, for perhaps 0.2 to 0.3 ms at 32 chunks and nothing at 12; that is its own item, to be checked in the game with
  Sable and Create in view.)

## 8. Technical debt

- [x] **TD7** No licence file; NVIDIA's static library is inside an MIT-labelled jar (Debt; risk Low, difficulty Low). Open: the repository has no LICENSE text though `mod_license=MIT`; the NVIDIA part was cleared by the owner on 2026-12-01
  State: NVIDIA part closed by the owner; LICENSE file still absent
  Checked: The owner had NVIDIA's licence checked on 2026-12-01: the review's reading (from phase 11) was incorrect, and the project is clear to proceed. Left of TD7: the repository has no LICENSE text though `mod_license=MIT`
  Frame time: n/a
- [x] **TD15** Assumptions about Java, LWJGL and the game that a version change will break (Debt; risk Low, difficulty Low)
- [x] **VK13** The scratch-stack work-around does not need `Unsafe` (Debt; risk Low, difficulty Low). Effect unproven: reproduce before fixing.
- [x] **TD19** Reaching into other mods' internals: guarded at run time, but version drift is found only when something throws (Debt; risk Low, difficulty Low)
- [x] **TD13** Test suite: strong on arithmetic, absent on anything that touches a GPU or the game, and fragile in three specific ways (Debt; risk Low, difficulty Low)
- [x] **TD14** The layering tests hold, with four holes worth knowing (Debt; risk Low, difficulty Low)
- [x] **TD12** The six largest classes and where they split (Debt; risk Medium, difficulty High)
- [x] **TR13** The frame is one 3,529-line class held together by byte offsets, texture-unit numbers and some thirty flags (Debt; risk Low-Med, difficulty Medium)
  2026-12-03, the rest of batch 8's part: done, structure only. The texture units named in one place
  (`terrain/TextureUnits`: a class for each shader file that reads textures, each unit named as the shader names its
  sampler, the far lamps', the look table's and the lighting passes' lightmap once for all), and every binding in the
  terrain package gives its unit by name. The shaders keep their numbers, since SceneFloatTest holds the passes' text to
  the character; `TextureUnitsTest` builds every pass with each switch's defines, has the compiler preprocess it, and
  holds every sampler it declares to its name at the shader's unit, no two samplers of a pass to one unit, every kept
  binding below PassBindings' sixteen, and the terrain's storage buffers (the quads' records at `RECORDS_BINDING`) to
  bindings of their own. The motion vectors' views and five flags are `terrain/MotionViews` (`MotionViewsTest`). Every
  number and step is what it was: no change in behaviour.
- [x] **LMP17** One file holds three shaders, a state machine and the tests' arithmetic, tied together by byte offsets (Debt; risk Low, difficulty Medium)
- [x] **TD11** A fifth of the shader text lives in Java strings, including the largest shader in the project (Debt; risk Low, difficulty Medium)
- [x] **TD16** Package dependencies: one clean outside boundary, several cycles inside, and features living in the device package (Debt; risk Low, difficulty Medium)
  2026-12-03, the rest of batch 8's part: done, structure only. The ray tracer is `trace` (TracedSun, RayScene,
  PlacedRun, Refits, the lamps, the opacity micromaps, its shader files, TraceSpike), DLSS is `dlss` (Super Resolution,
  Ray Reconstruction, frame generation, NGX and its native bridge, the files and downloads), presenting is `present`
  (the presenter and its window, generated frames shown and paced); `gfx.vk` keeps the device, its objects, surfaces and
  swapchains, sharing with OpenGL, the shader compiler and shipped SPIR-V, and the start-up checks. NgxBridge moved with
  DLSS, so the bridge's 24 native functions are renamed with its package and the bridge built again (loaded and called
  outside the game; `DlssTest` holds every native method to the bridge's name for it). The micromaps' switch the device
  asks is `gfx.vk.OpacityMicromapSwitch`, the list of shaders shipped compiled `core.ShippedShaders` (the same SPIR-V).
  The cycle: the terrain owns far terrain, so that way holds; the geometry arena and upload ring moved below both
  (`gfx.buffers`), and far terrain knows the tracer as `far.render.FarRayWorld`, which `terrain.SunTracer` extends.
  `PackageLayersTest`: gfx.buffers, devices, then far.render and dlss among the features, terrain and present, trace,
  core; one known use left, gfx.vk and gfx.gl46 sharing memory by design. `LayeringTest` lets trace, dlss and present
  use Vulkan. No change in behaviour.
- [x] **TD18** The integration layer is 28 static-only classes with 115 mutable static field declarations (Debt; risk Medium, difficulty Med-High)
  2026-12-03, the rest of batch 8's part: done, structure only. The captures and the exposure meter keep their state as
  one object each, made anew with its owner as SignTexts' is: what `EntityCapture` and `BlockEntityCapture` took for a
  tracer is a `Taken`, made anew when the capture sees another tracer (by identity, held weakly) and let go of whole when
  the world is left or the rays want nothing; `AutoExposure`'s eye is an `Eye`, made anew with each engine and when it
  stops. The client no longer tells the captures of a new tracer. A new `ReusedShapes`, `CaptureSchedule` (over the same
  `CaptureSchedule.Kept`) and `EyeAdaptation` are each held to do exactly as one forgotten or reset. What is forgotten,
  and when, is as it was: no change in behaviour. (The mixins' static entry points stay, as the review allows.)
- [x] **INT-14** Each setting is written down in four places, and `AetherisClient` holds the frame's whole order in static fields (Debt; risk Low-Med, difficulty Medium)
- [x] **VK10** The start-up checks build a whole second Vulkan device every time the engine switches on (Debt; risk Low, difficulty Low)
- [x] **VK11** The Vulkan device's general compute path serves only the start-up check (Debt; risk Low, difficulty Low)
- [x] **VK14** Two Vulkan devices live side by side, and a third lifetime rule remakes one of them (Debt; risk Medium, difficulty Medium)
- [x] **FAR19** The measuring switches and the unused occlusion path are a third of the patch renderer (Debt; risk Low, difficulty Low)
  Batch 5: taken out. The fourteen measuring switches, the full hand-over programs and the `FAR_LEAN` halves of
  far/terrain.vert and .frag, the order nearest first (the order in use, "old", is the one kept), the shaders' switch
  bits and `setWorldFloor` behind them; and the occlusion test (far/cull.comp, its buffers, slots, read-back and fence,
  `drawFirst`/`drawSecond`, and the renderer's "far first" stage), which nothing else used. `farKeepCovered` (FAR11's)
  stays. PyramidMirror and FarCullMeasurements, among the tests, keep the arithmetic FR1 measured.
- [x] **FAR18** `STATUS_TOO_LARGE` cannot happen, so FS7's test has nothing to test (Debt; risk Low, difficulty Low). This replaces the old FS7 ("a test for `STATUS_TOO_LARGE`").
  Batch 5: made possible. `FarProtocol.MAX_TILE_BYTES` is 256 KiB, under the codec's most (about 1.05 MB), so a stored
  tile can be too large to send; `FarServingTest` serves one and is answered `STATUS_TOO_LARGE`.
- [x] **TR14** For E7: what the streamer can already answer, and two answers that look right and are not (Debt; risk Low, difficulty Low)
- [x] **SH22** The same rules are written out two and three times, and one copy has already drifted into a constant (Debt; risk Low-Med, difficulty Medium)
- [x] **TD17** Shader edits need a full game restart, while comments and the architecture say a reload picks them up (Debt; risk Low, difficulty Low)
- [x] **TD21** Architecture documents and the index describe an engine that was not built (Debt; risk Low, difficulty Low)
- [x] **TD9** Dev tooling and about ninety behaviour switches ship in the release jar (Debt; risk Low, difficulty Medium)
- [x] **TD10** What RT30 leaves behind, measured: the dead code of the lamp rounds is larger than the item suggests (Debt; risk Medium, difficulty Medium)
- [x] **H1** What is left of the housekeeping: the assistant's test world (`run/saves/RT Test`) is on this disk only and (done 2026-12-03: a trimmed copy of the test world; since 2026-12-04, when the repository went public, kept outside it, on another disk, and taken out of the repository's history)
  not in the repository. It holds the street of lights with its gold, water and glass, the glass site, the pool, a
  Nether portal, a line of Create's cogs and 16 torches near -190 200 448, where this list's measurements were taken.
  For the owner to decide where it is kept. (The remote and the old worktrees are done, under TD5; the branch
  `e3-region-culling`, `d28b3d9`, is kept on purpose, see E3 in the phase notes.)

## 9. Before a public release or the server

Not needed for the engine to work. From the old open items.

**Shipping ray tracing and DLSS outside the dev game** (with item 4's B1 and R-V.6):
- [x] **R-V.5** The `Unsafe` scratch stack on other Java versions and launchers: the fallback to OpenGL exists
  (`gfx/vk/LargeStackThread.java:63`, `TracerSwitch.java:35`) but is untested off this machine. See VK13, which removes
  the need for `Unsafe`.

**Far terrain on a server with other players:**
- [x] **FS1** Palette identities in the protocol, so clients recolour map-coloured tiles. `ClientFarCapture.recolour` has no callers.
- [x] **FS2** Coarse-tile generation for remote players (`FarServing.java:577`). Singleplayer is covered by `FarFrontier` and `RoughPass`.
- [x] **FS3** A bandwidth cap across all players; today it is per player only.
- [x] **FS4** Live config reload; limits are read at server start.
- [x] **FS5** A permission node for generation.
- [x] **FS6** Tell the client when a subscription is pruned (`FarServing.prune`, `:240`).
- [x] **FS8** Serving counts a rough tile as held: `FarServing` asks `has` (`:291, :588`); `FarStore.kind()` could tell them apart.
- [x] **FG4** Generation settings configurable. Serving limits are in `FarServerConfig`; `FarGenServer.java:100` still uses `FarGeneration.Settings.defaults()`.
- [x] **FG5** Server-side debounce of changed chunks. The server captures on every save and load; `ServerCapturePending` retries with no quiet period (`QUIET_TICKS = 0`), where the client's `DirtyChunks` waits.

**Other:**
- [x] **E7** Dailies' section counts (R-D.1): no mixin on `hasRenderedAllSections` or `countRenderedSections`. See TR14 for what the streamer can already answer.

## 10. Good to have

None of it is in the way. From the old open items.

**Far terrain refinements:**
- [x] **FR2** Far mountains shading ground within the wide map: the far map is read only beyond it (`lib/lighting.glsl`). (batch 13, `3b3bef1`; `-Daetheris.farShadowsNear`, off by default, reviewed 2026-12-03)
- [x] **FR3** Water and entities read the far shadow map: `FAR_SHADOWS` is defined for `terrain/resolve.frag` only. (batch 13, `39b1bf2`; `-Daetheris.farShadowsWaterEntities`, off by default, reviewed 2026-12-03)
- [x] **FG1** Recapture stored tiles after a resource-pack change (`ClientFarCapture.java`). (batch 13, `d1c6744`, `-Daetheris.farRecaptureOnReload`, on by default; stored tiles 2026-12-03, `f1256b7`, `-Daetheris.farRecolourStored`, on by default)
- [x] **FG2** Biome tint blending: one 4×4×4 cell's biome (`TileBuilder.java`). (batch 13, `d25d654`; `-Daetheris.farTintBlend`, off by default, reviewed 2026-12-03)
- [x] **FG3** Block entities in captured tiles; they fall back to the particle icon. (settled 2026-12-03: built in batch 13, reverted at the owner's decision, `6fee459`: far terrain shows no block entities; blocks drawn by them left out, `3a32837`, `-Daetheris.farBlockEntities=true` keeps them)
- [x] **FT1** Region file compaction; files never shrink. FAR12 is a cheap part of it.
- [x] **FT2** Removing tiles, regions or dimensions, and ageing them out.
- [x] **FT3** Listing the tiles in an area.
- [x] **FT5** The store's cache budget as a setting: `cacheMegabytes` sizes serving's cache, not the store's.
- [x] **FT6** Write throughput flattens between 4 and 8 workers; cause not found. Tile reduction (60 to 90 µs) not profiled.

**Research that closes when its subject is built or tried:**
- [x] **R-1.2** Vanilla core shaders and post chains extracted. (settled 2026-12-03: done in milestone 1C's first step,
  `97c5321`, which reproduced vanilla's terrain shading from the shaders in the client's resources: the lightmap, the
  cutout thresholds, the fog, the face shading (`docs/phases/01c-terrain-drawing-step1.md`). Of the post chains, the
  Fabulous one is set down to Fancy while the engine draws (`048bec3`) and the entity outlines' is sized with the render
  size (U3, `b14e9b9`). Lane B, the other thing it was wanted for, is not planned: see R-9.1.)
- [ ] **R-9.1** Veil's shader rewriting order. Neither built nor tried. It asks in what order Veil's rewriting of the
  game's shaders (its dynamic buffers) and the engine's own patch of the same shaders would run, and whether Veil's
  buffers could be pointed at the engine's G-buffer: a question for lane B only, the game's and other mods' shaders
  writing straight into the G-buffer. The engine patches none of the game's shaders: entities are relit (lighting step
  4) and cast shadows through the game's own renderers (step 7), Flywheel's parts write the G-buffer through the
  engine's own backend (phase 13), and nothing on this list builds lane B. What it would take, should lane B be taken
  up (entities with real materials): read Veil 4.3.2's `DynamicBufferProcessor`, `DynamicBufferShard` and its dynamic
  buffers' `LevelRendererMixin` for the order its processors run in and the outputs they declare, then a spike that
  patches one of the game's entity shaders with Veil's buffers on and off. In no one's way until then.
- [x] **R-9.2** Veil's composite alpha. (settled 2026-12-03: tried in the game. Veil's light pass and its composite
  run over the engine's frame, its copy of the depth working since B4 gave the main target the stencil it needs
  (`6645d04`); E4 (`8365576`) had the engine light Veil's lamps itself, and at the owner's decision of 2026-12-02 (LMP21)
  they stay Veil's, drawn by Veil over the engine's frame, where with the engine's lighting of them off "they all look
  right and steady".)
- [x] **R-10.3** Aeronautics' balloon overlay, and its levitite look, which is lost on sub-levels the engine draws (E5).
  (2026-12-03.) **The balloon overlay**, settled by reading: the question was whether its soft-light composite, at
  Veil's after-solid-blocks stage, should sample the engine's lit scene rather than the colour other mods drew. It
  already does: the engine lights its terrain into the main target in the solid layer, before that stage, and the
  overlay's depth test reads the main depth the engine shares (`ClientBalloonEffectRenderer`, `aeronautics:soft_light`;
  document 08's row saying it gets lane A colour predates the lighting moving there). Not yet seen with the engine on.
  **The levitite look**, built (`dcae65c`), behind `-Daetheris.levititeLook=true`, off by default: the game's sections
  keep Aeronautics' two levitite layers while the engine draws the blocks, so that Aeronautics draws its look over the
  engine's plain model, on ships and on the ground alike; its fluids and other mods' extra geometry stay hollow. What it
  draws counts as another mod's pixels: near the eye the engine relights it, and beyond about 17 blocks (where
  Aeronautics' layer, a hair nearer than the model, is no longer told from the terrain by its depth) it is as
  Aeronautics lit it. (The engine's own mesher puts the two layers into its opaque pass as further copies of the plain
  model, three of each face in the G-buffer and the tracer; harmless to the look, left.) **To look at, with it on**: a
  levitite block on the ground and on a ship standing still (the slow stir of its colour, and no speckling where
  Aeronautics' layer lies over the engine's model); the ship flying (the coloured ghosts trailing it, hidden by what
  stands in front); walking away from it (whether a step in brightness shows at about 17 blocks); a balloon's hot-air
  overlay on the same ship (soft-lit over the lit scene, nothing drawn through the hull). Then off: levitite plain, as
  today.

## 11. Later, by the owner's decision

**O4, the Nether, approved** (the owner, 2026-12-04, in their own game: "Looks good"), after one round of fixes from
their first look (`eac4a8c`: lava falls and the lava top keep their own brightness through the fog at every distance,
never a silhouette or dark patches; netherrack glows faintly, the floor at 60%, never pitch black). Built N1 to N7
(`acec988` to `e91c61f`), behind the Nether Atmosphere setting, on by default at the owner's word (2026-12-04).
Then, the same day, from the owner's atmosphere brief ("the atmosphere currently behaves like a uniform orange fog volume
... the goal is making the environment feel hostile"): the layered atmosphere (`a47064f`, `NetherAtmosphere.LAYERED`):
charcoal and maroon ash darkening into purple-black with distance, lava's light gathered in pools round the lava, smoke
under the roof and over lava seas lit from below, and the air laid over distant lava so a lava sea no longer stands out
of the haze. The lava rule changed with it, at the owner's word: lava darkens with distance through the air and the fog
but always keeps a faint glow (nothing over it within 16 blocks, the air eased in to 48, capped at 0.6; the fog capped at
0.6); lava's surface and colours untouched. Seen in their game ("That's much better") and on by default at their word
(`-Daetheris.netherLayered=false` gives the air as it was). Also that day: glass and water in the Nether lit with its
darkness floor (`8e5cc8d`).

**O4 and O6 brought forward** (the owner, 2026-12-03, after first deferring them): the Nether and the End are built
now from their plans (`docs/analysis/2026-12-03-nether-atmosphere-plan.md`, `...-end-atmosphere-plan.md`), whose
decisions the owner answered the same day (recorded in each plan), each behind its one setting, off until the owner has
seen it.

**Tests at 12 chunks** (the owner, 2026-12-03): the check and the dev tests keep the render distance at 12 (the
check's `view 16` back to `view 12`, which is what every check before `f86a37a` really ran at). Noted, low priority,
not chased: raising the render distance a long way in play (12 to 32 in a test) holds the frame about 15 s while the
game rebuilds (not change D, not VK7: both ruled out by test). Change D is reverted (`10942b3`; branch
`worktree-agent-a004bec0d9ab07d8d` keeps it; about 0.15 ms at 32 chunks standing still).

**After the first release** (the owner, 2026-12-03): opacity micromaps (item 16, LMP7, RT-A6: done 2026-12-05, on by
default where the card builds them; the fault was ours and is fixed, under item 16); full DLSS Ray Reconstruction (the spike passed on the
owner's card; the plan in `docs/analysis/2026-12-03-dlss-ray-reconstruction.md`).


- [x] **O7** A new settings screen. (done: built 2026-12-04 on the branch `claude/settings-screen`
  ([the build notes](analysis/2026-12-04-settings-screen.md)), merged into main at the owner's word (`6ee768d`), in the
  0.9.2 alpha; the owner confirmed it done 2026-12-05. What it left open is O8.) Sections and rows with a line of
  description each, dropdowns, locked rows saying why, the quality slider from Vanilla look to Ray traced with its
  checklist (Ray traced is today's defaults), DLSS presets, the first-launch suggestion by card. The owner, 2026-11-30:
  the old screen "is getting busy"; once all the features are dialled in it is to be redone, and that work comes last.
- [ ] **O8** What O7 left open (split from O7, 2026-12-05). The screen's Target frame rate row is greyed "Not built
  yet", and the slider's positions are first guesses.
  - [ ] **The quality slider's positions** (`integration/settings/QualityPresets.java`), chosen with the owner from a table
    of every feature's cost at each of its settings (item 1 measures it): "when we have finished everything and gone
    through the optimisation pass we can measure everything and decide what the slider does". Settings that belong on
    it: Light Through Glass, Traced Far Terrain, Lamp Rays, Bounced Light Rays, Faint Lamp Rays, Lamp Distance, Portal
    Crossing, far terrain's detail distance, and the picture changes of section 5.
  - [x] **A target frame rate** (a todo at the owner's word, 2026-12-05; built the same night, `d75e2fb`, branch
    `claude/ray-reconstruction-micromaps`): the row Target frame rate under Upscaling (Off, 60, 90, 120, 144, 165, 200,
    240 fps shown; needs an upscaler). With an upscaler in use the render scale steps down its own steps (DLSS 67, 58,
    50; Aetheris's 100, 67, 58, 50) when the frames shown fall 3% short over a second, and back up when the rate scaled
    by the step's pixels would hold the target with 5% to spare; at most one step down every 2 s and up every 5 s,
    never above the player's own scale, which the config keeps (`upscale.FrameRateTarget`). Frame generation's made
    frames count. Nothing else of the picture changes. Unit tested; to be tried in play.
  - [ ] **FAR16's part 2**: coarser far terrain patches for rays, chosen by the slider.
- [x] **FR4** Far terrain's detail distance on the video screen: today only `-Daetheris.farDetail` (`AetherisClient.java:691`). Belongs with O7. (2026-12-04, branch `claude/settings-screen`: the setting `farDetail`, the row Far terrain detail under World, Near 192 / Normal 384 / Far 768 blocks; `-Daetheris.farDetail` still wins when given)
- [x] **O4** Styling the Nether. Built 2026-12-04 (N1 to N7, each its own commit) behind the setting Nether Atmosphere,
  on by default since the owner approved it (2026-12-04, after the fix `eac4a8c`), with a dev switch for each part (`aetheris.netherDark`, `netherHeat`, `netherAir`,
  `netherSmoke`, `netherShimmer`, `netherParticles`, `netherGrade`, all on under the setting; `-Daetheris.netherHeatShown`
  draws the heat volume); with the setting off every shader file is held to its text from before (NetherAtmosphereTest).
  The owner looked and approved ("Looks good"); the constants may still be tuned at their word. Planned
  2026-12-03 from the owner's brief (hot, oppressive, hostile; lighting, air, smoke, heat distortion, particles and grade
  only): [the plan](analysis/2026-12-03-nether-atmosphere-plan.md), with the owner's four decisions of 2026-12-03.
- [x] **O6** Styling the End, as a place: its sky, its light, its ground and islands, the void below (the owner, (built 2026-12-04, E1 to E8, behind the End Atmosphere setting, on by default at the owner's word, 2026-12-04)
  2026-11-30). The End portal (O5) is done, approved, and not part of this. Planned 2026-12-03 from the owner's brief
  (an unstable reality outside space and time, cosmic unease; atmosphere, light, sky, particles and grade only):
  [the plan](analysis/2026-12-03-end-atmosphere-plan.md), steps E1 to E8 behind one setting (light from no direction,
  the air shared with O4's N3, a sky that is not space, a storm over the main island with flashes lighting the pillars,
  haze that hides far islands, the dragon fight, particles). The owner's four decisions answered 2026-12-03 (the storm
  broods after the dragon dies, far terrain kept in the End, flashes cast shadows, thunder with the storm). Built
  2026-12-04, E1 to E8 one commit each, with the thunder, behind the setting End Atmosphere (off by default then; on by default at the owner's word since 2026-12-04, constants still first guesses for them to tune) and a dev
  switch each (`aetheris.endLight`, `endAir`, `endSky`, `endStorm`, `endFlashes` with `endFlashShadows`, `endThunder`,
  `endFarHaze`, `endFight`, `endParticles`); with the setting off every shader file is its text from before
  (EndAtmosphereTest) and the approved looks' files their bytes. Not yet seen in the game: the owner looks at the plan's
  places, and the bench measures it against the 0.8 ms budget.
  - **The owner's first look, 2026-12-04 (evening), and what was changed for it.** On by default at their word. Then:
    - *"the dragon fight effects need dialling down 30%"*: `EndLook.FIGHT_STRENGTH` 0.7 scales everything the fight
      does (charged fog, vortex, turbulence, sparks, and how much wilder the storm gets).
    - *"lightning should only be happening during the dragon fight"*: the storm's bolts, their flashes and their thunder
      only while the dragon's boss bar is shown; the storm itself goes on turning, and its magenta discharges (cloud
      glow, more the wilder it is) are left as they were.
      Then *"needs to average one a minute so it doesn't annoy people"*: `EndStorm` cuts time into minutes with exactly
      one bolt each, struck in the middle four fifths of its minute (never two within twelve seconds).
    - *"You can see where the textures join at 0 ~ 0"* (looking up at the storm from the island's centre): the white
      fractures and magenta discharges took their beat from squares of the storm (70 and 90 blocks), turned about the
      centre, so light ended on straight lines and four squares met at 0, 0; the plasma rivers read noise by the angle,
      which jumps where it comes round. Now the beats' offsets are smooth noise, the rivers' noise is read round a circle,
      and the arms fade out close to the centre instead of meeting in a point (`lib/end_sky.glsl`).
    - Far islands drawn as flat slabs with a ragged fringe under them: far terrain's mesher took a column's lowest run to
      go on down for ever and drew no side towards an empty column, so an island over the void had its top and the
      steps across it alone. Now, in the End (`FarMesher.mesh(tiles, voidBelow)`, from `RendererSettings.end`), the
      lowest run ends at its bottom: undersides, flanks down to the real bottom (towards empty columns of tiles that
      are there), and curtains no lower than the island. Not changed: coarse levels still thin small islands
      (`FarReducer`'s two-of-four rule), and with no rough stand-in in the End (`RoughPass`) ground not yet generated
      is still missing until it is.

---

## Not recommended now, and why

- **Multi-threaded command recording.** OpenGL cannot record on threads. The Vulkan side records a handful of
  dispatches and builds. The CPU cost is in captures and bookkeeping, not recording.
- **Shader binding table work, and Shader Execution Reordering.**
  - The tracer uses ray queries in compute, so there is no SBT.
  - SER (`VK_NV_ray_tracing_invocation_reorder`) needs a ray tracing pipeline: a rewrite of the uber-shader that was
    split in two for register pressure.
  - Revisit only if an Nsight capture shows the glass, mirror and alpha paths diverging badly, and only after item 5,
    which removes most of the divergent per-lamp loop.
- **Path guiding.** It needs multi-bounce path tracing to learn from. The engine traces one sun bounce. Reconsider only
  if a path-traced mode is ever wanted.
- **Mesh shaders and meshlets.** Section culling is 0.012 ms. Terrain vertex cost sits in far terrain, where FR5 already
  took the horizon from 0.51 to 0.32 ms.
- **Region culling, and far-terrain Hi-Z.** Both were built and measured as no gain (E3, FR1). The branch
  `e3-region-culling` is kept for slower cards.
- **BRDF and ALU micro-tuning (Tier 3 of the research doc).** It is not worth chasing until the ray count falls. The
  shader quick wins in item 3 are the exceptions, because each removes whole loops or reads.

---

## Appendix A: the generic recommendations against the engine

Where each recommendation of the research doc stands in Aetheris (2026-12-01, `b21c056`).

| Recommendation (section of the research doc) | State in Aetheris | Evidence | Left to do |
|---|---|---|---|
| §1 Multi-thread everything | Not applicable as written | OpenGL records on one thread. The Vulkan side records a handful of dispatches and builds on the render thread (`TS:1474-1720`). Meshing, far terrain, far lamps and I/O already run on worker pools | Move render-thread CPU work (captures, far `choose`, light sorting) to workers: P3 |
| §1 Pipeline compilation | **Gap** | shaderc runs at run time (`gfx/vk/VulkanShaderCompiler.java`), with no SPIR-V cache. The default frame variant is built mid-frame (`TS:1413-1434`). Variants come from string replacement, with no specialisation constants. The pipeline cache is saved only on close. About 50 GL programs, with no program binary cache | Item 2 (P0) |
| §1 Synchronisation | Partly done | Precise barriers in builds and LampKeeping. But each tracer frame starts with a full all-commands barrier (`TS:1520-1528`), every GL compute dispatch uses `GL_ALL_BARRIER_BITS` (`gfx/gl46/Gl46Device.java:305, 323`), and the generic VD path uses all-commands barriers | Items 10 and 16 |
| §2 Large heaps, suballocation | Done where it matters | The tracer's `Slab` suballocates BLAS and vertex memory (`TS:231-346`). GL terrain uses `GeometryArena` with a free-list allocator. VD otherwise makes one allocation per resource | P3 |
| §2 Memory budget | **Gap** | `VK_EXT_memory_budget` is not used. `MemoryBudget.isOver` exists (`memory/MemoryBudget.java:61`) and is never called | Item 15 |
| §2 (implied) Memory placement (LMP13, widened) | **Likely gap** | Buffers the CPU writes are given the first HOST_VISIBLE\|HOST_COHERENT type (`VD:1146`, `VD:2612-2618`). That includes the section table, which the ray shader reads for every candidate hit (`TS:2932`), and the instances, lights and entity corners (`TS:603-612`, `TS:821`) | Item 1 (P0) |
| §3 Descriptor caching | Done | The tracer's set is made once and rewritten only on resize or atlas change. Per-frame data goes in push constants. The VD compute path caches sets | — |
| §3 Bindless | Done for the rays, not for raster textures | The tracer reads vertices, looks and grids by buffer device address (`TS:2652-2660`). Raster uses the block atlas and two PBR atlases. The material ID field is reused as a tag, and no material table exists | P3 |
| §4 GPU-driven rendering | Done for solid terrain | Compute culling writes indirect commands, and `glMultiDrawElementsIndirectCount` draws them (`cull/sections.comp`, `TR:2040-2052`). Blended terrain, far terrain and moving structures build their commands on the CPU | P3 |
| §12 Frustum culling | Done | GPU for sections; CPU for far patches, parts and structures | — |
| §12 Occlusion culling | Done for solid terrain | True two-phase Hi-Z (`cull/pyramid.comp`, `TR:1797-1830`). Flywheel parts are tested too. Far-terrain Hi-Z was built and measured as a loss (FR1). Region culling measured no gain (E3). Blended terrain and shadow passes have none | P3 |
| §12 Efficient chunk meshing | Mostly done | Own mesher on `cores-2` workers. 28-byte vertex (TR11). Vanilla's `SectionCompiler` still walks every block (`mixin/SectionCompilerMixin.java`). No time cap on taking meshes in (TR5). Section announcements are O(n) (TR3) | Item 4 (P0), TR11 (P3) |
| §5 BLAS and TLAS | Partly done | One compacted BLAS per section (RT19), built from shared memory (RT10). The TLAS is rebuilt in full every frame (`TS:1615-1624`); only changed instances are written (RT25). Entity sets are rebuilt in full whenever they change (`TS:889-909`). Nothing uses `ALLOW_UPDATE` | Items 12 and 14 |
| §6 Shader binding table | Not applicable | Ray queries in compute; no ray tracing pipeline | — |
| §7 Hybrid rendering | Done | Raster G-buffer. Rays for sun, lamps, reflections, one bounce and glass. Raster fallbacks for each, except bounce, which is simply off | — |
| §8–9 ReSTIR / RTXDI | **Gap, the largest** | Each pixel loops over its 8×8 group's lamp list (10–14 lamps) with one ray per lamp (`TS:3824-3979`, `trace/lamps.comp`) | Items 5 and 6 (P1) |
| §8 Temporal accumulation | Partly done | Separate filters per signal: sun (`trace/denoise.frag`), lamps (`trace/lamps.comp`), bounce (`trace/bounce.frag`). Late rays are spatial only. Mirror reflections are not denoised. Reprojection uses the camera only | Items 7, 8 and 11 |
| §10 Path guiding | Not applicable now | Sunlight, one bounce; no multi-bounce paths to guide | — |
| §11 Few shaders, material table | Partly done | The ray side is one uber-shader in two parts. Raster uses about 50 programs with `#define` permutations. Solid and cutout share one G-buffer program with `discard` (`terrain/gbuffer.frag:61, 153`) | Item 9 (P1) |
| §12 Tier 2: async compute | **Gap** | One queue per Vulkan device. OpenGL waits for Vulkan serially (RT26) | Item 10 |
| §12 Tier 2: ray-queried shadows | Done | Sun and lamp shadows are ray queries | — |
| §12 Tier 2: meshlets | Not worth it | Section culling costs 0.012 ms. Vertex cost is in far terrain, already cut by FR5 | — |
| §12 Tier 2: TLAS refitting | Gap | See BLAS and TLAS above | Item 14 |
| §12 Tier 2: SER | Not applicable as built | Needs a ray tracing pipeline (`VK_NV_ray_tracing_invocation_reorder`) | Section 5 |

## Appendix B: the benchmark harness

`tools/bench/bench.ps1 -Label <name> [-Scenes a,b] [-Frames n] [-Repeats n]` runs scenes from fresh copies of the
bench worlds and writes `run/bench-results/<label>.csv`, with RAM and video memory sampled from outside. `waitfarsettled`
(dev remote) waits until far terrain has stopped meshing, generating and changing for 3 seconds. Scenes: the five
(`empty`, `typical`, `lights64`, `longdraw`, `stress`), `dlss` (VK1), `flight` (east at 100 blocks a second at a
32-chunk view, read by 1% low and the worst frame), and the VK8 scenes `rescale`, `rescale-taa`, `rescale-notrace`,
`rescale-gl`, `rescale-plain`. Dev remote tools added on the way: `fly`, `vkmem` (each Vulkan device's open objects),
`sharecheck` (shared images made and freed by variant, on a device of its own).

