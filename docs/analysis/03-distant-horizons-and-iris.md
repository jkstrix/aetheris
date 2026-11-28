# 03 — Distant Horizons 3.3.3 and Iris 1.8.12: verified source map for WorldRender

Scope: NeoForge 1.21.1. Everything below was read in the decompiled sources (Vineflower). Nothing is taken from memory of DH 2.x.

Source roots (abbreviated in the tables):

| Tag | Absolute root |
|---|---|
| `DH/` | `C:\Users\bones\AppData\Local\Temp\claude\963e6a0e2d4af93d\7880360a-1f4d-4c73-9d14-b49d5ed7eeea\scratchpad\analysis\distanthorizons\com\seibel\distanthorizons\` |
| `DHRES/` | `...\scratchpad\analysis\distanthorizons-res\` |
| `IRIS/` | `...\scratchpad\analysis\iris\net\irisshaders\iris\` |
| `IRISROOT/` | `...\scratchpad\analysis\iris\` |
| `MC/` | `...\scratchpad\analysis\minecraft-neoforge\net\minecraft\` |

Conventions used in this report:

- "Read" = the statement is a direct reading of the code cited.
- "Derived" = my own arithmetic or inference from code that was read. Check these at runtime before relying on them.
- The DH jar is a merged multi-loader jar. Many classes exist twice: `Foo` (Fabric) and `Foo_neoforge` (NeoForge). On NeoForge the `_neoforge` variants are the live ones (`NeoforgeMain extends AbstractModInitializer_neoforge`, `DependencySetup_neoforge.setRenderingApiBindings()` creates `GlDhRenderApiDefinition_neoforge`). Any mixin WorldRender writes into DH must target the `_neoforge` class names.
- GL enums appear as decimal constants in decompiled code. Ones used below: 36160 `GL_FRAMEBUFFER`, 36008/36009 read/draw framebuffer, 36064 `GL_COLOR_ATTACHMENT0`, 36096 `GL_DEPTH_ATTACHMENT`, 513 `GL_LESS`, 516 `GL_GREATER`, 256 `GL_DEPTH_BUFFER_BIT`, 16640 colour+depth bits, 33984 `GL_TEXTURE0`.

---

## Headline facts (read these first)

1. **DH 3.3.3 has a renderer backend abstraction** (`AbstractDhRenderApiDefinition`, enums `EDhApiRenderingEngine {AUTO, OPEN_GL, BLAZE_3D}`, `EDhApiRenderingApi {VULKAN, OPEN_GL}`). In this 1.21.1 jar only the OpenGL backend is real: every `common/render/blaze/*` class is an empty stub and `setUnsupportedConfigsBasedOnMcVersion()` forces `OPEN_GL`.
2. **DH renders from one mixin**: `@Inject(HEAD)` into `LevelRenderer.renderSectionLayer(RenderType,DDD,Matrix4f,Matrix4f)`. LOD terrain is drawn at the head of the `solid` layer, i.e. after sky and before any vanilla terrain. If WorldRender stops vanilla from calling `renderSectionLayer`, DH stops rendering (and stops uploading buffers).
3. **DH never writes the Minecraft depth buffer.** It draws into its own FBO (RGBA8 colour + DEPTH32F depth), then copies colour to the MC framebuffer with a plain copy shader. Vanilla terrain is drawn afterwards over the top. Overdraw near the player is prevented by a fragment `discard` on view distance, not by depth.
4. **Without Iris, DH depth is reverse-Z** (`GL_GREATER`, clear depth 0) with its own projection (own near/far). `glClipControl` is never called. With an Iris shader pack in use DH switches to forward-Z.
5. **The API is enough to redirect LOD terrain into a foreign G-buffer**: `IDhApiFramebuffer` + `IDhApiShaderProgram` overrides (or Iris's approach of binding its own program in `DhApiBeforeBufferRenderEvent`), cancel `DhApiBeforeTextureClearEvent`, cancel `DhApiBeforeApplyShaderRenderEvent`, disable SSAO and fog through config API values.
6. **Not reachable through the API**: the shadow-pass flag (hard-wired to `IIrisAccessor.isRenderingShadowPass()`), the far-clip fade pass, the TAA pass and the vanilla-fade passes (all gated only on "Iris shader pack in use" plus config entries that have no API accessor). See Part 3.
7. **Each LOD vertex carries**: block position (3 × u16), sky light and block light (4 bits each), RGBA8 colour (already tinted, and already direction-shaded unless `lodShading` is `DISABLED`), a material id (`EDhApiBlockMaterial`, 16 values), a face-normal index (0–5) and a 16-bit block-texture tile id. No UVs, no tangent, no per-pixel PBR data.

---

# Part 1 — Distant Horizons 3.3.3

## 1.1 Rendering entry points and call chain

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DHRES/DistantHorizons.neoforge.mixins.json` | — | `client` list | 14 client mixins, plugin `com.seibel.distanthorizons.neoforge.mixins.NeoforgeMixinPlugin`. Full list in 1.7. |
| `DH/neoforge/mixins/client/MixinLevelRenderer.java` | `MixinLevelRenderer` (`@Mixin(LevelRenderer.class)`) | `@Inject(at=@At("HEAD"), method="Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V") private void renderChunkLayer(RenderType, double x, double y, double z, Matrix4f modelViewMatrix, Matrix4f projectionMatrix, CallbackInfo)` | The only render trigger. Writes `ClientApi.RENDER_STATE.mcModelViewMatrix`, `.mcProjectionMatrix`, `.partialTickTime`, `.clientLevelWrapper` from the call arguments, then dispatches by render type (next rows). `@Shadow(remap=false) private ClientLevel level`. |
| same | same | body | `RenderType.solid()` → `ClientApi.INSTANCE.renderLods()`; `RenderType.translucent()` → `ClientApi.INSTANCE.renderDeferredLodsForShaders()`; `RenderType.cutout()` → `ClientApi.INSTANCE.renderFadeOpaque()`; `RenderType.tripwire()` → `ClientApi.INSTANCE.renderFadeTransparent()`. |
| `MC/client/renderer/LevelRenderer.java` | `LevelRenderer` | `renderLevel` lines 965–969, 1177–1179 (or 1196–1200) | Vanilla order: `renderSky` → `solid` → `cutoutMipped` → `cutout` → entities/block entities → `translucent` → `tripwire`. So DH order is: LOD opaque (+SSAO, fog, far fade, AA, copy to MC) **before** vanilla solid; vanilla-fade "opaque" before vanilla cutout; deferred LOD translucents before vanilla translucent; vanilla-fade "transparent" before tripwire. |
| `DH/neoforge/NeoforgeClientProxy.java` | `NeoforgeClientProxy` | `@SubscribeEvent afterLevelRenderEvent(RenderLevelStageEvent)` | Only used to record `MinecraftRenderWrapper_neoforge.INSTANCE.finalLevelFrameBufferId = glGetInteger(36006)` at `Stage.AFTER_LEVEL`. That value is only used when Optifine is present. DH does **not** render from NeoForge events. |
| `DH/core/api/internal/ClientApi.java` | `ClientApi` | `public void renderLods()`, `public void renderDeferredLodsForShaders()`, `private void renderLodLayer(boolean renderingDeferredLayer)` | `renderLods()` = `renderLodLayer(false)`, deferred = `renderLodLayer(true)`. Non-deferred call first runs `RenderThreadTaskHandler.INSTANCE.runRenderThreadTasks()` (this is where queued VBO uploads happen), camera-speed tracking, `CameraZoom.INSTANCE.update(RENDER_STATE)` (skipped only when Iris reports a shadow pass), and clears the render data cache when Iris shaders toggle. |
| same | same | render pass selection | `DhApiRenderProxy.INSTANCE.getDeferTransparentRendering()` true → pass is `OPAQUE` (first call) / `TRANSPARENT` (deferred call); false → `OPAQUE_AND_TRANSPARENT` and the deferred call does nothing. |
| same | same | event + renderer dispatch | Non-deferred: fires `DhApiBeforeRenderEvent` (param `RENDER_PARAMS`); if not cancelled `LodRenderer.INSTANCE.render(RENDER_PARAMS, profiler)`; fires `DhApiAfterRenderEvent` only if transparent rendering is not deferred. Deferred: fires `DhApiBeforeDeferredRenderEvent`; if not cancelled `LodRenderer.INSTANCE.renderDeferred(...)`; then `DhApiAfterRenderEvent` if deferring. |
| same | same | failure handling | Any `Exception` from the renderer sets `rendererDisabledBecauseOfExceptions = true`, prints chat errors, and DH stays off until the user toggles `Config.Client.quickEnableRendering`. **An exception thrown by WorldRender's override objects (shader/framebuffer) disables DH.** Exceptions inside API event handlers are caught and logged in `ApiEventInjector.fireAllEvents` and do not disable DH. |
| same | same | `renderFadeOpaque()`, `renderFadeTransparent()`, `private static boolean shouldRenderFade()` | Vanilla-fade passes. Opaque runs when `vanillaFadeMode == DOUBLE_PASS` or `lodOnlyMode`; transparent runs when `vanillaFadeMode != NONE` or `lodOnlyMode`. `shouldRenderFade()` returns false only when Iris has a shader pack in use (or Immersive Portals is rendering a portal). Renderer is `IDhVanillaFadeRenderer` → `GlVanillaFadeRenderer_neoforge`. |
| `DH/core/render/renderer/LodRenderer.java` | `LodRenderer` | `public void render(RenderParams, IProfilerWrapper)`, `public void renderDeferred(RenderParams, IProfilerWrapper)`, `private void renderTerrain(RenderParams, IProfilerWrapper, boolean runningDeferredPass)` | The frame sequence. See 1.2. |
| `DH/core/render/RenderParams.java` | `RenderParams extends DhApiRenderParam` | `update(EDhApiRenderPass, DhRenderState)` | Builds `dhProjectionMatrix` via `RenderUtil.setDhProjectionMatrix`, copies MC model-view as DH model-view, loads the DH level (`dhClientWorld.getOrLoadClientLevel`), fetches `renderBufferHandler`, `genericRenderer`, `lightmap`, `exactCameraPosition`, `vanillaFogEnabled`; `apiCopy` is the object handed to most API events. |

## 1.2 Frame sequence inside `LodRenderer.renderTerrain`

Read from `DH/core/render/renderer/LodRenderer.java`. First pass = `OPAQUE` or `OPAQUE_AND_TRANSPARENT`.

| Step | Code | API hook |
|---|---|---|
| 1 | `fireAllEvents(DhApiBeforeRenderSetupEvent.class, renderParams.apiCopy)` | Not cancellable. Iris swaps its overrides here. |
| 2 | `metaRenderer.runRenderPassSetup(renderParams)` | Picks shader program (override if bound), binds framebuffer (override if `overrideThisFrame()`), sets GL state, viewport, fills uniforms, fires `DhApiBeforeTextureClearEvent` and clears. Detail in 1.3. |
| 3 | First frame only: `MC.disableVanillaClouds()`, `MC.disableVanillaChunkFadeIn()`, `MC.disableFabulousTransparency()` if `Config.Client.Advanced.Graphics.overrideVanillaGraphicsSettings` (default true) | No API accessor for this config entry was found. |
| 4 | First pass: `renderBufferHandler.buildRenderList(renderParams)` | Frustum culling through `IDhApiCullingFrustum` / `IDhApiShadowCullingFrustum` overrides. |
| 5 | First pass: fires `DhApiBeforeTextureClearEvent` again (param `apiCopy`); if not cancelled `metaRenderer.clearDhDepthAndColorTextures(renderParams)` | Cancellable. The event therefore fires twice per first pass. |
| 6 | Opaque terrain: `terrainRenderer.render(renderParams, true, buffers, profiler)` | Fires `DhApiBeforeRenderPassEvent`, then per buffer `DhApiBeforeBufferRenderEvent`. |
| 7 | `genericRenderer.render(renderParams, profiler, true)` if `GenericRendering.enableGenericRendering` | Generic objects with SSAO enabled. |
| 8 | `ssaoRenderer.render(renderParams)` if `Config.Client.Advanced.Graphics.enableSsao` | API: `graphics().ambientOcclusion().enabled()`. |
| 9 | `genericRenderer.render(renderParams, profiler, false)` | Generic objects without SSAO. |
| 10 | Transparent terrain in the same pass if not deferring and `transparency == COMPLETE` | |
| 11 | `fireAllEvents(DhApiBeforeFogRenderEvent.class, fogParam)`; fog renders if `renderFog && !cancelled` | Cancellable; fires even when fog is disabled. |
| 12 | `farFadeRenderer.render(renderParams)` **if `IRIS_ACCESSOR == null || !IRIS_ACCESSOR.isShaderPackInUse()`** | No event, no config check. |
| 13 | `antiAliasRenderer.render(renderParams)` if `Config.Client.Advanced.Graphics.enableAntiAliasing` (default true) **and Iris shaders not in use** | No API accessor found for `enableAntiAliasing`. |
| 14 | Debug wireframes | |
| 15 | `fireAllEvents(DhApiBeforeApplyShaderRenderEvent.class, apiCopy)`; if not cancelled `metaRenderer.copyToMcTexture(renderParams)` | Cancellable. |
| 16 | `fireAllEvents(DhApiBeforeRenderCleanupEvent.class, apiCopy)`; `metaRenderer.runRenderPassCleanup(renderParams)` | Cleanup only unbinds lightmap, atlas and shader. |

Deferred pass (`TRANSPARENT`, only when `getDeferTransparentRendering()` is true): steps 1, 2, then transparent terrain (if `transparency == COMPLETE`), fog event + fog, then step 16. No SSAO, no far fade, no AA, no apply/copy.

Fog decision (read): `Boolean apiFogOverride = Config.Client.Advanced.Graphics.Fog.enableDhFog.getApiValue();` if non-null that value wins; otherwise `enableDhFog.get() | renderParams.vanillaFogEnabled`.

## 1.3 GPU usage

### Backend, GL requirements, state

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/core/wrapperInterfaces/render/AbstractDhRenderApiDefinition.java` | `AbstractDhRenderApiDefinition` | `getDepthDirection()`, `getDepthRange()`, `getRenderApi()`, `getRenderingEngine()`, `isNativeRenderer()`, `getMetaRenderer()`, `getTerrainRenderer()`, `getSsaoRenderer()`, `getFogRenderer()`, `getFarFadeRenderer()`, `getAntiAliasRenderer()`, `getVanillaFadeRenderer()`, `createGenericRenderer()`, `createVboWrapper(String)`, `bindRenderers()` | The backend abstraction. `bindRenderers()` registers each renderer in `SingletonInjector` under `IDhMetaRenderer`, `IDhTerrainRenderer`, `IDhSsaoRenderer`, `IDhFogRenderer`, `IDhFarFadeRenderer`, `IDhAntiAliasRenderer`, `IDhVanillaFadeRenderer`, `IDhTestTriangleRenderer`. `useSingleIbo()` is true except on macOS. |
| `DH/common/render/openGl/GlDhRenderApiDefinition_neoforge.java` | `GlDhRenderApiDefinition_neoforge` | `getDepthDirection()` | `IRIS_ACCESSOR != null && isShaderPackInUse() && !isReverseZDuringShaders() ? FORWARD_Z : REVERSE_Z`. Without Iris: always `REVERSE_Z`. |
| same | same | `getDepthRange()` | `NEG_ONE_TO_POS_ONE`. |
| same | same | `getRenderApi()` / `getRenderingEngine()` / `isNativeRenderer()` | `OPEN_GL` / `OPEN_GL` / `true`. |
| `DH/common/render/blaze/*.java` | e.g. `BlazeDhTerrainRenderer` | — | All are empty classes (4 lines) in this jar. Blaze3D backend is not present for 1.21.1. |
| `DH/common/AbstractModInitializer_neoforge.java` | `AbstractModInitializer_neoforge` | `setUnsupportedConfigsBasedOnMcVersion()` | `Config.Client.Advanced.Graphics.Experimental.renderingEngine.setMcVersionOverrideValue(EDhApiRenderingEngine.OPEN_GL)`. |
| `DH/common/render/openGl/glObject/GLProxy.java` | `GLProxy` | constructor, `versionInfoToString()` | Must be created on the render thread (crashes MC otherwise). Reports "openGL version 3.3+ … REQUIRED", "Vertex Attribute Buffer Binding (4.3) optional", "Buffer Storage (`ARB_buffer_storage`) optional". Fields: `bufferStorageSupported`, `vertexAttributeBufferBindingSupported`, `instancedArraysSupported`, `vertexAttribDivisorSupported`. `CHECK_GL_VERSION_ON_STARTUP = false`. All DH GLSL is `#version 330`. |
| same | same | upload method | `BUFFER_STORAGE` if supported; else `SUB_DATA` on NVIDIA, `DATA` otherwise; always `DATA` on macOS. |
| same | same | `Config.Client.Advanced.Debugging.OpenGl.overrideVanillaGLLogger` | If set, DH installs its own GL debug callback via `GLUtil.setupDebugMessageCallback`, replacing whatever was installed. It then logs GL errors from **all** mods. |
| `DH/common/render/openGl/glObject/GLState.java` | `GLState implements AutoCloseable` | `saveState()` | Saves/restores program, VAO, VBO, EBO, FBO, active texture, textures on units 0–3, FBO colour attachments 0 and 1 and depth attachment, blend enable/equations/funcs, scissor, depth test/mask/func, stencil, viewport, cull, polygon mode. |
| — | — | where `GLState` is used | Only around post-process steps (SSAO, fog, copy/apply, vanilla fade). The main terrain pass (`runRenderPassSetup` … `runRenderPassCleanup`) is **not** wrapped: after it, cull, blend func, depth func (`GL_GREATER` without Iris), depth mask, polygon mode, viewport, active texture and texture bindings are left changed. `copyToMcTexture` ends by binding the MC target framebuffer; if apply is cancelled the last bound framebuffer is whatever DH/your handlers left. WorldRender must reset its own GL state after DH runs. |

### Framebuffers, textures, depth

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/common/render/openGl/GlDhMetaRenderer_neoforge.java` | `GlDhMetaRenderer_neoforge implements IDhMetaRenderer` | `createRenderObjects()` | Creates `new GlDhFramebuffer()` (own FBO). Only when Optifine is present does it wrap the MC framebuffer instead (`usingMcFramebuffer = true`). |
| same | same | `createAndBindTextures()` | Size = `MC_RENDER.getTargetFramebufferViewportWidth/Height()` (= `Minecraft.getMainRenderTarget().viewWidth/viewHeight`). Fires `DhApiColorDepthTextureCreatedEvent` (deprecated), then `DhApiBeforeColorDepthTextureCreatedEvent` (deprecated), creates `new GlDhDepthTexture(w, h, EGlDhDepthBufferFormat.DEPTH32F)` and attaches it to DH's FBO **and to the bound `IDhApiFramebuffer` override** (`framebufferOverride.addDepthAttachment(id, false)`), creates colour texture `RGBA8 / UNSIGNED_BYTE / RGBA` and attaches it as colour 0 to DH's FBO **and** `framebufferOverride.addColorAttachment(0, id)`, then fires `DhApiAfterColorDepthTextureCreatedEvent`. Re-run whenever the MC viewport size changes. |
| `DH/common/render/openGl/glObject/texture/GlDhDepthTexture.java` | `GlDhDepthTexture` | constructor | Depth texture: NEAREST min/mag, CLAMP_TO_EDGE, base/max level 0. |
| `DH/common/render/openGl/GlDhMetaRenderer_neoforge.java` | same | `runRenderPassSetup(RenderParams)` | `shaderProgramForThisFrame = GlDhTerrainRenderer_neoforge.INSTANCE.getTerrainShaderProgram(); IDhApiShaderProgram o = OverrideInjector.INSTANCE.get(IDhApiShaderProgram.class); if (o != null && this.shaderProgramForThisFrame.overrideThisFrame()) shaderProgramForThisFrame = o;` — note `overrideThisFrame()` is called on DH's **default** program (always `true`), not on the override. A bound `IDhApiShaderProgram` is therefore always used; to stop overriding you must `unbind` it. Then `setGLState`, `bindLightmap` (texture unit 0), and if `Texture.enableTexturedLods` binds `GlBlockTextureAtlas` and publishes its id to `DhApiRenderProxy.getDhBlockRatioAtlasTextureGlId`. |
| same | same | `private void setGLState(DhApiRenderParam, boolean firstPass)` | Framebuffer: DH's own unless `OverrideInjector.INSTANCE.get(IDhApiFramebuffer.class)` is non-null and its `overrideThisFrame()` is true; `setActiveFramebufferId(framebuffer.getId()); framebuffer.bind()`. State: polygon fill, cull on, `glBlendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA)`, scissor off, depth test on, **depth func `GL_LESS` if `FORWARD_Z` else `GL_GREATER`**, depth mask on, `glViewport(0,0,mcW,mcH)` (skipped only in an Iris shadow pass). Binds the program; if a shader override exists calls `override.fillUniformData(param)` and then `shaderProgramForThisFrame.fillUniformData(param)` (so an active override gets it twice). Publishes active depth/colour texture ids to `DhApiRenderProxy`. Fires `DhApiBeforeTextureClearEvent`; if not cancelled: `glClearDepth(depthDirection.farDepth)` (0 for reverse-Z), clear colour = current GL clear colour with alpha 1, and `glClear(16640)` on the first pass (colour + depth of whatever FBO is bound, i.e. **your override FBO, all draw buffers**). |
| same | same | `clearDhDepthAndColorTextures(RenderParams)` | Second clear, same logic, clear-colour alpha 0. Runs unless the second `DhApiBeforeTextureClearEvent` is cancelled. |
| same | same | `copyToMcTexture(RenderParams)` | `GlDhCopyShader_neoforge.INSTANCE.render(renderParams)`. |
| `DH/common/render/openGl/postProcessing/copy/GlDhCopyShader_neoforge.java` | `GlDhCopyShader_neoforge` | `renderToFrameBuffer()` | Depth test off, blend off, samples `GlDhMetaRenderer_neoforge.INSTANCE.getActiveColorTextureId()` and draws a full-screen quad into `MC_RENDER.getTargetFramebuffer()` (= `Minecraft.getMainRenderTarget().frameBufferId`). A plain overwrite: no depth test, no depth write. |
| `DH/common/render/openGl/postProcessing/apply/GlDhApplyShader_neoforge.java` | `GlDhApplyShader_neoforge` | — | Depth-aware apply (`uSourceDepthTexture`, discards where DH depth equals the far value). In this jar it is referenced only by `GlTestTriangleRenderer*`; the normal path uses the copy shader. |
| `DH/common/wrappers/minecraft/MinecraftRenderWrapper_neoforge.java` | `MinecraftRenderWrapper_neoforge` | `getTargetFramebuffer()`, `getGlDepthTextureId()`, `getGlColorTextureId()`, `getTargetFramebufferViewportWidth/Height()`, `mcRendersToFrameBuffer()` | All read `Minecraft.getInstance().getMainRenderTarget()` (`frameBufferId`, `getDepthTextureId()`, `getColorTextureId()`, `viewWidth`, `viewHeight`). `mcRendersToFrameBuffer()` returns `true`. DH's idea of "the Minecraft target" is always the main render target; there is no API to point it elsewhere. |
| same | same | `getMcDepthDirection()` | `FORWARD_Z` unless Iris shader pack in use and `isReverseZDuringShaders()` (which the NeoForge `IrisAccessor` hard-codes to `false`). |
| `DH/core/util/RenderUtil.java` | `RenderUtil` | `setDhProjectionMatrix(DhApiMat4f updateMatrix, DhApiMat4f mcProjMat)` | Copies the MC projection, then overwrites `m22`/`m23` with DH clip planes. Near = `getNearClipPlaneInBlocks()`, clamped to at most 7.5 unless the camera is far above the world. Far = `getFarClipPlaneDistanceInBlocks()`. Forward-Z: `setClipPlanes(m, near, far, false)`; reverse-Z: `setClipPlanes(m, far, near, true)`. |
| same | same | `setClipPlanes(DhApiMat4f matrix, float nearClip, float farClip, boolean zZeroToOne)` | `matrix.m22 = (zZeroToOne ? farClip : farClip + nearClip) / (nearClip - farClip); matrix.m23 = (zZeroToOne ? farClip : farClip + farClip) * nearClip / (nearClip - farClip);` |
| same | same | `getFarClipPlaneDistanceInBlocks()` | Without Iris: `(lodChunkRenderDistanceRadius * 16 + 512) * 2`. With Iris loaded: `(chunkRenderDistance * 16 + 512) * sqrt(2)`. |
| same | same | `getNearClipPlaneInBlocks()` | `overdrawPrevention` config (< 0 = auto by vanilla render distance: 0.2 / 0.3 / 0.6 / 0.8 / 0.9; forced 0.2 when Iris shaders are in use), optionally reduced with camera speed (`reduceOverdrawWithFastMovement`), then `vanillaRenderDistance*16*overdraw` divided by `sqrt(1 + tan²(35°)·(aspect² + 1))`. `lodOnlyMode` → base 0.5. Exposed as `IDhApiRenderProxy.getNearClipPlaneDistanceInBlocks(float)`. |

Depth relationship summary (read + derived):

- DH LOD depth lives in DH's own DEPTH32F texture, id from `DhApi.Delayed.renderProxy.getDhDepthTextureGlId()`. It uses a different projection from Minecraft (same FOV/aspect terms, different near/far).
- DH never samples or writes MC depth during the LOD pass. MC depth is only read by the vanilla-fade shader.
- Derived (no `glClipControl` call exists anywhere in the DH sources): in reverse-Z mode the projection maps view-space near → NDC z = 1 and far → NDC z = 0, and with default GL depth range the stored value is `0.5 * ndcZ + 0.5`, so LOD depth lies in [0.5, 1.0] with 1.0 nearest and the cleared value 0.0 meaning "nothing drawn". DH's own shaders agree with this: they treat `depth == 0.0` (reverse) as empty and rebuild position with `ndc.xyz = vec3(texCoord, depth) * 2.0 - 1.0` then `uDhInvMvmProj * ndc` (see `fade/gl/vanilla_fade.frag`, `calcViewPosition`).

### LOD vertex format, buffers, draw calls

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/common/render/openGl/util/vertexFormat/GlVertexFormats.java` | `GlVertexFormats` | `POSITION_COLOR_BLOCK_LIGHT_SKY_LIGHT_MATERIAL_ID_NORMAL_INDEX` | Declared element list totals 16 bytes. The authoritative layout is the writer below. |
| `DH/core/dataObjects/render/bufferBuilding/LodQuadBuilder.java` | `LodQuadBuilder` | `private void putVertex(ByteBuffer bb, short x, short y, short z, int color, byte normalIndex, byte irisBlockMaterialId, byte skylight, byte blocklight, short textureTileId, int mx, int my, int mz)` | 16 bytes per vertex: `short x, y, z` (block units relative to the buffer's min corner); `short meta` = `(skylight % 16) \| (blocklight % 16) << 4 \| microOffset << 8` (micro-offset bits: x = 1 / 3, y = 4 / 12, z = 16 / 48 for +/−); `byte r, g, b, a` (a = 255 unless transparency enabled); `byte irisBlockMaterialId`; `byte normalIndex`; `short textureTileId`. |
| same | same | `putQuad(ByteBuffer, BufferQuad)` | `normalIndex = (byte) quad.direction.faceIndex`. Colour passes through `ColorUtil.applyShade(color, clientLevelWrapper.getShade(quad.direction))`. Error quads get normal 0, material 0, light 15/15. |
| `DH/common/render/openGl/terrain/GlDhTerrainShaderProgram_neoforge.java` | `GlDhTerrainShaderProgram_neoforge extends GlShaderProgram implements IDhApiShaderProgram` | `tryInit()` | Attribute names bound in order `{"vPosition", "color", "irisData"}` = locations 0, 1, 2. VAO: attr 0 = 4 × unsigned short, integer (not normalised); attr 1 = 4 × unsigned byte normalised; attr 2 = 4 × unsigned byte integer. Uses `GlVertexAttributePostGL43` (`glBindVertexBuffer`) when available, else `GlVertexAttributePreGL43`. |
| `DHRES/assets/distanthorizons/shaders/terrain/gl/vert.vert` | — | inputs | `in uvec4 vPosition; in vec4 color; in uvec4 irisData;` — `vNormalIndex = irisData.y; vTextureTileId = irisData.z \| (irisData.w << 8u);` material id is `irisData.x` (unused by DH's own shader). `meta = vPosition.a`; `lights = meta & 0xFFu`. |
| `DH/common/render/openGl/terrain/GlDhTerrainShaderProgram_neoforge.java` | same | `render(RenderParams, boolean opaquePass, SortedArraySet<LodBufferContainer>, IProfilerWrapper)` | Opaque: blend off. Transparent: blend on, `glBlendFuncSeparate(SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ONE, ONE_MINUS_SRC_ALPHA)`. `glColorMask(true,true,true,true)`. Fires `DhApiBeforeRenderPassEvent(apiCopy)`. Then for each `LodBufferContainer` with `buffersUploaded`: computes `MODEL_POS = minCornerBlockPos − exactCameraPosition`, `shaderProgramForThisFrame.bind()`, `.setModelOffsetPos(MODEL_POS)`, fires `DhApiBeforeBufferRenderEvent`, then per VBO: `vbo.bind(); vbo.getQuadIBO().bind(); shaderProgramForThisFrame.bindVertexBuffer(vbo.getId()); glDrawElements(GL_TRIANGLES, vertexCount * 1.5, iboType, 0)`. One draw call per VBO; no multi-draw, no indirect. Buffers are sorted near-to-far (`RenderBufferHandler.sortBufferContainersNearToFar`, Manhattan distance). |
| `DH/common/render/openGl/glObject/buffer/GLVertexBuffer.java` | `GLVertexBuffer extends GLBuffer implements IVertexBufferWrapper` | `uploadVertexBuffer(ByteBuffer, int)`, `getQuadIBO()`, static init | Quads (4 vertices) with a shared global quad index buffer `GLOBAL_QUAD_IBO` (per-VBO IBO on macOS). Max buffer size `LodQuadBuilder.getMaxBufferByteSize()`. Render loop takes `renderStampLock` read locks on VBO and IBO. |
| `DH/core/dataObjects/render/bufferBuilding/LodBufferContainer.java` | `LodBufferContainer` | `uploadBuffersAsync(...)` | Mesh data is built on DH worker threads; the GL upload is queued with `RenderThreadTaskHandler.INSTANCE.queueRunningOnRenderThread("LodBufferContainer VBO Upload", ...)` and executed from `ClientApi.renderLodLayer` on the render thread. Fields used by the renderer: `vboOpaqueWrappers`, `vboTransparentWrappers`, `minCornerBlockPos`, `buffersUploaded`, `pos`. |

### Shaders shipped (`DHRES/assets/distanthorizons/shaders/`)

| File | Used by | What it does |
|---|---|---|
| `terrain/gl/vert.vert` | `GlDhTerrainShaderProgram_neoforge` | Decodes position, micro-offset, optional earth curvature (`uEarthRadius`), samples `uLightMap` at `vec2(skyLight, blockLight)` where GLSL `skyLight = lights/16` and `blockLight = mod(lights,16)` and multiplies by vertex colour, applies `uCombinedMatrix`, optional TAA jitter (`uFrameMod8`). Uniforms: `uCombinedMatrix, uModelOffset, uWorldYOffset, uLightMap, uMircoOffset, uEarthRadius, uFrameMod8, uViewWidth, uViewHeight, uIsWhiteWorld`. |
| `terrain/gl/frag.frag` | same | Single output `fragColor`. Optional block-texture tile from `uBlockAtlas` (16 px tiles, tile id → `(id % 256, id / 256) * 16`, UV from `fract(vBlockPos)` and normal index, colour multiplied by `tile.rgb * 2`). **Near clip against vanilla terrain**: if `uDitherDhRendering`, Bayer 4×4 dither with `smoothstep(uClipDistance, uClipDistance * 1.5, viewDist)`; else `discard` when `viewDist < uClipDistance`. Optional procedural noise (`uNoiseEnabled`, `uNoiseSteps`, `uNoiseIntensity`, `uNoiseDropoff`). |
| `shared/gl/quad_apply.vert` | all post passes | Full-screen quad, `in vec2 vPosition; out vec2 texCoord`. |
| `copy/gl/apply.frag` | `GlDhCopyShader_neoforge` | `fragColor = texture(uCopyTexture, texCoord)`. |
| `apply/gl/apply.frag` | `GlDhApplyShader_neoforge` (test renderer only) | Copies colour where DH depth is not the far value; `uIsReverseZDepth`. |
| `ssao/gl/ao.frag`, `ssao/gl/apply.frag` | `GlDhSSAORenderer_neoforge` (+ `GlDhSSAOShader_neoforge`, `GlDhSSAOApplyShader_neoforge`) | SSAO from DH depth only (`uDhDepthTexture`, `uInvProj`, `uProj`, `uSampleCount`, `uRadius`, `uStrength`, `uMinLight`, `uBias`, `uFadeDistanceInBlocks`) into an R16F texture, then blurred apply (`uBlurRadius`, `uNearClipPlane`, `uFarClipPlane`) onto DH's active framebuffer. |
| `fog/gl/fog.frag`, `fog/gl/apply.frag` | `GlDhFogRenderer_neoforge` (+ `GlDhFogShader_neoforge`, `GlDhFogApplyShader_neoforge`) | Far fog + height fog from DH depth (`uInvMvmProj`, `uFogColor`, `uFarFog*`, `uHeightFog*`, `uCameraBlockYPos`, …) into an RGBA16 texture, then alpha-blended onto `GlDhMetaRenderer_neoforge.INSTANCE.getActiveFramebufferId()`. |
| `fade/gl/dh_fade.frag`, `fade/gl/apply.frag` | `GlDhFarFadeRenderer_neoforge` (+ `GlDhFarFadeShader_neoforge`, `GlDhFarFadeApplyShader`) | Far-clip fade: mixes DH colour toward the MC colour texture between 0.5× and 0.9× of DH's far plane, writes back to the DH active framebuffer. |
| `fade/gl/vanilla_fade.frag` | `GlVanillaFadeRenderer_neoforge` (+ `GlDhVanillaFadeShader_neoforge`) | Vanilla-terrain fade: reads MC depth, DH depth, MC colour, DH colour; where MC drew terrain, fades MC colour toward DH colour between `(nearClip+16)*1.5` and `(nearClip+16)*1.9` blocks; result is written to the MC main framebuffer. `uOnlyRenderLods` implements LOD-only mode. |
| `antialias/gl/taa.frag`, `antialias/gl/sharpen.frag` | `GlDhTaaRenderer_neoforge` | DH-only TAA + sharpen (bodies not read in detail). |
| `generic/gl/instanced/*.{vert,frag}`, `generic/gl/direct/*` | `GlGenericObjectRenderer` / `GlGenericObjectShaderProgram` | Generic box rendering (clouds, beacons, API boxes). Instanced attributes: `aColor`(1), `aScale`(2), `aTranslateChunk`(3), `aTranslateSubChunk`(4), `aMaterial`(5), `vPosition`. Uniforms include `uProjectionMvm`, `uSkyLight`, `uBlockLight`, `uLightMap`, per-face shading. |
| `debug/gl/*`, `test/gl/*` | wireframe / test triangle | Debug only. |
| `*/blaze/*.{vsh,fsh}` | — | Shaders for the Blaze3D backend, unused in this jar. |

## 1.4 Public API (`com.seibel.distanthorizons.api`)

### `DhApi`

`DH/api/DhApi.java`:

| Member | Type / value | Notes |
|---|---|---|
| `events` | `public static final IDhApiEventInjector` = `ApiEventInjector.INSTANCE` | `bind(Class<? extends IDhApiEvent>, IDhApiEvent)`, `unbind(Class, Class)`, `fireAllEvents(Class<U>, T)`. Multiple handlers per event allowed. |
| `overrides` | `public static final IOverrideInjector<IDhApiOverrideable>` = `OverrideInjector.INSTANCE` | `bind`, `unbind`, `unbindAll`, `get(Class)`, `get(Class, int priority)`, `clear()`. |
| `worldGenOverrides` | `IDhApiWorldGeneratorOverrideRegister` | Not relevant to rendering. |
| `getApiMajorVersion()` / `Minor` / `Patch` | `7` / `2` / `0` | |
| `getModVersion()` | `"3.3.3"` | |
| `getNetworkProtocolVersion()` | `16` | |
| `isDhThread()` | `Thread.currentThread().getName().startsWith("DH-")` | |
| `Delayed.configs` | `IDhApiConfig` | All `Delayed` fields are `null` until `Initializer.preConfigInit()` runs (`DH/core/Initializer.java` lines 98–107). Use them only after `DhApiAfterDhInitEvent`. |
| `Delayed.terrainRepo` | `IDhApiTerrainDataRepo` | |
| `Delayed.worldProxy` | `IDhApiWorldProxy` | |
| `Delayed.renderProxy` | `IDhApiRenderProxy` | |
| `Delayed.wrapperFactory` | `IDhApiWrapperFactory` | |
| `Delayed.customRenderObjectFactory` | `IDhApiCustomRenderObjectFactory` | |

`DH/api/methods/events/DhApiEventRegister.java`: `public static DhApiResult<Void> on(Class<? extends IDhApiEvent> eventInterface, IDhApiEvent eventHandlerImplementation)` and `off(Class<? extends IDhApiEvent>, Class<IDhApiEvent>)` are thin wrappers over `ApiEventInjector.INSTANCE.bind/unbind`.

### Event plumbing

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/api/methods/events/interfaces/IDhApiEvent.java` | `IDhApiEvent<T> extends IBindable` | `void fireEvent(DhApiEventParam<T>)`, `default boolean removeAfterFiring()` | Base. |
| `DH/api/methods/events/interfaces/IDhApiCancelableEvent.java` | `IDhApiCancelableEvent<T>` | `void fireEvent(DhApiCancelableEventParam<T>)` | Cancellable events receive `DhApiCancelableEventParam<T>` with `cancelEvent()` / `isEventCanceled()`. |
| `DH/api/methods/events/sharedParameterObjects/DhApiEventParam.java` | `DhApiEventParam<T>` | `public final T value` | |
| `DH/coreapi/DependencyInjection/ApiEventInjector.java` | `ApiEventInjector` | `fireAllEvents` | Result is the OR of all handlers' cancel flags. Handler exceptions are caught and logged. Param is copied per handler only if `getCopyBeforeFire()` is true (`DhApiRenderParam` and the nested render `EventParam`s return `false` and `copy()` returns `this`, so render params are shared mutable objects — do not keep references across frames). |
| same | same | `bind` | For `IDhApiOneTimeEvent` (only `DhApiAfterDhInitEvent`), a handler bound after the event already fired is fired immediately. |

### `DhApiRenderParam` (`DH/api/methods/events/sharedParameterObjects/DhApiRenderParam.java`)

Public fields: `EDhApiRenderPass renderPass; float partialTicks; float nearClipPlane; float farClipPlane; final DhApiMat4f mcProjectionMatrix, mcModelViewMatrix, mcInverseMvmProjectionMatrix, dhProjectionMatrix, dhModelViewMatrix, dhMvmProjMatrix, dhInverseMvmProjectionMatrix; int worldYOffset; IDhApiLevelWrapper clientLevelWrapper`.

Read from `update(...)`:

- `nearClipPlane` = `RenderUtil.getNearClipPlaneInBlocks()`, `farClipPlane` = `RenderUtil.getFarClipPlaneDistanceInBlocks()`, `worldYOffset` = level min height.
- `dhMvmProjMatrix = dhProjectionMatrix * dhModelViewMatrix`; `dhInverseMvmProjectionMatrix` = its inverse.
- **`mcInverseMvmProjectionMatrix` is set from the MC projection matrix only and inverted** (`this.mcInverseMvmProjectionMatrix.set(newMcProjectionMatrix); this.mcInverseMvmProjectionMatrix.invert();`). Despite the name it does not include the model-view matrix.
- The copy overload `update(DhApiRenderParam param)` passes `param.mcModelViewMatrix` for the DH model-view argument (they are equal in practice).
- `DhApiMat4f` fields are `m{row}{col}`; `putValuesInArray` writes row-major (`m00, m01, m02, m03, m10, …`). Transpose when handing to JOML/GL (DH itself uses `Matrix4f.setTransposed`).

### Events (`DH/api/methods/events/abstractEvents/`)

All are abstract classes; subclass and bind with `DhApi.events.bind(TheEvent.class, instance)`. Thread column: "render" = fired inside the `renderSectionLayer` injection on the render thread (read); "unverified" = fire site was located but the calling thread was not traced.

| Event class | Abstract method | Param type (`value`) | Cancellable | Fires (file:line of `fireAllEvents`) | Thread |
|---|---|---|---|---|---|
| `DhApiBeforeDhInitEvent` | `beforeDistantHorizonsInit(DhApiEventParam<Void>)` | `Void` | no | `common/AbstractModInitializer_neoforge.onInitializeClient/Server`, start | mod init |
| `DhApiAfterDhInitEvent` (one-time) | `afterDistantHorizonsInit(DhApiEventParam<Void>)` | `Void` | no | `AbstractModInitializer_neoforge.postInit()` after delayed setup | mod init |
| `DhApiBeforeRenderEvent` | `beforeRender(DhApiCancelableEventParam<DhApiRenderParam>)` | `DhApiRenderParam` (the internal `RenderParams` instance) | **yes** — skips the whole LOD pass | `core/api/internal/ClientApi.java` (non-deferred branch) | render |
| `DhApiBeforeDeferredRenderEvent extends DhApiBeforeRenderEvent` | same | same | **yes** | `ClientApi.java` (deferred branch) | render |
| `DhApiAfterRenderEvent` | `afterRender(DhApiEventParam<Void>)` | `Void` (null) | no | `ClientApi.java` after the last pass of the frame; fires even if the render was cancelled | render |
| `DhApiBeforeRenderSetupEvent` | `beforeSetup(DhApiEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | no | `core/render/renderer/LodRenderer.java`, first statement of each pass | render |
| `DhApiBeforeTextureClearEvent` | `beforeClear(DhApiCancelableEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | **yes** — skips `glClear` | twice: `GlDhMetaRenderer_neoforge.setGLState` and `LodRenderer.renderTerrain` | render |
| `DhApiBeforeRenderPassEvent` | `beforeRender(DhApiEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | no | `GlDhTerrainShaderProgram_neoforge.render`, once per opaque draw and once per transparent draw, after blend/cull state is set | render |
| `DhApiBeforeBufferRenderEvent` | `beforeRender(DhApiEventParam<DhApiBeforeBufferRenderEvent.EventParam>)` | `EventParam extends DhApiRenderParam` + `public DhApiVec3f modelPos` | no | same file, once per `LodBufferContainer`, after DH bound its program and set the model offset | render |
| `DhApiBeforeGenericRenderSetupEvent` | `beforeSetup(DhApiEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | no | `common/render/openGl/generic/GlGenericObjectRenderer.render` | render |
| `DhApiBeforeGenericObjectRenderEvent` | `beforeRender(DhApiCancelableEventParam<...EventParam>)` | `EventParam extends DhApiRenderParam` + `long boxGroupId; String resourceLocationNamespace; String resourceLocationPath` | **yes** — skips that box group | same, per box group | render |
| `DhApiBeforeGenericRenderCleanupEvent` | `beforeCleanup(DhApiEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | no | same | render |
| `DhApiBeforeFogRenderEvent` | `beforeRender(DhApiCancelableEventParam<DhApiBeforeFogRenderEvent.EventParam>)` | `getRenderParam()`, `getOriginalFogRenderParam()`, `getFogRenderParam()` → `DhApiMutableFogRenderParam` (setters for colour, far fog start/end/min/max/density/falloff, height fog fields) | **yes** — skips fog | `LodRenderer.renderTerrain`, both passes, even when fog is disabled | render |
| `DhApiBeforeApplyShaderRenderEvent` | `beforeRender(DhApiCancelableEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | **yes** — skips copy to MC framebuffer | `LodRenderer.renderTerrain`, end of first pass | render |
| `DhApiBeforeRenderCleanupEvent` | `beforeCleanup(DhApiEventParam<DhApiRenderParam>)` | `DhApiRenderParam` | no | `LodRenderer.renderTerrain`, end of each pass | render |
| `DhApiAfterColorDepthTextureCreatedEvent` | `onResize(DhApiEventParam<DhApiTextureCreatedParam>)` | `previousWidth, previousHeight, newWidth, newHeight` | no | `GlDhMetaRenderer_neoforge.createAndBindTextures`, after textures exist | render |
| `DhApiBeforeColorDepthTextureCreatedEvent` (`@Deprecated`) | `onResize(...)` | `DhApiTextureCreatedParam` | no | same, before creation | render |
| `DhApiColorDepthTextureCreatedEvent` (`@Deprecated`) | `onResize(DhApiEventParam<...EventParam>)` | nested `EventParam` with the same four ints | no | same, before creation (Iris 1.8.12 still uses this one) | render |
| `DhApiLevelLoadEvent` | `onLevelLoad(DhApiEventParam<...EventParam>)` | `public final IDhApiLevelWrapper levelWrapper` | no | `core/world/DhClientWorld.java:84`, `DhClientServerWorld.java:50`, `DhServerWorld.java:35` | unverified |
| `DhApiLevelUnloadEvent` | `onLevelUnload(...)` | `levelWrapper` | no | `DhClientWorld.java:166,189`, `DhClientServerWorld.java:138,151,157`, `DhServerWorld.java:66`, `AbstractDhServerWorld.java:92` | unverified |
| `DhApiWorldLoadEvent` / `DhApiWorldUnloadEvent` | `onWorldLoad` / `onWorldUnload` | empty `EventParam` | no | `core/api/internal/SharedApi.java:64` / `:78` (in `setDhWorld`) | unverified |
| `DhApiChunkModifiedEvent` | `onChunkModified(...)` | `levelWrapper, chunkX, chunkZ` | no | `core/level/AbstractDhLevel.java:156` | unverified |
| `DhApiChunkProcessingEvent` | `blockOrBiomeChangedDuringChunkProcessing(...)` | chunk pos, block pos, `currentBlock`, `currentBiome`, `setBlockOverride`, `setBiomeOverride` | no | `core/dataObjects/transformers/LodDataBuilder.java:121` | DH worker (unverified) |
| `DhApiBlockStateWrapperCreatedEvent` | `blockStateWrapperCreated(...)` | `getBlockStateWrapper()`, `setBlockMaterial(EDhApiBlockMaterial)`, `setOpacity(int)`, `setAllowApiColorOverride(boolean)`, `setAllowApiTextureOverride(boolean)` | no | `common/wrappers/block/BlockStateWrapper.java:123` | unverified |
| `DhApiBlockColorOverrideEvent` | `onBlockColorOverridden(...)` | level, data source, block state, biome, `getColorAsInt()`, `getTintColorAsInt()`, `getBaseColorAsInt()`, block pos, `setColor(...)` | no | `common/wrappers/block/ClientBlockStateColorCache.java:713` | unverified |
| `DhApiBlockTextureOverrideEvent` | `onBlockTextureOverridden(...)` | block state, `EDhApiDirection faceDirection`, 16×16 ARGB pixel get/set, `generateNewTextureFromBlock(...)` | no | `common/wrappers/block/ClientBlockStateTextureCache.java:62` | unverified |

Use by a third-party renderer: bind everything once inside a `DhApiAfterDhInitEvent` handler (as Iris does). All render events arrive on the render thread with a current GL context, so GL calls are legal inside them. `DhApiBlockStateWrapperCreatedEvent.setBlockMaterial` is the hook for assigning WorldRender-relevant material classes to modded blocks; `DhApiBlockColorOverrideEvent` lets WorldRender replace the baked albedo colour.

### Override system

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/api/interfaces/override/IDhApiOverrideable.java` | `IDhApiOverrideable extends IBindable` | `default int getPriority() { return 10; }` | |
| `DH/coreapi/interfaces/dependencyInjection/IOverrideInjector.java` | `IOverrideInjector<BindableType>` | `CORE_PRIORITY = -1`, `MIN_NON_CORE_OVERRIDE_PRIORITY = 0`, `DEFAULT_NON_CORE_OVERRIDE_PRIORITY = 10`; `bind(Class<? extends IDhApiOverrideable>, IDhApiOverrideable)`, `get(Class<T>)`, `get(Class<T>, int)`, `unbind(Class, IDhApiOverrideable)`, `unbindAll(Class)`, `clear()` | |
| `DH/coreapi/DependencyInjection/OverrideInjector.java` | `OverrideInjector` | `bind` | Priority −1 is reserved for classes in DH's own package (throws `IllegalArgumentException` otherwise); other negatives throw. **Binding an override with the same priority as an existing one for that interface replaces the existing one.** `get(Class)` returns the highest priority. Backing store is a plain `HashMap` — not thread-safe; bind/unbind on the render thread. |
| `DH/coreapi/DependencyInjection/OverridePriorityListContainer.java` | `OverridePriorityListContainer` | `sortList()` | Sorted descending by priority. |
| `DH/api/interfaces/override/rendering/IDhApiShaderProgram.java` | `IDhApiShaderProgram` | `boolean overrideThisFrame(); int getId(); void free(); void bind(); void unbind(); void fillUniformData(DhApiRenderParam); void setModelOffsetPos(DhApiVec3f); void bindVertexBuffer(int vbo);` | Terrain program override. `bindVertexBuffer` must attach the VBO to a VAO that describes the 16-byte format (1.3). Called per VBO. `overrideThisFrame()` of the override is not consulted (see 1.3). |
| `DH/api/interfaces/override/rendering/IDhApiFramebuffer.java` | `IDhApiFramebuffer` | `boolean overrideThisFrame(); void bind(); void addDepthAttachment(int textureId, boolean isCombinedStencil); int getId(); int getStatus(); void addColorAttachment(int textureIndex, int textureId); void destroy();` | Terrain target override; consulted in `setGLState` every pass (and `overrideThisFrame()` is honoured here). DH calls `addDepthAttachment`/`addColorAttachment(0, …)` on it only inside `createAndBindTextures()`, and only if it is bound at that moment. `getId()` becomes DH's "active framebuffer", which fog apply, SSAO apply and far-fade apply then draw into. |
| `DH/api/interfaces/override/rendering/IDhApiGenericObjectShaderProgram.java` | `IDhApiGenericObjectShaderProgram` | `boolean overrideThisFrame(); int getId(); void free(); void bind(DhApiRenderParam); void unbind(); void bindVertexBuffer(int); void fillIndirectUniformData(DhApiRenderParam, DhApiRenderableBoxGroupShading, IDhApiRenderableBoxGroup, DhApiVec3d); void fillSharedDirectUniformData(DhApiRenderParam, DhApiRenderableBoxGroupShading, IDhApiRenderableBoxGroup, DhApiVec3d); void fillDirectUniformData(DhApiRenderParam, IDhApiRenderableBoxGroup, DhApiRenderableBox, DhApiVec3d);` | Used in `GlGenericObjectRenderer.render` (same quirk: `overrideThisFrame()` is called on DH's default program). |
| `DH/api/interfaces/override/rendering/IDhApiCullingFrustum.java` | `IDhApiCullingFrustum` | `void update(int worldMinBlockY, int worldMaxBlockY, DhApiMat4f worldViewProjection); boolean intersects(int lodBlockPosMinX, int lodBlockPosMinZ, int lodBlockWidth, int lodDetailLevel);` | Parameter names taken from Iris's implementations. DH core binds `DhFrustumBounds` at priority −1 (`RenderBufferHandler` constructor). |
| `DH/api/interfaces/override/rendering/IDhApiShadowCullingFrustum.java` | `IDhApiShadowCullingFrustum extends IDhApiCullingFrustum` | — | DH core binds `NeverCullFrustum` at −1. |
| `DH/core/render/RenderBufferHandler.java` | `RenderBufferHandler` | `buildRenderList(RenderParams)` | `boolean isShadowPass = IRIS_ACCESSOR != null && IRIS_ACCESSOR.isRenderingShadowPass();` → shadow: `DhApi.overrides.get(IDhApiShadowCullingFrustum.class)`, disabled by `Culling.disableShadowPassFrustumCulling`; otherwise `DhApi.overrides.get(IDhApiCullingFrustum.class)`, disabled by `Culling.disableFrustumCulling`. `frustum.update(minY, minY + maxHeight, dhProjection * (mcModelView translated by −camera))`. |
| `DH/api/interfaces/override/levelHandling/IDhApiSaveStructure.java`, `.../worldGenerator/*` | — | — | Exist; not rendering-related; not read in detail. |

### `IDhApiRenderProxy` (`DH/api/interfaces/render/IDhApiRenderProxy.java`, impl `DH/core/render/DhApiRenderProxy.java`)

| Method | Behaviour (read from impl) |
|---|---|
| `DhApiResult<Boolean> clearRenderDataCache()` | For every loaded `IDhClientLevel`: `clearRenderCache()` → clears block colour cache and `quadtree.clearRenderDataCache()` (all LOD meshes rebuilt). Fails with "No world loaded" if no DH world. This is the "reload render data" entry point; DH has no dedicated reload event. |
| `EDhApiRenderingApi getRenderingApi() throws IllegalStateException` | `OPEN_GL` here. Throws until the render definition is bound. |
| `EDhApiRenderingEngine getRenderingEngine()` | `OPEN_GL`. |
| `boolean isNativeRenderer()` | `true`. |
| `EDhApiDepthRange getDepthRange()` | `NEG_ONE_TO_POS_ONE`. |
| `EDhApiDepthDirection getDepthDirection()` | `REVERSE_Z` unless Iris shader pack in use. Enum fields `nearDepth` / `farDepth` (`FORWARD_Z(0,1)`, `REVERSE_Z(1,0)`). |
| `DhApiResult<Integer> getDhDepthTextureGlId()` | `DhApiRenderProxy.activeOpenGlDhDepthTextureId`; fails (payload −1) before first render. Updated every pass in `setGLState`. Always DH's own DEPTH32F texture. |
| `@Deprecated default getDhDepthTextureId()` | Delegates to the above. |
| `DhApiResult<Integer> getDhColorTextureGlId()` | DH's RGBA8 colour texture id (or, with Optifine, attachment 0 of the bound FBO). |
| `@Deprecated default getDhColorTextureId()` | Delegates. |
| `DhApiResult<Integer> getDhBlockRatioAtlasTextureGlId()` | Id of `GlBlockTextureAtlas` (the 16 px block tile atlas indexed by the vertex `textureTileId`); only set when `Texture.enableTexturedLods` is on. |
| `getDhDepthTextureBlazeWrapper()`, `getDhColorTextureBlazeWrapper()`, `getDhBlockRatioAtlasTextureBlazeWrapper()` | Return `DhApiResult<IDhApiBlazeTextureWrapper>`; always fail on the GL backend (backing fields are never assigned in the GL path). |
| `void setDeferTransparentRendering(boolean)` / `boolean getDeferTransparentRendering()` | Plain field. When true, LOD translucents are drawn in a second pass at the head of vanilla `translucent`. |
| `float getNearClipPlaneDistanceInBlocks(float partialTicks)` | `RenderUtil.getNearClipPlaneInBlocks()`. This is the overdraw-prevention radius; DH's own shader adds 16 to it for `uClipDistance` unless `lodOnlyMode`. |

Thread: all of these read render-thread state; call from the render thread.

### Config API relevant to rendering

`IDhApiConfigValue<T>` (`DH/api/interfaces/config/IDhApiConfigValue.java`): `T getValue(); T getTrueValue(); T getApiValue(); @Deprecated boolean setValue(T); boolean setValue(T, String modName); boolean clearValue(); boolean getCanBeOverrodeByApi(); T getDefaultValue(); T getMaxValue(); T getMinValue(); void addChangeListener(Consumer<T>);`. `setValue` sets an API override layer on top of the user's value (does not edit the user's config file value); `clearValue()` removes it.

| API path (`DhApi.Delayed.configs…`) | Backing config (read in `DH/core/api/external/methods/config/client/*`) |
|---|---|
| `graphics().chunkRenderDistance()` `<Integer>` | `Graphics.Quality.lodChunkRenderDistanceRadius` |
| `graphics().renderingEnabled()` `<Boolean>` | `Debugging.rendererMode` via `RenderModeEnabledConverter` |
| `graphics().renderingMode()` `<EDhApiRendererMode>` | `Debugging.rendererMode` (`DEFAULT, DEBUG_TRIANGLE, DISABLED`) |
| `graphics().transparency()` `<EDhApiTransparency>` | `Graphics.Quality.transparency` (`DISABLED, COMPLETE`) |
| `graphics().overdrawPreventionRadius()` `<Float>` | `Graphics.Culling.overdrawPrevention` |
| `graphics().brightnessMultiplier()` / `saturationMultiplier()` `<Float>` | `Graphics.Quality.brightnessMultiplier` / `saturationMultiplier` — applied on the CPU when LOD colours are built (`ColumnRenderBufferBuilder.java:325-331`), so changing them needs a render-cache clear. |
| `graphics().lodShading()` `<EDhApiLodShading>` | `Graphics.Quality.lodShading` (`AUTO, ENABLED, DISABLED`) — baked directional shading, see 1.5. |
| `graphics().lodOnlyMode()` and `debugging().lodOnlyMode()` `<Boolean>` | `Debugging.lodOnlyMode` |
| `graphics().earthCurvatureRatio()` `<Integer>` | `Graphics.Experimental.earthCurveRatio` |
| `graphics().disableFrustumCulling()` / `disableShadowFrustumCulling()` `<Boolean>` | `Graphics.Culling.disableFrustumCulling` / `disableShadowPassFrustumCulling` |
| `graphics().caveCullingEnabled()`, `caveCullingHeight()`, `blocksToAvoid()`, `tintWithAvoidedBlocks()`, `getBiomeBlending()`, `maxHorizontalResolution()`, `verticalQuality()`, `horizontalQuality()`, `useCameraPositionForQualityDropOff()` | Corresponding `Graphics.Quality` / `Graphics.Culling` entries |
| `graphics().ambientOcclusion().enabled()` `<Boolean>` | `Graphics.enableSsao` |
| `graphics().fog().enableDhFog()` `<Boolean>` | `Graphics.Fog.enableDhFog` |
| `graphics().fog().drawMode()` `@Deprecated <EDhApiFogDrawMode>` | Same entry via `ApiFogDrawModeConverter` |
| `graphics().fog().enableVanillaFog()` `<Boolean>` | `Graphics.Fog.enableVanillaFog` (`disableVanillaFog()` is the deprecated inverted view) |
| `graphics().fog().color()` `<EDhApiFogColorMode>` | `Graphics.Fog.colorMode` |
| `graphics().fog().farFog()` → `farFogStartDistance, farFogEndDistance, farFogMinThickness, farFogMaxThickness, farFogFalloff, farFogDensity` | `Graphics.Fog.farFog*` |
| `graphics().fog().heightFog()` | `IDhApiHeightFogConfig` (interface exists; members not read) |
| `graphics().noiseTexture()` → `noiseEnabled, noiseSteps, noiseIntensity, noiseDropoff` | `Graphics.NoiseTexture.*` (only used by DH's own fragment shader) |
| `graphics().texture()` → `texturesEnabled, maxTexturedLodDetailLevel, blocksDontRenderTextureCsv, …` | `Graphics.Texture.*` |
| `graphics().genericRendering()` → `renderingEnabled, beaconRenderingEnabled, cloudRenderingEnabled` | `Graphics.GenericRendering.*` |
| `debugging()` → `debugRendering, debugKeybindings, renderWireframe, lodOnlyMode, debugWireframeRendering` | `Debugging.*` |

Config entries that affect WorldRender but have **no API accessor** in `IDhApiGraphicsConfig`: `Graphics.enableAntiAliasing`, `Graphics.Quality.vanillaFadeMode`, `Graphics.Quality.ditherDhFade`, `Graphics.overrideVanillaGraphicsSettings`, `Client.quickEnableRendering`.

### Terrain data, world and level wrappers

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/api/interfaces/data/IDhApiTerrainDataRepo.java` | `IDhApiTerrainDataRepo` | `getSingleDataPointAtBlockPos(IDhApiLevelWrapper, int, int, int, IDhApiTerrainDataCache)`, `getColumnDataAtBlockPos(IDhApiLevelWrapper, int, int, IDhApiTerrainDataCache)`, `getAllTerrainDataAtChunkPos(...)`, `getAllTerrainDataAtRegionPos(...)`, `getAllTerrainDataAtDetailLevelAndPos(IDhApiLevelWrapper, byte, int, int, IDhApiTerrainDataCache)`, `raycast(IDhApiLevelWrapper, double, double, double, float, float, float, int, IDhApiTerrainDataCache)` → `DhApiResult<DhApiRaycastResult>`, `overwriteChunkDataAsync(IDhApiLevelWrapper, Object[])`, `createSoftCache()` | CPU-side queries (impl `DH/core/api/external/methods/data/DhApiTerrainDataRepo.java`, 447 lines, not read in detail; thread-safety not verified). Possible uses: far-field heightfield for shadows/GI. Not a per-frame GPU path. |
| `DH/api/objects/data/DhApiTerrainDataPoint.java` | `DhApiTerrainDataPoint` | `public final byte detailLevel; int blockLightLevel; int skyLightLevel; int bottomYBlockPos; int topYBlockPos; IDhApiBlockStateWrapper blockStateWrapper; IDhApiBiomeWrapper biomeWrapper` | The stored LOD datum: a vertical span with block state, biome and two light levels. |
| `DH/api/interfaces/world/IDhApiWorldProxy.java` | `IDhApiWorldProxy` | `worldLoaded()`, `setReadOnly(boolean)`, `getReadOnly()`, `getSinglePlayerLevel()`, `getAllLoadedLevelWrappers()`, `getAllLoadedLevelsForDimensionType(...)`, `getAllLoadedLevelsWithDimensionNameLike(String)` | Most throw `IllegalStateException` if no world. |
| `DH/api/interfaces/world/IDhApiLevelWrapper.java` | `IDhApiLevelWrapper extends IDhApiUnsafeWrapper` | `getDimensionType()`, `getDimensionName()`, `getDhIdentifier()`, `getLevelType()`, `hasCeiling()`, `hasSkyLight()`, `getMaxHeight()`, `getMinHeight()`, `getRenderRegister()` → `IDhApiCustomRenderRegister`, `getDhSaveFolder()`, `getBlockColorPreApi(...)`, `getWrappedMcObject()` | `DhApiRenderParam.clientLevelWrapper` is one of these. |

### Generic object rendering

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/api/interfaces/render/IDhApiCustomRenderObjectFactory.java` | `IDhApiCustomRenderObjectFactory` | `createForSingleBox(String, DhApiRenderableBox)`, `createRelativePositionedGroup(String, DhApiVec3d, List<DhApiRenderableBox>)`, `createAbsolutePositionedGroup(String, List<DhApiRenderableBox>)` | From `DhApi.Delayed.customRenderObjectFactory`. |
| `DH/api/interfaces/render/IDhApiCustomRenderRegister.java` | `IDhApiCustomRenderRegister` | `void add(IDhApiRenderableBoxGroup) throws IllegalArgumentException; IDhApiRenderableBoxGroup remove(long id)` | Per level (`IDhApiLevelWrapper.getRenderRegister()`). |
| `DH/api/interfaces/render/IDhApiRenderableBoxGroup.java` | `IDhApiRenderableBoxGroup extends List<DhApiRenderableBox>` | `getId()`, `getResourceLocationNamespace()`, `getResourceLocationPath()`, `setActive`, `setSsaoEnabled`, `setOriginBlockPos`, `setPreRenderFunc(Consumer<DhApiRenderParam>)`, `setPostRenderFunc(...)`, `triggerBoxChange()`, `setSkyLight(int)`, `setBlockLight(int)`, `setShading(DhApiRenderableBoxGroupShading)` | Axis-aligned coloured boxes only. |
| `DH/api/objects/render/DhApiRenderableBox.java` | `DhApiRenderableBox` | `public DhApiVec3d minPos, maxPos; public Color color; public byte material;` | |
| `DH/common/render/openGl/generic/GlGenericObjectRenderer.java` | `GlGenericObjectRenderer` | `render(RenderParams, IProfilerWrapper, boolean renderingWithSsao)` | Instanced (`glDrawElementsInstanced`) or direct; blend enabled; DH's own clouds and beacon beams are box groups (Iris identifies clouds by `resourceLocationPath.equalsIgnoreCase("Clouds")`). Skipped entirely on macOS. |

## 1.5 Lighting data in LODs

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/core/dataObjects/render/bufferBuilding/LodQuadBuilder.java` | `LodQuadBuilder` | `putVertex` | Java packs **sky light in the low nibble, block light in the high nibble** of the light byte (`skylight \| blocklight << 4`), each 0–15. |
| `DHRES/.../terrain/gl/vert.vert` | — | light decode | GLSL names are swapped relative to Java: `skyLight = lights/16` (high nibble = Java block light), `blockLight = mod(lights,16)` (low nibble = Java sky light), lightmap sampled at `vec2(skyLight, blockLight)`. Net effect: U = block light, V = sky light, which is Minecraft's lightmap layout. Iris decodes the same way (`_vert_tex_light_coord = vec2(lights/16, lights mod 16)`). **For WorldRender: block light = `(meta >> 4) & 15`, sky light = `meta & 15`.** |
| `DH/neoforge/mixins/client/MixinLightTexture.java` | `MixinLightTexture` (`@Mixin(LightTexture.class)`) | `@Inject(at=@At("RETURN"), method="…LightTexture;updateLightTexture(F)V")` | Passes `lightPixels` (`NativeImage`) to `MinecraftRenderWrapper_neoforge.updateLightmap`. |
| `DH/common/wrappers/misc/LightMapWrapper_neoforge.java` | `LightMapWrapper_neoforge` | `uploadLightmap(NativeImage)` | DH keeps **its own GL copy** of the vanilla lightmap, one per dimension type, re-uploaded each time vanilla updates it. Bound to texture unit 0 during the terrain pass (`GlDhMetaRenderer_neoforge.bindLightmap`). Constants: `GL_DH_BOUND_INDEX = 0`, `GL_IRIS_BOUND_INDEX = 2`. |
| `DH/common/wrappers/world/ClientLevelWrapper_neoforge.java` | `ClientLevelWrapper_neoforge` | `public float getShade(EDhDirection)` | `AUTO` → `level.getShade(mcDir, true)` (vanilla directional shade); `ENABLED` → fixed 0.5 down / 1.0 up / 0.8 N-S / 0.6 E-W; `DISABLED` → 1.0. Multiplied into the vertex colour on the CPU. **For PBR, set `graphics().lodShading()` to `DISABLED`** so albedo is not pre-darkened, then clear the render cache. |
| `DH/core/dataObjects/render/bufferBuilding/ColumnRenderBufferBuilder.java` | — | lines 325–331 | Brightness/saturation multipliers are also baked into vertex colour. |
| `DH/api/enums/rendering/EDhApiBlockMaterial.java` | `EDhApiBlockMaterial` | `UNKNOWN(0), LEAVES(1), STONE(2), WOOD(3), METAL(4), DIRT(5), LAVA(6), DEEPSLATE(7), SNOW(8), SAND(9), TERRACOTTA(10), NETHER_STONE(11), WATER(12), GRASS(13), AIR(14), ILLUMINATED(15)` | The per-vertex material id (attribute 2, component x). This is all the material information a custom shader gets; roughness/metalness/emission must be mapped from these 16 classes by WorldRender. |
| `DHRES/.../terrain/gl/frag.frag` | — | `blockFaceUv()` comment | Normal index order: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east. Iris's table: `vec3[](vec3(0,-1,0),vec3(0,1,0),vec3(0,0,-1),vec3(0,0,1),vec3(-1,0,0),vec3(1,0,0))`. |

Summary: block light, sky light, face normal and material class are all available per vertex to a custom shader, so deferred PBR lighting of LODs is feasible. Albedo is a flat per-quad colour (biome-tinted average block colour), optionally modulated by a low-resolution tile from the "block ratio atlas". No emission value; `ILLUMINATED` and `LAVA` materials plus block light are the only emissive hints.

## 1.6 Fog, far clip, overdraw prevention, fades

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/neoforge/mixins/client/MixinFogRenderer.java` | `MixinFogRenderer` (`@Mixin(FogRenderer.class)`) | `@Inject(at=@At("RETURN"), method="…FogRenderer;setupFog(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/FogRenderer$FogMode;FZF)V") private static void disableSetupFog(...)` | If `MixinVanillaFogCommon_neoforge.cancelFog(camera, fogMode)`: `RenderSystem.setShaderFogStart(4.206942E14F); RenderSystem.setShaderFogEnd(4.206942E19F); ClientApi.RENDER_STATE.vanillaFogEnabled = false;` else `vanillaFogEnabled = true`. |
| `DH/common/commonMixins/MixinVanillaFogCommon_neoforge.java` | `MixinVanillaFogCommon_neoforge` | `public static boolean cancelFog(Camera, FogMode)` | False if `!Config.Client.quickEnableRendering`. Otherwise true only when: no Blindness effect, camera not in fluid, `fogMode == FOG_TERRAIN`, `!isFogStateSpecial()`, `!Fog.enableVanillaFog`, and not rendering an Immersive Portals portal. So by default **DH removes vanilla terrain fog** by pushing fog start/end to huge values. `FOG_SKY` is untouched. |
| `DH/neoforge/mixins/client/MixinGameRenderer.java` | `MixinGameRenderer` | `@Mixin(Entity.class)`, empty body | Stub. **DH does not modify the vanilla projection or far plane on 1.21.1.** It builds a separate projection (`RenderUtil.setDhProjectionMatrix`). |
| `DH/core/render/renderer/FogRenderParamFactory.java` | `FogRenderParamFactory` | `getRenderParam(RenderParams)` | Builds the fog parameters from config; colour = sky colour if `colorMode == USE_SKY_COLOR` (and fog state not special) else `MC_RENDER.getFogColor(partialTicks)` (which calls `FogRenderer.setupColor(...)` — a side effect on `RenderSystem` fog colour every frame). When fog state is special (in fluid, blind) fog is forced to full. |
| `DH/common/render/openGl/terrain/GlDhTerrainShaderProgram_neoforge.java` | same | `fillUniformData` | `uClipDistance = RenderUtil.getNearClipPlaneInBlocks() + 16` (no +16 in `lodOnlyMode`); `uDitherDhRendering = Graphics.Quality.ditherDhFade`. This discard is the whole overdraw-prevention mechanism for DH's own shader. A replacement shader must implement its own (Iris passes `clipDistance = getNearClipPlaneDistanceInBlocks(partialTicks)` to packs). |
| `DH/common/render/openGl/postProcessing/fade/GlVanillaFadeRenderer_neoforge.java`, `GlDhVanillaFadeShader_neoforge.java` | — | `render(RenderParams)`, `onApplyUniforms`, `onRender` | Vanilla-terrain fade. Reads `MC_RENDER.getGlDepthTextureId()`, DH depth, `MC_RENDER.getGlColorTextureId()`, DH colour; renders into its own RGBA16 texture, then `GlDhFarFadeApplyShader` copies that into `MC_RENDER.getTargetFramebuffer()`. Wrapped in `GLState`. Fade range `(near+16)*1.5 … (near+16)*1.9`. |
| `DH/common/render/openGl/postProcessing/fade/GlDhFarFadeRenderer_neoforge.java`, `GlDhFarFadeShader_neoforge.java`, `GlDhFarFadeApplyShader.java` | — | `render(RenderParams)` | Far-clip fade. Reads DH depth, `MC_RENDER.getGlColorTextureId()` and DH colour; writes to `GlDhMetaRenderer_neoforge.INSTANCE.getActiveFramebufferId()` — **the override framebuffer when one is active**. Not wrapped in `GLState`; leaves depth test enabled. |

## 1.7 Threading and lifecycle

| File | Class | Method / field | Finding |
|---|---|---|---|
| `DH/core/util/threading/DhThreadFactory.java` | `DhThreadFactory` | constructor | Thread names are `"DH-" + name + " Thread"`. `DhApi.isDhThread()` tests the `DH-` prefix. |
| `DH/core/util/threading/ThreadPoolUtil.java` | `ThreadPoolUtil` | `getFileHandlerExecutor()`, `getRenderLoadingExecutor()`, `getUpdatePropagatorExecutor()`, `getWorldGenExecutor()`, `getCleanupExecutor()`, `getBeaconCullingExecutor()`, `getNetworkCompressionExecutor()`, `networkClientHandlerExecutor()`, `getFullDataMigrationExecutor()`, `getChunkToLodBuilderExecutor()`, `setupThreadPools()`, `shutdownThreadPools()` | Worker pools (several share a `PriorityTaskPicker`). Sizes/config not read. |
| `DH/core/render/RenderThreadTaskHandler.java` | `RenderThreadTaskHandler` | `queueRunningOnRenderThread(String, Runnable)`, `runRenderThreadTasks()`, `isCurrentThread()` | GL work from worker threads is queued here and drained inside `ClientApi.renderLodLayer(false)`; there is a fallback path via `mcClient.executeOnRenderThread(...)` (line 121, conditions not read). |
| `DH/common/AbstractModInitializer_neoforge.java` | `AbstractModInitializer_neoforge` | `onInitializeClient()` | Order: client bindings → fire `DhApiBeforeDhInitEvent` → `startup()` (`Initializer.preConfigInit()`, which assigns `DhApi.Delayed.*`) → register proxies → `initializeModCompat()` → config → `logIncompatibilityWarnings()` → `setDisabledDhConfigBasedOnMods()` → `postConfigInit()` → `postInit()` (fires `DhApiAfterDhInitEvent`) → `postClientInit()` (runs `DependencySetup_neoforge.setRenderingApiBindings()` on a thread named "DH-PostClientInit Thread" and joins it). Called from a mod-bus listener in `NeoforgeMain` (event type erased by the decompiler). |
| `DH/neoforge/mixins/client/MixinClientPacketListener.java` | `MixinClientPacketListener` | `handleLogin` RETURN → `ClientApi.INSTANCE.onClientOnlyConnected()`; `close()` HEAD → `ClientApi.INSTANCE.onClientOnlyDisconnected()` | Multiplayer world lifecycle: creates/closes `DhClientWorld` via `SharedApi.setDhWorld` (which fires `DhApiWorldLoadEvent` / `DhApiWorldUnloadEvent`). |
| `DH/core/render/RenderParams.java` | `RenderParams` | `update` | The DH client level for the current `ClientLevel` is loaded lazily on the render thread: `dhClientWorld.getOrLoadClientLevel(clientLevelWrapper)`. |
| `DH/core/api/internal/ClientApi.java` | `ClientApi` | `renderLodLayer` | Calls `DhApi.Delayed.renderProxy.clearRenderDataCache()` when Iris's "shader pack in use" state flips. There is no public "render data reloaded" event. |

## 1.8 NeoForge client mixins (complete list) and mod detection

From `DHRES/DistantHorizons.neoforge.mixins.json`, sources in `DH/neoforge/mixins/client/`.

| Mixin | Target | Method / injection | Purpose |
|---|---|---|---|
| `MixinLevelRenderer` | `LevelRenderer` | `renderSectionLayer(...)` `@Inject HEAD` | All DH rendering (1.1). |
| `MixinFogRenderer` | `FogRenderer` | `setupFog(Camera, FogMode, float, boolean, float)` `@Inject RETURN` (static) | Disables vanilla terrain fog (1.6). |
| `MixinLightTexture` | `LightTexture` | `updateLightTexture(F)V` `@Inject RETURN`; `@Shadow @Final NativeImage lightPixels` | Copies the lightmap (1.5). |
| `MixinClientPacketListener` | `ClientPacketListener` | `handleLogin(ClientboundLoginPacket)` RETURN; `close()` HEAD | Client world connect/disconnect. |
| `MixinDebugScreenOverlay` | `DebugScreenOverlay` | `getSystemInformation()` RETURN | Adds F3 lines. |
| `MixinMinecraft` | `Minecraft` | `@Redirect` of `Runnable.run()` in `onGameLoadFinished(Minecraft$GameLoadCookie)`; `close()` HEAD | Update screen / auto-updater. |
| `MixinOptionsScreen` | `OptionsScreen` | `init()` RETURN | Adds the DH config button. |
| `MixinMain` | `net.minecraft.client.main.Main` | `main([Ljava/lang/String;)V` HEAD | Empty body. |
| `MixinIrisFrameBuffer` | `net.irisshaders.iris.gl.framebuffer.GlFramebuffer` (`remap=false`, applied only if that class exists) | `@Redirect` of `IrisRenderSystem.framebufferTexture2D(IIIIII)V` in `addDepthAttachment` | Detaches `GL_DEPTH_ATTACHMENT` (36096) and `GL_DEPTH_STENCIL_ATTACHMENT` (36128) before Iris attaches a new depth texture. |
| `MixinImmersivePortalsRenderStates` | `qouteall.imm_ptl.core.render.context_management.RenderStates` (`@Pseudo`, applied only if present) | `updatePreRenderInfo` HEAD | Immersive Portals compat. |
| `MixinGameRenderer`, `MixinChunkSectionsToRender`, `MixinProjectionMatrixBuffer`, `MixinSharedConstants` | `Entity` | no members | Empty placeholders for other MC versions. |

`NeoforgeMixinPlugin.shouldApplyMixin` → `AbstractDhMixinPlugin.shouldApplyDhMixin`: only gates the Immersive Portals and Iris framebuffer mixins by class presence.

Server-side mixins also listed in the JSON (`server.MixinChunkGenerator`, `MixinChunkMap`, `MixinServerPlayer`, `MixinTFChunkGenerator`, `MixinTracingExecutor`, `MixinUtilBackgroundThread`, `MixinLevelTicks`) were not read; they concern world generation.

Mod detection on NeoForge (`DH/neoforge/NeoforgeMain.java`, `initializeModCompat()`): `tryCreateModCompatAccessor` for `"optifine"`, `"c2me"`, Immersive Portals ids, `"chunky"`, `"iris"`. **There is no Sodium accessor on NeoForge** (`ISodiumAccessor` exists as an interface and a Fabric `SodiumAccessor` exists; neither is bound in `NeoforgeMain`). No Oculus or Embeddium detection is present in the NeoForge code path.

What changes when Iris (mod id `iris`) is loaded — every site found:

| File | Condition | Effect |
|---|---|---|
| `AbstractModInitializer_neoforge.setDisabledDhConfigBasedOnMods()` | Iris loaded | `Graphics.Quality.transparency.setApiValue(COMPLETE, "Distant Horizons / Iris")`. |
| `AbstractModInitializer_neoforge.logIncompatibilityWarnings()` | Iris loaded | Rendering engine `BLAZE_3D` → crash with message; `AUTO` → forced `OPEN_GL`. |
| `GlDhRenderApiDefinition_neoforge.getDepthDirection()` | shader pack in use | `FORWARD_Z` (depth func `GL_LESS`, clear depth 1). |
| `RenderUtil.getNearClipPlaneInBlocks()` | shader pack in use | auto overdraw = 0.2. |
| `RenderUtil.getFarClipPlaneDistanceInBlocks()` | Iris loaded | `(dist*16 + 512) * sqrt(2)` instead of `* 2`. |
| `RenderBufferHandler.buildRenderList` | `isRenderingShadowPass()` | Uses `IDhApiShadowCullingFrustum` and separate counters. |
| `GlDhMetaRenderer_neoforge.setGLState` | `isRenderingShadowPass()` | Does not reset the viewport. |
| `ClientApi.renderLodLayer` | `isRenderingShadowPass()` | Does not update `CameraZoom`. Shader toggle → render cache clear. |
| `LodRenderer.renderTerrain` | shader pack in use | Skips far-clip fade and anti-aliasing. |
| `ClientApi.shouldRenderFade()` | shader pack in use | Skips both vanilla-fade passes. |
| `GlDhTerrainShaderProgram_neoforge.fillUniformData` | shader pack in use | TAA jitter off (`frameIndexMod8 = -1`). |
| `GlDhTerrainShaderProgram_neoforge.render` | Iris loaded | Forces face culling on after `DhApiBeforeRenderPassEvent`. |
| `GLProxy` static init | Iris loaded | GL errors are not sent to chat. |

Optifine: DH renders into the framebuffer that is bound at `AFTER_LEVEL` instead of its own FBO (`usingMcFramebuffer`). Chunky/C2ME: thread-count and `disableUnchangedChunkCheck` overrides. Alex's Caves, WWOO: warnings only. `neoforge.mods.toml` declares `ssrd` versions `[*,1.8.6]` incompatible.

---

# Part 2 — How Iris 1.8.12 integrates with DH

Iris declares Sodium as a **required** dependency on NeoForge (`…\analysis\iris-res\META-INF\neoforge.mods.toml`: `modId = "sodium"`, `type = "required"`, `versionRange = "[0.6,)"`; `embeddium` is `incompatible`). There is no Sodium-absent path in this jar.

## 2.1 Classes in `IRIS/compat/dh/`

| File | Class | Method / field | Finding |
|---|---|---|---|
| `IRIS/compat/dh/DHCompat.java` | `DHCompat` | `public static void run()` | Called from `IRIS/Iris.java` line 640. If `IrisPlatformHelpers.getInstance().isModLoaded("distanthorizons")`, resolves `DHCompatInternal` and `LodRendererEvents` **reflectively** (`Class.forName` + `MethodHandles`) and invokes `LodRendererEvents.setupEventHandlers()`. `DHCompat` itself imports no DH class, so it is safe to load when DH is absent. Sets `dhPresent = false` otherwise. |
| same | same | `getProjection()`, `getFarPlane()`, `getNearPlane()`, `getRenderDistance()`, `checkFrame()`, `hasRenderingEnabled()`, `getDepthTex()`, `getDepthTexNoTranslucent()`, `clearPipeline()` | Safe facades returning defaults when DH is absent. `getProjection()` = `new Matrix4f().setPerspective(gbufferProjection.perspectiveFov(), m11/m00, getNearPlane(), getFarPlane())`. |
| `IRIS/compat/dh/DHMixinConfigPlugin.java` | `DHMixinConfigPlugin` | `shouldApplyMixin` | `IrisPlatformHelpers.getInstance().isModLoaded("distanthorizons")` gates the whole `mixins.iris.compat.dh.json` config. |
| `IRIS/compat/dh/LodRendererEvents.java` | `LodRendererEvents` | `setupEventHandlers()` | Binds a `DhApiAfterDhInitEvent`; inside it binds all handlers below and reads `Delayed.configs.graphics().renderingEnabled().getValue()`. |
| same | same | `setupSetDeferredBeforeRenderingEvent()` | `DhApiBeforeRenderEvent`: `Delayed.renderProxy.setDeferTransparentRendering(Iris.isPackInUseQuick() && shouldOverride)`; `Delayed.configs.graphics().fog().drawMode().setValue(shouldOverride ? FOG_DISABLED : FOG_ENABLED)` (deprecated single-argument `setValue`). |
| same | same | `setupReconnectDepthTextureEvent()` | `DhApiBeforeTextureClearEvent`: `Delayed.renderProxy.getDhDepthTextureId()` (deprecated alias) → `DHCompatInternal.reconnectDHTextures(depthTextureId)`. |
| same | same | `setupGenericEvent()` | `DhApiBeforeGenericRenderSetupEvent`: binds Iris's generic framebuffer. `DhApiBeforeGenericObjectRenderEvent`: cancels the group whose `resourceLocationPath` equals "Clouds" when the pack disables clouds. |
| same | same | `setupCreateDepthTextureEvent()` | `DhApiColorDepthTextureCreatedEvent` (deprecated): records `newWidth` / `newHeight`. |
| same | same | `setupTransparentRendererEventCancling()` | `DhApiBeforeRenderEvent` and `DhApiBeforeDeferredRenderEvent`: `cancelEvent()` when `ShadowRenderingState.areShadowsCurrentlyBeingRendered() && !shouldOverrideShadow`. |
| same | same | `setupBeforeBufferClearEvent()` | `DhApiBeforeTextureClearEvent`, only for `renderPass == OPAQUE`: in a shadow pass just cancel; otherwise when overriding `GL43C.glClear(256)` (depth only, on the bound Iris FBO) then cancel. Iris never lets DH clear colour. |
| same | same | `setupBeforeRenderFrameBufferBinding()` | `DhApiBeforeRenderSetupEvent`: unbinds its previous overrides (`IDhApiShadowCullingFrustum` = `ShadowRenderer.FRUSTUM`, `IDhApiFramebuffer` shadow and solid wrappers, `IDhApiGenericObjectShaderProgram`), then if `shouldOverride`: binds the generic shader; in a shadow pass binds the shadow framebuffer wrapper + shadow frustum, otherwise the solid framebuffer wrapper. Uses `OverrideInjector.INSTANCE` directly (same object as `DhApi.overrides`). |
| same | same | `setupBeforeRenderPassEvent()` | `DhApiBeforeRenderPassEvent`: when overriding, `Delayed.configs.graphics().ambientOcclusion().enabled().setValue(false)` and `fog().drawMode().setValue(FOG_DISABLED)`; else `clearValue()` on both. `OPAQUE`: binds shadow or solid program and calls `fillUniformData(projection, modelView, -1000, partialTicks)` — shadow: `ShadowRenderer.PROJECTION`, `ShadowRenderer.MODELVIEW`; main: `new Matrix4f().setPerspective(gbufferProjection.perspectiveFov(), m11/m00, event.value.nearClipPlane, event.value.farClipPlane)` and `CapturedRenderingState.INSTANCE.getGbufferModelView()`. `TRANSPARENT`: in shadow pass binds shadow program + shadow FB; otherwise `copyTranslucents(w, h)` (snapshot of opaque DH depth), binds the translucent program, `glDisable(GL_CULL_FACE)`, fills uniforms, binds the water framebuffer. Logs an error if it ever sees `OPAQUE_AND_TRANSPARENT` with shaders on. |
| same | same | `beforeBufferRenderEvent()` | `DhApiBeforeBufferRenderEvent`: binds the current Iris program (shadow / translucent / solid) and calls `setModelPos(event.value.modelPos)`. **This is how Iris swaps the terrain shader: it does not register an `IDhApiShaderProgram`.** DH has already bound its own program and VAO; Iris re-binds its program afterwards and relies on DH's VAO (attribute locations 0, 1, 2) for the draw call. |
| same | same | `setupBeforeRenderCleanupEvent()` | `DhApiBeforeRenderCleanupEvent`: unbinds the Iris program. |
| same | same | `setupBeforeApplyShaderEvent()` | `DhApiBeforeApplyShaderRenderEvent`: when a pack is in use, unbinds its overrides and `cancelEvent()` — DH never copies to the MC framebuffer under shaders. |
| `IRIS/compat/dh/DHCompatInternal.java` | `DHCompatInternal` | constructor `(IrisRenderingPipeline, boolean dhShadowEnabled)` | Created per pipeline. Requires the pack to provide a DH terrain or water program, else `incompatible = true`. Builds `solidProgram`, optional `translucentProgram`, optional `shadowProgram` (`IrisLodRenderProgram.createProgram`), `genericShader` (`IrisGenericRenderProgram`), and framebuffers `pipeline.createDHFramebuffer(source, translucent)` / `createDHFramebufferShadow(source)`, wrapped in `DhFrameBufferWrapper`. Sets `shouldOverride`, `shouldOverrideShadow`. |
| same | same | `reconnectDHTextures(int depthTex)` | When DH's depth texture id changes: `dhTerrainFramebuffer.addDepthAttachment(depthTex)` and the same for the water and generic framebuffers. **Iris's DH G-buffer framebuffers use DH's own depth texture as their depth attachment.** |
| same | same | `copyTranslucents(int width, int height)`, `createDepthTex(int, int)` | Keeps a DEPTH32F copy of DH depth before translucents (`depthTexNoTranslucent`). |
| same | same | `getFarPlane()`, `getNearPlane()`, `getDhBlockRenderDistance()` | Far = `(Delayed.configs.graphics().chunkRenderDistance().getValue() * 16 + 512) * sqrt(2)` (duplicates DH's Iris-branch formula). Near = `Delayed.renderProxy.getNearClipPlaneDistanceInBlocks(tickDelta)`. |
| same | same | `checkFrame()` | Each frame compares `Delayed.configs.graphics().renderingEnabled().getValue()` with the cached value; a change triggers `Iris.reload()`. |
| same | same | `clear()` | Frees programs and unbinds its overrides from `OverrideInjector.INSTANCE`. |
| `IRIS/compat/dh/DhFrameBufferWrapper.java` | `DhFrameBufferWrapper implements IDhApiFramebuffer` | all | `overrideThisFrame()` → `true`; `bind()` → `framebuffer.bind()`; `getId()`; `getStatus()`; **`addDepthAttachment`, `addColorAttachment`, `destroy` are empty** (Iris manages attachments itself). Default priority 10. |
| `IRIS/compat/dh/IrisLodRenderProgram.java` | `IrisLodRenderProgram` | constructor | `glBindAttribLocation(id, 0, "vPosition")`, `(id, 1, "iris_color")`, `(id, 2, "irisExtra")`. Uniforms: `modelOffset`, `worldYOffset`, `mircoOffset`, `iris_ProjectionMatrix`, `iris_ProjectionMatrixInverse`, `iris_ModelViewMatrix`, `iris_ModelViewMatrixInverse`, `iris_NormalMatrix`, `clipDistance`. Not an `IDhApiShaderProgram`. |
| same | same | `fillUniformData(Matrix4fc projection, Matrix4fc modelView, int worldYOffset, float partialTicks)` | Turns on the vanilla light layer and binds `RenderSystem.getShaderTexture(2)` to texture unit 2 (vanilla lightmap, not DH's copy); sets matrices; `mircoOffset = 0.01`; `clipDistance = Delayed.renderProxy.getNearClipPlaneDistanceInBlocks(partialTicks)`. |
| `IRIS/compat/dh/IrisGenericRenderProgram.java` | `IrisGenericRenderProgram implements IDhApiGenericObjectShaderProgram` | `bind(DhApiRenderParam)`, `fillIndirectUniformData`, `fillSharedDirectUniformData`, `fillDirectUniformData`, `overrideThisFrame()` | The only `IDhApiOverrideable` shader Iris registers. Body not read in detail. |
| `IRIS/pipeline/transform/transformer/DHTerrainTransformer.java` | `DHTerrainTransformer` | `injectVertInit` | Injected GLSL: `_vert_position = vPosition.xyz + vec3(mx, 0, mz); _vert_normal = irisNormals[irisExtra.y]; dhMaterialId = int(irisExtra.x); _vert_tex_light_coord = vec2((float(lights/16u)+0.5)/16.0, (mod(float(lights),16.0)+0.5)/16.0); _vert_color = iris_color;` and `getVertexPosition() = vec4(modelOffset + _vert_position, 1.0)`. Confirms the vertex layout in 1.3 from an independent consumer. |

DH-compat mixins (`IRISROOT/mixins.iris.compat.dh.json`), all into Iris's own classes:

| File | Target | Finding |
|---|---|---|
| `IRIS/compat/dh/mixin/MixinAdvancedShadowCullingFrustum.java` | `AdvancedShadowCullingFrustum` | Makes it implement `IDhApiShadowCullingFrustum`: `update` stores min/max Y; `intersects` → `isVisible(minX, minY, minZ, minX+width, maxY, minZ+width) != 0`. |
| `IRIS/compat/dh/mixin/MixinBoxCullingFrustum.java` | `BoxCullingFrustum` | Same via `boxCuller.isCulled(...)`. |
| `IRIS/compat/dh/mixin/MixinCullEverythingFrustum.java` | `CullEverythingFrustum` | `intersects` → `false`. |
| `IRIS/compat/dh/mixin/MixinNonCullingFrustum.java` | `NonCullingFrustum` | `intersects` → `true`. |

## 2.2 How DH depth reaches Iris's shaders

| File | Class | Method / field | Finding |
|---|---|---|---|
| `IRIS/samplers/IrisSamplers.java` | `IrisSamplers` | lines 77–78 | `addDynamicSampler(TEXTURE_2D, () -> pipeline.getDHCompat().getDepthTex(), null, "dhDepthTex", "dhDepthTex0")` and `"dhDepthTex1"` → `getDepthTexNoTranslucent()`. |
| `IRIS/uniforms/CommonUniforms.java` | `CommonUniforms` | lines 135–137 | `dhFarPlane`, `dhNearPlane` (float), `dhRenderDistance` (int), per frame. |
| `IRIS/uniforms/MatrixUniforms.java` | `MatrixUniforms` | `addDHMatrix(uniforms, "Projection", DHCompat::getProjection)` | `dhProjection`, `dhProjectionInverse`, `dhPreviousProjection`. |
| `IRIS/gl/shader/StandardMacros.java` | `StandardMacros` | line 53 | Defines `DISTANT_HORIZONS` when DH is loaded and rendering is enabled. |
| `IRIS/targets/RenderTargets.java` | `RenderTargets` | `createDHFramebuffer(ImmutableSet<Integer> stageWritesToAlt, int[] drawBuffers)` | Colour attachments = the pack's draw buffers for the DH program, i.e. **the same colortex G-buffer targets as near terrain**; no depth attached here (DH's depth is attached later by `reconnectDHTextures`). |
| `IRIS/shadows/ShadowRenderTargets.java` | `ShadowRenderTargets` | `createDHFramebuffer(...)` | Shadow colour targets + `this.mainDepth` — **DH LODs are rendered into the same shadow depth texture as near terrain.** Called with draw buffers `{0, 1}`. |

So Iris's model is: two depth buffers (`depthtex*` for near terrain with the vanilla projection; `dhDepthTex*` with `dhProjection`), shared colour G-buffer, and the shader pack's deferred/composite passes pick whichever depth is valid per pixel and linearise each with its own projection. Under Iris both are forward-Z (DH switches to `GL_LESS`), and Iris supplies its own projection to the DH program built from DH's `nearClipPlane`/`farClipPlane`.

## 2.3 Shadow pass

| File | Class | Method / field | Finding |
|---|---|---|---|
| `IRIS/shadows/ShadowRenderer.java` | `ShadowRenderer` | `public static Matrix4f MODELVIEW; public static Matrix4f PROJECTION; public static Frustum FRUSTUM;` | Published for the DH handlers. |
| same | same | lines 376–378, 435 | `levelRenderer.invokeRenderSectionLayer(RenderType.solid(), cameraX, cameraY, cameraZ, MODELVIEW, shadowProjection)`, then `cutout`, `cutoutMipped`, and later `translucent`. **These calls hit DH's `MixinLevelRenderer` HEAD injection**, so DH's `renderLods()` / `renderDeferredLodsForShaders()` run again inside the shadow pass with the shadow matrices in `RENDER_STATE`. That is the entire mechanism by which DH draws into shadow maps. |
| `IRIS/mixin/LevelRendererAccessor.java` | `LevelRendererAccessor` | `@Invoker("renderSectionLayer") void invokeRenderSectionLayer(RenderType, double, double, double, Matrix4f, Matrix4f)` | How Iris reaches the private method. |
| `IRIS/shadows/ShadowRenderer.java` | same | lines 280, 345–346 | With `dhShadow.enabled` the shadow frustum's projection uses `DHCompat.getProjection()` and default shadow near/far become `∓DHCompat.getRenderDistance() * 16`. |
| `IRIS/shaderpack/properties/ShaderProperties.java` | `ShaderProperties` | `"dhShadow.enabled"` | Pack directive controlling DH in shadows. |

DH learns it is in a shadow pass from `IrisApi.getInstance().isRenderingShadowPass()` (`DH/neoforge/wrappers/modAccessor/IrisAccessor.java`).

## 2.4 Iris top-level takeover (only what informs injection points)

| File | Class | Method / injection | Finding |
|---|---|---|---|
| `IRIS/mixin/MixinLevelRenderer.java` | `MixinLevelRenderer` (`@Mixin(LevelRenderer.class)`) | `@Inject(method="renderLevel", at=@At("HEAD"))` `iris$setupPipeline` | `DHCompat.checkFrame()`, captures gbuffer model-view/projection, `Iris.getPipelineManager().preparePipeline(Iris.getCurrentDimension())`. |
| same | same | `@Inject(renderLevel, INVOKE RenderSystem.clear(IZ)V, shift AFTER)` | `pipeline.beginLevelRendering()`. |
| same | same | `@Inject(renderLevel, INVOKE LevelRenderer.renderSky(Matrix4f, Matrix4f, F, Camera, Z, Runnable))` | `pipeline.renderShadows((LevelRendererAccessor) this, camera)` — shadows are rendered just before the sky. |
| same | same | `@Inject(method="renderSectionLayer", at=@At("HEAD"))` / `@At("RETURN")` | Only sets the pipeline phase. Iris leaves `renderSectionLayer` in place (Sodium replaces its body), which is why DH's HEAD injection keeps working. |
| same | same | `@Inject(renderLevel, CONSTANT stringValue=translucent)` | `pipeline.beginTranslucents()` (deferred passes run before translucents). |
| same | same | `@Inject(renderLevel, RETURN shift BEFORE)` | `pipeline.finalizeLevelRendering()`. |
| `IRIS/mixin/MixinLevelRenderer_SkipRendering.java` | `MixinLevelRenderer_SkipRendering` | `@WrapWithCondition(renderLevel, INVOKE setupRender(...))`, `@WrapWithCondition(renderLevel, INVOKE renderSectionLayer(...))`, `@WrapOperation` on `visibleSections`, `globalBlockEntities`, `entitiesForRendering()` | Pattern for skipping vanilla terrain from the caller side. Note: skipping the `renderSectionLayer` call this way also skips DH. |
| `IRISROOT/mixins.iris.json`, `mixins.iris.compat.sodium.json` | — | — | Main mixin list and the Sodium integration list (`IRIS/compat/sodium/mixin/*`, not described here). |

Flywheel / Create: no reference to "flywheel" exists in any Iris class in this jar (searched `IRIS/` case-insensitively). See "Not found".

---

# Part 3 — Integration options for WorldRender

Each option cites the code that makes it work. "API-only" means no mixin into DH.

## (a) Draw LOD terrain into WorldRender's G-buffer with WorldRender's shader outputs

Two verified routes; both API-only.

Route A1 — `IDhApiShaderProgram` + `IDhApiFramebuffer` overrides (what the API is designed for):

1. In a `DhApiAfterDhInitEvent` handler (use `DhApi.events.bind`), register handlers and, when WorldRender's pipeline is active, `DhApi.overrides.bind(IDhApiFramebuffer.class, wrFramebuffer)` and `DhApi.overrides.bind(IDhApiShaderProgram.class, wrProgram)`.
2. `wrProgram` (cite `GlDhMetaRenderer_neoforge.runRenderPassSetup/setGLState`, `GlDhTerrainShaderProgram_neoforge.render`):
   - `bind()` — `glUseProgram` + bind WorldRender's own VAO.
   - `bindVertexBuffer(int vbo)` — attach `vbo` to that VAO with stride 16: attr 0 `uvec4` from 4 × `GL_UNSIGNED_SHORT` (integer) at offset 0; attr 1 `vec4` from 4 × `GL_UNSIGNED_BYTE` normalised at offset 8; attr 2 `uvec4` from 4 × `GL_UNSIGNED_BYTE` (integer) at offset 12. DH has already bound the element buffer (`vbo.getQuadIBO().bind()`) before this call and draws with `glDrawElements` right after, so the element buffer binding must end up on the VAO that is current at draw time: bind your VAO in `bind()` (called before the IBO bind), not inside `bindVertexBuffer`.
   - `fillUniformData(DhApiRenderParam)` — view/projection, etc. Called up to twice per pass.
   - `setModelOffsetPos(DhApiVec3f)` — camera-relative origin of the buffer; world position = `vPosition.xyz + modelOffset` (+ micro-offset).
   - `unbind()`, `free()`, `getId()`, `overrideThisFrame()` (not consulted — unbind the override when WorldRender is inactive).
3. Fragment outputs: albedo = `color` (with `lodShading` set to `DISABLED`), normal = table lookup on `irisData.y`, material = `irisData.x` (`EDhApiBlockMaterial`), block light = `(vPosition.w >> 4) & 15`, sky light = `vPosition.w & 15`. Optional tile detail: sample `getDhBlockRatioAtlasTextureGlId()` as DH's `frag.frag` does (DH binds it on its side only if `texturesEnabled`; unit assignment for an override program is not handled by DH — bind it yourself).
4. Implement the near-clip discard yourself: `discard` (or dither) when `length(viewPos) < DhApi.Delayed.renderProxy.getNearClipPlaneDistanceInBlocks(pt) (+16)`; DH's own program does this in `terrain/gl/frag.frag` with `uClipDistance`.
5. `wrFramebuffer`: `overrideThisFrame()` true while WorldRender is active; `bind()` binds the LOD G-buffer FBO and must set `glDrawBuffers` for the MRT; `getId()` returns it. Either honour `addDepthAttachment`/`addColorAttachment` or ignore them as Iris does and attach DH's depth yourself (see (c)).
6. Cancel `DhApiBeforeTextureClearEvent` (both firings) and clear your own targets, as Iris does. Otherwise DH runs `glClear(16640)` on your FBO with clear depth 0.

Route A2 — Iris's route (no `IDhApiShaderProgram`): leave DH's program in place and, in `DhApiBeforeBufferRenderEvent`, bind WorldRender's program and set the model offset from `event.value.modelPos`. DH's VAO stays bound, so WorldRender's program must use attribute locations 0/1/2 (`glBindAttribLocation` before link). Proven by Iris (`LodRendererEvents.beforeBufferRenderEvent`, `IrisLodRenderProgram` constructor). Costs one redundant program bind per buffer.

Translucent LODs (water): call `DhApi.Delayed.renderProxy.setDeferTransparentRendering(true)` each frame in `DhApiBeforeRenderEvent`; DH then renders opaque LODs at vanilla `solid` and translucent LODs at vanilla `translucent` with `renderPass == TRANSPARENT`. Switch framebuffer/program for that pass in `DhApiBeforeRenderSetupEvent` / `DhApiBeforeRenderPassEvent` (inspect `event.value.renderPass`). Requires `graphics().transparency()` = `COMPLETE` for any translucent LOD geometry to exist.

Hard requirement for both routes: **vanilla must still call `LevelRenderer.renderSectionLayer` for `RenderType.solid()` (and `translucent()` when deferring)**, because `MixinLevelRenderer` is DH's only trigger and it reads the model-view and projection from that call's arguments. If WorldRender disables vanilla terrain, do it inside the method after HEAD (or by emptying what the method draws), not by removing the call or cancelling ahead of DH's injection. Timing consequence: LOD opaque rendering happens after `renderSky` and before WorldRender's own near-terrain pass unless WorldRender itself invokes `renderSectionLayer` (via an `@Invoker`, as Iris does) at a time of its choosing.

## (b) Render DH LODs into shadow cascades

What the code allows:

- DH draws LODs whenever `renderSectionLayer(RenderType.solid(), …)` is entered; the matrices come from the call. Iris exploits exactly this (`ShadowRenderer` lines 376–378 with `LevelRendererAccessor.invokeRenderSectionLayer`).
- So per cascade, WorldRender can: set an internal "shadow cascade N" flag; in `DhApiBeforeRenderSetupEvent` swap the `IDhApiFramebuffer` override to the cascade FBO and the shader override to a depth-only program (Iris does the equivalent swap in `setupBeforeRenderFrameBufferBinding`); call `invokeRenderSectionLayer(RenderType.solid(), camX, camY, camZ, cascadeModelView, cascadeProjection)`; cancel `DhApiBeforeTextureClearEvent`, `DhApiBeforeFogRenderEvent` and `DhApiBeforeApplyShaderRenderEvent`; cancel `DhApiBeforeGenericObjectRenderEvent` for clouds if unwanted.

What does **not** work through the API in the shadow case (no Iris present, so `IRIS_ACCESSOR == null`):

| Problem | Code | Consequence / workaround |
|---|---|---|
| DH does not know it is a shadow pass | `RenderBufferHandler.buildRenderList`: `isShadowPass = IRIS_ACCESSOR != null && …` | The **camera** frustum override `IDhApiCullingFrustum` is used with a matrix built from `dhProjectionMatrix` (your shadow projection with `m22`/`m23` overwritten by `setClipPlanes`) — wrong for an orthographic cascade. Workaround (API-only): bind your own `IDhApiCullingFrustum` (priority ≥ 0, e.g. default 10) whose `intersects(minX, minZ, width, detailLevel)` tests against whichever volume WorldRender is currently rendering (camera frustum or cascade), ignoring the matrix passed to `update`. `IDhApiShadowCullingFrustum` is never consulted without Iris. |
| Viewport is reset to the MC target size | `GlDhMetaRenderer_neoforge.setGLState`: `if (IRIS_ACCESSOR == null \|\| !isRenderingShadowPass()) glViewport(0,0,w,h)` | Set the cascade viewport again in `DhApiBeforeRenderPassEvent` (fires after `setGLState`, before the draws). |
| Depth func is `GL_GREATER`, depth mask on | `setGLState` | Set `glDepthFunc` for your shadow convention in `DhApiBeforeRenderPassEvent`. |
| Far-clip fade and TAA still run | `LodRenderer.renderTerrain` steps 12–13, gated only on Iris | They draw a full-screen quad into the override FBO (`getActiveFramebufferId()`). Depth test is disabled for those quads so a depth-only cascade FBO is not written (derived: no colour attachment, depth test off ⇒ no effect), but they cost time and touch textures. Clean removal needs a mixin, see "Impossible through the API". |
| `CameraZoom.INSTANCE.update(RENDER_STATE)` runs with shadow matrices | `ClientApi.renderLodLayer`, skipped only for an Iris shadow pass | `CameraZoom` feeds `LodQuadTree` detail selection (`LodQuadTree.java` lines 288, 613–615). Effect of feeding it a shadow projection was not analysed — risk of LOD detail flicker. Needs a mixin or a runtime test. |
| Render-thread tasks and camera-speed sampling run on every call | `ClientApi.renderLodLayer(false)` | Extra CPU per cascade; speed average is sampled at most every 50 ms so it is not badly skewed. |
| `buildRenderList` is rebuilt per call | `LodRenderer.renderTerrain` step 4 | CPU cost per cascade (quad-tree walk + frustum tests). |

Recommendation supported by the code: render DH into only the far cascade(s) (one extra `renderSectionLayer(solid)` call), or avoid a geometric DH shadow pass entirely and shadow far terrain by other means (screen-space, or a heightfield built from `IDhApiTerrainDataRepo`). A fully correct multi-cascade DH shadow pass needs the mixins listed below.

## (c) One continuous depth for deferred lighting, fog, SSR and water

Facts:

- DH LOD depth is in DH's DEPTH32F texture: `DhApi.Delayed.renderProxy.getDhDepthTextureGlId()` (valid after the first DH frame; id changes on resize — re-query every frame or listen to `DhApiAfterColorDepthTextureCreatedEvent`).
- To have DH's depth test operate on that texture while drawing into WorldRender's FBO, attach it as the depth attachment of the LOD G-buffer FBO. DH offers this itself (`createAndBindTextures` → `framebufferOverride.addDepthAttachment(depthTex, false)`), but only when the override is bound at texture creation. Iris's robust variant: in `DhApiBeforeTextureClearEvent` read the id and re-attach when it changed (`DHCompatInternal.reconnectDHTextures`).
- Alternatively attach WorldRender's own depth texture to the LOD FBO and ignore `addDepthAttachment`; DH only needs *a* depth attachment on the bound FBO. Then `getDhDepthTextureGlId()` still returns DH's (unused) texture.
- Without Iris the DH pass sets `GL_GREATER` and DH's own clear uses depth 0 (`REVERSE_Z`). If WorldRender cancels the clear and uses its own program, it is free to choose: (i) keep DH's convention — clear depth to 0, use `event.value.dhProjectionMatrix` (reverse-Z, near = `min(nearClip, 7.5)`, far = `farClipPlane`); or (ii) forward-Z like Iris — `glDepthFunc(GL_LESS)` in `DhApiBeforeRenderPassEvent`, clear to 1, and a projection built from `event.value.nearClipPlane` / `farClipPlane` (Iris: `setPerspective(fov, aspect, nearClipPlane, farClipPlane)`). Option (ii) keeps both depth buffers in the same convention.
- Near terrain and LOD terrain cannot share one depth buffer with one projection unless WorldRender renders both with a single projection of its own. That is possible because WorldRender controls both programs: use one projection with near = vanilla near and far = DH `farClipPlane` for both passes into one depth texture (32F reverse-Z recommended for precision). Nothing in DH prevents this: with a shader override DH's `dhProjectionMatrix` is only used by DH's frustum culling (`RenderBufferHandler.buildRenderList`) and by its post passes, which are disabled in (d). The overdraw `discard` in WorldRender's LOD shader is still needed where LOD geometry is coarser than real terrain. Iris does not do this (it keeps two depth textures) because shader packs own the projection; WorldRender has no such constraint.
- If two depth textures are kept: linearise each with its own inverse projection. For DH's native convention the verified reconstruction is the one in DH's shaders: `ndc = vec3(uv, depth) * 2 - 1; view = dhInverseMvmProjection * vec4(ndc, 1); view /= view.w` with "empty" = `depth == 0.0` (reverse) or `1.0` (forward). `DhApiRenderParam.dhInverseMvmProjectionMatrix` is view-projection inverse (model-view included). Do not use `mcInverseMvmProjectionMatrix` as a view-projection inverse — it is the inverse of the MC projection only.
- Composite rule when both exist: take the near-terrain sample where near depth is not the far value, else the LOD sample (this is what `fade/gl/vanilla_fade.frag` does with `isGround`).

## (d) Take fog / SSAO / apply away from DH without disabling DH

All API-only and all used by Iris:

| Goal | Call | Evidence |
|---|---|---|
| No DH SSAO | `DhApi.Delayed.configs.graphics().ambientOcclusion().enabled().setValue(false, "WorldRender")` | `LodRenderer` step 8 reads `Graphics.enableSsao`; Iris `setupBeforeRenderPassEvent`. |
| No DH fog | `graphics().fog().enableDhFog().setValue(false, "WorldRender")` (API value wins over `vanillaFogEnabled`), and/or `cancelEvent()` in `DhApiBeforeFogRenderEvent` | `LodRenderer` fog decision; Iris uses the deprecated `drawMode()` on the same entry. |
| Vanilla terrain fog | DH already removes it (`MixinFogRenderer`). To have DH leave vanilla fog alone: `graphics().fog().enableVanillaFog().setValue(true, …)`. WorldRender's own terrain shaders presumably ignore vanilla fog anyway. | `MixinVanillaFogCommon_neoforge.cancelFog`. |
| No copy of DH colour into the MC framebuffer | `cancelEvent()` in `DhApiBeforeApplyShaderRenderEvent` | `LodRenderer` step 15; Iris `setupBeforeApplyShaderEvent`. |
| No DH clear of WorldRender targets | `cancelEvent()` in `DhApiBeforeTextureClearEvent` | `setGLState`, `LodRenderer` step 5; Iris `setupBeforeBufferClearEvent`. |
| No DH noise / dither / TAA jitter in terrain | Automatic once WorldRender's program replaces DH's (those are uniforms of DH's own shader). | `terrain/gl/*.{vert,frag}`. |
| Unshaded albedo | `graphics().lodShading().setValue(EDhApiLodShading.DISABLED, …)` then `renderProxy.clearRenderDataCache()` | `ClientLevelWrapper_neoforge.getShade`. |
| DH clouds / beacons | `genericRendering().cloudRenderingEnabled()` / `beaconRenderingEnabled()` config values, or cancel per group in `DhApiBeforeGenericObjectRenderEvent`, or render them into the G-buffer with an `IDhApiGenericObjectShaderProgram` override | `GlGenericObjectRenderer.render`; Iris `setupGenericEvent`. |
| Restore on deactivate | `clearValue()` on every config value set; `DhApi.overrides.unbind(...)` for every override | Iris `setupBeforeRenderPassEvent` else-branch, `DHCompatInternal.clear()`. |

Not removable through the API (see next table): far-clip fade, TAA, vanilla fade.

## (e) Working when DH is absent

- All `com.seibel.distanthorizons.*` types must be referenced only from classes that are never loaded unless DH is present. Iris's pattern: a facade (`DHCompat`) with no DH types in its fields, signatures or method bodies, which loads the real integration classes by name (`Class.forName("…DHCompatInternal")`, `MethodHandles.lookup().findStatic(...)`) after `isModLoaded("distanthorizons")`. On NeoForge the check is `ModList.get().isLoaded("distanthorizons")` (the same call DH's own `ModChecker` uses).
- Classes implementing DH interfaces (`IDhApiFramebuffer`, `IDhApiShaderProgram`, `IDhApiCullingFrustum`, event subclasses) must live in that isolated set. Mixins that add DH interfaces to WorldRender classes (Iris's frustum mixins) need a mixin config plugin whose `shouldApplyMixin` returns the mod-loaded check (`DHMixinConfigPlugin`).
- Safe to reference when DH is present, from mod construction onwards: `DhApi` (static finals `events`, `overrides`), all of `api/**`. `DhApi.Delayed.*` are null until DH's `preConfigInit`; bind a `DhApiAfterDhInitEvent` and do everything else inside it (it fires immediately if DH already initialised).
- Version guard: `DhApi.getApiMajorVersion()` = 7, minor 2 for DH 3.3.3. `IDhApiRenderProxy.getDhDepthTextureGlId()`, `getRenderingApi()`, `getDepthDirection()` are 3.x API; wrap first use in a `NoSuchMethodError` guard if older DH must be tolerated.
- Also check `renderProxy.getRenderingApi() == OPEN_GL` and `getRenderingEngine() == OPEN_GL`; on a future Blaze3D/Vulkan engine the GL ids are unavailable (the `…GlId()` methods would fail).

## Impossible (or unsafe) through the public API — would need mixins into DH

Target class names are the NeoForge variants actually loaded. DH is LGPL; these are runtime mixins, not code copies.

| Need | Why the API cannot do it | Exact DH member to target |
|---|---|---|
| Tell DH "this is a shadow pass" (shadow frustum override, no viewport reset, no `CameraZoom` update) | Flag comes only from `IIrisAccessor.isRenderingShadowPass()`; the accessor is bound only if mod `iris` is loaded | `com.seibel.distanthorizons.core.render.RenderBufferHandler#buildRenderList(RenderParams)` (local `isShadowPass`); `com.seibel.distanthorizons.common.render.openGl.GlDhMetaRenderer_neoforge#setGLState(DhApiRenderParam, boolean)` (viewport condition); `com.seibel.distanthorizons.core.api.internal.ClientApi#renderLodLayer(boolean)` (`updateCameraZoom`). Alternative single point: bind your own implementation of `com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor` (`isShaderPackInUse()`, `isRenderingShadowPass()`, `isReverseZDuringShaders()`, `getFramebufferDepthTextureId(Object)`) through `ModAccessorInjector.INSTANCE.bind(...)` before DH's static initialisers read it — internal API, order-sensitive (most users cache it in `static final` fields), and it also flips every Iris-conditional behaviour listed in 1.8; not verified. |
| Skip the far-clip fade pass | No event, no config check; `if (IRIS_ACCESSOR == null \|\| !IRIS_ACCESSOR.isShaderPackInUse()) this.farFadeRenderer.render(renderParams)` | `com.seibel.distanthorizons.common.render.openGl.postProcessing.fade.GlDhFarFadeRenderer_neoforge#render(RenderParams)` — `@Inject(HEAD, cancellable = true)`; or the call site in `com.seibel.distanthorizons.core.render.renderer.LodRenderer#renderTerrain(RenderParams, IProfilerWrapper, boolean)`. |
| Skip DH TAA | Config `Config.Client.Advanced.Graphics.enableAntiAliasing` has no API accessor | `com.seibel.distanthorizons.common.render.openGl.postProcessing.antialiasing.GlDhTaaRenderer_neoforge#render(RenderParams)` (method name per `IDhAntiAliasRenderer` usage in `LodRenderer`), or set the internal config entry `Config.Client.Advanced.Graphics.enableAntiAliasing` (internal class `com.seibel.distanthorizons.core.config.Config`). |
| Skip vanilla-fade passes | `Graphics.Quality.vanillaFadeMode` has no API accessor; `shouldRenderFade()` only checks Iris | `com.seibel.distanthorizons.core.api.internal.ClientApi#renderFadeOpaque()` and `#renderFadeTransparent()` (`@Inject(HEAD, cancellable = true)`), or `ClientApi#shouldRenderFade()` (private static). These passes write into `Minecraft.getMainRenderTarget()` from MC depth/colour and DH colour/depth; with DH colour never rendered into DH's own texture (override FBO in use) the result is undefined. They are triggered at the head of vanilla `cutout` and `tripwire` layers. |
| Stop DH overriding vanilla settings on first frame | `Graphics.overrideVanillaGraphicsSettings` (default true) has no API accessor; DH calls `MC.disableVanillaClouds()`, `disableVanillaChunkFadeIn()`, `disableFabulousTransparency()` | `LodRenderer#renderTerrain` (field `vanillaSettingsOverridden`), or the config entry. |
| Redirect what DH considers "the Minecraft framebuffer / depth / colour / viewport size" | `MinecraftRenderWrapper_neoforge` reads `Minecraft.getMainRenderTarget()` directly | `com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper_neoforge#getTargetFramebuffer()`, `#getGlDepthTextureId()`, `#getGlColorTextureId()`, `#getTargetFramebufferViewportWidth()`, `#getTargetFramebufferViewportHeight()` (note `NeoforgeMinecraftRenderWrapper` overrides the two texture getters and is the bound instance). Matters if WorldRender's internal resolution differs from the main render target (DH sizes its textures and resets the viewport from these). |
| Trigger DH rendering without calling `LevelRenderer.renderSectionLayer` | Only entry points are internal: `ClientApi.INSTANCE.renderLods()`, `renderDeferredLodsForShaders()`, and `ClientApi.RENDER_STATE` fields | `com.seibel.distanthorizons.core.api.internal.ClientApi` (public but internal, not API). Prefer calling `renderSectionLayer` through an invoker. |
| Draw LOD buffers with WorldRender's own draw loop (multi-draw indirect, GPU culling) | Buffers are only reachable via internal `RenderParams.renderBufferHandler.getColumnRenderBuffers()` → `SortedArraySet<LodBufferContainer>` → `vboOpaqueWrappers` / `vboTransparentWrappers` (`GLVertexBuffer.getId()`, `getVertexCount()`, `getQuadIBO()`, `renderStampLock`) | `com.seibel.distanthorizons.core.render.RenderBufferHandler#getColumnRenderBuffers()`, `com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer`, `com.seibel.distanthorizons.common.render.openGl.glObject.buffer.GLVertexBuffer`. The API only allows replacing the program and target around DH's one-`glDrawElements`-per-VBO loop. |
| Wrap DH's terrain pass in full GL state save/restore | Not done by DH | `LodRenderer#renderTerrain` head/tail, or simply restore WorldRender's state in `DhApiBeforeRenderCleanupEvent` / after the `renderSectionLayer` call (API-only, preferred). |

API-only stopgap for the far-fade/TAA quads when an MRT override FBO is bound (**not verified at runtime**): those passes do not set `glColorMask` (read: `GlDhFarFadeShader_neoforge.onRender`, `GlDhFarFadeApplyShader.onRender`, `GlScreenQuad.render`), and `DhApiBeforeFogRenderEvent` fires immediately before them while `DhApiBeforeApplyShaderRenderEvent` fires after them. Setting `glColorMask(false,false,false,false)` in the former and restoring it in the latter would neutralise their writes (depth test is disabled for them). TAA internals were not read, so this may not cover it.

---

# Not found / unverified

| Item | Status |
|---|---|
| Flywheel / Create handling in Iris | Not found. No occurrence of "flywheel" in any Iris class in this jar. |
| Sodium / Embeddium / Oculus detection in DH on NeoForge | Not found. `NeoforgeMain.initializeModCompat()` binds accessors only for optifine, c2me, Immersive Portals, chunky, iris. `ISodiumAccessor` is an unbound interface on NeoForge. Oculus: the string `MixinOculusFrameBuffer` appears in `AbstractDhMixinPlugin` but no such mixin is listed in the NeoForge mixin JSON. |
| A DH mixin into `GameRenderer` / projection / far plane | Not present on 1.21.1 (`MixinGameRenderer`, `MixinProjectionMatrixBuffer`, `MixinChunkSectionsToRender`, `MixinSharedConstants` are empty and target `Entity`). |
| DH rendering from NeoForge `RenderLevelStageEvent` | Not used for rendering; only `AFTER_LEVEL` framebuffer id capture. |
| A public "render data reloaded" event | Not found. Only `IDhApiRenderProxy.clearRenderDataCache()` (a command) and level/world load/unload events. |
| API accessors for `enableAntiAliasing`, `vanillaFadeMode`, `ditherDhFade`, `overrideVanillaGraphicsSettings`, `quickEnableRendering` | Not found in `IDhApiGraphicsConfig` or its sub-groups. |
| API way to mark a shadow pass | Not found. |
| Blaze3D / Vulkan backend | Classes are empty stubs in this jar; `…BlazeWrapper()` API methods always fail on GL. |
| Threads on which level/world load-unload and block colour/texture/material events fire | Fire sites located (table in 1.4); calling threads not traced. Treat handlers as callable from any thread. |
| Thread-safety and cost of `IDhApiTerrainDataRepo` methods, `DhApiRaycastResult` fields | Interface read; implementation (`DhApiTerrainDataRepo`, 447 lines) and result class not read. |
| `IDhApiHeightFogConfig`, `IDhApiMultiThreadingConfig`, `IDhApiMultiplayerConfig`, `IDhApiWorldGenerationConfig`, `IDhApiSaveStructure`, world-generator overrides | Files exist; members not read. |
| `GlDhTaaRenderer_neoforge`, `GlDhTaaShader_neoforge`, `taa.frag`, `sharpen.frag` internals; `GlDhSSAOShader_neoforge` / `GlDhFogShader_neoforge` uniform code | Files exist; only the renderer wrappers and GLSL uniform lists were read. |
| `GLBuffer` upload details (orphaning, mapping, buffer storage flags), `GlQuadIndexBuffer` index type | Not read beyond `GLVertexBuffer`. |
| `LodQuadTree` detail selection, `DhFrustumBounds` maths, `CameraZoom.update` maths | Not read beyond signatures and call sites. |
| DH server-side mixins | Listed in the JSON; not read. |
| `IrisGenericRenderProgram` method bodies, `IRIS/compat/sodium/mixin/*`, Iris `PipelineManager` internals, `MixinFogRenderer` in Iris | Not read in detail. |
| Stored LOD depth range [0.5, 1] in reverse-Z mode | Derived from `setClipPlanes` and the absence of `glClipControl`; consistent with DH's shaders, but not observed at runtime. |
| Exact type of the mod-bus event that triggers `onInitializeClient()` in `NeoforgeMain` | Lambda parameter type erased by the decompiler. |
| Behaviour of `DhApiConfigValue.setValue(T, String)` internals | Interface read; implementation class file was not located at the expected path. Semantics inferred from `ConfigEntry.getApiValue()` / `setApiValue(value, modName)` usages in DH. |

---

# Compatibility risks

1. **Single trigger point.** DH renders only from `LevelRenderer.renderSectionLayer` HEAD and takes its matrices from that call. Any WorldRender design that removes, wraps-away or early-cancels that call (including a HEAD cancel that orders before DH's injection) silently stops DH rendering and VBO uploads. Keep the calls for `solid`, `translucent` (and tolerate `cutout`, `tripwire`).
2. **Exceptions disable DH.** An exception escaping WorldRender's `IDhApiShaderProgram` / `IDhApiFramebuffer` methods is caught in `ClientApi.renderLodLayer`, sets `rendererDisabledBecauseOfExceptions` and prints red chat errors. Wrap override methods defensively. (Event handler exceptions are only logged.)
3. **Reverse-Z without Iris.** DH sets `GL_GREATER` and, unless the clear event is cancelled, clears depth to 0 on the bound (override) FBO, all draw buffers. Always cancel `DhApiBeforeTextureClearEvent` when an override framebuffer is active and set depth func/clear explicitly.
4. **Ungated post passes.** Far-clip fade and TAA run after the terrain pass and write to the override FBO's id; vanilla-fade passes write to the MC main framebuffer at `cutout`/`tripwire`. With an override FBO in place DH's own colour texture is stale, so these passes read garbage. They are only suppressed by DH when an Iris shader pack is active. Needs mixins or the unverified colour-mask workaround.
5. **GL state leakage.** The terrain pass is not wrapped in `GLState`. After DH returns: cull, blend func, depth func, depth mask, polygon mode, viewport, texture unit 0/1 bindings, program, VAO and (if apply is cancelled) framebuffer binding are DH's or the handlers'. DH bypasses `RenderSystem`/`GlStateManager` for several calls (`LWJGLServiceProvider.LWJGL.*`), so Minecraft's cached GL state can be out of sync; WorldRender should not trust cached state after DH runs.
6. **Override priority collisions.** `OverrideInjector.bind` replaces an existing override with the same priority for the same interface. Iris uses the default priority 10. If Iris and WorldRender are both installed and both bind, they evict each other. Decide whether WorldRender yields when Iris has a shader pack in use, and use a distinct priority.
7. **`overrideThisFrame()` is ignored for shader overrides** (terrain and generic). The only off-switch is `unbind`. Iris unbinds/rebinds every frame in `DhApiBeforeRenderSetupEvent`; do the same.
8. **Shared mutable event params.** `DhApiRenderParam` and nested params are reused objects (`getCopyBeforeFire()` false). Never store them. `mcInverseMvmProjectionMatrix` is misnamed (projection inverse only).
9. **Texture ids change.** DH recreates its depth and colour textures whenever `Minecraft.getMainRenderTarget().viewWidth/viewHeight` change. Re-attach via `DhApiAfterColorDepthTextureCreatedEvent` or by polling `getDhDepthTextureGlId()` each frame. DH sizes everything from the main render target, so a WorldRender internal resolution that differs from it (render scale, DLSS-style upscaling) mismatches DH's viewport reset in `setGLState`.
10. **DH config side effects on the user.** `setValue(value, "WorldRender")` overrides are layered and removable with `clearValue()`; always clear them when WorldRender is disabled. On first render DH itself turns off vanilla clouds, chunk fade-in and Fabulous graphics (`overrideVanillaGraphicsSettings`), and it removes vanilla terrain fog through `MixinFogRenderer`.
11. **Iris-conditional code paths.** Many DH behaviours switch on "Iris loaded" or "shader pack in use" (far plane formula, depth direction, overdraw default, skipped passes). WorldRender runs on the non-Iris branches, which are the ones no third-party deferred renderer has exercised. Expect to find issues only at runtime.
12. **Shadow pass side effects.** Re-entering `renderSectionLayer` for cascades re-runs render-thread task draining, `CameraZoom.update` with shadow matrices, render-list building and the ungated post passes each time, and uses the camera culling-frustum override. Budget for it or restrict DH to the far cascade.
13. **Limited material data.** LOD albedo is a flat per-quad colour with baked biome tint (and baked directional shade/brightness/saturation unless disabled); materials are 16 coarse classes; normals are axis-aligned. A visible seam at the LOD boundary is likely unless near-terrain shading degrades toward the same inputs with distance, or the boundary is dithered (DH's own `ditherDhFade` approach).
14. **GL debug callback.** With `overrideVanillaGLLogger` enabled DH replaces the GL debug message callback and can throw on GL errors raised by other mods (`LOG_THROW` mode). WorldRender's GL errors during DH's pass would then disable DH (risk 2).
15. **macOS.** Generic object rendering is skipped and per-VBO index buffers are used. Not relevant to Windows, but `useSingleIbo()` changes which IBO is bound.
16. **Future engine.** DH 3.x already carries a Blaze3D/Vulkan path (`EDhApiRenderingEngine.BLAZE_3D`, `IDhApiBlazeTextureWrapper`). The GL-id based integration here is specific to `EDhApiRenderingEngine.OPEN_GL`; check `renderProxy.getRenderingEngine()` and degrade gracefully otherwise.
17. **Iris uses deprecated DH API** (`getDhDepthTextureId()`, `fog().drawMode()`, `setValue(T)`, `DhApiColorDepthTextureCreatedEvent`). WorldRender should use the non-deprecated equivalents listed in 1.4 so it survives their removal.
