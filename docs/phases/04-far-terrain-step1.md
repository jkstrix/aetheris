# Phase 4, step 1: far terrain drawn by the engine, from Distant Horizons' data

Date: 2026-11-29. Design: `docs/architecture/06b-far-terrain-from-distant-horizons.md` (numbered 13 when this was written). Related research on replacing Distant Horizons
altogether: `docs/research/2026-11-29-replacing-distant-horizons.md`.

## What was built

The ground beyond the game's render distance is now drawn by Aetheris into its own G-buffer, so it gets the same
sunlight, cloud shadows, haze and fog as near terrain and is hidden by nearer things. Distant Horizons (DH) supplies
the data only; its own drawing is switched off while the engine draws and switched back when it stops.

| Part | File | What it does |
|---|---|---|
| Source interface | `terrain/FarTerrainSource.java` | A chunk's ground as 16 by 16 one-block cells: height and colour. Engine-neutral, so another source (the engine's own seen-chunks store) can replace DH. |
| DH source | `compat/dh/DhFarTerrain.java` | Asks DH's `IDhApiTerrainDataRepo.getAllTerrainDataAtChunkPos` for a chunk, takes the highest coloured point of each column. Colour is the average of the top face's texture, under the biome tint where the game tints it. Switches DH's `renderingMode` off and back. |
| Mesher | `terrain/FarMesher.java` | Flat-topped columns with sides down to lower neighbours and skirts where there is no neighbour. A side has the top block's colour for the top block's depth and the colour of what is under it below that (earth, stone). Tops in hollows are shaded. Five levels of detail by distance (cells of 1, 2, 4, 8 and 16 blocks, changing at 18, 28, 40 and 64 chunks). Grouped into regions of 8 by 8 chunks with bounds. |
| Loader and drawer | `terrain/FarTerrain.java` | Six threads ask the source, nearest chunk first; one thread builds the mesh; the render thread uploads it and draws the regions in view with one multi-draw call. |
| Shaders | `shaders/far/terrain.vert`, `.frag` | Write the same five G-buffer layers as near terrain. Nothing is drawn nearer than the game's own terrain reaches. |
| Fog | `AetherisClient.fogDistance` | While far terrain is drawn, the game's distance fog is moved out to where far terrain ends (`ViewportEvent.RenderFog`). Fog in water, lava, blindness and darkness is left alone. |
| Far limit | `mixin/GameRendererMixin` (`getDepthFar`) | While far terrain is drawn the game's far limit of sight is moved out to far terrain's reach, so the game's drawing and the engine's share one projection and one depth. Only ever moved outwards. |
| Setting | `farTerrain` in the config and on the video settings screen | Reach in chunks, default 96, 0 for off. |

## Measured

The table and the three points under it were measured with the first version (reach 44 chunks, two-block cells). The owner
rejected that version's look ("the hills have melted"), and it was reworked the same day: one-block cells, colours
from textures, earth and stone on cliff sides, grain, shaded hollows, haze kept to the far end, reach 96 chunks.
With the reworked version, at 1920×1080 looking at the horizon: 465 frames a second by the game's count (vanilla
with DH drawing: 225 in the same run), far terrain's stage 0.11 ms of GPU, 28,917 tiles held, mesh 1,084,048 quads
and 66 MB. The reworked version has not yet been measured at 3840×2160. Pictures from the same spot:
`docs/reviews/2026-11-29-far-terrain-ours.png` (taken before the last brightening) and
`docs/reviews/2026-11-29-far-terrain-distant-horizons.png`.

Same view as the earlier measurements: 3840×2160, looking straight down at the showcase, render distance 12, lighting on.

| Setup | Frames a second |
|---|---|
| Aetheris, DH not installed (earlier) | 338 |
| Aetheris, DH drawing its own terrain (earlier) | 165 |
| Aetheris drawing far terrain from DH's data, DH's drawing off | 345 |
| Vanilla with DH drawing, same run | 294 |

- Far terrain's own stage: 0.011 ms of GPU looking down (4 of 115 regions in view), 0.07 ms looking at the horizon at
  1920×1080 (39 regions in view). The target is 5 ms a frame at 4K.
- The mesh: 673,539 quads, 41 MB of vertices, for 6,077 chunks out to 44 chunks.
- Asking DH: about 2 ms a chunk on average, 74 to 128 of 6,077 took over 50 ms. With six threads asking, everything
  within 44 chunks had arrived within the 12 seconds the capture waited.

## Compatibility notes

- DH: only its public API is used (`DhApi.Delayed.terrainRepo`, `worldProxy`, `configs`). Its world generation and
  storage carry on as before.
- Without DH installed there is no source, and nothing changes.
- The Nether and the End: far terrain is off where there is no sky light.
- Create contraptions and Sable physics objects are entities or sub-levels, not chunks, and are not part of far
  terrain. Nothing else in the dev pack reads DH's API (see the research document).

## Risks

1. **DH's saved setting.** Switching DH's drawing off through its API writes into the player's saved DH settings. The
   engine switches it back when far terrain stops, when the engine is closed and when the game shuts down, and once a
   session repairs it if the engine is not drawing far terrain. If the game is killed and the mod then removed, DH
   stays switched off until the player turns its rendering back on. A player who had deliberately disabled DH's
   rendering will find it switched back on.
2. **The join between near and far.** Far terrain stops one chunk short of the render distance, by a circle. Where the
   game has not loaded a chunk inside that circle there is a hole until it loads; where both exist they overlap by
   about a chunk and can show through each other.
3. **Changes are not followed.** A tile is asked for once. Ground the player changes, or DH generates later at a place
   already answered, does not update until the tile is dropped (by moving away) and asked for again. Chunks DH had
   nothing for are asked about again every 20 seconds.
4. **Flat colour.** One colour a block, no texture, no ambient occlusion, sky light taken as full. Caves and overhangs
   are not represented (the top of each column only).
5. **The whole mesh is rebuilt and uploaded at once** (41 MB) whenever the player moves two chunks or new tiles
   arrive. Not yet measured as a hitch while flying.

## Technical debt

- DH is reached by reflection because the mod is not built against DH's API jar. Building against it would also allow
  DH's `DhApiBeforeRenderEvent` to be cancelled instead of changing the player's saved setting (risk 1).
- Far water is an opaque blue surface, not the engine's water.
- No greedy merging of equal cells; regions are not occlusion-culled, only frustum-culled.
- Depth precision: with the far limit moved out, the game's 24-bit depth resolves about 1 block at 1,000 blocks and about 5 at 2,000. Enough for cells of 8 and 16 blocks out there, but a reach beyond 128 chunks needs a depth range of far terrain's own.
- Tiles are held at full one-block detail however far away (about 2.8 KB a chunk, 80 MB at 96 chunks).
- `getQuads(BlockState, Direction, RandomSource)` is the deprecated form; NeoForge's has model data and render type.

## Tests

`FarMesherTest`: quad counts for flat ground, sides to lower neighbours, the four levels of detail, the water flag,
tiles left to the game near the centre, and the order chunks are asked for. 88 tests pass.

## Next

1. Owner's look at it in the game.
2. Follow changes (re-ask tiles near the player on a timer, or on DH's chunk-modified event where it fires).
3. Per-region buffers so a move re-uploads only what changed.
4. The engine's own seen-chunks store as a second source (stage 1 of the research document).
