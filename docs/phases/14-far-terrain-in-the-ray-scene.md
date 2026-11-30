# Far terrain in the ray scene (RT8), and the portals' bending looked for only where it can bend (RT17)

Date: 2026-11-30. Open items RT8 ("Far terrain casts no traced shadow") and RT17 ("Portal bending costs eight G-buffer
reads a terrain pixel"). Built on branch `rt-far-and-portal`, merged with `main` at `a1883ab` (the tracer's structures
compacted, RT1's maps, light through glass) and at `36be8d8` (entities in reflections, which took the mask's bit 16:
far terrain's is 32, `MASK_FAR`, in no other ray's mask, `MASK_MIRRORED` included) and at `5be3b01` (lamp haze and lamp
shadows, which took the first of the four unused vec4s for `uLamps`: the bending regions are the next two, at 2768 and
2784), and reconciled with each. Compiled, unit-tested, the ray shader compiled for
Vulkan by the tests; **nothing here has run on a graphics card or in the game.** See "Not verified, plainly" and the check
lists at the end of each part.

## RT8. Far terrain in the ray scene

With rays on, far terrain is now in the rays' world: distant mountains cast traced shadows of the sun and moon on the
game's terrain, on water and glass, on creatures and on far terrain itself; the hand and the light in the air are shaded
by them (the sun's maps traced by rays meet them); and traced reflections mirror them (a lake shows the mountains across
it). A setting of its own, **Traced Far Terrain** (`tracedFarTerrain`, on by default, under Ray Tracing on the video
screen). With it off, or with rays off, far terrain keeps its own shadow map exactly as before.

### What was built

| Part | Where | What it does |
|---|---|---|
| Far quads taken apart | `far/render/FarQuads.java` | far/quad.glsl's corners, face, flags and light, on the CPU (shared with RT17's hot box) |
| The ray mesh | `far/render/FarRayMesh.java` | A patch's quads as the tracer holds them: undersides and the four sides, no tops, curtains or water; sides merged again where colour or light kept them apart; wound outwards as the game's faces are; 8 bytes a vertex (16-bit x, y, z and a word of what the quad says of itself) |
| Far terrain's side | `far/render/FarTerrainRenderer.java` | `setTracer`; the ray mesh made on the meshing workers beside the drawn one; which patches are in the rays' world and how each is shown; jobs for a patch's ray mesh alone when a tracer arrives or a patch comes back into the set; the cover and its numbers given every frame |
| The tracer's side | `gfx/vk/TracedSun.java` | A third book of structures (`far`), its own copy slab, built through the same build loop within a budget of its own, compacted as sections are, placed last nearest first in a mask bit of their own (`MASK_FAR`), opaque or not per patch; a buffer a frame of what far terrain's rays are told (`FarFrame`, binding 10) |
| The ray shader | `TracedSun.SHADER` | `farBlocked` (every sun's ray: `sunRay`, and the sun on what a mirrored ray met: `sunOn`), `farMeet` (mirrored rays), `farExit` (the sun's maps), `farPassedBy` / `farCovered` (far terrain where the game draws is passed by) |
| Interface | `terrain/SunTracer.java` | `farStored`, `farShown`, `farReleased`, `farCover`, with `FAR_HIDDEN`, `FAR_WHOLE`, `FAR_PARTLY_COVERED`; defaults that do nothing |
| Renderer | `terrain/TerrainRenderer.java` | `setTracedFarTerrain`; far terrain given to the tracer and taken back with it; `uEntityShadow.x` (the slot unused since the entity map) says far terrain was in this frame's rays; `drawnMapRead` and the far shadow map follow (below) |
| Lighting pass | `terrain/resolve.frag` | takes the traced answer for far terrain's pixels too when `uEntityShadow.x` says so |
| Setting | `AetherisConfig`, `AetherisVideoScreen`, `lang/en_us.json` | `tracedFarTerrain`, one block each |

### Design decisions

1. **The patches' own meshes, at the level they are drawn.** Two other ways were weighed. A coarser level for the rays
   (level 2 or 3 everywhere) would hold a quarter of the triangles, but far terrain's own pixels would then be shaded by a
   coarser copy of themselves, standing above them in half the places (the reducer keeps a cell solid by majority, not
   by its highest column), and near the game's terrain the shadows would be of ground four blocks a column while the
   ground drawn there is a block a column. A height field a patch cannot hold what far terrain was built to show (crowns
   clear of the ground, overhangs: `docs/architecture/14-own-far-terrain.md`). So the tracer holds what is drawn, patch by
   patch: the drawn patches less those wholly taken over by whole finer ones (`replaced`, as the far shadow map leaves
   them out) and those wholly under the game's terrain (`hidden`).
2. **Only undersides and sides, and back faces passed by.** Every far ray is sent with back faces culled: a ray meets a
   face only from the side it faces (the same convention lamp rays already rely on with the terrain's faces, wound as the
   game winds them; `FarRayMesh` winds each quad outwards and the tests check it). A ray going up (towards the sun or the
   moon, or mirrored off water) can enter a box only by an underside or a side facing it, never by a top: so tops are not
   held (37% of the quads drawn), nor curtains (10%: drawn only along the game's cut) nor water (near water does not stop
   the sun either). Two things follow that matter more than the memory. A ray from inside a box leaves it freely, so the
   finer ground of one level under the coarser copy of the next, in the band where both are drawn, is not shaded by the
   copy, nor is the game's ground by far terrain's copy of a neighbouring chunk. And far terrain's own pixels are never
   shaded by their own faces: tops are not there, and a face turned to the sun is met only from behind.
3. **Where the game draws, far terrain is passed by.** Far terrain exists for chunks the game draws too; it is discarded
   there when drawn (`far/terrain.frag`, `covered`). Rays do the same: a patch with any of the game's chunks in it, near
   enough for that to be asked, is placed not-opaque (`VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR`), and a ray that meets
   it asks `farPassedBy`: the chunk of the place just inside the box it met, looked up in the very cover far terrain is
   drawn with (128 by 128 bits, given every frame). Patches with none of the game's chunks are opaque and cost nothing
   extra; patches wholly under the game's terrain are not placed. So the game's ground is never shaded by far terrain's
   coarser copy of itself. The cover is the drawn one, including its rule that a chunk counts as the game's 0.3 s after
   its first section arrives: for those 0.3 s a newly loaded chunk at the edge of the view may be shaded by both.
4. **Which rays meet it.** Every ray towards the sun or moon (`sunRay`: the frame's rays from the G-buffer, so the game's
   terrain and far terrain's pixels; the late rays, so creatures, block entities, water and glass), the sun on what a
   mirrored ray met (`sunOn`), the mirrored rays themselves (`farMeet`, out to 4,096 blocks where the terrain's go 256),
   and the sun's maps (`sunMaps`: a texel is wholly shaded when far terrain stands sunward of the map, and otherwise its
   depth is where its ray first *leaves* far terrain, `farExit` with front faces culled: the depth of a solid's far side,
   which shades what is behind it and not its own sunlit face). Lamp rays do not: their reach is a few blocks. Bounced
   light does not: it looks 48 blocks, and far terrain is farther.
5. **Far terrain's own shadow.** Its pixels are in the G-buffer like the game's (`far/terrain.frag` writes the same
   layers and the frame's depth), so `trace/depth.comp` already stored a start for each and the tracer sent their rays;
   only the lighting pass ignored the answer beyond the game's reach (`uFar.x`) and read the far map. With far terrain in
   the rays it takes the answer everywhere (`uEntityShadow.x`), the steadying over time and the neighbour softening as for
   any pixel. The start is lifted towards the eye by 0.15% of its distance (depth.comp, unchanged): 2.25 blocks at 1,500,
   more than the depth buffer's error there (about 1.3 blocks), so a start is in open air.
6. **No stall.** The ray mesh is made on far terrain's meshing workers beside the drawn mesh, from the drawn mesh's own
   quads (one pass over them, a sort of the sides). The render thread copies it once into the tracer; the tracer builds at
   most 131,072 triangles of far terrain a frame (about a tenth of a millisecond; the first patch always), after the
   sections and moving structures, through the same build loop, so the staging and scratch budgets are shared. A patch
   given a new mesh keeps its old structure until the new one is built. When a tracer arrives (rays or the setting
   switched on) every patch's ray mesh is made again by jobs for that alone, nearest first, which send nothing to be
   drawn. A patch leaving the set is hidden at once and let go of after the 2 s far terrain keeps an unwanted patch.
7. **Instances, compaction, slabs** (main's scheme, kept). Far patches are placed last, after the shapes, nearest first,
   in whatever room the sections have left: at the limit they are the farther things and go before any section, and the
   shapes and moving structures keep their places. One instance a patch, some 260 to 480 (below): beside 65,536 they
   change nothing. Their structures are built allowing compaction and compacted three frames on as sections' are (they are
   built once a mesh and then stand), as built in the small blocks of `builtStructures` and as compacted in
   `compactedStructures`; `compact` now asks the structure's own book (`Held.book`). Their vertex copies are a slab of
   their own (`farVertices`, 32 MB blocks), so the tracer's statistics can say what far terrain holds.
8. **The far shadow map with far terrain in the rays.** For the agent working on which maps are drawn: **with Traced Far
   Terrain on and the tracer answering, nothing reads the far shadow map**, and it is no longer drawn: `far.updateShadow`
   is told not to while far terrain was answered by rays the frame before (`farTracedLast`), and the lighting pass is not
   given it. It is begun again the first frame without an answer (tracer gone, failed, or setting off), and while it is
   being drawn (a few frames) far terrain's pixels take the wide map's edge and the sky light's stand-in. Its two 4096²
   textures (128 MB) stay allocated, as they were. Likewise `drawnMapRead` (RT1) now says the sun's drawn maps are read by
   nothing while far terrain is in the rays: the lighting pass no longer reads them beyond `uFar.x` (its rule is
   `TerrainRenderer.drawnMapRead(answered, farDrawn, farTraced, reaches)`, tested).
9. **Not asked where it cannot be met.** A ray towards the sun from within the ground the game draws all round, that has
   risen above the highest far terrain before it leaves that ground, does not trace far terrain at all (the far renderer
   gives how near the camera there is no far terrain to meet, from anywhere in the camera's chunk, and the highest block
   given). At midday that is nearly every near pixel; at sunset, when mountains do cast long shadows, it is few.

### What it costs

Measured on the CPU (`FarRayMeasurements`, `AETHERIS_MEASURE=1`, the made-up world at the default far terrain: 96 chunks,
detail 384), worked out for the card from main's own figure (237 MB of structures for 3.8 million triangles: 62 bytes a
triangle as built, about half that compacted):

| Render distance | Patches | Quads drawn | Quads held | Triangles | Vertices | Structures as built / compacted (est.) |
|---|---|---|---|---|---|---|
| 12 chunks | 476 | 4,070,007 | 1,959,474 (48%) | 3.9 million | 60 MB | ~240 MB / ~120 MB |
| 32 chunks | 260 | 2,864,266 | 1,412,012 (49%) | 2.8 million | 43 MB | ~175 MB / ~90 MB |

- Of the quads drawn, tops are 37%, curtains 10%; merging the sides again saves another 9% on the made-up world (real
  cliffs, layered grass, earth and stone, should give more). The whole measurement (made-up tiles, meshing and making the
  ray meshes of 476 patches) took 15 s on one thread; the ray meshes' own share was not timed apart.
- **Memory**, steady: about 150 to 200 MB at 96 chunks (compacted structures and vertices), less at longer render
  distances, which leave less to far terrain; up to about 300 MB while it is first built, until compaction catches up.
  Plus 6 kB of far frames and 2 kB of cover.
- **Instances**: one a patch, 260 to 480 here.
- **Build time on the GPU**: a few dozen frames at about a tenth of a millisecond each when far terrain first arrives or a
  tracer is set; then only as patches are refined or replaced.
- **Frame time**: not measured (no card). The rays added are one far query a sun ray where it is not skipped (point 9),
  with the first hit ending it, through a few hundred instances, and far pixels now trace far terrain as well as the
  game's. Expected a few tenths of a millisecond at 4K with DLSS at quality mode looking at far terrain at a low sun; to be
  read on the card. Saved: the far shadow map's drawing (up to 700,000 triangles a frame while it is rebuilt, which it was
  about twice a second as the sun moves) and the drawn sun's maps where only far terrain read them.

### Tests

- `far/render/FarRayMeshTest` (4): which quads are kept and which left out; every quad wound outwards, both triangles,
  flat on its face's plane, on whole columns and blocks; what a quad says of itself read back as the shader reads it;
  merging covers exactly the cells the sides covered, no two overlapping, on real made-up patches at levels 0 to 3.
- `far/render/FarRaysTest`: far terrain and a recording tracer over the fake device with the made-up world: what is given
  and where each patch's first column is, how each is shown before and after the game draws the chunks round the camera
  (`FAR_PARTLY_COVERED`, the cover's bit, how near there is none to meet: 32 blocks for five chunks by five), the cover
  given every frame, everything let go of with the tracer, a new tracer given everything with nothing sent to be drawn
  again, and far terrain off letting go of it all.
- `TracedSunTest` (+2): a far patch's packed corner lands at its place relative to the camera at levels 0 to 3, far out;
  the shader finds a far patch's quads as one geometry of its own kind.
- `TraceShaderTest` (+1): the far frame's offsets and stride as written, the shader's instances a frame, `MASK_FAR` in no
  other ray's mask, `KIND_FAR`, `FAR_WORDS` against `FarRayMesh`, where the face is read, `FAR_NORMALS` in the faces'
  order, each far ray's culling, and that `sunRay`, `sunOn`, the mirrored rays and the sun's maps ask far terrain. (The
  binding check that was there already holds binding 10.)
- `SunTracerTest` (+2): the setting gives far terrain to the tracer and takes it back; the tracer gone, it is given to
  nothing; the lighting pass is not told far terrain was traced when none is drawn; `drawnMapRead`'s rule.
- `FarRayMeasurements` (measurement, on request).

### Not verified, plainly

- Nothing has been run on the card. In particular: that the winding convention is front-facing from outside for far
  terrain's transform as for the terrain's (reasoned from the lamp rays, which depend on it, and from the same winding
  and a positive scale); that a not-opaque instance's candidates come to the shader after culling, so `farPassedBy` is
  asked only of faces met from the front; that `R16G16B16A16_UNORM` at an 8-byte stride builds (the card was asked for
  the format at 28; the stride is not part of that question).
- Memory and build figures are worked out from counts and main's bytes a triangle, not read from the card.
- Patch edges: neighbouring patches meet on shared edges in floating point after a scale each; a ray exactly along a crack
  could pass. Not seen to matter in reasoning; not looked for.
- Mirrored rays going down (off a wall, not water) pass through far terrain (no tops), and fall back to the screen and the
  stand-in sky as before.
- Far lava gives no light of its own to a mirrored ray.
- The 0.3 s cover rule (point 3).

### To check on the card (RT8)

1. **Start.** Rays on, far terrain on, Traced Far Terrain on (the default). No error in the log. The tracer's statistics
   line (`-Daetheris.devScreenshots`, every 600 frames) ends with `far terrain: N patches (T triangles) held, P placed last
   frame, W waiting; V MB of their vertices, structures A MB as built, B MB now (C compacted)`. Expect at 96 chunks N about
   250 to 500, W falling to 0 within a few seconds, V 40 to 60, B about half of A once C nears N. The far terrain line of
   the overlay ends with `in the rays' world: N patches given, S shown (K with the game's terrain in part of them), 0 asked
   for, none to meet within R blocks`.
2. **Long shadows of mountains** at a low sun (`/time set 12500` or 23300, a valley with high ground to the west or east):
   the mountains' shadows fall across the game's terrain near by, across far terrain, across a lake; a creature walking
   into it darkens; the hand darkens (F5 off); the light shafts stop at the shadow. Compare with Traced Far Terrain off:
   there the near ground is lit (the old way: only beyond the wide map) and far terrain has the far map's softer shadows.
3. **No self-shadowing.** Midday, looking at far terrain from a high place: far terrain is lit as before, with no dark
   speckle or bands on its slopes, and none in the band where two levels of detail meet (at 384 and 768 blocks). Fly
   along the edge of the loaded chunks: the game's ground right at the edge is not darkened by far terrain's copy.
4. **Reflections.** A lake with hills across it: the hills are mirrored in the water (where before the far bank showed
   the stand-in sky). Switch Traced Far Terrain off: the far bank in the water goes back to what it was.
5. **Switching.** Toggle Traced Far Terrain, Ray Tracing and Far Terrain several times; F10 off and on: no error, no
   "left GPU memory allocated" at close; the statistics' far patches go to none and come back.
6. **Frame time**, 3840 by 2160, DLSS quality, looking along a valley at a low sun, Traced Far Terrain on against off
   (same place, one after the other): the overlay's frame time median. And the far shadow map: with it on, the timings'
   "far shadow" stage reads about 0.
7. **Memory**: the overlay's mesh category with Traced Far Terrain on against off, once settled.

## RT17. The heat over lava and the portals' bending, looked for only where they can bend

### What was built

The lighting pass (`terrain/resolve.frag`) bent the picture in two ways with the look on, at every terrain pixel of every
frame: the heat over lava (three taps down the screen, each reading the glow, and colour and depth where lava is found,
and 3 readings for the pixel itself) and the portals (four taps to each side, each reading colour, glow and the normal,
and 2 for the pixel). Now the CPU works out, each frame, two rectangles of the screen
(`terrain.Bending`, written to `uBendHeat` and `uBendPortal`, which take the place of half of the frame block's unused
matrix, so nothing after them moves), and each of the two is looked for only within its own. With no portal or lava near
the camera both are empty and the pass reads nothing for either. The test is a comparison with four numbers the same for
the whole screen, so whole blocks of pixels take the same way.

Where the rectangles come from: every quad that can leave one of the marks the pass looks for, projected with the very
matrix the G-buffer was drawn with (jitter and all), a pixel wider all round, and widened by as far as the pass looks (90
rows of 1080 up for the heat, 26 to each side for the portals, rounded up and one more). Those quads are found when they
are meshed, on the CPU: the terrain's sections (`TerrainStreamer` keeps each section's marked box, scanned on upload), the
moving structures' parts (`MovingStructures`, whole part boxes), and far terrain's quads of the strongest light
(`FarQuads.hottest`, on the meshing worker; only patches drawn this frame). Lava farther than 56 blocks (plus one) is
left out: it bends nothing. `-Daetheris.bendEverywhere=true`, or the dev remote's `prop aetheris.bendEverywhere true`,
makes both rectangles the whole screen, which is the old pass exactly. The overlay says `bending looked for: heat W x H px
(P%), portals ...`.

### Why the picture is the same: the proof

Within its rectangle each part of the pass is the code it was, line for line. Outside it:

- **Heat.** A pixel is moved only if `hot > 0`, and `hot` grows only from a tap that falls on a pixel the G-buffer marks
  with a glow over 0.998 (255 of 255) and the "drawn" colour alpha, with depth nearer, at a distance under 56 blocks
  (`1 - smoothstep(20, 56, d)` is exactly 0 from 56 on). A glow of 255 is written only by `terrain/gbuffer.frag` for a
  fluid quad flagged as giving light (lava: `glows = 1.0`; every other path gives at most 0.6, or a specular value, which
  is 0 at 255 and at most 254/255 below it), and by `far/terrain.frag` for a quad of light 15 that looks molten (every
  other far quad is held to 0.96); the Flywheel backend writes the specular value only. So every such pixel lies inside
  the projection of one of the boxes taken in, if it is within 56 blocks. A pixel's taps are straight down the screen
  (same column, rows `y - int(k * unit)`, k at most 90, clamped at 0); a tap can fall in a rectangle only if the pixel is
  in that rectangle's columns and between its bottom row and its top row plus `int(90 * unit)`, which is what the heat's
  rectangle is. So outside it `hot` stays 0 and nothing moves.
- **Portals.** A pixel is moved only if one of its four taps (26 rows of 1080 left, right, up, down, clamped to the
  screen) falls on a drawn pixel whose glow is in (0.988, 0.996), which as bytes is 252 or 253, or whose normal's spare
  number is within 0.05 of a quarter. A quarter is written only for quads flagged `FLAG_RIFT`, with the look on. 252 and 253
  are written for the End portal's surface (material 32, not a fluid) and otherwise only by a LabPBR specular map whose
  alpha is under 255 somewhere (it can be sampled, filtered and mipped, to any value between). So with no such map
  (`AtlasImage.leastAlphaPlaced`, worked out as the maps are placed) every such pixel lies in the projection of a rift's
  or an End portal's box, and a tap can fall there only from within `int(26 * unit)` of it, which is the portals'
  rectangle; with such a map the portals' rectangle is the whole screen, as before. Outside it, nothing is drawn in and
  nothing torn, `moved` is 0 and the pixel stays. The portals' part reads the pixel as the heat left it, and is tested on
  that same pixel.
- The projection covers every pixel whose middle a box covers: the eight corners projected, floor and ceiling and a pixel
  more; a box with a corner behind the camera covers the whole screen; one wholly beyond a side of the view, none.
  Nothing moves vertices in the G-buffer pass (no waving), and far terrain's fifth of a pixel of growth is within the
  margin.

`BendingTest` does this as an experiment as well: the pass's two parts written out again in Java are run on every pixel of
36 made-up G-buffers (three sizes, random views with jitter, ground, walls, rifts, End portals, lava near and past 56
blocks), each drawn by casting each pixel's line of sight through boxes; the rectangles are found from the same boxes
by the production code; and every pixel outside them is shown to have `hot` exactly 0 and no portal's mark at its taps
(over 200,000 such pixels, and over 2,000 inside that are bent). It also checks the projection against 300 random boxes
drawn the same way, the marks found in meshes, and the numbers against the shaders' own (56, the taps, 26, 32, 253, the
quarter).

### What it costs and saves

- Saved: with the look on and no portal or lava in view, every reading of the G-buffer the two parts took: typically about
  20 a pixel (6 to 26, as the taps fall on sky, terrain or lava), at 2560 by 1440 (DLSS quality at 4K) some 70 million
  readings a frame. Not measured on the card.
- Spent: one scan of each solid mesh's quads as it is uploaded (a byte and a short a vertex), a box kept for the few
  sections with marks, and each frame a projection of eight corners for each of those few boxes. Microseconds.
- Near a portal or lava: the pass costs what it did, within the rectangles only.

### A/B check on the card (RT17)

1. A Nether portal (lit, look on) and a pool of lava 10 to 30 blocks away, both on the screen; `/tick freeze` (so the
   wobble and the lava stand still); Ray Tracing off, DLSS, Temporal Upscaler, Jitter, Motion Blur and Auto Exposure off
   (each makes frames differ from one another by itself).
2. Two screenshots in a row without changing anything (F2, or the dev remote's `shot a1`, `shot a2`): they should be the
   same; if not, something else still differs from frame to frame, and the comparison below is to be read against that.
3. `prop aetheris.bendEverywhere true` in the dev remote (or start with `-Daetheris.bendEverywhere=true`), another
   screenshot (`shot b`). It must be the same as the first, pixel for pixel, beside the portal, over the lava and
   everywhere else. (A difference picture of a and b: all black.)
4. The overlay's `bending looked for:` line: with the portal and lava in view, two rectangles round them; looking away
   from both (sky, or a plain field), `none, none`. With a LabPBR pack whose specular maps glow: the portals' rectangle is
   the whole screen (expected).
5. Frame time, 4K, DLSS quality, a plain field with the look on: compare `prop aetheris.bendEverywhere true` and `false`
   (the resolve stage in the overlay's timings).
6. The owner's eye: the wobble beside the Nether portal's frame, the pull towards the End portal, and the heat over lava
   in motion, as approved ("spot on").

### Not verified, plainly

- Not run. The equivalence is proved by reasoning and by the Java experiment above, not by comparing pictures from the
  card.
- A mod's own G-buffer writer other than the Flywheel backend, if there is one, is not covered (none is known: the engine's
  terrain, moving structures, far terrain and Flywheel's backend are all that write the G-buffer).
