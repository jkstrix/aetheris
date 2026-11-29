# Phase 3, step 8: shore-aware waves, lava and entity lighting from light sources, and the cost at 3840×2160

Status: built and run on an RTX 5090 with the reference pack on the morning of 2026-11-29. Judged from developer captures. **Not yet seen by the project owner.**

The owner had asked for work to continue through the night; four steps were done in about forty minutes and work then stopped, on the grounds that the next item (the sky) needed the owner. Most of what remained did not. This step is the part of it done the next morning.

## What was built

| Area | Where | Notes |
|---|---|---|
| Waves that know the shore | `integration.terrain.ShoreDistance`, `QuadSink.shore`, `lib/water.glsl` `waterSwellSize`, `terrain/forward.vert` | While a section is meshed, each corner of its water is given its distance from the nearest place at that height that is not water, up to 8 blocks, in the vertex's material number (unused until now). The swell is a third of its unit size at the shore, where it must stay under the top of the block, and two and a half times it seven blocks out, where the rollers stand about two thirds of a block high. The water is back at its proper level: it no longer has to roll only downward |
| Lava | `McTerrainSource` | The surface of a light-giving fluid is a light source, one block in four |
| Entities and light sources | `foreign/light.frag` | Entities and block entities are lit by light sources' direction and by a carried light, as terrain is. Not the hand |
| The reflection search, cheaper | `lib/reflection.glsl`, `View.depthScale` | A stored depth is turned into a distance with two numbers from the game's projection, where the whole view was being undone at every step. Nothing is searched for beyond 96 blocks |
| Entity shadows, cheaper | `entityShadow` in `lib/lighting.glsl` | Four readings of the entity map, where sixteen were taken |
| Dev capture | `-PdevWater`, `-PdevSize=3840x2160` | A viewpoint over the nearest open water; the window at a given size |

## Cost at 3840×2160

Every earlier figure was taken in an 854×480 window. In the showcase view, afternoon, 5 light sources:

| | Frames a second | Whole frame, ms | Terrain passes, GPU ms |
|---|---|---|---|
| Vanilla | 918 to 960 | 1.0 to 1.2 | |
| Engine, as left overnight | 447 | 2.23 | 1.80 |
| Engine, after this step | 564 | 1.79 | 1.34 |

Where the engine's GPU time goes after this step, in ms: relief pass 0.42, lighting pass 0.39, water and glass 0.29 (it was 0.68), depth pyramid 0.11, relighting entities 0.10, everything else under 0.02 each. The engine is still about 0.6 ms a frame slower than vanilla at this size, in a view with little on screen.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Waves | Capture low over open water towards the morning sun | A rolling swell, higher away from the shore; a path of glitter under the sun; the far hillside mirrored in the water |
| Reflection search and entity shadows unchanged by being made cheaper | Their layer views before and after | The same |
| No GL errors | Dev client | None |

**Not verified:** the waves in motion, at the shoreline, and where still water meets flowing; lava's light (no lava was in view); entities under torchlight (the capture ran, nothing was compared); cost with many lights, many entities or a wide landscape.

## The light grid

Asked whether the 64-light limit mattered, the first thing done was to measure it, with made-up lights ringed round the player (`-PdevFakeLights`, through a new `TerrainRenderer.setExtraLights`, which is also how lights from outside the terrain, such as Veil's, will come in).

| At 3840×2160, showcase at night | Frames a second | Lighting pass, GPU ms | Water and glass | Relighting entities |
|---|---|---|---|---|
| 5 lights, every pixel through every light | 564 | 0.36 | 0.30 | 0.10 |
| 63 lights, every pixel through every light | 269 | 1.40 | 0.88 | 0.23 |
| 63 lights, sorted into a grid | 537 | 0.41 | 0.30 | 0.11 |
| 5 lights, sorted into a grid | 529 | 0.43 | 0.29 | 0.12 |

The grid (`TerrainRenderer.sortLightsIntoCells`, read in `directBlockLight`): the space round the camera in cells of 4 blocks, 32 by 16 by 32 of them, each listing the eight lights strongest in it, kept in a small texture and rebuilt when the lights are chosen again. A pixel looks at its cell's eight and a carried light, however many lights there are.

A measurement taken before the grid was built, meant to compare 5 lights with 63, compared 5 with 5: the patch that added the made-up lights had failed on one line and the run went ahead without them. It was caught from the log line that counts lights in use.

Not verified: a cell that more than eight lights reach drops the weakest, and whether the join between such cells shows. The list of lights itself is still 63 long; the grid makes a longer one affordable, and lengthening it means moving the lights out of the fixed part of the frame's uniforms.

## Shadows from a carried light

A light in the hand now has shadow pictures of its own, in the last of the eight places in the light-shadow texture (so seven are left for light-giving blocks). They are drawn again when the player has moved a fifth of a block or the terrain has changed, and the light is taken to be where it was when they were drawn, so light and shadow agree. A fifth of its light is treated as having bounced about and is left in shadow.

Verified: it runs without error with a torch in hand, and its layer view is white wherever the torch reaches. That is what is expected and also proves little: seen from where the light is, nothing is in its shadow. **Whether the shadows look right has not been seen**, and needs someone to hold a torch and look at the shadow of a post from the side (third person, or a quick step sideways). The cost of redrawing six pictures on every frame the player moves was not measured.

## Unit tests, and a fault they found

An agent wrote 33 tests in four new files (`terrain/LightSourcesTest`, `terrain/LightChoosingTest`, `mesh/OppositeUvTest`, `diag/FrameSegmentsTest`); the suite passes. One of them found a fault: `TerrainStreamer.clear()` left behind the light sources of a section that has lights and no geometry (an invisible light block), because it released only sections with a mesh. Fixed. `LightChoosingTest` reads the frame uniforms at fixed offsets, so it must be changed with them.

## Designs written by agents, for the owner to read

- `docs/architecture/11-sky-and-atmosphere.md`: the engine's own sky with Distant Horizons present. It confirms from DH's source that DH's far terrain is copied onto the frame as colour only, with no depth, at the start of the solid layer, so a sky painted over "empty" pixels after that would erase it; and recommends drawing the engine's sky where vanilla draws its own, before terrain and before DH. It also raises a question about the engine as it is today: which of the two mods' hooks runs first at the start of the solid layer is not decided by either, and if the engine's runs first, DH's copy would land on top of the engine's terrain. That needs a run with DH installed.
- The bridge to Flight Goggles Compat's Veil lights: still being written when this was recorded.

## Still on the list

- More than 63 light sources at once (see the light grid above).
- The engine's own sky and clouds, which needs the Distant Horizons side read first.
- Boats and swimmers do not rise and fall with the swell.
