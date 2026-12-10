# Renderer review: more frames, the same picture (2026-12-10)

## Context

You asked for a senior-engineer review of the renderer for work that can be removed without changing a pixel. Everything in `docs/analysis/2026-12-09-extra-fps-same-picture.md` is done, so this review looked only for what that plan did not cover. Branch `two-modes` at `86a44843`.

How it was done: three read-only surveys of the code (CPU render thread, the two OpenGL devices and the shaders, the Vulkan side and its hand-overs), then a design pass on the Mac device. I checked the main claims against the code myself. Nothing was built or run, so every gain below is an estimate with its basis stated, and each one names the measurement that would confirm it.

**What approving this plan starts**
1. Save this review as `docs/analysis/2026-12-10-renderer-review.md`.
2. Take a fresh baseline on the PC (the tree holds no figures newer than 2026-12-05).
3. Build the PC quick-win batch (section 6), one item a commit, one test session for the batch at 12 chunks.

The Mac items are listed for your Mac session and are not started here. Say so if you want them built on the PC behind `-Daetheris.gl41=true` for you to measure.

## 1. The honest summary

- **PC, native 4K, street at night: there is very little left.** The frame is GPU-bound at 11 to 13 ms, and about 5 ms of that is rays. The exact work I found adds up to roughly 0.2 to 0.5 ms there, which is 78 fps becoming 80 or 81. No look-neutral change reaches 200 fps at native 4K. That target is met by DLSS and frame generation, or by picture changes you have already weighed (resampled lamps, +18%).
- **The ceiling on the PC is the design.** OpenGL and Vulkan run one after the other on the card (RT26 measured OpenGL's queue held for 14.4 ms against 13.8 ms of Vulkan work), across two Vulkan devices and four to five submits a frame. Item 14 and VK5 already found how little of that can be cut from this layer. Only a renderer on one API removes it, and Minecraft 1.21.1 does not allow one.
- **The Mac has the large gains.** The frame there is bound by the lighting pass's cost per pixel (56 fps lit against 250 fps with the pass writing base colour alone). The single biggest finding of this review is that the cheapest lighting variant is never used while the built-in PBR pack is on, and the measured gap is 80 against 114 fps.
- **CPU work matters only where the CPU is the limit**: 1080p, 32 chunks, DLSS at low render scales, and near the 200 fps target. At native 4K in the street it buys no frames at all.
- **Several findings only help a still camera** (caching the blended gather and far terrain's draw list between frames). They would improve the benches and not play. I recommend against building them.

## 2. Mac, OpenGL 4.1 (GPU-bound in the lighting pass)

### M1. The whole screen counts as "may bend" whenever any texture's specular map glows
- **Issue.** `TerrainRenderer.findBending` (`:1979-2012`) calls the portal region the whole screen while `specularGlows` is true. The built-in SPBR pack ships 924 specular maps, so the `NOTHING_BENDS` lighting variant from `86a44843` is not reached in normal play.
- **Impact.** High. GPU, fragment cost. The commit's own figures: dry land at Low is 80 fps with the grade on and 114 fps with it off, about 3.7 ms a frame.
- **Why.** Apple's compiler does not drop blocks no pixel takes. The bend code in `terrain/resolve.frag:267-295` runs on every pixel unless the variant without it is drawn.
- **Fix.** Narrow the region; add no variant. `material/AtlasFill.java:64-80` already tests exactly the texels a quad can read. Add a second bitmap for "a texel of 252 or more", grow `Bending`'s portal box only for quads that have one, and fall back to the whole screen with a Flywheel guest present or a mesh older than the atlas build. First measure the prize: force the nothing-bent program with the grade on in a view with no portal.
- **Risk.** Medium. A glowing value in `terrain/gbuffer.frag` that can reach 0.988 by another route would be missed; every `glows` assignment has to be read first. A stale mesh after an atlas rebuild must take the fallback.
- **Gain.** Up to the measured bound: 80 to 114 fps at Low in views with no portal and no glowing quad. Less at Medium and High, where other passes weigh more.

### M2. The debug layers and "lighting off" are compiled into the programs that never show them
- **Issue.** `resolve.frag:358-399` and `:529-533`, and `forward.frag:128-131`, sit behind `uDebug`. The chain holds a third inlined `sceneReflection`, `sunArrives` and the lamp shadow loops.
- **Impact.** Medium, unmeasured. GPU.
- **Why.** As M1. The float-scene programs are drawn only when lighting is on and no layer is shown (`TerrainRenderer.sceneFloat`, `:1466-1469`), so those blocks can never be taken in them.
- **Fix.** Build the float-scene programs with one more define on the 4.1 device. No selection logic and no extra program.
- **Risk.** Low. The 4.6 shader text is untouched; the snapshot tests need the new name in their pattern.
- **Gain.** Unknown until cut-tested. The three blocks the commit cut were worth 6, 5 and 1.5 ms, so 0.5 to 2 ms is plausible and nothing is also possible.

### M3. More blocks that could be compiled out, chosen by a mask of what is absent
- **Issue.** Far water (`resolve.frag:148-187`), the under-water blocks (`lookSubmerged()` in resolve, forward and volumetric) and the far shadow map (`lib/lighting.glsl:361-398`) are all switched by uniforms.
- **Impact.** Medium. Far water was measured at about 1.5 ms; far terrain is off below the Medium preset, so that is the Low preset's to gain.
- **Fix.** A bitmask of parts proved absent this frame, with programs built lazily. A program built without set S is exact for any frame whose absent set contains S; draw with the built program whose S is the largest subset. The full program always exists, so a part appearing never waits. Cut-test each block first and write no selection for one that shows nothing.
- **Risk.** Medium to high. Up to 144 forms if built eagerly, so lazy building is required. Two separately compiled programs are not guaranteed to round alike: check each new form in the frame (draw both from one G-buffer, count differing pixels with a query, expect none).
- **Gain.** About 1.5 ms at Low from far water. The rest unmeasured.
- **Not worth a variant:** far lamps, the rift, fall foam, the far handover. Their absence cannot be proved cheaply or they are a few operations.

### M4. Driver traffic on the 4.1 device
All of this lives inside the 4 ms "250 fps" frame, so it is worth tenths, not a doubling. Build it against call counters.

| | Issue | Where | Fix | Risk |
|---|---|---|---|---|
| a | Each state scope asks the driver 58 questions (24 plus 2 for each of 17 texture units), about 25 scopes a frame, and allocates a direct buffer each time | `Gl41Device.java:978-1064`, `:1002` | Save a unit only when the device first binds it in the scope; then give the 4.1 device the game's state record as the 4.6 device has (`HostStateRecord`, moved to `gfx/api`) | First step none. Second brings the 4.6 device's accepted exposure to other mods' state |
| b | The vertex layout remembers one vertex buffer, so each mesh buffer in each pass costs a query, two binds and fourteen attribute calls | `Gl41Device.java:881-937` | A vertex array per (layout, vertex buffer), freed when the buffer closes | Low; a leak if close is not wired |
| c | Programs that read the base instance (blended terrain, every moving-structure pass) do a full bind and unbind of everything for every run | `Gl41Device.java:1448-1451`, `GfxDevice.java:243-257` | Handle the case in `drawIndexedIndirectRuns` with one begin and end round all runs | None: same draws, same order |
| d | Draw commands are uploaded to a GPU buffer nothing reads, at six sites, plus `countsZero` every frame | `TerrainRenderer.java:2168`, `:3035`, `:1761`; `MovingStructures.java:845`; `FarTerrainRenderer.java:1340`; `FarShadowMap.java:231`; `PreparedText.java:348` | `GfxDevice.createCommandBuffer`, defaulting to `createBuffer`; the 4.1 device keeps it in memory only | None |
| e | Textures and samplers rebound on every draw with no check | `Gl41Device.java:1119-1125`, `:824-838` | A record of what the device bound, inside a scope only | The one item here that can break rendering. Last, behind a check mode, only if the counters say binds matter |

- **Gain.** My estimate is 0.3 to 1.5 ms of CPU a frame for a to d together. It is unmeasured. Apple's driver has surprised before (`glGetTexImage` cost 14.7 ms a frame until `ccc6b6e5`).

### M5. Moving structures split the G-buffer pass in two
- **Issue.** `TerrainRenderer.drawOpaque` draws terrain and far terrain into the G-buffer, then the shadow maps, then structures and the Flywheel guest into the G-buffer again (`:1787`, `:1828-1841`).
- **Impact.** Only with Create, Sable or Flywheel in view. On a tile-based GPU the five colour targets and depth (24 bytes a pixel) are stored and loaded again round the shadow passes.
- **Fix.** On the 4.1 device draw structures and guest straight after far terrain. The design pass found this exact: the shadow passes read no G-buffer layer, and the 4.6 path with a tracer already uses this order.
- **Risk.** Low.
- **Gain.** Estimated 0.3 to 1 ms on an M5 in a Create world. Nothing elsewhere.

### Checked and refused on the Mac
- **Clearing all five G-buffer targets** to spare the tile load is not exact. `resolve.frag:268-269`, `util/fit.frag:55-67`, `foreign/take_back.frag:35`, `lib/nether.glsl:126-128`, `end/far_haze.frag:59` and `sky/air_over.frag:77` read the light or normal layer where terrain did not write this frame.
- **Early depth in the 4.1 shadow shader** (`Glsl41` strips `depth_greater`): no exact fix found.

## 3. Shaders, both devices

### S1. Lava and the End portal are fully lit, and the result is thrown away
- **Issue.** `surfaceLight` in `lib/lighting.glsl:987-1121` works out the sun (8 to 16 shadow taps), the lightmap, up to 8 lamps a cell with 4 shadow taps each, far lamps and the mirrored surroundings. At `:1103-1118` a lava or End portal pixel then returns its own colour and sets `shine` to zero. `resolve.frag:469-479` has also searched the screen for a reflection that only feeds what was discarded.
- **Impact.** Medium in the Nether, where lava seas fill the view and every lava pixel has the most lamps a cell can hold. None in the Overworld. GPU.
- **Fix.** Move both tests to the top of `surfaceLight`; lift the same test above the reflection in the resolve. I checked the one global written before the return (`farShadowNormal`): nothing reads it afterwards.
- **Risk.** Low to medium. Confirm `directBlockLight` and `sunArrives` write no other global a caller reads. Check a lava shoreline still: an early return changes which pixels of a 2 by 2 block run the texture reads beside it.
- **Gain.** Estimated 0.3 to 1 ms at 4K over a lava sea on the PC. More on the Mac, where the lighting pass is the frame.

### S2. Water's surface seen from below is lit, mirrored and then replaced
- **Issue.** `terrain/forward.frag` runs `surfaceLight` (`:349`), `sceneReflection` (up to 18 steps and 5 refining), `surroundings`, the mirror mix and fall foam. For a water surface seen from below while submerged it then writes `skin` at `:515-541`, which uses only the normal, the line of sight and uniforms.
- **Impact.** Low to medium, only while diving and looking up. GPU.
- **Fix.** Return the `skin` result straight after the last write to `normal`, before the foam and the lighting.
- **Risk.** Low. The early return must sit after every write to what `skin` reads.
- **Gain.** Most of the blended pass's cost for those pixels. Estimated 0.2 to 0.6 ms under water at 4K.

### S3. The light in the air works out each lamp's sight line at every pixel
- **Issue.** `sky/volumetric.frag:115-136` (`lampInSight`) multiplies each lamp's position by the view-projection and fetches 5 depth texels at places that depend only on the lamp, for every half-size pixel.
- **Impact.** Low to medium where lamps are in the air's reach with rays off: the Mac always, the PC in OpenGL mode.
- **Fix.** A one-pixel-a-lamp pass run with the same shader arithmetic, read by the air pass.
- **Risk.** Medium. It costs a texture unit, and the Mac allows 16. A value worked out in another program may round differently, so it wants the in-frame check of M3.
- **Gain.** Estimated 0.1 to 0.5 ms in a street of lamps. Measure the air pass first.

## 4. PC: Vulkan, DLSS and the hand-overs

### V1. DLSS's picture is copied once more than needed when motion blur is off
- **Issue.** `upscale/Upscaler.dlssOutput` (`:314-334`) copies the RGBA16F output into `finished`. With blur off its only reader is `quantise`, which could read DLSS's output directly.
- **Impact.** Low. GPU bandwidth: one full-window RGBA16F copy.
- **Fix.** Hand `quantise` the output texture when no pass finishes the picture in place.
- **Risk.** Low. The portal crossing and frame generation read `finished` too; check each reader.
- **Gain.** Estimated 0.08 to 0.15 ms at 4K with DLSS on.

### V2. Each upscaler pass saves and restores all 17 texture units
- **Issue.** `Upscaler.java` opens a full `preserveState()` scope at nine sites, up to seven a frame on the DLSS and frame-generation path. Each asks the driver about 44 questions and allocates a direct buffer (`Gl46Device.java:464`). The passes bind 1 to 7 units.
- **Impact.** Low. CPU and driver synchronisation.
- **Fix.** `preserveState(int unitCount)` already exists (`Gl46Device.java:748`); the exposure meter and the text use it. Pass each pass's real count, and reuse one buffer for the colour mask.
- **Risk.** Low.
- **Gain.** Estimated 0.05 to 0.2 ms of CPU. `MEASURE_SCOPES` (`Gl46Device.java:763`) will give the real number.

### V3. Frame generation makes OpenGL wait for Vulkan mid-frame, with nothing flushed first
- **Issue.** `VulkanPresenter.generationInputs` (`:730-739`) and the present path (`:333`) wait on `vulkanDone` with no `glFlush` before. By RT26 the driver holds everything queued since the last flush behind that wait. The inputs are single pictures, so OpenGL must wait for last frame's evaluation before it may overwrite them.
- **Impact.** Unknown, frame generation only. A synchronisation stall and added latency.
- **Fix.** Step 1: flush before each wait, as `awaitRays` does. Step 2: a set of inputs per output set (`SETS = 2` exists), which removes the wait.
- **Risk.** Step 1 low. Step 2 medium: about 100 to 150 MB more at 4K, and the lifetime rules fixed in `de9045f5` must hold for both sets.
- **Gain.** Unmeasured. Time it with `WholeFrame` round both waits before building step 2.

### V4. Small exact savings on the Vulkan side
| Issue | Where | Fix | Gain (estimate) |
|---|---|---|---|
| The late rays' group count comes from the image's made size, not the frame's. After the render size shrinks, the groups beyond the frame are still visited every frame, and a pixel that once held a mirrored late ray can be traced again from stale numbers | `trace/late.comp:39-44,78` | Take the count from the frame's size | Under 0.05 ms, and only after a shrink. The survey reported this as large; reading `traced_light.comp:1014-1031` showed most stale pixels leave at once |
| `dlss_pack.frag` and `rr_guides.frag` fill whole made-size targets and write zeros beyond the render size | `integration/DlssUpscaling.java:431-438,485-497` | `drawFullscreenWithin` | Under 0.1 ms, only while render size is below made size |
| The shapes' structures are built one set at a time, 4 or 5 calls with a barrier between, because every set's scratch starts at offset 0 | `trace/RayScene.java:1250-1289,1416-1426` | A scratch offset per set, one build call | 0.02 to 0.1 ms of Vulkan time |
| The shared device allocates and frees a command buffer every DLSS frame | `gfx/vk/VulkanDevice.java:1965-2005` | A ring per slot, as the tracer has | Microseconds |
| Two all-commands barriers and a layout change there and back round every NGX evaluation | `dlss/Dlss.java:535-582`, `RayReconstruction.java:340-389`, `FrameGeneration.java:202-240` | Keep inputs in one layout; name the stages | Microseconds |
| A padded group looks up its lamps before it finds it has no pixel | `vk/traced_light.comp` (`framePixel`) | Test first | Small |

### Checked and refused on the PC
- **Letting the tracer's builds start before OpenGL's signal** by narrowing the submit's wait stage (`TracedSun.java:1207-1210`): the section builds read mesh memory OpenGL has just written, so they must wait. Not safe.

## 5. CPU, render thread

| | Issue | Where | When it costs | Fix | Gain (estimate) |
|---|---|---|---|---|---|
| C1 | The lights' version rises whenever a section with lights is stored, even with the same lights. One torch re-meshes 27 sections. Each rise makes `ChosenLights` walk and sort again and `FarLamps` gather again | `TerrainStreamer.java:576-579,765-766` | While chunks load or blocks change | Compare old and new arrays before the rise | 0.05 to 0.3 ms on those frames; steadier loading |
| C2 | The block-entity capture walks 1,089 chunks, makes new lists and sorts with boxed numbers every tick | `integration/BlockEntityCapture.java:174-217` | 20 times a second | Skip when the chunk set and counts are unchanged | A frame-time spike removed; measure in a base |
| C3 | A direct buffer is allocated in every state scope on both devices | `Gl46Device.java:464`, `Gl41Device.java:1002` | 25 or more a frame | One reused buffer | Microseconds, and native memory no longer waiting on the collector |
| C4 | Garbage on the frame path: one entry object per element in five `long2ObjectEntrySet()` loops, a run and a binding object per draw, a view and a matrix per pass, arrays per DLSS evaluation, boxed sets in `LampKeeping.record` | `TerrainStreamer.java:335,358,445,451,714`; `TerrainRenderer.java:2073-2090`; `AetherisClient.java:508`; `Dlss.java:535-582` | Every frame | `fastIterator`, objects kept per block | No milliseconds; fewer collector pauses |
| C5 | Per-quad allocations in the meshers: `new float[6]` twice a quad in `TerrainVertex`, `new int[6]` per glass block, boxed map keys per water block | `mesh/TerrainVertex.java:295,303`; `McTerrainSource`; `ShoreDistance`, `WaterFlow` | Chunk building | Scratch arrays per worker, fastutil maps | Faster chunk loading; profile allocations while flying to size it |
| C6 | The dirty queue makes three arrays a frame and walks every entry when the camera changes section | `terrain/DirtyQueue.java:85-171` | While loading | Keep the arrays; walk in steps | Small |
| C7 | Water contact and waterfall spray walk the entity list themselves | `WaterContact.java:138`, `WaterfallSpray.java:523` | Each tick | Use `FrameEntities` | Small |
| C8 | About 20 system properties are read again every frame | `AetherisClient.java:506,533`, `LampKeeping.java`, `TracedSun.java:828,836` and others | Every frame | `static final` | Microseconds. Tidiness, not speed |

**Recommended against:** keeping the blended gather (`TerrainRenderer.java:1699,3298-3313`) and far terrain's draw list (`FarTerrainRenderer.java:1273-1347`) between frames. Each is 0.2 to 0.4 ms at 32 chunks and is saved only while the camera does not move.

## 6. Roadmap

Ranked inside each band by gain for the effort.

**Quick wins (under a day each)**
| | Item | For |
|---|---|---|
| 1 | Baseline: the 4K five scenes, the 32-chunk water test, and scope timing with `MEASURE_SCOPES` | Everything after |
| 2 | S1 lava and End portal return first | Both devices |
| 3 | S2 water from below returns first | Both devices |
| 4 | V1 no extra DLSS copy; V2 upscaler scopes by unit count; C3 one buffer | PC |
| 5 | V3 step 1, a flush before the two waits | PC, frame generation |
| 6 | C1 lights' version only on a real change | Both |
| 7 | V4's first two rows (late-ray count, pack passes within the render size) | PC |
| 8 | M2 no debug layers in the float-scene programs; M4d commands kept in memory; M4c one begin and end | Mac |
| 9 | C8, C4 tidying | Both |

**Medium (1 to 7 days)**
- M1 the portal region narrowed. The largest single gain in this review.
- M4a and M4b, state scopes and vertex arrays on the 4.1 device; M5 structures before shadows.
- V3 step 2, frame generation's inputs per set, if step 1's timing shows the wait is real.
- C2 block-entity capture; C5 mesher allocations; V4's shapes build.
- S3 lamp sight lines, if the air pass's time justifies it.

**Major (1 to 4 weeks)**
- M3 the mask of absent parts, with lazily built programs and the in-frame equality check.

**Architecture (a month or more)**
- **Lighting by class of pixel.** The lighting pass is one very large shader, and a frame-wide proof that a block is absent is a blunt tool (M1 exists because one glowing texel anywhere switched it on for the whole screen). Marking pixels by class and drawing a lean program for each would make the cost follow what is on screen. It is the lasting answer for the Mac. It needs a spike first: the 16-texture limit, and whether separately compiled programs round alike.
- **Meshes as quad records.** A quad is about 96 bytes today (four 20-byte corners and a 16-byte record). Corners made in the vertex shader from one record would cut mesh memory and upload by more than half with the same picture. Worth it for memory and streaming, mostly on the Mac. Greedy meshing is not exact with light stored per corner and is out.
- **One API.** The OpenGL and Vulkan split is the PC's ceiling. It can only change with a port to a version of the game that has a Vulkan renderer.

## 7. How the first batch is checked

- `gradlew test` after each commit. The 4.6 shader snapshot tests (`SceneFloatTest`, `NetherAtmosphereTest`, `EndAtmosphereTest`) and `TextureLimit41Test` must hold.
- One dev game for the batch (`runClientWorld`, restarted for shader changes, 12 chunks). Stills before and after at the usual places, plus a Nether lava sea and its shoreline for S1 and a dive looking up for S2. The house bar: mean difference within 2 of 255.
- The dev remote's `bench` and `report` on the five 4K scenes before and after, with the stage lines for the lighting pass, the blended pass and the upscaler. A gain that does not show in a stage line is not claimed.
- Frame generation on and off for V3, with a resize while it is on.
- Under Khronos's validation layer once for the Vulkan rows.
- The game left running for your look at the end of the batch.
