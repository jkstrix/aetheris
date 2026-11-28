# Flight Goggles Compat coloured lighting integration

Deliverable 8 of 10. Verified against the source in `E:\Repos\Flight Goggles Compat` (mod id `comedymonkeysaddons`, version 2.8.0) and Veil 4.3.2, in `docs/analysis/04-flight-goggles-compat-and-veil-lighting.md`, cited as [A4].

## 1. What the coloured lighting implementation actually is

It is not a light engine. It is two data sources, both produced by Flight Goggles Compat, that other code turns into light.

| Source | Produced by | Contents | Consumer today |
|---|---|---|---|
| Veil point lights | `compat/veil/LightGlow`, one `PointLightData` per lit lamp, updated every frame in a `RenderFrameEvent.Pre` listener | world position, radius, colour, brightness, occlusion flag | Veil's deferred light pass |
| Emitter colours | `assets/comedymonkeysaddons/light/emitters.json`, 340 entries, generated and pinned by a test | block state → `#RRGGBB` | The Colorful Lighting mod |

Veil lights are registered only when Veil is loaded and neither Iris nor Colorful Lighting is. Per frame, for each lamp:

- radius = `kind.level(step) × 0.55 + 1`
- colour = `LightColours.cast(dye, …)`, normalised so the largest channel is 1
- brightness = 0.2 undyed or 0.5 dyed, times `0.25 + 0.75 × warmth`, and 0 in the off frames of a flicker
- position = the lens centre; for a floodlight, where its beam lands; for a lamp on a Sable sub-level, re-projected into world space each frame
- occlusion flag = the mod's "coloured light shadows" setting

Lamps on Create contraptions and in Ponder, light strips, festoons and floodlight spots register no Veil light. They emit only vanilla block light, and their colour is in the block state (`LightBlock.COLOR`).

**The requirement "do not replace or bypass, integrate" is met by treating both sources as authoritative and read-only.** WorldRender never computes its own colour, position, radius or brightness for these lights, never registers or frees Veil lights, never assigns Flight Goggles Compat's static hooks (`LightBlockEntity.clientLooks`, `clientCue`), and never mixes into the mod.

## 2. Why something must change at all

Veil's light pass lights a pixel only where Veil's albedo buffer has non-zero alpha, and that buffer is written only by Veil-rewritten vanilla shaders ([A4]). Once WorldRender draws terrain with its own shaders, terrain is absent from Veil's buffers. Left alone, coloured lamps would light entities and machines but not the ground and walls around them.

## 3. Design: split by who owns the pixel

No mixin into Veil, no change to Flight Goggles Compat.

| Pixels | Lit by | How |
|---|---|---|
| Engine terrain, and any geometry captured into the G-buffer (lane B) | WorldRender | The engine reads Veil's light list and shades those lights in its clustered deferred pass |
| Foreign geometry in lane A (entities, block entities, Flywheel parts drawn by their own shaders) | Veil, unchanged | Veil's pass finds them in its albedo buffer as it does today, and adds light at `renderLevel` TAIL. That lands in the foreign layer and is composited by the engine |

The engine never writes Veil's albedo buffer for its own pixels, so Veil's pass discards them and no pixel is lit twice.

### 3.1 Reading the lights

Public API only, once per frame on the render thread:

```
VeilRenderSystem.renderer().getLightRenderer()
    .getLights(LightTypeRegistry.POINT.get())   → Collection<? extends LightRenderHandle<PointLightData>>
```

and likewise for `AREA` and `DIRECTIONAL`. From each: `getPosition()`, `getRadius()`, `getColor()`, `getBrightness()`, `isOcclusionEnabled()`, `getRevision()`.

Lights carry no owner tag, so the engine takes every registered Veil light, from any mod. That is correct: any mod's Veil light should light terrain.

The read is in `compat.veil`, loaded only when Veil is present.

### 3.2 Shading them the same way

To keep lamps looking as their author tuned them, the engine reproduces Veil's point light response, read from its shader ([A4]):

- attenuation `(1 − d / r)³`
- diffuse term `(clamp(N·L, 0, 1) + 0.4) / 1.4`
- result `albedo × L × 0.95 + L × 0.05`, where `L = colour × brightness × attenuation`

In the engine this is expressed as a light type in the clustered pass with that falloff, feeding the PBR BRDF, with a single documented scale from Veil's display-referred brightness to scene-referred radiance. The scale is chosen so a lamp on a flat mid-grey diffuse surface matches Veil's output after tonemapping at default exposure, and is checked by a reference test scene (phase 9).

### 3.3 Coloured shadowing

Veil shadows lights with `VoxelShadowGrid`: a 64³ one-bit grid around the camera, hard on or off, traced up to 128 steps, and marked internal.

The engine honours each light's `isOcclusionEnabled()` flag with its own occupancy volume ([01](01-pipeline.md) §4), which covers a larger range and is filtered, so shadows from lamps are soft and do not stop 32 blocks from the camera. Solidity uses the same rule Veil uses (`canOcclude`, no fluid, `isSolidRender`) so the same blocks cast.

Light passing through stained glass picks up the glass colour: the occupancy volume carries a transmittance colour for translucent cells.

## 4. Lamps that have no Veil light

Contraption lamps, light strips, festoons and floodlight spots only raise vanilla block light. Their colour comes from the emitter data.

- The engine loads `assets/<namespace>/light/emitters.json` from every namespace (the Colorful Lighting format: `"ns:block"` and `"ns:block[prop=value]"` → `#RRGGBB`). Flight Goggles Compat's 340 entries are used unmodified.
- Each emitting block seeds the coloured light volume with its vanilla light level as strength and its emitter colour. The volume is propagated on the GPU with occupancy as the blocker, which gives coloured propagation and coloured occlusion for these sources.
- At shading time, vanilla block light for a pixel is tinted by the volume's colour at that position. Where the volume has no data (outside its range) block light stays vanilla white.

Flight Goggles Compat's blockstate does not flicker; only the lens and the Veil light do. The volume therefore does not flicker either, which matches the mod's behaviour.

## 5. Avoiding double counting

A lit lamp both raises vanilla block light and has a Veil point light. Flight Goggles Compat tuned the Veil light as a faint coloured glow over vanilla's white light (`LightGlow` documents this, with the tuning date). With emitter tinting, block light near the lamp is already coloured, so adding the full Veil light on top would oversaturate.

Rule: where a Veil point light and a volume emitter of matching colour coincide within one block, the Veil light is authoritative for flicker and warm-up and the volume's contribution from that emitter is scaled by the Veil light's current brightness relative to its steady value. The lamp then dims and flickers as one light. This rule is the engine's own and is validated in the phase 9 reference scene.

## 6. Dynamic updates

| Change | Path |
|---|---|
| Lamp switched, dyed, moved on a ship, flickering, warming up | Veil light values change; the engine re-reads the list every frame and uses `getRevision()` to skip unchanged lights |
| Lamp placed or broken | `ViewArea.setDirty` → section re-mesh and volume re-seed for that section |
| Lamp re-dyed while lit | Flight Goggles Compat calls `getLightEngine().checkBlock`, which dirties the section → same path |

## 7. Coloured indirect bounce

Direct light from Veil lights is injected into the radiance volume after shadowing, multiplied by surface albedo. The next propagation steps carry it onward, so a red lamp near a white wall tints the wall's surroundings. Emitter-seeded light bounces the same way. Screen-space indirect lighting adds fine detail on top.

## 8. When Veil is absent or other mods are present

| Situation | Behaviour |
|---|---|
| Veil absent | No Veil lights exist. Emitter colours still tint block light |
| Colorful Lighting present | Flight Goggles Compat registers no Veil lights and Colorful Lighting changes light in the engine. Its source is not available locally, so how its coloured light data is stored and read is unknown. The engine uses emitter tinting only and treats the interaction as unverified (research item R-9.3) |
| Engine switched to `VANILLA` | Nothing is read; Veil and Flight Goggles Compat behave as they do today |

## 9. Flight Goggles Compat's own patches still apply

These keep working and are relied on, not replaced:

| Patch | Effect under WorldRender |
|---|---|
| `VeilFlywheelOutputs` / `FlywheelSourceFileMixin`: Flywheel's fragment shader writes Veil's albedo and normal | Flywheel parts in lane A keep receiving Veil light. When the engine's Flywheel backend is active, Flywheel's built-in shaders are not used and the patch is inert |
| `LevelRendererVeilFlywheelMixin`: unbind after Flywheel draws | Unaffected; additive inject on a call the engine does not touch |
| `VeilRenderSystemMixin`: unpack state reset, no texture clear with stencil | Unaffected |
| `resourcepacks/veil_light_depth`: Veil's light framebuffer gets `DEPTH32F_STENCIL8` | Unaffected. The engine does not enable stencil on the main target |
| `LightGlow.hold`: Veil's albedo and normal buffers held on | Unaffected. Toggling these makes Veil call `rebuildChunks()`; the engine treats that as an ordinary `allChanged` |

## 10. Open points

- Whether Veil-patched and Flight Goggles Compat-patched shaders can write straight into the engine's G-buffer (lane B) instead of Veil's own buffers, which would move those pixels to the engine's lighting. The G-buffer keeps albedo at location 1 and normal at 2 to allow it. Research item R-9.1.
- Veil's composite blends `main.rgb + light` and blits to the main target. Its effect on the foreign layer's alpha has not been traced. Research item R-9.2.
- Edge Lights appear from the code to get a Veil light sized for a Bulkhead Light. That is the mod's behaviour, noted here only so it is not mistaken for an engine fault.
- The mod's own spec says lamps on Aeronautics ships are "not yet tried in game". Phase 10 tests them.
