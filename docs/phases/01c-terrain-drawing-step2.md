# Phase 1, milestone 1C, step 2: the G-buffer

Status: built, unit tested, and compared against vanilla by screenshot at 3840×2160 on an RTX 5090. Solid and cutout terrain now goes through the engine's G-buffer and a full-screen resolve. The picture still matches vanilla on purpose. GPU culling is not started.

Also in this step: translucent quads are sorted within each section (a fault the project owner found in step 1: stained glass faces behind other glass faces were missing).

## What exists

| Area | Classes and files | Notes |
|---|---|---|
| G-buffer | `terrain.TerrainRenderer` (`ensureGbuffer`), `shaders/terrain/gbuffer.vert`, `.frag` | Five layers at the size of the game's frame: albedo (RGBA8, alpha marks engine terrain), normal (RGB10_A2, octahedral, alpha marks unshaded surfaces), material (RGBA8: roughness, metallic, ambient occlusion), light (RGBA8: block and sky), depth (R32F). Its depth attachment is the game's own depth texture |
| Resolve | `shaders/terrain/resolve.frag`, `shaders/lib/fullscreen.vert` | Full-screen pass into the game's frame, for pixels the engine's terrain covers; applies the game's shading from the layers |
| Shared shader code | `shaders/lib/terrain_frame.glsl`, `lib/terrain_vertex.glsl` | Frame uniforms, vertex decoding, and the game's lightmap, face-shade and fog formulas, used by all three terrain programs |
| Device | `GfxDevice.drawFullscreen`, `clearColor`, a target parameter on `drawIndexedIndirect`; `Gl46Device.SavedState` | Draws into an engine framebuffer restore the bound framebuffer and viewport as well |
| Layer viewer | F8 (`TerrainRenderer.DebugLayer`) | Cycles: finished picture, base colour, surface direction, light, ambient occlusion, distance |
| Translucent sorting | `terrain.TerrainStreamer` (`sortedFarthestFirst`, `resortTranslucent`) | Farthest first within each section; re-sorted when the camera has moved a block; at most 16 sections a frame, nearest first |
| Developer aid | `integration.DevScreenshots` | Now also saves a screenshot of each layer |

## Decisions made while building

- **The resolve runs straight after the terrain pass**, at the game's solid layer, not later at the translucent layer as the pipeline document drew it. Things the game blends over terrain before its translucent layer (entity shadows, block-breaking cracks, the block outline) need the terrain's colour to be there already. Passes that need the whole opaque scene (ambient occlusion, reflections) will be added as later passes; this is a change to the order in `docs/architecture/01-pipeline.md`, section 1, which should be updated when those passes are designed.
- **The G-buffer is remade whenever the game's frame size or depth texture changes**, checked every frame. This is requirement D2 from the Dailies scan (a video export resizes the frame mid-session).
- **Roughness and metallic are written as 1 and 0** for every surface until phase 2 supplies materials. Nothing reads them yet.
- **Depth is also written to an R32F layer.** The resolve needs depth to place fog, and the game's depth texture cannot be sampled while it is the bound framebuffer's depth.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | 44 pass, including one for translucent order as the camera moves |
| The stained glass fault | Project owner, in game | Confirmed fixed |
| G-buffer picture against vanilla | `DevScreenshots` at 3840×2160 in a cave with glass, a torch and rain; average colour of 25×25-pixel patches at seven places | Six places agree within 1 to 3 of 255 on every channel. The seventh had an experience orb in front of it in one picture |
| Layers hold what they should | Screenshots of each layer | Normals: floor up, ceiling down, walls by axis. Light: red near the torch, green where the sky reaches. Ambient occlusion: darker in corners, near 1 on open faces. The ceiling's occlusion is near 1 while its face shade is 0.5, so shade is not also baked into occlusion |
| Who draws terrain | Counters logged at each screenshot | Engine picture: game 0 sections, engine 1,374 in 22 draw calls. Vanilla picture: game 307, engine 0 |
| Frame time at 3840×2160 with the engine on | Overlay in the screenshots | About 1.6 to 1.8 ms median. Not compared with vanilla under the same conditions |

**The cave comparison was taken with a Night Vision effect active** (pointed out by the project owner). The comparison is still valid, because the engine and vanilla both read the game's lightmap and Night Vision works by brightening it. But it means real darkness was not compared: deep shadow, the falloff at the edge of torchlight, and the dim end of the lightmap. The light layer screenshot is unaffected, since it shows block and sky light before the lightmap is applied.

**Real darkness was then compared in a second capture**, with the player's effects removed and the weather cleared first (`DevScreenshots` now does both). Same cave, 3840×2160, whole picture sampled every fourth pixel outside the overlay, toast and hotbar:

| Pixels | Mean difference of 255 | Notes |
|---|---|---|
| All sampled (456,153) | 1.49 | 2.4% differ by more than 8 |
| Dark only: where vanilla is below 40 of 255 (68% of the picture) | 1.06 | 2.4% differ by more than 4 |

The larger differences sit where the scene moves between the two captures: a nether portal's animated texture and its particles on the right of the frame, and the torch flame. They were not separated from the engine's own differences by measurement, only by looking at the two pictures, which show the same darkness, the same torchlight falloff and the same glass.

**Not verified:** a whole-image pixel comparison in the first, rainy capture (rain and a moving experience orb made it meaningless); resizing the window while the engine is on; any dimension but the overworld; any other mod.

## Known limits

- No occlusion culling yet: the engine draws about four times the sections vanilla does here.
- Albedo is stored in 8 bits before lighting is applied, where vanilla multiplies in floating point and stores once. The difference is within the 1 to 3 levels measured. The HDR scene target in phase 3 removes it.
- The engine's video memory use is now about 480 MB at 3840×2160 in this scene: 256 MB of mesh buffers, 158 MB of G-buffer and frame buffers, 64 MB of upload ring.
