# Lamp haze and lamp shadows steadied over time

Date: 2026-11-30. Open items RT11 (haze in lamp light) and RT14 (lamp shadows are not denoised over time),
`docs/open-items.md`, on branch `rt-lamps`. Built, unit-tested, every shader compiled in the tests with the compiler the
game uses. **Nothing here has run on a GPU or been seen in the game**: see "Not verified, plainly" and "To verify on the
card" at the end.

With the relevant settings off nothing new runs and the picture is what it was: with Light Sources off (or no lamp in
range) the steadying pass is not drawn, the lighting pass reads the rays' answers as before, and the light in the air
returns at its first line for the lamps, leaving its output exactly as it was (the lamps' part is then 0, and the sums
it enters are those of before, to the bit). With Volumetric at 0 the light in the air is not drawn at all, as before.
With ray tracing off RT14 does nothing.

## What was built

### RT14. Lamp shadows steadied over time (commit "RT14")

The tracer answers each solid-terrain pixel with one bit for each of the 63 lamps, from one ray to a place on the
lamp's little ball chosen afresh every frame (`gfx/vk/TracedSun.java`, `trace()`). Along a shadow's edge the bits are a
grain that changes every frame. They were softened only by a 3 × 3 vote in the lighting pass (`lib/lighting.glsl`,
`tracedLight`), so edges crawled in motion and flickered standing still.

63 numbers a pixel cannot be kept from frame to frame. What is kept is the **share of the lamps' direct light that
arrives**, for each of red, green and blue (`shaders/trace/lamps.frag`):

1. For each lamp the pixel's cell of the light grid lists (the same reading of the same texture `directBlockLight`
   makes), the light it would give the place directly if nothing stood in the way, worked out as `directBlockLight`
   works it out (`lib/lamps.glsl`, `lampDirect`): for a light-giving block its falloff, the way it is thrown (a lens on
   one side), the surface's facing and its colour made strong, taken into the picture with the lightmap's colour and how
   fully the lamps account for the place; for an added light (Veil's, a glow squid) its own falloff, cone and facing.
   The carried light is left out (rays are not asked about it), and so are lights whose maker asked for no shadows.
2. Each lamp's answer this frame is the vote of the pixel and those of its eight neighbours **on the same surface**
   (depth within 5% plus 0.3 blocks, normal about the same; weights 4, 2, 1). A neighbour on another surface, the sky,
   or a face the tracer did not ask about the lamp from (one turned away from it, which answers "no") has no say. This
   is today's lesson from the sun (B11) applied to the lamps: the old vote took a "no" from a face turned away from the
   lamp and drew a darker line along lit edges.
3. The share this frame is the arriving light over all the light, colour by colour (a colour no lamp has takes the
   share of the light as a whole). So are the least and the most the neighbours' answers would allow.
4. Last frame's share is found where this place was: by `uPreviousViewProjection` (as `trace/denoise.frag` does) while
   screen reflections keep it, else by the motion vectors' last view (`uMotionPrevious`, `uMotionFrame`), which is kept
   whatever the settings (the sun's steadying stops reprojecting when reflections are off; this one does not). Both are
   last frame's view without its jitter, so the jitter of upscaling is not fought.
5. What was kept is held to this frame's least and most, and 15% of this frame's share mixed in. A lamp switched off, a
   lamp that has moved, ground newly in view: every neighbour agrees, the range closes, and the new value is taken at
   once, with no ghost.
6. Kept in `RGB10_A2` at the render size, two pictures that turn about with the sun's: rgb the share, alpha 1 where
   lamps that rays are asked about light the place, **0 and nothing elsewhere**. The share is kept multiplied by alpha
   and divided by the blended alpha when read back, so a place next to one no lamp lights, read blended from last
   frame's picture, takes nothing from it: not "all", not "none". (A neutral value carried by every pixel that has no
   answer, as the item asked.)

The lighting pass (`terrain/resolve.frag`, `lib/lighting.glsl`) reads the share where it is bound (`uLamps.z`): each of
those lamps' light is worked out as if it arrived, the sums taken down by the share (`direct` and `directGleam` for
the blocks; the added lights' light and highlight). **A lamp that flickers flickers at once**, lava and Veil's lights
alike: the share is the same however bright the lamp is this frame, and the flicker is in the part worked out afresh.
Where the steadied picture is bound the old 3 × 3 vote is not made (eight fewer reads of the rays' image a pixel).

The local change to `directBlockLight` is a flag (`steadied`), the share applied after the loop, and the added
lights' light gathered apart while steadied. Since the merge with the glass branch (RT18), each lamp's own colour
through glass (`tracedLampColour(i)`, squared) is applied light by light before the share takes the sum down, for the
light-giving blocks and the added lights alike; the share itself is worked out without glass (it is a share of light,
and each lamp's colour is in the light it scales).

Pass: `TerrainRenderer.steadyLampShadows`, in `traceSun` after the sun's steadying, only while there are rays, light
sources in use and a light grid. Its pictures are made when first wanted and let go of with the G-buffer and whenever
the tracer goes. GPU timer: stage **"lamp shadows"**.

### RT11. Haze in lamp light (commit "RT11")

The light in the air (`sky/volumetric.frag`) had the sun's and moon's shafts and the haze. It now has a third thing: the
lamps' light caught in the same air, a soft glow round each lamp, stopped by terrain as far as can be told.

- **Which lamps.** All in the list the lighting pass is given (torches, lanterns, lava, glow squids, Veil's lights,
  beacons) but three. The carried light: it is at the eye, every line of sight starts in its brightest light, and its
  glow would be an even veil over the whole picture (and under water the picture set alight again, which was put right
  only this morning). The Nether portal's and the End portal's lights: their looks are approved and stay as they were.
- **How much.** Each lamp is walked only over its own stretch of the line of sight (its sphere of reach against the
  line: a lamp the line misses costs a few sums and nothing more, and so does one the line passes so far from that its
  light there is under 0.3% of its strongest). Three steps a lamp, spread not evenly but an equal angle apart as seen
  from the lamp, following the engine's own falloff's 1 / (1 + 0.08 d²) exactly (Kulla and Fajardo's sampling of a light
  in a haze), so the steps crowd where the line passes the lamp; each step weighs what is left of the falloff, the way
  the light is thrown (a block's lens on one side, a Veil light's cone), a gently forward scattering (Henyey and
  Greenstein, g = 0.3), and lava's flicker. `LampsArithmeticTest` holds the walk to the light a fine walk finds.
- **What stops it**, once a lamp for the whole stretch, the end of the line of sight standing in for the air before it:
  - with rays: the rays' answers at the surface the line ends on (for each lamp, as most of the up to four pixels of
    the frame this half-size pixel covers that are on the same surface say), where that surface is within the lamp's
    reach and the tracer asked about the lamp from it (only a surface facing the lamp, the tracer's own rule, which a
    test holds both to). Since the merge with the structures branch (RT21) the late rays store their starts and answers
    in the frame rays' own image before the light in the air is drawn, so these answers are kept aside first, at the
    light in the air's size, while the image still holds them (`shaders/trace/airlamps.frag`,
    `TerrainRenderer.keepLampsForAir`, RGBA32F at half the render size, the lamps' bits alone: the count of lamps glass
    coloured, in red's bits above them since RT18, is masked off);
  - without rays: the lamp's shadow pictures, read at each step (one reading each, as the shafts read the sun's map),
    for the lamps that have them; for the rest, the game's light level at that surface, the way `directBlockLight` asks
    whether a light could be lighting a place;
  - where the surface says nothing (the sky, ground beyond the lamp's reach, a face turned from the lamp): whether the
    lamp is in sight, its place on the screen and a third of a block round it against the frame's depth (a lamp behind a
    wall gives no glow showing round or through the wall); out of view, whether the game's light where the eye is
    agrees the lamp could be lighting the air there (`TerrainRenderer.setEyeLight`, told each frame);
  - never the lamps' shadow pictures while rays are on: the CPU-side branch may stop drawing them then.
  - Lights whose maker asked for no shadows are stopped by nothing, as on surfaces.
- **How strong.** By the haze's own thickness (`hazeAt`: more low down, in drifts of mist, and in caves; under water
  the water, thick and even), wet weather as the shafts, the exposure, the Volumetric setting, and the game's fog where
  the line passes the lamp. **By day in the open next to nothing** (by the sun's height and how open to the sky the eye
  and the end of the line are: a torch in a cave at noon glows as at night). Lava's lights each give a quarter (a lake is
  many of them close together). Laid over the picture at the lamps' own hue, as the shafts are at the sun's, never more
  than 0.6 of the picture (0.42 under water). Set so a torch in clear night air has a glow about three blocks across, a
  sixth of the way to the torch's colour at its middle; in rain about twice that.
- **Cost kept down.** Drawn in the shafts' half-size pass (no new target, no new blit), one density reading a line,
  nothing read for a line no lamp is near, the G-buffer and the rays' answers at its end read only when a lamp asks.

The two share the four numbers `uLamps` in the frame's block (`lib/terrain_frame.glsl`, at 2752): the eye's block and
sky light, whether the steadied lamp shadows are bound, whether last frame's are there to build on. They take the
first quarter of the room the entity shadow map's view left (`uUnused` is now three vec4s), so nothing after it moved.

## Decisions, and what they cost

The budget is 200 frames a second at 3840 × 2160 on the RTX 5090, 5 ms a frame. Nothing below is measured; the figures
are worked out from memory traffic and arithmetic at the card's rates.

| What | Native 4K, a night scene full of lamps | With DLSS at quality | Day, no lamp near | Memory |
|---|---|---|---|---|
| Lamp shadows steadied (new stage "lamp shadows") | 0.10 to 0.25 ms | 0.05 to 0.12 ms | about 0.03 ms (three reads a pixel, then out) | two RGB10_A2 pictures at the render size: 66 MB native 4K, 29 MB at quality; only while rays and lamps are on |
| The lamps' reach kept aside for the air (also in "lamp shadows") | 0.03 to 0.06 ms | 0.015 to 0.03 ms | the same (it runs at every half-size pixel while rays, lamps and the light in the air are on) | one RGBA32F picture at half the render size: 33 MB native 4K, 15 MB at quality |
| The lighting pass with them | 0.03 to 0.08 ms less (the 3 × 3 vote's eight reads of the rays' image are not made) | less still | unchanged | none |
| Lamp haze (inside the stage "shafts") | 0.06 to 0.22 ms more (one read of what was kept, where it used to be four of the tracer's image) | 0.03 to 0.11 ms more | about 0.02 ms (63 sums against spheres a pixel) | none |

So about 0.15 to 0.4 ms more at native 4K in the worst case, at night among many lamps, and less than 0.1 ms by day;
with DLSS at quality about half. The haze's figure is the riskiest: a lake of lava is up to 63 lamps on one line of
sight (each a decoding, three steps and a look at whether it is in sight); that is the case to time.

Why these and not others:

- **A share, not a light.** Keeping the summed lamp light itself (the item's first suggestion) would keep a flicker's
  last frames and a lamp switched off for a moment as a ghost of its light. The share does not change with the lamp's
  brightness, so only the shadow is smoothed (Heitz and others' ratio of shadowed to unshadowed light, kept over time).
  The cost is that two lamps of the same colour on the same pixel share one share: where one is shadowed and the other
  not, each is taken down by the average. Colour by colour, a red and a blue lamp are kept apart.
- **Ten bits a colour.** At 15% a frame, eight bits would stop short of the answer by up to 1.3% (where 15% of what is
  left is less than half the format's step, the kept value no longer moves), ten bits by 0.3%; a picture of 16-bit
  floats would double the memory for nothing seen.
- **The air from the end of the line, not from rays along it.** Rays from the air to each lamp would be a new
  submission of the ray shader, which another branch is changing, at some millions of rays a frame. The end of the line
  is a good stand-in where the line ends near the lamp; where it ends far off or on the sky, whether the lamp is in sight
  is. The cost: a lamp out of sight behind a small thing (a post) loses its glow over the open sky beside the post, and
  a lamp in the next room, out of view, may show a glow in this one where the game's light at the eye is bright from
  another lamp. A shadow on the floor makes the air above it dark from the eye to the floor (shafts of shade from a
  lamp, which is roughly right near the floor and too much near the eye).
- **Each lamp against the line, not the light grid.** The grid lists the lights near a point; a line of sight crosses
  up to 64 cells of it. Testing the line against each of the (at most 63) lamps' spheres is a dot product and a
  comparison each, cheaper than walking cells, and finds each lamp's stretch exactly: that is the empty space skipped.
- **Three steps a lamp.** With the steps following the falloff, one pixel's walk is within a fifth of the light a fine
  walk finds, and the grain that differs from pixel to pixel averages it out over the half-size picture's blending.
- **The carried light left out**, and the portals: above.

## Tests

`./gradlew test`: 645 tests, 0 failures, before `main` was merged in; 674, 0 failures, after the merge of the
structures and glass branches (`a1883ab`), with the tests for the reach kept aside for the air.
Added:

- `TraceShaderTest` (5 new; one helper changed to compile a source larger than LWJGL's stack, and to hand back the
  module): `trace/lamps.frag`, `sky/volumetric.frag` and `terrain/resolve.frag` compile for OpenGL 4.5 with the
  texture units the renderer gives them (resolve reads the steadied picture at 10, a unit it did not use); the frame
  block's `uLamps` is where `TerrainRenderer.LAMPS_AT` writes it and what follows has not moved; the steadying and the
  air read the lamps' bits as the tracer packs them (21 a number, 63 in all) and the air asks a surface's answer only
  where the tracer asked, by the tracer's own rule; `lib/lamps.glsl` takes the marks apart and works out a lamp's light
  with the same text as `directBlockLight` for every rule it copies (and the marks are `AddedLights`' constants); the air
  reads the lamps' shadow pictures with the same text as `lightShadow`.
- `TracedFrameTest` (5 new): the steadying runs once a frame with rays and a lamp, after the sun's and before the
  lighting pass, from the rays, the depth, the other turn's picture, the normals, the grid and the lightmap, into an
  `RGB10_A2` picture the lighting pass reads at 10; the next frame builds on it and the pictures turn about; nothing is
  steadied without lamps, with light sources off, without rays or without a picture from the tracer, and a frame without
  the steadying in between means the next does not build on what is two frames old; the light in the air is given the
  terrain's depth, normals and light levels and the rays' answers (with rays) or the shadow pictures (without) only
  while there are lamps; the eye's light reaches the frame block, "not known" until told, held to 0 to 15.
- Since the merge: `TraceShaderTest` checks that `trace/airlamps.frag` compiles with the two textures it is given,
  keeps the lamps' bits alone (masking off the count of lamps glass coloured, which begins at the lighting pass's
  `LAMPS_LISTED_SHIFT`, just above them), and that the air reads it at its own pixel; `TracedFrameTest` checks, with the
  late rays in the frame's own image, that the steadying and the keeping aside both read the tracer's image before the
  late starts are stored over it, and that the light in the air reads nothing of that image.
- `LampsArithmeticTest` (3, new): the walk's steps stand exactly for 1 / (1 + 0.08 d²) over any stretch with nothing
  else to weigh, and for a torch's whole falloff within 1% on average and 20% for one pixel; the share is each lamp's
  answer weighed by its light colour by colour; kept shares settle on what a random edge's grain stands for and never
  move more than 15% a frame, follow a lamp switched off or moved at once, and take nothing from a place no lamp lights.

## Risks

- **The lamp list must be the same in both passes.** The steadying reads the light grid as `directBlockLight` does;
  if one is changed and not the other, a lamp's light is taken down by a share it had no part in. `lib/lamps.glsl` is
  held to `directBlockLight` by `TraceShaderTest` rule by rule; the grid's reading is not (it is copied, and short).
- **Glass and the share.** Each lamp's colour through glass is read from this frame's own bit for that lamp
  (`tracedLampColour`: a lamp listed but whose bit says it did not reach takes the mean). Along a shadow's edge
  behind stained glass that bit flickers, so the colour may flicker there between the lamp's own and the mean while the
  share is steady. Not seen; if it shows, the colour wants steadying too.
- **The late rays and the rays' image.** Both readers of the lamps' answers (the steadying and the keeping aside for
  the air) run in `traceSun`, after the sun's steadying and before the late rays store anything; the light in the air
  reads only what was kept. `TracedFrameTest` holds that order with the late rays in the frame's own image.
- **Reprojection without reflections** uses the motion vectors' last view. It is the same view (`steady(view)` of the
  frame before), kept in `takeMotionView`; a frame in which the world was drawn twice (a second solid pass) would make
  "last frame" the earlier pass, as it already does for the sun's steadying.
- **The light in the air's strength** is set by reasoning, not by eye: `LAMP_HAZE` (0.015), `LAMP_HAZE_LAVA` (0.25),
  `LAMP_MOST` (0.6) at the top of `sky/volumetric.frag` are where to turn it.
- **A Veil light with no shadows glows through walls**, as its light falls through them on surfaces; its maker asked
  for that.

## Debt

- Lamp haze is drawn only where the sun's shafts are: not in the Nether or the End (no sun or moon, so no shadow maps,
  so the pass does not run), and not with shadows switched off. Lifting that means drawing the pass without the sun's
  maps, and the Nether's look has to be judged with it.
- The light in the air takes the lamps' bits at the end of the line raw (four pixels), not steadied: the share kept by
  RT14 is for all lamps together and cannot say which lamp's air is lit. The glow is soft and drawn at half size, so a
  shadow's grain there is faint; if it shows, a per-lamp steadying of the few strongest lamps is the next step.
- Water, glass and entities still take the lamps' shadows from the shadow pictures (RT2 was the sun's), so nothing of
  RT14 reaches them.
- No layer viewer for the steadied share: the viewer's layers switch the rays off (`layerShown`), so it would show
  nothing.

## Not verified, plainly

- **Nothing has run on a GPU.** Neither pass, not one picture. The shaders compile with shaderc for OpenGL 4.5 in the
  tests; NVIDIA's own compiler has not seen them.
- No cost was measured; the table is worked out.
- How strong the glow looks, in clear air, rain, mist, caves, under water, by day; whether it washes anything out.
- Whether the share hides the grain at shadows' edges as intended, and whether anything ghosts in motion, with DLSS's
  jitter, or when lava and Veil's lights flicker.
- Whether a lamp behind a wall shows a glow round its edges, and how often the eye's light lets a glow through from the
  next room.

## To verify on the card

Timings: the Aetheris overlay (F9, full report), the lines "terrain stages, ms CPU / GPU": the stage **"lamp
shadows"** (new) and **"shafts"** (which now holds the lamp haze), and "resolve". With `-Daetheris.devScreenshots` the
same lines go to the log.

1. Start with traced shadows on: no GL errors, the log as before. Switch traced shadows off and on, Light Sources off and
   on, Volumetric to 0 and back: no error.
2. **Settings off, picture unchanged.** A still from the same place at night among torches, before this branch and with
   it and Light Sources off: the same. With Volumetric 0: the same as before with Volumetric 0. With traced shadows off:
   the lamps' shadows as before (shadow pictures); "lamp shadows" reads 0.000.
3. **RT14, standing still**, at night by a torch beside a fence post and a lantern under a slab, traced shadows on: the
   posts' shadows have soft edges that do not shimmer; before this branch they fizzed. No dark line along the edges of
   lit blocks where a face turned from the lamp meets one facing it.
4. **RT14, moving**: walk and turn past the posts: the shadows' edges do not crawl and leave no trail. Break the torch:
   its light and shadow go at once, no ghost of the shadow left. Place it again: shadows at once. A lava pool's light on
   walls: it flickers as before, the shadows do not smear. A Veil lamp (Flight Goggles) moving if one is to hand.
5. **RT14 with DLSS at quality and with the temporal upscaler**: the shadows steady, no swimming.
6. **RT11, night, clear air**: a torch on a post seen from ten blocks: a soft warm glow round the flame about three
   blocks across. A soul lantern: blue. A redstone torch: faint red. A lit window from outside: a glow inside the room,
   none on the outer wall or the sky above the roof. A torch behind a wall: no glow showing round the wall.
7. **RT11, rain** (`weather rain`): the glows about twice as strong. **Mist** in low ground: stronger there.
8. **RT11, under water**: a sea lantern and glow squids: a blue-green glow in the water, never a white-out; a held
   torch under water: no glow over the picture (the carried light is left out).
9. **RT11, by day** in the open: torches show next to no glow. In a cave at noon: a glow as at night.
10. **RT11, lava**: a lava lake at night, and one in a cave: an orange glow over it, not a sheet that hides the far
    side. If too strong, `LAMP_HAZE_LAVA`.
11. **Portals**: a Nether portal and an End portal (stronghold): their looks exactly as before; no glow added.
12. **A Veil area light** (cone): its glow lies along its cone. A Veil light with no shadows: glows through walls (as its
    light falls through them).
13. **Rays off** (traced shadows off), Light Shadows 4: the haze round the nearest four lamps is shaded by their shadow
    pictures (a post's shadow is a dark shaft in the glow); the rest by the game's light levels.
14. **Cost** at 3840 × 2160, native and with DLSS at quality: at night in a torch-lit village, by a lava lake, and at
    noon in the open. Expected: "lamp shadows" 0.10 to 0.25 ms native (0.05 to 0.12 at quality), about 0.03 ms by day;
    "shafts" 0.08 to 0.25 ms more than with Light Sources off at night among lamps, about 0.02 ms more by day; "resolve"
    a little less than before with rays and lamps. The whole frame within the 5 ms budget.
15. Resize the window and change the render scale with rays and lamps on: no error, the steadied pictures remade.
