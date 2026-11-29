# Phase 3, step 3: water and glass in the engine's lighting

Status: built and run on an RTX 5090 with the reference pack. Judged from one developer capture (854×480, morning sun, a pool and three glass blocks); not yet checked by the project owner.

Until this step blended terrain was shaded as the game shades it, so water and glass sat oddly beside sunlit terrain and took no shadows.

## What exists

| Area | Where | Notes |
|---|---|---|
| Shared lighting | `lib/lighting.glsl` | The sun, shadow maps, materials and screen fitting, moved out of `terrain/resolve.frag` so both passes use the same code. `surfaceLight` returns what a surface scatters and, apart, its highlight |
| Blended pass | `terrain/forward.vert`, `.frag` | Lit by the engine when its lighting is on: sun and shadows, the pack's normal and specular maps for glass, and for water a fixed material (smooth, reflecting 2% straight on) |
| Sky reflection | `terrain/forward.frag` | Strengthens as the surface is seen edge-on (Schlick's fresnel), fades with roughness and where the game's sky light is low. The sky is taken to be the fog colour: a stand-in until the engine draws reflections |
| Opacity | same | A surface is as opaque as its own colour and its mirroring together make it, so a highlight or the sky's reflection covers what is behind clear water |
| Showcase | `DevScreenshots` | The dev scene gained a pool and glass blocks |

With the engine's lighting switched off (F7), the blended pass shades as vanilla does, as before.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None |
| Water and glass take the sun | Capture against vanilla from the same spot | Water is brighter in sun and more reflective towards its far edge; glass is lit to match the terrain beside it |
| Solid terrain unchanged by moving the lighting code | Same capture | Looks as it did; not compared pixel for pixel |
| Cost | Stage timings | Blended stage 0.083 ms CPU, 0.020 ms GPU: no measurable change from before |

**Not verified:** shadows falling on water and glass (none fell on them in the capture); water seen from below; night; the vanilla-shading path of the blended pass against vanilla after the vertex shader was rewritten; flowing water and lava (lava is solid terrain and gives off no light of its own in the engine yet, unless the pack marks it).

## Known gaps

- Water is flat: no waves, no refraction, no real reflection of terrain or sky detail.
- Glass and water cast no shadows and do not tint the light passing through them.
- Entities, block entities, the hand, particles and clouds are still drawn and lit by the game.
