# Lava falls, lava in reflections, and light from dropped items: the plan

For the owner to agree before anything is built (2026-12-03). Three parts, each behind its own switch, all off by
default, so the picture with them off is exactly today's. The owner decides the defaults after seeing them.

What is not touched, as the brief says: the top surface of lava (still or flowing), its rolling, its plates and cracks,
its gas domes and small bubbles, its colours (`lavaGlow`), the heat shimmer over it, and the look of lava seen from above.
Nothing changes the game's light levels.

## What is there today

- **Lava's look** is one function, `lavaSurface` in `shaders/lib/lava.glsl`, run by the lighting pass for every pixel of
  lava. It works out a pattern from where the pixel is in the world. For a side face it uses the same pattern as the
  top, only turned on its side (east-west faces read `z, y`; north-south faces `x, y`), and everything in it drifts round
  in slow circles. Nothing in it moves down. That is why a fall reads as "the top's texture stretched down the side".
- **The mesher** (`integration/terrain/QuadSink.java`, `McTerrainSource.java`) already works out which way each fluid
  face points. Lava's vertices carry a spare number (the "material", always 0 for lava, and checked: nothing reads it for
  a fluid other than water).
- **Light from things that are not blocks** is `integration/CreatureLights.java`. Glow squids always; with
  `-Daetheris.moreCreatureLights=true` (INT-11, batch 13, off and waiting for your look) also blazes, magma cubes,
  burning mobs, fireballs, allays, a light-giving block held by a mob or another player, and a light-giving block lying
  on the ground as an item. Each is one of the 64 lights the lighting pass chooses among (the nearest win), with traced
  shadows, and they light terrain, creatures and the haze in the air like any lamp. So part 2 builds on this; there is
  no need for a second light system.
- **Lava in reflections.** On screen, the reflections read the picture, so lava shows as drawn, at its full brightness
  since SH15. But a traced mirror ray that meets lava (off screen, or under a polished floor's reflection) lights it like
  ordinary ground: its texture times its light level. It comes back as dull orange, with no glow and none of the look.

## Part 1: falling lava (`-Daetheris.lavaFall=true`)

**Telling a fall from other lava.** At mesh time, a side face of lava is marked as part of a fall when its block is
falling lava, or is the lava spilling over the lip with falling lava below it. Each marked face also carries where its
fall starts: the mesher walks up the column (up to 16 blocks, all it can see) to the top of the fall. The mark rides in
lava's spare vertex number, then in a spare range of the G-buffer's normal (0.31 to 0.37 of its third channel: the
rift's mark is 0.25 and far water's is above 0.5). Side faces of lava that is not falling (a lava tank behind glass, the
edge of a stream on flat ground) keep today's look.

**The motion.** The fall's pattern is the same family as the top (the same rolling heat, crust plates with glowing
cracks, gas pockets, the same colours), but laid out in the lava's own frame as it falls, so everything in it travels
down:

- **Speed.** Lava leaves the lip slowly (about 0.4 blocks a second, close to the top's own drift), speeds up over the
  first block and a half, and then falls steadily at about 1.6 blocks a second. Heavy, not water.
- **Stretching from speed, for free.** Because the pattern is carried with the lava, it stretches as the lava speeds up:
  near the lip it looks like the top (round plates, blobs), lower down it draws out into long streaks. Nothing else
  gives "this is falling" so strongly, and the join at the lip comes out of it naturally.
- **Streams at different speeds.** Across the sheet the speed varies by up to a third either way, in bands, so bright
  streams pull ahead of slower crusted ones.
- **Bright channels that split and join**: ridges in the heat running down the sheet that wander sideways as they fall.
- **Dark crust fragments** riding down on the flow, elongated by it, opening and closing over the glow as now.
- **Turbulence where it is hottest**: the hot streams wobble and churn a little faster than the crust around them.
- **Pressure pockets**: now and then a pocket swells as it slides down, pushes the flow apart round it, glows at its rim
  and bursts, as the top's domes do.

All of it is a few dozen sums a pixel, like the top's; no simulation and no textures. It stays as blocky as the rest of
the game (worked out at the lava texture's own pixels). The engine's clock restarts every 180 seconds, so the pattern is
built to repeat exactly over that, with no jump.

Far terrain's lava (beyond the render distance) is not changed.

## Part 2: lava in reflections (`-Daetheris.lavaInMirrors=true`)

A traced mirror ray that meets lava gives back lava's own light instead of lighting it like ground: the same look as
seen directly (the top's pattern, or the fall's for a marked face, since the mark is in the vertex the ray reads), at its
real brightness. Only rays that meet lava pay for it. If that measures too dear, the cheaper version is a glow only: the
look's colour at the lava's average heat, with the texture's grain (your "vague glowing red haze"). I will measure both
and report. Far terrain's lava met by a ray gets the glow version.

## Part 3: light from dropped items (`-Daetheris.itemLights=true`)

Built on `CreatureLights`. With this switch, items lying on the ground and item frames holding a light-giving block give
light; `moreCreatureLights` keeps the creatures and things held, so you can see them apart.

**Which items, and what colour.** The light and colour a block gives when placed, as the terrain's own lights already
have them (`McTerrainSource.lightColour`): a torch warm firelight, a soul torch and soul lantern blue, a sea lantern,
beacon and end rod cool white, glowstone and the copper bulbs warm, shroomlight and jack o'lantern orange, crying obsidian
purple, froglights, lanterns, campfires, magma and the rest by the same rule. Three need care:

- **Glow lichen** gives no light in its "default" form (no faces), so it is taken as placed: level 7, green.
- **Redstone lamp, candles, furnaces, respawn anchor**: unlit as items, as in the game, so no light. (Recommended. A
  lit-looking redstone lamp item would be wrong against the game.)
- **Glow item frames**: in the game they make what they hold look bright but light nothing. Here a frame (glow or plain)
  holding a light-giving block lights like that block. A glow item frame on its own gives none.

**Choosing and budgeting.**

- **Range and culling**: lights within 48 blocks of the camera (the lighting's own range), and only those whose reach
  touches the view.
- **Priority**: the nearest first, measured to the edge of each light's reach, so a lantern whose light you are standing
  in beats a torch farther off. At most 24 item lights in the 64, so dropped items can never crowd out the world's lamps.
- **Piles**: items within a block of each other count as one light, as bright as the brightest of them (the game's light
  levels don't add either). A pile of 40 torches is one light, not 40.
- **Large numbers**: each item's light is worked out once per kind of item, not every frame, and the scan does not make
  garbage. Today any creature light has the renderer choose its lights again every frame; items lying still will not
  (it is told only when something moved or changed). It should stay steady with hundreds of items about.
- **Moving with the item**: the light sits at the item's centre where it is drawn that frame, so a thrown or falling
  torch's light moves with it. The small bob of an item at rest is left out, so a resting item's light does not shift.

It lights terrain and creatures, casts shadows (traced, or the shadow pictures for the nearest), and is caught in the
haze in rain, mist and under water, as the world's lamps are. It is drawing only: the game's light levels, relighting,
mob spawning and everything else in play are untouched (the code is client-side and never touches the light engine).

## Tests

**Unit tests** (run with every commit):

- The mesher's fall marks: a column of falling lava, the spill at its lip, a lava tank behind glass (not marked), a
  stream on flat ground (not marked), a fall taller than 16 blocks.
- The mark's round trip through the G-buffer number, and the shader's figures held to the Java ones (speed, how fast it
  repeats, that 180 seconds holds a whole number of repeats, that where the fall starts drops out of the pattern once
  the lava is at full speed so blocks either side of the 16-block limit join).
- Item lights: torch, soul torch (bluer than red), sea lantern, glow lichen, redstone lamp (none), candle (none); piles
  merged; the 24 kept are the nearest; nothing outside the range or view; not re-told when nothing has moved; a check
  that the item-light code calls nothing that sets light levels or blocks.

**In the game** (one scripted session in the test world, at night, once the batch 15 session is not using the machine):

- **Downward motion**: two stills of a 10-wide, 20-high fall a quarter of a second apart; the sheet's pattern is
  measured to have moved down (and by different amounts across it).
- **Coherence and the join**: stills of the lip from above and from the side, a tank behind glass (must match the
  switch-off still exactly), and the top surface (must match exactly).
- **Item lights**: a dropped torch and a dropped sea lantern light the floor round them (measured against a still
  without); a soul torch's pool is blue; a torch thrown across the floor, the lit patch moves between stills; the block
  light level at the item read from the game and from the server before and after: unchanged.
- **Many lights**: 1, 10, 50 and 200 dropped light items in view.
- And you look at the falls, the reflections and the items yourself, with each switch on and off.

## Figures, before and after

- The check's six places at native 4K (`tools/bench/check.ps1`), with the switches off (must equal before) and on.
- A lava-fall place: a fall seen near and far, with a polished floor reflecting it: the lighting pass and the traced
  rays' time, and the frame.
- The items place at 0, 1, 10, 50 and 200 items: frame time, 1% lows, the lighting pass, the rays, and the CPU time to
  choose lights. "Before" is today's `moreCreatureLights` (which already lights items), "after" is `itemLights`.

All written up in `docs/analysis/` with the stills, and a short entry in the work list.

## Order

One commit per piece, each undoable on its own: the fall marks in the mesher; the fall's look; lava in reflections; item
lights; the dev commands and the scripted scenes; then the figures. Nothing is merged into main.
