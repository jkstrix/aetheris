# Far lamps

Date: 2026-12-01. Open item RT29, `docs/open-items.md`, on branch `far-lamps`. Built and unit-tested; the lighting
pass, the blended pass, the relight and the light in the air compile in the tests as the game compiles them. **Nothing
here has run on a GPU or been seen in the game.** What is counted below is counted from the grid the code builds and the
shaders' own decisions, in a model of the owner's street; every millisecond on the graphics card is an estimate until the
card says otherwise.

## The fault

The owner, watching the street of about 150 coloured lamps at night at native 3840 x 2160: "The coloured light render
distance is really close, I can see them turned off just a few chunks away."

The lighting pass is given at most 63 light sources (`TerrainRenderer.MAX_LIGHTS` is 64, one place kept for a carried
light), chosen within 48 blocks beyond their reach (`LIGHT_RANGE`), and every one of them is ray traced (the tracer's
answer has 63 bits a pixel). A lamp that was not among them fell back to the game's light level: no colour, no pool of
light falling off, no highlight. It looked switched off beside its neighbours.

It is worse on the owner's street than 150 lamps suggests. Each of Flight Goggles Compat's lamps is two lights to the
engine: the block, which gives the game's light level, and a Veil point light at the lens, which gives the colour
(`docs/analysis/04-flight-goggles-compat-and-veil-lighting.md`). So the street is 300 lights, and the 63 places hold about
31 lamps' worth: in the model street, seen from its middle by nearest first, everything beyond 14 blocks was off.

And beyond the engine's range a Veil light lit no terrain at all: Veil draws its lights only on what the game's and other
mods' shaders wrote into its own buffers, which the engine's terrain never does (`docs/phases/10-veil-lights.md`). Veil
did draw it on entities and block entities, which were then lit by Veil and not by the engine.

## What was built

- **Two kinds of lamp.** Near: the 63 chosen exactly as before (`gatherLights`, `LampsInView` untouched), traced, or with
  shadow pictures with ray tracing off. Far: every other light within the setting **Lamp Distance** (default 256 blocks,
  and never beyond the game's render distance), lit **without rays** by the same arithmetic, with what stops its light
  taken from the game's light level at the surface: directBlockLight's own `agrees` rule, which is how every lamp was lit
  before ray tracing. A street of 150 lamps is now lit in colour down its whole length, and within 48 blocks too where
  there are more lights than places.
- **A grid of their own** (`terrain/FarLamps.java`), built on a thread of its own when the lights change, read by
  `lib/lighting.glsl`'s new `farLampsLight` at units 17 and 18.
- **A hand-over** that makes a light's change of kind invisible: as it nears the edge of the 63 it is cross-faded, by
  distance, from its rays to the far rule, so that at the moment it leaves it is lit wholly as a far lamp is; and a light
  given a place comes in lit as a far lamp and goes over to its rays over half a second.
- **Every reader of lamp light** gets the far lamps (terrain, water and glass, entities and what the game draws), with
  reasoned exceptions below.
- **Veil**: a Veil light beyond the 63 is a far lamp, lit by the engine in its colour on terrain and on entities, and
  left out of Veil's own drawing; one beyond the distance is Veil's, as before.
- **The setting** Lamp Distance (48, 64, 96, 128, 192, 256 blocks), two dev remote switches, and the far lamps in the
  dev remote's report.

## The design, and why

### What a far lamp is lit by

`farLampsLight` adds to the same sums directBlockLight adds the 63 to, line for line the same arithmetic (a test holds the
two texts to each other): colour made strong, falloff `left³ / (1 + 0.08 d²) × reach / 15`, lava's wavering, the aim of a
lamp with its lens on one side, the Nether portal's taking of daylight, the facing with the light stood 0.6 off the
surface where rays are known (0.35 where not), the highlight. What differs is only what stops its light:

- **A light-giving block**: `agrees = clamp((level - (reach - away × 1.4) + 3) / 3, 0, 1)`, a place much darker than this
  lamp alone would make it is behind something. With rays (the lighting pass of solid terrain), the guess stands where
  the rays' answer stands for the 63: it takes the direct part (`reaches = open × agrees`) and is in how much of the place
  the lamps account for (`share = nearness × agrees`), so the traced picture's composition (`full × direct × 1.7 +
  fromBlocks × 0.14 × hue`) holds for far lamps as it does for near ones. Without rays (water and glass, entities, ray
  tracing off) it is exactly the rule one of the 63 without shadow pictures has.
- **An added light** (Veil's, terrain.AddedLights): the game's light levels know nothing of it. But where it stands at a
  light-giving block of its own (any within the 27 blocks round it: a Flight Goggles Compat lamp's lens is in or beside its
  block), that block's light level is gathered beside it (the "pair"), and the far rule guesses what stops it as for the
  block. Elsewhere nothing stops it, as for one of the 63 with neither rays nor pictures. A light whose maker asked for no
  occlusion is never stopped.
- No glass colours a far lamp's light (only rays know of glass on the way).
- Its light fades out over the last 16 blocks of the distance from the camera.

The far rule's part of the block light is kept apart from the steadied share of the rays' answers (`tracedLampsSteady`),
which takes down only the rays' part.

### Why 256 blocks

A lamp's pool is about 7 blocks in radius before its light is a fiftieth of what it is a block from the lamp. On a
3840 x 2160 screen with the game's 70 degree field of view (vertical) there are 1542 pixels to a radian; a pool 14 blocks
across is **337 pixels across at 64 blocks, 168 at 128, 84 at 256**. At any of those a lamp turning on is plain to see;
the colour must go as far as the street can be seen. 256 blocks is the game's render distance at 16 chunks, where its fog
ends and where lamps stop being known at all: lamps exist only in sections the game has loaded, so the distance is held to
the render distance too. So the default is 256 or the render distance, whichever is less.

### The grid

64 uniforms and the 63's grid (cells of 4 blocks, 8 lights a cell, 128 x 64 x 128 blocks round the camera) cannot hold
thousands of lights 256 blocks out. Considered:

- **Screen tiles and depth slices**: the usual clustered lighting. Its lists change whenever the view turns, so it is
  built every frame: on the CPU that is every frame's work, on the GPU a pass every frame over every far lamp. The lights
  here move only when the world changes. Rejected.
- **A world grid round the camera**: built when the lights change or the camera has gone far, nothing while standing
  still or turning. Chosen.

The grid (`FarLamps.build`) is **bricks of 16 blocks** over the lamps' own bounds. A brick that no more than 8 lights reach
lists them all, and each lamp's own reach is asked at the pixel; a crowded brick (a street) has **64 cells of 4 blocks**,
each listing the 8 lights that come nearest it for their reach, scored as the 63's grid scores them. Lists are kept once:
every cell or brick listing the same lights shares one list (in the street, 458 lists for 96 bricks). Two textures,
RGBA32F, 4096 texels wide, with whole numbers in floats: the grid (bricks, then the crowded bricks' cells, then the lists,
four lamp numbers to a texel) and the lamps (two texels each: place from the grid's corner and reach; colour and marks
exactly as `uLightColor` carries them, and the pair).

It holds **every light within the distance and 32 blocks of where it was gathered, near or far**. Which are among the 63
at the moment is not built into it: the 63 are chosen again every couple of blocks of walking, and building a town's grid
is milliseconds. Instead, as the 63 are chosen (`FarLamps.frame`, right after `gatherLights`):

- each of the 63 is found in the grid (by its place, reach and marks; an added light by its place in the added lights'
  list) and **its reach written negative** in the lamps' texture;
- every list a lamp is in that has **changed kind** is sorted again on the CPU: **its far lamps first, then a nought, then
  the 63**. Where the 63's own grid lists the 63 the shader stops at the nought and reads no lamp of the 63 at all;
  outside that grid (beyond 64 blocks across or 32 up or down) it goes on past the nought and lights them by the far rule,
  where before they lit nothing;
- the lamps' texture and the grid are sent again only if some lamp changed kind. Most choosings change nothing.

The grid itself is gathered again (on the render thread: a pass over the sections with lights) at most every 8 frames,
and only when the terrain's lights or the added lights' places have changed, or the camera has gone 32 blocks from where
they were last gathered; it is **built again only if what was gathered differs** (an order-free signature of the lights'
places, reaches, marks and, for the terrain's, colours) or the added lights' list has another count. The build runs on a
thread of its own (`Aetheris far lamps`), from a copy; the render thread takes it when done. An added light that only
changed colour (a flicker, a lamp warming up) is put in place in the lamps' texture, not built again. While nothing
changes, nothing is done: no gathering, no building, nothing sent (counted by the tests over 300 still frames).

### How the shader finds them, and what a pixel reads

`farLampsLight`, after the 63's loop in directBlockLight:

1. Inside the 63's grid and within `uFarGather.w` of where the 63 were chosen, **nothing**: there, every light that can
   reach a pixel has a place itself (a light reaching a place that near came within 48 blocks past its reach, and every
   light in view left without a place was farther). No texture is read.
2. The brick (1 texel); a crowded brick's cell (1 more); the list, a texel for each four places, stopping at the nought;
   for each far lamp, its place and reach (1), and only if it reaches the pixel its colour (1).

| Far lamps lit at the pixel | Texels read |
|---|---|
| 0, near the camera (within `uFarGather.w`) | 0 |
| 0, elsewhere | 1 (no lamp in the brick) to 3 |
| 2 | 7 |
| 8 | 21 |

Counted on the model street (`FarLampsMeasurements`: 150 lamps 75 a side from -175 to -45, the floor and house fronts,
a line of sight from every eighth pixel each way of 3840 x 2160, the 63 chosen nearest first as without a tracer):

| View | Street's share of the screen | Pixels looking for far lamps | Texels a street pixel | Far lamps lit a street pixel |
|---|---|---|---|---|
| West end looking east, 150 lamps | 94% | 1.5% | 0.18 | 0.06 |
| Middle (-110), 150 lamps | 94% | 22% | 1.36 | 0.32 |
| West end, 150 lamps and their 150 Veil lights | 94% | 13% | 0.94 | 0.25 |
| Middle, with the Veil lights | 94% | 100% | 5.88 | 1.31 |

In the last row a light left without a place reaches back to the camera (`uFarGather.w` nought), so every pixel looks.
With a tracer, as in the game, the 63 are chosen by the view, and lights left out for lying out of view (those behind the
camera) are not counted against `uFarGather.w`: they light nothing on the screen. That case is reasoned, not counted (the
tests have no tracer).

### Memory and CPU

| Scene | Lights | Built in (best of 15, this machine) | Grid | Lamps |
|---|---|---|---|---|
| The street | 150 | 3.1 ms | 64 KB | 64 KB |
| The street and its Veil lights | 300 | 3.9 ms | 64 KB | 64 KB |
| The street and 1000 torches about it | 1300 | 4.1 ms | 256 KB | 64 KB |
| The street and 2500 torches | 2800 | 20 ms | 1.7 MB | 128 KB |
| 4000 torches scattered | 4000 | 42 ms | 3.9 MB | 128 KB |

The build is on its own thread. The render thread's work: standing still, nothing (one check of whether a build has
finished while one is under way, 63 subtractions for the fade, and the 576 bytes of the far lamps' numbers in the uniform
block it sends anyway). Each time the 63 are chosen again: a pass over the grid's lights (tens of microseconds at 4000),
sorting again the lists of the lamps that changed kind, and, if any did, sending both textures again (128 KB in the
street; 4 MB in the world of 4000 scattered torches, which is a cost while moving there; see Risks).

### Cost on the graphics card (estimate)

A far lamp evaluated is about 150 instructions (its marks, the falloff, the facing and the highlight, as for one of the
63). From the counts, at native 3840 x 2160 (7.8 million street pixels):

- **The owner's checkpoint, the west end looking east, with the Veil lights**: 7.4 million texels and 2 million lamp
  evaluations, **about 0.02 to 0.04 ms**.
- **The middle of the street, with the Veil lights, nearest first**: 46 million texels and 10 million evaluations, about
  0.04 ms of arithmetic and 0.07 to 0.15 ms of texel reads depending on how fast the card fetches 16-byte texels:
  **0.1 to 0.2 ms**, at or over the 0.15 asked. With the 63 chosen by the view, as in the game, less (above).
- Water and glass, and the relight of entities, run the same loop at their own pixels only.

## The hand-over

A light's light must look the same the frame before and after it changes kind; the only difference allowed is its
shadows (rays against the game's light level), and that cross-faded so nothing snaps.

- **The band** (`lampHandOver`, `lib/terrain_frame.glsl`): for each of the 63, by its distance from the camera, the far
  rule's share rises from 0 to 1 over a band ending 3.5 blocks short of the **edge**: 48 blocks past its reach (where it
  would stop being a candidate), or where there are more lights in reach than places, the distance of the nearest light
  that could take a place from one of the 63 by the time they are chosen again (those in reach left without one, and those
  within 3.5 blocks of coming into reach), whichever is nearer. The band is 10 blocks, or four tenths of the edge's
  distance if less, and no less than 6: in a crowded street the edge is near and as few lights as can be lose their rays.
  The 3.5 blocks allow for the camera's going two blocks, and a frame's step, before the 63 are chosen again: a light that
  leaves, leaves when it is past the edge from where they are chosen, and in its last frame among them it was within 3.5
  blocks of that.
- **In the band**, every sum a light adds to is taken down by `1 - handed` and the far rule's part added with `handed`:
  its share (`agrees = mix(1, guess, handed)` with rays), its facing and highlight, its direct light and glass's colour
  (the far rule's is uncoloured), an added light's light. At `handed` 0 it is the near rule as it was, at 1 exactly the
  far rule (tested, to 1e-12). The far rule's part is not taken down by the steadied share.
- **A light given a place** comes in at `handed` 1 and goes over to its rays over half a second (`uLightFade`, by the
  light it is, carried over from one choosing to the next).
- **The light in the air** (sky/volumetric.frag): the haze of one of the 63 is faded out by `1 - handed`, so that it does
  not go out at once. Far lamps have no haze.
- Tested on the walk down the street and back (60 lamps, where all have places; 150; 300 with the Veil lights): **every
  light leaving the 63 had `handed` 1 in its last frame among them, and every light joining had 1 in its first**, to 1e-4.

**What is still seen**: in a place with more lights in view than places, turning can bring a nearer light into view that
takes the place of a farther one still on the screen; that light's shadows (only: its colour and strength stay) change at
once from the rays' to the guess. Before this work the same light went out. **And the steadied share**: `trace/lamps.comp`
steadies the rays' answers of every lamp over its whole light, including the part of a lamp in the band that the lighting
pass gives to the far rule. Where a lamp in the band is stopped and another beside it is not, the share comes out between
the two, and the lit part is somewhat darker than it should be (25% in the worst case of two equal lamps, `handed` a half;
nothing where both reach or neither does). The fix is one line in `trace/lamps.comp` (`* (1.0 - lampHandOver(i))` on
`lampDirect` in both steadying functions); it was not made here, that shader being the ray tracer's, which another branch
is changing.

## What each reader of lamp light does with far lamps

| Reader | Far lamps |
|---|---|
| Solid terrain (terrain/resolve.frag) | Yes, with the traced composition where rays answer, by the far rule. |
| Water and glass (terrain/forward.frag), and moving structures' blended parts (same shader) | Yes, by the rule without rays, as the 63 are there. |
| Entities, block entities, whatever the game and mods draw (foreign/light.frag) | Yes, as the 63; and a bright thing inside a far lamp's block is taken to glow, as one inside one of the 63's is. A Veil light Veil also draws is left out of the relight, as the 63's are. |
| The hand | No, as the 63 are not: the hand is lit as the place the player stands (unchanged). |
| Far terrain | Only where the far lamps' grid reaches it, at the edge of the game's terrain (it is lit by the same pass). Lamps beyond the loaded sections do not exist: the game knows them only in the chunks it has loaded, and far terrain's store keeps how much light a tile gives, not where lamps are. A lit town seen from a hill beyond the render distance would need far terrain to keep a list of its lamps (place, light level, colour) and the grid to reach 1500 blocks: a project of its own, not done. |
| The light in the air | No (above). Its cost is a walk along the line of sight through each lamp's sphere, at half the frame's size: for hundreds of far lamps, too much, for a glow mostly in fog at that distance. |
| Bloom on lamps | Their own, as before (it is the lit lens, from the texture or the full-bright mark). |
| The steadying of the rays (trace/lamps.comp) | Not changed (above). |

## Veil

`VeilLights.terrainDrawn` leaves out of Veil's drawing every light for which `TerrainRenderer.addedLightInUse` says yes,
once the engine has relit what the game drew this frame. That now says yes for a light among the 63 **or lit as a far
lamp** (within the distance, not left out). So a Veil light within the distance is lit once, by the engine, on terrain and
on entities; one beyond it is drawn by Veil on entities, as one beyond 48 blocks was before, and lights no terrain. Tested:
every Veil light within the distance is near or far exactly once and in use; every one beyond, not in use.

A list of added lights with another count (a lamp placed or broken anywhere) has the grid's added lights left out (reach
nought) until the grid is built again, a frame or a few later, so none is lit twice; a list whose lights moved (a lamp on a
Sable ship) keeps them by their places in the list and is built again as often as the thread allows (one build at a time),
the far light lagging that much behind.

## The setting, and what each step costs

**Lamp Distance** (`lampDistance`, video settings beside Shadowed Lights, config, lang, `AetherisClient`,
`TerrainRenderer.setLampDistance`): 48 (shown "Near Only"), 64, 96, 128, 192, **256** (default). The renderer holds it to
the render distance.

| Step | What it costs, against 48 |
|---|---|
| 48 | Nothing: no thread, no textures, the far lamps' numbers all noughts, and the shaders exactly as before (tested: every byte of the frame's numbers before the far lamps' the same, with the far lamps' all nought). |
| 64 | The lights within 96 blocks in the grid. On the GPU, the pixels lit by lights beyond the 63 and within 64 blocks: in a crowded street most of the far lamps' cost is here. |
| 96 to 192 | The grid grows with the lights in reach (in an evenly lit world, as the square of the distance: 30% of 256's lights at 128). The GPU's cost grows little: pixels farther off are fewer. |
| 256 | Everything above, out to the end of the render distance at 16 chunks. |

## Switches (the dev remote's `prop`, read every frame)

| Switch | `true` does |
|---|---|
| `aetheris.farLampsOff` | no far lamps: the picture exactly as before (as Lamp Distance 48) |
| `aetheris.farLampsShown` | far lamps' light in magenta, and the far rule's share of a light being handed over in green |

The dev remote's `report` now has, after "light sources in use: N", a line "light sources far: F (of N lights in the far
grid, within D blocks; the 63 handed over at E, none far within R); far grid: B bricks with lamps, C with cells of their
own, L lists; last built T s ago in M ms, K grids begun".

## Risks

- **Sending the grid again while moving in a world of thousands of scattered lamps.** Each time a lamp changes kind the
  whole grid texture is sent (the device writes whole textures): 4 MB with 4000 scattered torches, every couple of blocks.
  If the card shows it, a write of rows only in the device would make it the few rows that changed.
- **The steadied share** in the band (above).
- **Turning where there are more lights in view than places** (above).
- **A light of more than 32 blocks' reach** is listed only within 32 blocks (none of the game's is; another mod's could be).
- **The guess is a guess**: in a street lit everywhere at the top level, the game's level agrees with every lamp, and a far
  lamp behind a thin wall lights through it, as every lamp did before rays. A far Veil light by no light-giving block is
  stopped by nothing.
- **A light placed far off** appears up to 8 frames and a build later (the gathering waits 8 frames between); one broken,
  likewise lingers. The 63 change at once as before.
- **The grid's crowded cells keep 8 lights**, the 63 among them where both kinds reach a cell; in the busiest cells of a
  street of paired lamps a weak far light can be crowded out, as in the 63's own grid.
- **Unit 17 and 18** are bound outside the units the device saves and restores (as 23 and 24 already were): another mod
  that binds there and expects it to stay would see the far lamps' textures.
- Creatures' lights (a glow squid) are not far lamps: they move every frame and the grid is not built every frame.

## Not verified, plainly

- Nothing has run on a GPU. NVIDIA's compiler has not seen `farLampsLight`. No millisecond above is measured.
- The look: that a far lamp beside a near one, and a lamp in the band, look the same as the owner's approved near lamps
  but for their shadows, is reasoned from the arithmetic (tested line for line), not seen.
- The cost with a tracer (the 63 chosen by the view) is reasoned, not counted.
- Gl46Device's new RGBA32F texture write (`GL_FLOAT`) has not run.

## Tests

`./gradlew test`: 892 before this branch (14 skipped: the measurements); **950 with `main` merged in at 779d794 (the
portal crossing), 0 failures, 16 skipped**. New:

- `FarLampsTest` (13): built once and not again over 300 still frames, nor within the margin, nor past it over the same
  lights; built once more for a lamp more. Down the street of 150 (with and without its Veil lights, at 64, 128 and 256
  blocks), walking a block in two frames east and back, every light within the distance is near or far exactly once at
  every frame, every list sorted far first, and no far lamp within the distance the shader skips them at. Every light
  leaving the 63 wholly handed over in its last frame among them, and every light joining wholly in its first (60, 150 and
  300 lights). A light just given its place fades to its rays over half a second, and keeps what it had when chosen
  again. The hand-over's two shares weigh one, the near rule as it was at 0 and the far rule exactly at 1. At 48 blocks,
  and with `aetheris.farLampsOff`, every byte of the frame's numbers before the far lamps' as at 48 and the far lamps' all
  nought, no texture made, a Veil light beyond the 63 Veil's. Veil's lights taken once, near or far, and left to Veil
  beyond; a flicker not built again and its colour put in place; a list with a light fewer leaves none lit twice and is
  built again. A Veil light at a lamp takes the lamp's light level. The far rule's text the near rule's, rule for rule, and
  the same sums in Java. The grid read as the shader reads it: every lamp reaching a place listed, or the strongest where a
  cell is full (12 random scenes, 48,000 places). The same light twice is two lamps. The textures are floats.
- `FarLampsMeasurements` (2, run when asked): the build times and memory, and the reads a pixel down the street.
- `LampDistanceSettingsTest` (2): default 256, the steps, words, screen, handed to the renderer.
- `TraceShaderTest` (+1, 1 changed): resolve, forward and the relight read the far lamps at 17 and 18 with no unit twice;
  the far lamps' numbers where the renderer writes them in the uniform block.
- `RendererFrameTest`, `SunTracerTest` (changed): the uniform block's new size.

## On the card: a check list

The street of lamps at night is at about -175..-45, 230, 520 in the test world, running east. Stand at its west end
(about -180, 231, 520) looking east, native 3840 x 2160, everything on, at night.

1. **Lamp Distance 256** (default). Every one of the 150 lamps lights the street in its own colour, to the far end; none
   looks switched off. The report: "light sources in use: 63", and "light sources far:" with the rest.
2. `prop aetheris.farLampsShown true`: far lamps' pools magenta, a green band where the 63 hand over; no lamp unlit
   between the two. Then `false`.
3. `prop aetheris.farLampsOff true` and `false`: the first is the old picture (the lamps going dark a few chunks off),
   for comparison.
4. **Walk east down the street slowly, and back.** Watch the lamps 15 to 30 blocks ahead and behind: nothing pops; a
   lamp's pool keeps its colour and strength as it goes from near to far; only its shadows soften to the guess. Watch the
   haze round lamps fade out in the same band.
5. **Turn about quickly in the middle of the street.** Note any lamp whose shadow changes at once (the known case, more
   lights in view than places).
6. **Cost**: the lighting pass's GPU time (the report's frame lines, "resolve") at Lamp Distance 48, 64, 128 and 256,
   standing at the west end and in the middle: the far lamps should add no more than about 0.15 ms at 256. The CPU's frame
   time standing still should not change between 48 and 256.
7. **Veil**: a pig or a villager under a far lamp lit once in the lamp's colour (not twice as bright, not dark); compare
   with Veil Lights off.
8. **Ray tracing off**: the far lamps still lit; the near lamps as before with ray tracing off.
9. **Light Sources off**: none of this; the report says "far: none".
10. **Water and glass** beyond the 63 lit by far lamps' colours; a Nether portal or lava far off lighting what is round it.
11. **Standing still a minute**: the report's "last built" keeps growing, no grids begun.
12. **Place a lamp and break one 80 blocks down the street**: its light comes and goes within about a fifth of a second.
13. **Lamp Distance 48**: the picture exactly as before this work.
