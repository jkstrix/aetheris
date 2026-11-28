# Phase 3, step 1: sunlight, materials and parallax relief

Status: built and run with the reference pack on an RTX 5090. Brought forward from phase 3 after the project owner compared the engine's flat picture with the pack's promotional screenshots. Judged so far only from the developer's own captures (854×480 window); not yet checked by the project owner.

## What exists

| Area | Where | Notes |
|---|---|---|
| Vertex | `mesh.TerrainVertex`, `mesh.QuadWriter` | 28 bytes (was 24). Each vertex also carries the atlas coordinates of its quad's opposite corner, so the shader knows which part of the atlas the quad shows |
| Sun and moon | `integration.SkyLight` | Direction from the game's sun angle, tilted slightly off the east-west line; colour and strength from height above the horizon and the weather; the moon takes over at night; no strength in dimensions without a sky |
| Frame uniforms | `TerrainRenderer`, `lib/terrain_frame.glsl` | 368 bytes: light direction and colour added, and a flag for the lighting switch |
| Parallax relief | `terrain/gbuffer.frag` | The height in the normal map's alpha is followed along the line of sight: 32 steps and 5 halvings, a quarter of a block deep, repeating within the quad's own texture, fading out between 29 and 48 blocks. Textures with no height cost one extra sample |
| Relief shadow | `terrain/gbuffer.frag` | From the point found, 16 steps back towards the sun; stored in the light layer's fourth channel, along with whether the face is turned to the sun at all |
| Lighting | `terrain/resolve.frag` | Sun: even scattering plus a GGX highlight, from LabPBR smoothness and reflectance. Light from all round: the game's lightmap, with the sky's share halved. Emission. A film-like curve fits the result to the screen; the game's fog is applied last |
| Switch | F7 | Between this lighting and shading exactly as vanilla does. With it off, parallax is off too and the picture is the vanilla-matching one of earlier steps |
| Capture tool | `DevScreenshots`, `build.gradle` | `-PdevTime=3000` sets the time of day; `-PdevShowcase` builds a wall of sample blocks on the surface and stands the player before it. Both work with or without `-PdevShots` |

## Stand-ins, to be replaced

- **No cast shadows.** The sun reaches a surface in proportion to the game's sky light there (full only at sky light 15, none at 11 and below). Overhangs dim it gradually; a block does not shadow the ground beside it. Replaced within the shadow map's reach by step 2 (03-lighting-step2-shadows.md).
- **Metals have nothing to reflect.** A metal is lit as though it scattered 60% of its own colour. Gold reads as pale yellow, not as gold. Fixed when reflections are built.
- **Only solid and cutout terrain is lit this way.** Water, glass, entities, block entities, the hand and particles are still drawn and lit by the game, so they sit a little oddly beside it, most of all in shade and at night.
- **Exposure is a fixed number** (`EXPOSURE` in `resolve.frag`), chosen by eye from one scene.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None |
| Relief | Captures of furnace, bookshelf, bricks, planks | Furnace mouths and shelves are recessed, bricks stand out from mortar, plank gaps are shadowed |
| Normal maps lean the right way | Same captures, sun from the upper east | Raised edges are bright on the sun's side and dark on the other. Judged by eye at low resolution; not a measurement |
| Cave view | Capture underground | Lit by the game's light levels only, as intended; a little darker than vanilla |
| Cost | Stage timings in the showcase view | First draw pass 0.020 ms GPU in the cave, 0.07 ms with the relief wall filling much of the view, at 854×480. Not measured at 3840×2160 |

**Not verified:** frame cost at the owner's resolution; night, dusk and rain; the Nether and the End; relief on rotated or mirrored textures other than those in the showcase; relief at the edges of partial faces (slabs, stairs), where repeating within the quad may show the wrong texels; the F7 switch's picture against vanilla (unchanged code path, but not re-compared after the vertex grew); the last change to the metal stand-in (85% to 60%) was not re-captured.

## Things got wrong on the way

- The first lighting made metals black-brown (no scattering and nothing to reflect), and the first fix turned gold green, because the stand-in colour was multiplied by the share of light a metal does not reflect. Both were seen in captures and corrected.

## Technical debt introduced

- The vertex grew by four bytes (about 17% more terrain memory) for parallax alone.
- Parallax does not change the depth buffer, so anything drawn later meets the flat face, not the relief.
- The dev capture's showcase changes the world it is run in.

## Addendum: the video settings screen

Asked for by the project owner while this step was being checked, and built straight after it.

- `integration.WorldRenderVideoScreen` replaces the game's Video Settings screen as it opens (`ScreenEvent.Opening`), except when the game's screen is asked for from WorldRender's own or returns from its graphics-mode warning.
- New settings in `worldrender-client.toml`: `engineLighting`, `parallax`, `parallaxShadows`, `parallaxDepth` (10 to 200%). They are read every frame, so they apply at once. F7 now changes `engineLighting` and is remembered between runs.
- Shadows, reflections, atmosphere, ray tracing, upscaling (DLSS) and frame generation are listed greyed out as "Not built yet".
- Verified: a dev capture (`-PdevSettings`) asks for the game's screen and logs and pictures what opens; it was WorldRender's, laid out correctly at 854×480. **Not verified:** that each control changes what it should (no control was operated in the capture), the lower half of the list, the resolution control, and the screen at other GUI scales.
