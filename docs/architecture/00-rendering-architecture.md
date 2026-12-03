# Aetheris rendering architecture

> **Read this first (2026-12-02).** This is the design as it was set out on 2026-11-28, and the engine as built differs
> from it in four ways that matter to a reader:
>
> - Distant Horizons is not used. Far terrain is the engine's own ([14](14-own-far-terrain.md)), and the Distant
>   Horizons passes, buffers and research items here and in the other documents will not be built.
> - The render graph (`graph`) does not carry the frame. The frame runs at the game's own hooks (section 5.5), driven
>   by `terrain.TerrainRenderer`; the graph is used only by the start-up check of the two APIs
>   (`integration.CrossApiCheck`). Section 4 gives the layering as built.
> - Ray tracing, DLSS and frame generation are built, on Vulkan beside OpenGL (section 9.1). The tracing providers of
>   section 8 were not built as such: the rays are traced in hardware (`trace.TracedSun`, `trace.LampKeeping`).
> - Aetheris is not client-only any more: a dedicated server can run far terrain's server side from a jar of its own
>   (`AetherisCommon`, `gradle/server-jar.txt`).
>
> Section 11 lists the packages as they are. What is still to be done is in the
> [engineering work list](../engineering-work-list.md); the phase reports in `docs/phases/` say how each part was built.

Deliverable 1 of 10. This is the top-level design. The other nine documents in this folder expand one subject each.

Every integration point named here was read in source. The evidence is in `docs/analysis/01` to `05`; this document cites those reports as `[A1]` to `[A5]`. Where a point depends on something not yet confirmed, it is listed in the research register in [10-phase-plan.md](10-phase-plan.md) and is not designed around.

## 1. What Aetheris is

Aetheris is a client-only NeoForge 1.21.1 mod that runs its own rendering engine inside Minecraft. It owns terrain meshing, terrain drawing, lighting, shadows, reflections, water, atmosphere and the post chain. It does not load shaderpacks, and it does not use or depend on Sodium, Iris, Embeddium or Oculus.

It has one switch. With the switch off, every hook is inert and Minecraft renders exactly as it does without the mod.

Priorities, in order: correctness, extensibility, compatibility, visual fidelity, performance.

## 2. Fixed constraints found in analysis

These are facts about the host that the design must obey.

| # | Constraint | Source |
|---|---|---|
| C1 | NeoForge has no API to replace terrain rendering. It needs mixins. | [A1] §8, "Not found" |
| C2 | `LevelRenderer.renderSectionLayer` must keep running. It dispatches five NeoForge stage events, it is Distant Horizons' only render trigger (`MixinLevelRenderer`, `@Inject(HEAD)`), and Sable draws sub-levels from inside it (inject at `ShaderInstance.clear()`). | [A1] §1, [A3] §1, [A5] §2 |
| C3 | Vanilla section compilation must keep producing block entity lists, the `VisibilitySet`, and compiled status. Entity rendering tests `LevelRenderer.isSectionCompiled`. | [A1] §2 |
| C4 | Veil has many `require = 1` injections into `LevelRenderer.renderLevel`. An `@Overwrite` or `@Redirect` of the same calls stops the game starting. Aetheris's mixins into `LevelRenderer` are additive `@Inject` only. | [A4] Part 2 |
| C5 | Vanilla only compiles sections inside the camera frustum, so vanilla meshes cannot feed shadow cascades or reflections. | [A1] §2 |
| C6 | The vanilla main target is one RGBA8 colour texture and one depth texture. Flywheel's Hi-Z culling, Flywheel's OIT, Veil's light pass and Aeronautics' balloon overlay all read `minecraft:main` depth. | [A1] §5, [A2] A3, [A4], [A5] §7 |
| C7 | The OpenGL context is created by NeoForge's early window. On the development machine it requests 4.6 and gets 4.6 (RTX 5090, driver 610.88, from `run/logs`). Minecraft's own `Window` hints say 3.2 core. | run log, [A1] §5 |
| C8 | Minecraft 1.21.1 ships LWJGL 3.3.3 with OpenGL bindings only. There is no Vulkan binding on the classpath. | run log, Gradle cache |
| C9 | OpenGL has no hardware ray tracing, DLSS or Frame Generation interface. Those need Vulkan or DirectX. | platform fact |
| C10 | Render thread is the game thread. There is no separate client tick thread. | [A1] §9 |

C8 and C9 decide the ray tracing plan in section 9.

## 3. Engine modes and the vanilla switch

```
EngineMode = VANILLA | AETHERIS
```

- `VANILLA`: no mixin changes behaviour, no GPU resource is held, no event listener does work.
- `AETHERIS`: the engine is live.

A transition calls `LevelRenderer.allChanged()` (public, [A1] §2) so vanilla and every mod that listens to it rebuild from a clean state.

The engine refuses `AETHERIS` and stays in `VANILLA`, with the reason shown on the debug overlay and in the log, when:

- the context is below OpenGL 4.6 or a required capability is missing (section 4);
- `sodium`, `embeddium`, `iris`, `oculus` or `optifine` is loaded;
- the engine has hit an unrecoverable error this session (a failed pass disables the engine and falls back; it never leaves a half-rendered frame).

Fabulous graphics uses a second set of targets (`transparencyChain != null`, [A1] §1). Aetheris does not support it. On activation, if Fabulous is selected, the engine sets graphics to Fancy, tells the player, and restores the setting on deactivation.

## 4. Layering

As built (the design of 2026-11-28 had a render graph as the layer every feature sat on, and features that met only
through it; that is not how the engine was built, see the note at the top). Highest first:

```
┌──────────────────────────────────────────────────────────────────────┐
│ integration   the mod's entry classes, integration, mixin, compat    │
│               (Veil, Flywheel, Create, Sable). The only layer that   │
│               sees Minecraft or other mods.                          │
├──────────────────────────────────────────────────────────────────────┤
│ core          the engine: EngineController starts and stops it,      │
│               Engine owns the device and every feature.              │
├──────────────────────────────────────────────────────────────────────┤
│ features      trace (the ray tracer), above                          │
│               terrain (the frame, the lights, the shadows, the       │
│               tracer's glue) and present (presenting through         │
│               Vulkan), above                                         │
│               far.render, dlss (DLSS, Ray Reconstruction and frame   │
│               generation, through NGX), blur, crossing, exposure,    │
│               upscale                                                │
├──────────────────────────────────────────────────────────────────────┤
│ devices       gfx.gl46 (OpenGL 4.6), gfx.vk (the Vulkan device);     │
│               far.store; graph                                       │
├──────────────────────────────────────────────────────────────────────┤
│ buffers       gfx.buffers: the geometry arena and the upload ring    │
├──────────────────────────────────────────────────────────────────────┤
│ diag          measuring, which every part reports through            │
├──────────────────────────────────────────────────────────────────────┤
│ base          gfx.api (the device interfaces), shader, scene, mesh,  │
│               material, far (far terrain's tiles); and memory below  │
└──────────────────────────────────────────────────────────────────────┘
```

Rules. The first four are held by unit tests that read the sources (and, for the server, the jar the build makes):

- Only `gfx.gl46` uses OpenGL, and only `gfx.vk` and the features made on Vulkan alone (`trace`, `dlss`, `present`)
  use Vulkan (`LayeringTest`).
- Only the integration layer uses Minecraft, NeoForge, Veil, Flywheel, Create or Sable (`LayeringTest`), so the engine
  can be built and tested without them.
- An engine package uses only packages of lower layers, and never the integration layer (`PackageLayersTest`). The
  one exception is listed in the test with its reason: `gfx.vk` uses `gfx.gl46`, where the two devices share memory
  and frames. The terrain owns far terrain and far terrain names nothing of the terrain's: the tracer reaches it as
  `far.render.FarRayWorld`, and the terrain as `terrain.SunTracer`, which the tracer in `trace` implements. A listed
  exception that is no longer made fails the test, so the list only shrinks.
- What a dedicated server loads names nothing a server lacks (`ServerJarTest`, `CommonEntryTest`).
- Each class that names another mod's classes is reached only once that mod is known to be loaded, and every call into
  it catches `LinkageError`, so a missing or changed mod gives up the feature and never stops the game.

The engine's objects (`Engine` and what it owns) are made by `EngineController` and closed with it. The integration
layer between them and the game is mostly static, as mixins need it to be. Where its state belongs to one world or one
engine it is being gathered into objects let go of with them (review TD18: so far `integration.Upscaling`,
`integration.SkyFrame` and what the signs' text lays out into one renderer).

Required capabilities (all core in OpenGL 4.6): direct state access, `glMultiDrawElementsIndirectCount`, compute shaders, shader storage buffers, persistent mapped buffers (`glBufferStorage`), `gl_DrawID` and `gl_BaseInstance`, timer queries, `glClipControl` for the engine's own depth targets, texture views. Optional: `GL_NVX_gpu_memory_info` (VRAM reporting), `GL_KHR_parallel_shader_compile`, `GL_ARB_sparse_buffer`.

## 5. The frame: how Aetheris shares it with vanilla and other mods

This is the central design decision.

Aetheris draws terrain itself and lights it with a deferred pipeline. Everything else in the world (entities, block entities, Flywheel instances, particles, clouds, weather, any mod's custom renderer) is drawn by its existing code. That foreign geometry must end up correctly occluded, correctly ordered and, where possible, lit by the same model.

### 5.1 Shared depth

The engine's G-buffer framebuffer attaches the vanilla main target's depth texture as its depth attachment. Flywheel's OIT framebuffer and Veil's `veil:dynamic_main` already do the same ([A2] A3, [A4]). Terrain depth is therefore in the buffer every other renderer tests against, and every reader of `minecraft:main` depth (C6) sees terrain.

Consequences:

- Terrain uses the exact view and projection matrices vanilla passes to `renderLevel`, including view bob, so depths agree.
- The shared depth buffer keeps vanilla's convention (not reversed, near 0.05). Reverse-Z is used only on the engine's own targets (shadow cascades).
- The main target's depth texture id changes on resize and on `enableStencil()` ([A1] §5). The engine re-attaches when the id or size changes.

### 5.2 Hollow vanilla terrain

When the engine is active, vanilla still compiles sections but produces no terrain mesh for sections the engine owns:

- In `SectionCompiler.compile` the two tessellation calls (`blockRenderer.renderBatched`, `blockRenderer.renderLiquid`) and the additional-geometry call are wrapped with a condition. The loop still collects block entities and builds the `VisibilitySet` (C3). The wrap uses MixinExtras, which stacks with other mods' injections; Flywheel's and Sable's hooks in this class are on `handleBlockEntity` and are untouched.
- `LevelRenderer.renderSectionLayer` runs normally and finds nothing to draw for owned sections. Distant Horizons, Sable and the NeoForge stage events still fire (C2).

Ownership is decided per section by `SectionOwnership`. The engine owns sections of the client level's normal chunks. It does not own Sable plot sections until phase 10 (`SubLevelContainer.inBounds`, [A5] §1), so sub-levels keep rendering through Sable in the meantime.

### 5.3 Foreign geometry: two lanes

**Lane A, pre-lit.** Foreign geometry draws into the main target with whatever shader it has. The engine identifies those pixels by depth: after the terrain pass it keeps a copy of terrain depth; any pixel whose final depth is nearer than terrain depth was drawn by something else. In the lighting resolve those pixels take the main target's colour, decoded to linear. This needs no cooperation from the foreign renderer and cannot break it. It is the floor every mod gets.

**Lane B, captured.** Foreign geometry writes albedo, normal and material into the G-buffer and receives the engine's lighting, shadows and reflections. Two mechanisms supply it:

- vanilla core shaders are patched at load to emit the extra outputs (the technique Veil uses, [A4]);
- Flywheel geometry is drawn by a Aetheris Flywheel backend registered through `SimpleBackend.builder()…register(id)` ([A2] A2).

A pixel is in lane B when the material attachment's "captured" bit was written this frame.

Lane B is introduced per renderer and per phase. A renderer that is not yet captured, or can never be, remains in lane A.

### 5.4 Translucent foreign geometry

Before vanilla's translucent phase the engine resolves opaque lighting into its HDR scene colour, then clears the main target's colour to transparent black and leaves depth. Vanilla translucents, particles, clouds and weather then accumulate into an empty layer, depth-tested against the full opaque scene. At the end of the level the engine composites that layer over the HDR scene.

Vanilla's translucent blend (`SRC_ALPHA, ONE_MINUS_SRC_ALPHA` for colour; `ONE, ONE_MINUS_SRC_ALPHA` for alpha) accumulates coverage correctly from a transparent start, and additive effects add colour without coverage, so `scene × (1 − a) + layer.rgb` reproduces both.

Known limit: the engine's own water and glass and the foreign translucent layer are ordered by layer, not per pixel. Section 5 of [01-pipeline.md](01-pipeline.md) lists the planned refinement.

### 5.5 Frame anchor points

| Engine step | Anchor (verified) |
|---|---|
| Begin frame, read light lists and poses | `RenderFrameEvent.Pre` |
| Capture camera and matrices, cull, render shadow cascades | `@Inject(HEAD)` on `LevelRenderer.renderLevel` |
| Opaque terrain into G-buffer, copy terrain depth | `@Inject(HEAD)` on `LevelRenderer.renderSectionLayer` when the type is `RenderType.solid()` |
| Opaque resolve, clear main colour, draw own translucents | `@Inject(HEAD)` on `renderSectionLayer` when the type is `RenderType.translucent()` |
| Composite, post, tonemap, write back to main target | `RenderLevelStageEvent.Stage.AFTER_LEVEL` (dispatched in `GameRenderer.renderLevel` before the hand) |
| End frame, statistics | `RenderFrameEvent.Post` |

All injections are additive and gated by `EngineController.isActive()`.

## 6. Scene model: renderable worlds

The engine does not assume one static world. Everything that has blocks is a `RenderableWorld`:

| Kind | Block source | Transform | Phase |
|---|---|---|---|
| Main level | client chunks | identity (camera-relative) | 1 |
| Sable sub-level | plot chunks of the same `ClientLevel` | `ClientSubLevel.renderPose(partialTick)` | 10 |
| Create contraption | `Contraption.getBlocks()` and its `VirtualRenderWorld` | `applyLocalTransforms` at the lerped position | 10 |

A renderable world owns sections; a section owns mesh ranges in the shared geometry arena. Culling, shadow rendering, reflections and voxelisation iterate renderable worlds and apply each world's transform. Moving structures are therefore first-class for every pass from the start, not an add-on. The previous frame's transform is stored per world for motion vectors, since Sable keeps none ([A5] §17).

## 7. Feature modules

Each is a set of render graph passes plus the scene data it needs. Details are in the linked documents.

| Module | Summary | Document |
|---|---|---|
| Terrain | Own mesher, shared geometry arena, compute culling, multi-draw indirect | [09](09-performance-strategy.md), [02](02-resource-management.md) |
| Materials | PBR material table, parallel atlases, resource format | [04](04-material-system.md) |
| Lighting | Deferred clustered lighting, sun and moon, coloured block light volume, Veil light list | [07](07-flight-goggles-compat-lighting.md) |
| Shadows | Cascaded shadow maps, contact shadows, coloured translucent shadows | [01](01-pipeline.md) |
| Reflections | Screen-space, probes, planar water, traced where available | [01](01-pipeline.md) |
| Water | Own translucent pass: refraction, absorption, caustics, waves | [01](01-pipeline.md) |
| Atmosphere | Physical sky, volumetric fog and clouds, replaces vanilla sky and fog | [01](01-pipeline.md) |
| Post | Exposure, bloom, tonemap, anti-aliasing | [01](01-pipeline.md) |

## 8. Global illumination and tracing

Lighting needs "what does this ray hit". The engine hides that behind one interface with three providers:

| Provider | Works on | Used for |
|---|---|---|
| Screen-space (Hi-Z ray march) | everything | SSR, screen-space indirect, contact shadows |
| Voxel (compute DDA over a world occupancy and radiance volume) | OpenGL 4.6 | off-screen reflections, GI, ambient occlusion, coloured light occlusion |
| Hardware (acceleration structures) | Vulkan only | future RT reflections, shadows, GI, AO |

Phases 3 to 7 use the first two.

## 9. Ray tracing, DLSS and future backends: what is and is not possible

Stated plainly, because the brief asks for these:

- **Hardware ray tracing cannot be done in OpenGL** (C9). The route is a second device implementation on Vulkan that shares textures with the OpenGL context through `GL_EXT_memory_object`. That needs a Vulkan binding shipped inside the mod (C8). The `gfx` interface and the tracing provider interface are designed so this is an added implementation, not a rewrite.
- **Decision (2026-11-28): the Vulkan route is in scope.** The project owner wants a cinematic image at high frame rates, which means hardware ray tracing and upscaling. Section 9.1 describes the hybrid; the phase plan carries it as its own track with a feasibility spike first.
- **DLSS and Frame Generation have no OpenGL path.** They become possible only on the same Vulkan route. The post chain keeps the inputs they need (jitter, motion vectors, depth, exposure) as explicit graph resources.
- **A DirectX 12 backend** is not reachable from a Minecraft OpenGL window on any practical route. The `gfx` abstraction does not exclude it, and nothing more is claimed.
- **Mesh shaders** exist in OpenGL only as `GL_NV_mesh_shader`. The terrain renderer keeps meshlet-friendly data but does not use the extension in phases 1 to 12.

### 9.1 The hybrid: OpenGL for the shared frame, Vulkan for the engine's own heavy passes

A pure Vulkan renderer is not possible in Minecraft 1.21.1. The game, the window's swapchain, and every other renderer in the frame (entities, Flywheel, Veil, Distant Horizons, Sable) are OpenGL. So the engine is a hybrid, and the split follows who needs to share state with whom.

| Stays on OpenGL | Why |
|---|---|
| Terrain G-buffer with shared depth | Must depth-test against the same buffer everything else in the frame uses (section 5.1) |
| Capturing foreign geometry (lanes A and B) | Those renderers are OpenGL |
| Final write to the main target | The game presents from it |

| Moves to Vulkan when available | Why |
|---|---|
| Acceleration structures for terrain and moving structures | Hardware ray tracing exists only there |
| Ray-traced reflections, shadows, global illumination, ambient occlusion | Same |
| Upscaling and frame generation | NVIDIA's interfaces are Vulkan or DirectX only |

The two sides exchange textures and buffers without copies: memory is allocated in Vulkan, exported, and imported into OpenGL with `GL_EXT_memory_object` and `GL_EXT_semaphore` (Windows handle variants). The G-buffer, depth and HDR scene become shared images; the geometry arena becomes a shared buffer so the same mesh data feeds OpenGL rasterisation and Vulkan acceleration structure builds.

Everything in phases 1 to 7 is built so it works without Vulkan and gains quality with it: the tracing provider interface (section 8) has screen-space and voxel providers first, and the hardware provider replaces them where it exists.

What is known and unknown today:

| Fact | Status |
|---|---|
| The game's LWJGL 3.3.3 OpenGL binding includes `EXTMemoryObject`, `EXTMemoryObjectWin32`, `EXTSemaphore`, `EXTSemaphoreWin32` | Verified in the jar |
| A Vulkan binding matching LWJGL 3.3.3 is on the game's classpath | No. `lwjgl-vulkan` 3.3.3 must be shipped inside the mod. Only 3.4.3 is in the local cache |
| A Vulkan device can be created inside the game process | Yes, verified in the dev client on an RTX 5090, driver 621.40: Vulkan 1.4.357, with ray queries, ray tracing pipelines and mesh shaders offered. Constructing the instance needs a workaround for a scratch-stack limit in LWJGL 3.3.x (`gfx.vk.LargeStackThread`) |
| The driver exposes the interop extensions to Minecraft's context | Yes, verified: both the Vulkan export side and the OpenGL import side |
| One image can really be used by both | Yes, verified: an RGBA8 image allocated in Vulkan and imported into OpenGL was filled by each API and read back correctly by the other (`integration.CrossApiCheck`, run every time the engine switches on) |
| Depth images share as colour images do | Yes, verified with a 32-bit floating-point depth image, both directions |
| Buffers share, and a Vulkan compute shader can fill one for OpenGL to read | Yes, verified, both directions |
| The engine's GLSL can be compiled for Vulkan at run time | Yes, verified: the shaderc library, with its native code, loads inside the game and compiled the self-check shader, which then ran in Vulkan |
| Semaphores can hand an image between the APIs without either waiting for the GPU | Yes, verified over 200 consecutive hand-overs each way |
| A device with acceleration structures and ray queries switched on can be created | Yes, verified, and the engine's ray tracing runs on it: the sun's and the lamps' shadows, reflections, bounce light and light through glass (`gfx.vk.TracedSun`, `gfx.vk.LampKeeping`; `docs/phases/07` to `16`) |
| Cost of a hand-over | Measured once, with trivial work on each side: 0.071 ms of CPU time per round trip (Vulkan to OpenGL and back), and 200 round trips finished on the GPU 42 ms after the last was submitted, so at most about 0.2 ms each. To be re-measured with real passes |
| Frame cost of synchronising the two APIs each frame | Not measured (R-V.2) |
| DLSS and Frame Generation from Java | Built: NVIDIA's NGX through a native bridge of the mod's own (`gfx.vk.Ngx`, `docs/phases/11-dlss-bridge.md`, `12-frame-generation.md`); the licence was checked for the owner on 2026-12-01 |

## 10. Failure policy

- An exception in an engine pass is caught at the frame boundary, logged once with the pass name, and switches the engine to `VANILLA` for the session.
- Objects handed to other mods (Distant Horizons override objects, Flywheel backend) never throw; they catch, record, and degrade. A thrown exception inside a Distant Horizons override disables its renderer until the player re-enables it ([A3]).
- GL state the engine changes is restored through `GlStateManager` so its cache stays true, and `BufferUploader.invalidate()` is called after raw buffer binds ([A1] §5).

## 11. Package structure

The tree as it is on 2026-12-03, from `src/main/java/com/comedymonkey/aetheris` (the layers are those of section 4).

```
com.comedymonkey.aetheris
├── AetherisMod, AetherisCommon   the client's and the dedicated server's entry classes
├── core                 Engine, EngineController, EngineMode, settings, the start-up checks, the engine's report
├── gfx.api              device interfaces (no OpenGL, no Vulkan)
├── gfx.gl46             OpenGL 4.6 device, and its half of the memory shared with Vulkan
├── gfx.buffers          the geometry arena and the upload ring, which the terrain, far terrain and the tracer use
├── gfx.vk               Vulkan device, its objects, surfaces and swapchains, sharing with OpenGL, the shader
│                        compiler and the shipped SPIR-V, the start-up checks
├── trace                the ray tracer: TracedSun and its scene, the lamps, opacity micromaps
├── dlss                 DLSS, Ray Reconstruction and frame generation through NGX (the native bridge), its files
├── present              presenting through Vulkan, and showing and pacing generated frames
├── graph                render graph (used only by the start-up check of the two APIs)
├── memory               budgets, heaps, free-list and ring allocators
├── shader               GLSL preprocessor
├── diag                 stage timings, the whole frame's ledger, frame times, bench runs
├── scene                section keys, Sable's plot grid, a moving structure's placement
├── mesh                 section mesher, vertex packing
├── material             PBR atlases
├── terrain              the frame: sections and their arena, culling, the G-buffer and its resolve, lights,
│                        shadow maps, the tracer's glue, water, sky and clouds, moving structures, signs' text
├── far                  far terrain's tiles: keys, tiles, sources and sinks
├── far.store            far terrain's store on disk
├── far.render           far terrain drawn, and given to the rays
├── blur                 motion blur
├── crossing             the portal crossing
├── exposure             automatic exposure
├── upscale              render scale, jitter, the temporal upscaler
├── integration          where the game's events and the mixins reach the engine; settings and screens; the
│                        captures of entities and block entities for the rays; dev tools
├── integration.far      far terrain's game side: capture of chunks, generation, the server, the network
├── integration.material, integration.terrain   the game's blocks and atlases read for the engine
├── compat.{veil,flywheel,create,sable}   reached only when that mod is loaded
└── mixin                all mixins, thin, delegating to integration
```
