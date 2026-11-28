# Phase 3, step 2: shadows cast by terrain

Status: built and run on an RTX 5090 with the reference pack. Checked by the project owner by eye over several rounds (see the last section); verdict after the final fix: "much better". Shadow stability at low sun was the subject; other conditions are listed under "Not verified".

This replaces step 1's stand-in, where the game's sky light decided how much sun reached a surface. That stand-in is still used beyond the shadow map's reach.

## What exists

| Area | Where | Notes |
|---|---|---|
| Shadow map | `TerrainRenderer.updateShadow`, `drawShadowMap` | One square depth picture of the terrain as the sun or moon sees it, centred on the camera: 4096 texels across 96 blocks either way by default (about 21 texels a block), reaching 256 blocks along the light. It moves in whole texels so shadows do not shimmer as the camera moves |
| Choosing what to draw | `cull/sections.comp`, pass 2 | The culling shader fills a third list of draw commands with every section inside the map's bounds. No CPU work per section |
| Drawing it | `terrain/shadow.vert`, `.frag` | Depth only. Cutout textures (leaves) cast the shadow of their texture. Depth is pushed back by the surface's slope, in the shader |
| Reading it | `terrain/resolve.frag`, `castShadow`, `sunArrives` | Sixteen blended reads over a disc 2.5 texels in radius, each compared with the face's own depth at that place (see the last section). Fades to the sky-light stand-in over the outer 15% of the map |
| Device | `GfxDevice.clearDepth` | New call, with its GL and test implementations |
| Settings | `shadows`, `shadowDistance` (32 to 256), `shadowResolution` (2048, 4096, 8192) | On the video settings screen under Lighting; applied at once |
| Layer viewer | F8, "how much of the sun's light arrives" | White where the sun reaches, black in shadow |
| Frame uniforms | 448 bytes | The shadow matrix and its settings added |

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None after one fix (`cast` is a reserved word in GLSL) |
| A wall shades the ground beside it | Capture at time 9000, sun in the west | The showcase wall's shadow lies on the floor east of it with a clean edge; the wall's east face is unlit |
| The sunlight layer | Same capture | Black exactly where the picture is in shadow |
| Cost | Stage timings, same scene | Shadow stage 0.035 ms CPU, **0.54 ms GPU**: more than three times all the rest of the terrain pass together (0.16 ms) |

**Not verified:** shadows while moving (shimmer, the map's edge passing over things); low sun, night and moonlight; shadow acne and detached shadows at other sun angles; leaves; the three resolutions and the distance slider; frame cost at 3840×2160; what happens with more than 64 mesh buffers (the shadow map is then skipped along with GPU culling).

## Known gaps

- **Only terrain casts and receives.** Entities, block entities, the player and the hand neither cast shadows nor are shaded by them. Water and glass cast none and are still lit by the game.
- **One map, not several.** Sharpness is the same near and far, and shadows end at the map's edge. Cascades (a sharp map near the camera and coarser ones beyond) are the usual answer.
- **The map is redrawn in full every frame.** Most frames nothing in it has changed; redrawing only when the sun has moved a texel, the camera has crossed one, or a section inside it has changed would remove most of its cost.
- **Shade is flat.** Shadowed surfaces get only the game's light levels, with no bounce from sunlit ground nearby, so shade looks duller than the reference screenshots.
- **The sun's slow movement makes shadow edges creep** by fractions of a texel.

## Technical debt introduced

- The culling buffers hold three command lists per mesh buffer where they held two.
- The shadow map takes 64 MB at 4096 and 256 MB at 8192, from the frame budget.

## Faults the project owner found, and what fixed them

All four were found by the project owner watching the game; none showed in still captures. After the last fix the owner's verdict was "much better".

| What was seen | Cause | Fix |
|---|---|---|
| Shadow edges "wave" | The shadow lookup was nudged off the surface along the normal map's direction, which changes from pixel to pixel; and the edge filter was one texel wide | The nudge is along the face's own direction, worked out from depth (`faceNormal` in `resolve.frag`). The filter is sixteen hardware-blended reads over a disc 2.5 texels in radius (`SamplerDesc.compare`, a new sampler setting) |
| Streaks on lit floor that vibrate, at low sun | Widening the filter without widening the bias: the floor shaded itself | Each read is compared with the face's own depth at that place, from the face's slope in the map (`castShadow`) |
| Far edges vibrate back and forth as the sun moves | The map's texel grid was laid out from the world's origin; as the sun turns, the grid slid past distant terrain at around a hundred texels a second | The grid is laid out from the corner of the 64-block cell the camera is in (`SHADOW_ANCHOR`) |
| The edge facing away from the sun still moves back and forth | The map's rows ran along the world's axes, so a block edge's shadow lay along one row and jumped to the next all at once | The grid is turned 37 degrees about the light's direction (`SHADOW_TURN_*`) |

Also found in the same session: changing the interface's scale left the engine drawing into textures the game had just replaced (same size, sometimes the same identifiers). `mixin.RenderTargetMixin` now tells the engine whenever the game remakes its main target's textures, and the dev capture forces that once before its pictures. Confirmed fixed by the owner.

What remains: some movement of shadow edges with the sun is inherent in one map at this resolution (a texel is about 5 cm of ground, stretched along the ground at low sun). Cascades are the remedy.
