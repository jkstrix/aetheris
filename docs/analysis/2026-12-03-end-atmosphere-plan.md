# The End's atmosphere: the plan (O6)

For the owner to agree before anything is built (2026-12-03). This is work-list item **O6**, which the owner put last,
after the settings screen (section 11). When it is built is the owner's call. Written from the owner's brief of
2026-12-03. Its sister plan, for the Nether, is [2026-12-03-nether-atmosphere-plan.md](2026-12-03-nether-atmosphere-plan.md);
the two share one piece of groundwork (E2 here, N3 there).

## The brief, in short

The End should feel like an unstable reality outside normal space and time: not outer space, not a biome, but a place
that should not exist. The player should feel isolated, small, lost, uncertain, fascinated and disoriented: cosmic
unease, not fear. Use only atmosphere, fog, light in the air, lighting, the sky, particles, scattering and colour
grading. Terrain, structures, textures and gameplay are not touched.

- **Dragon Island:** the most unstable place in the dimension. A vast dimensional plasma storm high above it: rotating
  masses of energy, purple-black clouds, cyan plasma rivers, white energy fractures, dimensional lightning, magenta
  discharges, and flashes now and then that light the whole island. Angry, unstable, as if it could tear itself apart.
- **The dragon fight:** swirling dimensional haze, layers of energy-charged fog, energy particles in the air, a little
  turbulence. Surrounded by unstable forces.
- **The pillars:** flashes and light in the air exaggerate their scale. They come out of darkness in a flash and sink
  back into shadow. The place should feel larger than it is.
- **The outer islands:** a strange fog over far islands that is not ordinary fog. From afar they are partly hidden,
  their outlines bent, their edges shimmering, their details hard to make out. Coming closer, the fog draws back, the
  bending goes and the detail comes out: as if reality itself prevented seeing them properly from afar.
- **Colour:** near the player dark greys, a faint violet, black shadows. Far off cyan haze, lavender fog, white-blue
  scattering. Not purple everywhere.
- **Ambient light:** never as if from a sun. Light from no direction, diffuse, a weak cosmic glow, colour shifting a
  little. The player is never sure where the light comes from.
- **In the air:** ancient cosmic dust, drifting energy particles, floating motes, distortions of reality, ribbons of
  energy. The air itself unlike any other dimension's.

## What is not touched

- The End portal, the End gateway and what drifts from them (O5, approved 2026-11-30: `lib/endvoid.glsl`,
  `integration/VoidParticles.java`).
- The ender dragon, the end crystals and their beams, the dragon's breath, the exit portal's look, and every creature.
- Terrain, blocks, structures, textures, the built-in PBR pack, and everything gameplay. The storm's lightning is a
  picture only: nothing in the world is struck, nothing is set alight, nothing makes a sound (decision 4).
- The ground and the islands themselves: O6 as first written names "its ground and islands", but the brief keeps to the
  air, light and sky, so this plan changes how they are lit and seen, not what they are made of.
- The Overworld and the Nether: everything here is drawn only in the End.

**Switchable.** One setting, **End Atmosphere**, off until the owner has seen it, with a dev switch for each step
(below) so each can be judged alone. With the setting off, every pass is the text it is today, held by a test as
`LavaFallsTest` and `SceneFloatTest` hold theirs. With the engine off it is vanilla. Ray tracing makes the flashes'
shadows traced (E5); with it off they come from shadow maps, and the End looks the same otherwise.

## What is there today

- **The sky.** The engine draws only a sky of the normal kind (`AetherisClient.sky`: `SkyType.NORMAL`). In the End the
  game draws its own: the tiled star texture, which is the outer-space look the brief rejects.
- **Light in the air.** None. The volumetric pass (`sky/volumetric.frag`) walks the sun's shadow maps and does not run
  where there is no sun; phase 14's notes list that as debt. The Nether plan's N3 lifts it; E2 here uses the same work.
- **The sun's machinery** (the traced sun, `gfx/vk/TracedSun.java`, and the shadow maps) sits idle in the End, with
  its share of the frame's cost free. E5 borrows it for the flashes.
- **Far islands.** Far terrain is not kept for a dimension with no sky (FAR9, `FarServerLimits.KEEP_WITHOUT_SKY`, kept
  as a switch for O4 and O6). Islands beyond the render distance are not drawn at all (decision 2).
- **The look** is off where there is no sky (`lookSky()` is 0), so no grade applies in the End today.
- **Particles made by the engine:** `VoidParticles` (the End portal's) shows how: the game's own particle types,
  client only, a few a tick.
- **No weather** in the End, and no lightning of the game's own.

## The ideas that carry it

1. **Light from nowhere.** No sun anywhere. The ambient light comes equally from all round and is weak. Its colour
   drifts slowly between grey-violet and grey-teal over minutes, and the brighter side of the haze turns slowly about
   the sky, so no one can point to where the light comes from. Form comes from occlusion, not from shading by
   direction. Shadows are near black.
2. **Distance made greater.** The haze gathers much faster with distance than ordinary air, so things read as farther
   off, and so larger: the brief's "larger than it actually is".
3. **Haze that will not let you see far.** Not ordinary fog: past a distance it takes detail away, bends outlines and
   makes edges shimmer, and it eases away smoothly as you come closer.
4. **The storm as the one strong light, and only now and then.** Between flashes the island is dim and the pillars
   fade into haze. A flash lights everything for a moment from where its bolt is in the storm, with long shadows, and
   is gone.

## The steps

Each has its own switch (`-PdevProps=name=false` turns one off). All of them follow the one setting.

### E1. Light from nowhere, and the End's grade (`aetheris.endLight`)

- Replaces the game's End lightmap tint in the engine's lighting with a weak light from all round. Every face is lit
  alike, and form comes from occlusion (the materials' own, and where bounce rays run, their sky occlusion).
- Its colour drifts slowly between grey-violet and grey-teal, a cycle of minutes, repeating over the engine's 180-second
  clock in whole turns.
- Black shadows: the floor of the light is low, so what nothing reaches is near black.
- **The End's grade:** near colours pulled to dark grey with a faint violet, the blacks deep, the far colours left cool
  and a little lifted. It has to be undone where the float scene holds light (SH15), so it needs its own inverse in the
  ungrade table (`util/look_table.frag`, `lookUngradeOpen`), tested as the day grade's is.

### E2. The air (`aetheris.endAir`; shared with the Nether's N3)

Drawn in the volumetric pass's place at half size, without the sun's maps (the groundwork both dimensions share).

- **Colour by distance:** near, violet-grey; then lavender; then cyan haze and white-blue scattering far off. Violet
  only near and in the storm, so the dimension is not all purple.
- **Distance made greater:** the haze thickens much faster with distance than the Overworld's, so far pillars and
  islands read as farther and larger.
- **Ancient dust:** the density broken up by slow drifts and fine grain, so the air is never even.
- **The haze's brighter side** turns slowly about the sky (idea 1), so the light seems to come from somewhere, but never
  from anywhere you can name.
- **The void below:** looking down past the islands, the haze deepens to black with a faint cyan depth far down.

### E3. The sky, not space (`aetheris.endSky`)

- The engine draws the End's sky: a sky of its own kind, not the normal sky with its sun and moon.
- **No star field.** A deep, dim gradient, darkest overhead.
- **Ribbons of energy:** vast, slow bands of faint light high up that fold over themselves and drift against the way
  they seem to lean. They are not an aurora: they move wrongly.
- **A weak cosmic glow** along the horizon, lavender to cyan, which the air (E2) fades into, so islands and sky have no
  hard line between them.

### E4. The storm over the main island (`aetheris.endStorm`)

- **Where:** high above the main island's centre (0, 0), a disc several hundred blocks across. Strongest over the island,
  calm by about 1,000 blocks out, so the outer islands keep a quiet sky.
- **What:** a vortex of purple-black cloud turning about the island's centre, rotating masses within it at their own
  speeds. Cyan plasma rivers flow along its spiral arms. White fractures open and close across it. Dimensional lightning
  branches inside the cloud and now and then reaches down out of it. Magenta discharges arc between the masses.
- **How:** drawn in the sky pass, marched through the cloud at reduced size and steadied over frames as the clouds are
  (`lib/clouds.glsl`). All noise and time, no textures. Everything goes round a whole number of times in the engine's
  180 seconds, so nothing jumps when the clock starts again.
- **Its mood** follows the fight (E7) and the dragon's state (decision 1).

### E5. Flashes, and the pillars (`aetheris.endFlashes`)

- A strong bolt lights the island for a moment from its own place in the storm, a place that changes with every bolt,
  with long shadows. It lights the haze too, so the pillars stand as dark shapes against bright air, and then the
  island sinks back into darkness.
- **How:** the sun's machinery, otherwise idle in the End, aimed at the bolt's place for the length of the flash:
  traced shadows with ray tracing on, shadow maps with it off (decision 3).
- Between flashes the pillars' tops are lost in the haze (E2), so a flash is when their full height is seen.

### E6. Haze over distant islands (`aetheris.endFarHaze`)

- One full-screen pass driven by depth. With distance it mixes in a blurred copy of the scene (detail goes), bends the
  picture gently (outlines go astray), and makes depth edges shimmer (outlines move, surfaces do not). It has its own
  colour, cyan to lavender.
- **Coming closer** it eases away smoothly: the blur, the bending and the shimmer all fade with distance, so details come
  out as you approach. Nothing switches in a single frame.
- Best with far terrain kept in the End (decision 2), so outer islands are there far off for it to hide.

### E7. The dragon fight (`aetheris.endFight`)

- **When:** found on the client by the dragon's boss bar. It eases in and out over several seconds, never in one frame.
- Swirling haze round the island (the air's drifts turned into a slow vortex), layers of charged fog at a few heights
  that brighten with each flash, cyan and magenta in them, and a little turbulence in the air (a faint, slow bending,
  far less than the far haze's).
- The storm grows wilder: faster turning, more bolts, more discharges.

### E8. Particles (`aetheris.endParticles`)

Client only, made from the game's own particle types as `VoidParticles` makes the portal's, within about 32 blocks of
the player, a set number a tick at most:

- ancient dust, fine and slow, everywhere;
- drifting energy sparks and floating motes, violet, cyan and white;
- during the fight, sparks drawn up towards the storm.

## Comfort and safety

Built in from the first step, not added later:

- **Flashes follow the game's "Hide Lightning Flashes" option.** With it on, the storm still glows and its bolts are
  drawn, but nothing flashes over the island or the screen.
- **Distortion follows the game's "Distortion Effects" slider:** the far haze's bending and shimmer, and the fight's
  turbulence, are scaled by it, and gone at 0.
- **No more than about two flashes a second,** each brightening over a few frames, not in one.
- **The view never rolls or sways.** All the disorientation is in the light and the air, never in the camera.

## Cost

The End is a cheap frame: little terrain, and the sun's rays and maps idle until E5 borrows them. Against the target of
the whole frame at 3840x2160 at 200 fps (5 ms), measured, not guessed:

| Part | Budget at 3840x2160 |
|---|---|
| The storm, at reduced size, steadied | about 0.35 ms |
| The air (haze, dust, fight's fog), at half size | about 0.25 ms |
| The far haze | about 0.1 ms |
| Flashes' shadows | only during a flash, in the sun's own idle share |
| Grade | nothing extra: it goes into the existing pass |
| **All of it** | **0.8 ms or less** |

## Places to test

An End test world (a pristine copy, as for the street of lights), with marked places:

- the main island at ground level, and from the top of a pillar;
- the main island during a dragon fight, and after the dragon is dead;
- an outer island from 300 blocks or more away, and on the way to it;
- looking down into the void from an island's edge;
- an End portal and an End gateway, to show they are as before;
- with Hide Lightning Flashes on, and with Distortion Effects at 0.

`tools/bench/check.ps1` gains these places, with the game's clock held still (`aetheris.devClock`). The storm and
flashes need a seed of their own held still too, so stills can be compared.

## Order, in batches

Each step is one batch, with one commit per item and one test at its end. The owner looks at every picture batch.
E2's groundwork (the air without the sun) is built once, with whichever of N3 and E2 comes first.

| Step | What | The one test |
|---|---|---|
| E1 | Light from nowhere, and the grade | The owner looks: the main island and an outer island. Stills with the setting off match today's; the portal and gateway match with it on |
| E2 | The air | The owner looks at all the places |
| E3 | The sky | The owner looks, all round and straight up and down |
| E4 | The storm | The owner looks from the island and from far off |
| E5 | Flashes and the pillars | The owner looks, with ray tracing on and off, and with Hide Lightning Flashes on |
| E6 | Haze over distant islands | The owner looks, flying towards an outer island |
| E7, E8 | The fight and particles, then all of it tuned together | The owner fights the dragon; the bench figures at native against the budget |

## Decisions for the owner

Each with the recommendation. **Answered by the owner, 2026-12-03:** 1, as recommended (the storm settles into
a slower, brooding one after the dragon dies, and returns to full fury if it is summoned again). 2, as recommended (far
terrain kept in the End; `KEEP_WITHOUT_SKY` one switch per dimension). 3, as recommended (flashes cast shadows,
measured). 4, thunder **with the storm**, timed to the flashes, as part of this work (the game's own thunder sounds
first).

1. **After the dragon is dead.** Recommended: the storm stays for ever but settles into a slower, brooding one, and
   comes back to full fury if the dragon is summoned again. The other way: it clears once the dragon is dead.
2. **Far terrain in the End.** Recommended: kept for the End, so outer islands are seen far off for E6's haze to hide.
   That turns `KEEP_WITHOUT_SKY` from one switch for both no-sky dimensions into one for each, and the Nether is decided
   on its own.
3. **Shadows from flashes.** Recommended: yes, since they are what make the pillars come out of the dark; measured. The
   cheaper way: flashes that light without shadows.
4. **Thunder.** Sound is not in the brief. Flashes without thunder may feel empty; if wanted, it is an item of its own,
   later.
