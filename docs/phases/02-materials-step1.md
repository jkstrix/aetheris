# Phase 2, step 1: normal and specular maps reach the G-buffer

Status: built, unit tested, and run with the reference pack (Prime's HD Textures 32x) at 3840×2160 on an RTX 5090. The G-buffer now holds per-pixel normals, roughness, reflectance, pack ambient occlusion and emission. Nothing lights with them yet, so the finished picture barely changes; the layers are viewable with F8. Not yet checked by the project owner.

This step also found and fixed the real cause of the low frame rates the project owner had been seeing: the engine's own overlay.

## What exists

| Area | Classes and files | Notes |
|---|---|---|
| Atlas images | `material.AtlasImage`, `material.PbrAtlases` | An image laid out exactly like the block atlas, filled with a "nothing special" default, with each texture's map drawn in its place and mip levels made texture by texture |
| Loading | `integration.material.McPbrAtlases`, `mixin.TextureAtlasAccessor` | On `TextureAtlasStitchedEvent` for the block atlas: for every texture, looks for `name_n.png` and `name_s.png` beside it in the active packs. An accessor mixin reads the atlas's size and mip count |
| Upload | `GfxDevice.writeTexture`; `TerrainRenderer.setPbrAtlases` | Remade only when the game rebuilds its atlas. The game's pixel-unpack settings are set to defaults for the upload and restored |
| Shaders | `terrain/gbuffer.vert`, `.frag`; `lib/terrain_vertex.glsl` (`terrainTangent`); `lib/terrain_frame.glsl` (`packNormal`) | The vertex's tangent angle and mirror flag, stored since milestone 1B, are used for the first time: the map's normal is turned into world directions with the surface's own frame |
| G-buffer contents | | Normal: per pixel. Material: roughness (1 minus LabPBR smoothness), reflectance as LabPBR codes it, ambient occlusion (vertex times map), porosity and subsurface as coded. Light: emission in its third channel |
| Layer viewer | F8 | Three more layers: roughness, reflectance (metals shown gold), light given off |

## Decisions made while building

- **LabPBR 1.3 is read as it is, and its codes are kept in the G-buffer** (reflectance 230 and above naming a metal; porosity and subsurface sharing a channel). Decoding them is the lighting pass's job, in phase 3, where what they mean is used.
- **Textures with no maps get defaults** that describe a flat, fully rough, 4% reflective surface giving off no light, so the atlases are always complete and the shader has no special cases.
- **Mip levels are made per texture**, so one texture's normals never blend into its neighbour's.
- **Animated textures use their companions' first frame.** Recorded as a limit.
- **The material table and per-vertex material ids are not built yet.** Everything in this step comes from the atlases alone. The vertex's material field is still 0.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass, including four for the atlas image |
| The pack's maps are found | Log line at resource load | 2048×2048 atlas, 5 levels; of 2,690 textures 512 have a normal map and 472 a specular map; built in 159 ms |
| Maps reach the G-buffer | Screenshots of the normal and roughness layers | Both show per-pixel detail following the textures, where before they were flat per face |
| No GL errors or crashes | Dev client | None |

**Not verified:**

- **Whether the normals point the right way.** The layer shows detail, but which way a bump leans can only be judged once something lights it. LabPBR's green channel runs down the texture; the code follows that, and the mirror flag is applied, but a sign error here would look plausible in the layer view and wrong under light. This is the first thing to check in phase 3.
- The finished picture against the same pack in vanilla. With normals now varying per pixel, the vanilla-style face shading varies with them, so the two are expected to differ slightly, and were not compared.
- Resource reload while in a world; packs with larger textures; emission, since the reference pack's maps read so far have none.

## The frame rate problem, found at last

The project owner had reported 550 to 600 frames a second facing a wall. Three fixes to the terrain pass followed (step 3's report), each measured, and each helped, but a capture in this step showed vanilla at 1,915 frames a second and the engine at about 450 in the same view, with the engine's terrain pass accounting for only 0.14 ms of CPU.

Whole-frame timing was added (`diag.FrameSegments`: the frame split at four points the game passes every frame, measured for whichever renderer is in use):

| Segment, ms | Engine, full overlay | Vanilla | Engine, summary overlay | Vanilla (same run) |
|---|---|---|---|---|
| Before the world | 0.039 | 0.004 | 0.018 | 0.004 |
| Drawing the world | 0.499 | 0.216 | 0.337 | 0.201 |
| After the world (hand, interface) | **1.356** | 0.276 | 0.164 | 0.159 |
| Between frames | 0.162 | 0.142 | 0.207 | 0.127 |
| Total | 2.055 | 0.638 | 0.726 | 0.491 |
| Frames a second, game's count | 466 | 1,430 | 1,226 | 1,828 |

The engine's overlay had grown to about 28 lines. Laying out that much text costs about a millisecond every frame, the same reason the game's own F3 screen lowers the frame rate. With the engine off the overlay is two lines, so every engine-against-vanilla comparison made with the overlay showing was skewed against the engine, including the project owner's own readings and the figures in step 3's report.

What was wrong along the way, for the record:

- The first guess, that the GPU (the depth pyramid) was the cost, was wrong. Per-stage timing showed the frame was limited by the CPU.
- The second conclusion, that batching the overlay's draw calls would fix it, was stated as confirmed before it was measured, and was wrong: the cost is in laying out the text, not in sending it.

What was changed:

- F9 now steps through hidden, a two-line summary, and the full report. The summary is the default and is what frame rates should be read from. The full report says on its last line what it costs.
- The overlay's backgrounds and text are each drawn as one batch.

Where the engine stands after that, in this view (a wall close up, 3840×2160, with the 32x pack): about 0.24 ms a frame slower than vanilla, of which 0.14 ms is in drawing the world and 0.08 ms between frames.

## Technical debt introduced

- The dev instance's `run/resourcepacks` now holds a copy of the reference pack, and `run/options.txt` enables it. Both are outside the repository (`run/` is ignored). The pack's licence is all rights reserved: it must stay out of the repository and out of anything distributed.
- `GuiGraphics.drawManaged` is deprecated in this version of the game; the overlay uses it because nothing else batches.
