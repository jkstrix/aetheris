# Phase 1, milestone 1C, step 1: the engine draws the terrain

Status: built, unit tested, and compared against vanilla by screenshot on an RTX 5090. While the engine is on, the world's terrain on screen is drawn by WorldRender from its own meshes, and Minecraft draws none. It is shaded to match vanilla on purpose. Step 2 (the G-buffer and GPU culling) is not started.

## What exists

| Area | Classes | Notes |
|---|---|---|
| Draw calls | `gfx.api.GfxDevice.drawIndexedIndirect`, `VertexLayoutDesc`, `SamplerDesc`, `TextureBinding`, `DrawState` and their `gfx.gl46` implementations | Multi-draw indirect. Every piece of GL state the draw changes is read first and restored after |
| Terrain renderer | `terrain.TerrainRenderer` | Frustum test per section; one indirect draw call per mesh buffer; opaque nearest first, translucent farthest first |
| Shaders | `assets/worldrender/shaders/terrain/forward.vert`, `.frag`, `lib/terrain_frame.glsl` | The first engine shaders loaded through the preprocessor from resources |
| Vanilla terrain off | `mixin.SectionCompilerMixin` | Wraps the three calls in `SectionCompiler.compile` that produce terrain geometry; block entities and the visibility graph are still built |
| Draw hook | `mixin.LevelRendererMixin` (`renderSectionLayer` HEAD) | Opaque at the game's solid layer, translucent at its translucent layer |
| Section keys | `scene.SectionKey` | The engine core no longer relies on Minecraft's packing class |
| Developer aid | `integration.DevScreenshots`, `gradlew runClientWorld -PdevShots` | Saves a screenshot from the engine and one from vanilla at the same spot, and logs who was drawing terrain at each |

## Decisions made while building

- **Forward first, deferred second.** The architecture's terrain pass writes a G-buffer. This step draws straight into the game's frame with vanilla's shading instead, because the open risk from milestone 1B was whether the meshes are right, and the only way to prove that is to compare with vanilla like for like. The forward pass stays useful afterwards: the engine's own translucent geometry is drawn forward in the final design too.
- **Vanilla's shading is reproduced from its own shader sources**, read from the client resources (this resolves research item R-1.2): the lightmap lookup and its clamp, the cutout thresholds (0.1 for the cutout layer, 0.5 for cutout mipped), the unmipped sampling of the cutout layer, the fog distance for both fog shapes and the fog blend, and NeoForge's `QuadLighter.calculateShade` for face shading, including the Nether's constant shade.
- **Quads the model marks as unshaded keep a flag** (`TerrainVertex.FLAG_UNSHADED`), since the engine applies face shading in the shader and must know when not to.
- **The draw restores state by reading it back**, not by assuming what vanilla had set. About twenty state queries per draw call; simple and safe, and to be measured.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | 43 pass |
| Shaders compile and link on the driver | Dev client | No errors |
| The engine's picture matches vanilla's | `DevScreenshots`: two 854×480 screenshots from the same spot, compared pixel by pixel outside the toast corner | Mean difference 1.0 of 255. 0.44% of pixels differ by more than 8 |
| What the differences are | Difference image | Faint full-screen rings, also over the sky and the held item: the game's vignette drifting between captures, not the engine. Isolated single pixels: texture samples falling the other side of a texel edge (see risks). No structured difference |
| The engine's picture is the engine's | The game's `countRenderedSections()` and the renderer's own count, logged at each screenshot | Engine picture: game 0 sections, engine 1,558 in 24 draw calls. Vanilla picture: game 305, engine 0 |

**Verified in one place only:** a forest at midday in the overworld. Not yet looked at: water and glass, caves and night, the Nether and the End, rain, underwater, resource packs, and any other mod.

## Known limits of this step

- **No occlusion culling.** The engine drew 1,558 sections where vanilla, which skips sections hidden behind others, drew 305. Step 2 adds GPU occlusion culling.
- **Translucent geometry is sorted by section, not within a section.** Vanilla sorts the quads inside each section too. Overlapping translucent blocks in one section (stained glass behind stained glass, water seen through glass) can blend in the wrong order.
- **Texture coordinates are 16-bit.** On this atlas (1024 wide) that is 1/64 of a texel, which shows only as isolated single-pixel differences. On a very large atlas (HD packs, heavy modpacks) the error grows and could show as bleeding at sprite edges. Phase 2 stores a sprite per vertex, which allows sprite-relative coordinates.
- **Dailies' readiness checks are not handled yet** (research item R-D.1): `countRenderedSections()` is now 0 while the engine is on.
- **The draw command and position buffers are rewritten twice a frame** with a plain buffer update. They move to the upload ring in step 2.

## Performance

Not measured beyond what the overlay shows. The overlay now reports sections drawn, draw calls, triangles and the CPU time of the engine's terrain drawing, next to the CPU and GPU time of the whole world pass, so the comparison with vanilla (F10) can be read directly.

## Technical debt introduced

- `DrawState` covers only what terrain needs (depth write and blend); depth is always tested and back faces always culled.
- `TerrainRenderer` is specific to the forward pass and owns its buffers; the render graph is not yet in the frame.
- Engine-off to engine-on rebuilds every vanilla section once (to make them hollow) and meshes every section once in the engine.
