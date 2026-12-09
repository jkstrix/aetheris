# 2. What a Mac's OpenGL has not got, and what the engine uses of it

Part of the [two modes research](README.md), 2026-12-09. Paths: `J/` is `src/main/java/com/comedymonkey/aetheris/`,
`S/` is `src/main/resources/assets/aetheris/shaders/`, `T/` is `src/test/java/com/comedymonkey/aetheris/`.

## 2.1 The platform

macOS offers OpenGL 4.1 core and GLSL 4.10, and nothing newer, on every Mac. On Apple silicon it is implemented over
Metal ("4.1 Metal"). Apple deprecated OpenGL in macOS 10.14 (2018) and has not removed it.

From a capability dump of an M1 Mac mini: version "4.1 Metal - 71.0.7", every core feature up to 4.1 present, none of
4.2 or later, largest texture 16384, **16 texture units to a shader stage**, 4 samples at most. Not in that dump, and
to be read on a real Mac before they are relied on: the uniform block size limit, the largest buffer texture, and
whether `ARB_texture_storage` is offered.

NeoForge's early window tries OpenGL 4.6, 4.5, 4.4, 4.3, 4.2, 4.1, 4.0, 3.3, 3.2 in turn until a window is made (FML
`DisplayWindow.java:76, 395-435`, read in the Gradle cache). On a Mac the first five fail and 4.1 is made. That is
inferred from the loop, not run.

What 4.1 has **not** got, of what the engine uses:

| Missing | Came in | The engine's use |
|---|---|---|
| Compute shaders, shader storage buffers, image load and store, atomic operations | 4.2, 4.3 | Culling, the depth pyramid, water, foam, heat, exposure; 24 storage blocks |
| Direct state access | 4.5 | About 100 calls in the device |
| Persistently mapped buffers | 4.4 | The upload ring, read-backs |
| Multi-draw indirect, and with a count on the GPU | 4.3, 4.6 | Every terrain draw |
| Base instance (`gl_BaseInstance`) | 4.2 | How a draw finds its section, structure, patch or text piece |
| `layout(binding = N)` in shaders | 4.20 | 61 of 71 shader files |
| Texture barrier | 4.5 | 11 places that read the target they draw to |
| Debug output and labels | 4.3 | Diagnostics only |
| Memory shared with Vulkan | extension | Vulkan only |

What 4.1 **has**, which the port leans on: uniform buffers, buffer textures, integer textures, instancing with a
divisor, base vertex, transform feedback, timer and timestamp queries, sync objects, eight colour attachments, every
texture format the engine uses, `textureGather`, bit operations, `gl_VertexID`, tessellation.

## 2.2 The good news first

- **The layering holds.** No file outside `J/gfx/gl46/` names `org.lwjgl.opengl` (zero hits; `T/LayeringTest.java:45-52`
  enforces it). A second device is a contained piece of Java.
- **Depth is not a problem.** `glClipControl` and texture views are on the list of required capabilities and are never
  called (confirmed by search). The engine draws with the game's own projection into the game's depth buffer, in the
  standard -1 to 1 range (`S/lib/pyramid_test.glsl:23`; `J/mixin/GameRendererMixin.java:36-41`). The two requirements
  can simply be dropped.
- **Everything is 2D.** No cube, array, 3D or multisample textures exist in `gfx.api`. The Nether's heat "volume" is
  laid flat on a 2D texture. The G-buffer has five colour attachments, within the limit of eight, and every format is
  one 4.1 can draw to.
- **Blended terrain, far terrain, structures and text are already drawn from lists the CPU writes.** Only solid terrain
  and the shadow passes are drawn from lists the GPU makes.
- **The CPU already mirrors the culling arithmetic**, for tests: `J/terrain/CulledLists.java` (rings and what was
  seen) and `J/terrain/PartCulling.java` (the pyramid test).
- **The compute shaders outside culling are simple.** Ripples, foam, heat and the pyramid each write one texel per
  invocation. Each becomes a fragment pass.

## 2.3 The device interface (`gfx.api`)

### Methods with no meaning on 4.1

| Method (`GfxDevice.java`) | Why | What replaces it |
|---|---|---|
| `dispatchCompute` (:60, and `ComputeDevice`) | No compute | Fragment passes or the CPU, caller by caller (2.5) |
| `createProgram` with a compute stage | No compute | Must refuse. `FrameRays` and `TerrainRenderer` make compute programs in their constructors, tracer or not (`FrameRays.java:354-367`, `TerrainRenderer.java:970-973`) |
| `drawIndexedIndirectCount` (:193), `drawIndexedIndirectRuns` (:205-228) | The count exists only on the GPU | A draw from a list the CPU holds |
| `drawIndexedIndirect` (:184) | Multi-draw indirect, and the base-instance word | A loop of `glDrawElementsBaseVertex` over commands kept in CPU memory |
| `drawFullscreenDepth` with buffers (:171) | Storage block read in a fragment shader | Its only caller serves the tracer; it goes |
| `drawForeign` with storage (:138) | Storage blocks for Flywheel's shaders | Textures stay; storage is replaced (see [04](04-host-and-other-mods.md)) |
| `flushMapped` (:54), the persistent buffer usages, `GpuBuffer.mapped()` | No persistent mapping | A CPU buffer and `glBufferSubData`; map to read after the fence |
| `readOwnPixels` (:79) | No texture barrier | Copy first, or prove each of the 11 sites does not need it (`PostChain.java:330, 355, 439, 451, 543, 589, 602`; `TerrainRenderer.java:2109, 2199`) |
| Debug groups and labels | No debug output | Do nothing |
| `DeviceLink`, `SharedTexture` | No sharing with Vulkan | Absent |

### Methods that work as they stand

`createBuffer` (GPU-only and dynamic), `createTexture`, `importTexture`, `createFramebuffer`, `createSampler`,
`createVertexLayout`, `createTimer`, `createTimestamps`, `createFence`, `writeBuffer`, `readBuffer`, `copyBuffer`,
`readTexture`, `writeTexture`, `writeTextureRows`, `clearColor`, `clearDepth`, `setRegion`, `drawFullscreen`,
`drawFullscreenBlended`, `preserveState`, `blendConstant`.

Of the binding records, `TextureBinding` and the uniform block at 0 are fine. `BufferBinding` (a storage block) and
`ImageBinding` are the two with no 4.1 meaning.

## 2.4 The device (`gfx.gl46`): every call newer than 4.1

Counted across `J/gfx/gl46/*.java`: 83 calls to `GL45`, 8 to `GL43`, 7 to `GL42`, 2 to `GL44`, 2 to `GL46`, 34 to
extensions.

| Feature | Count | Where (`Gl46Device.java` unless named) | The 4.1 way |
|---|---|---|---|
| Making objects without binding | 19 | :121, :151, :175, :385, :405, :937, :960; `Gl46Timer`, `Gl46Timestamps`, `Gl46FrameCopy` | `glGen*`, bind to make, restore the binding |
| Buffer work without binding | 14 | :124-136, :249, :292, :299, :312; `Gl46Buffer.java:67` | Bind to the copy-read and copy-write targets, which the game does not use |
| Fixed and persistent storage | 5 | :124-137 | `glBufferData`; the ring is reworked (2.7) |
| `glMemoryBarrier` | 5 | :269, :304, :345, :363, :716 | Goes with compute and persistent mapping |
| Texture work without binding | about 22 | :152-156, :167-168, :257, :266, :845, :867; `Gl46Formats.java:52-60`; `Gl46Framebuffers` | Bind to a spare unit; `glTexStorage2D` if offered, else `glTexImage2D` a level at a time |
| `glBindTextureUnit` | 3 | :376, :706, :817 | `glActiveTexture` and `glBindTexture` |
| Framebuffer work without binding | about 16 | :179-192, :884, :902; `Gl46FrameCopy.java:34-40` | Bind the draw framebuffer, restore after |
| Vertex array work without binding | 7 | :392-397, :1029, :1052-1053 | `glVertexAttribPointer` with the buffer bound. Format and binding are not separate in 4.1, so one vertex array per layout and buffer |
| Compute | 3 | :344, :362; `Gl46Formats.java:42` | None |
| Storage buffer binding | 12 | :343-367, :710-718, :942-953, :1032-1043, :1057, :1091 | Uniform buffer, buffer texture or data texture, block by block (2.6) |
| Image binding | 2 | :360, :365 | Attach the mip level to a framebuffer |
| Multi-draw indirect | 2 | :988, :1035 | A loop of plain draws |
| Multi-draw indirect with a GPU count | 2 calls, 4 binds | :1000-1002, :1024, :1037, :1041 | None: culling must be on the CPU |
| Texture barrier | 1 | :677 | None: copy first |
| Debug output | 4 | :1098, :1104, :1125; `Gl46Trace.java:45-57` | Do nothing |
| `glClearTexImage`, memory objects, semaphores | 36 | `Gl46Sharing.java`, `Gl46DeviceIdentity.java:89-100` | Vulkan only; not reached |

Already within 4.1: programs, samplers, sync objects, timestamp queries, uniform buffer binding, and the whole of the
saved-state scope (`Gl46Device.java:442-673`), which uses only queries from OpenGL 1.1 to 4.0.

Two things to watch in a bind-to-edit device:

- It touches more bindings than today's (the array buffer, the vertex array, the framebuffer, the texture on the active
  unit). A note at `Gl46Device.java:497-503` records that the game's own record of texture units 6 and 7 was wrong in
  every scope with Create, Flywheel, Sable and Veil loaded. So the new device must ask the driver before each
  bind-to-edit outside a scope, not trust the game's record.
- `Gl46Device`'s constructor is safe on 4.1: its `detect` uses only old queries (:74-107), and
  `Gl46DeviceIdentity.tryCurrent` returns nothing without the memory-object extension (:73-114).

## 2.5 The compute shaders

Twelve, all dispatched on the OpenGL device.

| Shader | What it does | Size of the work | The 4.1 way |
|---|---|---|---|
| `cull/sections.comp` | Frustum and depth-pyramid test for each section; writes the draw lists and their counts. Five passes: two for the view, two for the sun's maps, one for a lamp's shadow picture (`TerrainRenderer.java:1423, 1445, 1621, 1647`) | One per section slot, up to five times a frame | **The CPU.** Frustum, ring and facing tests on the CPU, where mirrors of the arithmetic exist. Occlusion is dropped, or done against a small read-back of last frame's pyramid, or by occlusion queries |
| `cull/pyramid.comp` | One mip level of the depth pyramid | About 11 levels | A fragment pass per level. Only worth having if occlusion culling is kept |
| `cull/parts.comp` | Tests Flywheel parts against the pyramid | One per part in view | The CPU (`PartCulling.hidden` exists), or dropped: it is only a saving |
| `exposure/histogram.comp`, `take.comp` | A 128-bin brightness histogram of the finished picture | One sample per 2 by 2 pixels | Draw weighted brightness into a small target, read it back, bin on the CPU |
| `nether/heat.comp` | One step of the Nether's heat, 128 by 48 by 128 cells laid on 1024 by 768 | 786,000 cells, two steps a frame while unsettled | A fragment pass. The seeds become a data texture |
| `water/ripples.comp` | One step of the ripple field, 256 by 256, two outputs | 65,536 cells, up to four steps | A fragment pass with two colour outputs. Its 16 KB of surfaces fits a uniform block |
| `water/foam.comp` | One step of the foam field, 256 by 256, two outputs | 65,536 cells, up to two steps | A fragment pass with two outputs. Its 128 KB of blocks becomes a data texture |
| `trace/depth.comp`, `mirror.comp`, `late.comp` | Write the rays' starts | The whole frame | **Go**: they serve the tracer |
| `trace/steady_sun.comp`, `bounce.comp`, `lamps.comp` | Steady the rays' answers | The whole frame | **Go**, likewise |

`J/core/SelfChecks.java:70-105` also carries two small compute shaders for the start-up check; they need replacing for
a 4.1 device.

## 2.6 Storage blocks outside compute

| Block | What it holds | Size | Found by | The 4.1 way |
|---|---|---|---|---|
| `Sections` (`S/lib/section_table.glsl:14`) | A section's origin, its mesh, 16 run ends | 96 bytes a slot, growing | `gl_BaseInstance` | The vertex shader needs only the origin: give it per draw as a uniform or a constant vertex attribute. The rest served culling and moves to the CPU |
| `Draws` (`S/lib/terrain_vertex.glsl:60`) | An origin | 16 bytes a draw | `gl_BaseInstance` | A uniform or constant attribute per draw |
| `QuadRecords` (`S/lib/terrain_vertex.glsl:15`) | Two normals, a tangent and UV bounds for each quad | 16 bytes a quad; 12.8 MB beside a 64 MB vertex block | `gl_VertexID >> 2` | A buffer texture (one more sampler in the vertex stage). Or back on each vertex: 20 bytes become 36 |
| `StructureDraws` (`S/lib/structure_draw.glsl:11`) | A matrix and four numbers | 80 bytes a draw | `gl_BaseInstance` | Uniforms per draw |
| `FarQuads` (`S/far/quad.glsl:7`) | The whole far mesh: far terrain has no vertex attributes at all | 16 bytes a quad in 32 MB blocks | `gl_VertexID >> 2` | A buffer texture. Or instanced quads with the 16 bytes as an attribute with a divisor |
| `FarPatches` (`S/far/quad.glsl:25`) | Origin, fade and cells of a patch; read in the vertex **and** fragment shaders | 48 bytes a patch | `gl_BaseInstance` | A uniform block array (1,365 patches fit 64 KB), or three uniforms per draw |
| `FarCover` (`S/far/terrain.frag:22`) | A bitmap | 2 KB | arithmetic | A uniform block |
| `Glyphs` (`S/text/prepared.vert:16`) | A glyph vertex | 32 bytes a vertex | `gl_VertexID` | Ordinary vertex attributes; it is a vertex buffer in all but name. `VertexLayoutDesc` needs a float type added |
| `Pieces` (`S/text/prepared.vert:26`) | A matrix and light | 80 bytes a piece | `gl_BaseInstance` | Uniforms per draw |
| `Traced`, `LampsRegion`, `LateGroups` | The rays' data | | | Go with the tracer |
| Flywheel's entries and capture (`flywheel/gbuffer_body.glsl:38, 51`) | Which instances to draw; captured vertices for the rays | growing | instance number | Capture goes. Entries become a buffer texture, or every instance is drawn |

`gl_BaseInstance` appears in five files, nine times. `gl_DrawID` is not used anywhere.

### The cost that matters

With no base instance and no multi-draw indirect, each section is a call to set its origin and a call to draw it.
Today the whole solid world is a handful of multi-draws. At thousands of sections a pass and up to five passes a frame
(the view twice, the sun's two maps, the lamps' pictures), **this is the main CPU cost of the port**, on a platform
whose OpenGL is translated to Metal call by call.

The way round it is to make draws fewer or cheaper:

- Bake a coarser origin into the vertices, so that many sections share one origin and one `glMultiDrawElementsBaseVertex`
  draws them all. `J/terrain/SectionRegions.java` exists; whether it groups sections in a way that suits this was not
  read.
- Cull harder on the CPU, so fewer sections are drawn at all.
- Draw the shadow passes less often (the engine already has `sunMapsWhenChanged`).

Which of these is needed can only be found by measuring on a Mac.

## 2.7 The upload ring and the arena

`J/gfx/buffers/UploadRing.java:33` makes a persistently mapped staging buffer, writes through it, flushes, and copies
on the GPU: 64 MB for terrain, 16 MB for structures, 12 MB for far terrain. It is the one consumer whose design depends
on persistent mapping. On 4.1 it becomes a CPU-side ring and `glBufferSubData` straight into the target, or
`glMapBufferRange` unsynchronised each frame. How it hitches will differ and must be measured: the owner's rule is that
hitch fixes change nothing seen, and this change is of that kind, but its timing is new.

`J/gfx/buffers/GeometryArena.java` uses only GPU-only buffers and copies; it works as it stands. Its quad records side
buffer is the `QuadRecords` block above.

## 2.8 Shader language

| In use | Files | The 4.10 way |
|---|---|---|
| `#version 460 core` | 71 of 71 | `#version 410 core`. The preprocessor copies the root file's first line as it is (`J/shader/GlslPreprocessor.java:79`) |
| `layout(binding = N)` on samplers | 61 files, 202 lines | Strip it, and have the device set each unit after linking. One is a macro (`FAR_SHADOW_UNIT`, `S/lib/lighting.glsl:317`) |
| `layout(std140, binding = 0)` on uniform blocks | 13 | `glUniformBlockBinding` after linking |
| `layout(std430) buffer` | 16 files, 24 blocks | Section 2.6 |
| Image uniforms, `imageStore`, atomics | 10, all compute | Go with compute |
| `gl_BaseInstance` | 5 | Section 2.6 |
| `layout(early_fragment_tests)` | 1 (`S/far/terrain.frag:12`) | Drop: a saving only |
| `layout(depth_greater)` and `depth_less` | 3 (`far/shadow.frag:7`, `terrain/shadow.frag:14`, `text/prepared.frag:18`) | Drop: the same picture, less early rejection |
| `dFdxFine`, `dFdyFine` | 1 (`S/terrain/gbuffer.frag:238`) | `dFdx`, `dFdy`. The driver then chooses the precision; **look at this on a Mac** |
| Explicit uniform locations, `#extension`, `gl_DrawID` | 0 | |

The preprocessor (138 lines) handles `#include`, puts `#define`s after the version line, and does not parse GLSL. A
4.10 variant from the same sources is practical:

1. Replace the version line and define `GL41`.
2. Strip sampler and block bindings by pattern, keep a table of name to unit, and set them after linking. The Vulkan
   device already renumbers bindings when it compiles (`ComputeDevice.java`'s header), so there is a precedent.
3. In the four library files that pull vertices from storage blocks, write `#ifdef GL41` branches by hand.

Nothing was compiled as 4.10. Syntax that 4.20 relaxed would only show in a real compile.

## 2.9 Sixteen samplers to a stage

Samplers declared after includes, across every variant:

| Program | Declared | Without the rays' samplers |
|---|---|---|
| `terrain/resolve.frag` | 24 | 15 to 17 (seven are the rays' answers) |
| `terrain/forward.frag` | 23 | Up to 18 with living water, foam and far shadows all on (three are the rays') |
| `foreign/light.frag` | 20 | Not worked out |
| `sky/volumetric.frag` | 10 | Fine |
| `bloom/bright.frag` | 9 | Fine |
| Everything else | 8 or fewer | Fine |

The limit counts samplers that survive linking. The rays' samplers are read under run-time tests today, so they count
unless compiled out with a define. With them out, `resolve.frag` and `forward.frag` are still at or just over the
limit. They need a written sampler budget: likely merging the two far-lamp maps, or packing the foam and ripple fields
into one texture. `T/terrain/TextureUnitsTest.java` already checks units against the shaders and is the place to hold
the budget.

Unit numbers above 15 are legal on a Mac (80 units in all); the limit is how many one stage uses.

## 2.10 Sizes, subsystem by subsystem

S, M and L are sizes against each other, not days.

| Subsystem | Port | Why | Size |
|---|---|---|---|
| The device core | Rote | About 100 call sites, one package | M |
| Shader variants | Rote | A preprocessor rewrite and a binding table; four library files by hand | M |
| Solid terrain's draw path | **Rework** | Draws listed by the CPU, an origin per draw | L |
| Culling | **Rework** | To the CPU; occlusion needs a new way or goes | L |
| The depth pyramid | Rote | A fragment pass per level | S |
| Shadow maps (sun, far, lamps) | Rework, follows terrain | The same culling and draws | M once terrain is done |
| Lights (the light grid, far lamps) | Rote | Textures and uniform arrays | S |
| G-buffer and resolve | Rote, with a sampler budget | | M |
| Blended terrain and water's surface | Rote, with a sampler budget | Already listed by the CPU | M |
| Water's simulations | Rote | Fragment passes with two outputs | S |
| Sky, clouds, light in the air | Rote | Full-screen fragment passes | S |
| The Nether's heat | Rote | A fragment pass | S |
| Exposure | Rework, small | The histogram made another way | S |
| Bloom, blur, the post chain | Rote, one risk | The 11 places that read their own target | M |
| Far terrain | Rework, moderate | Its mesh from a buffer texture or instanced quads | M |
| Text | Rework, small | Real vertex attributes | S |
| Moving structures | Rote | A matrix per draw | S |
| The Flywheel backend | Rework, small | See [04](04-host-and-other-mods.md) | M |
| Uploads and the arena | Rework, contained | Section 2.7 | M |
| Timers and diagnostics | Rote | Timestamp queries are in 3.3 | S |
| Self-checks and the capability gate | Rote | Requirements per device | S |
| Ray tracing, DLSS, Vulkan presenting, `trace/*` | Not to be had | Their programs must not be made | S to gate |

## 2.11 Tests

- **There are no tests of `gfx.gl46`** and nothing in the tests makes an OpenGL context.
- `T/testing/FakeDevice.java` stands in for the device in 37 test files, and says it can do everything. A second
  profile of it ("like 4.1": no compute, no persistent mapping) would let tests prove that the 4.1 path never calls
  `dispatchCompute`, `flushMapped` or `drawIndexedIndirectCount` and never passes a storage block.
- Shaders are compiled in tests by shaderc, on Windows only, as OpenGL 4.5 (`T/testing/GlslCompiling.java:42-53`). The
  same call is repeated with its own options in 11 other test files. A 4.10 compile would need adding in 12 places, or
  those gathered into one first.
- **Whether shaderc can check 4.10 sources is not known.** It compiles to SPIR-V, which expects explicit bindings that
  4.10 sources will not have. It needs a trial; another checker may be needed.
- `T/LayeringTest.java:45` names `gfx/gl46/` as the only package that may use OpenGL; `T/PackageLayersTest.java:41, 54`
  and `T/DevOnlyTest.java:95, 98` name it too. A `gfx.gl41` package is added to each.
- **A real 4.1 device can only be proven on a Mac.** NVIDIA's driver on Windows accepts 4.1 code but is lenient where
  Apple's is strict, so a Windows run of the 4.1 path proves the logic and not the port.

## What was read, inferred and not reached

**Read**: all of `gfx/api`, all of `Gl46Device.java` and its siblings but `Gl46Sharing`, both files of `gfx/buffers`,
`GlslPreprocessor`, the cull, exposure, heat and ripples compute shaders in full, the vertex library shaders,
`GlslCompiling`, `LayeringTest`, and the cited lines of `TerrainRenderer`, `FrameRays`, `GbufferTargets`, `SelfChecks`,
`GameRendererMixin`. Counts are from searches and one script over the shader tree.

**Inferred**: what Apple's driver offers beyond the dump (texture storage, buffer texture size, how well timer queries
behave); that the rays' samplers count against the limit unless compiled out; the sizes.

**Not reached**: each `readOwnPixels` site's real pattern; the fragment shaders' bodies for syntax 4.10 refuses;
`foam.comp` lines 70-156; `SectionRegions.java`. Nothing was compiled as 4.10.

## Sources for the platform facts

- [Apple M1 OpenGL capability dump](https://gist.github.com/teki/f7930067af35d5890294a1663ba82dc8)
- [Mac computers that use OpenCL and OpenGL graphics (Apple)](https://support.apple.com/en-ie/101525)
- [Unity manual: OpenGL Core details](https://docs.unity3d.com/Manual/OpenGLCoreDetails.html)
- [Iris: limitations](https://github.com/IrisShaders/Iris/blob/1.20.3/docs/usage/limitations.md)
