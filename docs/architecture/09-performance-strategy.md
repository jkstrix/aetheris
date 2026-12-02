# Performance optimisation strategy

> **Status (2026-12-02).** The owner's budget since 2026-11-29 is 5 ms for the whole engine at 3840 by 2160, 200
> frames a second ([14](14-own-far-terrain.md)), in place of the targets of section 1, which are kept as they were set.
> The engine has been measured since: see the phase reports (`docs/phases/06-measured-at-4k.md` and the
> `15-cost-of-...` reports). Distant Horizons is not used, so its row in the table of large ranges does not apply, far
> terrain being the engine's own. What is open is in the [engineering work list](../engineering-work-list.md).

Deliverable 10 of 10.

## 1. Targets

| Hardware | Resolution | Target | Frame budget |
|---|---|---|---|
| RTX 5080 | 2560×1440 | 144 FPS | 6.9 ms |
| RTX 5080 | 3840×2160 | 90 FPS | 11.1 ms |
| RTX 5070 | 2560×1440 | 90 FPS | 11.1 ms |

Also required: stable frame pacing (99th percentile frame time within 1.5× the median in a steady scene) and no visible shader compilation stutter after the loading screen.

These are targets, not measurements. Nothing has been profiled yet. Every figure below is a budget to design against and to check with the profiler; phase 11 replaces budgets with measured numbers, and any optimisation decision after phase 1 must cite a measurement.

The frame budget is shared with the game: tick work, vanilla's entity and block entity rendering, and other mods run on the same thread. The engine's own budget is therefore set at about 60% of the frame.

## 2. Pass budgets

GPU time at 1440p on the RTX 5080 target, engine share about 4.2 ms.

| Pass | Budget |
|---|---|
| Culling (compute, all views) | 0.15 ms |
| Shadow cascades | 0.80 ms |
| G-buffer terrain | 0.70 ms |
| Volumes (occupancy and radiance updates) | 0.30 ms |
| Hi-Z, ambient occlusion, screen-space indirect | 0.45 ms |
| Deferred lighting | 0.50 ms |
| Atmosphere, fog, clouds | 0.50 ms |
| Reflections | 0.40 ms |
| Water and own translucents | 0.20 ms |
| Composite and post | 0.20 ms |

CPU time on the render thread, engine share: 1.0 ms per frame in a steady scene, of which uploads may take up to 0.5 ms.

Quality tiers scale these: each pass has explicit knobs (resolution scale, sample counts, cascade count, volume extent) and the tiers are sets of knob values. The dynamic scaler moves knobs within a tier when the measured frame time leaves the budget.

## 3. GPU-driven terrain

The CPU does not decide per section what to draw.

1. **Section table.** One row per loaded section: bounds, mesh ranges, renderable-world index, flags. Updated incrementally through the staging ring.
2. **Hierarchical culling in compute.** Sections are grouped into regions (8×4×8 sections). A compute pass tests regions, then the sections of surviving regions, against the view frustum and against the previous frame's Hi-Z depth pyramid, and writes compacted indirect commands and a count.
3. **Submission.** One `glMultiDrawElementsIndirectCount` per pass per view. The count stays on the GPU; nothing is read back to draw.
4. **Two-phase occlusion.** Sections visible last frame are drawn first; the Hi-Z pyramid is rebuilt; sections that were occluded last frame are re-tested and the newly visible ones drawn. This removes the one-frame lag of pure previous-frame occlusion.
5. **Statistics** are read back asynchronously, a few frames late, for the overlay only.

Each shadow cascade and each reflection view runs the same culling with its own volume. Shadow cascades skip occlusion culling for the near cascades, where it rejects little.

Expected effect: draw submission cost is constant with view distance on the CPU, and overdraw falls sharply in caves and dense builds. To be measured against vanilla's per-section draw loop, which issues one draw per section per layer ([A1] §2).

## 4. Mesh size

Vertex data is the main VRAM and bandwidth cost of terrain.

| Field | Vanilla `BLOCK` format | Engine format |
|---|---|---|
| Position | 3 × f32 | 3 × u16, section-local fixed point |
| Colour | 4 × u8 | 4 × u8 |
| UV | 2 × f32 | 2 × u16 |
| Light | 2 × i16 | 2 × u8 |
| Normal and tangent | 3 × i8 + pad | 4 × u8 (octahedral normal, tangent angle and sign) |
| Material id, flags | none | u16 + u16 |
| **Bytes** | **32** | **20** |

Section-local positions need a range of about −2 to 18 blocks because models may extend outside their block; 16 bits over that range gives a step of 1/3276 block.

No per-section index data: all quads share one index pattern.

## 5. Meshing throughput

- Dedicated worker pool; the render thread only snapshots and uploads ([02](02-resource-management.md) §5).
- Worker-local scratch buffers in native memory, reused between tasks. No per-quad allocation.
- Face culling against neighbours and merging of identical ambient occlusion happen in the mesher. Greedy quad merging is not used for near terrain, because per-face texture variation and connected textures from mods make it rarely applicable; it is revisited with measurements in phase 11.
- The scheduler bounds work per frame by time, not by count, so a teleport does not stall the frame.

## 6. Shadows

- Cascade count and resolution come from the quality tier; resolution scales with the `SHADOW` budget.
- Far cascades update on alternate frames. A cascade is re-rendered only when its volume moved by a texel, a caster inside it changed, or a moving structure intersects it.
- Static and dynamic casters are separated: a cached static depth layer per far cascade is copied, then moving structures are drawn over it.

## 7. Lighting

- Clustered: lights are binned into a view-space froxel grid in compute. The deferred shader loops only over the lights in its froxel.
- Light occlusion through the occupancy volume is evaluated per light at reduced resolution and denoised, with full-resolution contact shadows near the surface.
- The radiance volume is cascaded: fine near the camera, coarse far away, each cascade updated on a schedule.

## 8. Resolution and temporal reuse

- Ambient occlusion, screen-space indirect, reflections and volumetrics run at half resolution with depth-aware upsampling and temporal accumulation.
- Internal resolution scaling is a `FRAME` budget knob: the G-buffer and lighting can run below output resolution with a spatial upscale. A temporal upscaler depends on jitter for foreign geometry (research item R-11.2).

## 9. Frame pacing

- All shader programs compile before a graph is used ([03](03-shader-architecture.md) §6). Program binaries are cached on disk.
- No allocation of GL objects inside a frame after the graph is built. Transient targets are pooled by the graph.
- Uploads are fenced and capped; the cap adapts to measured frame time.
- No synchronous readback. Queries and statistics are read when available.
- Java allocation on the render path is avoided: frame data is in pre-allocated native buffers. The profiler tracks allocation per frame so regressions are visible.

## 10. Scale cases

| Case | Pressure | Measure |
|---|---|---|
| Very large Distant Horizons range | LOD draw count is Distant Horizons' own (one draw per buffer); engine cost is shading | Shading cost is per pixel and independent of range; LOD shadow casting limited to the far cascade |
| High view-distance servers | Section count | GPU culling; `MESH` budget eviction by distance; region-level culling |
| Create megabases | Thousands of instances and block entities | Engine Flywheel backend with indirect draws and compute culling; block entities outside the frustum and beyond a distance are skipped by vanilla already |
| Large airships | Many sections with a moving transform | Per-structure transform in the section table; culling in structure space; structure-local shadow map |

## 11. Measurement

Built in phase 1 and used by every later phase.

| Tool | Reports |
|---|---|
| CPU scopes | Time per named scope on the render thread and workers |
| GPU timer queries | Time per pass, read back a few frames late |
| Frame statistics | Draw commands, sections total / visible / frustum-culled / occlusion-culled, triangles, upload bytes, queue depths |
| Memory tracker | Bytes per budget category, peak, driver-reported free VRAM where available |
| Frame-time histogram | Median, 95th and 99th percentile, worst frame over a window |
| Benchmark mode | A recorded camera path replayed with fixed time steps; writes a CSV of the above for comparison between builds |

A change claimed as an optimisation is accepted with a benchmark comparison attached to its phase report.

## 12. What is deliberately not optimised early

Listed so it is not mistaken for oversight.

- Greedy meshing, mesh shaders and meshlets: deferred until the baseline is measured.
- Sparse buffers for the arena: optional extension; block-based arenas work everywhere.
- Multi-GPU: OpenGL offers no usable route. The `gfx` interface is per-device and does not preclude it for another backend.
