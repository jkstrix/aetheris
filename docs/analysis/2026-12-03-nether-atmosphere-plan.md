# The Nether's atmosphere: the plan (O4)

For the owner to agree before anything is built (2026-12-03). This is work-list item **O4**, which the owner said on
2026-11-30 waits until the engine is finished ("Nether isn't done, just the lava, we are going to style that later").
When it is built is the owner's call. Written from the owner's brief of 2026-12-03.

## The brief, in short

Make the Nether feel hot, oppressive, dangerous, suffocating, ancient and unwelcoming: survivable but hostile, not
beautiful. Use only lighting, light in the air, haze, fog, smoke, scattering, heat distortion, particles and colour
grading. Terrain generation, materials, textures and gameplay are not touched.

- **Light:** not brightly lit. Extreme local contrast: lava lights its surroundings intensely, darkness takes over
  past its reach, and large parts of the world stay in shadow despite all the lava.
- **Layers in the air:** global ash haze, local volcanic smoke, heat-distortion volumes, and lava-lit scattering, all
  acting on each other. No uniform fog.
- **Near lava:** bright orange-gold light, strong colour bleeding, dense hot glow. **Away from lava:** fast falloff,
  deep shadow, less visibility.
- **Lava oceans:** surface glow, scattering in the air above, thick heated air, local haze, softened with distance
  (read with "Lava stays as it is" below: the air above and across a lake, never over its pattern).
- **Lava falls:** bright light in the air, a volumetric glow, heat-distortion columns, lit smoke rising. Landmarks seen
  from a long way off.
- **Colour:** near lava white-hot, molten yellow, bright orange; middle distance burnt orange and crimson; far off dark
  maroon and purple-black. No bright cartoon-red fog.
- **Light in the air:** dirty, not clean god rays. Light scattered through smoke, ash and heat haze, uneven and chaotic.

## What is not touched

- The look of lava's surface (still and flowing), the lava falls' look, lava in reflections: approved 2026-12-03.
- The Nether portal, its rift and the portal crossing: approved 2026-11-30.
- Bloom (SH15, approved and the default).
- Terrain, blocks, textures, the built-in PBR pack, and everything gameplay. Being inside lava keeps the game's fog.
- The Overworld and the End: everything here is drawn only in the Nether.

## Lava stays as it is

The owner, 2026-12-03: "Its very important the nether does not change the lava pattern on top of for falling lava".
So nothing in this plan changes how lava's pixels look, on still lava's top or on falls and streams:

- **Nothing moves them.** Distortion moves only what is seen through hot air, never lava itself: the rule today's
  shimmer already keeps (`terrain/resolve.frag`, "the lava itself is not seen through the air over it", put in after
  the owner saw strips in its plates).
- **Nothing recolours them.** The Nether's grade (N7) is not applied to lava.
- **Nothing is laid over them near the eye.** Haze, smoke and scattering (N3, N4) glow around and above lava, not over
  its surface. Far off, lava fades with distance only as far as the game's fog fades it today.
- **Their brightness on the screen is unchanged.** Exposure with lava in view stays as it is today (N1). Lava lights
  itself, so the lower base light does not reach it.
- **How it is known.** The G-buffer already marks molten lava (`uLight.z > 0.998`, the mark the shimmer uses to skip
  it), so each pass leaves those pixels exactly as they are.
- **How it is held.** A test of stills: a lava lake (from its shore and from above) and a fall, with Nether Atmosphere
  on and off, must match on every pixel marked as lava, except where a particle passes in front. Every picture batch
  runs it.

**Switchable.** One setting, **Nether Atmosphere**, off until the owner has seen it, with a dev switch for each part
(below) so each can be judged alone. With the setting off, every pass is the text it is today, held by a test as
`LavaFallsTest` and `SceneFloatTest` hold theirs. With the engine off it is vanilla. Nothing here needs ray tracing,
and with ray tracing on or off the Nether looks the same apart from what tracing already changes.

## What is there today

- **Lava as light.** Lava is in the lamp list as one light per four blocks of its surface, deep orange and wavering
  (`integration/terrain/McTerrainSource.java`, the light-giving-fluid case). Lamps fall off as `1 / (1 + 0.08 d²)`.
- **Lava haze** exists (`sky/volumetric.frag`, `LAMP_HAZE_LAVA`), but the pass that draws it walks the sun's shadow
  maps and does not run where there is no sun. Phase 14's notes list that as debt: "the Nether's look has to be judged
  with it". This plan settles that debt for the Nether.
- **Heat shimmer** over lava within about 56 blocks, screen space, part of the look (`terrain/resolve.frag`, from line
  126), limited to the screen region `terrain.Bending` finds (`uBendHeat`).
- **Exposure.** The Nether follows the night exposure, turned down where lava fills the view
  (`docs/phases/13-automatic-exposure.md`).
- **What makes the Nether flat and bright now:** the game's high base light there (the lightmap's floor), every face
  shaded alike (`sameShadeEverywhere`), and the game's thick, even, saturated fog. The look's grade is off where there
  is no sky (`lookSky()` is 0).
- **Particles made by the engine:** `integration/RiftParticles.java` makes the portal's motes, smoke and ash from the
  game's own particle types, client only, found from the engine's light list without searching the world.
- **Lava falls are already found:** `integration/terrain/LavaFalls.java` marks every block of moving lava with the
  height of the top of its fall.
- **Glowing creatures:** `integration/CreatureLights.java`, with `-Daetheris.moreCreatureLights` (INT-11, batch 13,
  waiting for the owner's look), makes blazes, magma cubes, burning mobs and fireballs give light. In a darker Nether
  that is how threats show: worth deciding INT-11 before N1 is judged.

## The shared piece: the heat volume

Every layer in the air reads one grid around the camera, built on the GPU in compute.

- **Size.** Cells of 2 blocks, about 256 by 96 by 256 blocks (128 by 48 by 128 cells), following the camera a cell at a
  time. Two channels a cell (16-bit floats): the lava light that reaches that air, and how hot the air is.
- **Filling it.** Lava's surface and falls are written into it from the terrain the engine already holds (the lava
  lights, and `LavaFalls`' marks with their heights). The heat is then spread outward in a few passes, through air
  cells only: a solid cell stops it. That gives the fast falloff and the dark behind rock the brief asks for, with no
  rays. The air's heat also rises: it spreads further upward than sideways, which shapes the columns over falls and the
  layer of hot air over lakes.
- **Keeping it cheap.** Only cells whose sections changed, or that the camera's move brought in, are redone, spread over
  several frames. A still scene costs nothing.
- **Debug view.** `-Daetheris.netherHeatShown` draws the grid in false colour, as `farLampsShown` does for far lamps.

## The parts

Each part has its own switch (`-PdevProps=name=false` turns one off). All of them follow the one setting.

### N1. Darkness and lava light (`aetheris.netherDark`)

- In the Nether, take the engine's share of the lightmap's floor down, so what no light reaches is dark, not grey.
- Lava's light falls off faster in the Nether than the lamps' usual curve, so it is intense nearby and gone past it.
- The air absorbs blue and green first (see N3), so lava's light turns from gold to orange to red as it travels:
  the colour bleeding the brief asks for, from one constant.
- Narrow the Nether's exposure range at its dark end only, so automatic exposure does not lift the dark back to grey
  when no lava is in view. With lava in view the exposure is what it is today, so lava's brightness on the screen does
  not change.
- Lava lights itself (`McTerrainSource`: "it is not lit by anything"), so the lower floor does not reach its pixels.
- **Kept readable:** a floor under which nothing goes, so mobs in the dark read as shapes against the haze and by their
  own glow. Night Vision still works: with it the floor goes back up.

### N2. The heat volume (`aetheris.netherHeat`)

The grid above and its debug view. No change to the picture on its own.

### N3. Ash haze and lava-lit scattering (`aetheris.netherAir`)

Drawn in the volumetric pass's place at half size: in the Nether the sun's walk and shadow maps do not run, so this
replaces that work rather than adding to it.

- **Ash haze, everywhere.** Replaces the look of the game's even fog. Thicker low down and in the hollows, lying in
  slow drifts tens of blocks across (the same kind of field as `hazeAt`), never even.
- **Colour by distance**, from absorption and the ambient the haze scatters: near lava white-gold and orange, in the
  middle distance burnt orange and crimson, far off dark maroon to purple-black. No saturated red: the game's own fog
  colour is taken only as a tint on the far colour (decision 1).
- **Lava-lit scattering.** At each step of the walk, the heat volume's light times the haze's density, sent towards
  the eye a little more strongly forwards (the same Henyey and Greenstein rule as `lampScatter`). The density is broken
  up by noise, so the light is patchy and chaotic. With no sun there are no clean shafts, only light leaking unevenly
  through gaps in rock.
- **Lava oceans** come out of it: the air above a lake is hot and glows from below, thickest at the far shore and
  overhead. It softens what is seen across the lake (the far shore, the cliffs), not the lake's own surface: where the
  line of sight ends on lava, the walk leaves out the air within the lake's clear distance (to be set by eye, about the
  56 blocks the shimmer reaches), so the pattern reads as it does today. Beyond that the lake fades as far as the game's
  fog fades it now, and no further.
- **The game's fog distance is kept** (decision 3): how far the fog reaches, which also limits what is drawn, stays the
  game's; only its look is the engine's.

### N4. Smoke and lava-fall landmarks (`aetheris.netherSmoke`)

- **Volcanic smoke.** Plumes of noise that rise and drift where the volume says the air is hot: thick over lakes and at
  the foot of falls, dark grey-brown, lit orange from underneath by the same light as N3. Smoke darkens what is behind
  it as well as glowing: it is what makes the air feel choking. It rises from beside and above lava, not across its
  surface: plumes start a few blocks over a lake and beside a fall, so the lake's top and the fall's face are seen
  clear, with the same clear distance as N3.
- **Falls as landmarks.** Falls taller than a height to be agreed (eight blocks to start) are listed from `LavaFalls`'
  marks as vertical columns of light in the air, with lit smoke rising over them. Their glow in the haze is added after
  the fog has taken the fall itself, so from far off a fall reads as a smeared orange pillar through the gloom: a thing
  to steer by. Whether falls beyond the render distance can be listed from far terrain's data is to be checked; if not,
  landmarks reach as far as the render distance.

### N5. Heat distortion (`aetheris.netherShimmer`)

- Driven by the heat volume, not only by lava seen lower on the screen, so what is seen through hot air wavers from any
  angle: the far shore across a lake, the rock behind a fall through the column of hot air beside it, the cavern seen
  over a lava river.
- **Lava itself never moves.** A pixel marked as lava is drawn where it is, from its own place, as today's shimmer
  already does; and nothing is drawn from a lava pixel into a neighbour, so a fall's or a lake's edge does not smear.
  Columns over falls bend what is behind and beside the fall, not its face.
- Built on the shimmer that is there (its waves, its rule) and kept to `terrain.Bending`'s regions, so where nothing is
  hot it costs nothing. The Overworld's shimmer is left as it is.

### N6. Particles (`aetheris.netherParticles`)

Client only, made from the game's own particle types as `RiftParticles` makes the portal's, within about 32 blocks of
the player, a set number a tick at most:

- embers rising in the hot columns over lava;
- sparse ash falling everywhere;
- heavy smoke at the foot of falls and over the hottest parts of lakes.

The biomes' own particles (spores, ash, white ash) stay as the game makes them.

### N7. The Nether's grade (`aetheris.netherGrade`)

A grade for the Nether in the look: the blacks pulled towards maroon and purple-black, mid-tones a little less
saturated, highlights kept warm. Not applied to pixels marked as lava, whose approved colours (`lavaGlow`) stay
exactly as they are; where the grade meets lava's glow in bloom, the glow keeps lava's colour. It has to be undone where the float scene holds light (SH15), so it needs its own
inverse in the ungrade table (`util/look_table.frag`, `lookUngradeOpen`), tested as the day grade's is.

## Cost

The target is the whole frame at 3840x2160 at 200 fps (5 ms), so the Nether gets a small budget, measured, not guessed:

| Part | Budget at 3840x2160 |
|---|---|
| The air (haze, smoke, scattering, landmarks), at half size | about 0.3 ms |
| The heat volume, spread over frames | about 0.1 ms |
| Distortion | about 0.05 ms |
| Grade | nothing extra: it goes into the existing pass |
| **All of it** | **0.6 ms or less** |

Against that, the sun's walk and shadow maps already do not run in the Nether.

## Places to test

A Nether test world (a pristine copy, as for the street of lights), with marked places:

- a fortress corridor (dark, threats in it);
- the shore of a lava ocean, and high over it;
- a tall lava fall, close and from 150 blocks or more away;
- one each of the Nether wastes, crimson forest, warped forest, soul sand valley and basalt deltas;
- a place with Night Vision on.

`tools/bench/check.ps1` gains these places, with the game's clock held still (`aetheris.devClock`).

## Order, in batches

Each step is one batch, with one commit per item and one test at its end. The owner looks at every picture batch.

| Step | What | The one test |
|---|---|---|
| N1 | Darkness and lava light | The owner looks: the fortress corridor and the lake's shore. Stills with the setting off match today's; the lava test (above) passes, as it must in every batch below |
| N2 | The heat volume and its view | Neutral: stills with the parts off match to within 2 of 255; the debug view; one run under the validation layer |
| N3 | Ash haze, scattering, the colours by distance | The owner looks at all the places |
| N4 | Smoke and lava-fall landmarks | The owner looks, the fall from far off |
| N5 | Heat distortion | The owner looks while moving |
| N6, N7 | Particles and the grade, then all of it tuned together | The owner looks; the bench figures at native against the budget |

## Decisions for the owner

Each with the recommendation. **Answered by the owner, 2026-12-03:** 1, as recommended (lava's light in the
brief's colours everywhere; each biome tints only the far colour and the ash). 2, "not too dark as you can't see,
netherrack does faintly glow after all": the darkness stops well short of unseen, netherrack keeping a faint glow of its
own. 3, as recommended (the game's fog keeps its reach; only its look changes). 4, INT-11 on with the Nether look.

1. **The other biomes.** The brief describes the warm Nether wastes. Warped forest is purple, soul sand valley teal,
   basalt deltas grey. Recommended: the brief's colours for lava's light in every biome; each biome tints only the far
   colour and the ash. The other way: the same warm look everywhere.
2. **How dark.** Recommended: dark enough that mobs past lava's light read as shapes and by their own glow, never
   wholly unseen. Too dark makes it unfair rather than hostile.
3. **The game's fog distance.** Recommended: keep how far the game's fog reaches (which also limits what is drawn) and
   replace only its look; only lava falls' glow shows through it.
4. **INT-11** (glowing blazes, magma cubes, burning mobs): decide it before N1 is judged, as it is how threats show in
   the dark.
