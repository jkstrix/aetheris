# What the lamps' passes cost

Date: 2026-11-30. Open item RT23, `docs/open-items.md`, on branch `opt-c`. Built, unit-tested, every shader compiled in the
tests with shaderc (for OpenGL 4.5, and for Vulkan with the kinds of binding moved apart). **Nothing here has run on a
GPU or been seen in the game**: every millisecond below is an estimate until the card says otherwise. The counts of reads,
loops and passes are counted from the shaders' text and are exact under the assumptions stated with them.

The stage "lamp shadows" (`trace/lamps.frag`, which steadied the lamps' traced shadows, and `trace/airlamps.frag`, which
kept the lamps' answers aside for the haze) was measured at 3840 × 2160 with DLSS at quality (render size 2560 × 1440) at
0.27 to 0.45 ms among lamps at night and 0.08 ms by day with no lamp near. It had been worked out beforehand as 0.05 to
0.12 ms. The target: under 0.12 ms among lamps, nothing measurable where no lamp reaches, the picture unchanged.

## Where the time went

Counting the two passes as they were (per pixel of the render size; the air's pass at half size counted per pixel it
covers, a quarter of its own):

- **Every pixel of the screen paid, lamp or none.** `lamps.frag` read the depth and the grid's two texels at every pixel,
  then wrote a 4-byte answer. `airlamps.frag` ran at every pixel of the half-size picture while the light in the air was
  on, lamps near or not: five depths and up to four of the tracer's 16-byte texels, a loop over 21 bits for each of up to
  four pixels, and a 16-byte write. By day that is about 120 MB of memory traffic at 2560 × 1440 for nothing found, of
  which the air's pass is three quarters: the measured 0.08 ms.
- **Among lamps, nine reads of everything.** Each lit pixel read its own and its eight neighbours' depth (the centre
  twice), normal (the centre twice) and the tracer's answer: 31 reads before a lamp was looked at, 33 with the lightmap
  and last frame's picture, 9 of them 16-byte texels, all of it in a pixel shader whose answers, weights and lamp list
  were arrays indexed by number (kept in slow local memory by the compiler, as a rule). Then for each lamp its vote over
  the nine (a loop of up to 9 inside the loop over up to 8 lamps: 72 turns for 8 lamps). And the air's pass read the
  depth and the same answers again.
- **The grid was already used** to cut the loop to the up to 8 lights a cell lists (not 63); that part was right. The
  unshadowed light of each lamp is worked out here and again in the lighting pass (`lib/lamps.glsl`'s `lampDirect` against
  `lib/lighting.glsl`'s `directBlockLight`): necessary, since the share must be of this frame's light and the lighting
  pass applies it to this frame's light (keeping the light itself instead was turned down in phase 14: it would keep a
  flicker as a ghost). It is a few dozen sums a lamp, not where the time went.

## What was changed

### One pass, reading each texel once (`shaders/trace/lamps.comp`)

The two fragment passes are one compute pass in groups of 16 × 16 pixels. A group reads the 18 × 18 texels it needs (its
pixels and the ring round them) once into memory it shares: the depth of all of them, and where there is a surface its
distance ahead, its normal and the tracer's answer. Every pixel then takes its eight neighbours from that memory. The
rules are the two passes' own, step for step: the same-surface test (distance within 5% plus 0.3 blocks, normals within
0.02), the weights 4, 2, 1, the screen's edge standing in for what lies beyond it, the share, the keeping, the air's
majority with a tie counting as reaching.

- **The votes for all 63 lamps at once.** Instead of a loop over the nine neighbours for each lamp, each neighbour on the
  same surface is counted into three numbers of bits (ones, twos and fours, for each lamp a bit of each: the count of
  those beside the pixel and of the corners apart), and whether all or any say yes is an AND and an OR. Each lamp's vote
  is then read back with seven bit lookups. `LampsArithmeticTest` holds this to the old loop for random answers and
  random neighbours off the surface, all 21 lamps of a number, 20,000 times; and the air's majority to the old rule
  ("twice the yeses at least as many as answered") for every way four pixels can answer, and random ones.
- **The air's answers at no extra read.** The pixel at the first of the four pixels an air pixel covers (even x and y)
  writes it from the shared memory: the four pixels are inside the group, which starts at a multiple of 16.
- **No arrays indexed by number.** The lamps a cell lists are kept as bytes of two numbers; the answers live in the
  shared memory.
- **The lightmap's colour at full block light** (the same for every pixel) is read once a group, not once a pixel.

### Only where a lamp can reach (`terrain/LampReach.java`)

The pass finds something at a pixel only where its surface is within some lamp's reach. On the CPU, each lamp the rays
are asked about (the first 63, less those whose maker asked for no shadows) gives the box round its sphere of reach,
projected with the very matrix the G-buffer was drawn with by `Bending`'s own projection (a pixel wider all round, the
whole screen for a box partly behind the camera), and the rectangles are joined and widened to whole groups. The pass is
sent over that rectangle only.

- **Where the rectangle is empty the pass is not run at all.** The lighting pass is told so (`uLamps.z` 2: no pixel has
  a steadied share), and reads neither the steadied picture nor, as it would without one, the eight neighbours' answers:
  it does exactly what it did with a picture that held nothing everywhere, less one read a pixel. The light in the air
  is not given the air's answers; it reads them only where a surface is within a lamp's reach, which is nowhere. The next
  frame does not build on a picture two frames old.
- **What a picture held outside the rectangle is put back to nothing.** The two pictures turn about, and a pixel the
  pass does not write keeps what it held two frames ago. Each picture's last rectangle is kept on the CPU; the pass is
  sent over this frame's rectangle joined with that one, and the groups outside this frame's rectangle write nothing
  (zero) and read nothing. So the picture holds outside the rectangle exactly the nothing the old pass wrote there, and
  the lighting pass and the next frame's blended read of it see what they saw before. After a frame or two of the same
  rectangle only the rectangle is sent.
- **A group whose pixels all lie in cells of the grid that list no light** (and all inside the grid) reads nothing more
  than its depths and the grid, and writes nothing in its steadied pixels. A cell lists every light that reaches into
  it (eight at most, the strongest), so no light reaches any of those pixels: the old pass wrote nothing there, and the
  light in the air asks nothing of them.
- `-Daetheris.lampsEverywhere=true` (or the dev remote's `prop aetheris.lampsEverywhere true`) makes the rectangle the
  whole screen, as before there were rectangles, to compare picture and cost.

### The lamps' rays: as few queries as give the same answers (`gfx/vk/TracedSun.java`)

A lamp's ray was asked of the acceleration structure in two queries: first within the lamp's own half block (quads with
holes not counting; for a ray thrown down, the terrain alone), then from there to the surface (everything counting). The
comment there records why (the lantern's dark square, the pendant lamp's dark floor, the light through a wall, the
bollards' louvres) and none of that is changed. A query has a cost of its own before it meets anything (finding its way
down the structure to where the ray starts), and every lamp ray paid it twice.

- **A ray not thrown down** asks everything in both stretches: one query from the lamp to the surface, in which quads
  with holes count only from the end of the lamp's own block along the ray (`holesCountFrom`). The same set of things
  counts as before; it is one query, not two.
- **A ray thrown down** still asks two (the terrain alone within its own block, everything beyond), but beyond first,
  where a ray is most often stopped; its own block only where that one was not. The own-block query has no side effect
  (no quad with holes is looked at in it), so the order changes nothing.
- The answers are the same but for a quad with holes exactly at the end of the lamp's own block, where the two ways
  round a number may differ in the last place (the old second query started there). A lamp at its block's middle has no
  quads there (its own model is inside 0.49 blocks, its neighbours' faces at 0.5).
- `TraceShaderTest` holds the text of both ways round and that `holesCountFrom` is 0 for every other ray.

What it costs: every lamp ray was 2 queries. Now 1 for a ray not thrown down (walls, ground away from the lamp), 1 for a
ray thrown down that is stopped beyond its own block (a shadow on the floor), 2 for one thrown down that is not (lit floor
under the lamp). This is in the stage "trace" (the Vulkan rays), not "lamp shadows". How much of a lamp ray's cost the
second query was is for the card to say: for a ray a few blocks long, finding the way down the structure is a large part
of it, so the estimate is a fifth to a third less for the lamp rays, of which there are as many as lit pixels times lamps
in reach.

## The counts, before and after

Per pixel of the render size; the air's pass, at half size, counted per pixel of the frame it covers (a quarter of an air
pixel's own); with the light in the air on, as it is by default. "Reads" are texture reads; neighbours are taken all on
the same surface and none sky (the most there can be). In the new pass, each group of 256 pixels reads 324 depths, and
324 normals and answers where there is a surface: 1.27 each a pixel.

| | No lamp reaches the pixel | One lamp | Eight lamps |
|---|---|---|---|
| Before: `lamps.frag` | 3 reads (depth, two of the grid); 31 if its cell lists a light that does not reach it | 33 reads (9 depth + 1, 8 normals + 2, 9 answers, 2 grid, lightmap, last frame's) | 33 reads |
| Before: `airlamps.frag` (everywhere) | 2.25 reads (9 an air pixel), 21 × 4 bit turns an air pixel | the same | the same |
| **Before, in all** | **5.25 reads** | **35.25 reads**, 9 + 1 of them 16-byte answers; 9 neighbour turns, 9 vote turns | **35.25 reads**; 9 neighbour turns, 72 vote turns |
| **After** | **0** outside the lamps' rectangle (the pass not run at all where it is empty); **3.27** in a group no light reaches (1.27 depth, 2 grid); **5.80** in a group with a lit pixel | **6.80 reads** (1.27 depth, 1.27 normals, 1.27 answers, 2 grid, last frame's; the lightmap once a group), 1.27 of them 16-byte answers; 8 neighbour turns from shared memory, 1 lamp turn, no vote loop | **6.80 reads**; 8 neighbour turns, 8 lamp turns of seven bit lookups, no vote loop |
| The air's answers, after | from shared memory: 0 reads; 4 turns of a few bit sums an air pixel, no loop over the 21 bits | the same | the same |
| Passes | 2 (a full-screen draw each) | | |
| Passes, after | 0 where no lamp's reach is on the screen, else 1 dispatch over the rectangle (3 group barriers) | | |
| Writes, before | 4 bytes the steadied picture and 4 bytes the air's (16 an air pixel), every pixel | | |
| Writes, after | the steadied picture's 4 bytes in the groups sent (nothing, zero, in those no light reaches and those put back), the air's only in groups a light reaches; nothing outside the groups sent | | |

The lighting pass ("resolve"): unchanged where the steadied picture is bound; one read a pixel fewer in a frame where no
lamp's reach is on the screen.

### What that should come to (estimates, not measured)

At 2560 × 1440 the frame is 3.69 million pixels. The memory a full screen of lit pixels must move, before and after:

- Before: the depth, normals, the tracer's answers (16 bytes a pixel: 59 MB), last frame's picture and the steadied
  picture for the steadying, and the depth and the same 59 MB again, and a 15 MB picture, for the air: about 205 MB, about
  0.14 ms at the card's rate even if every neighbour read hit the cache. The measured 0.27 to 0.45 ms was then mostly the
  nine-fold reads, their waiting, and the arrays in local memory.
- After: each of those once: about 133 MB, about 0.09 ms. The tracer's answers, read once, are 59 MB of it, and are now
  the floor: only a smaller format for the lamps' bits in the tracer's image (63 bits fit 8 bytes, not 16) would go below.

So: **among lamps at night, estimated 0.08 to 0.13 ms** for the whole screen lit, less where the lamps' reach covers less
of it; it should meet the 0.12 ms target, but that is not certain until measured. **By day with no lamp's reach on the
screen, 0: the pass is not run**; with a lamp's reach on the screen but no surface in it, about 9 bytes a pixel of the
rectangle (under 0.02 ms for the whole screen).

## Tests

`./gradlew test`: 726 tests before, 0 failures (3 skipped, as before); after, 737, 0 failures (3 skipped); 744, 0 failures, after `main` was merged in at `585d5ae` (7 skipped: the
measurements, which run only when asked). Changed and added:

- `TraceShaderTest`: `trace/lamps.comp` compiles for OpenGL (as the driver compiles it) and for Vulkan with the textures,
  images, storage buffer and uniform block the renderer gives it; the frame block's `uLamps` read from it is where
  `TerrainRenderer.LAMPS_AT` writes it; the lamps' bits read as the tracer packs them, the air's masked to the lamps' bits
  and written at its own half-size pixel from the first of the four (and the air's picture is half the frame); the
  groups are `LampReach.TILE` each way, and the neighbours' rules are the two passes' own; the lighting pass reads no
  steadied share with `uLamps.z` 2 and no other pass reads it; the lamp rays' queries, both ways round.
- `LampsArithmeticTest`: the votes counted in bits' places are the old weighted vote, least and most; the air's
  majority is the old rule; a pixel no lamp lights, a group no lamp reaches, a group outside the rectangle hold nothing.
- `LampReachTest` (new): every visible place within any lamp's reach falls in the rectangle (300 random views with
  jitter, up to four lamps, 4,000 places each, half of them on the sphere's edge); the rectangle is in whole groups and
  within the screen; lamps behind, aside, below, or of no reach give nothing; rectangles join.
- `TracedFrameTest`: the steadying is one dispatch writing this turn's picture and the air's, given its rectangle; a
  torch two blocks off covers the whole screen (20 × 15 groups at 320 × 240); lamps whose reach is off the screen run no
  pass, tell the lighting pass so, give the air nothing, and are not built on two frames later; a lamp far ahead runs the
  pass over its small rectangle, and when it follows the whole screen, the picture that held the whole screen is put
  back to nothing over the whole screen once, then only the rectangle; the whole-screen switch for comparing.

## Risks

- **The rectangle must hold every pixel a lamp reaches.** It is worked out with `view.viewProjection()`, the matrix whose
  inverse the pass works its places out with (`writeUniforms`). If that ever changes, a lamp's light could be cut at a
  rectangle's edge (seen as a hard straight edge to a lamp's shadows and haze). `LampReachTest` holds the projection.
- **The light in the air reads the air's answers only where a surface is within a lamp's reach.** Elsewhere the picture
  is not written this frame (outside the rectangle, or in groups no light reaches) and holds older answers. That was so
  before for nothing; now it matters that the read stays guarded. `volumetric.frag`'s `lampReachesAir` asks them only
  under `away < lamp.reach` for lamps 0 to 62 that terrain stops. A group is skipped by the grid's word, worked out in
  double precision on the CPU; at a lamp's very edge of reach (within a hundred-thousandth of a block) the GPU's single
  precision might say "within" where the grid said "not": a pixel at the exact edge of a lamp's reach, where its light
  is nothing, might take an older answer for the haze. Not expected to be seen.
- **Places by the pixel's middle.** The old passes took the pixel's place from the full-screen triangle's interpolated
  position, the new from (pixel + 0.5) / size, as the tracer's own starts are worked out. They differ in the last place
  of a float at most; a neighbour exactly at a same-surface threshold might be counted differently. Not visible.
- **The compiler.** The pass relies on `memoryBarrierShared()` and `barrier()` between its three steps, and on the
  driver compiling the counts in bits' places as plain sums. A mistake in either shows as a pattern of 16-pixel squares
  in the lamps' shadows, or at the squares' edges: that is what to look for.
- **The lamp rays**: the same answers by reasoning, held by text; the card has not traced them.
- `ProgramDesc.compute` and image writes to an `RGB10_A2` texture are new to this pass in the engine (other compute
  passes write `RGBA32F`); OpenGL allows it (`rgb10_a2` is an image format of the core table). A driver that refused it
  would fail at start with a compile or GL error.

## Debt

- The tracer's image is 16 bytes a pixel and the lamps' bits are 63: an image of two 32-bit whole numbers for them (a
  new texture format and a change in `TracedSun`'s storage image shared with OpenGL) would take a quarter off the pass's
  floor and off the lighting pass's read of the answers.
- The air's picture is `RGBA32F` (16 bytes) for 63 bits and "answered": two whole numbers would do (8 bytes), with the
  light in the air reading them as such. There is no such texture format in the engine yet.
- The rectangle is one box round all the lamps: lamps at both sides of the screen send the groups between them, which
  then stop at the grid. Tiles worked out on the CPU (a list of groups) would cut that, for some CPU work a frame.
- No line in the overlay's report says how much of the screen the rectangle was (to be added with the report's other
  lines, which another branch is changing).

## Not verified, plainly

- Nothing has run on a GPU: not the pass, not the rays. NVIDIA's compiler has not seen `lamps.comp`.
- No cost was measured; every millisecond above is worked out.
- That the picture is the same: by reasoning and by tests of the arithmetic, not by comparing frames.

## To verify on the card

Timings: the dev remote's `report` (or F9, full report), "terrain stages, ms CPU / GPU": **"lamp shadows"**, **"resolve"**,
**"shafts"**, and the tracer's stage for the lamp rays. The scenes measured for RT23: a floor with a torch and a soul
lantern at night, and midday over a lake, at 3840 × 2160 with DLSS at quality.

1. Start with traced shadows on: no GL error, nothing new in the log (the compute pass compiles). Switch traced shadows,
   Light Sources and Volumetric off and on: no error.
2. **Cost, night, torch and soul lantern on a floor**: "lamp shadows" GPU, before (main) and after. Expected after
   about 0.08 to 0.13 ms (was 0.27 to 0.45). "resolve" and "shafts" as before. The tracer's stage: a little less (the
   lamp rays' queries).
3. **Cost, midday over the lake**: "lamp shadows" 0.000 where no lamp's reach is on the screen (was 0.08); if a lamp
   within 48 blocks is in view, small. "resolve" as before or a hair less.
4. **Same picture**: stills from the same place, before and after, at the torch and the lantern, with
   `prop aetheris.lampsEverywhere true` and false: the same. The lamps' shadows as steady and as soft as before.
5. **No squares**: look at the lamps' shadows' edges and the haze for a pattern of 16-pixel squares or lines along them,
   and at the screen's edges (the last row and column).
6. **No ghost, no remnants**: break the torch: its light and shadow go at once; place it again. Turn so that a lamp's
   reach leaves the screen and comes back, and so that the lamps' rectangle shrinks from the whole screen to a corner:
   nothing of the old shadows is left where the rectangle was.
7. **Glass, haze, portals, lava**: a lamp behind stained glass keeps its own colour; the haze round the torch and lantern
   as before (and a torch behind a wall gives none round the wall); a Nether portal, an End portal and a lava pool look
   as before.
8. **The lamp rays' look** (the owner's earlier items): the lantern on a floor has no dark square, the pendant lamp
   lights the floor under it, a bollard's louvres shape its light, a light behind a wall comes through in no grains, the
   street of lights is not lit evenly end to end.
9. Resize the window and change the render scale with rays and lamps on: no error, the pictures made again.
10. Off is off: with ray tracing off or Light Sources off, "lamp shadows" reads 0.000 and the picture is as before.
