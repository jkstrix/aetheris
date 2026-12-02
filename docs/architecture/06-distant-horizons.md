# Distant Horizons integration

> **Superseded on 2026-11-29.** Aetheris does not use Distant Horizons: far terrain is the engine's own
> ([14](14-own-far-terrain.md)). Kept as the record of a design that was not built.

Deliverable 7 of 10. Verified against Distant Horizons 3.3.3 (API 7.2.0) in `docs/analysis/03-distant-horizons-and-iris.md`, cited as [A3]. Nothing here has been run yet; items that need a runtime check are in the research register.

## 1. Goal

LOD terrain is lit, shadowed, fogged and reflected by the same passes as near terrain, so the seam is not visible. Distant Horizons keeps doing everything it is good at: LOD generation, storage, level-of-detail selection, buffer building and its own draw loop. Aetheris never disables it.

## 2. How Distant Horizons renders (the facts the design uses)

| Fact | Consequence |
|---|---|
| Its only trigger is `@Inject(HEAD)` on `LevelRenderer.renderSectionLayer`; `solid` → `renderLods()`, `translucent` → `renderDeferredLodsForShaders()`, `cutout` and `tripwire` → fade passes | Aetheris keeps `renderSectionLayer` running (constraint C2) |
| It draws into its own framebuffer (RGBA8 + DEPTH32F) with its own projection, then copies colour onto the main target | Two depth buffers, two projections |
| Without Iris its depth is reverse-Z (`GL_GREATER`, clear 0), with no `glClipControl` | The engine chooses its own convention once it supplies the program and cancels the clear |
| Vertex: 16 bytes. u16 x, y, z; u16 meta (sky light, block light, micro-offset); RGBA8 colour; u8 material class; u8 normal index; u16 tile id. Attribute locations 0, 1, 2 | Enough for unified lighting; no textures or PBR maps |
| Colour has directional shade baked in unless `lodShading` is `DISABLED` | The engine sets it to `DISABLED` and clears the render cache |
| One `glDrawElements` per buffer | The engine cannot batch LOD draws through the public API |
| An exception escaping an override object disables its renderer until the player re-enables it | Override objects catch everything |

## 3. Integration through the public API

All of this is API-only and is the set of calls Iris is observed to make, which is the evidence that a third-party renderer can drive Distant Horizons this way. No Iris code is used.

Setup happens inside a `DhApiAfterDhInitEvent` handler bound with `DhApi.events.bind`. All Distant Horizons types live in `compat.dh`, loaded only when the mod is present.

| Step | Call | When |
|---|---|---|
| Redirect LOD drawing to the engine's LOD G-buffer | `DhApi.overrides.bind(IDhApiFramebuffer.class, …)` | while the engine is active; `unbind` when it is not |
| Use the engine's shader for LOD buffers | bind the program in `DhApiBeforeBufferRenderEvent`, set the model offset from `event.value.modelPos`; the program uses attribute locations 0, 1, 2 | every buffer |
| Stop Distant Horizons clearing the engine's targets | cancel `DhApiBeforeTextureClearEvent` (fires twice per pass) | every pass |
| Stop its fog | cancel `DhApiBeforeFogRenderEvent`; `graphics().fog().enableDhFog().setValue(false, …)` | every pass / on activate |
| Stop its SSAO | `graphics().ambientOcclusion().enabled().setValue(false, …)` | on activate |
| Stop its colour copy onto the main target | cancel `DhApiBeforeApplyShaderRenderEvent` | every pass |
| Unshaded albedo | `graphics().lodShading().setValue(EDhApiLodShading.DISABLED, …)` then `renderProxy.clearRenderDataCache()` | on activate |
| Translucent LODs (water) in a separate pass | `renderProxy.setDeferTransparentRendering(true)` | every frame, in `DhApiBeforeRenderEvent` |
| Restore everything | `clearValue()` on each config value set; `DhApi.overrides.unbind(...)` | on deactivate |

The route with `DhApiBeforeBufferRenderEvent` is preferred over registering an `IDhApiShaderProgram`, because `overrideThisFrame()` is ignored for shader overrides ([A3]) and the event route leaves Distant Horizons' own vertex array setup in place.

Override priority: the default is 10 and a same-priority bind replaces the existing one. Iris is an incompatible mod for Aetheris, so the two never bind together.

## 4. LOD G-buffer and shading

The LOD pass writes the same G-buffer layout as near terrain ([01](01-pipeline.md) §3) into its own set of targets:

| Output | Source |
|---|---|
| Albedo | vertex colour |
| Normal | table lookup on the normal index (six axis directions), transformed to view space |
| Material | 16 fixed material rows indexed by the material class (`EDhApiBlockMaterial`) |
| Block light, sky light | the two nibbles in the meta word |
| Depth | the engine's own DEPTH32F attached to the LOD framebuffer |

The LOD fragment shader also discards fragments nearer than the near-terrain boundary (`renderProxy.getNearClipPlaneDistanceInBlocks(partialTick)` plus a margin), as Distant Horizons' own shader does with `uClipDistance`. Without it, coarse LOD geometry would poke through real terrain.

## 5. One scene from two depth buffers

Near terrain shares the vanilla depth buffer and vanilla's projection ([00](00-rendering-architecture.md) §5.1). LOD terrain has its own depth and a projection with a far plane at the LOD distance. The engine keeps both.

- The opaque resolve reads both. Rule per pixel: use the near sample when near depth is not the far value; otherwise use the LOD sample; otherwise sky.
- `lib/depth.glsl` reconstructs view-space position from either buffer with its own inverse projection. Every later pass (lighting, fog, reflections, water, ambient occlusion) works on view-space position and does not care which buffer it came from.
- The LOD projection is built by the engine from `event.value.nearClipPlane` and `farClipPlane`, forward-Z, so both buffers use one convention.
- `DhApiRenderParam.mcInverseMvmProjectionMatrix` is the inverse of the projection only, despite its name ([A3]). The engine computes its own inverses and does not use that field.

The seam between near and LOD terrain is hidden by: identical lighting, shadow and fog maths on both; a dithered cross-fade band in the resolve at the boundary distance; and LOD material rows tuned to the average response of the near materials they stand in for.

## 6. What the public API cannot do

These need mixins into Distant Horizons. Targets are the NeoForge class variants and were read in [A3]. Each is `@Pseudo`, `require = 0`, in the optional mixin config.

| Need | Target |
|---|---|
| Mark a shadow pass: correct culling volume, no viewport reset, no `CameraZoom` update | `core.render.RenderBufferHandler#buildRenderList`, `common.render.openGl.GlDhMetaRenderer_neoforge#setGLState`, `core.api.internal.ClientApi#renderLodLayer` |
| Skip the far-clip fade pass | `GlDhFarFadeRenderer_neoforge#render` |
| Skip its anti-aliasing pass | `GlDhTaaRenderer_neoforge#render` |
| Skip the vanilla-fade passes, which write into the main target | `ClientApi#renderFadeOpaque`, `#renderFadeTransparent` |

The vanilla-fade passes exist to blend Distant Horizons' image with vanilla terrain. With the engine's own cross-fade they are redundant, and with the colour copy cancelled their input is undefined, so they must be skipped.

## 7. Shadows on and from LOD terrain

**Receiving** shadows needs nothing special: LOD pixels are in the G-buffer and are lit by the same pass, which samples the cascades.

**Casting** shadows is the hard part, because Distant Horizons only understands a shadow pass through Iris's accessor.

| Stage | Approach | Needs |
|---|---|---|
| 8a | The farthest cascade is extended to cover the LOD range, and LOD terrain is drawn into it by re-entering `renderSectionLayer(solid)` with the cascade's matrices, with the engine's `IDhApiCullingFrustum` testing against the cascade volume | The mixins in the first row of section 6 |
| 8b, fallback | No geometric LOD shadow pass. Far terrain is shadowed by a ray march over a height field built from LOD data (`IDhApiTerrainDataRepo`) | API only |

8a is preferred. 8b is the fallback if the runtime check of 8a shows LOD detail flicker from `CameraZoom` (research item R-8.2). Either way near cascades are unaffected.

## 8. Fog, atmosphere, reflections

- Distant Horizons pushes vanilla terrain fog far away through its `MixinFogRenderer`. The engine's own fog replaces vanilla fog in phase 7, so this has no visible effect once both are active.
- Atmosphere, height fog and distance haze are computed in the resolve from view-space position, so they are continuous across the seam by construction.
- Screen-space reflections march against a combined Hi-Z built from both depth buffers. Water reflections of far terrain therefore include LODs.
- Distant Horizons' own clouds are generic objects. The engine cancels them in `DhApiBeforeGenericObjectRenderEvent` once its volumetric clouds exist (phase 7); before that they are left on.

## 9. Before phase 8

Until this integration is built, Distant Horizons works unmodified alongside the engine: it draws into its own framebuffer and copies its colour onto the main target before terrain. Those pixels have far depth, so the engine treats them as background, exactly like sky. LODs are visible behind engine terrain, lit by Distant Horizons' own shading. This is correct but not unified, and is the expected state through phases 1 to 7.

## 10. Risks

| Risk | Mitigation |
|---|---|
| Distant Horizons leaves GL state dirty after its terrain pass | Restore engine state in `DhApiBeforeRenderCleanupEvent` and at the end of the engine's own `renderSectionLayer` hook |
| Its depth texture id changes on resize | The engine uses its own depth attachment for the LOD framebuffer and ignores `addDepthAttachment` |
| `overrideVanillaGraphicsSettings` turns off vanilla clouds, chunk fade-in and Fabulous on first render | Compatible with the engine, which does not support Fabulous and replaces clouds |
| A future Distant Horizons moves to its Blaze3D engine | Check `renderProxy.getRenderingEngine()`; when it is not OpenGL, fall back to section 9 behaviour |
| Internal mixin targets change between versions | `require = 0`, version guard, and the 8b shadow fallback |
