# Resource management

Deliverable 3 of 10. GPU memory, CPU memory, streaming, lifetimes and budgets.

## 1. Principles

- Every GPU allocation goes through `gfx` and is charged to a budget category when created and credited when destroyed. Nothing calls a raw `glGen*`.
- Budgets are enforced, not just reported: when a category is over budget its owner sheds load in a defined order.
- Large data lives in a few big buffers with sub-allocation, not in many small GL objects.
- The render thread never waits on disk or on a worker. Workers never touch GL.

## 2. Budget categories

| Category | Contents | Shedding order when over budget |
|---|---|---|
| `MESH` | geometry arena, index buffer, section metadata | reduce far-section detail, then evict farthest sections |
| `TEXTURE` | atlases (albedo, normal, material), probe textures, lookup tables | drop top mip levels of PBR atlases, then anisotropy |
| `SHADOW` | cascade depth and colour arrays | lower cascade resolution one step at a time |
| `REFLECTION` | probes, planar target, reflection history | fewer probes, half-resolution reflection |
| `ATMOSPHERE` | sky lookup tables, cloud and fog volumes | lower froxel and cloud resolution |
| `FRAME` | G-buffer, HDR scene, Hi-Z, histories | internal resolution scale |
| `VOLUME` | voxel occupancy and radiance cascades | fewer cascades, then smaller extent |
| `STAGING` | persistent-mapped upload rings | fixed size, never sheds |

The total budget defaults to a share of dedicated VRAM, read from `GL_NVX_gpu_memory_info` when present. Without that extension the total comes from configuration. The tracker reports both the engine's own accounting and, when the extension exists, the driver's figure for available memory, so drift between the two is visible.

## 3. Geometry arena

Section meshes are stored in a shared arena, not one buffer per section.

- The arena is a list of large immutable-storage buffers (blocks of 64 MiB by default). Each block has a free-list allocator with coalescing.
- A section's mesh is one contiguous vertex range per pass (opaque, translucent). All quads use one shared index pattern, so there is a single global index buffer sized for the largest section and no per-section index data.
- A draw is an indirect command: `count`, `firstIndex = 0`, `baseVertex = range start`, `baseInstance = section index`. The vertex shader reads the section's origin and renderable-world index from a section table by `gl_BaseInstance`.
- Fragmentation is controlled by a background defragmenter: each frame it may move a bounded number of bytes from the emptiest block with `glCopyNamedBufferSubData`, then patch the section table. A block that becomes empty is released.

The allocator is pure Java with no GL and is unit tested (allocation, free, coalescing, fragmentation bounds, defragmentation plans).

## 4. Uploads and staging

- CPU to GPU transfer uses persistent, coherent-off mapped ring buffers (`glBufferStorage` with `MAP_PERSISTENT`). A worker writes mesh bytes into its own native memory; the render thread copies into the ring and issues `glCopyNamedBufferSubData` into the arena.
- Each ring segment is guarded by a fence. A segment is reused only after its fence signals, so the driver is never forced to stall.
- Uploads per frame are capped by bytes and by time. The cap adapts to the frame budget: when the frame is under budget, more is uploaded.
- Per-frame dynamic data (section table deltas, light lists, frame constants) uses the same ring mechanism.

## 5. Section streaming

```
            ┌─────────┐  dirty / loaded   ┌──────────┐  snapshot (render thread)
 world ───► │ tracker │ ────────────────► │ scheduler│ ───────────────┐
 events     └─────────┘                   └──────────┘                ▼
                                               ▲               ┌─────────────┐
                                  priority:    │               │ mesh workers│  (own pool)
                                  near, in view│               └──────┬──────┘
                                  shadow-visible                      │ packed mesh
                                               │                      ▼
                                          ┌────┴─────┐  capped  ┌──────────┐
                                          │  arena   │ ◄─────── │ upload   │ (render thread)
                                          └──────────┘          └──────────┘
```

- **Tracker.** Sources: `ChunkEvent.Load` and `ChunkEvent.Unload`, the public funnel `ViewArea.setDirty(int, int, int, boolean)` for block and light changes, `LevelRenderer.allChanged()` and `setLevel` for resets. `ClientChunkCache.updateViewRadius` drops chunks without an event, so the tracker also reconciles against the chunk cache when the view radius changes. (All from `docs/analysis/01` §2.)
- **Snapshot.** Block states and NeoForge model data are captured on the render thread, as vanilla does with `RenderRegionCache`. Workers then mesh without touching live block data.
- **Light.** Vanilla workers read light live. The engine does the same to begin with and records it as a known race that vanilla shares; sections are re-meshed on the light update that follows.
- **Workers.** A dedicated pool, not `Util.backgroundExecutor()`, so engine meshing cannot starve vanilla's own tasks or other mods. Size is `max(1, cores − 2)` by default.
- **Priority.** Camera-visible near sections first, then shadow-visible, then the rest by distance. Priorities are recomputed when the camera moves a section.
- **Cancellation.** A section that is unloaded or dirtied again while queued is cancelled or restarted; a finished mesh for a stale version is dropped.

Meshing outside the camera frustum is what makes shadows and reflections of off-screen terrain possible (constraint C5).

## 6. Textures

- The block atlas stays vanilla's. PBR companion atlases (normal, material) are built to the same sprite rectangles, read from `TextureAtlasStitchedEvent.getAtlas().getTextures()`, so one UV addresses all three.
- Companion atlases are built off the render thread into native memory and uploaded in mip-sized slices across frames.
- Sprites with no PBR source get generated defaults (flat normal, material defaults from the material definition), so the atlases are always complete.

## 7. Shaders and pipelines

Programs are compiled when the graph is built, not at first use. Program binaries are cached on disk keyed by source hash, driver string and engine version, and loaded with `glProgramBinary`. `GL_KHR_parallel_shader_compile` is used when present so a rebuild does not block the frame. See [03-shader-architecture.md](03-shader-architecture.md).

## 8. Lifetimes

| Lifetime | Examples | Managed by |
|---|---|---|
| Engine | device, arenas, staging rings, program cache | `EngineController` |
| Level | section storage, voxel volumes, probes | level load and unload |
| Graph build | G-buffer, HDR scene, cascades, pipelines | render graph rebuild |
| Frame | transient targets inside one frame | graph compiler (aliased) |

Switching to `VANILLA` destroys everything down to the device. A leak check at that point compares the budget tracker to zero and logs any category that is not empty; the same check runs in tests.

## 9. Reporting

The debug overlay and the `/worldrender` client command report, per category: bytes in use, budget, peak, allocation count. Also frame time by pass (CPU and GPU, from timer queries), draw commands issued, sections total, visible, culled by frustum and by occlusion, mesh count, upload bytes this frame, and queue depths. The same numbers are available as a structured snapshot for tests and for logging to a file.
