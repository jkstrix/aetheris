# 12 — Veil lights bridge

> Built on 2026-11-30 in a changed form: see `docs/phases/10-veil-lights.md`. The engine also lights entities with Veil's lights, and keeps Veil from drawing those it lit, in place of section 5.5 (b); the light kind rides in the colour's marks (`terrain.AddedLights`), not a negative `w`; area lights are bridged as lights that shine one way. What follows is the proposal as researched.

Researched 2026-11-29. Nothing here has been compiled or run: Veil is not on Aetheris's classpath, and neither Gradle nor the game was started. The proposed source is in [`12-veil-lights-bridge-proposed/VeilLights.java.txt`](12-veil-lights-bridge-proposed/VeilLights.java.txt).

Every claim is marked:

- **[V]** verified: I opened the file and line cited.
- **[I]** inferred: follows from verified source, but depends on something not run or not read.
- **[U]** unknown.

Path prefixes:

| Prefix | Meaning |
|---|---|
| `VEIL/` | `<scratchpad>\analysis\veil\foundry\veil\` (Veil 4.3.2, decompiled) |
| `VEIL-res/` | `<scratchpad>\analysis\veil\assets\veil\pinwheel\` |
| `FGC/` | `E:\Repos\Flight Goggles Compat\` |
| `FGC-src/` | `E:\Repos\Flight Goggles Compat\src\main\java\com\comedymonkey\createaddons\` |
| `WR/` | `E:\Repos\WorldRender\src\main\java\com\comedymonkey\aetheris\` |
| `WR-sh/` | `E:\Repos\WorldRender\src\main\resources\assets\aetheris\shaders\` |

`<scratchpad>` = `C:\Users\bones\AppData\Local\Temp\claude\963e6a0e2d4af93d\7880360a-1f4d-4c73-9d14-b49d5ed7eeea\scratchpad`

Aetheris's working tree was being edited while this was written (`TerrainRenderer.java` and `lighting.glsl` moved by a few lines between two reads). Aetheris line numbers are as last read; the method names are the stable reference.

## 1. Summary

1. The leads were right. The call chain is `VeilRenderSystem.renderer().getLightRenderer().getLights(LightTypeRegistry.POINT.get())`, each element a `LightRenderHandle<PointLightData>`. One correction: `renderer()` returns null until Veil has started, so it needs a null check.
2. Flight Goggles Compat's lamps are real light-giving blocks **and** Veil point lights. The game's block light knows the lamp's white light. The Veil light is a faint coloured glow that Veil adds on top of it.
3. The engine already has each lamp as a terrain light (white, at the block's centre), because the mesher records every block with a light emission. So the white light needs nothing new.
4. The Veil glow should go in as an **added** light (the shader's "carried" kind), not a terrain-kind light. That reproduces what Veil does, and it is the only kind that works for Veil lights that are not blocks (a lamp on a Sable ship, another mod's light).
5. `setExtraLights` cannot say that today: every extra light is treated as a terrain-kind light. It needs an eighth number a light, the kind. The shader needs a matching small change so an added light can be shadowed and can be left out of the entity relight pass.
6. Veil's own pass is left running and untouched. It lights foreign pixels; the engine lights its own terrain. That is the split in [07](07-flight-goggles-compat-lighting.md) §3, and it still holds.

## 2. Verified facts: Veil's light API

Mod id `veil`, version 4.3.2 **[V]** `<scratchpad>\analysis\veil\META-INF\neoforge.mods.toml:7-8`.

| What | Where | Finding |
|---|---|---|
| The renderer | `VEIL/api/client/render/VeilRenderSystem.java:725` | `public static VeilRenderer renderer()` returns the private static field (`:268`). **[V]** |
| When it is null | same, `:802-806` | The field is assigned in `init()`. Before that it is null. **[V]** When `init()` runs relative to the first world frame: **[I]** long before (Veil's own mixin calls `renderer()` unguarded every frame, `VEIL/mixin/pipeline/client/PipelineLevelRendererMixin.java:112`). |
| The light renderer | `VEIL/api/client/render/VeilRenderer.java:184` | `public LightRenderer getLightRenderer()`. **[V]** |
| Listing lights | `VEIL/api/client/render/light/renderer/LightRenderer.java:88-91` | `public <T extends LightData> Collection<? extends LightRenderHandle<T>> getLights(LightTypeRegistry.LightType<? extends T> type)`. Returns `Collections.emptyList()` when no light of that type was ever added. **[V]** |
| The point type | `VEIL/api/client/registry/LightTypeRegistry.java:28` | `public static final Supplier<LightType<PointLightData>> POINT`. Also `DIRECTIONAL` (`:25`) and `AREA` (`:31`). **[V]** |
| A handle | `VEIL/api/client/render/light/renderer/LightRenderHandle.java:6-12` | `T getLightData()`, `void markDirty()`, `boolean isValid()`; extends `NativeResource` (so `free()`). **[V]** |
| Position | `VEIL/api/client/render/light/data/PointLightData.java:28` | `public Vector3dc getPosition()`, world space, doubles. **[V]** |
| Radius | same, `:23` | `public float getRadius()`, in blocks (the shader cuts the light off at that distance, below). **[V]** |
| Occlusion flag | same, `:38` | `public boolean isOcclusionEnabled()`. **[V]** |
| Colour | `VEIL/api/client/render/light/data/LightData.java:24` | `public Color getColor()`; `Color.red()/green()/blue()` are floats (`VEIL/api/client/color/Color.java:160-172`). **[V]** |
| Brightness | `LightData.java:33` | `public float getBrightness()`, default 1. **[V]** |
| Change counter | `LightData.java:20` | `public long getRevision()`, bumped by every setter. **[V]** |
| What reaches the GPU | `PointLightData.java:97-105` | position, `colour × brightness`, radius, occlusion. Colour and brightness are only ever used as their product. **[V]** |
| Area lights | `VEIL/api/client/render/light/data/AreaLightData.java:54-90` | `getPosition()`, `getOrientation()`, `getSize()`, `getAngle()`, `getDistance()`, `isOcclusionEnabled()`. A cone from a rectangle, not a point. **[V]** |

### How Veil shades a point light

`VEIL-res/shaders/program/light/point.fsh` **[V]**:

- `:23-26` a pixel whose albedo alpha is 0 is discarded. This is why the engine's terrain gets nothing from Veil.
- `:36-38` diffuse = `(clamp(N·L, 0, 1) + 0.4) / 1.4`, times `attenuate_no_cusp(distance, radius)`.
- `VEIL-res/shaders/include/light.glsl:43-52` that attenuation is `(1 − distance / radius)³`, 0 at and beyond the radius.
- `:44-46` result = `albedo × L × 0.95 + L × 0.05`, with `L = colour × brightness × diffuse`.

The pass runs at the tail of `LevelRenderer.renderLevel` (`VEIL/mixin/pipeline/client/PipelineLevelRendererMixin.java:115-124`) and is then composited onto the picture **[V]**. That it adds in display space, after the game's own lighting: **[I]** from [analysis 04](../analysis/04-flight-goggles-compat-and-veil-lighting.md), not re-read here.

### Can the list be read from the render thread each frame?

Yes.

- The list is a plain `ArrayList` (`VEIL/api/client/render/light/renderer/InstancedLightRenderer.java:33`) and `getLights()` returns it directly, not a copy (`:201-203`). **[V]**
- `addLight` asserts the render thread (`LightRenderer.java:74`). **[V]**
- A handle's `free()` removes it from the list with no thread check (`InstancedLightRenderer.java:239-242`). **[V]** Flight Goggles Compat frees only from `RenderFrameEvent.Pre` and `LevelEvent.Unload` (`FGC-src/compat/veil/LightGlow.java:151, 265`), both on the client thread. **[V]**
- So reading on the render thread, inside one method, without calling out, cannot meet a concurrent change unless some mod breaks Veil's own rule. **[I]**
- The read is cheap: a list walk and a few getters a light. No GL calls.

`isValid()` is false only after the whole renderer for that light type was freed (`InstancedLightRenderer.java:235-237`, `:210-213`). **[V]**

### Who registers Veil lights

A search for `addLight(` over the decompiled Veil, Sable, Aeronautics, Simulated, Offroad and Create sources found callers only inside Veil itself (its particle light modules and its editor). **[V]** for those source trees. So in the owner's pack, Flight Goggles Compat is the expected source of point lights; any other mod's would be bridged the same way, which is intended ([07](07-flight-goggles-compat-lighting.md) §3.1). Lights carry no owner tag **[V]** (no such field in `LightData.java` or `PointLightData.java`).

## 3. Verified facts: Flight Goggles Compat

| What | Where | Finding |
|---|---|---|
| When coloured light is on | `FGC-src/compat/veil/VeilFlywheelOutputs.java:50-53` | Veil loaded, and neither `iris` nor `colorful_lighting`. **[V]** |
| Installed from | `FGC-src/client/ComedyMonkeysCreateAddonsClient.java:151-152` | `if (VeilFlywheelOutputs.colouredLight()) LightGlow.install(modBus);` **[V]** |
| Create | `FGC-src/compat/veil/LightGlow.java:194` | `VeilRenderSystem.renderer().getLightRenderer().addLight(new PointLightData())`, one a lit lamp. Only point lights; no area or directional lights anywhere in the mod. **[V]** |
| Update | `LightGlow.java:151-178` | Every frame in `RenderFrameEvent.Pre`, before the world is drawn. **[V]** |
| Remove | `LightGlow.java:163-166, 257-263, 265-270` | Freed when the lamp is removed, goes dark, changes level, the setting is switched off, or the level unloads. **[V]** |
| Radius | `LightGlow.java:61, 202` | `kind.level(step) × 0.55 + 1` blocks. A level 15 lamp at full: 9.25. **[V]** |
| Brightness | `LightGlow.java:61, 247` | 0.5 dyed, 0.2 undyed, times `0.25 + 0.75 × warmth`; **0** in a flicker's off frames and when a ship's lamp cannot be placed. The light stays registered at 0. Unitless: it multiplies a 0 to 1 colour that Veil adds to the picture. **[V]** |
| Colour | `LightGlow.java:231-245` | `LightColours.cast(...)`, largest channel 1, blended from sodium red while warming. **[V]** |
| Position | `LightGlow.java:209-224` | The lens centre, not the block centre. A floodlight: where its beam lands. On a Sable ship: projected out to where the ship is, every frame. **[V]** |
| Occlusion | `LightGlow.java:225-228` | Follows the mod's `lightColouredLightShadows` setting (`FGC-src/config/CMConfig.java:1286`). **[V]** |
| Why so faint | `LightGlow.java:56-61` | The author's note: tuned as a glow "over vanilla's white", because "Veil's lights add up" and a street of lamps washed out at higher values. **[V]** |
| The class comment | `LightGlow.java:45-47` | "Vanilla's block light has no colour, so the light a lamp casts on the world stays white; with Veil, each lit lamp also adds one of Veil's point lights". **[V]** |

### Are the lamps real light-giving blocks?

**Yes.** Every lamp kind is registered with `.lightLevel(state -> LightBlock.lightLevel(kind, state))` (`FGC-src/registry/ModBlocks.java:493`) **[V]**, which is the kind's level at its brightness step, or 0 when dark (`FGC-src/content/light/LightBlock.java:103-106`) **[V]**. The block state's `LIGHT` property is set by `LightBlockEntity.show` (`FGC-src/content/light/LightBlockEntity.java:381-384`) **[V]**.

Two consequences:

- The block state does not flicker: a starving lamp keeps its light level until the flicker ends (`LightBlockEntity.java:319-320`) **[V]**. Only the Veil light flickers.
- A lamp on a Sable ship has its block light in the ship's far-away plot, and its Veil light out where the ship is drawn (`LightGlow.java:207-217`) **[V]**. At the place the player sees it, the game's block light knows nothing of it. **[I]**

`assets/comedymonkeysaddons/light/emitters.json` exists (21 KB, `"ns:block[color=dye]": "#RRGGBB"`) **[V]**. It is for the Colorful Lighting mod and is not used by this bridge.

## 4. What the engine does today

| What | Where | Finding |
|---|---|---|
| Terrain lights | `WR/integration/terrain/McTerrainSource.java:91-106` | Every block whose `getLightEmission` is above 0 is recorded as a light at the block's centre, reach = the emission, colour from `lightColour(state)`. **[V]** |
| A lamp's colour there | `McTerrainSource.java:152-167` | By the block's name. No lamp name matches, so a lamp is `PLAIN` (white). **[V]** |
| Extra lights | `WR/terrain/TerrainRenderer.java:571` (`setExtraLights`) | Seven numbers a light. It keeps the array it is given (no copy) and forces the lights to be chosen again. **[V]** |
| Choosing | `TerrainRenderer.java:585` (`gatherLights`), extra lights at `:605-611` | Terrain and extra lights within 48 blocks (`LIGHT_RANGE`, `:144`) go into one list, nearest first, at most 63. **[V]** |
| Cells | `TerrainRenderer.java:634` (`sortLightsIntoCells`) | The chosen lights are sorted into 4-block cells; a cell keeps the 8 strongest in it. A pixel shades only its cell's lights, plus the held light. Kind plays no part. **[V]** |
| Shadow places | `TerrainRenderer.java:459` (`assignLightPlaces`) | The nearest `shadowedLights` (default 4, `:305`) of the chosen lights get shadow pictures, whatever their kind. The last of the 8 places is kept for the held light. **[V]** |
| Kind sent to the shader | `TerrainRenderer.java:1283` | For every gathered light, `w` is 0, or `2 + place` if it has shadow pictures. Only the held light gets 1, or 1.25 with shadow pictures (`:1293`). **So every extra light is a terrain-kind light today.** **[V]** |
| Terrain kind | `WR-sh/lib/lighting.glsl`, `directBlockLight` (`:227`), `:277-288` | Weighted by `agrees` (`:280`), which is 0 where the game's block light level is far below what the light would give. It adds no light: it gives the game's block light a direction and a tint. **[V]** |
| Carried kind | same, `:267-276` | `toLinear(vec3(1.0, 0.85, 0.65)) × colour × nearness × (reach / 15)`, times `0.2 + 0.8 × towards × reaches`, simply added. `nearness = (1 − away / reach)²`. `reaches` is the held light's own shadow, read from the last place. **[V]** |
| Entities | `WR-sh/foreign/light.frag:70-75` | The relight pass calls the same `directBlockLight`, added lights included. **[V]** |
| Other caller | `WR/integration/DevScreenshots.java:96-105` | `-PdevFakeLights` also calls `setExtraLights`. It is one slot: the last caller wins. **[V]** |

These files were being changed while this was researched: the cells and the held light's shadow appeared between two reads. The line numbers are from the last read; go by the method names.

## 5. Design

### 5.1 Terrain kind or added kind?

**Added.** Reasons:

1. **It is what Veil does.** Veil adds a glow on top of the game's white block light. The author tuned brightness and radius for exactly that ("over vanilla's white"). The engine already has the white part as a terrain light. Adding the glow gives the same two parts.
2. **A terrain-kind light adds nothing by itself.** It only redistributes the game's block light. The Veil light's brightness would have no meaning, and its colour would be averaged half-and-half with the lamp's own white terrain entry.
3. **Not every Veil light has block light under it.** A lamp on a Sable ship, a floodlight's glow where its spot block failed to place, and any other mod's Veil light sit where the game's light level is low. A terrain-kind light there is multiplied by `agrees` = 0 and shows nothing.
4. **Flicker is right for free.** The glow goes to brightness 0 in off frames while the white light stays, which is the mod's own behaviour.

### 5.2 The change to `setExtraLights` (exact)

Eight numbers a light instead of seven. The eighth is the kind.

In `TerrainRenderer`:

```java
/** How many numbers setExtraLights takes for each light. */
public static final int EXTRA_LIGHT_NUMBERS = 8;
/** Kinds of extra light: one the game's block light levels already know of, and one they do not, which is added. */
public static final int EXTRA_KNOWN = 0, EXTRA_ADDED = 1;

private final boolean[] lightAdded = new boolean[MAX_LIGHTS];
```

- `setExtraLights` (`:571`): signature unchanged; the comment says eight numbers, the eighth `EXTRA_KNOWN` or `EXTRA_ADDED`.
- `gatherLights` (`:605-611`): step by `EXTRA_LIGHT_NUMBERS` (`i + 8 <= extraLights.length; i += 8`) and carry `extraLights[i + 7]` as a ninth element of the candidate; the terrain candidates built just above carry 0. In the loop that copies the chosen candidates out, set `lightAdded[i] = candidate[8] != 0`.
- The uniform write (`:1283`), in place of the present `w`:

```java
boolean shadowed = lightShadows != null && lightPlaceOf[i] >= 0 && placeTerrain[lightPlaceOf[i]] >= 0;
float kind = lightAdded[i] ? (shadowed ? -(2 + lightPlaceOf[i]) : -1) : (shadowed ? 2 + lightPlaceOf[i] : 0);
```

- `DevScreenshots.java:96-103`: eight numbers a light, the eighth `EXTRA_KNOWN` (its lights behave as now).

So `uLightColor[i].w` becomes: 0 and 2+ as now; 1 and 1.25 the held light as now; **−1 an added light with no shadow pictures; −2 and below an added light with shadow pictures in place `−w − 2`**. Update the comment at `WR-sh/lib/terrain_frame.glsl:50-52`.

Nothing else in the renderer needs to know the kind. The cells and the shadow places go by index, and the shader's test for the held light (`w` between 0.5 and 1.5 on the last light) cannot match a negative `w`.

### 5.3 The shader change that goes with it

In `directBlockLight` (`WR-sh/lib/lighting.glsl:267-276`), add a branch before the carried one. The carried branch stays as it is:

```glsl
if (uLightColor[i].w < -0.5) {
	// a light from outside the engine that the game's light levels know nothing of (a Veil light): added, as a
	// carried light is, and stopped by terrain when it has shadow pictures
	if (!addedLightsFall)
		continue;
	float kind = -uLightColor[i].w;
	float reaches = kind > 1.5 ? lightShadow(kind - 2.0, position, faceNormal, uLightPlace[i].xyz, reach) : 1.0;
	vec3 strength = toLinear(vec3(1.0, 0.85, 0.65)) * uLightColor[i].rgb * nearness * (reach / 15.0) * reaches;
	carried += strength * (0.2 + 0.8 * towards);
	shine += strength * highlightFrom(toLight, normal, toCamera, roughness, f0);
	continue;
}
```

The held light leaves a fifth of itself in shadow as bounced light. This branch leaves none: the held light is at the camera, but a lamp's glow behind a wall would otherwise show a fifth of itself on the far side.

Beside `bool entityShadowsFall = true;` (`lighting.glsl:108`) add `bool addedLightsFall = true;`.

In `WR-sh/foreign/light.frag`, beside `entityShadowsFall = false;` (`:35`), add `addedLightsFall = false;`. See 5.5 for why.

`WR-sh/terrain/resolve.frag`'s debug layer 10 tests `w < 1.5` and so skips added lights; harmless, but it will not show an added light's shadow.

### 5.4 Mapping Veil's numbers to the engine's

| Engine wants | From Veil | Marked |
|---|---|---|
| x, y, z | `getPosition()` as it is (world space) | **[V]** both are world space |
| reach in blocks | `getRadius() × REACH_SCALE`, `REACH_SCALE = 1` | **[V]** same meaning (zero beyond it); the falloff differs, below |
| colour relative to torchlight | `toLinear(colour) × brightness × GAIN × 15 / reach ÷ torch` | **[I]**, needs calibrating |

Working, for an added light the shader computes `torch × colour × (1 − s)² × (reach / 15)` with `torch = toLinear(1, 0.85, 0.65) = (1, 0.699, 0.388)` and `s = distance / reach`:

- Dividing by `torch` cancels the warm tint. A Veil colour is absolute, not relative to torchlight. Without this a blue lamp would lose 61% of its blue.
- Multiplying by `15 / reach` cancels the shader's `reach / 15`. Veil's brightness does not depend on radius; a dim-step lamp is the same glow over a smaller pool.
- `toLinear(colour)`: Veil multiplies albedo by the colour in display space, so on a dark surface the hue seen is the colour as displayed. Linearising keeps that hue.
- `brightness × GAIN`: there is **no exact conversion**. Veil adds to the finished picture; the engine adds light before exposure and the fit to the screen. Adding 0.5 in display space is +0.22 linear on a black surface and about +1.4 on one already at full block light. Taking brightness as linear light (0.5 stays 0.5) sits between the two. `GAIN = 1` is a starting value, to be set by eye (test 4).

What remains at a surface beside a full, dyed lamp: `toLinear(colour) × 0.5`, on top of the block light's roughly 1.

Known differences **[V]** from the two shaders:

- Falloff is `(1 − s)²` in the engine and `(1 − s)³` in Veil. At half the radius: 0.25 against 0.125. The engine's pool is wider. `REACH_SCALE` (try 0.8) or a cubed falloff for `kind < −0.5` would close it.
- Facing is `0.2 + 0.8 × towards` against `(N·L + 0.4) / 1.4` (0.29 to 1). Close enough to leave.
- The engine adds a highlight; Veil has none.

Lights with brightness at or below 0.001 are left out, so a flicker's off frame costs no place among the 63.

### 5.5 Not lighting the same lamp twice

There are three ways it could happen. Each is dealt with.

**(a) Veil's pass and the engine on the same terrain pixel.** Does not happen. Veil discards pixels its albedo buffer has not been written at (`point.fsh:23-26`) **[V]**, and the engine never writes that buffer. **[I]** that the buffer really is empty over engine terrain at run time (test 2 checks it). Nothing is changed in Veil.

**(b) Veil's pass and the engine on the same entity pixel.** This would happen. The engine's relight pass shades entities with the same light list (`foreign/light.frag:70-75`), and Veil's pass then adds its light to them at the tail of the frame. So the bridge's lights are left out of the relight pass (`addedLightsFall = false`, 5.3). Entities and machines keep Veil's own light, exactly as today. This is the split in [07](07-flight-goggles-compat-lighting.md) §3: the engine lights its pixels, Veil lights foreign ones.

Whether Veil's pass still reaches foreign pixels while the engine is on is **[U]** (research items R-9.1 and R-9.2 in the phase plan). Test 5 settles it. If it does not, delete the one line in `foreign/light.frag` and the engine lights them instead.

**(c) The lamp's terrain entry and its Veil entry, both in the engine.** Both stay, on purpose: they are the two different lights Veil's design has (white block light, coloured glow). They are not the same light counted twice. The white one adds no energy of its own (it directs the game's light); the glow is added once.

One cost: near the camera the same lamp can take two of the shadow places (default 4, `TerrainRenderer.java:305`), one for each entry, since places go to the nearest lights whatever their kind (`assignLightPlaces`, `:459`). A follow-up, not needed for a first version: let an added light within one block of a terrain light use that light's place.

### 5.6 "Integrate, do not replace or bypass"

| Rule from [07](07-flight-goggles-compat-lighting.md) §1 | Held? |
|---|---|
| Veil's and the mod's values are authoritative and read-only | Yes. Position, radius, colour and brightness are read each frame and none is recomputed. The only engine numbers are the two calibration constants. |
| Never registers or frees a Veil light | Yes. Only `getLights` and getters are called. |
| Never assigns the mod's static hooks, never mixes into it or Veil | Yes. No mixin, no Flight Goggles Compat class is named. |
| Veil's pass keeps running | Yes. Nothing cancels or reroutes `drawLights`. |
| Engine off (vanilla) | Nothing is read: `terrainLayer` returns at its first line (`WR/integration/AetherisClient.java:128-129`) **[V]**. |
| The mod's own switches | `lightColouredLight` off frees the Veil lights, so the list is empty and the engine shows none. **[V]** from `LightGlow.java:168-171`. |

Departures from [07](07-flight-goggles-compat-lighting.md), all because the engine's lighting pass is not the clustered deferred pass that document assumed:

- §3.2 wanted Veil's exact response curve. This uses the engine's existing added-light curve with two constants. See 5.4.
- §3.3 wanted each light's `isOcclusionEnabled()` honoured. Here an added light is shadowed if it is among the nearest few with shadow places, whatever its flag. To honour the flag, add a third kind (`EXTRA_ADDED_UNSHADOWED = 2`) that `assignLightPlaces` skips; the bridge would pass it when the flag is false. Left out of the first version to keep the change small.
- §4 and §5 (emitter colours, the coloured volume) are not part of this bridge.

### 5.7 Keeping the class from loading without Veil

The class names Veil types, so the JVM must never load it when Veil is absent.

- It lives in `com.comedymonkey.aetheris.compat.veil`, which `LayeringTest` already counts as integration (`src/test/java/com/comedymonkey/aetheris/LayeringTest.java:26, 40`) **[V]**. No `compat` package exists yet **[V]**.
- Its one public method, `push(TerrainRenderer)`, has only engine types in its signature.
- The only reference to it is one static call inside `if (VEIL ...)` in `AetherisClient.terrainLayer`, where `VEIL = ModList.get().isLoaded("veil")`, a static final set when `AetherisClient` loads. `ModList.get().isLoaded` is what `McHost.isModLoaded` already uses (`WR/integration/McHost.java:20-22`) **[V]**.
- No always-loaded class has a field, parameter, lambda or `catch` typed with a Veil class.

That the JVM resolves the class only when the guarded call first runs is **[I]**: it is standard lazy linking and is the same pattern the owner's own mod ships (`ComedyMonkeysCreateAddonsClient.java:151-152` calls `LightGlow.install` behind `colouredLight()`) **[V]**.

Two more guards inside the class: a null check on `renderer()`, and a `catch (LinkageError | RuntimeException)` round the read that logs once and stands down for the session, so a future Veil with a changed API degrades to "no coloured light on terrain" instead of crashing ([05](05-compatibility-layer.md) rule 4).

Optional: add `"foundry."` to `GAME_PACKAGES` in `LayeringTest` (`:25`), so Veil's classes are held to the integration layer as the game's are.

### 5.8 Where it is called, and cost

In `terrainLayer`, after `renderer.setShadowedLights(...)` (`AetherisClient.java:155`), on the opaque pass only, so once a frame. Flight Goggles Compat has already updated its lights by then (it does so in `RenderFrameEvent.Pre`). **[V]** for both orders.

`setExtraLights` forces every light to be chosen again, terrain's included. So the bridge compares what it read with what it last gave and calls only on a change. A still scene costs one list walk a frame. A flickering or warming lamp, or one on a moving ship, changes every frame and re-chooses every frame; that is a sort of at most a few hundred entries.

The bridge and `-PdevFakeLights` both write the one extra-lights slot. With Veil loaded the bridge will overwrite the fake lights. Do not use the two together.

Not bridged in the first version:

- **Area lights.** The engine has no cone or rectangle light, and Flight Goggles Compat registers none. A point stand-in would light behind the lamp.
- **Directional lights.** The engine has its own sun.

## 6. What a street of lamps does to the 63 places

Each lit lamp now uses two entries: its block and its glow. Thirty-two lamps within 48 blocks fill the list. Beyond that the farthest are dropped, glows and blocks alike by distance. The same doubling applies in each 4-block cell, which keeps 8 lights: more than four lamps reaching one cell and the weakest there are dropped for that cell. If it shows (test 8), the cheap fix is to drop added lights first, or to merge a glow into its block's entry (the follow-up in 5.5).

## 7. The build change

Veil has **no Maven coordinates in Flight Goggles Compat's build**. It is not declared as a dependency there at all. The mod takes Sable's jar from Modrinth's Maven and copies the Veil jar out of it:

- Repository: `FGC/build.gradle:89-94` **[V]**
- Sable's coordinates: `maven.modrinth:sable:${sable_version}` (`FGC/build.gradle:167`), `sable_version=2.0.6+mc1.21.1` (`FGC/gradle.properties:29`) **[V]**
- The extraction task: `FGC/build.gradle:100-115, 169-172` **[V]**
- What it yields: `FGC/build/sableCompanion/veil-neoforge-1.21.1-4.3.2.jar` **[V]** (the file is there)

Whether FoundryMC publishes Veil to a Maven repository of its own, and under what coordinates: **[U]**. Not looked up; nothing in either repository says. The lines below copy the owner's working method instead.

Add to `E:\Repos\WorldRender\build.gradle`, after the `neoForge { ... }` block and before `def lwjglVulkan` (`:71`):

```groovy
// Veil (the rendering library that comes inside Sable): only compiled against, to read its lights (compat.veil).
// Never packed in, and never needed to run: the engine touches it only when it is installed.
def sableVersion = '2.0.6+mc1.21.1'

repositories {
    exclusiveContent {
        forRepository {
            maven { name = 'Modrinth'; url = 'https://api.modrinth.com/maven' }
        }
        filter { includeGroup 'maven.modrinth' }
    }
}

configurations {
    sableJar
}

var extractVeil = tasks.register('extractVeil', Copy) {
    from({ zipTree(configurations.sableJar.singleFile) }) {
        include 'META-INF/jarjar/veil-neoforge-*.jar'
        eachFile { path = name }
    }
    includeEmptyDirs = false
    into layout.buildDirectory.dir('veil')
}
```

and inside the existing `dependencies { ... }` block (`:76-91`):

```groovy
    sableJar("maven.modrinth:sable:${sableVersion}") { transitive = false }
    compileOnly(fileTree(layout.buildDirectory.dir('veil')) {
        include '*.jar'
        builtBy extractVeil
    })
```

`compileOnly` keeps Veil out of the jar and out of dev runs, so `runClient` still starts without it and the "Veil absent" path is what the dev environment exercises. To run with it in dev, add `runtimeOnly("maven.modrinth:sable:${sableVersion}")`; that brings all of Sable, and is **[U]** for Aetheris (never tried).

Optional, in `src/main/templates/META-INF/neoforge.mods.toml`: an `optional` dependency on `veil` with `ordering = "AFTER"`. Not needed for this bridge, which touches Veil only while drawing.

## 8. What could not be verified without Veil on the classpath

1. **That `VeilLights.java.txt` compiles.** In particular the generic call `lights.<PointLightData>getLights(LightTypeRegistry.POINT.get())`. Flight Goggles Compat compiles `addLight` and the `PointLightData` setters against the same jar, but calls neither `getLights` nor `LightTypeRegistry`.
2. **Compiler warnings.** Aetheris builds with `-Xlint:all` (`build.gradle:18`). Veil's classes carry annotations (`org.jetbrains.annotations`) and implement an ImGui-facing interface; missing-annotation warnings are possible. They are warnings, not errors (no `-Werror`).
3. **That Gradle's `exclusiveContent` and the `jarJar` configuration already in use do not interfere** with the new configuration.
4. **JOML's `Vector3dc.x()/y()/z()`.** JOML's source was not in the analysis folder; Veil itself calls `this.position.x()` on the same type (`PointLightData.java:121`), and Minecraft ships JOML.
5. **Everything about how it looks**: `GAIN`, `REACH_SCALE`, whether Veil's pass really skips engine terrain, whether it still lights entities with the engine on.
6. **The version of Veil in the owner's modpack.** All of this is against 4.3.2.

## 9. Test plan (in a modpack with Flight Goggles Compat and Veil)

Before starting: the changes of 5.2, 5.3 and 7 made, the class moved into `src`, the call added. Have a dyed lamp (red is clearest), an undyed lamp, and power for both. Night, or indoors. F10 switches between the engine and vanilla.

| # | Do | Expect | If not |
|---|---|---|---|
| 0 | Start the pack **without** Veil and Sable (dev `runClient` does this) | Game starts, no `NoClassDefFoundError` mentioning `foundry/veil` in the log | The guard in 5.7 is wrong: something always-loaded names `VeilLights` outside the `if` |
| 1 | Start the full pack, enter a world with no lamps | No log line "Veil's lights could not be read" | The API differs from 4.3.2; the line says which class or method |
| 2 | Place and power the red lamp on a stone floor. Engine on. Start once with `-Daetheris.veilLights=false` | Floor round the lamp is lit white only, no red at all | If there is red: Veil's pass does reach engine terrain, 5.5 (a) is wrong, and the bridge would double it. Stop and report |
| 3 | Same scene, bridge on (no property) | A red pool on the floor and walls round the lamp, about 9 blocks across for a full lamp, over the white light | No red: check the F9 overlay's light count rises by one when the lamp lights |
| 4 | F10 back and forth at the same spot (vanilla with Veil, then the engine) | The red is about as strong and reaches about as far in both | Too strong or weak: change `GAIN`. Too wide: lower `REACH_SCALE` towards 0.8. Report the values that match |
| 5 | Stand an armour stand or a mob beside the lamp, engine on | It is tinted red about as much as in vanilla, not twice as much | No red on it: Veil's pass does not reach foreign pixels under the engine; remove `addedLightsFall = false` from `foreign/light.frag`. Much too red: the relight pass is still adding the glow |
| 6 | Cut the lamp's power and let it starve; then power a High-Bay Lamp | The red flickers for a second on the terrain in step with the lens, then goes. The High-Bay's pool starts dim red-orange and brightens over four seconds | Flicker missing: the bridge is not pushing changes every frame |
| 7 | Put a wall between the lamp and the floor beyond | No red beyond the wall when the lamp is one of the nearest four lights | Red leaks: the new branch is not reading the light's shadow pictures (5.3). With four or more lights nearer the camera than the glow, a leak is expected: it has no pictures (5.6) |
| 8 | A street of 40 lit lamps | No lamp near the camera loses its light or its colour as the camera moves | Lights popping: the 63 places are full, see section 6 |
| 9 | Switch the mod's "coloured light" setting off, then on | The red goes from terrain and entities together, and comes back | |
| 10 | A lamp on an Aeronautics ship, flying | Its red pool follows the ship over the ground below | Note that the mod's own spec lists ships as untried |
| 11 | Wrench the lamp through its four brightness steps | The pool shrinks with each step and its centre stays about as strong | |
| 12 | Frame time with 0 and with 40 lit lamps, engine on, bridge on and off | The bridge itself costs under 0.1 ms; the lights cost what `-PdevFakeLights=40` costs | |

Take a screenshot of tests 3, 4 (both renderers) and 5.
