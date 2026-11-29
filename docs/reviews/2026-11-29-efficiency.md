# Efficiency review, 2026-11-29

Scope: frame time and memory of the engine as it stands in the working tree on 2026-11-29 (`src/main/java/com/comedymonkey/worldrender/**`, `src/main/resources/assets/worldrender/shaders/**`). Target: 200 frames a second at 3840×2160 on an RTX 5090, all features on: 5 ms a frame.

The source was being edited while this was written (`TerrainRenderer.java`, `lib/lighting.glsl` and the new `terrain/Far*.java` changed during the review, and the far-terrain files were not read). Line numbers are those of the files as read and may have moved by a few lines; the function names beside them have not.

**Nothing here was measured by this review.** The game was not run. Every saving is an estimate reasoned from the code and scaled to the measurements already taken (the figures in [13](../architecture/13-far-terrain.md) "What Distant Horizons' own drawing costs" and [step 8](../phases/03-lighting-step8-follow-ups.md)). Each finding says how its estimate was made. Treat the figures as an order of work, and measure each change with the stage timings before keeping it.

## How the estimates were made

- **GPU, per-pixel passes.** The measured passes give a rate. The lighting pass costs 0.62 ms for 8.29 million pixels (75 ps a pixel); light in the air costs 0.21 ms for 2.07 million half-size pixels (101 ps a pixel). I counted the arithmetic each shader does per pixel (a `pow`, `exp`, `acos` or trigonometric call counted as roughly 15 plain operations, a hash as 14) and the texture reads, and took a change's share of that count as its share of the pass's measured time. Both passes come out at 50 to 60 million million operations a second by that count, which is a believable rate for this card, so the two measured passes agree with the model to within a factor of two. That is the precision of every GPU figure below.
- **CPU.** Counted calls and loop lengths, with rough per-call costs (a `glGet*` 0.1 to 0.3 µs with the driver in one thread, much more if it runs its own thread; a small `glNamedBufferSubData` 2 to 4 µs; the game's entity renderer 20 to 30 µs an entity, which is what 0.56 to 0.88 ms for 28 entities comes to).
- **CPU and GPU savings do not simply add.** A frame takes roughly the longer of the render thread's time and the GPU's. The tables keep the two apart.
- **The measured scenes used the 32x reference pack** ([02 step 1](../phases/02-materials-step1.md): 512 of 2,690 textures have a normal map, 472 a specular map). Findings 2 and 6 save most on pixels whose texture has no map, which is every pixel for a player with no pack, and the larger part of a modded world with one.

## Ranked table

Savings are per frame at 3840×2160. "Floor" is the view looking straight down (2.89 ms frame); "lake" is the open lake view (about 3.3 ms).

| # | Finding | Where | Estimated saving | Effort | Risk |
|---|---|---|---|---|---|
| 1 | Entity shadows draw every entity within 40 blocks sideways, at any depth below ground, in view or not | `integration/EntityShadows.java:73-82` | **0.30 to 0.60 ms CPU** | Small | Low |
| 2 | The lighting pass works out the mirrored sky (six scattering sums) for every pixel, then multiplies it by zero on rough surfaces | `lib/lighting.glsl:378-383`, `:149-169`; `terrain/resolve.frag:108-110` | **0.20 to 0.30 ms GPU** where textures have no smooth specular map | Small | None |
| 3 | The sky's sums redo per-frame constants per pixel, work the moon's light out by day and the sun's by night, and draw stars by day | `lib/sky.glsl:31-66`, `:350-367`; `sky/clouds.frag:107-119` | **0.13 to 0.35 ms GPU** (lake); 0.05 to 0.10 (floor) | Medium | Low |
| 4 | Light in the air takes 18 steps however short the line of sight, and a cloud-shadow and shadow-matrix sum at each | `sky/volumetric.frag:44-55`, `:112-119` | **0.12 to 0.30 ms GPU** | Small | Low |
| 5 | Sun shadow: 16 or 32 readings for pixels that are wholly lit or wholly shaded; readings taken and then multiplied by zero | `lib/lighting.glsl:58-92`, `:115-132`, `:293-300` | **0.10 to 0.20 ms GPU** | Small | Low to medium |
| 6 | Relief: a texture with no height map costs 8 dependent reads, and 24 on a sunlit face, not one | `terrain/gbuffer.frag:90-121` | **0.05 to 0.18 ms GPU**, by how much of the view has no height map | Small | None to low |
| 7 | Blended quads are re-sorted, 16 sections a frame, whenever the camera moves a block, though water's order does not affect the picture | `terrain/TerrainStreamer.java:423-456`; `terrain/forward.frag:181`; `gfx/api/DrawState.java` | **0.10 to 0.25 ms CPU** while moving near water; nothing standing still | Small | Low |
| 8 | Relighting foreign geometry: a clear and two full-screen passes, done twice a frame (world, hand), the hand's untimed | `terrain/TerrainRenderer.java:1229-1275`; `foreign/copy.frag`, `foreign/light.frag` | **0.08 to 0.15 ms GPU**; 63 MB | Medium | Low (hand) to medium (merge) |
| 9 | Shadow maps: any terrain change anywhere redraws both sun maps and every light's pictures; the sun's tick redraws both together | `TerrainRenderer.java:374-387`, `:563`, `:818-820` | **0.03 to 0.06 ms GPU averaged; 0.5 to 0.9 ms on each frame a chunk section arrives** | Medium | Low |
| 10 | Reflection search: two fetches and a matrix product per step where one fetch and an add would do | `lib/reflection.glsl:18-31`, `:47-71` | **0.05 to 0.12 ms GPU** (lake) | Small | Low |
| 11 | Two full-frame copies outside every timed stage; "behind water" is copied when no water is in view | `TerrainRenderer.java:1200`, `:1282-1283` | 0.04 to 0.06 ms GPU without water in view | Small | None |
| 12 | `view()` runs three times a frame, each asking the game for its sky colour, which the shaders ignore while the engine draws the sky | `integration/WorldRenderClient.java:145`, `:163-212`, `:258` | 0.03 to 0.08 ms CPU; about 45 KB of garbage a frame | Small | None |
| 13 | `writeUniforms` rewrites and uploads all 2,912 bytes 18 times a frame (26 on a redraw frame), 11 of them to change one integer | `TerrainRenderer.java:1364-1432`; callers below | 0.03 to 0.05 ms CPU | Small | None |
| 14 | State is read back from the driver: about 41 `glGet` calls for each of four scopes, more per depth clear, and 14 timer polls, every frame | `gfx/gl46/Gl46Device.java:361-395`, `:508-524`; `diag/StageTimings.java:48-55` | 0.03 to 0.10 ms CPU (uncertain) | Medium | Low |
| 15 | Blended sections: every one is visited every frame, twice | `TerrainRenderer.java:1509-1535`; `TerrainStreamer.java:427-445` | 0.04 to 0.08 ms CPU | Medium | Low |
| 16 | Water: caustics and refraction worked out where they cannot show; the swell's slope worked out twice | `terrain/forward.frag:95`, `:144-168` | 0.03 to 0.08 ms GPU (lake) | Small | Low |
| 17 | Clouds walk their cells behind terrain until they meet a cloud | `sky/clouds.frag:57-63` | 0.02 to 0.06 ms GPU in views with terrain against the sky | Small | None |
| 18 | Entity shadow map: 4096² cleared and read (four readings a pixel) every frame, entities or none | `TerrainRenderer.java:748-764`; `lib/lighting.glsl:97-107` | 0.03 to 0.06 ms GPU; 48 MB | Small | Low |
| 19 | Choosing lights: a 262,144-step byte loop, and a full re-choose when any lit section anywhere is re-meshed | `TerrainRenderer.java:621-708`; `TerrainStreamer.java:358-361`, `:464-465` | 0.2 to 0.4 ms CPU on the frames it happens | Small | None |
| 20 | Streaming: every waiting section is scanned every frame; one region cache per section | `TerrainStreamer.java:164-167`, `:517-538`; `integration/terrain/McTerrainSource.java:61` | 0.5 to 0.8 ms CPU a frame while a large world loads; shorter loading | Medium | Low |
| 21 | Depth pyramid: 11 dispatches, each with its own uniform upload and barrier | `TerrainRenderer.java:962-969` | 0.02 to 0.04 ms GPU, 0.02 CPU | Medium | Low |
| 22 | Small per-frame allocations | listed in the section | Not a frame-time item | Small | None |

**Top ten together: 0.8 to 1.7 ms of GPU time and 0.4 to 0.85 ms of render-thread time**, by view (the low ends are the floor view, the high ends the lake view while moving). Against a 2.89 ms frame that is the difference between 338 and, at a guess, 450 to 550 frames a second in that view; a guess, because it is not known which of CPU and GPU bounds that frame.

---

## 1. Entity shadows draw entities that cannot cast a visible shadow

**What is wasted.** `EntityShadows.draw` runs the game's whole entity renderer a second time for every entity it accepts: 0.56 to 0.88 ms of CPU for 28 entities, every frame. It accepts any entity whose sideways distance is within `reach + 8` blocks (40 by default), with no test of height and none of the view (`EntityShadows.java:73-77`: `x * x + z * z > limit`).

**Why.** Two groups pass that cannot matter:

- Entities under cover: monsters in caves below the player, animals indoors. The mixin already decides that an entity with sky light under 10 keeps the game's round patch and gets no true shadow (`WorldRenderClient.shadowsEntity`, `:224-229`), but the same entity is still drawn into the map.
- Entities whose shadow falls outside the view: behind the camera, or to the side, with the sun throwing the shadow away from the screen. Looking down at a floor, almost all of them.

**Change.**

1. Skip an entity when `shadowsEntity(entity)` is false. The map and the patch then agree: each entity has one or the other.
2. Skip an entity when its box, stretched along the direction away from the sun by the distance its shadow can travel (to the ground under it; 16 blocks is a safe fixed length), is outside the view. `TerrainRenderer` already owns a `FrustumIntersection`; `EntityShadowTarget` can carry the test.
3. Report how many were drawn. When none, do not mark the map ready (`entityMapReady`), so the lighting pass skips its four readings (finding 18).

**Saving.** 0.30 to 0.60 ms CPU. The cost is per entity (20 to 30 µs each by the measurement). In an ordinary survival view half or more of the entities within 40 blocks are underground or behind the camera; in the floor view nearly all are. Confidence: high on the mechanism, medium on the fraction, which depends on the world.

**Picture.** None for (1) beyond making shadow and patch consistent. For (2), none if the stretch length covers the longest shadow; at a low sun a shadow longer than the stretch would vanish at the screen's edge, so scale the length with the sun's height.

**A further option, with a cost.** Draw the entity map on alternate frames (keeping the matrix it was drawn with, as the terrain maps do). Halves what remains; the shadows then lag the entities by one frame (5 ms at the target), and frames alternate between a longer and a shorter one.

## 2. The mirrored sky is worked out for surfaces that mirror nothing

**What is wasted.** `surfaceLight` ends with

```glsl
shine += mix(surroundings(reflect(-toCamera, normal), material.x, skySeen), reflectedScene.rgb, reflectedScene.a) * mirrored * material.z;
```

(`lib/lighting.glsl:382`). `mirrored` is `(f0 + (1 - f0) * edgeOn) * mirror`, and `mirror` is smoothness squared (`:325-326`, `:380`). A texture with no specular map has smoothness 0 (`PbrAtlases.DEFAULT_SPECULAR`, red 0), so `mirrored` is exactly zero. `surroundings` is still run. With the engine's sky on it calls `skyAtmosphere` three times (`:159-163`), each of which calls `skyScatter` twice (`lib/sky.glsl:64`): six scattering sums a pixel, each with four `pow`, two `acos` and twelve `exp` (`sky.glsl:31-57`, `:25-28`).

**Why it matters.** By the count described above this is about half the arithmetic of a lit pixel in `resolve.frag`. Nothing gates it: `reflectSurroundings` is a constant `true` there.

**Change.** In `surfaceLight`, work `mirrored` out first and wrap the block: `if (max(mirrored.r, max(mirrored.g, mirrored.b)) * material.z > 0.002) { … }`. Use the same test in `resolve.frag:108` before calling `sceneReflection`, which today runs its 18-step search for any surface with roughness under 0.6 however little it mirrors (`forward.frag:131` already has such a test; `resolve.frag` does not).

**Saving.** 0.20 to 0.30 ms GPU in the floor view when the floor's texture has no smooth specular map; proportionally less where a pack makes surfaces smooth. With the reference pack most surfaces are rough enough that `mirrored` is under the threshold except near grazing angles. Confidence: high that the work is done and thrown away (read from the code); medium on the size.

**Picture.** None at a threshold of zero. At 0.002 the dropped term is under half a step of an 8-bit screen.

## 3. The sky's sums: per-frame constants per pixel, and both lights always

**What is wasted.** `skyScatter(direction, light)` (`lib/sky.glsl:31-57`) is run per pixel by the sky pass, by `surroundings` (lighting and water), and by the clouds. Inside it:

- `lightAirmass`, `exp(-air * lightAirmass * 1.25) * exp(-ozone * lightAirmass)`, `twice`, and the final `smoothstep(-0.2, 0.03, light.y)` depend only on where the sun is. They are the same for every pixel of the frame. A shader compiler cannot move them out of the pixel.
- `skyAtmosphere` adds the sun's and the moon's scattering (`:64`). By day the moon's is multiplied by `smoothstep(…, -sun.y)`, which is zero, and by night the sun's is. One of the two sums is thrown away except in twilight.
- `surroundings` works out `overhead = skyAtmosphere(vec3(0, 1, 0))` per pixel (`lib/lighting.glsl:161`); `clouds.frag:119` does the same, with `sunlight` and `moonlight` (`:109-110`), which are also the same for every pixel.
- `skyLight` works the stars out by day: `light += skyStars(direction) * out_ …` (`sky.glsl:365`) with `out_` zero. That is three hashed star layers and two 3D noises (19 hashes) for every sky pixel.

**Change.**

1. Work the per-light terms out once a frame on the CPU (`core/SkyModel` already has the same sums) and pass them in the frame's uniforms: for the sun and for the moon, the two colour terms and the twilight factor; and the colour of the sky overhead.
2. In `skyAtmosphere`, branch on the uniform twilight factors: skip a light whose factor is zero.
3. In `skyLight`, `if (out_ > 0.0)` round the stars and shooting star.

**Saving.** Water pays `surroundings` in full on every pixel (`forward.frag:132`): six sums become about one. That is roughly a quarter to a third of a water pixel's arithmetic: 0.10 to 0.30 ms in the lake view (blended pass 0.63 to 1.27 ms). The sky pass roughly halves: 0.03 to 0.05 ms. Clouds: 0.01 to 0.03 ms. Confidence: medium; the water figure assumes arithmetic, not texture reads, bounds the blended pass.

**Picture.** None: the same sums, done in a different place. Java and GLSL must agree to float precision or the sky bands differently from the fog colour; `SkyModel` already carries that duty.

## 4. Light in the air: fixed 18 steps, and too much work in each

**What is wasted.** `sky/volumetric.frag:112-119` always takes 18 steps, spaced by the cube of the step number over the line's own length (`far`). For a sky pixel (224 blocks) that puts six steps in the first eight blocks, which is the density the comments say the leaves need. For a pixel whose line ends at a floor two blocks away it puts all 18 steps in those two blocks. Each step costs a 4×4 matrix product (two outside the near map), a shadow reading, an 8-hash 3D noise, and `cloudShadow`, 16 hashes (`:44-55`, `:32-39`; `lib/clouds.glsl:48-67`).

**Change.**

1. Steps by length: `steps = clamp(int(ceil(18.0 * pow(far / REACH, 1.0 / 3.0))), 4, 18)`. A short line then gets exactly the sampling a long line has over the same stretch.
2. The shadow maps are flat views, so a point's place in each is a straight-line function of distance along the sight line. Work out the start and the per-block change once (two matrix products each), and add per step.
3. Cloud shadows are tens of blocks across. Take `cloudShadow` once for the steps within the first 16 blocks, and per step beyond.

**Saving.** Floor view: about 5 steps in place of 18, 0.21 to about 0.08 ms. Lake view: sky pixels keep 18, ground and water at 50 to 100 blocks take 11 to 14; with (2) and (3), 0.4 to 1.2 ms falls by 0.15 to 0.5. I rank it at 0.12 to 0.30. Confidence: medium-high for (1); the loop is plainly the pass's cost.

**Picture.** (1) and (2): none intended; short lines lose samples they did not need, and the grain at `:109` still dithers them. (3): the edge of a cloud's shadow across near air is taken at one place for the first 16 blocks; not visible at a cloud's scale.

## 5. Sun shadow: readings that cannot change the answer

**What happens per pixel.** `sunArrives` (`lib/lighting.glsl:115-132`) is called when the normal-mapped normal faces the sun (`:339`). `castShadow` takes 16 comparison readings of the near map (`:84-90`), each a four-texel blend; in the outer 15% of the near map, 16 more of the wide map (`:121-124`); then four of the entity map (`:127-128`); then `cloudShadow`. Texture reads for a sunlit pixel, with no lights near:

| Pixel | G-buffer | Sun maps | Entity map | Lightmap | Total |
|---|---|---|---|---|---|
| Within 20 blocks | 5 | 16 | 4 | 2 | 27 |
| 20 to 24 blocks (the join) | 5 | 32 | 4 | 2 | 43 |
| 24 to 32 blocks | 5 | 16 | 4 | 2 | 27 |
| 32 to 96 blocks | 5 | 16 | 0 | 2 | 23 |
| Beyond the maps | 5 | 0 | 0 | 2 | 7 |
| Face turned from the sun | 5 | 0 | 0 | 2 | 7 |
| Sky | 2 | 0 | 0 | 0 | 2 |

Add two for the light grid when any light is chosen (`:254`), and up to four per shadowed light in the pixel's cell. Pixels beyond the maps and faces turned from the sun are already cheap: `castShadow` returns at `:63-64` and the whole block is skipped at `:339`.

**What is wasted.**

- Most sunlit pixels are wholly lit or wholly shaded across the 2.5-texel disc; they need no softening, yet take all 16.
- `lightData.w` (zero for a face turned from the sun, or shaded by its own relief) is multiplied in after every reading (`:131`). A face turned from the sun whose normal map tilts back towards it takes 16 to 36 readings for a result of zero.
- By night the moon's strength is 0.03 (`SkyLight.MOON`); its shadows get the same 16 readings.
- In `directBlockLight`, `lightShadow` (four readings) is called at `:296` before it is known whether `share` is zero (`:292-293`), and when `towards` is zero, where its result multiplies only terms that are already zero (`:298`, `:300`).
- Fully fogged pixels are lit in full and then replaced by the fog colour (`resolve.frag:110`).

**Change.**

1. `if (lightData.w <= 0.0) return 0.0;` at the top of `sunArrives`.
2. In `castShadow`, take a few readings first (the centre and an outer ring: 5, or 8 to be safer with leaf shadows in the wide map); if they agree, return; otherwise take the rest.
3. When the light is the moon (`max(uSunColor) < 0.1`), take four.
4. `if (share <= 0.0) continue;` after `:293`; call `lightShadow` only when `towards > 0.0`.
5. In `resolve.frag`, work the fog amount out first and write the fog colour when it is complete.

**Saving.** The readings are about a fifth to a third of a sunlit pixel's cost by the count; (2) removes about 60% of them on about 90% of sunlit pixels: 0.08 to 0.15 ms in the lighting pass, and 0.02 to 0.05 in the blended pass. (4) matters indoors at night with many lights. Confidence: medium.

**Picture.** (1), (4), (5): none. (2): a shadow thinner than the gap between the first readings (one to two texels) can be missed where it crosses a disc that is otherwise uniform; with 8 first readings this is rare, and it is confined to the wide map, where a leaf's texel is about a texel of the map. (3): moon shadows' edges a little harder, at 3% of the picture's light.

## 6. Relief: textures with no height map are not cheap

**The claim checked.** A texture with no height map reads as height 255, so `reliefDepth` is 0 (`gbuffer.frag:48-50`; `PbrAtlases.DEFAULT_NORMAL`). The walk begins at `depth = -stride * grain` (`:90`), which is below zero for every pixel but those whose grain is exactly 0. So `depth < surface` holds once, one step is taken (`:92-95`, one read), `depth` is then above zero, and the block at `:96` runs: six refinement reads (`:99-105`), and, on a face the sun reaches with relief shadows on, sixteen shadow reads (`:114-118`). With the first read at `:91`:

| Texture | Dependent reads of the normal atlas |
|---|---|
| No height map, face not in sun | 8 |
| No height map, sunlit face, relief shadows on | 24 |
| Height map, worst case | 1 + 32 + 6 + 16 = 55 |

Then the three reads everybody takes (`:127-131`). So it is not one extra sample. This applies to every pixel within 48 blocks that faces the camera and is not a fluid (`:70-73`).

**Derivatives.** The claim in the shader holds: `dFdx`/`dFdy` of `vUv` and `vPosition` are taken at `:56-57` before any branch, every later read is `textureLod` or `textureGrad` with those, and nothing asks for an implicit derivative after a branch.

**Change.**

1. No pack, no cost: when the atlas has no normal maps at all (`pbrNormals == 0`, already known in `TerrainRenderer.setPbrAtlases`), send relief depth 0 in `uDebug.z`. The whole block is then skipped by `:73`.
2. Per pixel: after `:91`, `if (surface > 0.0) { … }` round the walk, refinement and shadow. A point at the top of the relief cannot be passed by the sight line and cannot be shaded by relief.
3. Better still, a flag per quad from the mesher ("this texture has a height map"; `TerrainVertex` has three flag bits free), so unmapped quads make no read at all.
4. For mapped textures, steps by need: the atlas is read unblended (`SamplerDesc("terrain atlas", false, …)`), so the height is constant across a texel, and a sight line that crosses `n` texels needs about `2n + 2` steps, not 32. Looking straight at a surface that is 2 to 4.

**Saving.** The relief pass costs 0.33 ms in the floor view (0.42 in the step 8 view). For a pixel of unmapped texture the 24 reads and their loop arithmetic are, by the count, half or more of the fragment's cost. 0.05 ms if a fifth of the view is unmapped, 0.18 if all of it is (no pack). (4) is a further saving on mapped pixels, not estimated. Confidence: high on the read counts, medium on the time.

**Picture.** (1): none. (2), (3): a top-of-relief texel beside a deep one is drawn as itself, where today the first step can carry the line past it; a difference of at most one step of depth, in the direction of being more correct. (4): none intended; needs a look at steep angles.

## 7. Blended quads are re-sorted when their order cannot matter

**What is wasted.** `TerrainStreamer.resortTranslucent` (`:423-456`), every frame: allocates two arrays, visits every blended section, and re-sorts up to 16 sections whose last sort was made more than one block of camera travel ago, re-uploading each (up to 28 KB for a full sheet of water). One block is the threshold at any distance (`RESORT_DISTANCE`, `:97`). With a thousand blended sections in range, the queue of sections due never empties while the player walks: 16 sorts and uploads every frame.

**Why the order cannot matter for water.** The blended pass writes depth (`DrawState.TRANSLUCENT` is `(true, true)`), and still water seen from above writes alpha 1 (`forward.frag:181`): it replaces the pixel, having read what is behind it from the copy. Two such quads give the same picture in either order. Order matters only among quads that really blend: glass, ice, water seen from below.

**Change.** At mesh time mark a section whose blended quads are all fluid (the flag is in each vertex). Never re-sort such a section. For the rest, make the threshold grow with distance (a block of travel changes nothing in a section 100 blocks off), and skip the scan altogether on frames the camera has not moved.

**Saving.** 0.10 to 0.25 ms CPU a frame while moving in a view with much water (16 × 10 to 15 µs: a key sort of 256 quads, a 28 KB copy, a staged upload), and up to 450 KB a frame of uploads. Nothing while standing still, which is how the lake view was measured. Confidence: medium.

**Picture.** None for fluid-only sections, by the argument above. Worth one look from under water, where the surface does blend (those quads are coplanar, so their order does not matter either).

## 8. Relighting foreign geometry: three full-screen operations, twice

**What happens.** `relightForeign` (`TerrainRenderer.java:1248-1275`) clears the copy target, runs `foreign/copy.frag` over the whole screen into two full-size textures, then `foreign/light.frag` over the whole screen. It runs once for the world (0.10 ms in the floor view, where almost no pixel is foreign) and once more for the hand (`relightHand`, `:1229-1242`), which passes `timed = false`: the hand's share is in no stage's figure.

**Why it is waste.** Both shaders discard nearly every pixel, after three or four fetches each. The copy exists only so the second pass can read the frame it writes.

**Change.**

1. **The hand.** After the game clears depth, the hand is exactly what has a depth (`foreign/copy.frag:23-25`). Draw the hand's passes with the depth test on, function "greater", depth writes off, and the triangle at the far plane: the hardware rejects every pixel that is not the hand before the shader runs.
2. **One pass, no copy.** `foreign/light.frag` reads the foreign colour only at its own pixel (`:43`). With `glTextureBarrier` (in OpenGL 4.5) a shader may read the texel it is about to write. The test in `copy.frag` moves into `light.frag`; the clear, the copy pass and both copy textures go.

**Saving.** (1) removes most of the hand's cost, about the world's 0.10 ms by the same code: 0.06 to 0.08 ms. (2) removes about half of each: 0.08 to 0.15 ms together, and 63 MB. Confidence: medium (the hand's cost is inferred, not measured).

**Picture.** None. (2) depends on the driver honouring the texture barrier on the game's own colour texture; test on the target machine, and keep the copy as the fallback.

## 9. Shadow maps are redrawn for changes they cannot see

**When they are redrawn (from the code).**

- Both sun maps: when `map.stale` (`TerrainRenderer.java:818-820`): the map's square stepped, the 64-block anchor changed, the radius changed, the light's direction changed, or `terrainVersion` changed.
- `terrainVersion` goes up on every solid mesh stored or released, anywhere in the world (`:376-386`). A re-mesh does both (`TerrainStreamer.store` calls `release` first, `:357`).
- The light's direction changes once a game tick ([step 2](../phases/03-lighting-step2-shadows.md), line 65): 20 redraws of both maps a second.
- Light sources' pictures: one light's six faces a frame, for any light whose `placeTerrain` differs from `terrainVersion` (`:561-569`); a carried light's first, whenever the player has moved 0.2 blocks (`:547-557`).

**Cost of a redraw frame.** Idle, the shadow stage is nothing. The 0.05 ms measured average at 338 frames a second, with 20 redraws a second, puts one redraw of both maps at about 0.85 ms (0.54 ms in step 2's scene). Each is a culling dispatch, a clear of 64 MB and a draw of every section in the map's box with a fragment shader that writes its own depth (`terrain/shadow.frag:18`), so nothing is rejected early.

**How often.**

| Situation | Redraws |
|---|---|
| Standing still, time running | Both maps 20 times a second: one frame in ten at 200 frames a second |
| Walking | The near map steps every 0.375 blocks sideways (32 texels of 85 to a block): about 11 a second; the wide map every 1.5 blocks: about 3 a second |
| Chunks arriving at the edge of the loaded area | **Every frame in which any section is uploaded**, both maps, though the sections are hundreds of blocks outside them; and one light's six faces a frame until all have caught up, then again |
| Any block or light change anywhere (crops, fire, water, redstone) | Both maps and every light, once per re-meshed section |

**Change.**

1. A version per map. When a section is stored or released, test its box (−2 to 18 blocks) against each sun map's bounds and each shadowed light's reach, and raise only the versions it touches. Sections arriving at the edge of a 12-chunk view are 190 blocks away; the wide map reaches 96.
2. Do not redraw both maps on the same tick: the near map on the tick, the wide map every fourth tick or when the sun has moved a quarter of its texel at a caster's height (the sun moves 0.00026 radians a tick: a 10-block caster's shadow moves 0.06 of a wide-map texel). Keep the direction the map was drawn with for its matrix, as its square already is.
3. On a redraw frame, a constant slope bias (`glPolygonOffset`) in place of writing depth in `shadow.frag` lets non-cutout geometry be rejected early.

**Saving.** Averaged over a steady scene (2): 0.03 to 0.06 ms. The point of (1) is the worst frames: 0.5 to 0.9 ms off every frame in which a far section arrives, which while flying or loading is most frames. Confidence: high on the mechanism; the per-redraw cost is derived from two averages.

**Picture.** (1): none. (2): the wide map's shadows lag the sun by up to a fifth of a second, a fraction of a texel.

## 10. Reflection search: per-step work

**What is wasted.** `sceneReflection` (`lib/reflection.glsl:35-91`) takes up to 18 steps and 5 refinements. Each calls `onScreen`, a 4×4 matrix product (`:18-21`), and `terrainDistance`, two fetches: the mask (albedo's alpha) and the depth (`:27-30`). The mask is needed only because the depth layer is not cleared (`TerrainRenderer.java:928-931`).

**Change.**

1. Clear the depth layer to 1 with the colour layer (one more `clearColor`, on attachment 4), and let `terrainDistance` read depth alone, treating 1 as "nothing there". The same halves the fetches of the three `terrainDistance` calls in water's refraction (`forward.frag:148`, `:155`, `:159`).
2. A point along the mirrored line is a straight-line function of distance in clip space: transform the start and the direction once, and add per step.

**Saving.** 18 to 24 of 36 to 48 fetches a reflecting pixel, and 22 matrix products. I take the search as a fifth to a third of a water pixel at grazing angles: 0.05 to 0.12 ms in the lake view. Less in the lighting pass, where few pixels search. Confidence: medium-low; fetches scattered along a line are slower than their count suggests, which would make this larger.

**Picture.** None. The clear costs a little (about 0.01 ms); if that shows, write the mask into the depth layer's sign instead.

## 11. Full-frame copies nobody times

**What is wasted.** Two copies of the whole frame (33 MB read and 33 MB written each) are made every frame outside any timed stage: "behind water" at `TerrainRenderer.java:1282-1283`, before `timings.begin(BLENDED)`, and "history" at `:1200`, after `timings.end(BLENDED)`. The first is made before it is known whether any blended section is in view (`gatherTranslucent` runs after it, `:1296`).

**Change.** Gather first; copy "behind water" only when the gathered list is not empty (and, a step further, only over the screen rectangle the gathered sections cover, with a scissor). Put both copies inside a timed stage so their cost is seen.

**Saving.** One copy, 0.04 to 0.06 ms, in every view with no water or glass. Confidence: medium (a copy's cost at this size is a rule of thumb).

**Picture.** None. Sharing one copy between the two uses is a larger change with a visible cost; see the structural options.

## 12. `view()` three times a frame

**What is wasted.** `WorldRenderClient.view` (`:163-212`) is called for the solid pass, the blended pass (`:145`) and the sky (`:258`). Each call: `turnOnLightLayer`; `SkyLight.of`; `SkyLight.sun` twice (`:178`, `:190`); about 17 config reads; three arrays and two matrices; and `mc.level.getSkyColor` (`:177`). As I recall the game's source (it is not in this repository: confirm with a profiler), `getSkyColor` samples biomes at 216 points and allocates several hundred `Vec3`. Its result goes to `uSkyColor`, which `surroundings` reads at `lib/lighting.glsl:153` and overwrites at `:160-161` whenever the engine draws the sky, which is the default.

**Change.** Build the frame's settings and sky values once, at the first call of a frame; the later calls take the matrices and reuse the rest. Skip `getSkyColor` when the engine's sky is on.

**Saving.** 0.03 to 0.08 ms CPU and about 45 KB of garbage a frame (9 MB a second at the target). Confidence: medium, on the recollection above.

**Side effect worth knowing.** `glareAdapt` is eased inside `view()` (`:193`), so it advances three times a frame and by frame count, not by time. Building the view once a frame changes its speed; set the rate by time when that is done.

## 13. `writeUniforms`: 18 full uploads a frame

**Calls in one frame, engine lighting on:**

| Path | Line | Calls |
|---|---|---|
| `draw(OPAQUE)` | 916 | 1 |
| First culling pass | 951 | 1 |
| Depth pyramid, one per level | 964 | 11 at 3840×2160 (`pyramidLevels` for a 1920-wide level 0) |
| Second culling pass | 976 | 1 |
| Each stale sun map | 847 | 0 to 2 |
| Each face of a light being redrawn | 590 | 0 or 6 |
| Before the lighting pass | 989 | 1 |
| `draw(TRANSLUCENT)` | 916 | 1 |
| `drawSky` | 1161 | 1 |
| `relightHand` | 1236 | 1 |
| **Total** | | **18 idle, 26 on a full redraw frame** |

Each inverts the view matrix, takes six planes, writes every field and every light, makes a buffer slice, and uploads 2,912 bytes (`:1364-1432`). Fourteen of the idle 18 (lines 951, 964, 976 and 989) differ from the one before only in `uCull.w` (the pass number); the one at 951 differs in nothing.

**Change.** Write the block once per view. For the pass number, either upload the four bytes at offset 316, or move `uCull` and `uFrustum` into a small second block (112 bytes). For the pyramid, the level can be a plain program uniform.

**Saving.** 0.03 to 0.05 ms CPU (14 × 2 to 4 µs). Confidence: medium.

## 14. Reading state back from the driver

**What happens.** `preserveState` builds a `SavedState` (`Gl46Device.java:361-395`) that makes about 41 `glGet`-family calls (4 bindings, 26 for thirteen texture units, 4 enables and masks, 5 depth and blend, framebuffer and viewport) and about 40 calls to restore. There are four scopes a frame: solid (`TerrainRenderer.java:907`), blended (`:907`), sky (`:1158`), hand (`:1232`). The sky pass binds no texture and saves thirteen units. `clearDepth` adds three more reads per call (`:511-515`): once a frame for the entity map, outside any scope, and once per shadow map or light face redrawn. `StageTimings.endFrame` polls 13 timers every frame, overlay shown or hidden (`:48-55`), and the stages issue about 28 timestamp queries.

**Why it may matter.** The class's own comment says it: a read makes the driver catch up with its own work. With the driver in its own thread each read is a synchronisation, not a memory read.

**Change.**

1. Let a scope name the units it will use (none for the sky).
2. Give the device a small interface, implemented in `integration`, through which it reads and restores the game's state from the game's own record (`GlStateManager` keeps one) and not from the driver.
3. Time stages only while the full report or a benchmark is showing.

**Saving.** 0.03 to 0.10 ms CPU. Confidence: low; the cost of a `glGet` on this driver is the unknown. Measure a scope's open and close before doing (2).

## 15. Blended sections are all visited every frame, twice

`gatherTranslucent` (`TerrainRenderer.java:1509-1535`) walks every blended section through a lambda, unpacks its key three times, and tests it against the view; `resortTranslucent` walks them all again (`TerrainStreamer.java:427-445`). The blended stage's 0.14 ms of CPU in the floor view is mostly this walk, then a sort (`:1299`) and two buffer uploads (`:1342-1343`).

**Change.** Keep blended sections in a flat array with their coordinates beside them; test whole chunk columns first; skip the resort scan when the camera has not moved (finding 7). Or cull them in the compute shader as solid sections are, reading back only the short list for ordering.

**Saving.** 0.04 to 0.08 ms CPU. Confidence: medium-low.

## 16. Water: work that cannot show

- **Caustics** (`forward.frag:164-168`): two `waterRipples` calls (14 wave trains) and a `cloudShadow`, for a term multiplied by `exp(-column * 0.35)` and then seen through water that passes `(1 - alpha) * exp(-column * 0.13)` of it. Past six blocks of water it is under 1% of the pixel. Gate it on that product.
- **Refraction** (`:144-159`): where the unbent depth already makes `(1 - alpha) * exp(-water * 0.13)` negligible, skip the bent lookup, its two `terrainDistance` calls and the read of the copy.
- **The swell's slope** is worked out in the vertex shader for the height (`forward.vert:42`) and again per pixel (`forward.frag:95`, six sines and six cosines). Its shortest train is 6.4 blocks long; passed down from the vertices it is off by about an eighth of the smallest train's slope across one block.
- `waterRipples` is called three times, as the brief says: once for the surface (`:98`) and twice for the caustics (`:165`). The three have different arguments and cannot share; only the gate above saves them.
- **Overdraw.** Sections are drawn farthest first with depth writes on, so a nearer water surface is shaded over a farther one that was shaded in full. For a flat lake there is one layer. Under swell at a grazing angle, and for glass in front of water, two or more. Fluid-only sections could be drawn nearest first (their order does not matter, finding 7), and the depth test would then reject what is hidden.

**Saving.** 0.03 to 0.08 ms in the lake view. Confidence: medium-low. **Picture:** the gates at 1% are below a screen step; the passed-down slope changes the swell's shading slightly and should be looked at.

## 17. Clouds walk behind terrain

`sky/clouds.frag:57-63`: the test against what is already drawn (`along * aheadPer > terrain`) is inside `if (isCloud > 0.0)`. A pixel covered by a hill ten blocks away, looking up, walks cell after cell (two noises each) until it meets a cloud, and only then stops. Clip before the loop: `to = min(to, terrain / aheadPer)`, and discard if `to <= from`.

**Saving.** 0.02 to 0.06 ms in a view with trees, hills or buildings against the sky. **Picture:** none (a cloud cell that terrain pokes into is cut at the terrain, which is right). Pixels looking down from under the clouds already leave early (`:43-44`).

## 18. The entity shadow map

It is the terrain maps' size (`TerrainRenderer.java:756`): 4096² for a square 64 blocks across, 64 texels to a block, read with a four-reading filter a texel wide. It is cleared every frame (`:761`) and marked ready whether or not anything was drawn into it, so every sunlit pixel within 32 blocks takes four readings (`lib/lighting.glsl:104-105`).

**Change.** 2048² (16 MB, not 64). Mark it ready only when an entity was drawn; when the last frame drew none and it is already clear, do not clear it.

**Saving.** 0.03 to 0.06 ms GPU with no entity in range; 48 MB. **Picture:** entity shadows' edges twice as soft at 2048²; a matter of taste, they are soft things.

## 19. Choosing lights

`gatherLights` re-runs when `lightsVersion` changes or the camera has moved two blocks (`TerrainRenderer.java:627-629`). `lightsVersion` goes up when any section with a light is stored or released, anywhere (`TerrainStreamer.java:358-361`, `:464-465`); lava under the ground makes that common while chunks load. Each run allocates an array per candidate (`:639`), sorts, and calls `sortLightsIntoCells`, which clears 262,144 bytes one at a time through a `ByteBuffer` (`:674-675`), clears 131,072 floats, and uploads the 262 KB texture with five state reads (`Gl46Device.writeTexture`).

**Change.** Clear with one bulk write (or clear only the cells written last time). Raise the version only for sections within the range `forEachLightNear` accepts. Skip the grid and its upload when the chosen list is the same as before.

**Saving.** 0.2 to 0.4 ms off each frame it runs (every 2 blocks of travel, and on most frames while chunks with lava load). Confidence: medium.

## 20. Streaming while thousands wait

- `nearestDirty` (`TerrainStreamer.java:517-538`) walks the whole `dirty` set every frame there is room for a job. Joining a world at 32 chunks marks about 100,000 sections: 0.5 to 0.8 ms a frame for the walk alone, on top of the 1.5 ms snapshot budget.
- `markDirty` moves every blocked section back to `dirty` whenever a new section is announced (`:164-167`). The sections at the edge of the loaded area are blocked for good (their outer neighbours never come), several thousand of them, and each arrival sends them round again: 64 a frame are snapshotted and blocked once more.
- `McTerrainSource.snapshot` makes `new RenderRegionCache()` per section (`:61`), so the 24 sections of a column each rebuild the same nine chunks' render copies. The game shares one cache across a frame's batch.

**Change.** Keep dirty sections in buckets by distance ring (or a heap rebuilt when the camera changes section); unblock only the sections beside the chunk that arrived; give `Source` a begin and end of batch so one region cache serves a frame's snapshots.

**Saving.** Frame time while loading (0.5 to 0.8 ms a frame at the largest view distances), and a shorter load. Nothing in a settled scene. Confidence: medium.

## 21. The depth pyramid

Eleven compute dispatches a frame (`TerrainRenderer.java:962-969`), each with a full uniform upload (finding 13), texture, sampler and image binds, and `glMemoryBarrier(GL_ALL_BARRIER_BITS)` (`Gl46Device.java:287`). The last six levels are under 64 texels wide. One dispatch can write three levels (an 8×8 group writes its 4×4, 2×2 and 1×1): four dispatches in place of eleven.

**Saving.** 0.02 to 0.04 ms of the 0.11 ms GPU, and about 0.02 ms CPU. Low priority.

## 22. Small per-frame allocations

None of these is a frame-time item on its own; together they are a few kilobytes of garbage a frame. Listed because [09](../architecture/09-performance-strategy.md) §9 asks for none.

| Where | What |
|---|---|
| `TerrainRenderer.java:582` | `direct(blockCapacity * 4)`: a direct buffer per light redraw; direct allocation is slow and is freed only by the collector. Reuse `countBytes` |
| `:806` | `new ShadowMap[] {…}` twice a frame (`updateShadow` runs from `beginEntityShadows` and again from `draw`) |
| `:763` | `new Matrix4f`, `EntityShadowTarget` each frame |
| `:941-945`, `:967-968`, `:998`, `:1019`, `:1260`, `:1301`, `:1344` | `List.of`, `ArrayList`, `TextureBinding`, `BufferBinding`, `ImageBinding` per pass and per pyramid level: about 100 objects a frame |
| `:1431`, `:940` | A buffer slice per upload |
| `:1513` | A capturing lambda per frame |
| `:496`, `:499`, `:639` | Arrays per light re-choose |
| `TerrainStreamer.java:424-425`, `:282`, `:287` | Two arrays a frame; a `Range` per mesh-buffer lookup |
| `Gl46Device.java:504`, `:514`, `:519` | An array per clear |
| `WorldRenderClient.java:204`, `SkyLight.java:66`, `:113` | Matrices and arrays per `view()` |

---

## Memory

3840×2160 is 8,294,400 pixels. Sizes in MB of 2^20 bytes.

### Frame-sized textures (`TerrainRenderer.ensureGbuffer`, `:1439-1471`)

| Texture | Format | MB | Note |
|---|---|---|---|
| Albedo | RGBA8 | 31.6 | |
| Normal | RGB10_A2 | 31.6 | 10 + 10 bits used, blue unused, alpha one bit |
| Material | RGBA8 | 31.6 | |
| Light | RGBA8 | 31.6 | |
| Depth copy | R32F | 31.6 | The game's depth again, kept apart from what is drawn later |
| Foreign colour | RGBA8 | 31.6 | Goes with finding 8 |
| Foreign depth | R32F | 31.6 | Goes with finding 8 |
| Behind water | RGBA8 | 31.6 | |
| History | RGBA8 | 31.6 | |
| Light in the air | RGBA8, half size | 7.9 | |
| Depth pyramid | R32F, half size, 11 levels | 10.5 | |
| **Total** | | **303** | The game's own colour and depth are not counted |

The far-terrain design adds a 31.6 MB depth texture ([13](../architecture/13-far-terrain.md) §2.8).

### Shadow maps

| Texture | Size | Format | MB at the default 4096 | At 8192 |
|---|---|---|---|---|
| Sun, near | 4096² | DEPTH32F | 64 | 256 |
| Sun, wide | 4096² | DEPTH32F | 64 | 256 |
| Entities | 4096² | DEPTH32F | 64 | 256 |
| Light sources | 3072×4096 (8 places × 6 faces of 512²) | DEPTH32F | 48 | 48 |
| Light grid | 2048×32 | RGBA8 | 0.25 | |
| **Total** | | | **240** | **816** |

DEPTH16 would halve the three sun-style maps, but their depth range is 512 blocks (`SHADOW_DEPTH`), so 16 bits gives steps of 0.008 blocks against a bias of 4.0e-5 of the range (0.02 blocks): tight; not recommended without a shorter range. The entity map at 2048² (finding 18) saves 48 MB at no such risk.

### Geometry and culling

| Item | Size | Note |
|---|---|---|
| Vertex | 28 bytes; 112 a quad | No index data per section. The normal, tangent, flags, material and opposite-corner coordinates are the same at all four corners: 11 of the 28 bytes are stored four times. A 20-byte vertex needs them moved to a per-quad record read by `gl_VertexID / 4` |
| Solid arena | 64 MB a block | Released when empty (`GeometryArena.free`) |
| Blended arena | 32 MB a block | Usually one |
| Upload ring | 64 MB | Mapped for the session |
| Blended quads kept on the CPU for sorting | Mesh size again, plus 12 bytes a quad | `Stored.translucentQuads`; not needed for fluid-only sections (finding 7) |
| Section table | 32 bytes a slot | 0.13 MB at 4,096 slots; 2 MB at 65,536 |
| Visibility | 4 bytes a slot | |
| **Culled commands** | **`LISTS` (5) × blocks × slots × 20 bytes** (`:1050`) | See below |
| Quad indices | 24 bytes a quad of the largest section | 0.4 MB at 16,384 quads |

**The culled-command buffer grows with the product of two things that both grow with the world.** Every list has room for every slot, for every mesh buffer, though a section is in exactly one buffer.

| Slots | Mesh buffers allowed for | MB |
|---|---|---|
| 4,096 | 4 | 1.6 |
| 16,384 | 8 | 12.5 |
| 65,536 | 16 | 100 |
| 65,536 | 64 (`MAX_BLOCKS`) | 400 |

Change: give each mesh buffer a stretch of each list as long as the number of sections in that buffer (`SectionTable.sectionsInBlock` has the counts), with the stretches' starts in a small buffer the culling shader reads. The total is then 5 × slots × 20 bytes: 6.3 MB at 65,536 slots. No frame-time effect.

---

## Larger structural options

These are not "specific, safe savings". Each changes how a part of the frame is built and has a cost in the picture or in risk. Listed so they can be weighed, not recommended ahead of the findings above.

| Option | What it would save | Trade-offs |
|---|---|---|
| **A. Far terrain drawn by the engine** (already designed: [13](../architecture/13-far-terrain.md)) | The 1.8 ms Distant Horizons costs in a view where none of its terrain shows; the largest single item on the table when that mod is present | Already costed there: a new pass, a second depth, the data source's unknowns |
| **B. A sky lookup texture and a cloud texture** | Every per-pixel scattering sum (sky pass, mirrored sky in lighting and water, clouds) becomes one fetch of a small texture redrawn when the sun moves, once a tick. The clouds' pattern, 16 hashes wherever a cloud shadow is asked for (lighting, water twice, 18 times a pixel in the air, up to 128 times a pixel in the cloud walk), becomes one fetch of a baked 512² or 1024² texture. Goes further than findings 3 and 4 | The tight glow round the sun is too sharp for a small texture and must stay a formula. The cloud pattern would repeat every 4,096 or 8,192 blocks where today it has a seam there. Two more things that must agree with `SkyModel` |
| **C. Tiles: sort the screen before lighting it** | A compute pass over 8×8-pixel tiles marks what each needs (sun-facing pixels, lights, mirrors, sky only). The lighting pass then runs a short shader on tiles that need little: sky tiles cost nothing, shaded tiles skip the sun's maps, and a tile's light list replaces the fixed 4-block grid and its limit of eight lights a cell | A real restructuring of `resolve.frag` into variants; tile edges must not show; the gain over findings 2 and 5, which get most of it with branches, may be small on this card |
| **D. One half-size pass for everything soft** | Sun shadow, entity shadow, cloud shadow and the reflection search worked out at half size with the light in the air (which already is), then spread over the full frame by depth. Roughly a quarter of the cost of each | Hard shadow edges go soft or stair-stepped at half size unless rebuilt with care; needs a depth-aware spread (the present blit at `TerrainRenderer.java:1119` is not one, and its halos would then be on shadows too); thin things (fences, leaves) suffer most |
| **E. Reuse across frames** | Light in the air on a quarter of its pixels a frame, filled in from the last three; shadow maps scrolled when their square steps, with only the new strip drawn; the entity map on alternate frames; one frame copy serving both water's refraction and next frame's reflections | Ghosting behind moving things and on fast turns; every reused picture needs last frame's view kept and a test for when to give up. Sharing the frame copy means solid mirrors no longer reflect water surfaces, which would be seen beside a lake |

Two smaller structural notes:

- **Overdraw in the relief pass.** The culling shader appends commands in whatever order its threads finish (`cull/sections.comp:40`), so sections are not drawn nearest first, and a fragment that runs the relief walk can be drawn over. A depth-only first pass, or separate command lists for near and far rings drawn in that order, would stop that. Worth measuring only after finding 6, which makes most such fragments cheap.
- **Sky behind terrain.** The sky pass shades every pixel, then terrain covers most of them (0.07 ms in the floor view, with no sky in sight). It cannot simply move after the terrain, because what other mods draw far away must go over it. Finding 3 halves it; testing it against last frame's depth pyramid would remove the rest at the risk of a one-frame hole on a fast turn.

## What was looked at and found sound

- Faces turned from the sun, pixels beyond the shadow maps, and sky pixels in the lighting pass are already cheap (7, 7 and 2 fetches; `lighting.glsl:63-64`, `:339`; `resolve.frag:49-50`).
- Pixels with no light near them skip the light loop; the grid costs them two fetches (`lighting.glsl:251-262`, `:302-303`).
- The northern lights, the moon's face, the turbulence round the discs and the shooting star are skipped away from where they show (`sky.glsl:171`, `:411`, `:333-334`, `:141`). The moon's face is costly where it is drawn (four samples of three crater sizes, `:419-420`), on up to 5% of the screen at night, looking at it: about 0.05 to 0.1 ms then, and nothing otherwise.
- Clouds leave early for lines of sight that miss the layer (`clouds.frag:43-44`).
- The G-buffer clears only the layer it must (`TerrainRenderer.java:928-931`).
- Solid sections cost the CPU nothing per section; the table is sent only where it changed (`SectionTable.touch`, `TerrainRenderer.java:1056-1059`).
- Texture atlases and the lightmap are imported only when the game replaces them (`:1538-1551`).
