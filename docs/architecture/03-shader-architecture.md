# Shader architecture

> **Status (2026-12-02).** Distant Horizons is not used ([14](14-own-far-terrain.md)): the paragraph on its LOD buffers in
> section 7 will not be built. Debug views are not graph passes (the render graph does not run the frame), and the
> Vulkan side's shaders are in `shaders/vk`, compiled to SPIR-V by the build. What is open is in the [engineering work list](../engineering-work-list.md).

Deliverable 4 of 10.

## 1. Scope

Aetheris has one built-in set of shaders. It does not load shaderpacks and has no shaderpack format. Resource packs can change materials and environments ([04-material-system.md](04-material-system.md)); they cannot replace engine shaders.

## 2. Source layout

```
assets/aetheris/shaders/
├── lib/            shared code, included by others
│   ├── frame.glsl        frame constants block
│   ├── packing.glsl      vertex and G-buffer encode and decode
│   ├── brdf.glsl         specular and diffuse BRDF
│   ├── depth.glsl        depth linearisation for both projections
│   ├── shadow.glsl       cascade selection and filtering
│   └── ...
├── terrain/        gbuffer.vert, gbuffer.frag, shadow.vert, shadow.frag
├── cull/           section_cull.comp, hiz_downsample.comp
├── lighting/       cluster_build.comp, deferred.frag, light_volume.comp
├── reflect/ water/ atmosphere/ post/
└── debug/
```

Files are GLSL 4.60 core. Engine code refers to programs by a logical name and a set of defines, never by file path.

## 3. Preprocessor

The engine runs its own preprocessor before handing source to the driver. It is pure Java and unit tested.

- `#include "lib/x.glsl"` with include guards by path, and cycle detection that reports the chain.
- `#define` injection for permutations.
- `#line` directives so driver errors map back to the original file and line.
- A stable hash of the fully expanded source, used as the cache key.

It does not parse or rewrite GLSL beyond that. There is no shader transformation of engine sources at runtime.

## 4. Bindings are explicit

Every uniform block, storage block, sampler and output has an explicit `layout(binding = …)` or `layout(location = …)` in source. Binding numbers come from one generated header (`lib/bindings.glsl`) written from a Java enum, so Java and GLSL cannot drift. No program is ever introspected to discover bindings.

| Binding kind | Examples |
|---|---|
| Uniform block 0 | frame constants: matrices, previous matrices, camera, time, sun and moon, exposure, jitter |
| Uniform block 1 | view constants for the pass (camera view, or one cascade) |
| Storage blocks | section table, renderable-world transforms, material table, light list, cluster grid, indirect commands |
| Samplers | atlases, G-buffer, depth, Hi-Z, cascades, volumes, lookup tables |

Frame constants are written once per frame into a ring-allocated buffer. A pass binds, it does not upload uniforms one by one.

## 5. Permutations

A program is a `(name, define set)` pair. Permutations are few and enumerated when the graph is built: quality tiers and feature toggles, not per-material variants. Materials are data in the material table, not shader variants, so adding a material never compiles a shader.

## 6. Compilation and stutter

- All programs a graph needs are requested when the graph is built. The frame does not start using a graph until its programs are ready; the previous graph (or vanilla rendering on first start) stays in use until then.
- Binaries are cached on disk under the game directory, keyed by source hash, `GL_RENDERER`, `GL_VERSION` and engine version. A cache hit skips compilation. A binary the driver rejects is deleted and rebuilt.
- With `GL_KHR_parallel_shader_compile`, completion is polled and the driver compiles on its own threads.
- A compile or link failure names the logical program, the defines and the mapped source line, and fails the graph build. A failed build leaves the engine in its previous state; it never activates a partial graph.

## 7. Foreign shaders

Three kinds of shader that the engine does not own still take part in the frame.

**Vanilla core shaders (lane B capture).** To put entities and block entities into the G-buffer, vanilla's `rendertype_*` shaders are extended with extra outputs when they are loaded. This is the one place the engine edits GLSL it did not write. The edit is done by a small, targeted patcher: it adds output declarations and assignments, verifies the expected anchors are present exactly once, and leaves the source untouched and logs once when they are not. Flight Goggles Compat uses the same anchored-patch approach on Flywheel's shader (`VeilFlywheelOutputs.patch`).

Veil rewrites the same shaders when its dynamic buffers are on ([A4]). Two patchers on one source must be ordered and must agree on output locations. That is research item R-9.1 and blocks lane B for vanilla shaders when Veil is present until resolved; lane A is unaffected.

**Flywheel.** The engine does not patch Flywheel's shaders. Flywheel geometry reaches lane B through a Aetheris Flywheel backend with its own shaders ([08-create-and-aeronautics.md](08-create-and-aeronautics.md)).

**Distant Horizons.** The engine binds its own program for LOD buffers inside `DhApiBeforeBufferRenderEvent` and reads Distant Horizons' vertex layout at attribute locations 0, 1 and 2 ([A3]).

## 8. Backend neutrality

Engine code asks `gfx` for a pipeline by logical name; only `gfx.gl46` knows that this means a GLSL program. For a Vulkan implementation the same sources would be compiled to SPIR-V. The sources already follow the rules that makes possible: explicit bindings and locations, no legacy built-ins, no reliance on program introspection. The differences that would remain (clip-space depth range, Y direction) are isolated in `lib/depth.glsl` and the `gfx` pipeline description.

## 9. Debugging

- Every program and every pass is labelled with `glObjectLabel` and wrapped in a debug group, so captures in RenderDoc or NVIDIA tools read as a list of named passes.
- Debug views show any G-buffer channel, cascades, cluster occupancy, voxel volumes, Hi-Z levels, lane classification, overdraw and motion vectors. They are graph passes that replace the final output.
- Shaders are not reloaded while the game runs: the programs are compiled when the renderers are made, as the engine switches on, and nothing compiles them again on a resource reload (F3+T, a resource pack change, or the dev remote's `reload`). A changed shader is seen after a restart of the game (review TD17). The Vulkan side's own shaders (`shaders/vk`) are read from the mod's jar, not through the game's resources, and the game uses the SPIR-V the build compiled from them (`gfx.vk.ShippedSpirv`): starting the dev game builds that again, so a changed one is seen after a restart too.
