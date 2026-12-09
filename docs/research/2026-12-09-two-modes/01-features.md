# 1. The features, and what each does without rays

Part of the [two modes research](README.md), 2026-12-09. Paths: Java is under
`src/main/java/com/comedymonkey/aetheris/`, shaders under `src/main/resources/assets/aetheris/shaders/`.

## Reading the tables

**API** says where the feature runs today: GL (OpenGL), VK (Vulkan), or both.

**Without rays** is one of:

- **Same**: the feature never used rays. It is identical with ray tracing off.
- **Fallback**: there is a second, ray-free way of doing it, already built. The note says how it differs.
- **Gone**: the feature exists only with rays. With them off nothing is drawn in its place.

**On a Mac** is the port to OpenGL 4.1, from [02](02-opengl-4.1-census.md): **rote** (mechanical changes),
**rework** (a second code path), or **no** (cannot be had).

## 1.1 The owner's three priorities

| Priority | Where it is today | Without rays | On a Mac |
|---|---|---|---|
| **Coloured lights** | The 63 nearest lamps as real lights with place, colour and direction (`terrain/ChosenLights`, `LampRecords`, `lib/lamps.glsl`, `lib/lighting.glsl`); far lamps out to 256 blocks (`terrain/FarLamps`); held, item, creature and glow-texture lights; Veil's and Flight Goggles' lights through the bridge (`compat/veil/VeilLights`, `terrain/AddedLights`) | Same. The light and its colour are OpenGL. Only the *shadows* of lamps change: the nearest 4 (up to 8) cast drawn shadows, the rest are stopped by a guess from the game's light level, where rays shadow all 63 | Rote: the lamps are textures and uniform arrays the CPU fills, no storage buffers |
| **Emissives** | Glowing textures (`material/TextureGlow`, `GlowSheet`), their light on the texture itself and as lamps (`integration/terrain/TextureLights`), glowing items, armour and creatures (`integration/ItemGlow`, `ArmourGlow`, `GlowLayer`, `GlowMarks`), bloom (`terrain/PostChain`, `bloom/*`) | Same | Rote: fragment passes |
| **PBR** | labPBR normal and specular atlases built on the CPU (`integration/material/McPbrAtlases`, `material/PbrAtlases`), the built-in SPBR pack, parallax relief and its self-shadow (`terrain/gbuffer.frag`) | Same | Rote, with one line to look at on hardware (`dFdxFine` in `gbuffer.frag:238` has no 4.10 form) |

One thing under "coloured lights" does need rays: **sunlight and lamplight coloured by stained glass**. See 1.3.

## 1.2 Geometry, the G-buffer and materials

| Feature | Code | API | Without rays | On a Mac |
|---|---|---|---|---|
| Own terrain mesher and streaming | `terrain/TerrainStreamer`, `mesh/*`, `gfx/buffers/GeometryArena` | GL | Same | Rote (the upload ring is reworked) |
| GPU culling, depth pyramid, multi-draw | `TerrainRenderer.drawOpaque`, `CulledLists`, `SectionTable`; `cull/sections.comp`, `cull/pyramid.comp` | GL | Same | **Rework**: culling moves to the CPU, draws are listed by the CPU |
| G-buffer and deferred resolve | `GbufferTargets`; `terrain/gbuffer.*`, `terrain/resolve.frag` | GL | Same | Rote, with a sampler budget (24 declared, 16 allowed) |
| Blended terrain (water, glass, ice) | `terrain/forward.*` | GL | Same | Rote, with a sampler budget (23 declared) |
| PBR atlases, relief, relief shadows | see 1.1 | GL | Same | Rote |
| Signs' prepared text | `terrain/PreparedText`, `integration/SignTexts`; `text/prepared.*` | GL | Same | Rework, small |
| Moving structures (Sable, Create) | `terrain/MovingStructures`, `StructureBook`; `structure/*.vert` | GL, and given to the rays | Fallback: drawn into the sun's shadow maps and the lamps' shadow pictures | Rote |
| Flywheel parts in the G-buffer | `compat/flywheel/*`, `terrain/PartCulling`, `PartOcclusion`; `cull/parts.comp` | GL | Same | Rework, small (see [04](04-host-and-other-mods.md)) |

## 1.3 Sun, moon and shadows

| Feature | Code | API | Without rays | On a Mac |
|---|---|---|---|---|
| Sun and moon shadows on solid terrain | Drawn: `terrain/SunShadowMaps`, `terrain/shadow.*`. Traced: `terrain/FrameRays`, `trace/TracedSun`, `vk/traced_light.comp` | GL drawn, VK traced | **Fallback**: two cascaded shadow maps (96 blocks, 4096 texels by default). Harder edges bound by the map's resolution; no soft penumbra. Branch at `lib/lighting.glsl:382` | Rework, follows the terrain path |
| Shadows received by water, glass, entities, the hand | `forward.frag:317-335`, `foreign/light.frag:194-206`, `lib/late_rays.glsl` | GL, VK for late rays | Fallback: they read the drawn maps | Rote |
| **Mob and player shadows of true shape** | `integration/EntityCapture`, `ShapeWriter` | VK | **Gone.** The game's round patch is drawn instead. The drawn entity shadow map was taken out on purpose (it broke under Veil): `AetherisClient.java:381-387` | No, unless rebuilt (plan, stage 5) |
| Block entity shadows (chests, signs, beds) | `integration/BlockEntityCapture` | VK | **Gone** (`BlockEntityCapture.java:238`) | No, unless rebuilt |
| Flywheel parts' shadows (shafts, cogs, belts) | `compat/flywheel/*`, `SunTracer.setParts` | VK | **Gone**; recorded as not done for the drawn maps (`docs/phases/13-create-and-sub-levels.md:161`) | No, unless rebuilt |
| Far terrain's shadows | `far/render/FarShadowMap`, `far/shadow.*`; traced `far/render/FarRays` | GL drawn, VK traced | Fallback: far terrain's own shadow map | Rote |
| **Light coloured by stained glass** | `vk/traced_light.comp`, `trace/denoise.frag`, `lighting.glsl` `tracedSunTint` | VK and GL | **Gone.** Blended quads are not in the shadow maps, so stained glass neither shades nor colours light (`lighting.glsl:110`) | No, unless rebuilt (the best candidate: plan, stage 5) |
| Light bent by glass | `SunTracer.setBentLight` | VK | **Gone** | No |

## 1.4 Lamps

| Feature | Code | API | Without rays | On a Mac |
|---|---|---|---|---|
| The 63 chosen lamps | see 1.1 | GL | Same | Rote |
| Lamp shadows | Drawn: `ChosenLights.drawShadows`, `TerrainRenderer.drawLampShadows`. Traced: steadied by `trace/lamps.comp` | GL drawn, VK traced | **Fallback**: cube shadow pictures for the nearest 0 to 8 lamps (setting Lamp Shadows, default 4); the others use a guess from the game's light level (`lighting.glsl:814, 861`) | Rework, follows the terrain path |
| Far lamps | `terrain/FarLamps` | GL | Same (never traced) | Rote |
| Held light, item lights, creature lights, glow-texture lights | `AetherisClient.heldLight`, `integration/ItemLights`, `CreatureLights`, `GlowLights` | GL | Same | Rote |
| Lamp light in the air | `sky/volumetric.frag` | GL | Fallback: shaded by the shadow pictures for the pictured lamps, else by the game's light level | Rote |
| Resampled lamps, faint lamps, halved lamp rays | `trace/ResampledLamps`, `LampKeeping` | VK | Gone (they are ray budgets, with nothing to budget) | No; not needed |

## 1.5 Indirect light and reflections

| Feature | Code | API | Without rays | On a Mac |
|---|---|---|---|---|
| **Bounced sunlight** | `vk/traced_light.comp`, `trace/bounce.frag` | VK and GL | **Gone.** Shade is lit by sky fill and the game's block light only (`lighting.glsl:96, 1027-1033`) | No, unless rebuilt (plan, stage 5) |
| Reflections on smooth blocks and water | Drawn: `lib/reflection.glsl` (marches last frame's picture). Traced: `trace/mirror.comp`, `trace/water.frag` | GL, VK traced | **Fallback**: screen-space. Shows only what was on screen; a stand-in elsewhere (`resolve.frag:459`, `forward.frag:356`) | Rote |
| Glass and ice mirrors | `terrain/GlassMirrors`, `trace/seethrough.frag`, `trace/late.comp` | VK and GL | Fallback, and a weak one: the screen search "found pieces of the wrong things there once the pack made glass smooth" (`GlassMirrors` javadoc) | Rote, but the look needs work |
| Mobs and block entities in reflections | `EntityCapture`, `terrain/ShapeLooks` | VK | Gone as such; screen-space shows them only where they are on screen | No |
| Lava with its moving look in mirrors | `SunTracer.setLava` | VK | Gone as such | No |

## 1.6 Water, lava, sky, air and the dimensions

All OpenGL, all the same without rays.

| Feature | Code | On a Mac |
|---|---|---|
| Water waves, living water (flow, turbulence, waterfall faces, flow refraction and highlights, impacts) | `lib/water.glsl`, `lib/living_water.glsl`, `integration/terrain/LivingWater`, `WaterFlow` | Rote |
| Ripple simulation | `terrain/WaterRipples`; `water/ripples.comp` | Rote: the compute step becomes a fragment pass with two outputs |
| Foam | `terrain/WaterFoam`; `water/foam.comp` | Rote, likewise |
| Spray, mist, splashes, items sitting in water | `integration/terrain/WaterfallSpray`, `WaterContact` (the game's particles) | Nothing to port |
| Water bed, underwater colouring | `lib/water_bed.glsl`, `lib/look.glsl` | Rote |
| Lava's look, lava falls, heat shimmer | `lib/lava.glsl`, `integration/terrain/LavaFalls`, `terrain/Bending` | Rote |
| Sky, sun, moon, stars, aurora | `sky/sky.frag`, `terrain/SkyModel` | Rote |
| Clouds and cloud shadows | `sky/clouds.frag`, `lib/clouds.glsl` | Rote |
| Light in the air (shafts) | `sky/volumetric.frag`, `sky/air_over.frag` | Rote |
| Nether atmosphere, heat volume, tall falls | `terrain/NetherAtmosphere`, `HeatVolume`; `nether/heat.comp` | Rote: the heat step becomes a fragment pass |
| End atmosphere, storm, far haze | `terrain/EndAtmosphere`, `EndStorm`; `end/far_haze.frag` | Rote |
| Far terrain (the engine's own) | `far/render/*`, `far/store/*`, `integration/far/*`; `far/terrain.*` | Rework, moderate (its mesh is read from a storage buffer) |

No caustics were found in any shader.

## 1.7 Post, upscaling and presenting

| Feature | Code | API | Without Vulkan | On a Mac |
|---|---|---|---|---|
| Entity and hand relight | `PostChain.relightForeign`, `integration/HandRelight`; `foreign/*.frag` | GL | Same | Rote, with a sampler budget (20 declared) |
| Bloom | `PostChain.drawBloom`; `bloom/*` | GL | Same | Rote |
| The look and its table | `terrain/LookTable`; `lib/look.glsl` | GL | Same | Rote |
| Automatic exposure | `exposure/ExposureMeter`; `exposure/*.comp` | GL | Same | Rework, small (the histogram is made another way) |
| Motion blur | `blur/MotionBlur`; `blur/*.frag` | GL | Same | Rote |
| The portal crossing | `crossing/*`; `crossing/crossing.frag` | GL | Same | Rote |
| Render scale, jitter, motion vectors | `integration/RenderSize`, `upscale/Jitter` | GL | Same | Rote |
| The engine's own temporal upscaler | `upscale/Upscaler`; `upscale/temporal.frag` | GL | Same. It is the fallback when DLSS cannot start | Rote. It is the Mac's upscaler |
| Target frame rate | `upscale/FrameRateTarget` | GL | Same | Rote |
| DLSS and DLAA | `dlss/*`, `integration/DlssUpscaling` | VK | **Gone.** Windows, 64-bit, NVIDIA RTX only | No |
| Ray Reconstruction | `dlss/RayReconstruction` | VK | Gone; needs the rays too | No |
| Frame generation and frame pacing | `dlss/FrameGeneration`, `present/*` | VK | Gone | No |
| Presenting through Vulkan | `present/VulkanPresenter` | VK | The game's own swap, as vanilla | No; not needed |
| The denoiser choice | `terrain/SharedSteadying` | GL | Gone (it steadies the rays' answers) | No; not needed |
| HUD, menus, the settings screen, the menu panorama | `integration/hud/*`, `integration/menus/*`, `integration/settings/*` | The game's GUI | Same. They have their own switches and work with the engine off | Should work on a Mac today |

## 1.8 What the picture loses with rays off

Put together from the tables:

- Sun shadows are drawn maps, not soft traced shadows.
- Mobs and players have the game's round patch for a shadow.
- Chests, signs, beds and Create's moving parts cast no shadow.
- Only the nearest 4 lamps (up to 8) cast shadows.
- No bounced light: shade is flatter and takes no colour from sunlit walls.
- Stained glass neither shades nor colours light.
- Reflections show only what is on screen, and glass mirrors badly.
- No DLSS, Ray Reconstruction or frame generation.

Measured on the owner's RTX 5090 at 3840 by 2160, ray tracing off against on: 6.09 against 11.16 ms of GPU time, 164
against 90 fps (`docs/engineering-work-list.md:936-960`). The ray-free frame is roughly half the cost.

## 1.9 "Ray tracing switchable, look preserved"

The rule as the code keeps it: with tracing off, the picture is what it was before each traced feature existed. It is
held by structure (`terrain/SunTracer`: "with none set, nothing changes"; the shaders' untraced defaults in
`lighting.glsl:96-135`) and by tests that hold shader text.

It is **not** a rule that the ray-free picture imitates the traced one, and nothing tries to. Three things follow for
an OpenGL mode:

1. The ray-free path is the engine's first pipeline, still whole. `terrain/RendererFrameTest` runs whole frames with no
   tracer; `integration/TracerSwitchTest` covers a machine with no Vulkan at all.
2. Every look approved since ray tracing landed was judged with rays on. The ray-free picture of the newer work (glass,
   soft reflections on rough blocks, living water's reflections) has had far less of the owner's eye. This is inferred
   from the defaults, not recorded anywhere.
3. No document compares traced and ray-free stills side by side. An OpenGL mode should start with that comparison.

## 1.10 Surprises for the two-mode idea

1. **A first launch with no Vulkan suggests Vanilla.** The card's name comes only from the Vulkan probe
   (`settings/ConfigStore.java:279-285`); with no name the suggestion is vanilla
   (`settings/CardSuggestions.java:248-250`). Elsewhere the suggestion screen is skipped for an unknown card
   (`SuggestionScreen.java:50`). Either way, on a Mac the card is unknown and the rules that go by its memory never run.
2. **Mob Shadows does nothing without rays** but is gated only on Shadows (`SettingsModel.java:373`).
3. **Lamp Shadows is greyed while tracing** and is the live control without it (`SettingsModel.java:377-378`).
4. **Shaders that only serve the rays are compiled at start regardless**: eight in `trace/` and
   `upscale/dlss_pack.frag` (`FrameRays` constructor, lines 352-371; `Upscaler.java:123`). They must be made lazy or
   left out of an OpenGL mode.
5. **The defaults assume rays**: `tracedShadows`, `tracedReflections`, `tracedFarTerrain`, `tracedBounce`,
   `tracedRefraction`, `glassMirrors` and `flywheelShadows` are all on.
6. **Settings to hide in an OpenGL mode**: the whole Ray Tracing section; the Ray traced choice of Reflections; the Ray
   traced quality preset; DLSS in the Upscaler row; Frame Generation; Ray Reconstruction; Mob Shadows;
   `presentThroughVulkan`. Most are greyed today by `canTrace` and `card().dlss()`; none is hidden.

## What was read, inferred and not reached

**Read**: `core/EngineController`, `Engine`, `SelfChecks`; `integration/McHost`, `TracerSwitch`, `VulkanDevices`,
`AetherisConfig`, `AetherisClient` (tracer and entity parts); `settings/SettingsModel`, `QualityPresets`,
`CardSuggestions`, `Card`; `terrain/RendererSettings`, `SunTracer`, `GlassMirrors`, `SharedSteadying`, `RawRays`,
`FrameRays` (constructor and switches), parts of `TerrainRenderer`; `gfx/vk/VulkanProbe`; the branches of
`lib/lighting.glsl`; the head of every shader in `trace/` and `vk/`.

**From class documentation only**: `SunShadowMaps`, `ChosenLights`, `FarLamps`, `PostChain`, `WaterRipples`,
`WaterFoam`, `HeatVolume`, the atmospheres, `PartCulling`, `LookTable`, `MovingStructures`, `far/render`, `Upscaler`,
`MotionBlur`, `ExposureMeter`, the glow classes, HUD and menus.

**Not reached**: `Setting.java` and `SettingsScreen.java` (whether a row can be hidden, not only greyed); the phase
reports beyond searches. No game was run; every statement about the picture is from code and documents.
