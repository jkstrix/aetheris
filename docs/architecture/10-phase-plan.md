# Phase plan and research register

> **Status (2026-12-02).** The phase plan as it was made, and kept as the record of it. Phase 8 (Distant Horizons) and
> research items R-8.1 to R-8.3 will not be done: Distant Horizons was taken out on 2026-11-29 and far terrain is the
> engine's own ([14](14-own-far-terrain.md)). The decision below of the same day, "Distant Horizons supplies data only",
> was itself replaced by 14. The phases' own reports are in `docs/phases/`; what is open is in the [engineering work list](../engineering-work-list.md),
> which replaced the register's open items.

Supplement to the ten deliverables: what each phase builds, how it is accepted, and what is still unknown.

## 1. Phases

Every phase ends with a report in `docs/phases/NN-name.md` containing: architectural decisions, compatibility report, performance analysis, test and debugging notes, risks remaining, technical debt introduced, compatibility concerns, and future improvements.

| Phase | Builds | Accepted when |
|---|---|---|
| 1 Core foundation | `gfx` device (OpenGL 4.6), render graph, memory budgets and allocators, shader preprocessor and program cache, profiler and overlay, config and the vanilla switch, incompatible-mod policy, frame hooks, section tracking, mesher, geometry arena, GPU-driven terrain into the G-buffer, lane A resolve with vanilla-equivalent lighting | Terrain is drawn by the engine and looks like vanilla; the switch returns to vanilla with no residue; entities, block entities, particles and GUI are correct; unit tests pass |
| 2 PBR materials | Material table, resource format, companion atlases, automatic PBR loading, tangents, lane B capture for vanilla core shaders | A PBR resource pack shows normal, roughness, metallic and emissive response on blocks; entities reach the G-buffer |
| 3 Modern lighting | HDR scene, exposure, tonemap, clustered deferred lighting, sun and moon, occupancy and radiance volumes, screen-space indirect, ambient occlusion | Day and night cycle is physically lit; emissive blocks light their surroundings |
| 4 Shadows | Cascaded shadow maps, soft filtering, contact shadows, coloured translucent shadows, entity shadows, dynamic resolution | Stable shadows while turning and moving; entities cast |
| 5 Reflections | Screen-space reflections, probes, voxel fallback, planar water reflection | Metals and water reflect on-screen and off-screen scene |
| 6 Water | Own water pass: refraction, absorption, caustics, waves, underwater fog and lighting, rain interaction | Water is convincing above and below the surface |
| 7 Atmospherics | Physical sky, volumetric fog and god rays, volumetric clouds, weather lighting, height fog, haze | Vanilla sky, fog and clouds are fully replaced |
| 8 Distant Horizons | LOD G-buffer, unified resolve, LOD shadows, seam cross-fade | The transition between near and LOD terrain cannot be picked out |
| 9 Flight Goggles Compat | Veil light list in the clustered pass, emitter-coloured volume, coloured occlusion and bounce | Lamps light terrain with their colour, flicker and warm-up; reference scene matches |
| 10 Create and Aeronautics | Renderable worlds for sub-levels and contraptions, engine Flywheel backend, structure-local shadows | Moving structures cast, receive, reflect and stay stable |
| 11 Performance | Measured optimisation against the targets | Targets met or the gap explained with measurements |
| 12 Debugging and validation | Validation scenes, benchmark suite, state verification, documentation | Full compatibility matrix run and recorded |

### Reference PBR pack for phase 2 (chosen by the project owner, 2026-11-28)

Phase 2 is developed and judged against **Prime's HD Textures FREE [32x]** (Modrinth project `primes-hd-textures`, by prime_mods), which lists Minecraft 1.21.1 and describes itself as having complete PBR support.

- Its licence is all rights reserved. It is used as local test content only: never bundled with the mod, copied into the repository, or redistributed.
- It is installed locally in the Modrinth profile "Create Me", under `resourcepacks/Prime's HD Textures (32x).zip`. Its file list was read there on 2026-11-28; nothing was copied.
- Layout: the LabPBR suffix convention the loader already plans for. Of about 1,475 block PNGs, 450 are `_n` normal maps and 415 are `_s` specular maps; entities have 33 `_n` maps and items 61. Pack format 34 (Minecraft 1.21).
- It also carries 270 files of OptiFine connected textures (`assets/minecraft/optifine/ctm`, with their own `_n` maps) and a few `lambdabettergrass` files. Aetheris reads neither format, so those blocks will show their plain, unconnected texture. Whether to support connected textures is a decision for phase 2.
- Channel contents were read from a handful of its 32×32 maps on 2026-11-28 and match LabPBR 1.3:

  | Map | Channel | Holds | Evidence |
  |---|---|---|---|
  | `_n` | R, G | Normal, centred on 128 | Averages of 127 to 128 on stone, gold and oak planks |
  | `_n` | B | Ambient occlusion, 255 for none | 231 to 254 |
  | `_n` | A | Height, 255 for the surface | 225 to 255 |
  | `_s` | R | Smoothness | Stone averages 35, gold block 223 |
  | `_s` | G | Reflectance; 230 and above name a metal | Stone and oak planks are 10 and 11 (about 4%); gold block is exactly 231, LabPBR's code for gold |
  | `_s` | B | Porosity up to 64, subsurface scattering above | Stone 0 to 36; diamond block 123 to 255 |
  | `_s` | A | Emission, 255 for none | 255 on every map read |

- Coverage is partial: `iron_block` and `glowstone` have no textures in the pack at all, and fall back to vanilla's.

### Held and carried lights (requirement added 2026-11-28, scheduled with phase 3)

Requested by the project owner: a held torch or other light-emitting item lights up the area around the player, and can also raise real in-game light levels. The second part is expected to need a server-side helper, and must be possible to switch off.

It is two features with different owners.

| Part | What it is | Where it runs | Notes |
|---|---|---|---|
| Seen light | A moving light at the holder's hand, shaded by the clustered lighting pass like any other light, with shadows and colour | Client only, inside Aetheris | Colour and strength come from the emitter data for the block the item places (architecture 04, section 6), so a soul torch is blue and a Flight Goggles Compat lamp keeps its dye. Applies to every visible player and entity holding a light, and to dropped light items. Works on any server, including vanilla ones |
| Game light | The world's actual block light level rises near the holder, so it affects what the game does with light: mob spawning, crop growth, what other players see without Aetheris | Server | Needs a server-side helper, because block light is server-authoritative. Aetheris is client-only today, so this is either a small companion server mod or a server half of this mod. Has its own on/off switch, set by the server |

Design points to settle before building (none decided yet):

- How the server raises light: the options are invisible light blocks that follow the holder, or a hook in the server's light engine. They differ in cost, in how they behave when the holder moves fast, and in what other mods see.
- Whether seen light and game light can disagree. With game light on, the client would get the light twice (once from the engine's own moving light, once from the changed block light) unless one suppresses the other.
- What happens on a server without the helper: seen light still works; game light is simply absent. The client must be able to tell which case it is in.
- Scope of holders: main hand and off hand, other players, mobs, dropped items, items on Create contraptions and in the hands of deployers.
- Underwater behaviour (vanilla torches don't burn underwater) and which items count as lights, which should be data-driven.
- Interaction with Dailies recordings, which replay packets: game light changes would be in the recording; seen light would be recomputed at playback.

### Aetheris's own video settings screen (requirement added 2026-11-28)

The project owner wants a replacement for the game's video settings screen, holding the engine's settings: ray tracing, DLSS and other upscaling, and the rest.

- The Video Settings button always opens Aetheris's screen, whether the engine is on or off, because the engine's on/off switch is on it. The game's own screen is one button away from it.
- The screen keeps the vanilla settings that still mean something under the engine (resolution, fullscreen, VSync, frame limit, render distance, GUI scale, brightness and others) and leaves out graphics mode and chunk-update priority, which are reached through the game's own screen.
- Engine settings are grouped: engine, lighting, materials, ray tracing and upscaling, system. A feature that is not built yet is listed greyed out as "Not built yet", so the screen shows where it will be; it stores nothing.
- First version built 2026-11-28 (`integration.AetherisVideoScreen`, swapped in on `ScreenEvent.Opening`): engine on/off, overlay, terrain lighting, texture relief with its depth and shadows, video memory, GPU labels. R-S.1's first half is resolved by it; the DLSS half stays open.
- Every setting is stored in `aetheris-client.toml` and takes effect without a restart where the engine allows.
- Scheduled directly after phase 3 step 1 (sun and parallax), starting with the settings that already exist: engine on/off, engine lighting, parallax, overlay, VRAM budget.

Research needed before building (R-S.1): how the game opens its video settings and which NeoForge event lets a mod replace a screen as it opens, read from the sources, not assumed; and what DLSS needs (it depends on the Vulkan track, and NVIDIA's licence terms for redistribution must be read before anything is shipped).

### Entity shadows and reflections (decisions by the project owner, 2026-11-28)

- *(Built 2026-11-29 without the shader work this item expected: see docs/phases/03-lighting-step7-entity-shadows.md.)* **Entity shadows are to be true shapes, not bounding boxes.** Offered both; the owner chose true shapes. That means entities drawn into the shadow maps by the game's own entity renderers, which needs the lane B work on the game's entity shaders and so research item R-9.1 (Veil rewrites the same shaders). Until then entities cast only the game's round patch. The shadow maps will have to be redrawn when entities in them move.
- **Polished metal is to look like the owner's reference**: real reflections of nearby blocks. The stand-in reflection of sky, horizon and ground (phase 3 step 4) is the first part; screen-space reflections from the previous frame are the second; ray-traced reflections on the Vulkan track are the end state.
- **Daylight shade must not be harsh.** The fill that stands for sky and bounced light is a constant until global illumination is built; the owner has twice asked for it brighter.

### Light sources and their shadows (decision by the project owner, 2026-11-29)

- Torches, lanterns, lava and the like become real lights to the engine (a position, a colour, a reach), so their light has a direction: it shows the normal maps and gives highlights. The game's block-light level stays the measure of how much light arrives, so levels stay at vanilla's, which the owner approved as the baseline on 2026-11-29.
- **Their shadows are drawn with shadow maps on the OpenGL path whenever ray tracing is off**, and by ray tracing when it is on. The owner's words: "We should do opengl path if raytracing is off". The shadow-map version is built first, for the nearest few lights, the number being a setting.
- Order agreed: light sources, then their shadows, then true-shape entity shadows, screen-space reflections, shore-aware waves, the engine's own sky.

### Far terrain is drawn by the engine; Distant Horizons supplies data only (decision by the project owner, 2026-11-29)

Supersedes, for far terrain, the brief's "work alongside Distant Horizons' rendering". The owner's words: "Instead of working with distant horizons can we extend the terrain ourselves?" and, offered the choice, "I like the idea of using DHs data, lets start on that".

- The engine draws distant terrain itself, with its own lighting, haze, shadows and water.
- When Distant Horizons is installed it is the source of that terrain's data (its terrain data API, verified to exist: `IDhApiTerrainDataRepo`), and its own drawing is switched off while the engine is on.
- The data source is pluggable: the engine's own record of chunks the player has seen is to follow, so far terrain does not depend on Distant Horizons being installed. Generating unexplored terrain itself is not planned.
- Design: docs/architecture/06b-far-terrain-from-distant-horizons.md (written, then replaced by 14 the same day). Distant Horizons is not in the development environment, so it must be added before anything can be seen working.

### To do, asked for by the project owner

- **Motion blur for fast-moving things** (2026-11-29, looking at a Create windmill turning at full speed: "when things move fast like this we need motion blur"). It needs to know how far each pixel moved since the last frame. The camera's own movement is known already (last frame's view is kept for reflections); terrain does not move; what does move is drawn by other renderers (Create's contraptions through Flywheel, entities by the game), which give the engine no motion. Two ways: blur by the difference between this frame's and last frame's picture where depth says something moved (approximate, works for anything), or have those renderers write motion (exact; for Flywheel that is the engine's own Flywheel backend, already planned). The owner's Dailies mod records frame by frame, so the blur must depend on game time, not on how long a frame took (requirement D10).
- **Frame-rate target: 200 frames a second at 3840×2160** with features on (2026-11-29). Measured there and reported against that, not against vanilla.

### Phase 1 milestones

Phase 1 is large, so it is delivered in three milestones, each runnable.

| Milestone | Contents |
|---|---|
| 1A Foundation | Project, mod entry, config, engine controller and mode switch, incompatible-mod policy, capability check, `gfx` API and OpenGL 4.6 device, render graph, memory budgets and allocators, shader preprocessor, profiler, statistics, debug overlay, unit tests |
| 1B Terrain data | Section tracker, snapshotting, mesher with NeoForge model extensions, vertex packing, geometry arena, staging ring, upload scheduler |
| 1C Terrain drawing | Hollow vanilla terrain, G-buffer pass with shared depth, compute culling, multi-draw indirect, lane A resolve, state restore, runtime self-checks |

### Vulkan track

Added 2026-11-28 by decision of the project owner (architecture 00, section 9.1). It runs beside the numbered phases and does not replace them: every phase still works on OpenGL alone.

| Step | Builds | Accepted when |
|---|---|---|
| V0 Feasibility spike (done 2026-11-28, passed; cost not yet measured) | `lwjgl-vulkan` 3.3.3 shipped in the mod; a Vulkan device created inside the game; one image allocated in Vulkan, imported into OpenGL, written by one API and read by the other, with semaphore synchronisation; a report of the ray tracing extensions the device offers | The round trip works in the dev client and its frame cost is measured. If it fails, the track stops here and the reason is recorded |
| V1 Vulkan device (done 2026-11-30) | Done: `gfx.vk.VulkanDevice` with ray tracing switched on, shared colour and depth images, shared buffers, shared semaphores, run-time GLSL to SPIR-V (`VulkanShaderCompiler`), a compute dispatch, and the OpenGL counterparts in `gfx.gl46.Gl46Sharing`; all exercised by `integration.CrossApiCheck` each time the engine switches on. Second part (2026-11-30, `docs/phases/09-vulkan-device.md`): the device owns and names everything made on it, reports what is left open when it closes, builds each pipeline once through a pipeline cache kept between runs, and the tracer lives on one for as long as traced shadows are on. Third part (2026-11-30, `docs/phases/09-vulkan-device-compute.md`): it is one of the engine's devices for computing (`gfx.api.ComputeDevice`, which `GfxDevice` extends), the same compute shader source runs on both, and a render graph pass names the device it runs on, with textures shared and the work handed over between them (`gfx.api.DeviceLink`). Accepted: `integration.CrossApiCheck` runs two passes in all four placements on the card at every start. It is not a `GfxDevice`, by decision: the drawing device stays OpenGL | The render graph can place a pass on either device |
| Trace spike (done 2026-11-29, passed) | `gfx.vk.TraceSpike`, on request: 3.5 million triangles of stepped ground as 4,096 bottom-level structures and one top-level, rays for every pixel of a 3840 by 2160 shared image by ray queries. Results and limits: `docs/phases/06-vulkan-trace-spike.md` | Building, rebuilding and tracing are measured against the 5 ms frame: 0.3 ms for eight sections, 0.2 ms for the top level, 0.4 to 0.5 ms for two rays a pixel. Opaque ground only |
| V2 Acceleration structures | Bottom-level structures per section from the shared geometry arena, top-level structure over renderable worlds with their transforms | Structures track block changes and moving structures within the frame budget |
| V3 Traced lighting | Hardware provider for the tracing interface: reflections, shadows, global illumination, ambient occlusion, with denoising | Replaces the screen-space and voxel providers where available, with no visual regressions elsewhere |
| V4 Upscaling and frame generation | Planned 2026-11-30 in `13-upscaling-and-frame-generation.md`: jitter, motion vectors, render size apart from output size, the engine's own temporal upscaler, a native bridge to NVIDIA's NGX for DLSS, and presenting through a Vulkan swapchain for frame generation | Stage by stage, as that document says |

V0 is done before milestone 1C, because 1C creates the G-buffer and geometry arena, and whether those are allocated as shared memory from the start depends on V0's result.

## 2. Research register

Items that are not known well enough to implement. Each blocks only the work named. Per the project rules, nothing is implemented against a guess: the item is resolved first.

| Id | Unknown | Blocks | How it will be resolved |
|---|---|---|---|
| R-1.1 | Resolved 2026-11-28: yes. `ClientHooks.gatherAdditionalRenderers` and `addAdditionalGeometry` are public and are called by the engine's mesher | — | — |
| R-1.2 | Vanilla core shader GLSL and post-chain JSON were not in the analysed sources | Lane B capture (phase 2), exact vanilla-equivalent lighting (1C) | Extract `assets/minecraft/shaders` from the client resources jar already on disk |
| R-1.3 | Resolved 2026-11-28: not needed. The mesher runs Minecraft's own tessellation, so its ambient occlusion is used as is | — | — |
| R-1.4 | Resolved 2026-11-28: not needed, for the same reason: `BlockRenderDispatcher.renderLiquid` is called directly | — | — |
| R-8.1 | Whether Distant Horizons' far-fade and anti-aliasing passes are neutralised by a colour mask when an override framebuffer is bound | Choosing mixin versus API-only for those passes | Run with Distant Horizons and capture a frame |
| R-8.2 | Effect of Distant Horizons' `CameraZoom` update when `renderSectionLayer` is re-entered with shadow matrices | LOD shadow casting route (8a or 8b) | Runtime test |
| R-8.3 | Depth range actually stored by Distant Horizons without `glClipControl` (derived as [0.5, 1], not observed) | Only relevant if its own depth texture is ever read; the design uses the engine's depth | Frame capture |
| R-9.1 | Order and output locations when Veil's shader rewriting and the engine's lane B patch apply to the same vanilla shader; whether Veil's dynamic buffer binding can target the engine's G-buffer | Lane B for vanilla shaders when Veil is present | Read `DynamicBufferProcessor`, `DynamicBufferShard`, and Veil's dynamic buffer `LevelRendererMixin`; then a runtime test |
| R-9.2 | Alpha written by Veil's `veil:core/composite` blit onto the main target | Composite of Veil light in the foreign layer | Read the pipeline JSON and shader; frame capture |
| R-9.3 | How the Colorful Lighting mod stores and exposes coloured light (source not available locally) | Behaviour when Colorful Lighting is installed | Obtain the mod and analyse it |
| R-10.1 | Send rate of Sable pose snapshots and the thread TCP packet handlers run on | Tuning of pose history only | Read `SubLevelTrackingSystem` and Veil's packet context |
| R-10.2 | Exact point at which to suppress Create's own structure draw for a contraption the engine has meshed, on the backend-off path | Stage 1 for contraptions without the engine's Flywheel backend | Read `ContraptionEntityRenderer.render` in full |
| R-10.3 | Whether Aeronautics' balloon overlay should sample the resolved scene | Balloon overlay appearance | Read its post pipeline; runtime comparison |
| R-11.1 | Real GPU and CPU cost of every pass | All performance claims | Benchmark mode |
| R-11.2 | Whether sub-pixel jitter can be applied to the projection every mod uses without visible side effects | Temporal anti-aliasing and temporal upscaling | Runtime test with the full mod set |
| R-V.1 | Resolved 2026-11-28: yes to all, on an RTX 5090 with driver 621.40. A shared RGBA8 image round-trips in both directions. Only tested on this one machine | — | — |
| R-V.4 | Resolved 2026-11-28: depth images and buffers share, and semaphores replace waiting. On the one machine tested | — | — |
| R-V.6 | Whether the Vulkan binding and the shader compiler (with its native library) load from a built mod jar in a normal launcher, not only in the dev client where they sit on the game's classpath. Jar-in-jar packaging of a library with a natives classifier is untested | Shipping the Vulkan side to players | Build the jar and run it in a launcher profile |
| R-V.5 | Whether the scratch-stack workaround for constructing a `VkInstance` holds on other Java versions and launchers (it uses `sun.misc.Unsafe`) | Vulkan on players' machines | Test on the launchers players use; fall back to OpenGL-only when it fails |
| R-D.1 | How to make `LevelRenderer.hasRenderedAllSections()` and `countRenderedSections()` reflect the engine's meshing state once vanilla sections are hollow (Dailies waits on them before each exported frame) | Dailies exports under milestone 1C | Read both methods and their callers |
| R-V.2 | Partly resolved 2026-11-28: with trivial work each side, a round trip costs 0.071 ms of CPU time and at most about 0.2 ms on the GPU. Not yet measured with real passes or full-size images | Which passes are worth moving | Re-measure in step V2 |
| R-V.3 | Resolved 2026-11-30 (`13-upscaling-and-frame-generation.md`, section 1): DLSS runs on the mod's Vulkan device through a native bridge of the mod's own; NVIDIA's files are not shipped with the mod; frame generation of either kind needs the frame presented through a Vulkan swapchain | — | — |
| R-2.1 | Resolved 2026-11-28: the reference pack follows LabPBR 1.3, confirmed from channel statistics of its maps (table under "Reference PBR pack") | — | — |
| R-L.1 | How a server can raise block light near a moving holder cheaply and without visible artefacts, and how existing dynamic-light mods that affect real light levels do it | The game-light half of held lights (phase 3) | Read the server light engine (`LevelLightEngine`, `BlockLightEngine`) and vanilla's `minecraft:light` block; decide with the owner between light blocks and a light-engine hook |
| R-X.1 | Sodium, Embeddium and Oculus internals | Nothing: they are incompatible by policy | Not needed |

## 3. Technical debt accepted in the design

| Debt | Why accepted | Removal |
|---|---|---|
| Vanilla still walks every section to collect block entities and visibility | Entity rendering and occlusion depend on it (constraint C3) | Not planned; the tessellation, which is the expensive part, is skipped |
| Sub-levels are meshed twice (Sable and engine) | Keeps Simulated's and Aeronautics' own views working | Revisit with measurements in phase 11 |
| Lane A exists at all | It is what makes unknown mods safe | Permanent by design; its share shrinks as lane B grows |
| Foreign translucents are layer-ordered against engine translucents | Per-pixel ordering needs depth from renderers that do not write it | Partial refinement in phase 6 |
| Mixins into Distant Horizons and Sable internals | No public API for shadow passes or sub-level mesh ownership | Replace with API if either mod adds one |
| Spatial anti-aliasing only, until jitter is proven | Jitter touches every mod's projection | R-11.2 |
