# Veil lights in the engine's lighting

Date: 2026-11-30. Item E4 (`docs/open-items.md`); phase plan row "9 Flight Goggles Compat" (`docs/architecture/10-phase-plan.md`).
Built and unit-tested; **not run in the game**. Nothing here has been seen on screen, with or without Veil installed:
see "To be looked at in game" at the end. The design started from `docs/architecture/07-flight-goggles-compat-lighting.md`
and the proposal in `docs/architecture/12-veil-lights-bridge.md`; where this differs from them, it says so below.

## What was built

1. **Veil's lights are read every frame** (`compat/veil/VeilLights.java`). In the solid pass, before the engine chooses
   its lights, every point light and every area light Veil's light renderer holds is read: position, radius, colour,
   brightness, occlusion flag, and for an area light its orientation, angle and distance. Lights from any mod are taken;
   Veil lights carry no owner. Flight Goggles Compat writes its lamps' values in `RenderFrameEvent.Pre`, so the engine
   reads this frame's flicker and warm-up. A list unchanged from the last frame (same numbers, same Veil light objects)
   is not handed over again.
2. **A new kind of light in the engine: the added light** (`terrain/AddedLights.java`,
   `TerrainRenderer.setAddedLights`). It is a light the game's light levels know nothing of, so its light is added to
   what a surface receives, as the carried light's is; the terrain's own lights only give the game's block light a
   direction. Added lights are chosen with the terrain's lights and the other lights from outside, nearest first, into
   the same 63 places and the same 4-block cells, and get shadow pictures (or rays) like the rest.
   They have their own slot, apart from `setExtraLights` (which `-PdevFakeLights` uses), so the two do not overwrite
   each other as document 12 §5.8 expected.
3. **The lighting pass shades them** (`lib/lighting.glsl`, `directBlockLight`), with Veil's own falloff and facing so a
   lamp's pool has the size and shape its maker tuned: strength `(1 − d/r)³`; a point light's face term
   `(max(N·L, 0) + 0.4) / 1.4`; an area light's `((N·L + 1)/2 + 0.4) / 1.4` and its fade with the angle from its way,
   `1 − smoothstep(0, 1, angle / spread)`, as Veil's `area.fsh` has them. Terrain stops the light (rays where traced,
   else the light's shadow pictures if it has a place) unless the light's maker turned occlusion off. It also gives a
   highlight on shiny surfaces, which Veil's does not: that is the engine's look.
4. **Everything the engine lights is lit by them**: solid terrain (resolve pass), blended terrain (water, glass), and
   entities, block entities and whatever else the game and other mods draw (the relight pass, `foreign/light.frag`),
   since all three go through `directBlockLight`.
5. **Veil does not draw a second time a light the engine lit** (`mixin/VeilLightRendererMixin.java`); see below.
6. **Settings** (`AetherisConfig`, the video settings screen, `en_us.json`): `veilLights` (on by default) and
   `veilLightStrength` (10 to 300 %, default 100), next to Entity Lighting.
7. **Build**: Veil 4.3.2 is a compile-only dependency, taken out of Sable 2.0.6's jar from Modrinth's Maven, as Flight
   Goggles Compat's build does (`build.gradle`, task `extractVeil`). It is not packed into either jar and is not on the
   dev runs' or unit tests' classpath, so those run without Veil, as a player without it would.

## How a Veil light becomes an engine light

| Engine | From Veil | Note |
|---|---|---|
| place | `getPosition()` (world, doubles) | an area light: the middle of its rectangle |
| reach | point: `getRadius()`; area: `getDistance()` | both are where Veil's light reaches 0 |
| colour | `colour^2.2 × brightness × strength`, each of red, green, blue | `VeilLightValues.light`; held to 0 to 7.99 |
| shadowed | `isOcclusionEnabled()` | off: no shadow place, rays not read |
| way, spread (area) | the orientation's inverse applied to (0, 0, 1); `getAngle()` held to a full turn | `VeilLightValues.areaWay`, `areaSpread` |

What rides with the seven numbers, in `AddedLights`: the whole part of blue, in steps of 8, holds marks of 128 and up
(a light-giving block's marks are 0 to 126, McTerrainSource), +1 for no shadows, +2 for "Veil also draws this one on
what the game and other mods draw", +4 × the spread in 255ths of a turn (0: all round). For an area light the way is
in the whole parts of red and green, folded onto an octahedron, 255 steps each (about half a degree at worst; tested
under one degree). So the uniform block, the light list and the `w` channel (shadow place) are unchanged.

**Brightness has no exact conversion.** Veil adds `albedo × colour × brightness` to the finished picture; the engine adds
linear light before the picture is fitted to the screen. Taking the colour as linear and the brightness as an amount
of linear light lands between the two cases (on a black surface the engine's glow is somewhat stronger than Veil's; on
a surface already lit by the lamp's own white block light it is somewhat weaker). The strength setting is there to set
the balance by eye; 100 % is a starting value, not a calibrated one.

**What the engine cannot say of an area light**: its rectangle. It is lit as a point at the rectangle's middle, so light
that Veil sends from the rectangle's edges is lost; for a small panel that is little, for a large one it is wrong.
**Directional lights** are not bridged: the engine's lights have a place, and it has its own sun. Veil goes on drawing
them. No mod in the owner's pack is known to make area or directional lights (`12-veil-lights-bridge.md` §2).

## How double lighting is avoided

Veil draws its point and area lights at the tail of `LevelRenderer.renderLevel` (its `PipelineLevelRendererMixin`,
TAIL), adding them on screen wherever its albedo buffer was written: by the game's and other mods' shaders, never by
the engine's terrain. The engine relights those foreign pixels earlier, at the blended terrain pass, before Veil's
pass. So the engine's terrain could never be lit twice, but entities, block entities and Flywheel parts would be: once
by the engine's relight and once more by Veil on top.

Three ways were weighed:

1. *Leave Veil's lights out of the relight* (the proposal in document 12): entities keep Veil's light as today. No change
   to Veil, but entities would not be in the engine's look, its shadows or exposure, which this item asks for.
2. *Stop Veil's light pass while the engine is on* (cancel `drawLights`): breaks Veil for every other use, directional
   lights, lights the engine did not take, other mods' views drawn through Veil.
3. *Take exactly the lights the engine lit out of Veil's list for the main pass.* Chosen.

`VeilLightRendererMixin` injects at the TAIL of `InstancedLightRenderer.prepareLights` (the method that makes the list of
lights Veil will draw this time, for both point and area lights) and removes from that list the lights the engine lit,
and nothing else. A light counts as lit by the engine only when all of these hold: it was among the lights the engine
chose this frame (`TerrainRenderer.addedLightInUse`: not too far, not crowded out, light sources on, engine lighting
on); the engine actually relit the foreign pixels this frame (`TerrainRenderer.foreignRelit`: Entity Lighting on, the
relight not skipped); and it is the stretch of the frame between the engine's blended pass and the hand
(`VeilLights.terrainDrawn` to `VeilLights.close`, called before the hand and at the frame's end); and Veil is not drawing
another mod's view of the world (`VeilLevelPerspectiveRenderer.isRenderingPerspective`). Everything else is drawn by
Veil exactly as before: its directional lights, lights the engine did not take, its first-person pass after the hand
(which lights the hand: the engine's relight of the hand does not use light sources, so the hand still gets the lamp's
colour from Veil and only from Veil), and the whole frame whenever Entity Lighting is off, since Veil is then the only
one lighting those pixels.

Removing lights could leave Veil with none to draw, and Veil then switches its albedo and normal buffers off, which
rebuilds its shaders and has every chunk meshed again; switching back on skips a frame of its lights. To keep that from
happening each time the engine takes or lets go of a light, the engine holds those buffers on under its own name
(`aetheris:veil_lights`) while it is leaving any light out, exactly as Flight Goggles Compat holds them under its own
while any lamp is lit. With Flight Goggles Compat installed the hold changes nothing.

If the mixin is missing or its injection never runs (a later Veil changed the method; the injection is `require = 0` so
the game still starts), `VeilLights` sees that the list was never made through it and marks every light "also drawn by
Veil": the engine still lights terrain with them (Veil cannot reach terrain) and the relight leaves them to Veil
(`sharedLightsFall = false` in `foreign/light.frag`). No pixel is lit twice in either case. This fallback is also what
the first frame after starting does, before Veil has first made its list.

## Keeping Veil optional

- `compat/veil/VeilLights.java` and `VeilLightRendererMixin` are the only classes that name Veil's. `LayeringTest` now
  counts `foundry.` among the other mods' packages, so a Veil class used anywhere outside `integration`, `mixin` and
  `compat` fails the build's tests.
- `AetherisClient` reaches `VeilLights` only through `withVeil`, behind `VEIL = ModList.get().isLoaded("veil")`, and only
  by lambdas (a method reference would be resolved, loading the class, where it is written). A `LinkageError` from a
  Veil that lacks a class is caught there, reported once, and leaves Veil to itself; it never switches the engine off.
  Inside `VeilLights`, any `LinkageError` or `RuntimeException` from Veil's API does the same.
- The mixin is listed in `aetheris.mixins.json` but `AetherisMixinPlugin.shouldApplyMixin` applies it only when the
  loader's mod list (`LoadingModList`, which exists before mixins are applied) has `veil`. It is not in `TARGETS`, so
  the engine does not refuse to start without it.
- With `veilLights` off, the engine switched off, or Veil absent: no light is handed over, nothing is left out of
  Veil's list, the buffers are not held, and the mixin's only effect is a flag set when Veil makes its list.

## Changes to existing behaviour, with the setting off

Two changes in `TerrainRenderer` apply whatever the setting, and are meant to change nothing for the terrain's lights:

- **Choosing again keeps the places and the grid when only colours changed.** The test for "the same lights as last
  time" no longer compares colours, only places, reaches and marks, since neither the shadow places nor the cell grid
  depend on colour. Without this a flickering or warming lamp would have remade the 128 KB light grid every frame. The
  new colours still reach the shaders (they are copied before the early return). For terrain lights a colour changes
  only when a section is meshed again, which already chooses again; the outcome is the same grid.
- **Shadow places skip lights whose maker asked for no shadows** (`assignLightPlaces`). Terrain lights never have that
  mark, so for them the places are given out exactly as before.

## Tests

`./gradlew test`: 357 tests, 0 failures, 2 skipped (the far store's and far serving's measurements, which run only on
request); 336 before. New:

- `AddedLightsTest` (9): a light's place, reach and colour come back as written; the marks; no block's marks (0 to 126)
  read as an added light; the colour held below the marks, also at single precision; lights that are nowhere or reach
  nowhere are refused; a dark light is still written; an area light's way comes back within a degree over 2000 random
  ways and the six axes; the spread in steps.
- `VeilLightValuesTest` (7, plain numbers, no Veil): the colour made linear and scaled; Flight Goggles Compat's dyed
  lamp at full and starting warmth; nothing negative or missing gives light; an area light's way checked against JOML
  for 500 random orientations of any length; Veil's own camera-set area light shines the way the camera looks.
- `LightChoosingTest` (+2): which added lights were chosen, with a light out of range, light sources off, a new list;
  the numbers reach the shaders intact; added and other lights crowd one another out by distance alike.
- `RendererFrameTest` (+3): a light with no shadows takes no shadow place and the next light gets it; an added light's
  colour alone changing remakes neither grid nor shadow pictures and the new colour reaches the shaders; the renderer
  says whether it relit the foreign pixels this frame.

The three shader programs that include `lib/lighting.glsl` (`terrain/resolve.frag`, with and without `FAR_SHADOWS`;
`terrain/forward.frag`; `foreign/light.frag`, with and without `FOREIGN_COPY`) were compiled outside the game with the
shaderc the mod ships, for OpenGL 4.5, through a throwaway test that is not committed: all compile. (A first version
named a variable `shared`, a GLSL keyword; it was renamed before that check.) Compiling is not running: the shader has
not been run on a GPU.

## Risks

- **Nothing seen.** Every part that touches Veil (the read, the mixin, the buffer hold, the order of the engine's blended
  pass against Veil's tail pass) is as the decompiled Veil 4.3.2 says; none of it has run.
- **Mixin order assumptions.** The window relies on Veil's light pass being at the tail of `renderLevel` and its
  first-person pass being after `renderItemInHand`, both read from Veil's source. If another mod renders the world again
  between the engine's blended pass and Veil's tail pass, through Veil's perspective renderer, nothing is affected;
  through some other means, that render would also have Veil leave the engine's lights out.
- **Brightness balance** is uncalibrated (see above). The look on entities may differ from Veil's more than on terrain:
  the relight multiplies the drawn colour by the ratio of the engine's light to the game's, and with rays on it adds its
  own 1.8 to block light, which the added light now shares.
- **Two entries per lamp.** A Flight Goggles Compat lamp is still a light-giving block (white, the terrain's light) and
  now also an added light (its coloured glow), as Veil's design has it: the white light directs the game's light level,
  the glow is added once. They are two of the 63 places and two of a cell's 8. A street of more than about thirty lit
  lamps within 48 blocks fills the list; the farthest drop out, and Veil then draws those again on what others draw
  (the engine does not light terrain with them).
- **Lights left in the list at no strength.** A dark Veil light (a flicker's off frame) stays in the list so that the
  choice and the shadow places do not change at every flicker; it uses a place while dark.
- **Shadowed added lights leak through walls** when they have neither rays nor a shadow place (beyond the nearest
  `lightShadows` lights), as the carried light does. Terrain lights hide this with the game's light level; added lights
  have none to ask.
- **Particles and anything drawn after the engine's blended pass** that writes Veil's albedo lose the light of the lamps
  the engine lit (the engine does not relight them, and Veil leaves the light out). Vanilla particles are lit by the
  lightmap anyway.
- **Other mods' Veil lights without a buffer hold of their own**: the first frame the engine leaves one out, the engine's
  hold turns Veil's buffers on if nothing else had them on, which rebuilds Veil's shaders and remeshes the world once.

## Debt

- The rectangle of an area light (see above).
- The occlusion flag is honoured as "no shadows at all", as Veil does it; a light with shadows off lights through walls,
  as it does in Veil.
- Section 4 and 5 of document 07 (emitter colours for lamps that have no Veil light: contraption lamps, light strips,
  festoons, floodlight spots) are not part of this; those lamps light as plain white terrain lights.

## To be looked at in game

In a pack with Flight Goggles Compat, Veil (Sable) and Aetheris, at night or indoors; F10 switches the engine off and
on; the settings are on the Aetheris video screen beside Entity Lighting.

1. **Without Veil** (the dev `runClient`): the game starts, no `NoClassDefFoundError` naming `foundry/veil`, no log line
   about Veil. The settings are there and do nothing.
2. **With Veil**: no warning "Veil's lights could not be read" or "Veil is installed but its lights could not be reached"
   in the log.
3. **A red-dyed Electric Light on a stone floor, engine on, Veil Lights on**: a red pool on the floor and walls around
   the lens, about nine blocks across for a full lamp at its top step, over the white light. With Veil Lights off it
   must look exactly as it does on `main` today (white light on the terrain, no red).
4. **An armour stand or a mob beside the lamp**: tinted red about as much as with Veil Lights off, not twice as much,
   and in the engine's look (shadows from the sun, same exposure). With Entity Lighting off it must be lit by Veil as
   today, once.
5. **The hand** holding something, next to the lamp: tinted by Veil as today (the engine does not add the lamp to it).
6. **Flicker and warm-up**: cut a lamp's power and let it starve: the red on the ground flickers in step with the lens.
   Power a High-Bay Lamp: its pool starts dim sodium-orange and brightens over about four seconds.
7. **Shadows**: a wall between the lamp and the floor beyond: no red beyond the wall while the lamp is among the nearest
   Shadowed Lights (or with ray tracing). Then turn Flight Goggles Compat's "coloured light shadows" off: the red goes
   through the wall, as it does in Veil.
8. **Veil Light Strength** at 50 and 200: the red pool weaker and stronger, its size the same. F10 to vanilla and back at
   the same spot to compare with Veil's own look; report the value that matches best.
9. **A street of 40 lamps**, walking along it: no lamp near the camera losing its colour; far ones may lose it on the
   terrain (they leave the list), which is expected.
10. **A lamp on an Aeronautics ship**, flying: its red pool follows the ship over the ground. (Flight Goggles Compat's
    own spec lists ships as untried.)
11. **Frame time** with 0 and with 40 lit lamps, Veil Lights on and off: the reading costs a list walk a frame; a
    flickering lamp makes the lights be chosen again every frame (places and grid kept).
