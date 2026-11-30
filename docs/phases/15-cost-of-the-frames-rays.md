# What the frame's rays cost

Date: 2026-11-30. Open item RT24, `docs/open-items.md`, on branch `opt-g`. Built and unit-tested; the ray shader compiled
to SPIR-V by the tests (shaderc, as the game compiles it) for each of the three parts it can now be compiled to send, and
the OpenGL passes it touches compiled for OpenGL. **Nothing here has run on a GPU or been seen in the game.** The counts
of queries and reads below are counted from the shaders' decisions and are exact under the assumptions stated with them;
**every millisecond is an estimate until the card says otherwise.**

The measurement this answers (the owner's rule: optimise for the worst case): in the owner's street of lights at night,
native 3840 × 2160, no DLSS, everything on (63 lamps in use, a gold floor, water channels, a stained glass roof),
Vulkan's "frame rays" dispatch took **10.5 ms** of the GPU a frame, of a frame of about 22 ms, the target being 5 ms. Over
a lake at midday with DLSS at quality it took 1.2 ms. Switching features off one at a time over the lake at native (GPU ms
of the whole world pass): the sun's rays and the base 2.3, bounced sunlight 1.4, far terrain in the ray scene 1.0, lamps
0.4, mirrored rays 0.3, bent light nothing.

## What one pixel asks, as the shader stood

Read from `TracedSun.SHADER` (all of it), the passes that read its answers, and the light grid, before anything was
changed. Two things in the brief turned out otherwise than assumed, and they matter for what can be cut:

- **There is no light grid in the tracer.** Each pixel goes through every light the frame has (up to 63), tests distance
  and facing, and sends a ray to every one in reach that its surface faces. The grid (`TerrainRenderer.sortLightsIntoCells`,
  eight lights a 4-block cell) is the lighting pass's alone.
- **A mirrored ray does not ask the lamps again** at what it meets: it lights what it met by the sun (a ray, and far
  terrain) and by the light levels in its vertices. So a mirror pixel's extra cost is one meeting, far terrain, and the sun.

So, per pixel of the frame's dispatch:

| Part | Queries | What each can visit |
|---|---|---|
| The sun or moon (`sunArrives`) | 2, or 4 on a shadow's edge; and far terrain (`farBlocked`) for each that arrives, unless the ray climbs above all far terrain within the game's own ground | 1,024 blocks of the top level, the terrain, entities, block entities and Flywheel's parts (MASK_ALL); far terrain alone (MASK_FAR) to 4,096 |
| Through glass, with light bent | the first ray straight, then every ray traced bent face by face: `firstMet` per face (a pane or a block: 2) and one beyond | the same, as nearest-hit queries |
| Lamps | one for each lamp in reach that the surface faces; **two** for a ray thrown down that gets through (`down`) | from the lamp, at most its reach (15 blocks for a level-15 light), MASK_ALL; back faces culled |
| Mirrored ray (`mirrored`, mirror pixels) | the meeting (nearest hit, 256 blocks, through holes and glass; a second, terrain-only, where it met a creature); far terrain (always asked, 4,096 blocks where the ray met nothing); the sun at what it met (a sun query, and far terrain); through glass with light bent, `firstMet` face by face **from the start again**, and the meeting again beyond | MASK_MIRRORED (everything, entities seen only in mirrors among it) |
| Bounced ray (non-mirror pixels) | the meeting (48 blocks, terrain); the sun at what it met where that faces the sun; through glass as a mirrored ray | MASK_TERRAIN |

With every pixel's work in one shader. And how many of the queries in the street are lamps': a ground pixel there is in
reach of about 8 to 20 lamps (the brief's "many"); at 1.3 queries a lamp that is 10 to 26 lamp queries a pixel, against
5 or so for everything else. That is where the 10.5 ms must mostly be.

## What was changed, in order of expected gain

Two kinds: changes that give **exactly the same answers** in fewer or cheaper queries, on by default; and **settings** that
trade rays for the picture, off by default (the approved picture), for the quality slider (O7).

### 1. A lamp's ray thrown down is one query, not two (`blockedThrownDown`)

A lamp's ray "thrown down" (between a seventh and a half of its length downwards, by a grain that changes every frame:
the lamps' fittings rule) asks two questions: within the lamp's own block, only the terrain's quads without holes stop
it (a shade drawn by a block entity, the lamp's own model, do not); beyond it, everything does. That was two queries,
beyond first and the own block where that one got through (RT23 made it so). A ray that gets through, the lit floor
under every lamp, paid for both, and a query's cost is mostly finding its way down the structure to where the ray
begins.

Now it is one query from the lamp, every face asked about (`gl_RayFlagsNoOpaqueEXT`: the entities', block entities' and
parts' faces are marked opaque, and an opaque face would count without the shader being asked), and each face counted or
not by those same rules, by how far along the ray it is met. The same faces count with the same culling; the fittings
rule (the comment in the lamps' loop beginning "A lamp's own fitting, and the light it throws": the brief called it
`inLampsOwnBlock`, a name the code does not have) is unchanged, word for word.

`FrameRaysModelTest.aLampsRayThrownDownIsAnsweredInOneQueryAsItWasInTwo` plays the old two queries and the new one over
200,000 random rays (each kind of face, near and far, front and back, holes, glass, lava), with Vulkan's rules for a
query, and finds the same answer and the same glass colour every time.

### 2. The top-level structure built for fast tracing

Built every frame with `PREFER_FAST_BUILD`; now `PREFER_FAST_TRACE`, which is what NVIDIA advises for a top level built
every frame and traced by many rays: every one of the tens of millions of queries a frame begins by going down it. The
build was 0.17 ms where the rays are 10.5. **Not verified**: the build will cost more and the rays less, by amounts only the
card can give. `-Daetheris.tlasFastBuild=true` (or `prop aetheris.tlasFastBuild true`, then ray tracing off and on: the
structure's size is asked for with the flag when the tracer is made) builds it as before.

### 3. The frame's rays in two dispatches (`PART`, `inSeveralParts`)

**The question in the brief:** would splitting lamps, mirrors and bounce into dispatches of their own, over only the pixels
that need them, be faster on an RTX card? Reasoned through:

- **Registers decide most of it.** A GPU gives every thread of a shader as many registers as its deepest path needs, and
  how many threads can be in flight on a multiprocessor at once is its register file over that. A ray query keeps its
  thread waiting while the RT core traverses; the waiting is hidden only by other threads in flight. The ray shader's
  deepest path is the mirrored ray's (a meeting, inside it the candidate loop with an atlas read, the way through glass
  face by face carrying colour, normal, place, tint, way and distance, then far terrain, then the sun at what it met).
  Every lamp's and sun's ray, which need far fewer registers, was sent by threads sized for that. Split, each pipeline is
  given what its own paths need.
- **Divergence decides little here.** A warp is 32 pixels side by side; neighbouring pixels are in reach of nearly the
  same lamps, so the lamps' loop keeps most lanes busy together. Mirror and non-mirror pixels in one warp do both paths
  one after the other, but only along a mirror's edges. Splitting by pixel lists (compacting the mirror pixels and
  dispatching indirectly over them) would add a compaction pass and gain only at those edges; with bounced light on,
  every non-mirror pixel needs the second part anyway. Not done.
- **What a split costs**: the bounced rays begin from the starts the sun's and lamps' answers are written over, so the
  mirrored-and-bounced part goes first and the rest waits for it (one barrier: the GPU drains the first dispatch's tail);
  and the starts are read twice where bounced light is on, 16 bytes a pixel more (133 MB at native 4K, about 0.07 ms).

So: two dispatches, each of a pipeline of its own, compiled from the same text with `PART` (as `%DEBUG_MIRROR%` is
substituted): the mirrored and bounced rays first (only when there are any to send), then the sun's and lamps' rays with
the late rays and the sun's maps. The same answers: the same code runs on the same starts. `-Daetheris.raysOnePass=true` or
`prop aetheris.raysOnePass true` (read every frame, no restart) sends them in one dispatch as before. **Expected** to help
the sun's and lamps' rays by the share of occupancy the mirror path was taking; it may gain nothing if the shader was not
short of registers, and then costs the 0.07 ms read and a barrier. The card's A/B is the answer.

(The shader's SPIR-V still holds every function in each part; the driver drops what a constant `PART` makes dead, as any
optimising compiler does. Specialisation constants would do the same with one SPIR-V, but the device's
`computePipeline` takes none, and the text substitution is the engine's way already.)

### 4. Sun rays through glass: the straight ray stops at the glass (`stopAtGlass`)

With light to be bent, a sun ray that meets glass is traced again bent and the bent answer is the one taken. The straight
ray went on to the end of its 1,024 blocks first, through the glass and out into the sky, for nothing. Now the first of a
place's sun rays, asked straight with light to be bent, ends its query at the first glass it meets (`rayQueryTerminateEXT`);
where the bent way cannot be followed (more faces than are followed) the straight answer is asked again in full, as it
was taken before. One long query a pixel becomes a short one under every roof and behind every window of glass, and for
the late rays of the glass and water surfaces. `FrameRaysModelTest.aSunRayThatStopsAtTheFirstGlassGivesTheAnswerItGaveGoingOn`:
the same answer, colour and later-rays-bent decision over 200,000 random rays.

### 5. Mirrored and bounced rays through glass: the first face from the first meeting (`trackGlass`)

A mirrored or bounced ray's first meeting said only whether the ray had met glass at all; every such ray was then traced
again from its start, face by face (`firstMet`). Where the glass lay beyond what it met (a window behind the wall a mirror
shows; the meeting looks at candidates in the structure's order, and passes glass behind its hit before it finds the hit),
that was two queries that found the same thing again. Where the glass lay before it (the gold floor mirroring the glass
roof), the first `firstMet` found the face of glass the meeting had already passed. Now the meeting keeps the nearest face
of glass it passed (its distance, colour, and which way it points out of the glass, worked out as each nearer face is
passed); glass only beyond what was met, and the meeting's answer stands; glass before it, and the way is followed on from
that face. Where the meeting met a creature first and asked the terrain again, the faces are looked for from the start as
before. `FrameRaysModelTest.aMirroredRayTakesItsFirstFaceOfGlassFromItsFirstMeetingAndFindsWhatItFoundBefore`: the same
answer over 200,000 random rays (mirrored and bounced, each kind of face, shapes among them).

### 6. Lights terrain does not stop are sent no ray

An added light whose maker asked that terrain not stop it (`AddedLights.shadowless`) was sent rays like any other, and no
pass reads the answer: the lighting pass, the lamps' steadying and the light in the air all take it as reaching. It is
given to the tracer with no reach now, and the shader's own rule (nothing at or beyond a light's reach) sends it nothing.
How many such lights the owner's street has is not known; `LampReach` already left them out of the lamps' rectangle.

### Settings that trade rays for the picture (off by default)

Both on the video settings screen beside the other ray tracing settings, in the config and the language file, handed to
the renderer as `tracedRefraction` was (`AetherisConfig`, `AetherisVideoScreen`, `en_us.json`, `AetherisClient`,
`TerrainRenderer.setTracedRayShares`, `SunTracer.setRayShares`, `TracedSun`). Their defaults are the approved picture.

**Lamp Rays** (`tracedLampRays`: 1 All, 2 Half in Turn). At 2, each pixel asks about half the lamps in reach, those whose
number added to its column and to the turn is even; the turn changes every frame, so each lamp is asked at every pixel
every other frame, and in every frame by the pixels in the columns beside. The passes that read the answers know the rule
and take each lamp's answer from the pixels that asked about it:

- the lamps' steadying (`trace/lamps.comp`, `steadiedInTurn`): the vote for a lamp the pixel asked about is from it and the
  pixels above and below it (and the frame's edge column where that stands in), for the other half from the six in the
  columns beside, with the same weights 4, 2, 1, so either half from eight of the sixteen; the least and most from those
  alone, so a change still takes at once where they agree; on a sliver of surface one column wide where no neighbour asked,
  the lamp is taken as reaching and the kept value left free;
- the air's answers (`airReachInTurn`): each lamp from the two of the four pixels in its column, by the same majority;
- the lighting pass (`lib/lighting.glsl`, `terrain/resolve.frag`): a lamp's colour through stained glass, for a lamp this
  pixel did not ask about, from the pixel beside, which did (one more read of the tracer's image and the lamps' image).

It rests on the two APIs agreeing which pixel of a shared image is where, as they have since phase 09; even the fault found
there kept a pixel's column even or odd (it moved whole blocks four pixels wide of 16-byte texels, eight of 8-byte ones).
`LampHalvesTest` holds the three rules (the tracer's, the steadying's, the lighting pass's) to one another for every column,
lamp and turn, and the steadying's votes in bits' places and the air's majority to the votes taken lamp by lamp over the
pixels that asked (20,000 random neighbourhoods each, edges included); and that where every pixel round about has the same
answer the halves vote exactly as all did.

*What to look for at 2:* lamps' shadows' edges a little grainier and crawling more in motion (half the answers each frame
before the steadying); a faint pattern of one-pixel vertical stripes in lamps' light (would mean a rule disagreeing);
coloured lamp light through stained glass taking its colour from the pixel beside, so a one-pixel coloured fringe at a
silhouette; the haze's shadows' edges likewise. A lamp switched off or broken goes at once (it leaves the list of lights);
a door opened shows the light within a frame or two where the neighbours agree.

**Bounced Light Rays** (`tracedBounceRays`: 1 Every Pixel, 2 to 4: 1 in N). One pixel in N, chosen afresh each frame (a
hash of its place and the frame), is sent its bounced ray; the others answer 3 in the mirror image's alpha, "not asked",
which `trace/bounce.frag` passes by (and which every other reader of that image takes for no mirrored answer, theirs being
in alpha 1); where no pixel round about was asked, what was kept stands. At 1 nothing is written as 3 and `bounce.frag`
does exactly what it did. *What to look for at 2 to 4:* bounced light settling more slowly (it was already mixed in at 7%
a frame) and shimmering more in motion, by about the square root of N in its frame-to-frame noise.

Not offered: a quarter of the lamps (the spatial support becomes one pixel for some lamps); mirrored rays on rough
surfaces at a share (the mirrored answer is read straight by the lighting pass, not steadied over time; fewer rays would be
holes; it would need a temporal pass of its own).

### What each value costs, in rays a pixel

| Setting | Value | Lamp queries a pixel | Bounced queries a pixel |
|---|---|---|---|
| Lamp Rays | All (default) | one for each lamp in reach the surface faces (N) | |
| | Half in Turn | N / 2 | |
| Bounced Light Rays | Every Pixel (default) | | 1 meeting + up to 2 for the sun at what it met |
| | 1 in 2, 3, 4 | | that over 2, 3, 4 |

## The counts, before and after

Per pixel of the frame's dispatch (the late rays and the sun's maps are dispatches of their own and not counted here),
from `FrameRaysCountTest`, which follows the shader query by query and asserts these numbers. Kinds: sun (towards the sun or
moon), far (far terrain alone), lamp, meet (a mirrored or bounced ray's meeting), glass (`firstMet`, face by face). "Short":
a sun query that now stops at the glass a few blocks off where it went 1,024 blocks. "Halves" is after, with Lamp Rays at
Half in Turn and Bounced Light Rays at 1 in 2.

Assumptions: a shadow's edge is not under the pixel (two sun rays, both arriving: far terrain asked for both, the most it
can be); lamps in the street on posts 3.5 blocks above the floor and bollards 1 block, half and half, light level 15 (reach
15): over the floor within reach, **57%** of a post lamp's rays and **5.5%** of a bollard's count as thrown down, **31%**
taken here, and every lamp in reach taken to get through (the street is open; a stopped ray thrown down was already one
query); a bounced ray meets something facing the sun or moon, and lit, half the time; a mirrored ray meets something lit.

| Pixel | Before | After (defaults) | Halves |
|---|---|---|---|
| Sky | 0 | 0 | 0 |
| Ground in the open at noon (bounced ray) | 6.0 (sun 2.5, far 2.5, meet 1) | 6.0 | 5.0 |
| Ground at night, 1 lamp | 7.3 (lamp 1.3) | 7.0 (lamp 1.0) | 5.5 (lamp 0.5) |
| Ground at night, 8 lamps | 16.5 (lamp 10.5) | 14.0 (lamp 8.0) | 9.0 (lamp 4.0) |
| Ground at night, 20 lamps | 32.3 (lamp 26.3) | 26.0 (lamp 20.0) | 15.0 (lamp 10.0) |
| Gold floor at night, 8 lamps (mirror, no bounced ray) | 18.5 (sun 3, far 4, lamp 10.5, meet 1) | 16.0 | 12.0 |
| Gold floor under the glass roof, 8 lamps (mirrored ray up through the roof) | 24.5 (sun 1, far 3, lamp 10.5, meet 1, glass 9) | 21.0 (1 short sun, glass 8) | 17.0 |
| Still water by day (the bed's rays; the surface's mirrored ray) | 8.0 | 8.0 | 8.0 |
| Floor under stained glass by day (sun bent; bounced ray up through the roof) | 13.0 (sun 1, far 2, meet 1, glass 9) | 12.0 (1 short sun, glass 8) | 10.5 |
| A mirror that sees a wall with a window behind it | 6.0 (meet 2, glass 1) | 4.0 (meet 1) | 4.0 |

Reads and writes a pixel, beside the queries:

- One dispatch (`aetheris.raysOnePass`), as before: the mirror image's start (16 bytes) and the rays image's start (16)
  read, both written (16 + 16), the lamps' colours' image (8) where a lamp's light came through glass; the frame's lights
  read once each (up to 63 × 16 bytes, the same for every pixel of a warp, from the cache).
- Two dispatches (the default now): the same, and the rays image's start read a second time where bounced light is on
  (16 bytes a pixel, 133 MB at native 4K, about 0.07 ms estimated).
- A ray thrown down: one table entry (16 bytes, the lamp's own section's for every pixel near it, from the cache) for each
  face it is asked about, where the own-block query dismissed quads with holes without a read.
- A mirrored or bounced ray through glass: three corners' places (six words) for each nearer face of glass it passes, in
  place of a whole query.
- Half in Turn: in the lighting pass, one more texel of the tracer's image and of the lamps' image a pixel (24 bytes).

What the counts come to, **estimated, not measured**: in the street at native 4K, lamps are by these counts some two
thirds of the queries. Before the merge a ray thrown down and got through was two queries, the second short (within half a
block, mostly the way down the structure): taking it at 0.3 to 0.5 of a lamp query, the lamps' work falls by about a tenth
(0.3 to 0.8 ms of the 10.5). The glass changes are worth about a long query a pixel under the roof and a short one per
mirrored ray through it (0.2 to 0.6 ms, depending on how much of the screen is under glass). The split and the top level's
build are the uncertain ones: 0 to 1.5 ms and 0 to 1 ms, either possibly slightly negative. So by default **perhaps 1 to 3
ms** of the 10.5. **Lamp Rays at Half** takes half the remaining lamp queries (perhaps 2 to 3 ms more); **Bounced Light at
1 in 2** half the bounced (perhaps 0.3 to 0.6 ms at night in the street, more by day). The 5 ms target at native 4K with
everything on is not reached by the defaults on these estimates; it is a question for the slider.

## Considered and not done

- **Only the lamps the lighting pass reads.** The lighting pass looks at the eight lamps its pixel's cell of the grid lists
  (`directBlockLight`); rays to other lamps in reach look wasted. They are not: **the light in the air reads them**. Its
  answer for a lamp along a line of sight is the rays' answer at the line's end for every lamp within reach of that surface
  (`volumetric.frag`, `lampReachesAir`), cell-listed or not, and it gates that lamp's haze along the line (cut it, and the
  haze's shadow shafts would end in square steps at the grid's cell edges). And the steadying takes neighbours' answers for
  the lamps the *centre's* cell lists, a neighbour being up to 0.3 blocks plus 5% of the distance away in depth (the same-
  surface test), in another cell. An exact restriction would have to ask every lamp listed in any cell within that margin,
  and every lamp the haze could read; looking down a street of lamps nearly every lamp in reach passes the haze's test (its
  line runs along the street, within ten blocks of every lamp), so in the worst case it would save next to nothing, for a
  copy of the grid to Vulkan and a margin rule three passes must agree on. With the light in the air off it would save
  (N − 8) of N lamp rays where N > 8, and could be done then; left for the slider's lower positions.
- **A lamp whose light at the pixel is below what can be seen.** Its diffuse light can be tiny near its reach's edge, but
  its highlight on a smooth surface (the gold floor) can be hundreds of times that, and the tracer does not know the
  surface's roughness; and the haze reads those answers too. Not safe without the material.
- **Far terrain in the same query as the terrain** for sun rays: far terrain's back faces must be passed by and the
  terrain's not; a per-instance switch for the terrain would break the lamps' rays, which count on the terrain's back faces
  being culled. Not done.
- **Instance masks to keep a lamp's short ray off the entities.** Entities do stop lamps' light (approved). The entities,
  block entities and Flywheel's parts are each one instance whose box spans everything within 256 blocks, so every ray
  enters each structure's root: splitting them into instances by region (`Shapes`, the entity capture's side, another
  agent's work now) would let the top level pass them by. Recommended to that work.
- **Pixels wholly in fog.** The lighting pass does not light them, but the denoise, the steadying and the haze read their
  neighbours' and lines' answers; fog's end is far beyond any lamp's reach, so it is a thin band of sun rays at the horizon.
  Not worth the risk.
- **Each lamp every other frame at every pixel** (by frame, not column): the steadied share is summed over all lamps, and
  alternate halves of them would make it flicker. **A checkerboard** instead of columns: a lamp would have 5 or 4 askers in
  the 3 × 3, not 3 or 6 with the pixel itself always asking its own half, and a pixel with no asker on its surface would be
  commoner.
- **The top level refitted rather than rebuilt**, and how sections are placed in it: RT25's (branch opt-h), not touched.

## Tests

`./gradlew test`: 756 before (`main` at 0c12fb5, 7 skipped: counted as the first full run on this branch, 769, less the 13
tests it had added by then); 771 on this branch before `main` was merged in, 0 failures (7 skipped); 811 with `main`
merged in at c336c18, 0 failures (9 skipped); **831 with `main` merged in again at 2d612dc, 0 failures (13 skipped**: the
measurements, which run only when asked). Added and changed:

- `FrameRaysModelTest` (new, 4): the down ray, the sun ray stopping at glass and the first face of glass from the meeting,
  each played against what it replaced over 200,000 random rays with Vulkan's rules for a query; a lamp ray that gets
  through costs one query where it cost two.
- `FrameRaysCountTest` (new): the table above, query by query.
- `LampHalvesTest` (new, 4): the three rules agree; the halves' votes and the air's majority against votes over the askers;
  a uniform surface votes as before.
- `RaySharesSettingsTest` (new, 2): defaults, words, screen, renderer.
- `TraceShaderTest` (+2, 2 changed): each part compiles and binds only what the set has, is sent in the order its reads
  want, and the late rays and maps go with the first; the push constants' spare numbers and the "not asked" alpha, read as
  written; the down ray and `meetThroughGlass` in their new forms.
- `SunTracerTest` (+2): a shadowless light is given no reach; the tracer told the shares, the halves turning every frame, and
  the lighting pass told which.

## Risks

- **The down ray's NoOpaque query**: every face it passes is handed to the shader, where opaque ones were committed by the
  hardware. A ray that gets through passes few faces (its own lamp's model, dismissed); a stopped one stops at the first.
  If the driver's NoOpaque traversal is slower in itself, the merge could gain less than counted. Same answers either way.
- **Coplanar glass faces**: where two faces of glass lie in one plane (two different glasses back to back), which is "first"
  may come out otherwise than `firstMet` found it; that was already left to the structure's order before.
- **The split**: if the shader was not short of registers, two dispatches cost a barrier and a read more. A/B with
  `aetheris.raysOnePass`.
- **The top level for fast tracing**: its build costs more; A/B with `aetheris.tlasFastBuild`.
- **The shader's text is now two text blocks**, joined (one was longer than a class file's constant may be): a branch that
  edits the shader must edit the right one. `uUnused` in the frame block is now `uRayShares` (same place).
- **Half in Turn's column rule** relies on the APIs agreeing about pixels in shared images (see above). A disagreement
  would show as vertical stripes in lamps' light at that setting only.
- **The shadowless change** alters, at a pixel lit through stained glass by four or more lamps, the mean colour given the
  lamps beyond the three listed, when a shadowless light also reaches it (it was counted as one more white lamp in that
  mean). Not expected to be seen.

## Not verified, plainly

- Nothing has run on a GPU. No millisecond above is measured. NVIDIA's compiler has not seen the three parts, and how many
  registers each takes is not known.
- That the picture is the same at defaults: by the model tests and reasoning, not by comparing frames.
- The settings' looks at their non-default values have not been seen.

## On the card

The lines to read: the dev remote's `report`, "Vulkan's own GPU work, ms a frame: ... rays N (compaction, structures built,
entities' and parts' structures, top level, frame rays N, sun maps N), late rays N".

1. Start with ray tracing on: nothing new in the log but the pipelines; switch ray tracing off and on, change the render
   scale: no error.
2. **The street of lights at night, native 3840 × 2160, no DLSS, everything on**, one spot: **frame rays** on `main` and on
   this branch (expected lower; the estimate is 1 to 3 ms of 10.5). Then, at the same spot:
   - `prop aetheris.raysOnePass true` and `false`: frame rays with one dispatch and two (keep the faster as the default;
     if one, say so and the default changes);
   - `prop aetheris.tlasFastBuild true`, ray tracing off and on, then `false` and off and on: **top level** and **frame rays**
     each way;
   - Lamp Rays All and Half in Turn; Bounced Light Rays 1, 2, 4: frame rays at each, for the slider's table (O7).
3. **The same picture at defaults**, stills from the same place against `main`: the lantern on a floor (no dark square), the
   pendant lamp's floor, the bollards' louvres, a light behind a wall (no grains), the street not evenly lit; stained glass
   colours per lamp; light bent through glass (the patch's place, its dark edge); the gold floor mirroring the glass roof;
   water's reflections, entities in them; soft sun shadows through leaves; far terrain's shadows and reflections; the
   Nether portal, the End portal, lava.
4. **Half in Turn**, in motion: lamps' shadows' edges (grain, crawl), any vertical one-pixel stripes, coloured lamp light
   through glass (a fringe at silhouettes), the haze round lamps; break a torch (its light goes at once), open a door.
5. **Bounced Light at 1 in 2 and 1 in 4**, by day: the glow beside a sunlit wall, shimmer in motion, how fast it settles
   after a block is placed.
6. Over the lake at midday, DLSS quality: frame rays and top level as before or a little lower.
7. Off is off: ray tracing off, the picture as before and no tracer.
