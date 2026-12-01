# Culling the lights

Date: 2026-11-30. Open item RT28, `docs/open-items.md`, on branch `opt-j`. Built and unit-tested; the ray shader (each of
its parts), the keeping shader and `trace/depth.comp` compile in the tests as the game compiles them. **Nothing here has
run on a GPU or been seen in the game.** The counts below are counted (by model tests, from the shaders' own decisions,
in the model street of `LampRaysCountTest` seen from cameras in it) and are exact for those models; **every millisecond
is an estimate until the card says otherwise.**

The owner's question: "Are we culling the lights properly? Not recalculating them if they are far away etc." What the
card said that morning, in the street of 63 lamps at night, native 3840 × 2160, everything on: Vulkan's frame rays 7.7
ms with RT27's keeping (13.8 without it, 2.25 with Light Sources off), so the lamps still cost about 5.5 ms against a
frame of 5 ms in all; and the tracer's line read "63 pictures, 1.25 faces of them made and 3.9 sections' bits made a
frame", then 0.74 and 0.64 faces, minutes after arriving with the camera still. It should have been none. Over a lake by
day: "64 pictures, 0.16 faces made a frame", lamps lighting nothing on the screen kept and made again.

## 1. What was making the pictures again

Read from the code, since the game cannot be run here. Two things invalidated pictures in a still scene, and both are
put right; a third, real motion near a lamp, now shows in the report by name.

**Sections built again with the same blocks (the certain one).** The line said 3.9 sections' bits were made a frame
standing still: sections were being stored again, several a frame. A section is stored again whenever the game marks
it dirty (`ViewAreaMixin`: blocks *or light* changed); a light update marks the section and its 26 neighbours, a lamp
lit or put out, a block entity's data packet that has the block updated, a Create machine's state, all do. Every store
told `LampKeeping.sectionChanged` (once as the old mesh was let go of, once as the new one was stored, once more as its
structure was built), and RT27 then made the picture of every lamp within reach of that section again, whatever the
section held, with that lamp's rays sent whole for the three frames it took. Now a section built again near a lamp has
**the terrain's hash near that lamp worked out again on the GPU** (`JOB_TERRAIN`: from the vertices' own words and the
section's key, not from floats; the words a lamp's ray asks of a quad, where it is and, for a quad with holes, where in
the atlas and what it is made of and its flags, and its kind; *not* its light levels, tint or occlusion), in the same
frame, before the rays; and the picture is made again only if that changed. A section stored but not yet built (the
rays' world does not yet hold it) leaves the lamps near it unread until it is, as the whole rays would have missed it
too.

**Shapes hashed in the box round the sphere.** The shapes near a lamp (entities, block entities, Flywheel's parts,
moving structures) were hashed if their quads came into the box of 1.05 blocks round the lamp: out to 1.82 blocks in a
corner, where nothing can touch the picture (its rays never leave the sphere of 0.95). A rotor turning, a banner
swaying, a bell, the arm of a lamp's block entity animated there changed the hash every frame, and with RT27's doubling
waits that is exactly the falling 1.25, 0.74, 0.64 faces a frame seen. Now only quads coming within the sphere and a
margin (`HASH_REACH`, 1.02) count, measured from the lamp's place as its picture knows it (a sixteenth of a block), so the
floats of a lamp's place as it came through the frame cannot change a hash either.

**Real motion within a lamp's sphere** (a creature standing at a lamp, a part turning inside a lamp's head) still makes
its picture not believed, rightly, at once, and made again at doubling waits. If the card still shows pictures made while
standing still, the report now says which lamp and why (below).

Also: a picture whose lamp was given a slot but not yet begun was counted as "out of date by the shapes" when the GPU's
first word came back; it is no longer counted as anything (nothing to be out of date).

`LampStillStreetModelTest` plays a still street of 63 lamps through `Slots` itself and a Java copy of the keeping
shader's arithmetic (nearPoint, terrainHash, quadHash, the comparison): four sections near lamps built again every frame
with new light levels, the block entities' quads taken again every frame in another order, a rotor turning 1.03 blocks
from a lamp. **RT27's rule: 2.00 faces made a frame and 62.8 lights a frame not read; now 0.00 and 0.0**, over 1,200
frames. It also shows that RT27's box held the rotor and the sphere does not; that a block placed against a lamp has its
picture not believed in that very frame and made again (once); that a creature swaying by a lamp has its picture
distrusted nearly every frame it moves and made again at longer waits, and believed again once it has gone; and that a
section waiting to be built leaves its lamp unread and is believed once built if it holds the same.

### What the report says now

The tracer's line still begins "lamps kept: N pictures, F faces of them made and S sections' bits made a frame", and goes
on: "of L lights a frame: B believed, M being made, W waiting for a section built near them, D not believed by the shapes
near them and E by the terrain, U with no picture (moving or new), G all for want of room; V with a surface on the screen
in reach; pictures begun: n new, s shapes changed, t terrain changed, x a section built (the switch); terrain near
pictures looked at again R a frame, found changed C times; most begun again: the lamp at X Y Z, k times (shapes a,
terrain b, a section built c)". Standing still in the street, expected: F 0.00, B about L, D and E 0.0, most begun again
"none".

## 2. A list of lamps by place in the tracer

Every pixel walked all 63 lamps to find the dozen in reach. Built: **each group of 8 × 8 pixels works out together which
lamps can reach any of its ray starts** (`lampsOfGroup` in `TracedSun`): the box round the group's starts (shared memory,
one atomic min and max each way a pixel), each lamp's reach against that box, one lamp a thread, a bit each. A pixel then
walks those alone, in the order of their numbers, asking each the same question as before, so **the answers are the same,
bit for bit**: a lamp left off the list fails the pixel's own test at every pixel of the group. The haze and the steadying
read exactly what they read (the light grid of the lighting pass is not used: RT24's reasons stand). Which pixels make a
group matters only to how short the lists are, never to an answer (`trace/depth.comp`: the two APIs' layouts).

The block walk of RT27 was the other thing done per lamp per pixel: about 80 blocks a pixel in the street, each block
working out its section's place in the window (three divisions), reading whether that section is known, and reading the
two grids' words. **The walk now keeps the last section and the last word** (blockEmpty), the same answers. And the walk
now says **how far** the stretch is clear (`clearUntil`), so a ray not proven clear is queried from a hundredth of a block
before the first block that could not be said to be empty, not from the sphere's edge: nothing can be met in the blocks
before it.

Counted (`LampCullingCountTest`, the model street seen from four cameras at native resolution, every tenth group each way):

| View | Lamps walked a pixel | Lamps on no group's list | Lamps asked | Kept queries | Blocks walked | Sections come into / words read (were 3 reads a block) | A query's stretch, blocks |
|---|---|---|---|---|---|---|---|
| Down the street | 60 → **13.7** | 2 of 60 | 13.3 | 1.86 | 79 | 12.4 / 32 (was 238) | 8.0 → **3.4** |
| Across at a wall | 60 → **13.5** | 38 of 60 | 13.4 | 2.67 | 67 | 11.6 / 28 (was 201) | 8.1 → **3.5** |
| At the floor near by | 60 → **14.2** | 43 of 60 | 14.2 | 0.76 | 114 | 18.1 / 46 (was 342) | 11.0 → **5.2** |
| Up the street from its end | 60 → **10.8** | 0 of 60 | 10.2 | 1.68 | 56 | 8.3 / 23 (was 167) | 7.7 → **3.3** |

`LampKeepingModelTest` plays 15,429 lamps' rays not proven clear in random scenes: 12,223 are asked from further on,
the stretch from 7.9 to 4.4 blocks on average, and the query from there meets exactly what the whole stretch meets,
every time. `LampCullingCountTest` also checks, over random cameras and 63 random lamps of random reach, that every lamp
within reach of any pixel of a group is on the group's list.

## 3. Lamps tested against the view

Who can read a lamp's answer, read from the code: the tracer at pixels on the screen within its reach and facing it;
the lighting pass and the steadying at pixels on the screen (the eight lamps each cell lists, and neighbours'); the haze,
at the end of a line of sight, only for a lamp in whose reach that surface lies and which it faces (otherwise it asks
whether the lamp is in sight, from the depth). Mirrored and bounced rays do not ask lamps (a mirrored ray lights what it
meets by its light levels); the late rays for water and glass ask only the sun; the hand and the entities relit are on
the screen. So: **a lamp whose reach holds no surface on the screen is read by nothing**, and one whose reach lies wholly
outside the view volume is not even met by a line of sight.

Built, three ways:

- **Occluded or out of view, for the rays: the groups' lists** (above). A lamp whose reach holds no ray start is on no
  group's list and walked by no pixel: wholly behind terrain (its reach behind the depth the starts were drawn from) or out
  of view alike, exactly, in the same frame, so nothing pops as you turn. In the model, 2 to 43 of 60 lamps by the view.
- **Pictures only for lamps lighting what is seen, most of the screen first.** The rays count, for each lamp, the groups
  of pixels whose box its reach meets (in the card's own memory, copied out after the rays); the CPU reads it three frames
  late and begins a picture only for a lamp seen within the last 120 frames, those lighting most of the screen first, then
  the nearest. Over the lake with the street out of sight, no picture is made. A lamp coming into view is read with whole
  rays until its picture is made (correct at once; a few frames' cost).
- **The 63 places, where there are more lights than places.** `terrain.LampsInView`: with a tracer and more lights within
  range than places, those whose reach can meet the view are given places first, nearest first, then the rest. The view is
  the screen widened by 20 degrees each way and the spheres 2.5 blocks wider (the camera goes up to two blocks before the
  lights are chosen again); they are chosen again as soon as the view has turned, or widened (sprinting), by 10 degrees.
  At 200 degrees a second and 60 frames a second a frame turns 3.3 degrees: a lamp is chosen before its sphere comes onto
  the screen, one across the screen's edge is in the view. With 63 lights or fewer (the street), or no tracer, the lights
  are chosen exactly as before. `LampsInViewTest`: over 200 random views and 12,000 lights, no light left out is met by
  any line of sight on the screen (a grid of 97 × 55 to its edges and corners); over 20 runs of 240 frames turning at
  200 degrees a second, walking and sprinting, no light left out comes into sight before the lights are chosen again.

## 4. Nothing fell with distance

What a lamp costs a pixel was already the same near or far, and its pixels are what fall with distance. What did not fall:
every pixel walking every lamp (dealt with by the groups' lists), and a far lamp's picture costing as much as a near one's:
6 × 128² texels × 48 places × 2 shares × about 1.2 rules = **11.3 million short rays**. Counted, down the street: the least
lit lamp lights 400 pixels, so its picture is as many queries as its whole rays for **28,000 frames**; the middle lamp,
102,400 pixels, 111 frames. So pictures are now made in order of how much of the screen each lamp lights, and not at all
for a lamp lighting nothing to be seen. **Smaller pictures for far lamps: not built.** Since the pictures are no longer
made again standing still, a picture's cost is paid once, on arriving or as a lamp comes into view; a far lamp's fitting
seen 45 blocks off is still a few pixels a texel at 128 (a texel of 0.7 degrees is 0.06 blocks at 5 blocks from the lamp,
four pixels at 45 blocks from the camera), and at 32 a face a bollard's stripes would soften visibly. A lamp that is far
from the camera does not light a far-off floor: its pool is as near to it as any lamp's.

## 5. Faint lamps: an exact rule, and a setting

**Read by no one.** Counted for each lamp a pixel asks: whether the lighting pass or the steadying could read it (listed in
the cell of the pixel or of any of its eight neighbours) and whether the haze does (sky/volumetric.frag skips a lamp whose
falloff at the line of sight's nearest point is under 0.003, and reads the bit only at a surface within reach facing the
lamp). Down the street: the haze reads 11.9 of 13.3; listed near the pixel for no pass, 5.4; **read by no one 1.30 lamps,
0.19 queries a pixel** (0.38 across at a wall, 0.41 at the floor, 0.18 up the street). The haze's own threshold is what
keeps the faint lamps read. Building it would need the light grid in Vulkan and the neighbours' cells, which the tracer
cannot rely on knowing (the pixels' layout, depth.comp), and a copy of the haze's threshold that must stay in step with it.

**Below what an 8-bit picture can show.** From `lib/lighting.glsl`: a lamp's light enters as `full × direct × 1.7` (its
`strength × towards × own`), its highlight as `full × directGleam`; the picture is `toScreen(c) = (1 - exp(-c × E))^(1/2.2)`
and graded. That curve's slope is unbounded at black, so no bound holds without knowing the light that is there whatever
the lamps do: where every other lamp is stopped, the game's undirected light `fromBlocks × 0.14 × hue` and the sky's fill.
With the game's block light at 15 (so `fromBlocks` about `full`), a lamp giving under a thousandth of the pixel's lamps'
light changes it by under half a step at most brightnesses (a hundredth of that floor: 0.17 of a step at a floor of 0.01 ×
E, 0.45 at 0.1, 0.65 at 1); but behind a wall within a lamp's reach the game's level can be far lower and the floor with it,
and a highlight on a smooth surface (the gold floor) can be hundreds of times a lamp's diffuse light. So an exact rule
needs, for each pixel, its game light level, albedo and smoothness, which the pass that stores the starts could pass but
does not today. Counted, even taking that rule as exact: lamps under a thousandth and not read by the haze, **0.17 to
0.41 queries a pixel**. Not built: it is the same tenth or fifth of what is left as the rule above, and the setting does
more where the owner wants it to.

**The setting (for O7): Faint Lamp Rays** (`tracedFaintLamps`: 1 All, the default and the approved look; 2 Not for Faint
Lamps). A lamp giving a rough surface less than a fiftieth of the light its lamps would give it if nothing stood in the way
(weighed as the lighting pass weighs it) is not asked where the walk could not prove its way clear, and is taken as
stopped there: its light lost only where something lies near its way without standing in it, never leaking into a shadow;
and the haze loses that lamp's glow along such a line. Only on rough surfaces: `trace/depth.comp` now puts a bit in the
start's w for a surface at least three quarters rough and reflecting a tenth or less straight on (no specular map, as
most blocks); polished and metal surfaces ask every lamp. Counted: the faint lamps hold **1.31 of 1.86 queries a pixel**
down the street (1.84 of 2.67 at a wall, 0.67 of 0.76 at the floor, 1.07 of 1.68 up the street), on rough surfaces; on
the street's gold floor, none. The share can be tried at other values on the card: `prop aetheris.faintLampShare 0.001`
(over the setting; 0 for every lamp). Another mod's light is weighed as a block's, which falls off faster: it may be
taken as fainter than it is.

## What it should come to (estimates)

RT27 worked its kept path out at 1.6 to 2.5 ms of the lamps' 5.5 measured; the rest was pictures being made and their
lamps' rays sent whole while made, which the first part should take to nothing if the sections built again were the cause
(the 3.9 sections a frame on the card say they were there). Then, exactly the same answers for less: the groups' lists
take about 47 lamps' tests off every pixel (a few hundred instructions; perhaps 0.1 to 0.2 ms); the walk reads about 44
numbers a pixel where it read 240 and works out a section's place 12 times not 80 (perhaps 0.3 to 0.6 ms); the queries
left start 4.6 blocks further on, nearer what they meet (perhaps 0.2 to 0.5 ms, if a query's cost falls with its stretch
as much as with its start's depth in the structure, which only the card can say). **Frame rays in the street at native:
perhaps 3.4 to 4.2 ms at the defaults**, under the 4.5 asked, if the remade pictures were the cause; with Faint Lamp Rays
at Not for Faint Lamps perhaps 0.5 to 0.8 ms less. If the card still shows pictures made standing still with "not believed
by the shapes", something near those lamps truly moves (the report names the lamp), and those lamps cost what they did.

## Settings and switches

- **Faint Lamp Rays** (`tracedFaintLamps`, video settings beside Lamp Rays, config, lang, `AetherisClient`,
  `TerrainRenderer.setTracedFaintLamps`, `SunTracer.setFaintLamps`): 1 All (default), 2 Not for Faint Lamps. Expected
  cost at 2: about 0.7 of a pixel's 1.9 lamp queries fewer down the street on rough surfaces (the gold floor none).

Each read every frame by the dev remote's `prop` (true restores what was before), unless said:

| Switch | `true` does |
|---|---|
| `aetheris.lampRaysEveryPixel` | every lamp's ray sent whole, as before RT27 (and none of this runs) |
| `aetheris.lampsRemakeOnSectionChange` | a section built again near a lamp has its picture made again whatever it holds (RT27) |
| `aetheris.lampShapesByBox` | the shapes near a lamp hashed in the box round its sphere (RT27) |
| `aetheris.lampPicturesNearestFirst` | every lamp given a picture, nearest first, lit on the screen or not (RT27) |
| `aetheris.lampsWalkAll` | every pixel walks every lamp of the frame (no groups' lists) |
| `aetheris.lampWalkUnkept` | the walk works out its section and reads its words again at every block (RT27) |
| `aetheris.lampQueryFromSphere` | a ray not proven clear is asked from its sphere's edge (RT27) |
| `aetheris.lampsByDistance` | the 63 places to the nearest lights always (read when the lights are next chosen: move two blocks) |
| `aetheris.faintLampShare 0.02` | (a number) the faint lamps' share, over the setting; 0 every lamp |

## Risks

- **The terrain's hash must be the same for the same blocks.** It is of the vertices' words 0 to 2 and the flags; the
  mesher is deterministic for the same block states, and light, tint and occlusion are left out. If something in those
  words changes on a rebuild with nothing changed (a random texture rotation not seeded by place, say), lamps near it are
  made again: "terrain changed" in the report.
- **Barriers in the ray shader.** `lampsOfGroup` has every thread of a group wait for the others, three times, before any
  leaves; the returns before it are on the dispatch's mode and part, the same for every thread. New in the ray shader.
- **The groups' box is the floats' box**, the reach taken a hundredth wider; a pixel's own test is of its own length.
- **What the CPU is told comes three frames late**: a lamp coming into view has its picture begun three or more frames
  after; a terrain change is not believed on the GPU at once and made again three frames on.
- **The lights chosen by the view (more than 63 only):** a light coming into the widened view may take a cell of the light
  grid's eight places from one whose light is seen, as lights coming near do when you walk: a change in that cell's
  lighting as you turn. Not in the street (63 lights).
- **The rough bit** follows the G-buffer's material layer (x roughness, y reflectance); a resource pack whose specular maps
  are not LabPBR's would be read as LabPBR.
- **Faint Lamp Rays at 2**: another mod's light weighed as a block's; a faint lamp's glow in the haze lost near things.
- The stale words of the comparison are written, not added atomically (memory the CPU reads may be over the bus); two
  lights with one picture are at one place and write the same.

## Not verified, plainly

- Nothing has run on a GPU: not the groups' lists, the terrain's hash, the counts copied out, the walk kept, the queries
  begun further on, the rough bit. NVIDIA's compiler has not seen them.
- That sections built again were what made the pictures again on the owner's street: read from the code and the card's
  3.9 sections a frame; the report will say.
- No millisecond above is measured; the counts are the model street's.

## Tests

`./gradlew test`: 870 before this branch (RT27 merged, 14 skipped: the measurements, run only when asked); **881 with
`main` merged in at 4db9cc8, 0 failures (14 skipped)**. Added and changed:

- `LampStillStreetModelTest` (new, 5): the still street played through the keeping, no picture made again; a block placed
  and a creature by a lamp distrusted that frame and made again; a section waiting to be built; the terrain hash takes what
  a lamp's ray asks and not its light; the keeping shader hashes and compares as the Java side has it.
- `LampCullingCountTest` (new, 2): the counts above; every lamp a pixel asks is on its group's list over random cameras.
- `LampsInViewTest` (new, 3): no light left out by the view is met by a line of sight; turning at 200 degrees a second the
  lights are chosen again before one left out can be seen; only with a tracer and more lights than places.
- `LampKeepingModelTest` (+1, 3 changed): a stretch meets nothing before where the walk says; the slots' rules as they now
  are (a section built again looked at again, made again only if the terrain changed; RT27's rule by the switch).
- `TraceShaderTest` (changed): the frame's region with its new word; the comparison's word; the query from where the walk
  says; the faint rule and its weight as the lighting pass's; depth.comp's rough bit round trip and its material binding;
  the counts copied out after the rays.
- `LampHalvesTest`, `RaySharesSettingsTest` (changed): the lamps' loop over the group's list; the new setting.

## On the card

The lines to read: the dev remote's `report`, "Vulkan's own GPU work, ms a frame: ... frame rays N", and the tracer's stats
line ending "lamps kept: ..." and now "of L lights a frame: ...".

1. Ray tracing on; switch it off and on, Light Sources off and on, the render scale: no error. With ray tracing or Light
   Sources off the picture is as before and none of this runs.
2. **The street of lights at night, native 3840 × 2160, no DLSS, everything on**, standing still after a few seconds:
   the stats line should say faces made 0.00, nearly every light believed, "not believed by the shapes" and "by the
   terrain" 0.0, most begun again "none". If not, the lamp it names and why is the next thing to look at. Frame rays:
   expected 3.4 to 4.2 ms.
3. In one session, frame rays with each switch in turn (`prop <name> true`, then `false`): `lampsRemakeOnSectionChange`
   (should cost what the morning's 7.7 did, if that was the cause), `lampShapesByBox`, `lampPicturesNearestFirst`,
   `lampsWalkAll`, `lampWalkUnkept`, `lampQueryFromSphere`, `lampRaysEveryPixel`.
4. **The same picture**: stills with each switch true and false agree (they give the same answers, but for the pictures
   that are made); the lantern on a floor, the pendant lamp's disc, the bollards' stripes, each lamp's colour through
   stained glass, the haze in lamp light.
5. **Things changing**: break a torch (its light gone at once); place a block against a lamp (its shadow at once; the
   stats line "terrain changed" counts one); walk past and under lamps; a creature by a lamp; a Create contraption turning
   near a lamp (its lamp "not believed by the shapes" while it turns, and named); a Veil light carried about.
6. **Turning**: turn quickly through the street at 200 degrees a second: no lamp's light pops or fades in at the screen's
   edge. In a place with more than 63 lamps within 48 blocks, turn about: the lamps on the screen all lit;
   `prop aetheris.lampsByDistance true` and move two blocks to compare.
7. **Over the lake by day with the street out of sight**: "with a surface on the screen in reach" near 0, faces made 0.00.
8. **Faint Lamp Rays** at Not for Faint Lamps: frame rays, and stills against All: shadows in the street's corners, behind
   benches, the walls' light; the gold floor unchanged. Then `prop aetheris.faintLampShare 0.001` and `0.05`, for the
   slider's table (O7).

# Second round: the lamps' volumes

Date: 2026-11-30, the same day, after the first round ran on the card. **Built and unit-tested; nothing of this round has
run on a GPU.** The counts are counted in the model street; the milliseconds are estimates.

## What the card said of the first round

In the street at night, native 3840 × 2160, one session, frame rays in GPU ms: the first round's default 7.62 to 7.79;
RT27's behaviour by its five switches 8.23; every lamp at every pixel 10.07; Light Sources off 2.45; `faintLampShare 1.0`
(no query at all for a ray not proven clear on a rough surface) 7.34. Stills agree with every-pixel rays (mean difference
1.1 to 1.5 of 255), and nothing pops turning at 200 degrees a second. The stats line, standing still: 60.5 of 63 lights
believed, 2.2 not believed by the shapes, all of them one or two lamps beside something that truly moves ("most begun
again: the lamp at -128.56 230.50 519.19, 25 times (shapes 25)"), terrain 0.0, and 62.3 lights with a surface on the
screen in reach. So the remaking was cured, and the view had nothing to take away in this street.

What that says: the lamps cost 5.3 ms, and with nearly every remaining query taken away they still cost 4.9. The queries
left are some 0.45 ms. The rest is the work that took the rays' place, at every pixel for every listed lamp: the place on
the ball and its grains, the picture's texels, and the walk through the grid of blocks (79 blocks a pixel down the street).

## What was built: a volume for each lamp

For every light whose picture may be read, a cube of 33 blocks each way round the block the light is known in, **two
bits a block**, made **every frame** on the GPU (the volumes shader, `LampKeeping.VOLUME_SOURCE`). It runs after the
grids, the comparison and the pictures, and before the rays, as four groups of 256 a light. The four values:

- 3: nothing at all stands between any place in the block and the lamp, its fitting included.
- 2: the fitting stops every ray toward the block.
- 1: nothing stands in the way beyond the lamp's sphere.
- 0: it cannot say any of those.

A pixel's lamp reads one number (two bits of it). At 3 the lamp reaches, with no ray and no picture. At 2 it is stopped.
At 1 only the fitting's picture is read: no place on the ball is chosen, no ray formed, no walk. At 0 it goes as the
first round went. **The answers are the same**, and where the picture is read it is read with the same grains.

**The low bit answers every stretch from the block at once.** A stretch goes from its end (a place in the block at least
0.001 from its sides) toward the point on the little ball its ray was sent from, and stops at the sphere. At a share t of
the way, every such stretch lies in one box:

- its middle is t of the way from the block's middle to the lamp's known place;
- its half width is t of the way from the block's (0.499) to the ball's (`VOLUME_BALL`: the ball, the rounding of the
  known place, and a margin), each axis apart;
- between two boxes half a block apart, every stretch lies within the box round both.

Every block such a box comes within TIE of must be empty. The one exception is a block the box meets only within the
sphere (narrowed by `VOLUME_SLACK`), where no stretch goes. The walk visits only blocks within TIE of its stretch, so from
a block called clear any walk would prove its stretch clear. Where a pixel's end lies within `END_MARGIN` of its block's
side the volume is not read: that covers the walk's ties at the end, and the end being worked out from the lamp's middle,
at most 0.003 off.

**First worked out as proposed, then dropped.** The proposed rule: "a block is clear if it is empty and every block a
stretch from it can pass into next is clear", filled outward from the lamp. It is sound, but a stretch from a block may
pass through any block of the box between that block and the lamp. So the rule asks for the whole box to be empty, and
in the model street, with a lamp's post and arm beside it, it called **no** block clear (0.0%). The next try used the
sweep but did not clip it at the sphere: the blocks round a lamp that is not at a block's middle (the bollards) caught
every sweep. Clipping at the sphere took the share of walk-provable rays the volume catches from 31% to 63%.

**The high bits answer for the fitting.** As a picture is made, each texel marks its bin of 8 × 8 in two marks:

- the first if it stops anything, or is glass;
- the second if it does not stop every ray (both shares whole).

For a block, the volume works out every texel a pixel in it may read. That is the block's corners as seen from the lamp,
with the block taken 0.12 wider (for the pixel's place off its end, and the lamp's middle off its known place), a texel
more each way for the grain, and the next for the blending; all must fall on one face. If every such texel lies in bins
unmarked in the first mark, the block is open (3, together with the low bit). If every one lies in bins unmarked in the
second mark, it is shut (2). Both are set only where the picture is believed this frame, and only for blocks at least
`FULL_FROM` from the lamp, so that a pixel in them always has a stretch beyond the sphere.

**Made every frame, not kept.** The coordinator's proposal kept a lamp's volume and remade it when a section near it
changed. Made every frame instead, the volume follows everything in the frame it happens: the shapes (creatures, block
entities, Flywheel's parts and moving structures, all in the grid of shapes made afresh each frame), a block placed or
broken, a section not yet known, the picture's trust. Nothing can go out of date, and no lamp needs a flag for shapes.

The cost is estimated, not measured. A lamp has some 17,000 blocks within its reach, each swept in up to 32 boxes of a few
blocks' bits from shared memory, and the cube is read once from the grids. For 63 lamps that is a few hundred million
simple steps a frame, spread over 252 groups: perhaps 0.05 to 0.15 ms. Should the card find it costs more, keeping volumes
between frames is the next step. The comparison's hashes already say when the terrain near a lamp changes; the shapes
within a lamp's reach would need a hash of their own.

## The counts (`LampCullingCountTest`, the model street from four cameras; `LampVolumeModelTest`)

| View | Lamps a pixel | Volume alone: reaches / shut | Picture alone (stopped by it) | As the first round | Blocks walked a pixel | Numbers read a lamp beside the queries |
|---|---|---|---|---|---|---|
| Down the street | 13.3 | 0.8% / 7.1% | 48.3% (27.6%) | 43.8% | 79.2 → **26.3** | 15.8 → **9.6** |
| Across at a wall | 13.4 | 0.4% / 9.1% | 29.3% (33.2%) | 61.2% | 67.0 → **35.7** | 15.0 → **10.2** |
| At the floor near by | 14.2 | 0.4% / 0.0% | 77.4% (22.1%) | 22.2% | 113.9 → **24.1** | 17.7 → **9.6** |
| Up the street | 10.2 | 0.9% / 7.3% | 45.3% (28.6%) | 46.5% | 55.8 → **21.2** | 15.2 → **9.7** |

What "numbers read a lamp" counts:

- **First round:** the lamp's entry, the comparison's word and the picture's four texels, then the walk's sections'
  states and the two grids' words.
- **Now:** the lamp's entry and place and its volume's number. Only where the volume does not answer alone, the
  comparison's word and the four texels; and only where it still walks, the walk's numbers.

Queries are as they were (1.84, 2.67, 0.76 and 1.67 a pixel): the volume takes away walks and the forming of rays, not
queries.

The count finds the picture's bins from four ways a bin and four places on the ball. That is a little more open than the
picture's own (64 texels of 48 places each), so the "reaches" share on the card may be lower. Where the volume misses a
ray the walk proves clear (37% of such rays), the cause is the block's width: a floor pixel near a bollard or post whose
own ray passes by, while a ray from the far side of its block would not.

What `LampVolumeModelTest` found:

- **The walk:** over random scenes, 238,294 rays from blocks called clear, every one proven clear by the walk. The lamp's
  true middle was up to a 32nd off its known place, the place on the ball anywhere, and the pixel anywhere in the block
  outside its margin.
- **The picture:** over random pictures, 24 million texels read by pixels in blocks called open, none of them stopping
  anything.
- **Blocks placed:** a pillar placed beside a lamp changes the volume behind it and nothing elsewhere; a block out of
  reach changes nothing at all.

## Everything else in the loop

- The place on the ball (three grains), the ray's way and length, and where it leaves the sphere are now worked out only
  for a lamp the volume does not answer. The grain that says whether a ray counts as thrown down is drawn only for a ray
  sent whole.
- **Lists by group carrying the lamps' data packed: not done.** Every pixel of a group reads a lamp's light and entry at
  one address (broadcast, from the cache). The volume's number is the only read that differs, and neighbouring pixels
  mostly read the same one.
- **A whole group answered at once: not done.** Where the volume answers every pixel of a group, it would save each
  pixel's reach and facing test and one cached read a lamp, against a barrier and a vote for every group and lamp.
- **Skipping the fitting's picture where its texels are open: done**, as the volume's high bit, with "shut" besides. In the
  street the fittings are shades and louvres, open only below the shade: open covers 0.4% to 0.9% of the pairs, shut 7%
  to 9%.

## What it should come to (estimates, plainly)

The first round's lamps were 5.3 ms of the card's 7.75. The card's own split puts the queries at about 0.45 ms. The rest is
the walks and the forming of rays and the picture reads, about half each by the shader's own instruction counts, with the
loop's divergence on top. From there:

- the walks fall to a third (26 blocks a pixel from 79);
- the forming of rays goes for the half of the pairs the volume answers;
- a few per cent of the pairs need nothing at all.

**That is perhaps 3.0 to 3.8 ms for the lamps, and frame rays of about 5.5 to 6.3 ms** in the street at native: better,
and still **short of the 4.5 ms asked**.

The count of reads does not promise more, because a pixel still reads its picture for 75% of its lamps (four texels each)
and still walks for 44% of them. In this street half the lamps' rays are shaped by their shades and louvres, and no volume
can answer those for a pixel without its grain.

Two things would go further, and both would be counted first:

- the volume at half a block: a block's width is what loses the 37% of walk-provable rays it misses;
- the picture's share kept per block, where its texels agree.

## Switches (this round)

| Switch | `true` does |
|---|---|
| `aetheris.lampVolumesOff` | no volumes: every lamp's rays as the first round had them |
| `aetheris.lampVolumesNoFittingBit` | the volumes' low bit alone: the picture always read |
| `aetheris.lampsAsFirstRound` | this round taken away whole (no volumes) |

The tracer's report line goes on: "volumes for V lights a frame; of N lamps' questions at the pixels a frame, answered by
the volume alone a%, the fitting's picture b%, the picture and the volume c%, a walk d%, a query e%, the whole ray f%".
The rays count these a group at a time, in the card's own memory, and copy them out after the rays. "The volume alone"
counts both reaching and shut; "the fitting's picture" is a picture that stopped the ray, by either way it was read.

## Risks (this round)

- **The volume is only sound if the sweep's boxes hold every stretch**, and if the walk visits only blocks within TIE of
  its stretch (each of its ties is a block across a side the stretch is within TIE of). This was played against the walk
  over random scenes, not against the card's own floats beyond what the margins allow.
- **Made every frame**, its cost is the card's to say (estimated above). Should it be dear, `lampVolumesOff` compares.
- The volume is read only where the comparison believes the picture; a picture not believed sends its rays whole, as
  before.
- A light whose reach is more than 15 blocks has its far blocks outside the cube: those walk as before.
- The counting adds six shared additions a pixel and six global ones a group.

## Tests (this round)

`./gradlew test`: 886, 0 failures (14 skipped), before main was merged; **897, 0 failures (14 skipped), with `main` merged in at 7ac16d2**.

- **Added:** `LampVolumeModelTest` (4 tests: the walk, the picture, a block placed, the shader as the Java side has it),
  and the volumes' counts in `LampCullingCountTest`.
- **Changed:** `TraceShaderTest` (the frame's region with the volumes' word; the volumes shader compiles and binds what the
  set has; the lamps' loop asks the volume first; the picture alone, read with keptAnswer's grains), and
  `LampStillStreetModelTest` (the words' places).

## On the card (this round)

1. The street at native, standing still: frame rays, and the stats line's shares (volume alone, picture and volume, walk,
   query). Then, in one session, `prop aetheris.lampsAsFirstRound` true and false, and `lampVolumesNoFittingBit`.
2. Making the volumes is counted inside frame rays. To see what making them costs where they answer nothing, compare frame
   rays with and without `lampVolumesOff` standing over the lake by day (no lamp lighting anything).
3. Stills should match every-pixel rays, since the volume gives the rays' answers. Look at the lamps' pools near posts and
   bollards, the shadows behind benches, a block placed beside a lamp (its shadow at once), and a creature walking by.

# Third round: the first round back whole, the facts counted, the volumes kept

Date: 2026-12-01. **Built and unit-tested; nothing of this round has run on a GPU.** Every millisecond below is an
estimate, reasoned from the card's numbers as given.

## What the card said of the second round

In the street at night, native 3840 × 2160, frame rays in GPU ms:

| Run | Second round | First round, on `main` |
|---|---|---|
| Default | 12.52 / 12.68 (volumes on) | 7.6 to 7.8 |
| `lampsAsFirstRound true` | 11.37 | (the same code) |
| `lampVolumesNoFittingBit true` | 12.77 | |
| `lampRaysEveryPixel true` | 12.00 | 10.1 |
| Light Sources off | 2.95 | 2.45 |
| The lake by day, DLSS quality | 2.34, against 1.23 with `lampVolumesOff` | |

The report line: volumes for 62.5 lights a frame; of 142,772,653 lamps' questions, the volume alone 13.1%, the fitting's
picture 20.8%, the picture and the volume 0.0%, a walk 1.0%, a query 63.2%, the whole ray 1.9%.

## 1. Why `lampsAsFirstRound` was not the first round

The switch took the volumes out at run time. It did not take them out of the shader. Every line the second round added
to the frame's rays was compiled into the one pipeline, whether it ran or not:

- the volume's read and the picture-alone path in the lamps' loop;
- the counting: five words a thread (`counted[5]`) held through the whole loop, the way each lamp was answered kept as it
  went, the shared counts, a barrier at the end of every group, and the last thread's global additions.

Two of the card's numbers place the cost there:

- **Light Sources off rose by 0.5 ms (2.45 to 2.95).** With no lamps no lamp line runs. A pipeline is given registers for
  its heaviest path, so fewer groups fit on the card at once, every pixel's sun and sky rays included. And every group
  still ran the counting's barrier and additions at its end.
- **`lampsAsFirstRound` cost 3.7 ms more than the first round (11.37 against 7.7).** This is the same effect in the lamps'
  loop, whose ray queries wait on memory most of all and suffer most when fewer groups are running.

**Put right: the volumes and the counting are now shader variants** (`TracedSun.shaderSource(part, variant)`, with
`#if LAMP_VOLUMES` and `#if LAMP_COUNTING`). Without them, nothing of either is in the text. Each variant's pipeline is
made the first time it is wanted. The late rays always use the plain one.

**The volumes are off by default** (on with `aetheris.lampVolumes true`). On the card they cost more than they saved:
12.52 with them against 11.37 without, in the same compiled shader. The 1.1 ms of making them every frame was most of
that.

**Proof that the default is the first round, in its code:** the round-one ray shader (b08e80c) was compared token by
token with this round's variant 0, after the preprocessor. What differs:

- constants declared and not used;
- a lamp entry's unused word, now named `volume`;
- `bool empty = …; return empty;` in place of `return …;`;
- `& TRUST_PICTURE` on the comparison's word (one AND);
- the grain for "thrown down" now drawn only for a ray sent whole (less work, the same answers);
- the group's pixel work moved into `framePixel` (inlined);
- the fitting's bins marked while a picture is made. That runs in the picture-making mode, not in the frame's rays.

Outside the shader, the frame's other work is the same but for two small fills (256 bytes and 5 KB), a copy of 5 KB, and
a word of shared memory a thread in the keeping shader, set to nothing and read once.

**Expected on the card:** default 7.6 to 7.8 again, and Light Sources off 2.45 again. This reasons from the first round's
own numbers, since the code is the first round's. `lampsAsFirstRound` is now the same as the default and is kept as a
name.

## 2. Why 63% queries and 1% walks: counted now, not guessed

**`aetheris.lampWhy true`** compiles the counting variant. The report line then gives the lamps' questions (as above)
and goes on:

- **why each lamp asked by a query could not be answered more cheaply**, as a share of those queried. The walk stopped at:
  - a block of the terrain's grid within 1.5 blocks of the lamp's middle, between, or within 1.5 of the pixel's end;
  - the same three for the shapes' grid;
  - a section not known;
  - or it ran out of steps.
- **where a volume was asked** (with `lampVolumes`): none held for the lamp, the end outside the cube or by a block's side,
  or its block not clear;
- **the shapes' grid a frame:** how many quads marked it, how many blocks they marked, and the largest box one quad marked.
  A degenerate or huge shape would flood the grid, and this shows it.

Without the switch none of it is in the shader and the line says the questions were not counted. **Do not time anything
with `lampWhy` on.** It is the second round's counting cost, about what `lampsAsFirstRound` measured there.

What the reading says before the counts:

- **"The picture and the volume 0.0%" is the telling number.** It means the volume's low bit, "nothing in the way beyond
  the sphere", was set almost nowhere. The walk proved 1%. So nearly every stretch from a lit block to its lamp met a block
  that is not empty, or a section not known.
- **The model street, with full-block floors and walls, has the walk proving about 30% of the pairs clear.** The real
  street must differ in what is at the pixels' own blocks or round the lamps: slabs, paths, carpet, plants, snow, trims,
  the lamps' posts and heads. Only the counts can say which.
- **The coordinator's guess, the lamps' own static heads in the shapes' grid.** The walk and the volume read the two grids
  together (`terrain | shapes`). Putting static heads into the terrain's grid would change **no** walk or volume answer.
  If heads stop the walks, the counts will show "shapes at the lamp". The cure is then finer than a block near the lamp,
  not a different grid. Where static heads did matter, the pictures' trust, the first round's card showed it cured: 2.2
  of 63 lights distrusted, all beside things that truly move.
- **Queries are not the big cost.** On the card, the first round with `faintLampShare 1.0`, which drops nearly every query,
  was 7.34 against 7.62. Every remaining query together is some 0.3 to 0.45 ms. So most of the lamps' 5.3 ms is the work
  done for every pixel and lamp: the place on the ball, the picture's texels, and a walk that in this street almost never
  proves anything. **`aetheris.lampNoWalk true`** (a variant of its own) leaves the walk out: every ray the picture did
  not stop is asked from the sphere's edge, with the same answers. Against the default, it says what the walk is worth
  here. Its milliseconds are not estimated: the walk's blocks fall away and the queries lengthen (3.4 blocks to about 8 in
  the model), and only the card can weigh the two.

**What follows from each count:**

| Count | Fix |
|---|---|
| "At the pixel" leads (the pixel's own block holds its surface: slabs, paths, plants) | A finer answer for the end block, such as each block's filled box or its filled height |
| "At the lamp" leads (posts, arms, heads past the sphere) | A sphere sized to the fitting, or the fitting's blocks given a finer answer |
| "Section not known" leads | A fault in the window's bookkeeping: a bug to find, not a design |
| A huge largest quad | A shape to keep out of the grid |
| `lampNoWalk` is not slower | The walk goes; it is the cheapest win |

None of these is built yet. Each waits on its count.

## 3. The volumes kept, not made every frame

A volume is now held for a picture's slot (one region of 33³ two-bit blocks a slot). It is made again only when something
it was made from has changed:

- **a section in its reach**, built again or come in (`sectionChanged`), or the window moved (every volume, since sections
  at its edge were not known);
- **its lamp's picture made again** (the fitting's bins);
- **the shapes in its cube.** The keeping shader adds a hash of every shape quad inside each light's cube (`REACH_NOW`),
  one sum a light a group. The volume keeps the hash it was made with (`REACH_MADE`). The comparison gives the volume's
  trust bit (`TRUST_VOLUME`) only while the two agree. So a volume whose shapes have changed is never read, in the very
  frame they changed, whatever the CPU has heard yet. The GPU tells the CPU three frames late (`STALE_REACH`). The CPU
  then makes it again, waiting longer each time while it keeps changing (doubling to 256 frames): a creature walking about
  a lamp does not cost a volume every frame.

At most `VOLUMES_A_FRAME` (4) are made in a frame. A volume is made only for lamps whose picture may be read, lit on the
screen lately, and with no section in reach waiting to be built, those lighting most of the screen first. The report
says "volumes H held, M made a frame (35,937 blocks swept each)".

**The work, estimated from the card:** 62.5 volumes a frame cost about 1.1 ms (the lake), so about 18 µs each. Four in a
frame is about 0.07 ms, and in a still scene, once all are made, nothing. Over the lake no lamp is lit on the screen, so
none is made.

**Volumes on (`aetheris.lampVolumes true`), estimated from the card.** In the second round the volumes' reads and makes
together cost 1.15 ms over the same compiled shader (12.52 against 11.37), and the makes were about 1.1 of it. So the
reads saved about what they cost. The 3.7 ms of compiled-in code was the volume code and the counting together, and the
card's numbers do not split them. So `lampVolumes true` should land between about 7.7 (if the counting was all of it) and
11.4 (if the volume code was). There is **no reason from these numbers to expect the volumes to beat the default.** They
stay off until the counts show a street where they answer.

## Switches (this round)

| Switch | `true` does |
|---|---|
| `aetheris.lampVolumes` | the volumes made (kept) and read: their own shader variant |
| `aetheris.lampWhy` | the counts of how each lamp was answered and why: their own variant, **costs, for counting only** |
| `aetheris.lampNoWalk` | no walk: rays the picture did not stop are asked from the sphere (a variant; to weigh the walk) |
| `aetheris.lampVolumesOff`, `aetheris.lampsAsFirstRound` | no volumes even with `lampVolumes` (the default now) |
| `aetheris.lampVolumesNoFittingBit` | with volumes, their low bit alone |

The first round's switches are unchanged.

## Risks (this round)

- A kept volume is read only under the GPU's own trust bit, so it is never read against shapes or a picture that have
  changed. A section's change reaches it through the CPU (`sectionChanged`) the frame it is told. The volume is made
  only with no section in reach waiting to be built.
- The variants are compiled when first wanted. Switching one on costs a pause the first time, and a new pipeline's
  compile is not counted in frame rays.
- With `lampNoWalk` and `lampWhy` together, the walk's reasons are not counted (there is no walk).

## Tests (this round)

`./gradlew test`: **938, 0 failures (14 skipped)**, with `main` merged in at 779d794.

- **Added:** `LampKeepingModelTest.aLampsVolumeIsKeptAndMadeAgainOnlyWhenWhatItWasMadeFromChanges`.
- **Changed:** `TraceShaderTest` (all 24 parts and variants compile and bind what the set has; the lamps' loop with its
  `#if` blocks; the walk's variant and its switch), `LampStillStreetModelTest` (the words' places, `REACH_NOW` and
  `REACH_MADE`, the comparison's two trust bits), and `LampVolumeModelTest` (volumes by slot).

## On the card (this round)

All in the street at night, native, standing still where the second round was measured, and in one session:

1. **Default:** frame rays. Expected 7.6 to 7.8 (the first round). Light Sources off: expected 2.45.
2. **`prop aetheris.lampWhy true`:** read the report line, not the milliseconds. The shares of the questions, then why
   the queried ones were queried, and the shapes' grid. Then `prop aetheris.lampWhy false`.
3. **`prop aetheris.lampNoWalk true`:** frame rays against step 1, then false.
4. **`prop aetheris.lampVolumes true`:** frame rays after a few seconds still. The report's "volumes H held, M made a
   frame": M should fall to 0. Then with `lampWhy` as well, for the volume's reasons. Then both false.
5. The lake by day, DLSS quality: default against `lampVolumes true`. No volume should be made ("0.00 made a frame").

Send the lines from steps 2 and 4. They say which fix comes next (the table in section 2).

# Fourth round, on the card

Date: 2026-12-01. Measured on the RTX 5090 in the test world, in one game at a time, at native 3840 × 2160 (DLSS off,
render scale 100, jitter off). Everything below is a measurement, not an estimate, unless it says so.

## How it was measured

Each reading is the report's "frame rays" figure, the mean of the last 200 frames. Readings were taken 4 seconds apart,
so that each covers different frames. The median and the range are given. To compare A against B, the two were taken in
turns in one session, two or three rounds of three readings each, after 8 seconds to settle. Each round's median is
given too.

Standing still, the figure is steady once nothing is being made again. At the street's west end there were 30 readings
over two minutes: **median 8.20, range 8.15 to 8.25**. Before this round, the same place read 11.08 to 11.34.

**Why it swung by 2 ms and more:**

1. **Lamps made again.** The tracer made pictures again all the time, 1.4 to 1.7 faces a frame. The cause was the
   street's turning warning beacon (the lamp at -128.56 230.50 519.19), and the player. The beacon was made again 15
   times in 4 seconds and never finished, because its fitting moves each frame. While a picture is being made, its
   lamp's rays are sent whole.
2. **Where the camera stands.** In survival the player stands on the floor. In spectator the camera floats at the
   height the teleport gives. That is a different view, with lamps' heads nearer and more lit pixels (171 million lamp
   questions a frame against 141 million). Spectator against survival at the same teleport: 6.46 against 8.28. This is
   the view, not the player's body: with lamps taken out (`lampMeasure 4`) the two read 3.01 and 3.08.

Nothing else used the card: `nvidia-smi` showed only the desktop's processes.

## 1. Lamps beside things that move

**Built:**

- **Creatures are left out of every lamp's picture**, and out of the hash the picture is held to. That means the entities'
  set, the player among them. A creature that comes within a lamp's sphere sets a flag for that light. Each ray of the
  light within the sphere then asks the creatures alone, by a short query (`MASK_ENTITIES`) under the lamps' loop's own
  rules: thrown down, only from the lamp's own block out.
- **The query is asked only where the ray comes near the box round those creatures**, a hundredth of a block wider each
  way. The box is gathered on the GPU each frame (`MOVER_BOX`).
- **A lamp whose shapes keep changing while its picture is made, or soon after, has its shapes put apart.** The rule is
  3 times running (`APART_AFTER`). Its picture is then made from the terrain alone (`MASK_TERRAIN`), and every shape near
  it is asked by that short query. This catches the beacon: in a still scene, 1 to 3 lamps are apart.
- The switch **`aetheris.lampMoversInPicture true`** puts it all back as it was. Turning the switch forgets which lamps
  were apart. What the GPU found of frames before the turn is not counted, since those frames were hashed the other way.

**On the card:**

| Scene | Before | After |
|---|---|---|
| West end, spectator, nothing moving but the beacon (2 rounds) | 8.11, 8.12 | 7.71, 7.77 |
| Two chickens, a cat and a villager walking the street (2 rounds) | 8.59, 8.63 (50 pictures begun in 4 s) | 7.75, 7.75 (none begun) |
| West end, survival, standing | 11.47, 11.43 | 9.88, 9.81 |

Lamps were made again 32 to 83 times in 4 seconds before. In every run after, none were.

## 2. The walk through the grid of blocks: gone

**What the why-counts said.** In the street, the walk proved 1.4% to 2.5% of the lamps' questions clear. The queries it
led to stopped mostly at terrain: between the lamp and the pixel 51%, at the lamp 32% to 36%, at the pixel 6% to 8%. The
shapes stopped 4% to 10%.

**What it cost, from `lampMeasure` and `lampNoWalk`:**

| Scene | Walk | No walk |
|---|---|---|
| The street (2 rounds) | 8.03, 8.06 | 6.35, 6.34 |
| Open ground, 16 torches set out on the stone floor at -190 200 448 by the lantern and torch there | 5.65, 5.63 | 2.25, 2.26 |

The walk was meant for open ground, and on open ground it cost the most. Proving a stretch clear block by block costs
far more than the card's own ray query, which finds nothing near quickly. A finer grid would prove more, but each step
would cost the same or more. So nothing cheap could pay.

**Built:**

- **No walk by default.** A kept lamp's ray that the picture did not stop is asked from the sphere's edge at once, with
  the same answer.
- **`aetheris.lampWalk true`** puts the walk back for every ray.
- The walk is kept only for a faint lamp under the setting `tracedFaintLamps 2`. That rule takes a faint lamp as stopped
  where the walk cannot prove its way clear, and needs the walk to say so.

**Before and after, both pieces together.** "Before" is `lampMoversInPicture true` plus `lampWalk true`, which is the
whole of what was there before this round. Survival, standing:

| Place | Before | Now |
|---|---|---|
| West end (3 rounds) | 11.73, 11.37, 11.46 (median 11.46) | 8.44, 8.42, 8.48 (median 8.44) |
| Mid-street, -110 231 520.5 (2 rounds) | 6.91, 6.93 | 5.72, 5.96 |
| The torches on open ground (2 rounds) | 6.90, 6.89 | 2.51, 2.50 |

## 3. What the rest costs

**`aetheris.lampMeasure N`** compiles a variant with pieces of the lamps' work taken out, to weigh them. It is for
measuring only, because it changes the picture. The bits:

- 1: no fitting's picture read;
- 2: no query (a ray not proven clear is taken to reach);
- 4: every lamp in reach taken to reach, with nothing asked;
- 8: every face taken as solid in the queries.

West end, spectator, no walk (2 rounds each):

| Run | Frame rays | The piece it weighs |
|---|---|---|
| Light Sources off | 2.54 | everything but the lamps |
| `lampMeasure 4` | 2.90 | walking the group's list and the tests of reach: 0.36 |
| `lampMeasure 3` | 3.70 | the place on the ball, the ray, the entry and the comparison's word: 0.80 |
| `lampMeasure 2` | 4.43 | the fitting's picture read: 0.73 |
| default | 6.71 (6.49 in a later session) | the queries: 2.0 to 2.3 |
| `lampMeasure 1` | 8.29 | without the picture, 1.6 more queries' worth |
| `lampMeasure 8` | 6.29 against 6.49 | quads with holes asked of the shader: 0.2 |

**The queries are the largest piece**, and they run at the card's speed. There are some 77 million a frame in about
2.2 ms, a query each 30 picoseconds. Asking quads with holes is only 0.2 of it. Fewer queries is the only way to take
much off, and the picture as approved asks every one.

One small saving was taken: a lamp's light at a pixel was worked out for every lamp and pixel, for the faint rule, even
with that setting off. It is now worked out only when the setting asks for it, with the same answers. It was within the
sessions' spread: 6.71 and 6.49 in two sessions.

**The quality settings, in the street at native:**

| Setting | Frame rays |
|---|---|
| default | 6.49 |
| `tracedLampRays 2` | 5.56 |
| `tracedLampRays 2` and `tracedFaintLamps 2` | 6.40 |
| `tracedFaintLamps 2` | 6.64 |

With the walk gone, **`tracedFaintLamps 2` now costs more than it saves**. Its rule needs the walk, which costs more than
the queries it spares. Making that setting cheap means changing what it does to the picture: a faint lamp taken as
stopped beyond its picture without proof. That is the owner's call, and it is left as it is.

## Is 4.5 ms reachable?

**Not at native with the picture as approved, by this design.**

- Everything but the lamps is 2.5 ms.
- The lamps with nothing asked beyond the list is 0.4.
- Even with no query at all, frame rays read 4.3 to 4.4.
- The queries the approved picture asks for are some 2 ms more, and they already run at the card's rate.

At default settings, the street reads 5.7 to 8.4 ms by where one stands. It is 6.5 from the spectator's view at the west
end.

What would reach 4.5:

- `tracedLampRays 2`, half the lamps' rays a frame: 5.56 in the street;
- with DLSS at its default (render scale 67), the rays are a little under half the pixels;
- below that, the lamps' rays at a lower resolution than the frame, or fewer lamps asked for each pixel. Both are
  changes to the picture, for the owner's quality slider.

## Picture checks

Stills were compared against `prop aetheris.lampRaysEveryPixel true` in the same session. Each still was taken twice
with the default, to give the noise, then once with every-pixel rays. The figures are the mean difference of 255, and
the share of pixels more than 8 apart after a 4 × 4 blur:

| Place | Spectator: noise / against every-pixel | Survival: noise / against every-pixel |
|---|---|---|
| The street, west end | 1.26 (1.7%) / 1.43 (2.7%) | 0.89 (2.9%) / 1.12 (3.2%) |
| The pendant lamp | 1.52 (2.5%) / 1.59 (2.8%) | 1.10 (2.9%) / 0.93 (2.3%) |
| The bollards | 2.11 (2.6%) / 2.12 (3.0%) | 2.74 (4.3%) / 2.17 (3.9%) |
| The lantern and the torch by the fence post | 0.62 (1.6%) / 0.97 (2.7%) | 0.67 (1.8%) / 0.67 (1.7%) |

The differences lie where things move between shots, not in the lamps' light:

- the water's surface in the channels;
- the aurora, the torches' flames, the turning gears and the portal;
- the player's own shadow as it sways.

Looked at by eye, there is no grain and no straight line along block edges in the lamps' pools. The player's shadow from
the floor lamps beside it is there with the creatures apart.

**A torch broken** (`setblock air` at -184 201 444) took its pool of light with it in the very next still, taken 0.3
seconds later.

## Switches (this round)

| Switch | Does |
|---|---|
| `aetheris.lampMoversInPicture true` | creatures and turning fittings back in the lamps' pictures, as before |
| `aetheris.lampWalk true` | the walk through the grid of blocks back for every kept lamp's ray |
| `aetheris.lampMeasure N` | measuring only: 1 no picture, 2 no query, 4 nothing asked, 8 every face solid |

`aetheris.lampNoWalk` is gone: no walk is the default.

## What is left

- The queries, about 2 ms in the street. Fewer of them is a picture decision.
- The 0.8 ms of forming each lamp's ray, and the 0.7 ms of reading its picture, could perhaps be trimmed by a few tenths
  (fewer grains, the picture in 8-bit shares). Neither was tried.
- `tracedFaintLamps 2` needs a new rule now that the walk is gone (above).
- The beacon and the two lamps at the street's west end (-175.5 230.5 520.5 and 522.5) are apart. Something near those
  two keeps changing too.

## Tests (this round)

`./gradlew test`: **957, 0 failures (16 skipped)**.

- **Added:** `LampKeepingModelTest.aLampWhoseShapesKeepChangingHasThemPutApartAndOneWhoseShapesChangeNowAndThenDoesNot`.
- **Changed:** `TraceShaderTest`, `LampStillStreetModelTest`:
  - the creatures' flag and box;
  - the pictures' mask;
  - the trust bits;
  - the walk's default and switch;
  - the measuring variants compile.
