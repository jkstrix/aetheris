# Light through glass: bent, soft-edged, and each lamp its own colour

Date: 2026-11-30. Open items RT3, RT4 and RT18 (`docs/open-items.md`), on branch `rt-glass`, one commit each (RT4
2056b63, RT18 267bbe2, RT3 3475b72). Built and unit-tested; every shader touched compiles in `./gradlew test` with the
compiler the game uses. **Nothing here has run on a GPU or been seen in the game**: see "Not verified, plainly" and "To
verify on the card" at the end.

Everything here runs only while ray tracing is on (`tracedShadows`, and a card that can trace). With it off no new
code path is taken and no new texture is read: the lighting pass reads the steadied colour and the lamps' image only
inside the branch that has a traced answer, and the glass functions live in the ray shader. Bent light is a setting of
its own besides (`tracedRefraction`, "Light Through Glass", on by default), because it moves and darkens the coloured
patches the owner has seen.

## What phase 08's "stage 6" was, and what was built

Phase 08 lists stage 6 as "coloured shadows through glass, bent light", and says nothing more of it. The first half,
coloured shadows, went in with phase 08's later work: stained glass colours the sun's light (and, as one colour for
all, the lamps'). The second half, bent light, is RT3, and is built here as light being bent where it goes into glass
and out of it, in every ray the engine traces through glass and can bend:

- **the sun's rays**, the frame's and the late ones (water, glass and what the game drew): the coloured patch a window
  or a glass block throws is where the bent light falls;
- **mirrored and bounced rays**: what a traced reflection, or a bounce of light, sees through glass is seen bent, and
  in the glass's colour.

Not bent: the camera's own view through glass (it is not traced: see "Decisions"), lamps' rays (see "Decisions"), and
the sun's maps (stained glass stops nothing in them, so there is nothing to bend).

## What was built

### RT4. The colour glass gives the sun's light is soft-edged and steadied with the shadow (2056b63)

- **In the tracer** (`sunArrives`, a new `sunRay`): the sun's disc has a width, and the colour's edge is now soft for
  the same reason the shadow's is. Where the first two rays to the disc agree on how much light arrives but not on its
  colour (more than half a step of the fifteen it is sent back in), the place is on the edge of a coloured patch and
  the two more rays are sent, as on a shadow's edge. The colour sent back is that of the light that arrives: each ray's
  weighed by whether its light got through, and a fiftieth for a ray that was stopped, so a place in shadow under glass
  keeps the glass's colour for the light from all round (`lib/lighting.glsl` tints the sky's share by it). It was the
  first ray's colour alone.
- **`trace/denoise.frag`** gathers the colour beside the shadow: a second output, written into a second picture of the
  same target (`TerrainRenderer.steadyTint`, two of them turning about as the shadow's do). This frame's colour is the
  mean over the pixel and its eight neighbours with the shadow's weights, each also weighed by how much sun reached it
  (so a shadowed neighbour, whose rays' colour says little, does not wash the patch out); what was kept for that place
  last frame is found again where the camera has moved to, held to the least and most of this frame's neighbourhood
  channel by channel (no ghost when the patch, or the camera, moves), and mixed in at the shadow's pace, 0.12.
- **`terrain/resolve.frag`** reads the steadied colour (binding 24) in place of the one in the raw answer.
- **The late rays** (`lib/late_rays.glsl`), whose amount is softened over nine pixels and not over time, now soften
  their colour the same way: the same neighbours, each weighed also by the sun it had. Consistent with their amount,
  as the brief asks; not over time, as their amount is not either (phase 13's debt).

### RT18. Each lamp's light through stained glass has its own colour at a pixel (267bbe2)

- **The packing.** A new shared image beside the rays' (`SunTracer.lampColourImage`, `R32G32_UINT`, eight bytes a
  pixel where the rays' images are sixteen). It lists the lamps whose light came to the pixel through glass, each with
  its own colour: at most three (`LAMPS_LISTED`), twenty-one bits each (`LAMP_ENTRY_BITS`): the lamp's number in the
  list of lights in the low six bits, then how much of red, green and blue glass took out, 0 to 31 in five bits each
  (it was 0 to 7). Lamp k's bits begin at bit 21k of the image's sixty-four. How many lamps are listed (0 to 3) rides in
  red's bits 21 and 22 in the rays' image, just above red's twenty-one lights, still a whole number under 2^24 that
  the float holds exactly. The image is written only where a lamp is listed, and read only where red says one is.
- **Which three.** The tracer weighs each lamp that reaches the pixel through glass by the light it gives the place, as
  the lighting pass weighs lamps (falling with the cube of how far short of its reach the place is, and with distance),
  and keeps the three strongest. The rest that reach the pixel, glass or none, keep the old slot in the sun's answer
  (three bits a colour): the mean of what glass made of their light. That mean is white unless more than three lamps
  come through glass to one pixel, so in every ordinary case each lamp's colour is exact; past three, the weakest
  share a mean as all of them did before.
- **The lighting** (`lib/lighting.glsl`, `directBlockLight`): `tracedLampColour(i)` gives light i's colour, its own
  where it is listed, else the mean for the rest; each light's direct part and its highlight are multiplied by its
  colour squared where they are summed (squared as the one colour for all lamps was, phase 08's "stronger tints").
  Veil's lights, whose colour went untouched by glass before, are coloured the same way. A listed lamp is believed
  only if the pixel's own reach bits say its ray got there.

### RT3. Light through glass is bent (3475b72)

- **What is a face of glass** (`metThere`, which `solidThere` now wraps): stained glass and the other blended blocks
  (ice, slime, honey: they are what the tracer has as "stained glass"), and the game's clear glass blocks where the
  texture is clear (their material number, 16 and up, as `lib/glass.glsl` has it). A clear pane is not known for
  glass and is a hole, as it was (its sideways shift would be a twenty-fourth of a block). Every face of glass sets
  `glassMet` as a ray passes it, without changing what stops the ray.
- **The sun's rays** (`sunRay`, `bentToSun`): the straight ray is sent first, as before. Only if it met glass, and
  light is to be bent, is the way traced again, face by face (`firstMet`, a nearest-hit query that stops at glass as
  well as at anything solid): at each face of glass the ray is bent by Snell's law (`bendAt`, index 1.5), or turned
  back where it meets a face from within too slantwise to leave (total internal reflection), and carried just past
  the face; each face's colour and the share of light it lets through (Schlick's approximation of Fresnel's equations:
  4% reflected straight on, more at a slant) go into the colour. The light of that point of the sun arrives if the way,
  once out of the last glass, meets nothing and goes the way it went in. Whether a face is gone in or out by is worked
  out from the face's corners (wound outwards, as the game draws them) and the ray's direction; a face gone in by while
  already in glass, or out by while in air (two blocks of different glass back to back, or a face passed edge on), is
  passed straight. Once one of a pixel's disc rays has met glass, its others go straight to the bent tracing, which
  with no glass on their way answers as a straight ray would. Past eight faces the straight answer stands.
- **What comes of it.** Through a pane or a block, whose far face is parallel to its near one, light leaves going the
  way it came, moved over sideways by `thickness × sin(i - t) / cos t`: a third of a block through a block of glass
  with the sun at 45 degrees, a twenty-fourth through a pane. So the coloured patch lies where the bent light falls, not
  where a straight line through the glass would put it: inside the glass the light goes steeper, so the patch moves
  back towards the sun (on level ground under a block of glass with the sun at 45 degrees, about half a block); it is
  about 8% darker straight on (two faces at 4%) and darker still when the light comes in at a slant; and along the
  side of the patch nearer the sun there is a dark band, as wide on the glass's far face as the glass's thickness times
  tan t (half the block at 45 degrees), where the light that would have arrived went into a side or the frame round
  the glass first and was turned back or stopped. That is what a real block of glass does; through a pane the band is
  a hair. With an index above the square root of two, light that goes into
  a block by one face cannot leave by a face beside it (it is turned back by every side face, tested), so "leaves
  going the way it went in" is the whole condition for light from the sun.
- **Mirrored and bounced rays** (`meetThroughGlass`, used by `mirrored` and `bounced`): `meet` as before; only if the
  ray met glass, and light is to be bent, is its way traced again face by face, bent the same way, and `meet` asked for
  the rest of the way from the last face. What comes back is in the glass's colour (and what its faces let through):
  before, a reflection seen through stained glass was neither bent nor coloured. `meet` itself is unchanged.
- **The setting**: `AetherisConfig.TRACED_REFRACTION` ("Light Through Glass", on), on the video settings screen beside
  the other ray-traced ones, handed to the renderer (`setTracedRefraction`), which tells the tracer before each frame's
  rays (`SunTracer.setBentLight`); the tracer adds `MODE_BENT` (16) to the frame's and the late rays' dispatches. Off,
  the ray shader takes none of the new paths, and light passes glass straight and coloured as before (with RT4's soft
  colour, which is not part of this setting).

## Decisions, and what they cost

The budget is 200 frames a second at 3840 by 2160 on the RTX 5090, 5 ms a frame. Nothing below is measured: the ray
rate is phase 07's (about eight million sun rays at 4K in 0.3 ms), and a nearest-hit query is taken to cost half as
much again as an any-hit one.

| What | Rays a pixel | Memory, native 4K (DLSS quality) | Other GPU work |
|---|---|---|---|
| RT4, the colour soft and steadied | two more, only where the first two disagree on colour: the rim of a coloured patch | two RGB10_A2 pictures at the render size: 66 MB (29 MB) | the denoiser reads one more picture (filtered) and writes one more, about 66 MB of traffic a frame, some 0.04 ms |
| RT18, each lamp's colour | none | one R32G32_UINT image at the padded size: 71 MB (31 MB) | written and read only where a lamp is listed; a little arithmetic per lamp that reaches through glass |
| RT3, bent light | none where the sun's ray met no glass. Where it did, two or three nearest-hit queries more for each disc ray (a window has two faces): a sunlit pixel behind a window sends 7 queries where it sent 2, an edge pixel 13 where it sent 4. Mirrored and bounced rays through glass: two to three queries more each | none | none |

So in a view with a fifth of the screen in light through windows at native 4K, about eight million more queries, some
0.45 ms; nothing at all in a view with no glass in the sun's way. With DLSS at quality mode the rays scale with the
render size, under half that. It is what bent light costs, and it is a setting.

Why these and not others:

- **A second image for the lamps, not more bits in the first.** The rays' image has three spare bits in each of red,
  green and blue and none in alpha; one lamp with its colour needs twenty-one. Three lamps a pixel was judged the
  right budget: the lighting looks at the eight lights of the pixel's cell, of which those whose light comes through
  glass are seldom more than two or three, and the strongest are kept. The image is eight bytes a pixel, not sixteen:
  a full RGBA32F image would have held five lamps for twice the memory.
- **That image is written at the pixel the start was read from in the rays' image**, which is a different format.
  That this is the same pixel for OpenGL rests on the two APIs agreeing which pixel is where in a shared image, as
  they have since phase 09's cure (checked there for 4-, 8- and 16-byte formats). An image of the rays' own format would
  not rest on it, at twice the memory. To keep a fault there from colouring the wrong lamps, the lighting believes a
  listed lamp only where the pixel's own reach bits say that lamp got there.
- **Three bits kept for the rest**, not dropped: past three lamps through glass the weakest are coloured by a mean, as
  all were before, rather than not at all.
- **The colour's steadied picture in RGB10_A2, not RGBA8**: mixed in at 0.12 a frame, eight bits would stop short of
  the colour by up to two steps of the original fifteen; ten bits stop within a quarter of a step. Four bytes a pixel
  either way.
- **The colour weighed by the light that arrives**, in the tracer and in the denoiser, so that the colour and the
  amount together give the light that arrives, which is what the lighting multiplies: the mean of the products, not
  the product of the means, where they differ.
- **Bent light only for rays that met glass**, the straight ray first. Every pixel pays the straight ray already; a
  nearest-hit query for every pixel to find glass first would cost the whole screen half as much again.
- **One index, 1.5, for every see-through block.** The tracer cannot tell ice (1.31) from glass. Above the square root
  of two the test "leaves going the way it went in" is complete for light from the sun (see RT3); at 1.31 light can
  leave a block by a side face, which the tracer would then take for no light.
- **The camera's own view through glass is not bent.** It is not traced: stained glass is blended over the picture,
  and clear glass's clear parts are not drawn at all (the world behind is in the G-buffer where they are). Bending it
  in screen space, as water's refraction does, would read the picture taken before blended terrain is drawn, which has
  no water, no other glass and none of the blended terrain behind the pane: a window by the sea would show no sea. Not
  done; "where the engine traces it" is the reflections, the bounce and the sun.
- **Lamps' rays are not bent.** A lamp's ray goes from a point to a point; the bent path between them is not the
  straight one bent at the faces but one to be searched for (bent at the faces it must still hit the lamp), for each of
  up to 63 lamps a pixel. Through a pane the difference is a twenty-fourth of a block. Their colour through glass is
  as the straight ray finds it.

## Tests

`./gradlew test`: 644 tests, 0 failures, 2 skipped (the far store's and far serving's measurements, run on request);
635 before this work.

- `TraceShaderTest` (now 23):
  - RT4: the denoiser binds four textures (the answer, the depth, the shadow and the colour kept); the lighting pass
    reads the steadied colour and no longer takes the sun's colour from the raw answer; the colour is mixed at the
    shadow's pace (both 0.12 read from the shader) and held to the neighbourhood; the tracer sends the extra disc rays
    on a colour disagreement and weighs the colour by arrival; the late rays soften their colour. The packing test now
    finds the sun's colours where they are taken apart (the denoiser) and the lamps' where they are (the lighting
    pass), with every extreme of every field and every amount of sun round-tripped through the float as before.
  - RT18: the lamp constants are the same in the ray shader and `lib/lighting.glsl`; an entry is the six-bit number
    and three colours of as many bits as their steps (and six bits name all 63 lights); three entries fit 64 bits; the
    tracer's entry shifts are those the lighting (and the tracer, for a lamp it drops) takes apart; the count sits just
    above red's 21 lights and comes back exactly from the float for every count with every light set; the packing and
    the taking apart, step for step as the shaders have them, round-trip every count with extreme and mixed patterns;
    the lighting colours each light by its own colour and the one colour for all is gone.
  - RT3: the shader's `bendAt` carried over step for step (its index, offset and Fresnel share read from the shader):
    through slabs one block and a pane thick, at every angle from straight down to nearly flat, light leaves going the
    way it came, moved over by `thickness × sin(i - t) / cos t`, letting through 0.96² straight on and less at a slant;
    light into a block by its top can leave by no side face, at any angle in any direction; a face met from the side not
    expected is passed straight; Schlick's 4% is ((n - 1) / (n + 1))² at the shader's index; `MODE_BENT` is the same on
    both sides, a bit of its own, carried by the frame's and the late rays' dispatches; only rays that met glass are
    traced again; reflections and the bounce go through glass.
  - The lighting pass, the blended pass and the relight now compile in the tests too (`terrain/resolve.frag` with the
    far shadow map, `terrain/forward.frag`, `foreign/light.frag`), with the new bindings. (The test's compile now puts
    the source in memory of its own: the lighting pass with its includes is larger than LWJGL's 64 KB scratch stack.)
- `TracedFrameTest` (now 10): the denoiser reads the colour kept last frame and the lighting reads the one written this
  frame, the two turning about, with the shadow from the same turn; the lamps' colours are bound with the rays'
  answers and not without; the tracer is told whether to bend light before each frame's rays, as the setting says.
- `BentLightSettingsTest` (2, new): on by default; its words and tooltip are in the language file, it is on the video
  settings screen, and it is handed to the renderer.

## Risks

- **The lamps' image at the right pixel** rests on the two APIs agreeing which pixel is where in a shared image of a
  different format from the rays' (see "Decisions"). If a driver lays them out differently, lamps' colours land on the
  wrong pixels; the reach check limits that to lamps that do reach the pixel.
- **Which way a glass face points** is worked out from its corners' winding (outwards, as the game draws them) through
  the structure's transform. A moving structure drawn mirrored, or a mod's glass wound inwards, would have its faces
  gone in and out of the wrong way round: light through it would be bent outwards at the first face and pass the second
  straight.
- **The straight ray's any-hit traversal** stops at the first solid thing it happens on, in no particular order: where
  a solid thing beyond the glass is found before the glass, the ray is not known to have met glass and is not bent. A
  shadow beyond a window (a tree outside, on the floor inside) may then keep the straight line's edge at some pixels,
  up to a third of a block from the bent one through a glass block. Through panes it does not show.
- **Fresnel darkening** is new with bent light on: a stained-glass patch is 8% darker straight on and more at a slant,
  and a clear glass block now darkens the sun behind it the same, where it did not before.
- **Ice, slime and honey** bend as glass does (index 1.5).
- **Red's bits 21 and 22** now carry the count of lamps listed. Anything that reads the rays' red as a whole number,
  not light by light through `tracedLight`, must mask them off. Nothing does now; another branch denoising lamp shadows
  over time should know.
- **Binding numbers 23 and 24** in the lighting pass were chosen clear of the next free ones in case other branches add
  bindings there; the card allows 32 a stage.

## Debt

- **Light gathered or turned by glass is not traced.** Rays go backwards from a place towards the sun; light that
  reaches a place from a mirror image of the sun (turned back off a block's side within the glass, and leaving its
  far face the other way) is not looked for. So the dark band is dark, as it should be, but the light turned back
  there, which lands elsewhere on the ground as a second, fainter patch, is not drawn. Gathering it needs light traced
  forwards from the sun (caustics), a piece of work of its own; this is the "slightly focused" part of the brief, and
  with the game's flat-faced glass it is the only focusing there is (a flat face does not gather light; a slab gives
  back the beam it took).
- **A lamp's colour at a pixel is its own ray's**, not softened over neighbours as its reach is: at the edge of a
  window frame's shadow a pixel whose own ray to the lamp was stopped takes the lamp's light from its neighbours
  without the glass's colour (as with the one colour before).
- Lamps' rays and the sun's maps are not bent (see "Decisions").
- The late rays' colour is softened over nine pixels, not over time (as their amount).
- What a mirrored hit is lit by (`sunOn`) does not see glass's colour on the way from it to the sun.

## Not verified, plainly

- **Nothing has run on a GPU.** Not one picture: not the soft colour, not the steadied colour in motion, not the
  lamps' image or its hand-over (it is a fourth image in the frame's semaphore round trip, through two new overloads of
  `Gl46Sharing.Semaphore`), not bent light. The ray shader compiles for Vulkan and the GL shaders for OpenGL; whether
  they do the right thing is for the card.
- That `R32G32_UINT` shares between the two APIs at the same pixel as the rays' RGBA32F image (phase 09 checked 4-, 8-
  and 16-byte float formats, not this one), and that OpenGL samples it through a `usampler2D` with the engine's
  nearest sampler.
- That the terrain's quads are wound outwards in the tracer's structures as the game draws them (the bending's sense
  of in and out depends on it), and that the game's clear glass carries material number 16 and up in the arena's
  vertices as the blended copy does.
- That the strongest lamps the tracer keeps are those the lighting pass weighs most (it weighs only the eight lights of
  the pixel's cell).
- No cost was measured; the table is worked out.

## To verify on the card

1. Start with ray tracing on: the log has "Traced shadows are on" and no Vulkan or OpenGL error about the lamps'
   colours image. Resize the window, change the render scale, switch ray tracing off and on twice: no error, nothing
   left open at close.
2. **RT4, morning sun** (`/time set 1000`): a wall of red stained glass, three blocks wide, throwing its patch on a
   stone floor. The patch's edge is as soft as the shadow of the stone beside it, and widens with distance from the
   glass the same; no grain in it standing still. Walk and turn: the edge does not crawl, and the colour does not
   smear behind when the camera moves fast (no red ghost on the floor where the patch was a moment before). Break a
   glass block: its colour leaves the floor at once.
3. **RT4, shade under glass**: a stained-glass roof over part of a room, the sun low so part of the floor under the
   roof is in a wall's shadow: that shaded floor is still faintly the glass's colour, as before.
4. **RT18, night**: two windows side by side, one red stained glass and one blue, a lamp (glowstone or a sea lantern)
   behind each, out of the other window's line, both throwing their light onto one floor where the two pools overlap.
   The red pool is red and the blue pool blue, and where they overlap red and blue add (magenta), not one grey-purple
   colour over both pools. Before this branch both pools were the same mean colour where both lamps reached.
5. **RT18, many lamps**: five lamps behind five different coloured windows lighting one wall: the three nearest keep
   their own colours; nothing flickers or jumps between colours as you move. A lamp with no glass between it and the
   wall stays white beside them.
6. **RT18, Veil lights** (if Flight Goggles Compat or another Veil mod is present): a Veil lamp shining through
   stained glass is coloured by it.
7. **RT3, bent sunlight**: a free-standing block of light-blue stained glass on a pillar three blocks above a stone
   floor, sun at about 45 degrees (`/time set 2000` or `/time set 10000`). Switch Light Through Glass off and on: on,
   the blue patch moves about half a block back towards the sun, is a little darker, and its half nearer the sun is a
   dark band (the light there went into the block's side and was turned back); off, it is where a straight line through
   the block puts it, all of it blue, as before. The owner to judge whether that band, which is what real glass does,
   is wanted. Through a stained-glass pane the patch moves by a hair and the band is a hair.
8. **RT3, a clear glass window** in a stone wall with the sun shining in at a slant: the patch of sunlight on the floor
   inside moves a little with the setting on (a clear glass block, not a pane) and is a little darker; the frame
   lines of unjoined glass still cast their thin shadows.
9. **RT3, reflections**: still water or a polished floor in front of a stained-glass block with something bright behind
   it (a lit wall): the traced reflection of what is behind the glass is in the glass's colour, and moves sideways as
   you move along the water, more at a slant. Off, it is as before.
10. **Rays off** (`tracedShadows false`): the picture exactly as before this branch. A still from the same place before
    and after is the check.
11. **The portals** (Nether, End, gateway): unchanged.
12. Frame time at 3840 by 2160 with ray tracing on, native and with DLSS at quality mode, in three views: open
    country with no glass, inside a house with sunlit glass-block windows, and a glass greenhouse; each with Light
    Through Glass on and off, against main before this branch. The greenhouse is the dear case.
