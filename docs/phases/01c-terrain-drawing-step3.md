# Phase 1, milestone 1C, step 3: GPU culling

Status: built, unit tested, and compared against vanilla by screenshot in one scene (a cave, 3840×2160, RTX 5090). Which solid sections to draw is now decided by a compute shader, with occlusion culling against a depth pyramid. Not yet checked above ground, while moving fast, or by the project owner.

## What exists

| Area | Classes and files | Notes |
|---|---|---|
| Section table | `terrain.SectionTable`; `shaders/lib/section_table.glsl` | One 32-byte slot per section with solid geometry: its coordinates and where its mesh is. Kept current from the streamer's notifications (`TerrainStreamer.OpaqueListener`); only changed slots are sent |
| Culling | `shaders/cull/sections.comp` | Frustum test, then an occlusion test of the section's box against the depth pyramid. Writes indirect draw commands into one list per mesh buffer, counting them with an atomic counter |
| Depth pyramid | `shaders/cull/pyramid.comp` | Farthest depth per region at every scale, built from the game's depth buffer each frame. Odd sizes take in an extra row or column so the result can only err towards drawing |
| Two passes | `TerrainRenderer.drawOpaque` | Pass 0 draws what was visible last frame; the pyramid is built from that; pass 1 tests everything in view, draws what is newly visible, and records visibility for next frame |
| Counted draws | `GfxDevice.drawIndexedIndirectCount` | The GPU reads how many commands to draw from the counter the compute shader wrote (`glMultiDrawElementsIndirectCount`); the CPU never learns the number in time to matter |
| Positions | `uCameraBlock`, `uCameraFraction` in `lib/terrain_frame.glsl` | A section's position is worked out in the shader from integer section coordinates and the camera's block, so precision does not fall with distance from the world's origin |
| Device | `dispatchCompute` with textures, images and uniforms; `ImageBinding`; `BufferUsage.CPU_READ_PERSISTENT` | Statistics come back through a persistently mapped buffer and a fence, a frame or more late, without waiting for the GPU |

Blended sections are still chosen and sorted on the CPU: there are few of them and their order matters.

## Decisions made while building

- **Two passes, not last frame's depth.** Testing against the previous frame's depth is simpler but shows holes for a frame when the camera turns. With two passes a section that has just come into view is drawn in the same frame.
- **Visibility is one number per slot, kept on the GPU.** A slot reused for another section may carry the old section's flag for one frame; the worst that does is draw a hidden section once.
- **When the table or the number of mesh buffers outgrows the culling buffers, they are remade** and every section counts as unseen, so pass 1 draws them all once.
- **Not done: region-level (hierarchical) culling.** Every slot is tested individually. At a few thousand sections that is a few dozen compute work groups; the hierarchy in the performance strategy is deferred until section counts make it worth measuring. (Built since, unmeasured: `docs/phases/10-region-culling.md`.)

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass, including four for the section table and section keys |
| Shaders compile and link | Dev client | No errors |
| Nothing is missing from the picture | `DevScreenshots` in the dark cave, 3840×2160, sampled every fourth pixel outside the overlay, toast and hotbar | Mean difference from vanilla 1.05 of 255. Pixels differing by more than 40: 0.135%, all in the parts of the frame holding the nether portal (animated texture and particles) and the torch flame, which move between the captures |
| How much is culled | Counts read back from the GPU, logged at the screenshot | 51 of 4,240 solid sections drawn. Vanilla draws 342 in the same view; the engine drew about 1,200 before this step |

**Not verified:** above ground and at long view distances; fast turning and flying (where a fault in the two-pass scheme would show as flicker or holes); sections changing while visible; other dimensions; other mods.

## Performance (one scene, read from the overlay, not a benchmark)

| | Before this step | With GPU culling |
|---|---|---|
| Frame time, median | 1.31 ms (763 fps) | 1.17 ms (857 fps) |
| Solid sections drawn | about 1,200 | 51 |
| Terrain drawing, CPU | 0.52 ms | 0.44 ms |
| World pass, GPU time | 0.37 ms | 1.15 ms |

Two things stand out and are not yet explained by measurement:

- **GPU time for the world pass went up**, although far less is drawn. The likely causes are the pyramid, rebuilt in full every frame (about a dozen compute dispatches at this resolution), each followed by a full memory barrier, and the uniform buffer being rewritten before each dispatch. On this card the frame is limited by the CPU, so the frame time still fell; on a slower card this would matter.
- **CPU time for terrain drawing fell only a little.** It no longer depends on the number of sections, but each draw and dispatch reads back and restores GL state (about twenty queries), and there are now around thirty such calls a frame.

Both are for phase 11 to measure and reduce: one state save around the whole terrain pass instead of one per call, a per-dispatch parameter block instead of rewriting the frame's uniforms, narrower memory barriers, and building only the pyramid levels the frame needs.

## Follow-up: the engine's fixed cost per frame (found by the project owner)

Looking at a wall that fills the screen, the project owner saw 550 to 600 frames a second and said it should be much higher. Per-stage timing was added (`diag.StageTimings`: CPU and GPU time for each stage of the terrain pass, on the overlay and in the development log) and the cause measured before anything was changed. All figures are at 3840×2160 in that wall view, from the development capture; vanilla's rate varied between 946 and 1,108 across these runs.

| | Engine, frames a second | Terrain pass CPU | of which blended | Terrain pass GPU |
|---|---|---|---|---|
| As first built | 613 | 0.436 ms | 0.234 ms | 0.285 ms |
| State saved once per pass, not per call | 719 | 0.304 ms | 0.197 ms | 0.268 ms |
| Blended meshes in buffers of their own | 819 | 0.204 ms | 0.111 ms | 0.264 ms |
| Blended sections kept in their own list; one clear instead of two | 923 (from a median frame of 1.083 ms) | 0.167 ms | 0.066 ms | 0.261 ms |

What the measurements showed:

- **The frame was limited by the CPU, not the GPU**, so the guesses recorded above (the pyramid, the memory barriers) were wrong about what mattered. The pyramid costs 0.075 ms of GPU time and about 0.025 ms of CPU.
- **The blended pass was more than half the cost.** Blended sections are not occlusion-culled, so all 327 in the view direction were drawn behind the wall; sorted by distance they alternated between mesh buffers, making hundreds of draw calls; and every call read back about 25 pieces of GL state.
- **Reading GL state is expensive** on this driver. `GfxDevice.preserveState()` now saves and restores once around a pass.

What remains, and what it would take:

- The engine's terrain pass now costs about 0.17 ms of CPU and 0.26 ms of GPU per frame in this view. Vanilla's whole frame here is about 1.0 ms, nearly all of it outside terrain (the game's tick, entities, particles, the interface, presenting the frame), which the engine does not touch.
- Blended sections hidden behind solid terrain are still drawn (0.066 ms). Culling them needs their visibility from the GPU, either read back a frame late or by moving their selection to the GPU.
- The frame's uniform buffer is still rewritten for every pyramid level.

## Technical debt introduced

- The frame's uniform buffer is rewritten about fifteen times a frame.
- `MAX_BLOCKS` (64 mesh buffers, 4 GB of mesh) is a fixed limit; beyond it solid terrain is not drawn at all. It should fall back to drawing without culling, or the limit should go.
- The G-buffer pass's draw order is whatever order the compute shader's work groups finish in, so there is no front-to-back ordering to reduce shading cost.
