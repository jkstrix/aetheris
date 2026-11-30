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
