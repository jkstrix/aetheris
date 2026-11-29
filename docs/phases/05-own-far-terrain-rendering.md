# Phase 5: WorldRender's own far terrain, the rendering piece

Date: 2026-11-29. Contract: `docs/architecture/14-own-far-terrain.md`. Replaces the first attempt
(`docs/phases/04-far-terrain-step1.md`), whose files (`terrain/FarTerrain.java`, `FarMesher.java`,
`FarTerrainSource.java`, `FarMesherTest.java`) are removed.

**Read this first.** Everything below was developed and looked at against a made-up world
(`far/render/DevFarSource`, `-PdevFar`), because the real store was empty while this was built. The real store is not
connected to the renderer yet (that wiring is the lead's, see "What the lead must do"). So far terrain itself has
been judged, and the join with the game's own terrain has only been judged for holes, not for how it looks with real
data: in the dev pictures the made-up far world and the real near world disagree by tens of blocks, and what you see
where they meet (walls of cut ground round the real terrain) is that disagreement, not what a real world will show.

## What was built

| Part | File | What it does |
|---|---|---|
| Mesher | `far/render/FarMesher.java` | A patch (4 by 4 tiles, 64 by 64 columns) into quads: every run a box with a top, an underside where it overhangs, sides only where the neighbouring column is not solid, in the run's side colour. Greedy merging. Corner shading on tops, foot and overhang shading on sides, shallows and bed colour for water, curtains along chunk edges. 16 bytes a quad. |
| Rings | `far/render/FarRings.java` | Which level is drawn at which distance: level 0 to the detail distance (384 blocks), each level twice as far, the last to the reach. |
| Renderer | `far/render/FarTerrainRenderer.java` | Chooses patches, asks for tiles, meshes on workers, uploads within a budget, draws into the G-buffer, keeps the far shadow map, keeps the cover (which chunks the game draws). |
| Dev world | `far/render/DevFarSource.java` | Made-up terrain with hills, terraced cliffs in layers, forests, ledges, lakes with beaches, snow, towers; every level reduced from level 0 (tallest column wins, water where half is water). Levels 0 to 5. |
| Shaders | `shaders/far/quad.glsl`, `terrain.vert/.frag`, `shadow.vert/.frag` | Quads fetched by vertex number from a storage buffer; the five G-buffer layers; depth for the far shadow map. |
| Hook | `terrain/TerrainRenderer.java` | `drawFar` after the game's terrain; far shadow map bound to the resolve at unit 13; uniforms; the clouds' depth copy. |
| Libraries | `lib/terrain_frame.glsl`, `lib/lighting.glsl`, `lib/clouds.glsl`, `sky/clouds.frag`, `sky/volumetric.frag` | Far shadow lookup, cloud shadows to the far reach, periodic cloud pattern, distant clouds, haze. |

## Design

### Meshing that does not look melted

- A run is a box. A top is left out only where another run sits on it; an underside is drawn where the run hangs over
  a gap; a side is the run's height less wherever the neighbouring column is solid. A tree is a crown clear of the
  ground on a trunk one column wide, a cliff shows each run's side colour as a layer, a ledge has an underside.
- The lowest run of a column counts as going down for ever when sides are worked out, so a record that stops a few
  blocks under the surface leaves no slot of sky in a cliff higher than that.
- Sides are lit by the neighbouring column's ground below them (the air they stand in), not by their own run's top,
  which for buried rock is dark. Undersides are lit as the ground under them.
- Tops carry the game's corner shading (darker where taller columns stand round a corner), blended across the quad
  in the shader. Sides darken in the block above the ground they stand on and under an overhang.
- Merging: tops and undersides plane by plane, sides along their line. A top merges along a direction only if its
  shading does not change along it. In the dev world's forest: under 3 quads a column; whole dev scene about 1.1 a
  column on average (4.4 million quads for about 500 patches).
- Foliage: every block of leaves its own shade (much more than rock), dark gaps between leaves near by, crown sides
  darker low down, whole trees differing. The crown's shape is whatever the tiles say; no geometry is invented.
- Grain: five octaves (1/16 block, 1/4 block, block, 4 blocks, 16 blocks), each shown only while it is more than a
  pixel or two across and worked out only then. So nothing shimmers and the farthest ridge still has variation.
- Water: smooth (roughness 0.12, LabPBR reflectance 2%), so the existing resolve mirrors the sky in it; the bed's
  colour is mixed in by how shallow each corner is (3 at the shore to 0 at four blocks deep).

### Levels of detail

- Patches form a quadtree (a level n+1 patch covers four level n patches). Level 0 out to 384 blocks, level 1 to 768,
  level 2 to the reach (1,536 at the default 96 chunks). `-PdevFarDetail` / `-Dworldrender.farDetail` changes 384.
- No cracks, no skirts: where two levels meet, both are drawn through a band 15% of the distance wide, and the shader
  dissolves one into the other by one number a pixel that both use. Each level is a whole closed surface under the
  other, so there is no edge between them. Camera movement moves the band smoothly; nothing switches at once.
- Fallback: a patch that is not whole (some tile missing) has its parent asked for, and that one's parent, up to one
  level above the top ring. A parent is drawn exactly in the eighths (child tiles) the child has no ground for: the
  renderer gives each drawn patch a 64-bit mask of its children's tiles. A patch that has just arrived fades in over
  0.4 s where there is a parent under it. Coarse levels are meshed first, then nearest first.
- Quads are drawn a fifth of a pixel larger all round in their own plane, which closed the specks of sky that greedy
  merging leaves at T-junctions (seen in the first pictures, gone from the later ones).

### The join with the game's own terrain

- `TerrainRenderer` tells the far renderer of every section stored and released; a chunk counts as the game's 0.3 s
  after its first section arrives. The cover is a bit a chunk (128 by 128, 2 KB, sent only when it changes). The
  far shader discards fragments in covered chunks; a level 0 to 2 patch wholly covered is not sent at all.
- So there is no circle: a chunk the game has not built is still far terrain, and where the game draws, far terrain
  is absent, so the two never z-fight.
- Curtains: cutting far terrain out chunk by chunk leaves it open along the chunk's edge wherever the game's ground
  there is not exactly what the tile had (stale tile, blocks that are not whole, or the dev world). Along every chunk
  edge the mesh holds the cut face of the ground (one quad a column at most, merged, down to the bottom of the
  world), shown only where the chunk it faces is covered and sent only for patches near the game's terrain. This is
  what closed the holes the owner saw. Cost: about 10% more quads held.

### Shadows

- One far shadow map, 4096², over the whole reach (0.78 blocks a texel at 96 chunks), drawn from the far mesh (only
  faces turned to the light; a parent wholly replaced by children is left out).
- Two pictures. One is read; the other is drawn at most 700,000 triangles a frame and swapped in when complete. A new
  one is begun when the sun has moved 0.0025 as a unit-vector difference (about 0.14 degrees), the camera has moved
  96 blocks from the picture's middle, or the mesh changed (at most every 0.4 s). Between swaps nothing about a
  shadow moves: the picture is read with the matrix it was drawn with. Middle snapped to 64 blocks; grid turned 37
  degrees as the near maps are.
- Read in `lib/lighting.glsl` (`farShadow`) only beyond the wide map's edge, by the resolve only (`FAR_SHADOWS`
  define): 4 readings, each compared with the face's own depth at its place (as `castShadow`), looked up 0.7 texel
  off the block's own face. The game's terrain beyond the shadow distance gets these shadows too.
- Why a map and not a height trace: runs have gaps (crowns, ledges), which a height texture cannot hold, and the
  mesh is already on the GPU.
- Cloud shadows now reach far terrain's end (they faded out by 1,000 blocks).

### Distant clouds

- Found: the walk by cells stopped at 1,900 blocks, had faded by half at 1,400, and took at most 64 cells. Far
  terrain's hills at 1,500 blocks had clear sky over them.
- Now: the walk by cells fades out between 700 and 1,100 blocks; beyond, the same pattern is read smoothly at 4
  places along the stretch of the line inside the layer, out to 9,000 blocks, softened with distance, taking the
  horizon's colour and thinning with distance. Hidden correctly by far hills (same depth test).
- Review finding 8 (feedback loop): the clouds now read a copy of the frame's depth made just before them
  (`cloudDepth`), which has entities in it. One full-frame copy.
- Review finding 7 (jump every 4,096 blocks / 114 minutes): the pattern is now periodic over 4,096 blocks (noise
  steps of 8, 2.56, 10.24 and 256/70 cells, lattice wrapped). **No change is needed to the `cloudDrift` line in
  `WorldRenderClient`.** The pattern is slightly different from before (7 became 8 cells, and so on).
- A line of sight that meets the layer behind something already drawn is dropped before any walking.

### Haze and fog

- `sky/volumetric.frag`: with far terrain the veil follows `0.72 * (1 - exp(-distance / (0.45 * reach)))` instead of
  rising evenly to the fog: about 16% at 400 blocks, 23% at 800, 27% at 1,200.
- `WorldRenderClient.fogDistance`: fog from 62% to 97% of the reach. Far terrain dissolves into the sky behind it
  from 90% to 100%, so there is no edge against the sky.

### Threads

- Workers: a third of the processors, 2 to 8. A patch's 36 tiles are asked for without waiting; when all have
  answered the patch is meshed on a worker. At most 3 patches a worker in flight. A patch dropped meanwhile is
  skipped when its turn comes. `onChanged` marks the patch and its neighbours for meshing again.
- Render thread: chooses patches (when the camera has moved 8 blocks, or something arrived), uploads through the
  engine's `UploadRing` into ranges of a `GeometryArena` (32 MB buffers) within 1.5 MB and 0.4 ms a frame, draws.
- Drawing: one multi-draw call for each buffer in each 192 blocks of distance (nearest first), faces that cannot
  face the camera left out per patch (a third of the triangles). No change to `gfx.api`.

## Measured

Machine: the owner's (RTX 5090). Dev world, 96 chunks reach, detail 384, render distance 12, clouds on, time 3800.
"Other instance" means the lead's test game was running at the moment of the figures, which can inflate them.

| View | Frames a second | Far draw CPU / GPU ms | Far shadow | Far upload | Clouds | Triangles sent | Other instance |
|---|---|---|---|---|---|---|---|
| 3840×2160, horizon | 302 (2.74 ms median) | 0.123 / 0.507 | 0.007 / 0.022 | 0.023 / 0.001 | 0.020 / 0.201 | 2,025,394 in 19 calls | no |
| 3840×2160, horizon, other spot | 325 (2.89 ms) | 0.132 / 0.444 | 0.002 / 0.001 | 0.010 / 0.000 | 0.016 / 0.177 | 1,698,028 in 15 calls | yes |
| 3840×2160, straight down | 367 (2.55 ms) | 0.008 / 0.000 | 0.000 / 0.000 | 0.005 / 0.000 | 0.012 / 0.045 | 0 | yes |

- Held: 4.4 million quads, 67 MB used of 96 MB in three buffers; 12 MB staging; two far shadow maps, 128 MB;
  the clouds' depth copy, 33 MB at 4K.
- Meshing: 2 to 5 ms a patch on 8 threads; about 570 patches at start.
- Flying east at 40 blocks a second for 8 s (4K): about 180 patches meshed; most sent in one frame 1.0 to 1.5 MB;
  longest upload in a frame 0.15 to 0.34 ms. At 120 blocks a second (1080p): 1.4 MB, 0.42 ms, 11 patches waiting
  at the end.
- One upload of about 10 ms happens once, in the first seconds after far terrain starts. Cause not established
  (suspected: first use of the staging buffer and creation of the first 32 MB buffer).
- With the game's clouds on, "shafts" cost 0.31 to 0.59 ms at 4K horizon (1.47 ms in one run just after a flight).
  That pass is not this piece's, but every step of it takes a cloud shadow reading; earlier measurements of it were
  taken with the game's clouds off (`renderClouds:false` in the dev profile).

Not measured: anything with real tiles; the far shadow map's GPU time averaged over continuous flight (only single
frames were read, 0.02 ms and below when idle); what the clouds cost before this change; night; rain; 1080p stage
timings after the last changes; memory under a render distance of 32.

## Pictures (`docs/reviews/`)

| File | What it shows |
|---|---|
| `2026-11-29-own-far-terrain-horizon.png` | 1080p, dev world, before curtains. Trees are crowns on trunks, terraces show layers, towers have their walkway, lake with beach and shallows, clouds to the horizon, cloud shadows on far hills. The pale patches beside the platform are the holes the owner saw. |
| `2026-11-29-own-far-terrain-4k.png` | 4K, same spot, before curtains. |
| `2026-11-29-own-far-terrain-4k-down.png` | 4K straight down: no far terrain in view. |
| `2026-11-29-own-far-terrain-in-flight.png` | 4K in mid-flight with curtains: no holes; the green walls are the made-up ground cut open where it stands higher than the real ground. |
| `2026-11-29-own-far-terrain-ground-level.png` | 4K from the ground: far hills and a tower beyond the game's terrain, a curtain visible mid-left. |

## Gaps: what was found, what was fixed, what remains

- Fixed: sky through the cut where far terrain meets the game's terrain (curtains). In the dev world this shows as
  walls; with tiles that match the world it should be hidden.
- Fixed: specks of sky at T-junctions (quads grown by a fifth of a pixel).
- Remaining, by design: floating runs (crowns, ledges) have no curtain, so a crown cut exactly at a covered chunk's
  edge is open on that side.
- Remaining, possible: in a level band a pixel that neither level draws, where the two surfaces are at very
  different distances along the line of sight. The overlap was widened; none was found in the last pictures, but it
  is not proved impossible.
- Remaining: at a patch drawn only at the screen's edge, a parent may discard for a child that the frustum test
  dropped (their heights differ). A pixel's width at the edge of the screen; not seen.
- Not judged: popping while tiles arrive from a real store (the dev source answers in order and quickly), and the
  0.3 s rule for cover with real chunk loading.

## Not done

- No GPU occlusion culling of patches (the Hi-Z pyramid is not used). Far terrain is drawn after the game's terrain,
  so hidden fragments are rejected, but hidden patches still pay for their vertices.
- No broken silhouette for coarse crowns; no separate cheaper shader for patches that need no discard.
- Far shadows are read only beyond the wide map: a far mountain does not shade the ground within 96 blocks.
- Blended terrain (the game's water) and relit entities do not read the far shadow map.
- Review finding 4 (hand pass under water): not touched, as the lead asked.
- No setting on the video screen for the detail distance.

## Risks and debt

1. Far draw is 0.45 to 0.5 ms of GPU at 4K looking at the horizon: a tenth of the 5 ms budget, not "a small
   fraction of a millisecond". Vertex work (2 million triangles) and five-layer fill both count.
2. Depth: the game's projection with the far limit moved out resolves several blocks at 1,500 blocks. Far surfaces
   close together can flicker there; not seen in the pictures, not tested in motion.
3. The cover's 0.3 s rule is a guess about how quickly a chunk's sections follow one another.
4. `far/render` uses `terrain.GeometryArena` and `terrain.UploadRing`, so the two packages depend on each other.
5. The render thread walks every patch each frame (0.12 ms CPU at about 500 patches).
6. The dev source's reduction (tallest column wins) is not the store's; coarse levels may look different with
   `FarReducer`.
7. `DevScreenshots` gained `-PdevClouds`, `-PdevFly=speed` (with a mid-flight picture, `dev-flight.png`);
   `build.gradle` gained those and `-PdevFar`, `-PdevFarDetail`.

## What the lead must do to connect the real store

1. In `WorldRenderClient.farSource()` return the dimension's `FarStore` (it is a `FarTileSource`). The dev source is
   used only with `-Dworldrender.devFar=true`.
2. Keep passing a `world` number to `setFarTerrain` that changes with the world or dimension: the renderer drops
   everything and listens to the new source when the source object or that number changes.
3. `setFarTerrain(source, on, world, nearChunks, reach, detailBlocks)` has one new argument (384).
4. The renderer asks for levels 0 to top + 1 (3 at the default reach) and for the ring of tiles round each patch. A
   null answer is taken as "none yet"; `onChanged` brings the patch back.
5. Then launch the game with real tiles and judge the join, the levels and the shadows again: none of that has been
   seen with real data.

## Tests

`far/render/FarMesherTest` (13) and `FarRingsTest` (3). Whole suite on 2026-11-29: 280 tests, 0 failed, 2 skipped.

## Addendum, 2026-11-29 afternoon: first look with real tiles

The lead connected the real store (`FarClientLink`), and the owner's world showed three faults the made-up world had
hidden. Before: `docs/reviews/2026-11-29-real-tiles-grey-walls.png` (the lead's) and
`2026-11-29-real-tiles-before-walls-fix.png` (mine, after the first two changes below but before the third). After:
`2026-11-29-real-tiles-after-fix.png`, and its sunlight layer `2026-11-29-real-tiles-after-fix-sunlight.png`.
Reference: `2026-11-29-far-terrain-distant-horizons.png`.

What changed, all in `far/render/FarMesher.java` and `shaders/far/terrain.frag`:

1. **Walls to bedrock (the main cause of the grey walls).** A real column's record goes down to the bottom of the
   world as one run. Towards a column with no runs the mesher drew that whole run's side: a wall 130 blocks high
   round every hole in what was known. Real tiles have many empty columns (tiles not arrived, and tiles that have
   arrived with columns empty). Now there is no side at all towards a column with no runs. Treating only missing
   tiles this way was not enough (the "before" picture of mine): empty columns inside tiles that had arrived made
   the same walls. Price: land that really ends in nothing (an island in a void) has no side there.
2. **Slopes at coarse levels.** Above level 0, the sides of a column's ground are coloured as its surface (the top
   run's colour seen from above) down to twice the column's width below the top; only deeper faces show the run's own
   side colour. A step no higher than twice the column's width is a slope of at most about 63 degrees at that
   sampling, which is a hillside, not a cliff. Level 0 is unchanged (a grass block shows its own side). Pieces that
   look alike and lie one on the other are merged, so this adds no quads.
3. **Water.** Far water was drawn in its own tint and lit like a painted floor, with roughness 0.12: pale, and
   mirroring the sky all over. It is now the colour deep water comes out as (the tint with red taken out most and
   blue least), lighter and greener over a shallow bed, with roughness 0.28 so the sky shows only at a glancing angle.

Result in the picture from the high vantage (1920×1080, real tiles, render distance 12): the hills beyond the lake
are green and brown slopes, the far lake and river are blue, there are no walls and no holes, and the join with the
game's terrain cannot be found by eye. In the sunlight layer the far shadow map's shadows carry on from the near
maps' without a line, cloud shadows lie across both, and flat ground is clean. At that picture: 504 frames a second;
far draw 0.139 ms CPU / 0.468 ms GPU for 2.32 million triangles in 18 calls (1080p); 4.8 million quads held, 73.7 MB.

Tests: `FarMesherTest` now 16 (no walls beside empty columns or beside a patch whose neighbours have not arrived; a
coarse slope is its surface's colour and a coarse cliff shows rock below twice the column's width; a low wall at
level 0 still shows its layers). Whole suite: 287 tests, 0 failed, 2 skipped.

Not done, not checked (the work was stopped at the owner's time limit):

- One viewpoint only with real tiles (high, looking at the horizon, noon). Not looked at: ground level, straight
  down, in flight, low sun, 3840×2160, or the world while its tiles are still arriving or being replaced by better
  ones (rough tiles replaced by real ones will re-mesh patches often; that path is the ordinary `onChanged` one but
  was not watched).
- The skin rule's depth (twice the column's width) was chosen by reasoning and one picture, not tuned.
- Where nothing at all is known there is now sky until tiles come; whether that is seen in practice depends on how
  fast the store fills.
- Far water has no depth of its own to go by beyond the shallows' three steps; a deep lake is one colour.
- During these runs two earlier game instances of mine were left running for some minutes (my closing command
  matched a flag that is not on the game's command line), which locked the world and spoiled two runs. They are
  closed; runs are now marked with `-PdevMark=rendering` and closed by that mark.
