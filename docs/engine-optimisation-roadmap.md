# Engine optimisation roadmap

Date: 2026-12-01. Written against `main` at `b21c056` (after VK3 and VK4). This document is a plan: no
code was changed and nothing was measured for it.

It takes the generic Vulkan and RTX research summary in [engine-optimisation-reccomendations.md](engine-optimisation-reccomendations.md),
checks each recommendation against the engine as it is, and turns what is left into a ranked list of improvements.
Every entry cites the code and the ids that already track it: findings of the
[engineering review](reviews/2026-12-01-engineering-review.md) (LMP8, RT-A5, VK12, ...) and [open items](open-items.md)
(RT30, O7, B1, ...).

Java paths are under `src/main/java/com/comedymonkey/aetheris/`, shaders under `src/main/resources/assets/aetheris/shaders/`.
`TS` is `gfx/vk/TracedSun.java`, `VD` is `gfx/vk/VulkanDevice.java`, `TR` is `terrain/TerrainRenderer.java`.

---

## 1. How to read it

**The basis is the owner's worst case** (open-items, 2026-11-30): native 3840x2160, no DLSS, no frame generation,
every feature at its highest, in a heavy scene. In practice that is the street of lights at night: 63 traced lamps,
gold floor, water and stained glass. The 200 fps target is a 5 ms frame.

The figures this plan is weighed against, all measured on the RTX 5090 and quoted from `open-items.md` (RT24, RT27,
RT28, O7) and `docs/phases/15-culling-the-lights.md`:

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

**The two kinds of change.** The look is approved, and traced features must stay switchable without changing that
look. So every item is marked:

- **Neutral**: the picture stays the same to within noise. These can be done straight away.
- **Changes**: different grain, settling or edges. These are built as settings and offered as positions of the quality
  slider (O7). They are not made the default unless the owner passes them on stills and in motion.

**Scoring.**

- **Gain**: estimated ms saved at the worst case, or the effect on frame pacing, memory or shipping.
- **Confidence**: *measured* (a project figure bounds it), *reasoned* (from query counts or code), or *guess*.
- **Effort**: S (a day or less), M (a few days), L (a week or two), XL (more).
- **Risk**: of a regression in picture or stability.
- **Priority**: P0 to P3. It comes roughly from gain × confidence ÷ effort. P0 also holds anything that blocks
  shipping, causes visible hitches, or would make other measurements wrong.

Estimates are per scene and **must not be added together**. Several items reduce the same rays: items 5, 6 and the
review's LMP4 all thin out lamp queries.

---

## 2. Scorecard: the generic recommendations against the engine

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

---

## 3. The ranked list

| # | Priority | Item | Gain at the worst case | Confidence | Effort | Risk | Picture | Ids |
|---|---|---|---|---|---|---|---|---|
| 0 | P0 | A baseline table at the worst case | Makes every other figure trustworthy; feeds O7 | — | S | none | neutral | O7, RT28 |
| 1 | P0 | Put host-written ray data in video memory | Unknown; could be large in hit-heavy scenes | guess | S | low | neutral | LMP13 (widened) |
| 2 | P0 | SPIR-V at build time, pipelines built before they are needed | Removes hitches; unblocks shipping | reasoned | M | low | neutral | VK12, B1, R-V.6 |
| 3 | P0 | Picture-neutral ray and shader quick wins | 0.2–0.6 ms together | reasoned | S each | low | neutral | LMP5, RT-A3, LMP11, LMP14, SH4 |
| 4 | P0 | Spikes while moving | Tens of ms of spikes per chunk of travel at 32 chunks | reasoned | S–M | low | neutral | TR3, TR5 |
| 5 | P1 | Resampled lamp selection (ReSTIR DI) as a setting | 2.5–4 ms in the street | reasoned | XL | high | changes | LMP8 |
| 6 | P1 | Faint lamps asked in turn | 1–1.5 ms (overlaps 5) | reasoned | M | medium | changes slightly | LMP6, LMP4, SH13, RT30 |
| 7 | P1 | Settled sun pixels skip the edge ray | 0.3–0.7 ms by day | reasoned | M | medium | changes in motion | RT-A5 |
| 8 | P1 | Spatiotemporal reuse for bounce | About 0.6–0.8 of 1.2–1.4 ms | guess | L | medium | changes | RT-A11 |
| 9 | P1 | Early-Z for solid terrain, draw order, back faces | 0.1–0.4 ms at 4K | reasoned | S–M | low | neutral | TR6, TR7 |
| 10 | P2 | Overlap Vulkan with OpenGL; fewer hand-overs | 0.1–0.2 ms per hand-over removed; overlap unknown | measured / guess | M–L | medium | neutral | VK5, RT26, RT21 |
| 11 | P2 | One denoising framework; DLSS Ray Reconstruction as an option | Enables fewer rays in 5, 7 and 8 | guess | L | medium | changes | — |
| 12 | P2 | A top level of its own for far terrain | Part of 1.0 ms | guess | M | low | neutral | RT-A4 |
| 13 | P2 | Opacity micromaps for quads with holes | Up to 0.2 ms for lamps; forests unmeasured | measured bound | L | medium | neutral | LMP7, RT-A6 |
| 14 | P2 | Refit the TLAS and the entity sets | 0.1–0.15 ms; more at 32 chunks | reasoned | M | medium | neutral | RT-A2, RT25 |
| 15 | P2 | Memory budget, and the targets nothing reads | Avoids paging cliffs; about 600 MB | reasoned | M | low | neutral | TR9, FAR10, RT-A7, RT-A8, VK8 |
| 16 | P2 | Precise barriers | Under 0.1 ms | guess | S | low | neutral | — |

The P3 items are listed in §3.4.

### 3.1 P0: do first

#### 0. A baseline table at the worst case

- **Now.** No whole-frame report has been recorded at native 3840x2160 since the optimisation pass. Spot figures for
  the frame's rays exist, but there is no table of the whole frame, part by part, on both clocks. The RT28 note says
  figures drift by 2 ms and more between sessions.
- **Change.** Write a dev-remote script for the street of lights at night, west end, native, everything on. It should:
  - take `report` twice;
  - switch each traced feature off and on again, with `report` after each, three alternations in one session;
  - record the result as a table in `docs/phases/` for this plan and for O7.
- **Why first.** Every gain below is quoted against figures this table replaces. Item 1 in particular may move them.

#### 1. Put host-written ray data in video memory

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

#### 2. SPIR-V at build time, and pipelines built before they are needed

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

#### 3. Picture-neutral ray and shader quick wins

Each of these is small, but they are cheap and change nothing in the picture. The details are in the review.

- **LMP5.** LampKeeping still builds the block grids every frame for a walk that is off by default. Skip that work
  unless the walk or the faint rule reads it. 0.05–0.3 ms while moving.
- **RT-A3.** The sun's two 1024² maps are traced every frame. Trace them only when the drawn map would be stale, and
  not at all when nothing reads them. At least 0.1 ms.
- **LMP11, LMP14.** Per-lamp set-up and picture reads done at every pixel.
- **SH4.** A screen walk whose answer is overwritten. (SH13, the haze asking all 63 lamps at every pixel, is marked
  as changing the picture in the remediation tracker. It goes with item 6 as a slider position, not here.)
- **RT30 and LMP16, with these.** Remove the dead walk, volume and comparison code (about 1,480 lines of
  `LampKeeping.java`) once the owner has seen S9. That makes items 5 and 6 easier to build.

Measure each against item 0's table. Together they are reasoned at 0.2–0.6 ms in the street.

#### 4. Spikes while moving

- **TR3.** Every announced section walks every section waiting at the world's edge. By estimate that is tens of
  milliseconds per chunk of travel at 32 chunks.
- **TR5.** There is no time limit on taking meshes in. `UploadRing` copies whatever arrived, so a teleport or fast
  flight can put a long upload into one frame. Doc 02 §4 already calls for an adaptive cap.
- With these, also FAR13 and FAR14: unchanged far tiles treated as changed, and patches meshed again for each arriving
  tile.

The generic doc says pipeline stutters are the largest pacing problem. In Aetheris, by the review's reading, these are.
They do not show in standing-still measurements, which is why they have survived. Measure them by 1% low and the
worst frame over a scripted flight, not by the median.

### 3.2 P1: the large gains

#### 5. Resampled lamp selection (ReSTIR DI), as a setting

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

#### 6. Faint lamps asked in turn (the cheaper step)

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

#### 7. Settled sun pixels skip the edge ray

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

#### 8. Spatiotemporal reuse for bounce (ReSTIR GI style)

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

#### 9. Early-Z for solid terrain, draw order, back faces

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

### 3.3 P2: worth doing, smaller or less certain

#### 10. Overlap Vulkan with OpenGL, and fewer hand-overs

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

#### 11. One denoising framework; DLSS Ray Reconstruction as an option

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

#### 12. A top level of its own for far terrain

- **Change (RT-A4).** Far patches are instances in the main TLAS under mask `0x20`, which no other ray asks for. Build
  a second, small TLAS for them and bind it to the three far queries.
- **Gain.** Some part of the 1.0 ms far terrain costs in the rays over the lake, and a smaller main TLAS. The answers
  are the same to the bit.
- **Effort.** M: one more binding and a second build. A cheap experiment with a clear yes or no.

#### 13. Opacity micromaps for quads with holes

- **Change (LMP7, RT-A6).**
  - Leaves, plants, bars and lanterns are a non-opaque geometry alpha-tested in the shader (`TS:2894-2912`).
  - `VK_EXT_opacity_micromap` lets the card settle fully solid and fully open parts itself. Use one micromap per
    cut-out sprite of the atlas, baked once per resource pack.
  - Use the four-state form, so edge texels still call the shader and the answers do not change.
- **Gain.** Up to 0.2 ms for the lamps (the project's own `lampMeasure 8` bound). The gain for sun and bounce rays in
  forests is unmeasured, so take a forest reading first.
- **Also free.** `NO_DUPLICATE_ANY_HIT` is needed for stained glass but not for quads with holes.

#### 14. Refit the TLAS and the entity sets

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

#### 15. Memory budget, and the targets nothing reads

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

#### 16. Precise barriers

- **Change.**
  - Every GL compute dispatch issues `glMemoryBarrier(GL_ALL_BARRIER_BITS)` (`Gl46Device.java:305, 323`): about 11
    pyramid levels and 2–10 culling dispatches a frame. Pass the bits the next consumer needs (shader storage, command,
    texture fetch).
  - The VD generic path's all-commands barriers after each dispatch and layout change (`VD:1695-1698`, `VD:2434`)
    can name the real next stage.
- **Gain.** Small, likely under 0.1 ms, but it is the generic doc's rule and costs little.

### 3.4 P3: low value now, in rough order

- **One structure per region of sections (RT-A9)** instead of per section, for long view distances. The per-frame TLAS
  cost grows with every loaded section.
- **Blended-terrain occlusion.** 327 sections were measured drawn behind a wall (`docs/phases/01c-terrain-drawing-step3.md`).
- **Far terrain's commands built on the GPU.** `choose` rewrites every command every frame on the CPU, though FR5
  measured commands as nearly free on the GPU.
- **Compacting hidden Flywheel instances.** Today they are moved off screen in the vertex shader (`flywheel/gbuffer.vert:58-67`).
- **Moving render-thread CPU work to workers:** far `choose`, light gathering and sorting into cells (`TR:1331-1489`),
  `findBending`, translucent re-sort scans. Also remove the per-frame `System.getProperty` calls and small
  allocations in far terrain and moving structures.
- **A 20-byte terrain vertex (TR11).** 28 bytes today, 11 of them the same at all four corners. This saves memory and
  bandwidth; the GPU gain is unmeasured.
- **A material ID table and bindless textures on the OpenGL side.** Entities are drawn by vanilla, so the CPU gain is
  small. Worth it later if mirrored rays are to show textured entities instead of each quad's mean colour.
- **A general suballocator in VD.** The tracer's `Slab` already covers the busy path.
- **Skipping vanilla's `SectionCompiler` walk** where its visibility graph and block-entity list are not needed. It
  saves CPU on the mesher threads only.

---

## 4. Not recommended now, and why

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

## 5. Order of work and how to measure it

1. **Item 0**, the baseline table.
2. **Items 1 to 4**, all neutral. Re-take the baseline after item 1, since it may move everything.
3. **Item 9**, neutral and cheap.
4. **Item 6**, then **item 7**: the first slider positions, small changes to the picture.
5. **Item 5 with item 11**: the large lamp work and the denoiser it needs, behind a setting.
6. **Item 8**, reusing item 5's reservoirs.
7. **P2** in the order the baseline justifies. Item 12 is the cheapest experiment and item 10 the one with the widest
   spread of outcomes.

**Measuring each change** (as `docs/phases/15-the-whole-frame-accounted-for.md` and RT28 found):

- Use the street of lights at night, west end, native 3840x2160, every feature on, with the whole-frame ledger
  (`-Daetheris.devRemote=true`, `report <name>`). Check the lake at DLSS quality as the everyday case.
- Alternate on and off at least three times in one session. Figures are not to be compared across sessions.
- Wait at least 8 seconds after each change before reporting.
- For pacing items (2, 4, 15), report 1% low and the worst frame over a scripted flight, not the median.
- For items that change the picture, compare stills at the same place and hour against the exact path (a
  `prop aetheris...` switch back), then give them to the owner to watch in motion before any default changes.
- Tick or open items in `open-items.md` and the remediation tracker as each lands, with the figures.

---

## 6. Overlap with the remediation in progress

Checked on 2026-12-01 against [the remediation tracker](reviews/2026-12-01-remediation-progress.md) and `main` at
`b21c056`. The remediation is working through the review's correctness findings first. Fixed so far: VK1, TR1, FAR1,
INT-2, SH1, FAR3, FAR2, VK2, VK3 and VK4. VK8 is blocked. **No item on this roadmap has been started by it.** Every
finding this roadmap builds on is "Not started".

**What the remediation has done that touches this roadmap:**

- **VK3 changes the basis of the measurements.** Until VK3, no Vulkan device feature was actually enabled
  (`bufferDeviceAddress`, `accelerationStructure`, `rayQuery`): LWJGL's `pNext` form cut each chain off. The tracker
  says this changed nothing measurable, but it is a further reason item 0's baseline is taken after `8f004b0`, not
  before. VK3 also added a validation-layer switch (`-PvkValidation`, `gfx/vk/VulkanValidation.java`), which items 1,
  2, 10, 14 and 16 should be run under once each.
- **The benchmark harness** (`tools/bench/bench.ps1`, `waitfarsettled`) is the remediation's measuring tool. It runs at
  2560x1440, not 4K. Item 0 should add a native 3840x2160 street-of-lights scene to it, so this roadmap and the
  remediation share one baseline and do not take two.

**Where the roadmap's items sit in the remediation's phases**, so the same work is not done twice:

| Roadmap item | Review findings | Remediation phase | Note |
|---|---|---|---|
| 1 Memory placement | LMP13 | 2 | The roadmap widens LMP13 from the lamp buffers to the section table, instances and entity corners. Do it once, as LMP13, with the wider scope |
| 2 SPIR-V at build time, pipelines built early | VK12, TD6, TD8 | unassigned (debt) | The roadmap raises it to P0: it is the shipping blocker (B1) and a first-frame hitch |
| 3 Quick wins | LMP5, LMP11, LMP14, SH4 | 2 | Already the remediation's next phase: let it do them |
| 3 Quick wins | RT-A3 | 3 | |
| 4 Spikes while moving | TR3, FAR13, FAR14 | 2 | Already next |
| 4 Spikes while moving | TR5 | 3 | |
| 5 ReSTIR lamps | LMP8 | 4 (plan only) | |
| 6 Faint lamps in turn | LMP6, LMP4 | 4 (plan only) | |
| 6 Faint lamps in turn | SH13 | unassigned (changes picture) | |
| 7 Settled sun pixels | RT-A5 | unassigned (changes picture) | |
| 8 Bounce reuse | RT-A11 | unassigned (changes picture) | RT-A11 covers only the gather's reads; reservoir reuse is new to this roadmap |
| 9 Early-Z, order, back faces | TR7 | 3 | |
| 9 Early-Z, order, back faces | TR6 | 4 (plan only) | Solid terrain without `discard` is new to this roadmap |
| 10 Overlap and hand-overs | VK5 | unassigned (major) | |
| 11 Denoising framework, Ray Reconstruction | — | — | New to this roadmap |
| 12 Far top level | RT-A4 | 4 (plan only) | |
| 13 Opacity micromaps | LMP7 | unassigned (major) | |
| 13 Opacity micromaps | RT-A6 | 4 (plan only) | |
| 14 Refit | RT-A2 | 4 (plan only) | |
| 15 Memory budget | TR9, RT-A8 | 2 | Already next |
| 15 Memory budget | RT-A7 | 3 | |
| 15 Memory budget | FAR10 | unassigned (changes picture) | |
| 15 Memory budget | VK8 | 1, blocked | The budget extension's figures could help unblock VK8: they report what the driver itself counts per heap |
| 16 Precise barriers | — | — | New to this roadmap |
| P3 Region structures, 20-byte vertex | RT-A9, TR11 | 4 (plan only), unassigned | |

**What follows for the order of work:**

- **The remediation's phase 2 already covers** most of items 3 and 4, part of item 15, and item 1 under LMP13's name.
  Leave those to it. Widen LMP13's scope as above when it gets there.
- **Only this roadmap has** items 0, 2 (raised from debt to P0), 11, 16, the reservoir part of item 8 and the
  no-`discard` part of item 9. Item 0 can run now beside the remediation without getting in its way, because it only
  measures.
- **Its phase 4 is "plan only" and covers** items 5, 6, 12, 14 and part of 13. This roadmap is a candidate for that
  plan: its §3.2 and §3.3 entries hold the plan-level detail phase 4 asks for.
- **One test game at a time.** The remediation is running the dev game and the benchmark. Any measuring for this
  roadmap waits its turn, and does not restart the game under it.
