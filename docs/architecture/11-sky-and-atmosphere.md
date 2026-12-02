# Sky and atmosphere, with Distant Horizons present

> **Status (2026-12-02).** The engine's sky, clouds and light in the air were built, and are drawn by
> `terrain.TerrainRenderer` (`shaders/sky`). Distant Horizons is not used: where this speaks of its LOD terrain, the far
> terrain is the engine's own ([14](14-own-far-terrain.md)), and the Distant Horizons parts were not built. Kept as the
> record of the research and the design.

Design for an engine-drawn sky (gradient and atmosphere, sun, moon, stars, later clouds) that leaves Distant Horizons' LOD terrain intact. Nothing here has been run. Every statement is marked by how it is known:

- **Read**: read in the decompiled source at the cited line.
- **Inferred**: my conclusion from code that was read; check before relying on it.
- **Unknown**: not found, with where I looked.

Citation roots (all under `…\scratchpad\analysis\`):

| Tag | Root |
|---|---|
| `MC/` | `minecraft-neoforge/net/minecraft/` |
| `NF/` | `minecraft-neoforge/net/neoforged/neoforge/` |
| `DH/` | `distanthorizons/com/seibel/distanthorizons/` |
| `DHRES/` | `distanthorizons-res/assets/distanthorizons/shaders/` |
| `IRIS/` | `iris/net/irisshaders/iris/` |
| `WR/` | `E:\Repos\WorldRender\src\main\` |

Earlier project documents are cited as [A1] (`docs/analysis/01-minecraft-neoforge-rendering.md`), [A3] (`docs/analysis/03-distant-horizons-and-iris.md`), [A6] (`docs/analysis/06-dailies.md`) and [06] (`docs/architecture/06-distant-horizons.md`). Where they already answered a question I re-opened the source and confirmed it; differences are noted.

Versions: Minecraft 1.21.1 with NeoForge, Distant Horizons 3.3.3 (API 7.2.0), Iris 1.8.12.

---

## 1. Findings

### 1.1 Frame order around sky, terrain, LODs and clouds

All in `LevelRenderer.renderLevel` unless stated. Fast/Fancy graphics path (Distant Horizons switches Fabulous off, see step 5).

| # | What | Where (Read) |
|---|---|---|
| 1 | Fog colour computed; main target cleared, colour and depth, to the fog colour with alpha 0 | `MC/client/renderer/LevelRenderer.java:948-950`; clear colour set at `MC/client/renderer/FogRenderer.java:206` |
| 2 | `renderSky(...)`: sky disc, sunrise fan, sun, moon, stars, dark disc below the horizon. All with depth writes off | call at `LevelRenderer.java:956`; body `:1587-1704`; `depthMask(false)` at `:1605`, restored `:1700` |
| 3 | NeoForge stage `AFTER_SKY` | `LevelRenderer.java:957`; `NF/client/event/RenderLevelStageEvent.java:158` |
| 4 | Terrain fog set up; sections culled and compiled | `LevelRenderer.java:959-963` |
| 5 | `renderSectionLayer(solid)`. At its HEAD: Distant Horizons draws its LODs and copies them onto the main colour (section 1.2). Also at its HEAD: the engine's opaque terrain and resolve | call `LevelRenderer.java:965`; `DH/neoforge/mixins/client/MixinLevelRenderer.java:28-45`; `WR/java/com/comedymonkey/aetheris/mixin/LevelRendererMixin.java:37-41` |
| 6 | `renderSectionLayer(cutoutMipped)`, then `(cutout)`. At cutout HEAD Distant Horizons runs its "vanilla fade, opaque" pass, which reads the game's depth and colour and writes the main target | `LevelRenderer.java:967-969`; `MixinLevelRenderer.java:49-50`; `DHRES/fade/gl/vanilla_fade.frag:160-221` |
| 7 | Entities, block entities | `LevelRenderer.java:1045`, `:1117` (stage dispatches) |
| 8 | `renderSectionLayer(translucent)` (Distant Horizons: deferred LOD translucents, only if deferring is on; the engine: its blended terrain), then `(tripwire)` (Distant Horizons: "vanilla fade, transparent") | `LevelRenderer.java:1196-1200`; `MixinLevelRenderer.java:45-52` |
| 9 | Particles, stage `AFTER_PARTICLES` | `LevelRenderer.java:1202-1203` |
| 10 | Vanilla clouds, only if the clouds option is not `OFF` | `LevelRenderer.java:1206-1213`; body `:1712-1780` |
| 11 | Weather, stage `AFTER_WEATHER`, world border | `LevelRenderer.java:1225-1230` |

Two things in `renderSky` matter for the design:

- A dimension can replace the whole sky: `level.effects().renderSky(...)` returning true skips everything (`LevelRenderer.java:1588-1589`; hook `NF/client/extensions/IDimensionSpecialEffectsExtension.java:38`). The same exists for clouds (`LevelRenderer.java:1713-1714`; `IDimensionSpecialEffectsExtension.java:29`).
- Vanilla draws no sky at all when the dimension is foggy at the camera or a boss fog is active (`isFoggy`, `LevelRenderer.java:952`, `:1591`), when the camera is in lava or powder snow, or when the player has Blindness or Darkness (`:1592-1593`, `:1706-1710`). The cleared fog colour is then the whole background.

### 1.2 Where Distant Horizons' pixels and depth live

| Fact | Evidence (Read) |
|---|---|
| The only render trigger is `@Inject(HEAD)` on `renderSectionLayer`; `solid` runs `ClientApi.renderLods()` | `DH/neoforge/mixins/client/MixinLevelRenderer.java:28-45`. No `priority` is set on the mixin (`:21`) |
| LODs are drawn into Distant Horizons' own framebuffer: its own RGBA8 colour texture and its own DEPTH32F depth texture | `DH/common/render/openGl/GlDhMetaRenderer_neoforge.java:173` (own framebuffer unless Optifine), `:197-198` (depth), `:212-218` (colour) |
| Its depth is reverse-Z without Iris: depth func `GL_GREATER` (516), cleared to the far value, which is 0 | `GlDhMetaRenderer_neoforge.java:112-116`, `:146-147`, `:253-261`; [A3] §1.3 for `getDepthDirection()` |
| The first pass clears that colour texture with alpha 0, so alpha 0 means "no LOD here" | `GlDhMetaRenderer_neoforge.java:257-261`, called from `DH/core/render/renderer/LodRenderer.java:120-124` |
| Its fog is applied only where its depth says something was drawn | `DHRES/fog/gl/apply.frag:24-40` |
| **Far fade**: a full-screen pass reads the game's main colour texture and Distant Horizons' colour. Where the LOD alpha is 0 it takes the game's colour; elsewhere it blends LOD colour toward the game's colour between 0.9 and 0.5 of the LOD far plane. The result is written back into Distant Horizons' colour texture | `DHRES/fade/gl/dh_fade.frag:60-91`; inputs bound at `DH/common/render/openGl/postProcessing/fade/GlDhFarFadeShader_neoforge.java:76-83` (`MC_RENDER.getGlColorTextureId()` on unit 1); distances `:47-51`; target `DH/common/render/openGl/postProcessing/fade/GlDhFarFadeRenderer_neoforge.java:76`. Runs whenever no Iris shader pack is in use: `LodRenderer.java:154-157` |
| **Copy**: a full-screen quad then copies Distant Horizons' colour texture onto the game's main framebuffer with depth test off and blend off. It writes colour only | `DH/common/render/openGl/postProcessing/copy/GlDhCopyShader_neoforge.java:42-57`; shader `DHRES/copy/gl/apply.frag:10-13`; called at `LodRenderer.java:186-190` |
| The game's depth buffer is never written by any of this | Follows from the three rows above: the LOD pass binds Distant Horizons' own framebuffer, and the copy disables depth test and has no depth output. [A3] headline fact 3 says the same |
| Vanilla clouds are switched off in the game's options on the first LOD frame (default config), and Fabulous is switched off | `LodRenderer.java:93-99`; `DH/common/wrappers/minecraft/MinecraftClientWrapper_neoforge.java:177-180` |
| Distant Horizons draws its own clouds as "generic objects" (boxes) in the LOD pass, into the same framebuffer, coloured from `getCloudColor`, placed at level max height + 100. On by default | `DH/core/render/renderer/CloudRenderHandler.java:123-133`, `:141`, `:175`, `:186`; `LodRenderer.java:128-141`; default `DH/core/config/Config.java:767` |
| Distant Horizons removes vanilla terrain fog by pushing fog start and end far away; sky fog is untouched | `DH/neoforge/mixins/client/MixinFogRenderer.java:22-35`; `DH/common/commonMixins/MixinVanillaFogCommon_neoforge.java:16-35` |
| LOD fog colour is the game's fog colour by default, or `ClientLevel.getSkyColor` in the other mode | `DH/core/render/renderer/FogRenderParamFactory.java:66-75`; default `Config.java:604-605`; getters `DH/common/wrappers/minecraft/MinecraftRenderWrapper_neoforge.java:84-105` |

So after step 5 of the frame, in the game's main target:

- **Colour** holds: sky where nothing was drawn, LOD terrain (already fogged, already faded into whatever sky was in the main colour at that moment) elsewhere, then near terrain drawn over the top.
- **Depth** holds near terrain only. An LOD pixel and a sky pixel both have the cleared far depth, 1.0.

The one place that knows which pixels are LODs is Distant Horizons' own depth texture.

Inferred, not stated in the earlier documents: because the far fade reads the main colour and the copy overwrites the whole screen, **the sky reaches the screen by passing through Distant Horizons' RGBA8 colour texture** on every frame Distant Horizons renders. The main target is 8-bit anyway ([A6] requirement D1), so nothing is lost today, but a sky drawn before the LODs can never be HDR.

Unknown: what Distant Horizons' own anti-aliasing pass (`LodRenderer.java:159-162`, on by default: `DH/core/config/Config.java:436`) does to sky pixels. It reads and writes Distant Horizons' colour texture (`DH/common/render/openGl/postProcessing/antialiasing/GlDhTaaShader_neoforge.java:95`, `GlDhTaaSharpenShader_neoforge.java:44-49`), but its fragment shaders are not in the dump: `distanthorizons-res/assets/distanthorizons/shaders/antialias/gl/` is empty.

### 1.3 What the Distant Horizons API offers

All of this is in [A3] §1.4 and was re-opened for the items the sky needs.

| Need | API | Evidence (Read) |
|---|---|---|
| LOD depth texture | `DhApi.Delayed.renderProxy.getDhDepthTextureGlId()` returns the GL id of Distant Horizons' DEPTH32F texture; fails with -1 before the first LOD frame. The id changes on resize | `DH/api/interfaces/render/IDhApiRenderProxy.java:27`; `DH/core/render/DhApiRenderProxy.java:110-116`; set every pass at `GlDhMetaRenderer_neoforge.java:134-135`, `:282-285`; recreated at `:187-205` |
| LOD colour texture | `getDhColorTextureGlId()` | `IDhApiRenderProxy.java:36`; `DhApiRenderProxy.java:126-132` |
| Depth convention | `getDepthDirection()`, `getDepthRange()` | `IDhApiRenderProxy.java:18-20` |
| The projection that depth was drawn with | `DhApiRenderParam.dhProjectionMatrix`, `dhModelViewMatrix`, `dhInverseMvmProjectionMatrix`, `nearClipPlane`, `farClipPlane`, delivered by the render events. Row-major; the object is reused, so copy it | [A3] §1.4 "DhApiRenderParam" |
| To be told when the LODs have been drawn | `DhApiBeforeRenderEvent` (before, cancellable) and `DhApiAfterRenderEvent` (after the frame's last LOD pass), both on the render thread inside the `renderSectionLayer` hook. `DhApiBeforeApplyShaderRenderEvent` fires just before the copy to the main target and can cancel it | `DH/core/api/internal/ClientApi.java:295-302`; `LodRenderer.java:186-190` |
| Change the LOD fog colour | `DhApiBeforeFogRenderEvent`: `event.value.getFogRenderParam().setFogColor(Color)`; one colour for the whole frame. Cancelling skips LOD fog | `DH/api/methods/events/abstractEvents/DhApiBeforeFogRenderEvent.java:10-39`; `DH/api/methods/events/sharedParameterObjects/DhApiMutableFogRenderParam.java:9`; fire site `LodRenderer.java:148-152` |
| Fog colour mode | `configs.graphics().fog().color()` | `DH/api/interfaces/config/client/IDhApiFogConfig.java:30` |
| Switch Distant Horizons' clouds off | `configs.graphics().genericRendering().cloudRenderingEnabled()`, or cancel the "Clouds" group in `DhApiBeforeGenericObjectRenderEvent` | `DH/api/interfaces/config/client/IDhApiGenericRenderingConfig.java:11`; fire site `DH/common/render/openGl/generic/GlGenericObjectRenderer.java:343`; Iris does the latter ([A3] §2.1, `setupGenericEvent`) |

Not found: any API that hands Distant Horizons a sky colour texture, a sky callback, or a stencil or mask of LOD pixels other than the depth texture. Looked in `DH/api/` (events under `methods/events/abstractEvents/`, `interfaces/render/`, `interfaces/override/rendering/`, `interfaces/config/client/`).

Not verified: whether generic objects (Distant Horizons' clouds, beacon beams) and transparent LOD water write Distant Horizons' depth. `GlGenericObjectRenderer.java` was searched for depth-mask calls and none matched, which suggests the terrain pass's depth state (test on, mask on, `GlDhMetaRenderer_neoforge.java:111-118`) is still in force, but the file was not read through.

### 1.4 How Iris coexists (prior art)

- With a shader pack, Iris keeps vanilla's order: the sky is drawn first, at the `renderSky` call, into the pack's targets (`IRIS/mixin/MixinLevelRenderer.java:197-221`). It does not move the sky after terrain.
- It redirects LODs into its own targets and cancels Distant Horizons' copy to the main target ([A3] §2.1, `setupBeforeApplyShaderEvent`). The pack's later full-screen passes decide what is sky using both depth buffers: Iris exposes Distant Horizons' depth to packs as the sampler `dhDepthTex` (`IRIS/samplers/IrisSamplers.java:77-78`) with the uniform `dhFarPlane` (`IRIS/uniforms/CommonUniforms.java:135`).
- It suppresses pieces of the vanilla sky with MixinExtras wrappers inside `renderSky`, closing the unused `MeshData` when it skips a draw (`IRIS/mixin/sky/MixinLevelRenderer_SunMoonToggle.java:26-41`), and cancels the whole of `renderSky` at HEAD in some cases (`IRIS/mixin/MixinLevelRenderer_Sky.java:25-38`).

So both routes in section 3 have a precedent: sky at vanilla's slot, and sky decided late from two depth buffers.

---

## 2. Is the belief right?

**Yes, as stated.** A pass that runs after the start of the solid terrain layer and writes sky into every pixel "with no engine terrain" erases the LODs.

Evidence:

1. LOD colour is in the main colour texture from the HEAD of the solid layer (`GlDhCopyShader_neoforge.java:42-57`).
2. LOD depth is not in the main depth texture. The LOD pass draws into Distant Horizons' own framebuffer (`GlDhMetaRenderer_neoforge.java:95-105`, `:173`, `:197-198`), and the copy to the main target has depth test off and writes no depth.
3. The main depth was cleared to far at `LevelRenderer.java:950` and only near terrain writes it afterwards. An LOD pixel is therefore indistinguishable from a sky pixel by main depth.
4. The engine's present test is "G-buffer albedo alpha is 0" (`WR/resources/assets/aetheris/shaders/terrain/resolve.frag:47-50`). The G-buffer only ever receives engine terrain, so that test is equivalent for this purpose: LOD pixels fail it exactly as sky pixels do. Today the resolve discards them, which is why LODs survive now ([06] §9). Replacing that `discard` with "write sky" is precisely the erasing case.

Two refinements:

- The belief is about **when**, not **whether**. A sky drawn at vanilla's sky slot (step 2) is before Distant Horizons' copy, so nothing is erased; Distant Horizons then draws over it and even fades its far edge into it (section 1.2, far fade).
- Distant Horizons' "vanilla fade" passes at the cutout and tripwire layers (steps 6 and 8) rewrite main-target colour from Distant Horizons' colour texture. Anything the engine writes into the main colour after the solid layer and wants kept near the LOD boundary has to survive those, or run after tripwire. This applies to a late sky pass too.

---

## 3. Design options

### Option A: draw the engine sky in vanilla's sky slot

The engine draws a full-screen sky into the main target at the point where vanilla would draw its sky, and vanilla's sky draws are skipped. Depth test off, depth write off. Then the frame continues unchanged: Distant Horizons draws and copies over it, the engine's terrain goes over that.

| | |
|---|---|
| Needs | One hook in `renderSky` (section 4). A sky shader evaluating view direction per pixel from the inverse of the projection and view rotation passed to `renderSky`. Sun and moon direction, weather and time (section 5). No Distant Horizons code at all |
| With Distant Horizons | LODs are untouched: they are drawn after. Their far edge fades into the engine sky per pixel, because the far fade reads the main colour (`dh_fade.frag:63-88`). LOD mountains correctly hide the sun and moon |
| Without Distant Horizons | Identical path; nothing to detect |
| Limits | The sky is 8-bit in the main target before anything else is drawn, and with Distant Horizons it round-trips through an RGBA8 texture. No HDR sun for bloom. The gradient needs dithering to avoid banding. Clouds drawn here would sit behind all terrain, so this slot suits sky, sun, moon and stars only |
| Could break | (1) Distant Horizons' anti-aliasing pass may soften or shimmer the sky (unknown, section 1.2). (2) Another mod that replaces the sky (Dailies, [A6] D6; a dimension's own `renderSky`) must win; handled by where the hook sits. (3) The engine must put GL state back as vanilla left it, since `AFTER_SKY` listeners and fog setup follow immediately |

### Option B: draw the sky late, masked by Distant Horizons' depth

The engine's resolve (or a pass after it) writes sky where there is neither engine terrain nor an LOD: main depth is far **and** Distant Horizons' depth is its empty value.

| | |
|---|---|
| Needs | `renderProxy.getDhDepthTextureGlId()` read each frame after the LOD pass (the id changes on resize); the empty value from `getDepthDirection()` (0 for reverse-Z; shader test as in `DHRES/fog/gl/apply.frag:26-35`); a `compat.dh` class loaded only when the mod is present, as [06] §3 already plans. For LOD distance (to haze LODs or put clouds in front of them): the matrices from `DhApiRenderParam`, reconstructing position as Distant Horizons does (`dh_fade.frag:37-54`) |
| With Distant Horizons | LODs are kept, pixel-exact. The sky can be evaluated in the engine's own lighting space, so it can be HDR once the engine has an HDR scene target |
| Without Distant Horizons | The mask is main depth alone; a constant "empty" stands in for the second sampler |
| Could break | (1) The far-fade problem: Distant Horizons has already blended the far LOD edge toward the **vanilla** sky that was in the main colour at the solid layer. Those pixels count as LOD, so the engine sky is not drawn there and a band of vanilla sky colour shows at the horizon. Fixing it means drawing the engine sky early as well (which is Option A), or skipping the far fade, which has no API switch (`LodRenderer.java:154-157`; [06] §6 lists it as needing a mixin). (2) The vanilla-fade passes at cutout and tripwire write the main colour after the engine's resolve (section 2). (3) Foreign pixels that write colour but not depth (the game's own sky-like effects, other mods' backgrounds) would be painted over; the mask only knows two depth buffers. (4) If generic objects do not write Distant Horizons' depth, its clouds and beacon beams would be erased (not verified, section 1.3) |

### Option C: Option B inside the phase 8 unified resolve

When [06] §3-5 is built, LODs are drawn into the engine's LOD G-buffer, Distant Horizons' copy to the main target is cancelled, and the resolve reads both depth buffers. "Sky" is then simply "neither buffer has geometry" ([06] §5), with no Distant Horizons colour, far fade or vanilla fade left in the frame. The sky is lit in HDR with everything else.

| | |
|---|---|
| Needs | All of phase 8, including the mixins that skip Distant Horizons' far fade, anti-aliasing and vanilla fade ([06] §6) |
| With Distant Horizons | Cleanest result; horizon haze on LODs and sky come from one function |
| Without Distant Horizons | Same resolve, one depth buffer |
| Could break | Everything [06] §10 lists. Not available until phase 8 |

---

## 4. Recommendation

**Build Option A now, and move the sky into the resolve (Option C) when phase 8 lands.** Write the sky as one shared shader function from the start so the move changes where it is called, not what it computes. Option B on its own is not recommended: without phase 8's control over Distant Horizons' passes it needs an early sky anyway to fix the far-fade band, at which point it is Option A plus extra risk.

For clouds, later: they cannot go in the sky slot (they would be behind all terrain). They belong where vanilla draws clouds, after translucents, and must be hidden by LOD mountains in front of them, so they need Distant Horizons' depth through `getDhDepthTextureGlId()`. That is the one piece of Option B worth building before phase 8, and only for clouds.

### 4.1 Where the engine sky is drawn, and how vanilla's is skipped

One injection inside `LevelRenderer.renderSky`, at the first call to `DimensionSpecialEffects.skyType()` (`LevelRenderer.java:1596`), cancellable:

- When the engine sky is on and `skyType()` is `NORMAL`: draw the engine sky, then cancel. Everything vanilla would draw (`:1599-1700`) is skipped in one step, and none of its state changes have happened yet (`depthMask(false)` is at `:1605`).
- Otherwise do nothing; vanilla continues (End sky at `:1597`, no sky for `NONE`).

Why this point rather than wrapping the `renderSky` call at `LevelRenderer.java:956`:

| Case | At `skyType()` inside `renderSky` | Wrapping the call at `:956` |
|---|---|---|
| A dimension's own sky renderer returns true (`:1588-1589`) | Never reached; the dimension's sky stands | Engine would have to guess; calling the hook to find out draws it |
| Foggy dimension, lava, powder snow, Blindness, Darkness (`:1591-1593`) | Never reached; the fog-coloured clear stands, as in vanilla | Engine must duplicate the conditions; `doesMobEffectBlockSky` is private (`:1706`) |
| Dailies replaces the sky at `renderSky` HEAD ([A6]) | If Dailies cancels there, the engine's hook is never reached, which is requirement D6. Whether it cancels is not recorded in [A6] | Dailies' hook would never run at all |

It is a cancelling `@Inject`, not a redirect or overwrite, so no other mod's injection point is removed. Iris does the same at `renderSky` HEAD (`MixinLevelRenderer_Sky.java:25`). If the rule "nothing but non-cancelling injections on `LevelRenderer`" is to be kept strictly, the alternative is one MixinExtras wrapper per vanilla draw, all in `renderSky`, each returning "draw" only when the engine sky is off:

| Vanilla draw | Call to wrap | Line |
|---|---|---|
| Sky disc | `VertexBuffer.drawWithShader` on `skyBuffer` | `LevelRenderer.java:1609` |
| Sunrise fan | `BufferUploader.drawWithShader(MeshData)` | `:1637` |
| Sun | `BufferUploader.drawWithShader(MeshData)` | `:1658` |
| Moon | `BufferUploader.drawWithShader(MeshData)` | `:1673` |
| Stars | `VertexBuffer.drawWithShader` on `starBuffer` | `:1679` |
| Dark disc below the horizon | `VertexBuffer.drawWithShader` on `darkBuffer` | `:1694` |

The three `BufferUploader` ones must close the `MeshData` when skipped, as Iris does (`MixinLevelRenderer_SunMoonToggle.java:35-41`). The engine sky would then be drawn from an ordinary injection before `:1609`. Six wrappers against one cancel; I recommend the cancel.

Clouds, when the engine has its own:

| Thing | How |
|---|---|
| Vanilla clouds | `@WrapWithCondition` on the `renderClouds` call at `LevelRenderer.java:1212`, returning false while engine clouds are on. Leaves the player's clouds option alone. With Distant Horizons the option is already `OFF` (section 1.2), so the call is not reached |
| A dimension's own cloud renderer | Wrapping the call skips it too (`:1713`). If that matters, wrap the two draws at `:1771` instead |
| Distant Horizons' clouds | `graphics().genericRendering().cloudRenderingEnabled().setValue(false, …)` on activate and `clearValue()` on deactivate, in `compat.dh` |

Until the engine has clouds, both are left as they are. With Distant Horizons that means its box clouds over the engine sky.

### 4.2 Switching back to vanilla

Every hook above asks one question at run time (engine active and engine sky enabled) and otherwise lets vanilla proceed. The mixins are always applied and do nothing when the answer is no, so switching the engine off restores vanilla's sky, sun, moon, stars and clouds on the next frame with no reload. Distant Horizons config overrides are API-layer values removed with `clearValue()` ([A3] §1.4), so the player's own settings are never edited. The engine never changes `options.cloudStatus()`.

The sky gets its own setting, separate from the engine's master switch, so it can be turned off alone if it misbehaves beside another mod.

---

## 5. One sky model for sky, fog and reflections

Today the engine takes two colours from the game: the fog colour as the horizon (`WR/java/.../integration/AetherisClient.java:142`, uniform `uFogColor`) and `ClientLevel.getSkyColor` as overhead (`:146`, uniform `uSkyColor`). `applyFog` mixes terrain toward `uFogColor` (`WR/resources/.../shaders/lib/terrain_frame.glsl:116-121`), and `surroundings()` builds reflections from the two (`lib/lighting.glsl:145-157`). They match the vanilla sky because vanilla's sky is built from the same two numbers. Once the engine draws its own sky they will not match unless they come from the same function.

### 5.1 The function

One GLSL library, `lib/sky.glsl`, with one entry point: radiance of the sky in a world direction, without the sun and moon discs. Inputs are a small block of frame uniforms:

| Input | Source (Read) |
|---|---|
| Sun and moon direction | `Level.getSunAngle` / `getTimeOfDay` (`MC/world/level/Level.java:517`, `MC/world/level/LevelTimeAccess.java:12`); the engine already derives its sun light from these (`SkyLight.of`, `AetherisClient.java:145`). Vanilla's rotation is at `LevelRenderer.java:1647-1648` |
| Moon phase | `LevelTimeAccess.getMoonPhase` (`LevelTimeAccess.java:16`); vanilla use at `LevelRenderer.java:1661` |
| Rain and thunder | `Level.getRainLevel`, `getThunderLevel` (`Level.java:998`, `:988`) |
| Star brightness | `ClientLevel.getStarBrightness` (`MC/client/multiplayer/ClientLevel.java:838`) |
| Lightning flash | `ClientLevel.getSkyFlashTime` (`ClientLevel.java:845`) |
| Biome tint | `ClientLevel.getSkyColor` (`ClientLevel.java:761`), which blends the biomes' sky colours around the camera, and the biome fog colour vanilla blends at `FogRenderer.java:95-101`. Used as tints on the model so modded biomes still colour the sky |

Callers:

| Caller | Call |
|---|---|
| Sky pass | `sky(viewDirection)` plus sun disc, moon, stars |
| Terrain fog (`applyFog`) | `sky(direction to the fragment, flattened to the horizon)` in place of `uFogColor.rgb`. A distant hill then fades into exactly the sky colour behind it, including the warm side at sunset, which a single fog colour cannot do |
| `surroundings()` | `sky(direction)` above the horizon in place of the `horizon`/`overhead` mix; the ground half stays. For rough surfaces, where it now averages three colours, take a wider average of the same function |
| Water and translucents (`forward.frag`) | Through `applyFog` and `surroundings()`, so they follow automatically |

Evaluating the function per pixel in three places is affordable if it is analytic. If it becomes a scattering integral, bake it once per frame into a small sky-view texture and have all four callers sample that; the texture's lower mips serve the blurred reflection.

### 5.2 Things outside the engine that use the fog colour

| Consumer | How it gets the engine's horizon colour |
|---|---|
| Vanilla-drawn things (entities, particles, weather, foreign translucents) and the clear colour | NeoForge `ViewportEvent.ComputeFogColor`: set red, green, blue to the sky model's horizon colour in the camera's look direction. Posted from `FogRenderer.setupColor` (`MC/client/renderer/FogRenderer.java:200`, `NF/client/ClientHooks.java:433-444`; setters `NF/client/event/ViewportEvent.java:208-240`). An event, so no mixin. Only override when the camera is not in a fluid and the player is not blinded; the event also carries underwater and lava fog colours |
| Distant Horizons' LOD fog | By default it uses the game's fog colour, obtained by calling `FogRenderer.setupColor` itself (`MinecraftRenderWrapper_neoforge.java:84-94`), which posts the same event. So the row above reaches LOD fog with no Distant Horizons code. Inferred from the two reads; confirm at run time. If the player has chosen "use sky colour" it calls `getSkyColor` instead (`FogRenderParamFactory.java:68-69`); to cover that, set the colour directly in `DhApiBeforeFogRenderEvent` |
| Distant Horizons' far fade | Nothing to do: it blends toward the pixels of the engine sky already in the main colour |

LOD fog is one colour per frame while the engine's terrain fog becomes directional, so at sunset LODs to the side of the sun will be fogged slightly off-colour until phase 8 puts LODs through the engine's own fog. The far fade hides most of it at the far edge.

---

## 6. Open questions and runtime tests

### For the project owner

1. **Sun and moon**: procedural discs, or the game's textures (`textures/environment/sun.png`, `moon_phases.png`, `LevelRenderer.java:156-157`) so resource packs still apply? Square or round?
2. **How far from vanilla's colours?** A physically based sky ignores biome sky and fog colours unless they are applied as tints (section 5.1). Should a modded biome with a purple sky still get one?
3. **The End and the Nether**: leave vanilla's (recommended for now), or design engine skies for them later?
4. **Clouds with Distant Horizons before engine clouds exist**: keep Distant Horizons' box clouds, or switch them off so the new sky is clean?
5. **Accept an 8-bit sky until phase 8?** Option A cannot give a sun bright enough to bloom. If a blooming sun is wanted sooner, phase 8 has to come first.
6. **Is one cancelling injection in `renderSky` acceptable**, or must `LevelRenderer` stay strictly non-cancelling (six wrappers instead, section 4.1)?

### Needs a run with Distant Horizons installed

| # | Question | Why it matters | Test |
|---|---|---|---|
| T1 | Which runs first at `renderSectionLayer` HEAD, Distant Horizons or the engine? Both mixins use the default priority. If the engine runs first, Distant Horizons' full-screen copy lands on top of the engine's terrain | Affects the engine today, not only the sky. [06] §9 assumes Distant Horizons is first; nothing on disk guarantees it | Capture a frame. If wrong or load-order dependent, give the engine's mixin an explicit priority so its HEAD hook runs after Distant Horizons'. Which direction the priority must go is inferred, not verified |
| T2 | Does Distant Horizons' anti-aliasing blur, sharpen or shimmer the engine sky and sun? | Shader source not in the dump | Toggle Distant Horizons' anti-aliasing and compare stills and motion |
| T3 | Does the LOD far edge fade cleanly into the engine sky? | Core claim of Option A, from reading `dh_fade.frag` | Look at the far horizon at noon and at sunset |
| T4 | Does `ViewportEvent.ComputeFogColor` reach LOD fog? | Section 5.2 | Set an obviously wrong colour and look at the LODs |
| T5 | Do the vanilla-fade passes at cutout and tripwire disturb anything the engine drew at the solid layer near the LOD boundary? | Read in the shader, never observed with the engine's terrain in the depth buffer | Frame capture at the boundary |
| T6 | Do Distant Horizons' clouds, beacon beams and LOD water write its depth texture? | Decides whether that depth is a complete mask for engine clouds | Read the depth texture in a debug view |
| T7 | Does Dailies cancel `renderSky` at HEAD when it replaces the sky? | Requirement D6 | Read the Dailies source (not in the analysis directory) or test an export with a keyed background |
| T8 | Banding in the sky gradient at 8 bits | Option A limit | Night and dusk stills, with and without dither |

### Not found

- A Distant Horizons API for supplying or masking the sky other than its depth texture (searched `DH/api/`).
- A Distant Horizons API switch for the far fade or its anti-aliasing ([A3] §1.4 found the same).
- Distant Horizons' anti-aliasing fragment shaders (`distanthorizons-res/assets/distanthorizons/shaders/antialias/gl/` is empty).
- Any injection into the `renderSky` or `renderClouds` call sites by Create, Flywheel, Veil, Sable, Aeronautics, Simulated, Offroad or Ponder (text search of their decompiled sources for `renderSky` and `renderClouds`; no matches). Dailies is not in the analysis directory.

## 7. Decisions by the project owner (2026-11-29)

Asked the questions of section 6, the owner chose:

- **Sun and moon: round, drawn by the engine** (not the game's textures; resource packs that change them will not apply while the engine draws the sky).
- **Sky colours: fully realistic.** The game's biome and dimension sky colours are not applied as tints.
- Not asked, and taken on this document's recommendation: the End and the Nether keep the game's sky for now.
- Still open: questions 4 to 6, and every runtime test with Distant Horizons (the owner has been asked for a run with it installed).
