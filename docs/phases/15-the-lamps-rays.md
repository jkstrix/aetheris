# The lamps' rays, kept where they can be

Date: 2026-11-30. Open item RT27, `docs/open-items.md`, on branch `opt-i`. Built and unit-tested; the ray shader (each
of its three parts) and the new keeping shader compiled to SPIR-V in the tests with shaderc, as the game compiles them.
**Nothing here has run on a GPU or been seen in the game.** The counts of queries and reads are counted (by the model
tests, from the shaders' decisions, in a model of the street stated below) and are exact for that model; **every
millisecond is an estimate until the card says otherwise.**

The measurement this answers (the owner's rule: optimise for the worst case): in the street of lights at night, native
3840 × 2160, no DLSS, everything on, 63 lamps, Vulkan's "frame rays" took **10.5 ms** with the lamps and **2.25 ms** with
Light Sources off: the lamps' rays are 8.2 ms, four fifths of the largest cost in the engine, against a frame of 5 ms in
all. RT24's "Lamp Rays: Half in Turn" took them to 7.2 ms and is visibly grainy. Wanted: the approved picture for a small
part of those rays; the target, frame rays in that street under 4 ms at native with the default settings.

## What a lamp's ray is, and where it costs

Read from `TracedSun.SHADER` (all of it), `trace/lamps.comp`, `lib/lighting.glsl`, `sky/volumetric.frag` and the notes of
phases 14 and 15. One ray from each lamp in reach whose light the surface faces, from a place on the lamp's little ball
(a cube 0.07 wide) chosen afresh every frame, to five hundredths short of the pixel's start. Within the lamp's own block
(the cube of 0.49 round the ray's place on the ball, `clear` along the ray) the fittings rule holds: quads with holes do
not count, and for a ray "thrown down" (its slope steeper than 0.15 + 0.35 × a grain each frame) nothing drawn apart
from the terrain counts either; beyond it everything does. The answers are bits, steadied over the same surface and over
time by `trace/lamps.comp`, read light by light for each lamp's colour through glass by the lighting pass, and read at a
line of sight's end by the haze.

Two things matter for what can be cut. A lamp's ray in the street begins inside its fitting: a pendant lamp's shade or a
bollard's louvres, drawn by a block entity, and the lamp's post; so every ray first finds its way down the block
entities' structure (one instance spanning everything within 256 blocks) to the lamp's own head. And most of the street
is open: once past the fitting, most rays cross air to the floor or a wall. Neither the fitting nor the air changes from
frame to frame.

## The approaches weighed

### 1. A kept picture of each lamp's light, made by rays

**As proposed, for the whole of a lamp's reach: not built.** Worked through for this engine:

- *Resolution and memory.* For the shadow of a sixteenth of a block (a texel of a block's texture, an iron bar's half) at
  the far end of a lamp's reach, 15 blocks, to be caught at all, a cube face needs texels of at most a sixteenth of a block
  there: about 512 a face at its middle (0.059 blocks at 15), 1,000 to catch it reliably. At 512 a face, two depths (one
  for each rule of the lamp's own block) of 16 bits, that is 6.3 MB a lamp and 400 MB for 63; at 1,000 a face, 1.5 GB.
- *A depth picture cannot tell the surface it lights from something in front of it.* A floor seen from a lamp 3.5 up at
  10 blocks is struck at 20 degrees: across three texels its distance from the lamp changes by a quarter of a block. Either
  that is allowed as bias (and every contact shadow nearer than a quarter of a block goes: a carpet's edge, a slab's lip, a
  pressure plate) or such pixels are "not known" and sent a ray anyway, which on a slanting floor is nearly all of them.
- *Soft edges.* Today's shadows are soft by the ball and steadied; a bollard's louvres at a quarter of a block from its
  light throw stripes whose edges are as wide as the stripes. A picture from the lamp's middle gives hard edges; making it
  from places on the ball gives a share per direction, which is a different thing from a depth.
- *Things that move* would need a ray against their masks anyway, and *the lamp's own head* is a block entity: in no
  picture that leaves block entities out.

**But where the fitting is, it is the right tool, and that is what was built** (below): within a sphere just large enough
to hold the lamp's own block, nothing is a surface being lit (pixels that near are sent their whole ray), every occluder is
angularly large (a sixteenth of a block at 0.95 blocks is 3.8 degrees), and the lamps' own rules apply only there.
Stored as a share of the ball stopped, not a depth, it gives soft edges by the same rays that give them now.

### 2. Fewer pixels: lamps traced at a quarter of the pixels

**Not built.** The grain RT24 saw at Half in Turn comes mostly from the steadying's clamp: what was kept is held between
the least and most the same-surface neighbours' answers allow, and with fewer answers the range closes more often on a
soft edge. For a pixel of a penumbra lit half the time, the range stays open with probability 1 − 0.5ⁿ − 0.5ⁿ: 0.996 with
the nine neighbours today, 0.875 with the four of Half in Turn, about 0.75 for a lamp traced at one pixel of four in a 3 ×
3. A wider window to make up the samples blurs every lamp's shadows two pixels. Thin shadows (a fence post's or iron
bars' a pixel or two wide) at a fixed pattern of one pixel in four alias as the camera moves; at a pattern that turns each
frame, they flicker under the clamp. And each lamp's colour through glass would be one pixel's for four. A lower slider
position at most.

### 3. Fewer lamps a pixel: a bound on a lamp's part of the light

**Counted, not built.** In the model street (below), with the lighting pass's own weights (left³ / (1 + 0.08 d²), by how
the surface faces), **8.9 of a pixel's 13.1 lamps each give it less than 2%** of the lamps' light it would have if nothing
stood in the way; and of the **2.30 queries a pixel left once the lamps are kept, 1.64 are those faint lamps'**. So a bound
on top of keeping would take the street's lamp queries from 18% of what they were to about 5%.

Why not by default: a faint lamp is the whole of the light wherever the strong ones are stopped. Taken as "reaches" when
it is in fact stopped too (under a bench, in a doorway, behind a wall), its light leaks in: up to the faint lamps' sum,
about a tenth of the unshadowed lamp light in the street's floor, into what should be dark; taken as "stopped", lit places
darken by as much; drawn from neighbours, it takes its answer from another surface. The haze reads the same answers. And a
highlight on the gold floor is many times a faint lamp's diffuse light, so the pass that stores the starts would have to
say which pixels are rough (a bit of the start's w: three are spare). **Recommended as a position of the quality slider
(O7)**, with that design; its leak is visible only in deep shadow within a lamp's reach.

### 4. Anything else found by counting

- **The haze** reads each lamp's bit at the end of a line of sight. Kept, those bits cost what the rest cost; nothing
  about the haze had to change, and it reads exactly what it read.
- **Proving a ray clear by a grid of blocks** (built, below). The world is blocks: a ray beyond the fitting that passes
  through no block in which anything at all lies cannot be stopped, and need not be asked. Kept as a bit a block, made from
  the very quads the structures are built from, it is conservative by construction: no sampling, no bias, no receiver
  problem (the walk follows the pixel's own ray, which ends in the air in front of the surface).
- **Only the lamps the lighting pass lists** (eight a cell): RT24 weighed it and the haze defeats it (it reads every lamp
  in reach); not done.

## What was built (`gfx/vk/LampKeeping.java`, the ray shader's lamps' loop)

A lamp's ray is split where it leaves a sphere of **0.95 blocks** round the lamp's middle (the smallest that always holds
the lamp's own block from anywhere on the ball: √3 × (0.49 + 0.035) = 0.909).

### Within the sphere: the lamp's picture

For each lamp kept, a picture of six faces of **128 × 128 texels**, one looking each way along the world's axes. Each
texel holds, of 65,534, the share of the ball from which a ray that way is stopped before it leaves the sphere, by the
lamps' rules exactly as the lamps' loop asks them (`blocked` with quads with holes counting from `clear`, and
`blockedThrownDown`), each ray counted by the chance the lamps' loop gives it of counting as thrown down (its slope
against 0.15 to 0.5). Made by the tracer's own rays (`MODE_NEAR`), from **48 places on the ball** a texel (Hammersley's
points, shifted by a grain of the texel's own), so the lantern's holes, the shade a block entity draws, the louvres and
the post's top are as the rays find them. A pixel draws its answer from the share with a grain of its own each frame.

Three things were found by playing the picture against whole rays (`LampFittingsModelTest`), and the design follows them:

- **A pixel's rays from the ball meet at the pixel.** Parallel rays drew a fitting's soft edge on a near pixel too wide,
  by 1 / (1 − s / d) for a thing s from the lamp and a pixel d off: 27% for the lamp's arm at 1.2 blocks on a floor 5.6
  off. The spread at the fitting goes with 1 / d, so each texel holds **two shares**: from rays side by side (a pixel far
  off) and from rays meeting 1.0 out (the nearest pixel the picture answers), blended by 1.0 / d. One 32-bit word a texel.
- **The rule goes with the ray's place on the ball, and so do horizontal slats.** Kept apart (a share for each rule and
  the pixel choosing the rule by its own grain), a bollard's light drifted a percent from the rays'. So the rule is folded
  into the share; the pixel draws no rule for this part (beyond the sphere both rules count everything anyway). Ways that
  are surely thrown down, or surely not, trace one rule, not two.
- **A texel's share is from so many places and a little off the truth**; read at the same texels always, that is a still
  pattern in a fitting's soft light. Each pixel reads the picture up to a texel off, by a grain of its own each frame, so the
  texels' errors are gathered away by the steadying as the rays' grain is, for a fitting's edge softer by about a texel
  (0.9 degrees at most, against the narrowest soft edge within the sphere, 4.2 degrees). Reading two texels off was tried:
  worse (the softening shows).

A texel any of whose rays met glass holds "not known": pixels that way send their whole ray, so each lamp's own colour
through stained glass is as it was. A pixel within the sphere sends its whole ray.

**When a picture is believed.** Only once all six faces are made (a picture is made **two faces a frame**, so three frames
a lamp; until then the lamp's rays are sent whole). Not while a section whose quads may reach into the lamp's sphere has
been built, stored again or let go of since the picture was begun (the CPU knows at once, and begins it again). Not while
the shapes within the sphere (the entities', block entities', Flywheel's parts' and the moving structures' quads) are not
those it was begun with: a sum of their quads' hashes, their corners measured from the lamp to a 64th of a block (from the
lamp, which does not move: measured from the window's corner, as first written, every lamp's hashes changed whenever the
camera went into another section; a model's corners at sixteenths are whole numbers of 64ths from a lamp at a block's
middle, as far from rounding otherwise as can be), made on the GPU every frame and compared with
the picture's on the GPU in the same frame, so a creature walking by a lamp has that lamp's rays sent whole from that very
frame. The GPU also tells the CPU (three frames late) to make it again, and a picture found out of date soon after it was
made waits twice as long each time before it is made again (a creature standing by a lamp, its quads moving every frame).
A lamp is known by where it is, to a sixteenth of a block, and its reach: a lamp is given a picture only once seen at the
same place two frames running, so **a light that moves (a Veil light carried about) is never kept** and its rays are sent
as before. 64 pictures are kept; the least lately used goes to a new lamp.

### Beyond the sphere: proven clear, or asked

Two grids of a bit a block over a window of **13 sections each way** round the camera's (the window's places by each
axis's section number modulo 13, so it never moves its memory): the terrain's, and the shapes' (made afresh every frame
from the entities', block entities', Flywheel's parts' and moving structures' quads, those that stop lamps' light). The
keeping shader marks every block a quad's corners' box touches, its box taken 3 × 10⁻⁴ narrower than its corners (more than
the terrain's packing moves a face: a face meant to end on a block's side does not spill into the next), and a face lying
flat across an axis in the block behind it alone (a floor's top marks the floor's block, not the air over it, where rays to
the floor end). The ray's stretch from where it leaves the sphere to its end is walked block by block (Amanatides and
Woo); where a float cannot be trusted to say which side of a block's side the stretch is on (within 2 × 10⁻⁴: where it
begins or ends, or leaves a block near two or three of its sides at once), the blocks it might be in instead are asked
too. If every block is empty in both grids, the ray reaches, with no query. Any other is asked from the sphere on
(`queryFrom`), everything counting as it does there.

**When the terrain's bits are believed.** A section's bits are cleared, and its quads and its neighbours' marked again,
when it is built, stored again, let go of, or comes into the window (32 sections a frame, nearest first). Until then it
and every section beside it are "not known" (a quad reaches two blocks out of its section) and rays through them are
sent; so are rays through the window's edge. A frame short of room for every shape's quads believes neither grid nor
picture.

### "Lamp Rays: All", and the switch to compare

The picture is the approved one (below), so **the kept method is how "All" works**; "Half in Turn" is as it was (it
chooses which lamps a pixel asks; those it asks are answered the kept way). No setting was added: nothing here trades
the picture for rays. **`prop aetheris.lampRaysEveryPixel true`** (read every frame, no restart) sends every lamp's ray
whole, as before this branch, and skips all the keeping work: stills and timings of both in one session. `false` puts it
back at once: what changed meanwhile was still told (sections built or let go of mark their bits and the pictures near them
out of date; the shapes are compared on the GPU), so the pictures and bits that still stand are believed straight away and
the rest are made again.

## Is it the same picture

- **Beyond the sphere, exactly the rays' answers** wherever there is anything to meet; a stretch called clear meets
  nothing. `LampKeepingModelTest`: over six random scenes (ground with caves, plants, posts, slabs, model elements reaching
  a quarter of a block out of their blocks, creatures' turned boxes; the terrain's corners packed as the mesher packs them),
  48,398 lamps' rays formed as the tracer forms them (the start a camera's first hit, lifted as `trace/depth.comp` lifts it)
  and 80,000 stretches from anywhere to anywhere: **none the grid calls clear meets a quad.** (The one case the rule could
  miss: a stretch ending within 0.002 of the plane of a face lying flat across an axis, on the side it faces, having crossed
  it. A lamp's ray never ends there: it ends five hundredths short of a surface its start was lifted a hundredth off. The
  test of arbitrary stretches allows exactly that case and found none.)
- **Within the sphere, the same in distribution, by the model.** `LampFittingsModelTest` plays each floor place's share
  of frames lit, whole rays against the picture and the rest of the ray, over a pendant lamp (a block entity's shade open
  below, its arm and post), a bollard (louvres a block entity draws under a cap) and a lantern (its model with holes), 4,000
  frames a place: pendant lamp, 379 places, mean difference **0.3%**, largest 3.7%; bollard, 372 places, mean **0.9%**,
  largest 4.5%; lantern exact. A place always lit by whole rays (or never) is so with the picture, but within three texels
  of where the picture's share changes, by at most one place on the ball's share (1/48). At 16,000 frames the bollard's mean
  was 0.7% against a noise floor of about 0.5% (the share worked out exactly at each place, with no picture, gave 0.5%), so
  the picture's own part is about 0.2% on average and 2.6% at its worst place, in the louvres' stripes.
- **What differs, in principle.** Today a ray's place on the ball decides both what the fitting does to it and what lies
  beyond; kept, the two are drawn apart. Where a fitting's soft edge and a far thing's soft edge overlap on the same pixel,
  the mean differs by their covariance, small and confined to that overlap. A fitting's edge is softer by about a texel.
  Each lamp's colour through glass near the lamp is unchanged (those directions are sent whole); through glass beyond the
  sphere the ray is asked, as before.

## The counts

### The street, modelled (`LampRaysCountTest`)

As the owner's was described: a floor of full blocks ten wide and 120 long between house walls six high with stained glass
windows every six blocks; a lamp on a post every eight blocks down each side (a pendant shade a block entity draws, open
below; the terrain's arm and post), a bollard between (louvres and cap a block entity draws, on a body of the terrain's):
60 lamps, reach 15; a bench every sixteen blocks, a sign on the walls every four, a player standing in the street, a
stained glass roof over twenty blocks. Every floor and wall place a third of a block apart; for each lamp in reach that the
surface faces (the tracer's test), 24 draws of the ray's place on the ball and its grain. Queries a pixel, as RT24 left
them (one a lamp) and kept:

| Pixels | Lamps a pixel | Queries, before → kept | Stopped by the fitting | Proven clear beyond | Asked | Blocks walked | Bytes read | Lamps under 2% |
|---|---|---|---|---|---|---|---|---|
| The floor (1,690) | 13.5 | 13.5 → **2.53 (19%)** | 25.6% | 55.7% | 18.7% | 103 | 1,775 | 8.9 |
| The walls (1,760) | 12.7 | 12.7 → **2.09 (17%)** | 72.2% | 11.2% | 16.6% | 33 | 906 | 8.9 |
| 7 to 9 lamps (72) | 9.0 | 9.0 → 1.79 (20%) | 60.4% | 19.7% | 19.9% | 31 | 733 | 5.7 |
| 10 to 14 lamps (3,226) | 13.1 | 13.1 → 2.41 (18%) | 49.6% | 32.0% | 18.4% | 66 | 1,309 | 9.0 |
| 15 to 22 lamps (152) | 15.2 | 15.2 → 0.25 (2%) | 27.7% | 70.6% | 1.7% | 124 | 2,098 | 9.1 |
| **Every pixel (3,450)** | **13.1** | **13.1 → 2.30 (18%)** | 48.6% | 33.8% | 17.6% | 67 | 1,332 | 8.9 |

(Bytes read beside the queries, a pixel: for each lamp its slot entry, 16; for each kept, the two hashes and the picture's
four texels, 24; for each block walked its section's state and the two grids' words, 12. Neighbouring pixels read the
same words, so nearly all of it is from the caches: the grids are 1.1 MB each, the pictures 25 MB.) The walls are lit
mostly by rays a shade stops (a pendant lamp lights a disc under it); the floor mostly by rays crossing open air. What is
still asked: rays past benches, posts, other lamps' heads, the player, signs on the walls, the glass of the windows.

### FrameRaysCountTest's cases

A "kept" row beside RT24's, the lamps' queries taken down to 0.19 of what they were (the floor's share above, which the
street's test asserts lies between 0.16 and 0.22):

| Pixel | After RT24 | Kept |
|---|---|---|
| Ground at night, 1 lamp | 7.0 (lamp 1.0) | **6.2** (lamp 0.19) |
| Ground at night, 8 lamps | 14.0 (lamp 8.0) | **7.5** (lamp 1.5) |
| Ground at night, 20 lamps | 26.0 (lamp 20.0) | **9.8** (lamp 3.8) |
| Gold floor at night, 8 lamps | 16.0 | **9.5** |
| Gold floor under the glass roof, 8 lamps | 21.0 | **14.5** |
| Floor under stained glass, by day | 12.0 | 12.0 (no lamps) |

### Memory, and the work a frame

- Pictures: 64 × 6 × 128² × 4 bytes = **25.2 MB**. The two grids: 2 × 2,197 sections × 512 bytes = **2.25 MB**. What each
  frame is told: 3 × 10.9 KB; the keeping shader's jobs: 3 × 458 KB (host-visible); hashes and the GPU's word back, under a
  kilobyte. About **29 MB** in all, made when the tracer is made and let go of with it. Nothing on the OpenGL side.
- Every frame the lamps are kept: the shapes' grid cleared (1.1 MB) and every shape's and moving structure's quad marked and
  hashed (one group of 64 threads a run of 2,048 quads), a comparison of 64 hashes, and the sections that changed marked
  again (none, standing still in a built world). Pictures: two faces a frame while any are to be made, each 128² texels × 48
  places × 2 shares × about 1.2 rules ≈ **1.9 million short rays** (under a block); none once all are made and nothing near
  a lamp changes. Every pixel: its lamps' loop as before, with for each lamp kept a picture read (four words) and, past the
  fitting, a walk of a few blocks. On the CPU (estimated, not measured): a few hundredths of a millisecond a frame, for
  2,197 places of the window looked over twice, the lamps' slots, and the jobs written.
- All of it is recorded after the top level is built and before the frame's rays, within the stretch the report gives as
  **frame rays**: what the keeping costs is counted there.

## What it should come to (estimates, not measured)

The 8.2 ms of the lamps' rays went to about 13 queries a lit pixel (the model street's count; RT24 estimated 10 to 26).
Kept, 2.3 queries are left, and they are cheaper than an average one: each begins beyond the fitting, where today's
began inside a block entity's head and found its way down to it. The rays no longer sent are of two kinds: those a fitting
stopped (today short), and those that crossed open air (today the longest). Taking a ray a fitting stops at half an average
query, one through open air at 1.2, and a ray still asked at 0.9 of one, the lamps' work falls from about 10.8 units to 2.1
units of queries, plus the walk (about 67 blocks a pixel, a few dozen instructions and three cached reads a block) and the
picture reads: **perhaps 1.6 to 2.5 ms in place of 8.2**, and **the frame rays in the street at native about 4 to 5 ms in
place of 10.5**, under 4 if the owner's street is as open as the model. Three things could make it worse: the shader's
extra code may take registers from the sun's rays in the same pipeline (the first part); the walk's reads may not stay in
the caches as counted; and the owner's lamps' fittings and clutter are not the model's. While pictures are being made (a
second or two after arriving, and as things change near lamps) a frame costs perhaps 0.3 to 0.6 ms more.

## Tests

`./gradlew test`: 831 before this work (RT24's count with main merged); **846** on this branch before `main` was merged
in, 0 failures (13 skipped); **870 with `main` merged in at d0b3ad3, 0 failures (14 skipped**: the measurements, which run
only when asked). Added and changed:

- `LampKeepingModelTest` (new, 12): a picture's faces and texels round-trip; the sphere's end, and that it holds the lamp's
  own block from anywhere on the ball; **no stretch the grid calls clear meets a quad** (the lamps' rays as the tracer forms
  them, and arbitrary stretches with the one stated exception), and an open floor is proven clear but not past a post; the
  window's places are one a section, and a section is known only once it and those beside it are made, its edge never; the
  shaders take a section's place as the Java side does and never take a number below nothing modulo 13; a lamp is kept
  from its second frame at one place and a moving one never; a picture is made a face at a time and begun again if it goes
  out of date meanwhile; a picture is not believed once a section its quads may reach changes, and is made again; one found
  out of date soon after it was made waits longer each time, and the GPU's word is taken once; the slot least lately used
  goes to a new lamp.
- `LampFittingsModelTest` (new): the share of frames lit, whole rays against the picture, over three fittings (above).
- `LampRaysCountTest` (new): the street's counts (above), asserted to be a small part of what they were, and the floor's
  share tied to FrameRaysCountTest's.
- `FrameRaysCountTest`: a "kept" row for each case.
- `TraceShaderTest` (+1, 1 changed): the keeping shader compiles and binds only what the tracer's set has; what both shaders
  are told each frame is laid out as LampKeeping writes it, the jobs and push constants too; the picture's mode is a bit
  of its own; a texel is written and read as packed; the lamps' loop asks what is kept first and sends the ray whole as
  before otherwise; a query begins where it is told. (The test's struct lookup now takes the copy of a struct laid out in
  memory where a shader has two.)

## Risks

- **The grids must hold every quad the lamps' rays can meet.** They are made from the sections' structures' own quads
  (solid, with holes, stained glass) and from the very corners the shapes' and moving structures' structures are built
  from, by the same transforms. A section left out of the top level at the instance limit is still marked (more rays sent,
  never fewer); far terrain is in no lamp's mask. A geometry the tracer someday builds a structure from without telling
  `LampKeeping` would be passed through: whoever adds one must mark it.
- **A quad reaching more than two blocks out of its section** would mark blocks of a section whose bits were cleared
  without it. mesh.TerrainVertex's packing holds every corner within -2 to 18 blocks of its section, so none can.
- **The flat-face rule's one gap** (a stretch ending within 0.002 of a flat face's plane, on its facing side, having
  crossed it), argued above never to arise for a lamp's ray. If it did: a pixel lit that should be in shadow, at most a
  few pixels at a face's edge.
- **Pixel and lamp correlation**: within the sphere the answer is drawn apart from the ray's place on the ball (see "What
  differs"). And the picture is read by the way from the lamp's middle to the pixel: for a pixel close to the sphere the
  ball's rays to it diverge a little more than the picture's do across a texel.
- **The shapes' hashes and floats.** A model turned to an odd angle (a sign at 22.5 degrees) has corners that are not whole
  64ths from the lamp; when its capture is anchored afresh (the block entities' and entities' anchors are on a grid of 64
  blocks) a corner's last float place may round the other way, and the lamp's picture is made again for nothing: three
  frames of its rays sent whole. Correct, and rare.
- **Making pictures** costs while lamps are new or things change near them. A lamp whose block entity is animated (its
  head turning) would be made again and again with doubling waits, its rays sent whole meanwhile: correct, and no cheaper
  than today.
- **The two dispatches' registers**: the kept path's walk and picture read are in the first part's shader, with the sun's
  rays. If the driver gives that pipeline more registers, the sun's rays may run a little slower.
- `vkCmdFillBuffer`, buffer device addresses with atomics, and a pipeline layout shared by two pipelines with different
  push sizes are new together here (each is used elsewhere in the engine apart).

## Not verified, plainly

- Nothing has run on a GPU. Not the keeping shader, not a picture, not a walk. NVIDIA's compiler has not seen them.
- No millisecond above is measured; the table of counts is the model street's, not the owner's.
- That the picture is the same: by the model tests and reasoning, not by comparing frames.
- That the pictures are made right on the card (the faces' order and orientation agree with how they are read: by the
  Java tests of the same arithmetic, and the text of both).

## On the card

The lines to read: the dev remote's `report`, "Vulkan's own GPU work, ms a frame: ... frame rays N"; the terrain stages
"lamp shadows", "resolve", "shafts"; and the tracer's stats line, which now ends "lamps kept: N pictures, F faces of them
made and S sections' bits made a frame".

1. Start with ray tracing on: nothing new in the log but the keeping pipeline; switch ray tracing off and on, Light Sources
   off and on, change the render scale: no error. Off is off: with ray tracing or Light Sources off the picture is as before
   and nothing of this runs.
2. **The street of lights at night, native 3840 × 2160, no DLSS, everything on**, one spot, standing still for a few
   seconds (the pictures made): **frame rays** with `prop aetheris.lampRaysEveryPixel false` (kept) and `true` (every ray
   whole, as before). Expected about 4 to 5 ms kept against 10.5. The stats line: about 60 pictures, faces made 0.00 a
   frame once standing, sections 0.0. Then the same at DLSS quality, and over the lake at midday (no lamps: as before).
3. **The same picture**, stills from the same place with the switch `true` and `false`: the lantern on a floor (no dark
   square), the pendant lamp's disc and its soft edge, the bollards' pools and their louvres' stripes, a light behind a
   wall (no grains), the street not evenly lit, each lamp's colour through stained glass, the haze in lamp light and its
   shafts. Look for a still pattern in the fittings' soft light (the texels': there should be none), and for straight
   lines along block edges in the lamps' light (the grid: there should be none).
4. **Things changing**: break a torch (its light goes at once); place a block beside a lamp (its shadow at once, the
   lamp's rays whole for three frames while its picture is made again); walk past and under lamps (your shadow from them,
   no lag); a creature by a lamp; a Create contraption turning near a lamp; a Veil light carried about. Watch "faces made"
   in the stats while doing so.
5. **Arriving**: teleport into the street: for a second or two the lamps' rays are sent whole (frame rays as before),
   then fall as the pictures are made; no flash or change in the picture as each lamp switches over.
6. **Half in Turn** with the lamps kept: frame rays at both settings, for the slider (O7).
