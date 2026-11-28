# 01 - Minecraft 1.21.1 + NeoForge 21.1.248 rendering internals

Source-level map for the WorldRender engine. Every class, method, field and event named here was opened and read in the decompiled sources (Mojang mappings, NeoForge patches applied). Nothing is filled in from memory of other versions. Things that could not be found are listed in "Not found / unverified" at the end.

Source root (all paths below are relative to it):

`C:\Users\bones\AppData\Local\Temp\claude\963e6a0e2d4af93d\7880360a-1f4d-4c73-9d14-b49d5ed7eeea\scratchpad\analysis\minecraft-neoforge`

Conventions:

- `MC` = `net/minecraft/client`, `B3D` = `com/mojang/blaze3d`, `NF` = `net/neoforged/neoforge`.
- Decompiled parameter names (`p_123_`) are replaced by descriptive names in signatures where it helps; types and order are exact.
- The sources already have NeoForge's access transformer applied, so visibility shown here is the visibility a mod sees.
- "Derived" marks a design conclusion drawn from verified facts. Everything else is a direct reading.

---

## 1. Frame entry points and the order inside `LevelRenderer.renderLevel`

### 1.1 Call chain

| file | class | method | finding |
|---|---|---|---|
| `MC/main/Main.java` | `Main` | `main` (l. 211-215) | Names the thread `"Render thread"`, calls `RenderSystem.initRenderThread()`, `RenderSystem.beginInitialization()`, `new Minecraft(gameconfig)`, `RenderSystem.finishInitialization()`, then `minecraft.run()`. |
| `MC/Minecraft.java` | `Minecraft` | `private void runTick(boolean renderLevel)` (l. 1135) | Per frame: `runAllTasks()`, up to 10 x `this.tick()`, then `RenderSystem.clear(16640, ON_OSX)`, `this.mainRenderTarget.bindWrite(true)`, `FogRenderer.setupNoFog()`, `RenderSystem.enableCull()`, `ClientHooks.fireRenderFramePre(this.timer)`, `this.gameRenderer.render(this.timer, renderLevel)`, `ClientHooks.fireRenderFramePost(this.timer)`, `mainRenderTarget.unbindWrite()`, `mainRenderTarget.blitToScreen(window.getWidth(), window.getHeight())`, `window.updateDisplay()`. |
| `MC/renderer/GameRenderer.java` | `GameRenderer` | `public void render(DeltaTracker deltaTracker, boolean renderLevel)` (l. 998) | `RenderSystem.viewport(...)`; if a level exists: `this.renderLevel(deltaTracker)`, `tryTakeScreenshotIfNeeded()`, `minecraft.levelRenderer.doEntityOutline()`, then `this.postEffect.process(...)` if `postEffect != null && effectActive`, then `getMainRenderTarget().bindWrite(true)`. After that: `RenderSystem.clear(256, ...)` (depth), ortho projection, `Lighting.setupFor3DItems()`, GUI (see 7.4). |
| `MC/renderer/GameRenderer.java` | `GameRenderer` | `public void renderLevel(DeltaTracker deltaTracker)` (l. 1225) | `lightTexture.updateLightTexture(f)`, `pick(f)`, `camera.setup(...)`, FOV via `getFov(camera, f, true)`, `Matrix4f matrix4f = this.getProjectionMatrix(d0)`, then view-bob and hurt-bob are multiplied INTO the projection (`matrix4f.mul(posestack.last().pose())`), plus the nausea distortion. `resetProjectionMatrix(matrix4f)`. Model-view = `new Matrix4f().rotation(camera.rotation().conjugate(new Quaternionf()))` (rotation only, no translation). Then `levelRenderer.prepareCullFrustum(camera.getPosition(), modelView, getProjectionMatrix(max(fov, options.fov)))`, `levelRenderer.renderLevel(deltaTracker, renderBlockOutline, camera, this, this.lightTexture, modelView, projection)`. Then profiler `neoforge_render_last` and `ClientHooks.dispatchRenderStage(Stage.AFTER_LEVEL, ...)`, then profiler `hand`: `RenderSystem.clear(256, ...)` and `renderItemInHand(camera, f, modelView)` if `renderHand`. |
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | `public void renderLevel(DeltaTracker deltaTracker, boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer, LightTexture lightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix)` (l. 914) | The whole world pass. Sequence below. |

Projection facts (`GameRenderer.getProjectionMatrix(double fov)`, l. 974, public): `matrix4f.perspective(fovRadians, width/height, 0.05F, this.getDepthFar())`; `getDepthFar()` returns `this.renderDistance * 4.0F`, and `renderDistance = options.getEffectiveRenderDistance() * 16`. Zoom (`zoom`, `zoomX`, `zoomY`) is applied before the perspective.

Consequence (derived): the projection matrix handed to `renderLevel` and to `RenderLevelStageEvent` is not a clean perspective matrix. It contains view bobbing, hurt tilt and nausea warp. For shadow cascades, TAA jitter and depth reconstruction, build a clean matrix from `GameRenderer.getProjectionMatrix(fov)` yourself or disable those terms; `getFov` is private, but the FOV is observable through `ViewportEvent.ComputeFov`.

### 1.2 Exact sequence inside `LevelRenderer.renderLevel` (l. 914-1240)

`profilerfiller` is `this.level.getProfiler()`. Section names are the literal strings.

| # | profiler section | what happens | NeoForge stage |
|---|---|---|---|
| 1 | (before first push) | `RenderSystem.setShaderGameTime(level.getGameTime(), f)`; `blockEntityRenderDispatcher.prepare(level, camera, minecraft.hitResult)`; `entityRenderDispatcher.prepare(level, camera, minecraft.crosshairPickEntity)` | |
| 2 | `light_update_queue` | `this.level.pollLightUpdates()` | |
| 3 | `light_updates` | `this.level.getChunkSource().getLightEngine().runLightUpdates()` | |
| 4 | `culling` | picks `capturedFrustum` (debug) or `cullingFrustum` | |
| 5 | `captureFrustum` (on `minecraft.getProfiler()`) | debug frustum capture | |
| 6 | `clear` | `FogRenderer.setupColor(camera, f, level, renderDistanceChunks, gameRenderer.getDarkenWorldAmount(f))`; `FogRenderer.levelFogColor()`; `RenderSystem.clear(16640, ON_OSX)` (colour + depth, clear colour = fog colour); `FogRenderer.setupFog(camera, FogMode.FOG_SKY, f1, isFoggy, f)` | |
| 7 | `sky` | `RenderSystem.setShader(GameRenderer::getPositionShader)`; `this.renderSky(frustumMatrix, projectionMatrix, f, camera, isFoggy, setupFogRunnable)` | `AFTER_SKY` (l. 957, poseStack `null`) |
| 8 | `fog` | `FogRenderer.setupFog(camera, FogMode.FOG_TERRAIN, Math.max(f1, 32.0F), isFoggy, f)` | |
| 9 | `terrain_setup` | `this.setupRender(camera, frustum, hasCapturedFrustum, player.isSpectator())` (private; sub-sections `camera`, `cull`/`culling`, `update`, `section_occlusion_graph`, `apply_frustum`) | |
| 10 | `compile_sections` | `this.compileSections(camera)` (private; sub-sections `populate_sections_to_compile`, `build_near_sync`, `upload`, `schedule_async_compile`) | |
| 11 | `terrain` | `renderSectionLayer(RenderType.solid(), ...)` | `AFTER_SOLID_BLOCKS` |
| 12 | | `getAtlas(LOCATION_BLOCKS).setBlurMipmap(false, mipmapLevels > 0)` (Neo); `renderSectionLayer(RenderType.cutoutMipped(), ...)`; `restoreLastBlurMipmap()` | `AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS` |
| 13 | | `renderSectionLayer(RenderType.cutout(), ...)` | `AFTER_CUTOUT_BLOCKS` |
| 14 | | `Lighting.setupNetherLevel()` if `level.effects().constantAmbientLight()` else `Lighting.setupLevel()` | |
| 15 | `entities` | Fabulous only: `itemEntityTarget.clear`, `itemEntityTarget.copyDepthFrom(main)`, `main.bindWrite(false)`; `weatherTarget.clear`. If `shouldShowEntityOutlines()`: `entityTarget.clear`, `main.bindWrite(false)`. `RenderSystem.getModelViewStack().pushMatrix().mul(frustumMatrix)`, `applyModelViewMatrix()`. Loop over `level.entitiesForRendering()` (see 7.1). | |
| 16 | | `bufferSource.endLastBatch()`; `checkPoseStack`; `endBatch(RenderType.entitySolid(LOCATION_BLOCKS))`, `entityCutout(...)`, `entityCutoutNoCull(...)`, `entitySmoothCutout(...)` | `AFTER_ENTITIES` (l. 1045) |
| 17 | `blockentities` | per-section block entities from `visibleSections`, then `globalBlockEntities` (see 7.2) | |
| 18 | | `endBatch` for `RenderType.solid()`, `endPortal()`, `endGateway()`, `Sheets.solidBlockSheet()`, `cutoutBlockSheet()`, `bedSheet()`, `shulkerBoxSheet()`, `signSheet()`, `hangingSignSheet()`, `chestSheet()`; `renderBuffers.outlineBufferSource().endOutlineBatch()`; if outlines were used: `entityEffect.process(...)` and `main.bindWrite(false)` | `AFTER_BLOCK_ENTITIES` (l. 1117) |
| 19 | `destroyProgress` | block breaking overlay through `renderBuffers.crumblingBufferSource()` and `BlockRenderDispatcher.renderBreakingTexture(..., modelData)` | |
| 20 | `outline` (only when a block is targeted) | `ClientHooks.onDrawHighlight(...)` (`RenderHighlightEvent.Block`, cancellable) then `renderHitOutline` into `RenderType.lines()` | |
| 21 | | `minecraft.debugRenderer.render(...)`; `endLastBatch()`; `endBatch` for `Sheets.translucentCullBlockSheet()`, `bannerSheet()`, `shieldSheet()`, `RenderType.armorEntityGlint()`, `glint()`, `glintTranslucent()`, `entityGlint()`, `entityGlintDirect()`, `waterMask()`; `crumblingBufferSource().endBatch()` | |
| 22a | Fabulous (`transparencyChain != null`) | `endBatch(RenderType.lines())`; `endBatch()` (everything left); `translucentTarget.clear`, `translucentTarget.copyDepthFrom(main)`; section `translucent`: `renderSectionLayer(RenderType.translucent(), ...)`; section `string`: `renderSectionLayer(RenderType.tripwire(), ...)`; `particlesTarget.clear`, `particlesTarget.copyDepthFrom(main)`, `RenderStateShard.PARTICLES_TARGET.setupRenderState()`; section `particles`: `particleEngine.render(lightTexture, camera, f, frustum, type -> true)`; then `PARTICLES_TARGET.clearRenderState()` | `AFTER_TRANSLUCENT_BLOCKS`, `AFTER_TRIPWIRE_BLOCKS`, `AFTER_PARTICLES` (l. 1185, fired while the particles target is still bound) |
| 22b | Fast/Fancy | section `solid_particles` (Neo): `particleEngine.render(..., type -> !type.isTranslucent())`; section `translucent`: `translucentTarget.clear` if non-null, `renderSectionLayer(RenderType.translucent(), ...)`; `endBatch(RenderType.lines())`; `endBatch()`; section `string`: `renderSectionLayer(RenderType.tripwire(), ...)`; section `particles`: `particleEngine.render(..., type -> type.isTranslucent())` | `AFTER_TRANSLUCENT_BLOCKS`, `AFTER_TRIPWIRE_BLOCKS`, `AFTER_PARTICLES` (l. 1203) |
| 23 | `clouds` (if `options.getCloudsType() != CloudStatus.OFF`) | Fabulous: `cloudsTarget.clear`; `this.renderClouds(poseStack, frustumMatrix, projectionMatrix, f, camX, camY, camZ)` | |
| 24a | `weather`, Fabulous | `RenderStateShard.WEATHER_TARGET.setupRenderState()`; `renderSnowAndRain(lightTexture, f, x, y, z)`; stage; `renderWorldBorder(camera)`; `WEATHER_TARGET.clearRenderState()`; `transparencyChain.process(deltaTracker.getGameTimeDeltaTicks())`; `main.bindWrite(false)` | `AFTER_WEATHER` (l. 1219) |
| 24b | `weather`, Fast/Fancy | `RenderSystem.depthMask(false)`; `renderSnowAndRain`; stage; `renderWorldBorder(camera)`; `RenderSystem.depthMask(true)` | `AFTER_WEATHER` (l. 1228) |
| 25 | | `renderDebug(...)`; `endLastBatch()`; model-view stack pop + `applyModelViewMatrix()`; `RenderSystem.depthMask(true)`; `RenderSystem.disableBlend()`; `FogRenderer.setupNoFog()` | |
| 26 | (in `GameRenderer.renderLevel`) | | `AFTER_LEVEL` (GameRenderer l. 1273), before the hand |

Notes:

- In Fast/Fancy the leftover buffers (`endBatch(RenderType.lines())`, `endBatch()`) are flushed AFTER translucent terrain. In Fabulous they are flushed BEFORE it. `RenderType.lines()` and any buffer a mod added through `RegisterRenderBuffersEvent` therefore draw after translucent terrain outside Fabulous.
- Fabulous is decided by `transparencyChain != null`, which is set in `LevelRenderer.initTransparency()` (private) from `shaders/post/transparency.json` and torn down in `deinitTransparency()`. `graphicsChanged()` switches on `Minecraft.useShaderTransparency()` (`!gameRenderer.isPanoramicMode() && graphicsMode >= FABULOUS`). Targets: `translucent`, `itemEntity`, `particles`, `weather`, `clouds`, exposed by `getTranslucentTarget()`, `getItemEntityTarget()`, `getParticlesTarget()`, `getWeatherTarget()`, `getCloudsTarget()` (all `@Nullable`, public). `entityTarget()` is the outline target from `shaders/post/entity_outline.json` (`initOutline()`, public).

### 1.3 Stage dispatch helper

| file | class | method | finding |
|---|---|---|---|
| `NF/client/ClientHooks.java` | `ClientHooks` | `public static void dispatchRenderStage(RenderLevelStageEvent.Stage stage, LevelRenderer levelRenderer, @Nullable PoseStack poseStack, Matrix4f modelViewMatrix, Matrix4f projectionMatrix, int renderTick, Camera camera, Frustum frustum)` (l. 288) | Pushes profiler section `stage.toString()`, posts `new RenderLevelStageEvent(stage, levelRenderer, poseStack, modelViewMatrix, projectionMatrix, renderTick, mc.getTimer(), camera, frustum)` on `NeoForge.EVENT_BUS`. |
| same | same | `public static void dispatchRenderStage(RenderType renderType, LevelRenderer levelRenderer, Matrix4f modelViewMatrix, Matrix4f projectionMatrix, int renderTick, Camera camera, Frustum frustum)` (l. 296) | Looks up `RenderLevelStageEvent.Stage.fromRenderType(renderType)`; dispatches only if a stage is mapped. Called at the END of `LevelRenderer.renderSectionLayer` (l. 1337), after `VertexBuffer.unbind()` and BEFORE `renderType.clearRenderState()`. |
| `NF/client/event/RenderLevelStageEvent.java` | `RenderLevelStageEvent.Stage` | static fields | `AFTER_SKY`, `AFTER_SOLID_BLOCKS` (`RenderType.solid()`), `AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS` (`RenderType.cutoutMipped()`; the doubled `BLOCKS` is the real field name), `AFTER_CUTOUT_BLOCKS` (`RenderType.cutout()`), `AFTER_ENTITIES`, `AFTER_BLOCK_ENTITIES`, `AFTER_TRANSLUCENT_BLOCKS` (`RenderType.translucent()`), `AFTER_TRIPWIRE_BLOCKS` (`RenderType.tripwire()`), `AFTER_PARTICLES`, `AFTER_WEATHER`, `AFTER_LEVEL`. `Stage` is a class, not an enum; constructor is private. |
| same | `RenderLevelStageEvent.RegisterStageEvent` | `public Stage register(ResourceLocation name, @Nullable RenderType renderType)` | Mod bus. Posted from `Minecraft` constructor (l. 569) right after `new LevelRenderer(...)`. A stage bound to a `RenderType` is fired automatically from `renderSectionLayer`; a stage with `null` must be dispatched by the mod. Throws `IllegalArgumentException` if the RenderType already has a stage. |
| same | `RenderLevelStageEvent` | getters | `getStage()`, `getLevelRenderer()`, `getPoseStack()` (a new empty `PoseStack` when null was passed), `getModelViewMatrix()`, `getProjectionMatrix()`, `getRenderTick()`, `getPartialTick()` (returns `DeltaTracker`), `getCamera()`, `getFrustum()`. Not cancellable. Main bus. |

There is no "before" stage and no stage between the opaque passes and translucent terrain.

---

## 2. Chunk (section) system

### 2.1 Classes and visibility

| file | class | method/field | finding |
|---|---|---|---|
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | fields | `private final SectionOcclusionGraph sectionOcclusionGraph`; `private final ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections` (capacity 10000); `private final Set<BlockEntity> globalBlockEntities`; `private ViewArea viewArea`; `private SectionRenderDispatcher sectionRenderDispatcher`; `private Frustum cullingFrustum`. All private, no setters. |
| same | same | `public void allChanged()` (l. 709) | Creates `new SectionRenderDispatcher(level, this, Util.backgroundExecutor(), renderBuffers, minecraft.getBlockRenderer(), minecraft.getBlockEntityRenderDispatcher())` once, otherwise `setLevel`. Releases the old `ViewArea`, `sectionRenderDispatcher.blockUntilClear()`, builds `new ViewArea(sectionRenderDispatcher, level, options.getEffectiveRenderDistance(), this)`, `sectionOcclusionGraph.waitAndReset(viewArea)`, clears `visibleSections`. Called on level set, render distance change (from `setupRender`), from option callbacks in `Options` (e.g. `options.ao`, `biomeBlendRadius`), `VideoSettingsScreen`, `KeyboardHandler` (l. 140) and `Minecraft` (l. 928). |
| same | same | `public void setLevel(@Nullable ClientLevel level)` | Null level: `viewArea.releaseAllBuffers()`, `sectionRenderDispatcher.dispose()`, clears everything. |
| same | same | `private void setupRender(Camera camera, Frustum frustum, boolean hasCapturedFrustum, boolean isSpectator)` (l. 808) | Calls `allChanged()` if render distance changed; `viewArea.repositionCamera(playerX, playerZ)` when the player's section changed; `sectionRenderDispatcher.setCamera(cameraPos)`; `sectionOcclusionGraph.invalidate()` when camera moved by 8 blocks; `sectionOcclusionGraph.update(smartCull, camera, frustum, visibleSections)`; `applyFrustum(offsetFrustum(frustum))` rebuilds `visibleSections` when the graph changed or the camera rotated by 2 degrees. |
| same | same | `private void compileSections(Camera camera)` (l. 1961) | For each visible section with `isDirty() && levelLightEngine.lightOnInSection(sectionPos)`: either `sectionRenderDispatcher.rebuildSectionSync(section, renderRegionCache)` on the render thread (near sections / player-caused, depending on `options.prioritizeChunkUpdates()`) or queued for `section.rebuildSectionAsync(dispatcher, renderRegionCache)`. Between the two: `sectionRenderDispatcher.uploadAllPendingUploads()`. Each handled section gets `setNotDirty()`. Only VISIBLE sections are ever compiled. |
| same | same | `private void renderSectionLayer(RenderType renderType, double camX, double camY, double camZ, Matrix4f frustumMatrix, Matrix4f projectionMatrix)` (l. 1269) | See 2.4. Private, five call sites, all in `renderLevel`. |
| same | same | public helpers | `getSectionRenderDispatcher()`, `getFrustum()`, `getTicks()`, `isSectionCompiled(BlockPos)`, `hasRenderedAllSections()`, `countRenderedSections()`, `getTotalSections()`, `getLastViewDistance()`, `iterateVisibleBlockEntities(Consumer<BlockEntity>)` (Neo), `requestOutlineEffect()` (Neo), `needsUpdate()`, `onChunkLoaded(ChunkPos)`, `addRecentlyCompiledSection(RenderSection)`, `updateGlobalBlockEntities(Collection<BlockEntity> toRemove, Collection<BlockEntity> toAdd)`, `static Frustum offsetFrustum(Frustum)`. |
| `MC/renderer/ViewArea.java` | `ViewArea` | fields | `public SectionRenderDispatcher.RenderSection[] sections`; `protected int sectionGridSizeX/Y/Z`; `protected final LevelRenderer levelRenderer`; `protected final Level level`. Grid is `(2*viewDistance+1)` x `level.getSectionsCount()` x `(2*viewDistance+1)`. |
| same | same | `public void repositionCamera(double x, double z)` | Toroidal grid. A slot whose expected origin changed gets `RenderSection.setOrigin(x, y, z)`, which resets it to `UNCOMPILED` and dirty. This is how sections enter and leave the render grid. |
| same | same | `public void setDirty(int sectionX, int sectionY, int sectionZ, boolean playerChanged)` | Indexes by `Math.floorMod` on each axis and calls `RenderSection.setDirty(playerChanged)`. It does not check that the slot's current origin matches the requested section, so a far-away request marks whatever section occupies that slot. |
| same | same | `@Nullable protected RenderSection getRenderSectionAt(BlockPos pos)`; `protected void createSections(SectionRenderDispatcher)`; `public void releaseAllBuffers()` | `createSections` throws unless `Minecraft.getInstance().isSameThread()`. |
| `MC/renderer/chunk/SectionRenderDispatcher.java` | `SectionRenderDispatcher` | fields | `private final PriorityBlockingQueue<CompileTask> toBatchHighPriority`; `private final Queue<CompileTask> toBatchLowPriority`; `private final Queue<Runnable> toUpload` (concurrent); `final SectionBufferBuilderPack fixedBuffers`; `private final SectionBufferBuilderPool bufferPool`; `private final ProcessorMailbox<Runnable> mailbox` (named `"Section Renderer"`); `private final Executor executor`; `ClientLevel level`; `final LevelRenderer renderer`; `final SectionCompiler sectionCompiler` (package-private, final). |
| same | same | `private void runTask()` | When a pack is free in `bufferPool`, polls a task and runs `task.doTask(pack)` via `CompletableFuture.supplyAsync(..., this.executor)`. The executor is `Util.backgroundExecutor()` (a `ForkJoinPool`, threads `Worker-Main-N`, size `clamp(availableProcessors - 1, 1, max)`, `max.bg.threads` system property; `net/minecraft/Util.java` l. 149-197). High priority gets a quota of 2 per low-priority task (`pollTask`). |
| same | same | public API | `setLevel(ClientLevel)`, `getStats()`, `getToBatchCount()`, `getToUpload()`, `getFreeBufferCount()`, `setCamera(Vec3)`, `getCameraPosition()`, `uploadAllPendingUploads()`, `rebuildSectionSync(RenderSection, RenderRegionCache)`, `blockUntilClear()`, `schedule(RenderSection.CompileTask)`, `uploadSectionLayer(MeshData, VertexBuffer)`, `uploadSectionIndexBuffer(ByteBufferBuilder.Result, VertexBuffer)`, `isQueueEmpty()`, `dispose()`. |
| same | `SectionRenderDispatcher.RenderSection` (public inner, non-static) | fields | `public final int index`; `public final AtomicReference<CompiledSection> compiled`; `private final Map<RenderType, VertexBuffer> buffers` (one `VertexBuffer(Usage.STATIC)` per `RenderType.chunkBufferLayers()` entry, created in the constructor on the render thread); `private boolean dirty = true`; `final BlockPos.MutableBlockPos origin`; `private boolean playerChanged`. |
| same | same | methods | `getBoundingBox()`, `getBuffer(RenderType)`, `setOrigin(int,int,int)`, `getCompiled()`, `releaseBuffers()`, `getOrigin()`, `setDirty(boolean playerChanged)`, `setNotDirty()`, `isDirty()`, `isDirtyFromPlayer()`, `getRelativeOrigin(Direction)`, `hasAllNeighbors()`, `resortTransparency(RenderType, SectionRenderDispatcher)`, `createCompileTask(RenderRegionCache)`, `rebuildSectionAsync(SectionRenderDispatcher, RenderRegionCache)`, `compileSync(RenderRegionCache)`, `isAxisAlignedWith(int,int,int)` are public. `reset()`, `doesChunkExistAt` are private. `setCompiled(CompiledSection)`, `updateGlobalBlockEntities(Collection<BlockEntity>)`, `createVertexSorting()` are package-private. `getDistToPlayerSqr()`, `cancelTasks()` are protected. |
| same | `RenderSection.CompileTask` (abstract, package-private), `RebuildTask` (name `rend_chk_rebuild`), `ResortTransparencyTask` (name `rend_chk_sort`) | `doTask(SectionBufferBuilderPack)` | Rebuild: cancelled if `!hasAllNeighbors()`. Null region (empty section): `updateGlobalBlockEntities(Set.of())`, `setCompiled(CompiledSection.EMPTY)`. Otherwise `sectionCompiler.compile(sectionPos, region, createVertexSorting(), pack, additionalRenderers)`, `updateGlobalBlockEntities(results.globalBlockEntities)`, builds a `CompiledSection`, calls `uploadSectionLayer(meshData, getBuffer(renderType))` and `hasBlocks.add(renderType)` for each entry of `results.renderedLayers`, then `setCompiled(...)`. |
| same | `SectionRenderDispatcher.CompiledSection` (public static) | fields/methods | `UNCOMPILED` and `EMPTY` singletons; `final Set<RenderType> hasBlocks`; `final List<BlockEntity> renderableBlockEntities`; `VisibilitySet visibilitySet`; `@Nullable MeshData.SortState transparencyState` (package-private fields). Public: `hasNoRenderableLayers()`, `isEmpty(RenderType)`, `getRenderableBlockEntities()`, `facesCanSeeEachother(Direction, Direction)`. |
| `MC/renderer/chunk/SectionCompiler.java` | `SectionCompiler` (public) | `public SectionCompiler.Results compile(SectionPos sectionPos, RenderChunkRegion region, VertexSorting vertexSorting, SectionBufferBuilderPack sectionBufferBuilderPack, List<AddSectionGeometryEvent.AdditionalSectionRenderer> additionalRenderers)` | The meshing loop. See 3.1. `Results` is `public static final` with public fields `globalBlockEntities`, `blockEntities`, `renderedLayers` (`Map<RenderType, MeshData>`), `visibilitySet`, `transparencyState`, and `release()`. |
| `MC/renderer/chunk/RenderChunkRegion.java` | `RenderChunkRegion implements BlockAndTintGetter` (public class, package-private constructors) | `RADIUS = 1`, `SIZE = 3` | A 3x3 column snapshot. `getBlockState`, `getFluidState`, `getBlockEntity` read the snapshot; `getLightEngine()`, `getBlockTint(...)`, `getShade(...)` delegate to the LIVE `Level`. Neo adds `getModelData(BlockPos)` (from a snapshot) and `getAuxLightManager(ChunkPos)`. |
| `MC/renderer/chunk/RenderChunk.java` | `RenderChunk` (package-private) | constructor | Copies `chunk.getBlockEntities()` to an `ImmutableMap` and each non-air `LevelChunkSection.getStates().copy()`. Block entity OBJECTS are shared, not copied. |
| `MC/renderer/chunk/RenderRegionCache.java` | `RenderRegionCache` | `@Nullable public RenderChunkRegion createRegion(Level level, SectionPos sectionPos, boolean nullForEmpty)` | Returns null for an empty section when `nullForEmpty` (true when no additional NeoForge renderers were registered). Takes `level.getModelDataManager().snapshotSectionRegion(...)`. Built on the render thread (`createCompileTask`). |
| `MC/renderer/SectionOcclusionGraph.java` | `SectionOcclusionGraph` | `update(boolean smartCull, Camera, Frustum, List<RenderSection>)`, `invalidate()`, `addSectionsInFrustum(Frustum, List<RenderSection>)`, `consumeFrustumUpdate()`, `onChunkLoaded(ChunkPos)`, `onSectionCompiled(RenderSection)`, `waitAndReset(@Nullable ViewArea)` | Full rebuild runs on `Util.backgroundExecutor().submit(...)` (`scheduleFullUpdate`, private); partial updates on the render thread. Uses `CompiledSection.facesCanSeeEachother`, i.e. the `VisibilitySet` produced by `SectionCompiler`. |
| `MC/renderer/RenderBuffers.java` | `RenderBuffers` | constructor `RenderBuffers(int maxSectionBuilders)` | `SectionBufferBuilderPool.allocate(n)` (n = `availableProcessors`, capped by 30% of max heap / `SectionBufferBuilderPack.TOTAL_BUFFERS_SIZE`), one `fixedBufferPack` for sync builds, the fixed-buffer `SequencedMap` for `bufferSource()`, posts `RegisterRenderBuffersEvent`, plus `crumblingBufferSource()` and `outlineBufferSource()`. |

### 2.2 How sections are marked dirty

| file | class | method | finding |
|---|---|---|---|
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | `public void blockChanged(BlockGetter, BlockPos, BlockState oldState, BlockState newState, int flags)` | -> `setBlockDirty(pos, (flags & 8) != 0)` (private) -> 3x3x3 block neighbourhood -> `setSectionDirty(sx, sy, sz, playerChanged)` (private 4-arg). |
| same | same | `public void setBlocksDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ)` | Expands the box by 1 block and marks every touched section. |
| same | same | `public void setBlockDirty(BlockPos pos, BlockState oldState, BlockState newState)` | Only if `minecraft.getModelManager().requiresRender(oldState, newState)`. |
| same | same | `public void setSectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ)` | 27 sections. |
| same | same | `public void setSectionDirty(int sectionX, int sectionY, int sectionZ)` -> `private void setSectionDirty(int, int, int, boolean)` | The private overload is the single funnel: `this.viewArea.setDirty(x, y, z, playerChanged)`. |
| `MC/multiplayer/ClientLevel.java` | `ClientLevel` | `sendBlockUpdated(...)` -> `levelRenderer.blockChanged(...)`; `setBlocksDirty(BlockPos, BlockState, BlockState)` -> `levelRenderer.setBlockDirty(...)`; `setSectionDirtyWithNeighbors(int,int,int)` -> `levelRenderer.setSectionDirtyWithNeighbors(...)`; `onChunkLoaded(ChunkPos)` -> tint cache invalidation, `entityStorage.startTicking`, `levelRenderer.onChunkLoaded(pos)` | |
| `MC/multiplayer/ClientChunkCache.java` | `ClientChunkCache` | `public void onLightUpdate(LightLayer layer, SectionPos pos)` | `Minecraft.getInstance().levelRenderer.setSectionDirty(pos.x(), pos.y(), pos.z())`. Called from `LayerLightSectionStorage` (l. 273) when the light engine swaps visible data. |
| `MC/multiplayer/ClientPacketListener.java` | `ClientPacketListener` | `enableChunkLight(LevelChunk, int, int)`, `readSectionList(...)`, `handleChunksBiomes(...)` | Each calls `level.setSectionDirtyWithNeighbors(...)` or `levelRenderer.setSectionDirty(...)`. |

Other state changes that are NOT routed through `ViewArea.setDirty`: `RenderSection.setOrigin` -> `reset()` (sets `dirty = true` directly), and `RebuildTask.cancel()` -> `RenderSection.this.setDirty(false)`.

Chunk load/unload:

- Load: `ClientChunkCache.replaceWithPacketData(...)` calls `this.level.onChunkLoaded(chunkpos)` and posts `net.neoforged.neoforge.event.level.ChunkEvent.Load(levelchunk, false)` on `NeoForge.EVENT_BUS`.
- Unload: `ClientChunkCache.drop(ChunkPos)` posts `ChunkEvent.Unload(levelchunk)` then `storage.replace(i, levelchunk, null)` -> `ClientLevel.unload(LevelChunk)`. `ClientLevel.unload` does NOT notify `LevelRenderer`. Vanilla has no "section unloaded" callback for the renderer; sections simply get re-origined by `ViewArea.repositionCamera`.
- `ClientChunkCache.updateViewRadius(int)` drops out-of-range chunks by not copying them into the new `Storage`; that path calls neither `unload` nor posts `ChunkEvent.Unload`.

### 2.3 Vertex buffer upload

| file | class | method | finding |
|---|---|---|---|
| `MC/renderer/chunk/SectionRenderDispatcher.java` | `SectionRenderDispatcher` | `public CompletableFuture<Void> uploadSectionLayer(MeshData meshData, VertexBuffer vertexBuffer)` | `CompletableFuture.runAsync(() -> { vertexBuffer.bind(); vertexBuffer.upload(meshData); VertexBuffer.unbind(); }, this.toUpload::add)`. The runnable is queued; it executes on the render thread in `uploadAllPendingUploads()` (called from `LevelRenderer.compileSections`, and `dispose()`). |
| `B3D/vertex/VertexBuffer.java` | `VertexBuffer` | `public void upload(MeshData)` | `RenderSystem.assertOnRenderThread()`; `glBindBuffer(GL_ARRAY_BUFFER)`, `format.setupBufferState()` when the format changed, `RenderSystem.glBufferData(34962, buffer, usage.id)`; index data via `glBufferData(34963, ...)` or the shared `RenderSystem.AutoStorageIndexBuffer` (`RenderSystem.getSequentialBuffer(mode)`). One VBO + one IBO + one VAO per `VertexBuffer`; full re-specification with `glBufferData` every upload. Closes the `MeshData`. |
| same | same | `bind()`, `static unbind()`, `draw()`, `drawWithShader(Matrix4f modelView, Matrix4f projection, ShaderInstance)`, `uploadIndexBuffer(ByteBufferBuilder.Result)`, `close()`, `isInvalid()`, `getFormat()` | `bind`/`unbind` call `BufferUploader.invalidate()`. `draw()` is `RenderSystem.drawElements(mode.asGLMode, indexCount, indexType.asGLType)`. Constructor asserts render thread. |

### 2.4 `LevelRenderer.renderSectionLayer` in detail (l. 1269-1339)

1. `RenderSystem.assertOnRenderThread()`; `renderType.setupRenderState()` (binds block atlas to shader texture 0 through `TextureStateShard`, lightmap to texture 2 through `LightmapStateShard`, sets the shader through `ShaderStateShard`, sets blend, and binds the Fabulous target for translucent/tripwire).
2. If `renderType == RenderType.translucent()`: profiler `translucent_sort`; when the camera moved more than 1 block, up to 15 visible sections get `resortTransparency(renderType, sectionRenderDispatcher)`.
3. Profiler `filterempty` then `render_<type>`.
4. `ShaderInstance shaderinstance = RenderSystem.getShader(); shaderinstance.setDefaultUniforms(VertexFormat.Mode.QUADS, frustumMatrix, projectionMatrix, minecraft.getWindow()); shaderinstance.apply(); Uniform uniform = shaderinstance.CHUNK_OFFSET;`
5. Iterates `visibleSections` front-to-back, or back-to-front for translucent. For each section with `!getCompiled().isEmpty(renderType)`: `uniform.set((float)(origin.x - camX), (float)(origin.y - camY), (float)(origin.z - camZ)); uniform.upload(); vertexbuffer.bind(); vertexbuffer.draw();`. One draw call per section per layer.
6. `uniform.set(0,0,0)`; `shaderinstance.clear()`; `VertexBuffer.unbind()`.
7. `ClientHooks.dispatchRenderStage(renderType, this, frustumMatrix, projectionMatrix, this.ticks, minecraft.gameRenderer.getMainCamera(), this.getFrustum())`.
8. `renderType.clearRenderState()`.

Section vertices are section-local (0..16). The camera-relative translation is the `ChunkOffset` uniform.

### 2.5 NeoForge hooks in the chunk path

| file | class | method | finding |
|---|---|---|---|
| `NF/client/event/AddSectionGeometryEvent.java` | `AddSectionGeometryEvent` | `addRenderer(AdditionalSectionRenderer)`, `getSectionOrigin()`, `getLevel()` | Main bus. Fired on the main client thread from `RenderSection.createCompileTask` via `ClientHooks.gatherAdditionalRenderers(BlockPos sectionOrigin, Level level)` every time a section is queued for rebuild. The registered `AdditionalSectionRenderer.render(SectionRenderingContext)` runs later on the meshing thread via `ClientHooks.addAdditionalGeometry(...)`, called in `SectionCompiler.compile` after the block loop. |
| same | `AddSectionGeometryEvent.SectionRenderingContext` | `getOrCreateChunkBuffer(RenderType)`, `getQuadLighter(boolean smooth)`, `getPoseStack()`, `getRegion()` | `getOrCreateChunkBuffer` requires `type.getChunkLayerId() != -1`. |
| `MC/renderer/chunk/SectionCompiler.java` | `SectionCompiler` | block loop | Neo patch: `model.getModelData(region, pos, state, region.getModelData(pos))`, then `for (RenderType rt : model.getRenderTypes(state, random, modelData))` -> `blockRenderer.renderBatched(state, pos, region, poseStack, builder, true, random, modelData, rt)`. A block can emit into several chunk layers. |
| `NF/client/model/data/ModelDataManager.java` | `ModelDataManager` | `requestRefresh(BlockEntity)`, `getAt(BlockPos)`, `getAt(SectionPos)`, `snapshotSectionRegion(int,int,int,int,int,int)` | Owned by the thread that created it; `requestRefresh` and `snapshotSectionRegion` throw `UnsupportedOperationException` on other threads. Reached by `ClientLevel.getModelDataManager()` / `ClientLevel.getModelData(BlockPos)`. |
| `MC/renderer/RenderType.java` | `RenderType` | `public int chunkLayerId`, `public final int getChunkLayerId()` | Neo: index in `chunkBufferLayers()` or -1. `CHUNK_BUFFER_LAYERS = ImmutableList.of(solid(), cutoutMipped(), cutout(), translucent(), tripwire())`. The list is fixed; there is no event to add a chunk layer. |

Not present: an event for "section compiled", "section dirty", "section uploaded", or any switch to disable vanilla terrain drawing.

---

## 3. Block and fluid meshing

### 3.1 The vanilla loop (`SectionCompiler.compile`)

For each `BlockPos` in the 16x16x16 section:

1. `blockstate.isSolidRender(region, pos)` -> `VisGraph.setOpaque(pos)`.
2. `blockstate.hasBlockEntity()` -> `handleBlockEntity`: if a `BlockEntityRenderer` exists, goes to `results.globalBlockEntities` when `renderer.shouldRenderOffScreen(be)`, else `results.blockEntities`.
3. Fluid: `RenderType rt = ItemBlockRenderTypes.getRenderLayer(fluidstate)`; `blockRenderer.renderLiquid(pos, region, builder, blockstate, fluidstate)`.
4. `blockstate.getRenderShape() == RenderShape.MODEL`: model data + render types loop (2.5), with `posestack.translate(sectionRelative x/y/z)`.

Then additional NeoForge geometry, then for each started layer `BufferBuilder.build()`; translucent gets `meshdata.sortQuads(pack.buffer(RenderType.translucent()), vertexSorting)`. Buffers are `new BufferBuilder(byteBufferBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK)`. `ModelBlockRenderer.enableCaching()` at start and `ModelBlockRenderer.clearCache()` at end.

### 3.2 Classes

| file | class | method/field | finding |
|---|---|---|---|
| `MC/renderer/block/BlockRenderDispatcher.java` | `BlockRenderDispatcher` | `public void renderBatched(BlockState, BlockPos, BlockAndTintGetter, PoseStack, VertexConsumer, boolean checkSides, RandomSource, ModelData modelData, RenderType renderType)` | Delegates to `modelRenderer.tesselateBlock(level, getBlockModel(state), state, pos, poseStack, consumer, checkSides, random, state.getSeed(pos), OverlayTexture.NO_OVERLAY, modelData, renderType)`. |
| same | same | `public void renderLiquid(BlockPos, BlockAndTintGetter, VertexConsumer, BlockState, FluidState)` | First `IClientFluidTypeExtensions.of(fluidState).renderFluid(fluidState, level, pos, consumer, blockState)`; if that returns true vanilla is skipped; else `liquidBlockRenderer.tesselate(...)`. |
| same | same | `getBlockModel(BlockState)`, `getModelRenderer()`, `getLiquidBlockRenderer()`, `getBlockModelShaper()`, `renderBreakingTexture(..., ModelData)`, `renderSingleBlock(..., ModelData, RenderType)` | All public. The constructor creates `new net.neoforged.neoforge.client.model.lighting.LightPipelineAwareModelBlockRenderer(blockColors)` as the model renderer. |
| `MC/renderer/block/ModelBlockRenderer.java` | `ModelBlockRenderer` | `public void tesselateBlock(BlockAndTintGetter, BakedModel, BlockState, BlockPos, PoseStack, VertexConsumer, boolean checkSides, RandomSource, long seed, int packedOverlay, ModelData modelData, RenderType renderType)` | AO decision: `Minecraft.useAmbientOcclusion()` AND `model.useAmbientOcclusion(state, modelData, renderType)` (`TRUE` -> on, `DEFAULT` -> on only if `state.getLightEmission(level, pos) == 0`, `FALSE` -> off). Applies `state.getOffset(level, pos)`. Then `tesselateWithAO` or `tesselateWithoutAO` (both public, overridable). |
| same | same | `tesselateWithAO(...)` | For each `Direction`: `random.setSeed(seed)`, `model.getQuads(state, direction, random, modelData, renderType)`, face culling via `Block.shouldRenderFace(state, level, pos, direction, neighbourPos)`, then `renderModelFaceAO`. Finally the unculled list (`direction == null`). AO maths in the package-private `AmbientOcclusionFace` with `AdjacencyInfo`, `AmbientVertexRemap`, `SizeInfo` enums. |
| same | same | `private void putQuadData(...)` | Tint: `blockColors.getColor(state, level, pos, quad.getTintIndex())` when `quad.isTinted()`. Emits with `consumer.putBulkData(pose, quad, float[4] brightness, r, g, b, 1.0F, int[4] lightmap, packedOverlay, true)`. AO brightness is baked into vertex colour; packed light goes to UV2. |
| same | same | `static final ThreadLocal<ModelBlockRenderer.Cache> CACHE`; `public static void enableCaching()`; `public static void clearCache()` | Per-thread 100-entry caches of `LevelRenderer.getLightColor` and `state.getShadeBrightness`. |
| `NF/client/model/lighting/LightPipelineAwareModelBlockRenderer.java` | `LightPipelineAwareModelBlockRenderer extends ModelBlockRenderer` (`@ApiStatus.Internal`) | overrides `tesselateWithoutAO`/`tesselateWithAO` | Uses NeoForge's `QuadLighter` only when `NeoForgeConfig.CLIENT.experimentalForgeLightPipelineEnabled` is true (default false). Lighters are `ThreadLocal<QuadLighter>`; `getQuadLighter(boolean smooth)`. |
| `MC/renderer/block/LiquidBlockRenderer.java` | `LiquidBlockRenderer` | `public void tesselate(BlockAndTintGetter, BlockPos, VertexConsumer, BlockState, FluidState)` | Sprites from `net.neoforged.neoforge.client.textures.FluidSpriteCache.getFluidSprites(level, pos, fluidState)`; tint from `IClientFluidTypeExtensions.of(fluidState).getTintColor(fluidState, level, pos)`. Every vertex is written with `.setNormal(0.0F, 1.0F, 0.0F)` regardless of face. Light = max of the block and the block above (`getLightColor`, private). |
| `MC/resources/model/BakedModel.java` | `BakedModel extends IBakedModelExtension` | `@Deprecated List<BakedQuad> getQuads(@Nullable BlockState, @Nullable Direction, RandomSource)`, `useAmbientOcclusion()`, `isGui3d()`, `usesBlockLight()`, `isCustomRenderer()`, `getParticleIcon()`, `getTransforms()`, `getOverrides()` | |
| `NF/client/extensions/IBakedModelExtension.java` | `IBakedModelExtension` | `default List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource rand, ModelData data, @Nullable RenderType renderType)`; `default TriState useAmbientOcclusion(BlockState state, ModelData data, RenderType renderType)`; `default ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData modelData)`; `default ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource rand, ModelData data)` (default `ItemBlockRenderTypes.getRenderLayers(state)`); `default TextureAtlasSprite getParticleIcon(ModelData data)`; item variants `getRenderTypes(ItemStack, boolean fabulous)`, `getRenderPasses(ItemStack, boolean fabulous)`, `applyTransform(...)` | The 5-argument `getQuads` is the one the chunk mesher calls. |
| `NF/client/ChunkRenderTypeSet.java` | `ChunkRenderTypeSet implements Iterable<RenderType>` | `none()`, `all()`, `of(RenderType...)`, `of(Collection<RenderType>)`, `union(...)`, `intersection(...)`, `isEmpty()`, `contains(RenderType)`, `asList()` | BitSet over `RenderType.chunkBufferLayers()`. |
| `NF/client/model/data/ModelData.java` | `ModelData` | `EMPTY`, `getProperties()`, `has(ModelProperty<?>)`, `get(ModelProperty<T>)`, `derive()`, `static builder()`, `static of(ModelProperty<T>, T)` | Immutable. |
| `MC/renderer/ItemBlockRenderTypes.java` | `ItemBlockRenderTypes` | `getRenderLayers(BlockState)` (returns `ChunkRenderTypeSet`), `getRenderLayer(FluidState)`, `getChunkRenderType(BlockState)` (deprecated), `setFancy(boolean)`, `setRenderLayer(...)` overloads | `setRenderLayer` is `synchronized` and guarded by `checkClientLoading()`. Leaves switch between cutout-mipped and solid on `renderCutout`. |
| `MC/renderer/block/model/BakedQuad.java` | `BakedQuad` | `int[] getVertices()`, `getTintIndex()`, `isTinted()`, `getDirection()`, `getSprite()`, `isShade()`, `hasAmbientOcclusion()` (Neo) | |
| `MC/color/block/BlockColors.java` | `BlockColors` | `public int getColor(BlockState, @Nullable BlockAndTintGetter, @Nullable BlockPos, int tintIndex)` | Backed by an `IdentityHashMap<Block, BlockColor>`; populated at startup and through `RegisterColorHandlersEvent.Block`. Read-only afterwards. |
| `MC/color/block/BlockTintCache.java` | `BlockTintCache` | `getColor(BlockPos)`, `invalidateForChunk(int,int)`, `invalidateAll()` | Biome tint cache, thread-safe: `ThreadLocal<LatestCacheInfo>` + `ReentrantReadWriteLock`. Held by `ClientLevel.tintCaches`; resolved through `ClientLevel.getBlockTint(BlockPos, ColorResolver)`; computed by `ClientLevel.calculateBlockTint(BlockPos, ColorResolver)` using `options.biomeBlendRadius()`. |
| `NF/client/extensions/common/IClientFluidTypeExtensions.java` | `IClientFluidTypeExtensions` | `static of(FluidState)`, `of(Fluid)`, `of(FluidType)`; `getTintColor()`, `getStillTexture()`, `getFlowingTexture()`, `getOverlayTexture()`, `getRenderOverlayTexture(Minecraft)`, `renderOverlay(Minecraft, PoseStack)`, `modifyFogColor(Camera, float, ClientLevel, int, float, Vector3f)`, `modifyFogRender(Camera, FogRenderer.FogMode, float, float, float, float, FogShape)`, position-aware `getStillTexture/getFlowingTexture/getOverlayTexture/getTintColor(FluidState, BlockAndTintGetter, BlockPos)`, `FluidStack` variants, `default boolean renderFluid(FluidState fluidState, BlockAndTintGetter getter, BlockPos pos, VertexConsumer vertexConsumer, BlockState blockState)` | `renderFluid` returning true replaces vanilla fluid meshing for that fluid. |

### 3.3 BakedQuad vertex layout

| file | class | field | finding |
|---|---|---|---|
| `B3D/vertex/DefaultVertexFormat.java` | `DefaultVertexFormat` | `BLOCK` | `Position` (`VertexFormatElement.POSITION`, 3 x FLOAT), `Color` (`COLOR`, 4 x UBYTE), `UV0` (2 x FLOAT), `UV2` (2 x SHORT, lightmap), `Normal` (3 x BYTE), `.padding(1)`. 32 bytes per vertex. |
| `NF/client/model/IQuadTransformer.java` | `IQuadTransformer` | `STRIDE`, `POSITION`, `COLOR`, `UV0`, `UV1`, `UV2`, `NORMAL` | `STRIDE = DefaultVertexFormat.BLOCK.getVertexSize() / 4` (8 ints); the others are int offsets computed from `DefaultVertexFormat.BLOCK.getOffset(element) / 4` (`UV1` is -1 because BLOCK has no UV1). `BakedQuad.getVertices()` is 4 vertices x 8 ints in BLOCK layout. |
| `B3D/vertex/VertexConsumer.java` | `VertexConsumer` | `default void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue, float alpha, int[] lightmap, int packedOverlay, boolean readExistingColor)` | Reads position floats at byte 0/4/8, colour bytes at 12..15, UV floats at 16/20; Neo also applies baked alpha, baked lighting (`applyBakedLighting`) and baked normals (`applyBakedNormals`). Emits `addVertex(x, y, z, argb, u, v, packedOverlay, packedLight, nx, ny, nz)`. |

There is no tangent, no material id and no per-vertex sprite reference in the BLOCK format. The only path back to the texture is `BakedQuad.getSprite()` at meshing time (derived: a PBR mesher must capture material/sprite data while it still has the `BakedQuad`, or recover it from UVs).

### 3.4 What vanilla does for thread safety, and what a worker-thread mesher needs

Verified vanilla measures:

- Block states and the block entity map are snapshotted on the render thread (`RenderRegionCache.createRegion` -> `RenderChunk`).
- NeoForge model data is snapshotted on the render thread (`ModelDataManager.snapshotSectionRegion`).
- `AddSectionGeometryEvent` is fired on the render thread; only the returned lambdas run on workers.
- Per-thread caches: `ModelBlockRenderer.CACHE`, `BlockTintCache.latestChunkOnThread`, NeoForge `QuadLighter` thread-locals.
- Each worker task owns one `SectionBufferBuilderPack` from the pool; `RandomSource.create()` and `new PoseStack()` are created per compile.
- GL work is never done on workers: uploads go through the `toUpload` queue.

NOT snapshotted (read live from the worker thread): light (`RenderChunkRegion.getLightEngine()` returns `level.getLightEngine()`), biome tint (`level.getBlockTint`), shade (`level.getShade`), block entity instances, and `RenderSection.hasAllNeighbors()` -> `level.getChunk(...)`.

A custom worker-thread mesher therefore needs: a block-state snapshot of the section plus a 1-block border (vanilla takes 3x3 chunk columns), a model-data snapshot taken on the render thread, `BakedModel` access via `BlockRenderDispatcher.getBlockModel` (models are immutable after reload, but a resource reload replaces them, so in-flight tasks must be cancelled on reload as vanilla does with `allChanged()` -> `blockUntilClear()`), a per-task `RandomSource` seeded with `state.getSeed(pos)` before every `getQuads` call, and its own vertex buffers. Mod `BakedModel.getQuads` implementations are only guaranteed to be safe under the same conditions vanilla meshing uses.

---

## 4. Lighting data

| file | class | method/field | finding |
|---|---|---|---|
| `net/minecraft/world/level/lighting/LevelLightEngine.java` | `LevelLightEngine implements LightEventListener` | `checkBlock(BlockPos)`, `hasLightWork()`, `runLightUpdates()`, `updateSectionStatus(SectionPos, boolean isEmpty)`, `setLightEnabled(ChunkPos, boolean)`, `propagateLightSources(ChunkPos)`, `getLayerListener(LightLayer)`, `queueSectionData(LightLayer, SectionPos, @Nullable DataLayer)`, `retainData(ChunkPos, boolean)`, `getRawBrightness(BlockPos, int skyDarken)`, `lightOnInSection(SectionPos)`, `getLightSectionCount()`, `getMinLightSection()`, `getMaxLightSection()` | `LIGHT_SECTION_PADDING = 1`. Client instance: `new LevelLightEngine(this, true, level.dimensionType().hasSkyLight())` in `ClientChunkCache` (l. 43), reachable by `ClientChunkCache.getLightEngine()`. |
| `net/minecraft/world/level/lighting/LayerLightEventListener.java` | `LayerLightEventListener` | `@Nullable DataLayer getDataLayerData(SectionPos)`, `int getLightValue(BlockPos)` | Per-layer (block/sky) access. `getDataLayerData` gives the raw nibble array of a section; this is the cheapest way to copy a section's light into a GPU volume. |
| `net/minecraft/world/level/chunk/DataLayer.java` | `DataLayer` | `LAYER_COUNT = 16`, `LAYER_SIZE = 128`, `SIZE = 2048`; `get(int x, int y, int z)`, `set(...)`, `getData()`, `copy()`, `isEmpty()`, `isDefinitelyHomogenous()`, `isDefinitelyFilledWith(int)`, `fill(int)` | 4 bits per block, 2048 bytes per section; `data` may be null with a `defaultValue` (homogeneous). |
| `net/minecraft/world/level/BlockAndTintGetter.java` | `BlockAndTintGetter` | `default int getBrightness(LightLayer, BlockPos)`, `default int getRawBrightness(BlockPos, int)`, `default boolean canSeeSky(BlockPos)` | `getBrightness` = `getLightEngine().getLayerListener(layer).getLightValue(pos)`. |
| `MC/multiplayer/ClientPacketListener.java` | `ClientPacketListener` | `handleLevelChunkWithLight(ClientboundLevelChunkWithLightPacket)` | `updateLevelChunk(x, z, chunkData)` immediately, then `level.queueLightUpdate(() -> { applyLightData(x, z, lightData); enableChunkLight(chunk, x, z); })`. |
| same | same | `handleLightUpdatePacket(ClientboundLightUpdatePacket)` | `level.queueLightUpdate(() -> this.applyLightData(x, z, lightData))`. |
| same | same | `private void applyLightData(int x, int z, ClientboundLightUpdatePacketData data)` / `private void readSectionList(...)` | Per light section: `lightEngine.queueSectionData(layer, SectionPos.of(x, y, z), new DataLayer(bytes.clone()) or new DataLayer())` and `level.setSectionDirtyWithNeighbors(x, y, z)`; finally `lightEngine.setLightEnabled(new ChunkPos(x, z), true)`. |
| same | same | `private void enableChunkLight(LevelChunk, int, int)` | `lightEngine.updateSectionStatus(SectionPos.of(chunkPos, y), section.hasOnlyAir())` and `level.setSectionDirtyWithNeighbors(...)` per section. |
| same | same | `handleForgetLevelChunk` -> `queueLightRemoval` | Queues `setLightEnabled(chunkPos, false)`, `queueSectionData(BLOCK/SKY, sectionPos, null)`, `updateSectionStatus(..., true)`. |
| `MC/multiplayer/ClientLevel.java` | `ClientLevel` | `public void queueLightUpdate(Runnable)`, `public void pollLightUpdates()`, `public boolean isLightUpdateQueueEmpty()` | `pollLightUpdates` runs `max(10, size/10)` queued tasks per frame (all of them once the queue reaches 1000). It is called from `LevelRenderer.renderLevel` (section `light_update_queue`), followed by `lightEngine.runLightUpdates()`. So client light data changes on the render thread, once per frame, at the top of `renderLevel`. |
| `MC/multiplayer/ClientChunkCache.java` | `ClientChunkCache` | `onLightUpdate(LightLayer, SectionPos)` | -> `levelRenderer.setSectionDirty(x, y, z)`. This is the "light changed in section" signal. |
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | `public static int getLightColor(BlockAndTintGetter level, BlockPos pos)`; `public static int getLightColor(BlockAndTintGetter level, BlockState state, BlockPos pos)` | `state.emissiveRendering(level, pos)` -> `15728880`. Else `sky = getBrightness(SKY, pos)`, `block = max(getBrightness(BLOCK, pos), state.getLightEmission(level, pos))`, returns `sky << 20 | block << 4`. |
| `MC/renderer/LightTexture.java` | `LightTexture` | constants | `FULL_BRIGHT = 15728880`, `FULL_SKY = 15728640`, `FULL_BLOCK = 240`; `static pack(int block, int sky)`, `static block(int)`, `static sky(int)`. |
| same | same | constructor | `new DynamicTexture(16, 16, false)` registered as `"light_map"` via `TextureManager.register(String, DynamicTexture)`. |
| same | same | `public void tick()` | `blockLightRedFlicker += (random - random) * random * random * 0.1; blockLightRedFlicker *= 0.9; updateLightTexture = true`. Called from `GameRenderer.tick()`, so the texture is rebuilt at most once per client tick. |
| same | same | `public void updateLightTexture(float partialTicks)` | Called first thing in `GameRenderer.renderLevel`. Inputs: `level.getSkyDarken(1.0F)` (sky flash forces 1.0), darkness effect (`options.darknessEffectScale()`), night vision / conduit, `blockLightRedFlicker + 1.5F`, `getBrightness(level.dimensionType(), level)` (`f/(4-3f)` lerped by `dimensionType.ambientLight()`), `level.effects().forceBrightLightmap()`, `gameRenderer.getDarkenWorldAmount`, the NeoForge hook `level.effects().adjustLightmapColors(level, partialTicks, skyDarken, blockLightRedFlicker, skyLight, pixelX, pixelY, colors)`, and gamma (`options.gamma()`, `notGamma`). Pixel (x = block light j, y = sky light i) written with `lightPixels.setPixelRGBA(j, i, ...)`, then `lightTexture.upload()`. |
| same | same | `public void turnOnLightLayer()` / `turnOffLightLayer()` | On: `RenderSystem.setShaderTexture(2, lightTextureLocation)`, `textureManager.bindForSetup(...)`, linear min/mag filter. Off: `RenderSystem.setShaderTexture(2, 0)`. The lightmap is shader texture slot 2 (`Sampler2`); the overlay texture is slot 1 (`RenderSystem.setupOverlayColor` -> `setShaderTexture(1, id)`). |

Derived: the vanilla lightmap already contains time of day, flicker, gamma and dimension effects. A deferred renderer that wants raw block/sky light must take the two 4-bit values (from UV2, or from `DataLayer`) and do its own shading; it should still honour `adjustLightmapColors` and `forceBrightLightmap` for modded dimensions, or sample the vanilla lightmap for the ambient term.

---

## 5. GL layer

### 5.1 Window and context

| file | class | method | finding |
|---|---|---|---|
| `B3D/platform/Window.java` | `Window` | constructor (l. 82-105) | `GLFW.glfwDefaultWindowHints()` then numeric hints: `(139265, 196609)`, `(139275, 221185)`, `(139266, 3)`, `(139267, 2)`, `(139272, 204801)`, `(139270, 1)`. In GLFW's constant table these are CLIENT_API = OPENGL_API, CONTEXT_CREATION_API = NATIVE, CONTEXT_VERSION_MAJOR = 3, CONTEXT_VERSION_MINOR = 2, OPENGL_PROFILE = CORE, OPENGL_FORWARD_COMPAT = true (the names are not in these sources, only the numbers). The window itself comes from `net.neoforged.fml.loading.ImmediateWindowHandler.setupMinecraftWindow(...)` (FML early window, not in these sources). Then `GLFW.glfwMakeContextCurrent(this.window)`, `GL.createCapabilities()`. |
| `B3D/systems/RenderSystem.java` | `RenderSystem` | `getCapsString()` | Returns the literal `"Using framebuffer using OpenGL 3.2"`. |
| `NF/client/loading/NoVizFallback.java` | `NoVizFallback` | `windowHandoff(...)`, `glVersion()` | Fallback path creates the window with `GLFW.glfwCreateWindow` directly (so the hints above apply). `glVersion()` reads `GLFW_CONTEXT_VERSION_MAJOR/MINOR` from the window. |
| `B3D/platform/GLX.java` | `GLX` | `getOpenGLVersionString()`, `_initGlfw()`, `_init(int debugVerbosity, boolean synchronous)`, `_getCpuInfo()`, `_renderCrosshair(...)`, `make(...)` | No capability accessors here. `RenderSystem.initRenderer(int, boolean)` calls `GLX._init` and stores `apiDescription = GLX.getOpenGLVersionString()`. |

Vanilla only asks for a 3.2 core, forward-compatible context. Anything above that (multi-draw indirect, SSBO, compute, DSA, persistent mapping) must be feature-tested at runtime against the actual context. Which version the FML early window finally creates is not visible in these sources.

### 5.2 RenderSystem

| member | finding |
|---|---|
| `initRenderThread()`, `isOnRenderThread()`, `isOnRenderThreadOrInit()`, `assertOnRenderThread()`, `assertOnRenderThreadOrInit()` | `renderThread` is the thread that called `initRenderThread()`. Assertions throw `IllegalStateException("Rendersystem called from wrong thread")`. |
| `recordRenderCall(RenderCall)`, `replayQueue()`, `flipFrame(long window)` | `recordingQueue` is drained in `flipFrame` (pollEvents, `replayQueue()`, `Tesselator.getInstance().clear()`, `glfwSwapBuffers`). Many setters queue themselves when called off-thread. |
| Shader globals (private static) | `projectionMatrix`, `savedProjectionMatrix`, `vertexSorting`, `modelViewStack` (`Matrix4fStack(16)`), `modelViewMatrix`, `textureMatrix`, `int[] shaderTextures = new int[12]`, `float[] shaderColor`, `shaderGlintAlpha`, `shaderFogStart`, `shaderFogEnd`, `float[] shaderFogColor`, `shaderFogShape`, `Vector3f[] shaderLightDirections` (2), `shaderGameTime`, `shaderLineWidth`, `@Nullable ShaderInstance shader`. |
| Accessors | `setShader(Supplier<ShaderInstance>)` / `getShader()`; `setShaderTexture(int, ResourceLocation)`, `setShaderTexture(int, int)`, `getShaderTexture(int)`; `setProjectionMatrix(Matrix4f, VertexSorting)` / `getProjectionMatrix()`; `backupProjectionMatrix()` / `restoreProjectionMatrix()`; `getModelViewStack()`, `applyModelViewMatrix()`, `getModelViewMatrix()`; `setTextureMatrix` / `resetTextureMatrix` / `getTextureMatrix`; `setShaderColor(float,float,float,float)` / `getShaderColor()`; `setShaderFogStart/End/Color/Shape` + getters; `setShaderLights(Vector3f, Vector3f)`, `setupShaderLights(ShaderInstance)`; `setShaderGameTime(long, float)` / `getShaderGameTime()`; `setShaderGlintAlpha`; `lineWidth(float)` / `getShaderLineWidth()`; `getVertexSorting()`; `getSequentialBuffer(VertexFormat.Mode)`. |
| GL wrappers | `enable/disableDepthTest`, `depthFunc`, `depthMask`, `enable/disableBlend`, `blendFunc`, `blendFuncSeparate`, `blendEquation`, `enable/disableCull`, `polygonMode`, `enable/disablePolygonOffset`, `polygonOffset`, `enable/disableColorLogicOp`, `logicOp`, `activeTexture`, `texParameter`, `deleteTexture`, `bindTextureForSetup`, `bindTexture`, `viewport`, `colorMask`, `stencilFunc`, `stencilMask`, `stencilOp`, `clearDepth`, `clearColor`, `clearStencil`, `clear(int mask, boolean checkError)`, `enableScissor`, `disableScissor`, `drawElements`, `glBindBuffer`, `glBindVertexArray`, `glBufferData`, `glGenBuffers`, `glGenVertexArrays`, `glDelete*`, `glUniform*`, `defaultBlendFunc()`, `maxSupportedTextureSize()`. |
| NeoForge | `backupGlState(net.neoforged.neoforge.client.GlStateBackup)` / `restoreGlState(GlStateBackup)` (assert render thread). |

### 5.3 GlStateManager cached state (`B3D/platform/GlStateManager.java`)

Cached groups. A raw LWJGL call that changes any of these leaves the cache stale, and the next vanilla call with the "old" value is silently dropped:

| group (private static) | cached values | setters |
|---|---|---|
| `BLEND` (`BlendState`) | enabled, `srcRgb`, `dstRgb`, `srcAlpha`, `dstAlpha` | `_enableBlend`, `_disableBlend`, `_blendFunc`, `_blendFuncSeparate` |
| `DEPTH` (`DepthState`) | enabled, `mask`, `func` | `_enableDepthTest`, `_disableDepthTest`, `_depthMask`, `_depthFunc` |
| `CULL` (`CullState`) | enabled (`mode` field exists, no setter found) | `_enableCull`, `_disableCull` |
| `POLY_OFFSET` | `fill` enabled, `line` enabled, `factor`, `units` | `_enablePolygonOffset`, `_disablePolygonOffset`, `_polygonOffset` |
| `COLOR_LOGIC` | enabled, `op` | `_enableColorLogicOp`, `_disableColorLogicOp`, `_logicOp` |
| `STENCIL` (`StencilState`) | `func.func`, `func.ref`, `func.mask`, `mask`, `fail`, `zfail`, `zpass` | `_stencilFunc`, `_stencilMask`, `_stencilOp` |
| `SCISSOR` | enabled | `_enableScissorTest`, `_disableScissorTest` |
| `activeTexture` + `TEXTURES[12]` (`TextureState.binding`) | active unit and the GL_TEXTURE_2D binding of 12 units | `_activeTexture`, `_bindTexture`, `_deleteTexture(s)` |
| `COLOR_MASK` | r, g, b, a | `_colorMask` |
| `Viewport.INSTANCE` | x, y, width, height (stored, but `glViewport` is always issued) | `_viewport` |

Pass-through, not cached (verified bodies): `_glUseProgram`, `_glBindBuffer`, `_glBindVertexArray`, `_glBindFramebuffer`, `_blendEquation`, `_polygonMode`, `_clearColor`, `_clearDepth`, `_clearStencil`, `_scissorBox`, `glActiveTexture` (the non-underscore variant). `getBoundFramebuffer()` queries GL (`_getInteger(36006)`).

`_stencilFunc(func, ref, mask)` compares `func` against the cached `func`, `ref` AND `mask` (`p_84427_ != STENCIL.func.ref || p_84427_ != STENCIL.func.mask`), so its change detection is not a faithful cache.

Caches above GlStateManager that raw GL also bypasses:

- `ShaderInstance.lastProgramId` / `lastAppliedShader` (private static; reset by `ShaderInstance.clear()`), and the equivalent in `EffectInstance`.
- `BufferUploader.lastImmediateBuffer` (the VAO vanilla believes is bound). Call `BufferUploader.invalidate()` or `BufferUploader.reset()` after binding your own VAO; `VertexBuffer.bind()`/`unbind()` already do.
- `AbstractTexture.blur` / `mipmap`, `RenderTarget.filterMode`.

`GlStateBackup` covers blend, depth, cull, polygon offset, colour logic, stencil, scissor and colour mask. It does not cover texture bindings, active texture, program, VAO, framebuffer or viewport.

### 5.4 Render targets

| file | class | method/field | finding |
|---|---|---|---|
| `B3D/pipeline/RenderTarget.java` | `RenderTarget` (abstract) | fields | `public int width, height, viewWidth, viewHeight`; `public final boolean useDepth`; `public int frameBufferId`; `protected int colorTextureId`; `protected int depthBufferId`; `public int filterMode`. One colour attachment only. |
| same | same | `createBuffers(int width, int height, boolean clearError)` | Colour: `_texImage2D(3553, 0, 32856, w, h, 0, 6408, 5121, null)` (internal format 32856 = RGBA8, RGBA / UNSIGNED_BYTE), attached at 36064 (COLOR_ATTACHMENT0). Depth is a TEXTURE: `_texImage2D(3553, 0, 6402, w, h, 0, 6402, 5126, null)` (DEPTH_COMPONENT, FLOAT), nearest filter, compare mode 0, clamp to edge, attached at 36096 (DEPTH_ATTACHMENT). With stencil enabled: `GL30.GL_DEPTH32F_STENCIL8`, `GL_DEPTH_STENCIL`, `GL_FLOAT_32_UNSIGNED_INT_24_8_REV`, attached as `GL_DEPTH_STENCIL_ATTACHMENT` when `NeoForgeConfig.CLIENT.useCombinedDepthStencilAttachment` is true (default false), otherwise attached twice (`GL_DEPTH_ATTACHMENT` and `GL_STENCIL_ATTACHMENT`). |
| same | same | `bindWrite(boolean setViewport)`, `unbindWrite()`, `bindRead()`, `unbindRead()`, `clear(boolean)`, `resize(int,int,boolean)`, `destroyBuffers()`, `copyDepthFrom(RenderTarget)`, `blitToScreen(int,int)`, `blitToScreen(int,int,boolean disableBlend)`, `setClearColor(float,float,float,float)`, `setFilterMode(int)`, `checkStatus()`, `getColorTextureId()`, `getDepthTextureId()` | `copyDepthFrom` is `glBlitFramebuffer(..., 256, 9728)` (depth bit, nearest) and leaves framebuffer 0 bound. `clear` binds the target, clears, then `unbindWrite()` (framebuffer 0). `_blitToScreen` uses `gameRenderer.blitShader` with sampler `DiffuseSampler`. |
| same | same | `public void enableStencil()`, `public boolean isStencilEnabled()` (Neo) | `enableStencil` sets the flag and calls `this.resize(viewWidth, viewHeight, Minecraft.ON_OSX)`, which destroys and recreates attachments (texture ids change). Must run on the render thread. `PostChain.addTempTarget` propagates stencil from the screen target. |
| `B3D/pipeline/MainTarget.java` | `MainTarget extends RenderTarget` | constructor `MainTarget(int width, int height)` | `super(true)`; own allocation with fallback to 854x480; colour `32856`, depth `6402`/`5126`; no stencil at creation. Created in `Minecraft` constructor (l. 482), resized in `Minecraft.resizeDisplay()` via `rendertarget.resize(...)`. |
| `B3D/pipeline/TextureTarget.java` | `TextureTarget extends RenderTarget` | `TextureTarget(int width, int height, boolean useDepth, boolean clearError)` | Asserts render thread or init, then `resize`. |
| `NF/client/StencilManager.java` | `StencilManager` | `static int reserveBit()`, `static void releaseBit(int)` | Cooperative allocation of the 8 stencil bits between mods. |

There is no MRT support in `RenderTarget`. A G-buffer needs its own FBO code (derived). `getDepthTextureId()` exposes the main depth texture so it can be attached to or sampled by a custom FBO.

### 5.5 Shaders

| file | class | method/field | finding |
|---|---|---|---|
| `MC/renderer/ShaderInstance.java` | `ShaderInstance` | `public ShaderInstance(ResourceProvider resourceProvider, ResourceLocation shaderLocation, VertexFormat vertexFormat) throws IOException` | Loads `<namespace>:shaders/core/<path>.json` (keys `vertex`, `fragment`, `samplers`, `uniforms`), programs from `<ns>:shaders/core/<name>.vsh/.fsh` through `Program.compileShader` with a `GlslPreprocessor` (imports resolved by `ClientHooks.getShaderImportLocation`). Attribute locations are bound in format order from `vertexFormat.getElementAttributeNames()`. The `String` constructor is deprecated. |
| same | same | public uniform fields | `MODEL_VIEW_MATRIX` ("ModelViewMat"), `PROJECTION_MATRIX` ("ProjMat"), `TEXTURE_MATRIX` ("TextureMat"), `SCREEN_SIZE` ("ScreenSize"), `COLOR_MODULATOR` ("ColorModulator"), `LIGHT0_DIRECTION` ("Light0_Direction"), `LIGHT1_DIRECTION` ("Light1_Direction"), `GLINT_ALPHA` ("GlintAlpha"), `FOG_START` ("FogStart"), `FOG_END` ("FogEnd"), `FOG_COLOR` ("FogColor"), `FOG_SHAPE` ("FogShape"), `LINE_WIDTH` ("LineWidth"), `GAME_TIME` ("GameTime"), `CHUNK_OFFSET` ("ChunkOffset"). Each `@Nullable`. |
| same | same | `setDefaultUniforms(VertexFormat.Mode mode, Matrix4f modelView, Matrix4f projection, Window window)` | Copies `RenderSystem.getShaderTexture(i)` into samplers `"Sampler0"`..`"Sampler11"`, then all the uniforms above from RenderSystem globals, then `RenderSystem.setupShaderLights(this)`. |
| same | same | `apply()`, `clear()`, `setSampler(String, Object)`, `getUniform(String)`, `safeGetUniform(String)`, `getVertexFormat()`, `getName()`, `getId()`, `markDirty()`, `close()` | `apply()`: `glUseProgram` if changed, binds each sampler to unit j in declaration order (value may be a `RenderTarget`, `AbstractTexture` or `Integer`), restores the active unit, uploads all uniforms. `clear()`: `glUseProgram(0)`, unbinds its samplers. Only uniforms declared in the JSON exist. |
| `MC/renderer/GameRenderer.java` | `GameRenderer` | `void reloadShaders(ResourceProvider)` (package-private, l. 432); `createReloadListener()`; `preloadUiShader(ResourceProvider)`; `public ShaderInstance getShader(@Nullable String name)`; static getters `getRendertypeSolidShader()`, `getRendertypeCutoutMippedShader()`, `getRendertypeCutoutShader()`, `getRendertypeTranslucentShader()`, `getRendertypeTripwireShader()`, `getParticleShader()`, `getPositionShader()`, ... | The reload listener (name `"Shader Loader"`) preloads every resource under `shaders/` ending in `.json`, `.fsh`, `.vsh`, `.glsl`, then `reloadShaders` builds all core shaders on the render thread, calls `loadBlurEffect`, then `ModLoader.postEvent(new RegisterShadersEvent(resourceProvider, list))`. Old shaders are closed after the event. |
| `NF/client/event/RegisterShadersEvent.java` | `RegisterShadersEvent` (mod bus) | `getResourceProvider()`, `registerShader(ShaderInstance shaderInstance, Consumer<ShaderInstance> onLoaded)` | Fired on every resource reload. This is how a mod registers core shaders. |
| `MC/renderer/EffectInstance.java` | `EffectInstance` | `EffectInstance(ResourceProvider, String name)` | Post-process programs from `<ns>:shaders/program/<path>.json`. |
| `MC/renderer/PostChain.java` | `PostChain` | `PostChain(TextureManager, ResourceProvider, RenderTarget screenTarget, ResourceLocation) throws IOException, JsonSyntaxException`; `process(float)`, `resize(int,int)`, `getTempTarget(String)`, `addTempTarget(String,int,int)`, `addPass(String, RenderTarget, RenderTarget, boolean)`, `setUniform(String, float)`, `close()` | Named targets are `TextureTarget`s with depth; `"minecraft:main"` is the screen target. |
| `MC/renderer/PostPass.java` | `PostPass` | `process(float time)` | Sets samplers (`DiffuseSampler` + aux), uniforms `ProjMat`, `InSize`, `OutSize`, `Time`, `ScreenSize`, `AuxSize<i>`; `outTarget.clear`, `outTarget.bindWrite(false)`, `depthFunc(519)`, draws one quad, `depthFunc(515)`, `outTarget.unbindWrite()` (leaves framebuffer 0 bound). |

The vanilla post chain is single-attachment RGBA8 and JSON-driven. It cannot express HDR or MRT passes (derived). `GameRenderer.postEffect` (`currentEffect()`, `loadEffect(ResourceLocation)` public via AT, `shutdownEffect()`, `checkEntityPostEffect(Entity)`) is the spectator-entity effect slot and is replaced by vanilla at will.

### 5.6 RenderType, RenderStateShard, buffer sources

| file | class | method/field | finding |
|---|---|---|---|
| `MC/renderer/RenderType.java` | `RenderType` | `SOLID`, `CUTOUT_MIPPED`, `CUTOUT`, `TRANSLUCENT`, `TRIPWIRE` | All `DefaultVertexFormat.BLOCK`, `VertexFormat.Mode.QUADS`. Buffer sizes 4194304, 4194304, 786432, 786432, 1536. Solid/cutout-mipped: `LIGHTMAP` + shader + `BLOCK_SHEET_MIPPED`; cutout: `BLOCK_SHEET`; translucent: `+ TRANSLUCENT_TRANSPARENCY + TRANSLUCENT_TARGET`, `sortOnUpload = true`; tripwire: `+ TRANSLUCENT_TRANSPARENCY + WEATHER_TARGET`. |
| same | same | `setupRenderState()`, `clearRenderState()`, `draw(MeshData)`, `format()`, `mode()`, `bufferSize()`, `sortOnUpload()`, `affectsCrumbling()`, `outline()`, `isOutline()`, `canConsolidateConsecutiveGeometry()`, `static chunkBufferLayers()`, `create(...)` (public via AT) | `draw` = `setupRenderState(); BufferUploader.drawWithShader(meshData); clearRenderState();`. |
| `MC/renderer/RenderStateShard.java` | `RenderStateShard` | `MAIN_TARGET` | Setup and clear are both EMPTY lambdas. Any RenderType without an explicit output state draws into whatever framebuffer is bound. |
| same | same | `OUTLINE_TARGET`, `TRANSLUCENT_TARGET`, `PARTICLES_TARGET`, `WEATHER_TARGET`, `CLOUDS_TARGET`, `ITEM_ENTITY_TARGET` | Setup binds the LevelRenderer target (the last five only when `Minecraft.useShaderTransparency()`); clear ALWAYS re-binds `Minecraft.getInstance().getMainRenderTarget().bindWrite(false)`. |
| same | `LightmapStateShard`, `OverlayStateShard`, `ShaderStateShard`, `TextureStateShard` | constructors | Lightmap: `gameRenderer.lightTexture().turnOnLightLayer()` / `turnOffLightLayer()`. Shader: `RenderSystem.setShader(supplier)`. Texture: `textureManager.getTexture(loc).setFilter(blur, mipmap); RenderSystem.setShaderTexture(0, loc)`. All shard classes are public (AT `public net.minecraft.client.renderer.RenderStateShard *`). |
| `MC/renderer/MultiBufferSource.java` | `MultiBufferSource.BufferSource` | `getBuffer(RenderType)`, `endLastBatch()`, `endBatch()`, `endBatch(RenderType)` | Fixed buffers (`SequencedMap<RenderType, ByteBufferBuilder>`) persist until ended; every other type shares one buffer, and asking for a different shared type flushes the previous one immediately. `endBatch(type, builder)` (private) sorts quads if `sortOnUpload()` then `renderType.draw(meshData)`. Draws happen at flush time with the RenderSystem state of that moment (projection, model-view, fog, bound framebuffer). |
| `B3D/vertex/BufferUploader.java` | `BufferUploader` | `drawWithShader(MeshData)`, `draw(MeshData)`, `reset()`, `invalidate()` | Uses one immediate `VertexBuffer` per `VertexFormat` (`VertexFormat.getImmediateDrawVertexBuffer()`). `_drawWithShader` reads `RenderSystem.getModelViewMatrix()`, `getProjectionMatrix()`, `getShader()`. |
| `B3D/vertex/VertexFormat.java` | `VertexFormat` | `builder()`, `getVertexSize()`, `getElements()`, `getElementAttributeNames()`, `getOffset(VertexFormatElement)`, `contains(...)`, `setupBufferState()`, `clearBufferState()`; `Mode` enum (`LINES`, `LINE_STRIP`, `DEBUG_LINES`, `DEBUG_LINE_STRIP`, `TRIANGLES`, `TRIANGLE_STRIP`, `TRIANGLE_FAN`, `QUADS`); `IndexType` (`SHORT`, `INT`) | `QUADS` are drawn as indexed triangles through `RenderSystem.sharedSequentialQuad`. |
| `B3D/vertex/VertexFormatElement.java` | `VertexFormatElement` (record) | `POSITION` (id 0, FLOAT x3), `COLOR` (1, UBYTE x4), `UV0` (2, FLOAT x2), `UV1` (3, SHORT x2), `UV2` (4, SHORT x2), `NORMAL` (5, BYTE x3) | `Usage` is an `IExtensibleEnum` in NeoForge. |
| `B3D/vertex/DefaultVertexFormat.java` | `DefaultVertexFormat` | `BLIT_SCREEN`, `BLOCK`, `NEW_ENTITY`, `PARTICLE`, `POSITION`, `POSITION_COLOR`, `POSITION_COLOR_NORMAL`, `POSITION_COLOR_LIGHTMAP`, `POSITION_TEX`, `POSITION_TEX_COLOR`, `POSITION_COLOR_TEX_LIGHTMAP`, `POSITION_TEX_LIGHTMAP_COLOR`, `POSITION_TEX_COLOR_NORMAL` | `NEW_ENTITY` = Position, Color, UV0, UV1, UV2, Normal, padding(1). |

### 5.7 Textures and atlases

| file | class | method/field | finding |
|---|---|---|---|
| `MC/resources/model/ModelManager.java` | `ModelManager` | constructor (l. 77-80), `getAtlas(ResourceLocation)`, `updateMaxMipLevel(int)` | `private static final Map<ResourceLocation, ResourceLocation> VANILLA_ATLASES` is passed through `ClientHooks.gatherMaterialAtlases(...)` (posts `RegisterMaterialAtlasesEvent`), then `new AtlasSet(atlases, textureManager)`. Reload: `atlases.scheduleLoad(resourceManager, this.maxMipmapLevels, executor)`; upload on apply via `AtlasSet.StitchResult::upload`. `maxMipmapLevels` starts at `options.mipmapLevels().get()` (`OptionInstance.IntRange(0, 4)`, default 4, in `Options`). Changing it in `VideoSettingsScreen` (l. 131-132) calls `minecraft.updateMaxMipLevel(...)` and `minecraft.delayTextureReload()`, i.e. a resource reload that re-stitches the atlases. |
| `MC/resources/model/AtlasSet.java` | `AtlasSet` | constructor, `scheduleLoad(ResourceManager, int mipLevel, Executor)`, `getAtlas(ResourceLocation)`; `StitchResult.upload()`, `getSprite(ResourceLocation)`, `missing()`, `readyForUpload()` | For each `(atlasLocation -> atlasInfoLocation)`: `new TextureAtlas(atlasLocation)` registered in `TextureManager`; load = `SpriteLoader.create(atlas).loadAndStitch(resourceManager, atlasInfoLocation, mipLevel, executor)`. |
| `MC/renderer/texture/SpriteLoader.java` | `SpriteLoader` | `static create(TextureAtlas)`; `loadAndStitch(ResourceManager, ResourceLocation atlasInfo, int mipLevel, Executor)` (+ overload with metadata serializers); `stitch(List<SpriteContents>, int mipLevel, Executor)`; `static runSpriteSuppliers(...)`; record `Preparations(int width, int height, int mipLevel, TextureAtlasSprite missing, Map<ResourceLocation, TextureAtlasSprite> regions, CompletableFuture<Void> readyForUpload)` | Sprite list comes from `SpriteSourceList.load(resourceManager, atlasInfo)` (the `atlases/*.json` files). `Stitcher<SpriteContents>(maxSize, maxSize, mipLevel)`. NeoForge disables the vanilla "lower the mip level for small sprites" branch (`if (false) { // Forge: Do not lower the mipmap level`), so the atlas always has the requested mip count. Mips are generated off-thread with `contents().increaseMipLevel(mipLevel)`. Public and reusable. |
| `MC/renderer/texture/TextureAtlas.java` | `TextureAtlas extends AbstractTexture` | `LOCATION_BLOCKS` (= `InventoryMenu.BLOCK_ATLAS`), `upload(SpriteLoader.Preparations)`, `getSprite(ResourceLocation)`, `getTextures()` (Neo, unmodifiable map), `location()`, `maxSupportedTextureSize()`, `cycleAnimationFrames()`, `tick()`, `updateFilter(Preparations)`, `clearTextureData()`; package-private `getWidth()`, `getHeight()` | `upload`: `TextureUtil.prepareImage(getId(), mipLevel, width, height)` (RGBA, sets `GL_TEXTURE_MAX_LEVEL`, allocates each level), `uploadFirstFrame()` for each sprite, collects animation tickers, then `ClientHooks.onTextureAtlasStitched(this)` -> `TextureAtlasStitchedEvent` (mod bus). Animated sprites re-upload into the atlas every client tick (`TextureManager.tick()` from `Minecraft.tick`). |
| `MC/renderer/texture/TextureAtlasSprite.java` | `TextureAtlasSprite` | `getX()`, `getY()`, `getU0()`, `getU1()`, `getV0()`, `getV1()`, `getU(float)`, `getV(float)`, `contents()`, `atlasLocation()`, `uvShrinkRatio()`, `getPixelRGBA(int frame, int x, int y)` | Constructor is protected. |
| `MC/renderer/texture/SpriteContents.java` | `SpriteContents` | `SpriteContents(ResourceLocation name, FrameSize frameSize, NativeImage originalImage, ResourceMetadata metadata)`; `name()`, `width()`, `height()`, `getOriginalImage()` (Neo accessor), `public NativeImage[] byMipLevel`, `increaseMipLevel(int)`, `metadata()`, `getUniqueFrames()`, `createTicker()`, `uploadFirstFrame(int x, int y)`, `isTransparent(int frame, int x, int y)` | |
| `MC/renderer/texture/TextureManager.java` | `TextureManager` | `register(ResourceLocation, AbstractTexture)`, `register(String prefix, DynamicTexture)`, `getTexture(ResourceLocation)`, `getTexture(ResourceLocation, AbstractTexture default)`, `bindForSetup(ResourceLocation)`, `release(ResourceLocation)`, `preload(...)`, `tick()`, `dumpAllSheets(Path)` | |
| `MC/renderer/texture/AbstractTexture.java` | `AbstractTexture` | `getId()`, `bind()`, `setFilter(boolean blur, boolean mipmap)`, `setBlurMipmap(boolean, boolean)` / `restoreLastBlurMipmap()` (Neo), `releaseId()`, `load(ResourceManager)` | `setFilter` picks NEAREST/LINEAR(_MIPMAP_LINEAR / NEAREST_MIPMAP_LINEAR) and writes the tex parameters on the bound texture. |
| `NF/client/event/RegisterMaterialAtlasesEvent.java` | `RegisterMaterialAtlasesEvent` (mod bus) | `register(ResourceLocation atlasLocation, ResourceLocation atlasInfoLocation)` | Adds an atlas to the `ModelManager` `AtlasSet`; it is stitched and uploaded with the vanilla ones. Throws on duplicate. |
| `NF/client/event/RegisterSpriteSourceTypesEvent.java` | `RegisterSpriteSourceTypesEvent` (mod bus) | (class read; posted by `ClientHooks.registerSpriteSourceTypes()`) | Lets a mod add a custom `SpriteSourceType` usable in atlas JSON. |

How a mod could stitch parallel atlases (normal / specular) - derived from the above:

- The layout of the block atlas is available after stitching: `TextureAtlasStitchedEvent.getAtlas()` then `getTextures()` gives every sprite with `getX()`, `getY()`, `contents().width()/height()`, and the atlas mip level is `options.mipmapLevels()` (the `mipLevel` field itself is private; width/height getters are package-private, so derive size from sprite UVs: `getX() / getU0()`, or use an accessor/AT).
- A parallel atlas with IDENTICAL layout cannot be produced by registering a second atlas through `RegisterMaterialAtlasesEvent`, because the `Stitcher` packs by sprite size and a missing `_n`/`_s` texture changes the set. Build the companion texture yourself: allocate a texture of the same size and mip count, and for every sprite in `getTextures()` copy the companion image (or a default) to the same rectangle.
- Animated sprites tick inside `TextureAtlas.cycleAnimationFrames()`; a companion atlas needs its own per-tick upload for animated companions.
- The event fires for every atlas on every resource reload, on the render thread during reload apply.

---

## 6. Sky, fog, weather, clouds

| file | class | method/field | finding |
|---|---|---|---|
| `MC/renderer/FogRenderer.java` | `FogRenderer` | `public static void setupColor(Camera camera, float partialTick, ClientLevel level, int renderDistanceChunks, float darkenWorldAmount)` | Computes `fogRed/Green/Blue` (private static) from fluid in camera, biome fog, sky colour, sunrise, rain/thunder, effects; then `ClientHooks.getFogColor(...)` (fluid `modifyFogColor` + `ViewportEvent.ComputeFogColor`), then `RenderSystem.clearColor(fogRed, fogGreen, fogBlue, 0.0F)`. |
| same | same | `public static void setupFog(Camera camera, FogRenderer.FogMode fogMode, float farPlaneDistance, boolean shouldCreateFog, float partialTick)` | Chooses start/end/shape for lava, powder snow, blindness/darkness, water, "foggy" dimensions, `FOG_SKY` (0..far, cylinder) and terrain (`far - clamp(far/10, 4, 64)` .. far, cylinder). Writes `RenderSystem.setShaderFogStart/End/Shape`, then `ClientHooks.onFogRender(mode, fogType, camera, partialTick, renderDistance, start, end, shape)`. |
| same | same | `public static void setupNoFog()`; `public static void levelFogColor()`; `enum FogMode { FOG_SKY, FOG_TERRAIN }` | `setupNoFog` = `RenderSystem.setShaderFogStart(Float.MAX_VALUE)`. `levelFogColor` = `RenderSystem.setShaderFogColor(fogRed, fogGreen, fogBlue)`. |
| `NF/client/ClientHooks.java` | `ClientHooks` | `onFogRender(...)` (l. 447) | Calls the fluid's `modifyFogRender`, posts `ViewportEvent.RenderFog`; the event's values are applied ONLY IF THE EVENT IS CANCELLED (`if (NeoForge.EVENT_BUS.post(event).isCanceled()) { setShaderFogStart(...); setShaderFogEnd(...); setShaderFogShape(...); }`). |
| `NF/client/event/ViewportEvent.java` | `ViewportEvent` (abstract, main bus) | `getRenderer()`, `getCamera()`, `getPartialTick()` | Subclasses below. |
| same | `ViewportEvent.RenderFog implements ICancellableEvent` | `getMode()`, `getType()`, `getNearPlaneDistance()`, `getFarPlaneDistance()`, `getFogShape()`, `setNearPlaneDistance(float)`, `setFarPlaneDistance(float)`, `setFogShape(FogShape)`, `scaleNearPlaneDistance(float)`, `scaleFarPlaneDistance(float)` | Fog distances/shape. |
| same | `ViewportEvent.ComputeFogColor` | `getRed/Green/Blue()`, `setRed/Green/Blue(float)` | Fog colour. |
| same | `ViewportEvent.ComputeCameraAngles` | `getYaw/Pitch/Roll()`, `setYaw/Pitch/Roll(float)` | Posted in `Camera.setup(...)` (`MC/Camera.java` l. 53) every frame. |
| same | `ViewportEvent.ComputeFov` | `getFOV()`, `setFOV(double)`, `usedConfiguredFov()` | Posted from `ClientHooks.getFieldOfView(...)`, called at the end of `GameRenderer.getFov` (private). Fired several times per frame (level, cull frustum is derived from the same value, hand with `usedConfiguredFov = false`). |
| `NF/client/event/ComputeFovModifierEvent.java`, `CalculateDetachedCameraDistanceEvent.java` | | | FOV modifier (sprint, bow) and third-person camera distance. Main bus. |
| `MC/renderer/DimensionSpecialEffects.java` | `DimensionSpecialEffects` (abstract) | `DimensionSpecialEffects(float cloudLevel, boolean hasGround, SkyType skyType, boolean forceBrightLightmap, boolean constantAmbientLight)`; `getSunriseColor(float timeOfDay, float partialTicks)` (returns `@Nullable float[4]`), `getCloudHeight()`, `hasGround()`, `abstract Vec3 getBrightnessDependentFogColor(Vec3, float)`, `abstract boolean isFoggyAt(int x, int z)`, `skyType()`, `forceBrightLightmap()`, `constantAmbientLight()`, `static forType(DimensionType)`; `enum SkyType { NONE, NORMAL, END }`; `OverworldEffects`, `NetherEffects`, `EndEffects` | Accessed by `ClientLevel.effects()`. |
| `NF/client/extensions/IDimensionSpecialEffectsExtension.java` | `IDimensionSpecialEffectsExtension` | `default boolean renderClouds(ClientLevel level, int ticks, float partialTick, PoseStack poseStack, double camX, double camY, double camZ, Matrix4f modelViewMatrix, Matrix4f projectionMatrix)`; `default boolean renderSky(ClientLevel level, int ticks, float partialTick, Matrix4f modelViewMatrix, Camera camera, Matrix4f projectionMatrix, boolean isFoggy, Runnable setupFog)`; `default boolean renderSnowAndRain(ClientLevel level, int ticks, float partialTick, LightTexture lightTexture, double camX, double camY, double camZ)`; `default boolean tickRain(ClientLevel level, int ticks, Camera camera)`; `default void adjustLightmapColors(ClientLevel level, float partialTicks, float skyDarken, float blockLightRedFlicker, float skyLight, int pixelX, int pixelY, Vector3f colors)` | Returning true replaces the vanilla pass. These are checked FIRST in `LevelRenderer.renderSky`, `renderClouds`, `renderSnowAndRain`. Modded dimensions draw their sky here with plain forward rendering into the bound framebuffer. |
| `NF/client/event/RegisterDimensionSpecialEffectsEvent.java` | `RegisterDimensionSpecialEffectsEvent` (mod bus) | `register(ResourceLocation dimensionType, DimensionSpecialEffects effects)` | Posted from `DimensionSpecialEffectsManager.init()` in `ClientHooks.initClientHooks`. |
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | `public void renderSky(Matrix4f frustumMatrix, Matrix4f projectionMatrix, float partialTick, Camera camera, boolean isFoggy, Runnable skyFogSetup)` | Order: effects hook; `skyFogSetup.run()`; skipped when foggy, in powder snow/lava, or blind/dark. END -> `renderEndSky`. NORMAL: sky disc `skyBuffer` tinted with `level.getSkyColor(cameraPos, partialTick)` via `RenderSystem.setShaderColor`; sunrise fan from `effects.getSunriseColor(level.getTimeOfDay(pt), pt)` oriented by `level.getSunAngle(pt)`; sun quad (size 30, `textures/environment/sun.png`) and moon quad (size 20, `moon_phases.png`, `level.getMoonPhase()`) rotated by `Axis.YP(-90)` then `Axis.XP(level.getTimeOfDay(pt) * 360)`, alpha `1 - level.getRainLevel(pt)`; stars `starBuffer` with `level.getStarBrightness(pt) * (1 - rain)`; dark disc `darkBuffer` when the eye is below `level.getLevelData().getHorizonHeight(level)`. Everything with `depthMask(false)`. |
| same | same | `public void renderClouds(PoseStack poseStack, Matrix4f frustumMatrix, Matrix4f projectionMatrix, float partialTick, double camX, double camY, double camZ)` | Effects hook; `effects.getCloudHeight()` (NaN = none); rebuilds `cloudBuffer` (`VertexBuffer.Usage.STATIC`) when the cloud cell, colour (`level.getCloudColor(pt)`) or `CloudStatus` changes; draws with `RenderType.cloudsDepthOnly()` (FANCY only) then `RenderType.clouds()`. `CLOUDS_LOCATION` is `protected static final`. |
| same | same | `private void renderSnowAndRain(LightTexture lightTexture, float partialTick, double camX, double camY, double camZ)`; `public void tickRain(Camera)`; `private void renderWorldBorder(Camera)` | Rain: effects hook; `level.getRainLevel(pt) > 0`; radius 5 (10 in fancy); per column `biome.hasPrecipitation()` and `level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z)`; `GameRenderer::getParticleShader`; `RenderSystem.depthMask(Minecraft.useShaderTransparency())`. |
| `MC/multiplayer/ClientLevel.java` | `ClientLevel` | `public float getSkyDarken(float partialTick)`; `public Vec3 getSkyColor(Vec3 pos, float partialTick)`; `public Vec3 getCloudColor(float partialTick)`; `public float getStarBrightness(float partialTick)`; `public int getSkyFlashTime()` / `setSkyFlashTime(int)`; `public float getShade(Direction, boolean shade)`; `getShade(float nx, float ny, float nz, boolean shade)` (Neo); `effects()` | `getSkyDarken` = `(1 - clamp(1 - (cos(timeOfDay * 2pi) * 2 + 0.2), 0, 1)) * (1 - rain*5/16) * (1 - thunder*5/16) * 0.8 + 0.2`. Directional shade constants: down 0.5, up 1.0, north/south 0.8, west/east 0.6 (0.9 for up/down with `constantAmbientLight`). |
| `net/minecraft/world/level/Level.java` | `Level` | `public float getSunAngle(float partialTick)` (l. 517), `getRainLevel(float)` (l. 998), `getThunderLevel(float)` (l. 988), `isRaining()`, `isThundering()`, `getSkyDarken()` (int) | `getSunAngle` derives from `getTimeOfDay(partialTick)`. |
| `net/minecraft/world/level/LevelTimeAccess.java` | `LevelTimeAccess` | `default float getTimeOfDay(float partialTick)`, `default int getMoonPhase()`, `default float getMoonBrightness()` | NeoForge also adds `ClientLevel.setDayTimeFraction/getDayTimeFraction/getDayTimePerTick/setDayTimePerTick`. |

Sun direction for shadow cascades (derived from `renderSky`): the sun quad sits at +Y 100 in a frame built by `rotateY(-90deg)` then `rotateX(timeOfDay * 360deg)`. There is no `getSunDirection` API; compute it from `level.getTimeOfDay(partialTick)` with the same two rotations.

---

## 7. Entities, block entities, hand, GUI

### 7.1 Entities

| file | class | method | finding |
|---|---|---|---|
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | entity loop (l. 1002-1037) | For each `level.entitiesForRendering()`: render if `entityRenderDispatcher.shouldRender(entity, frustum, camX, camY, camZ) || entity.hasIndirectPassenger(minecraft.player)`, AND `(level.isOutsideBuildHeight(blockpos.getY()) || this.isSectionCompiled(blockpos))`, AND the camera-entity / local-player rules. Glowing entities use `renderBuffers.outlineBufferSource()` with `setColor(team colour)`. Then `renderEntity(entity, camX, camY, camZ, partialTick, poseStack, bufferSource)` (private) -> `entityRenderDispatcher.render(entity, x - camX, y - camY, z - camZ, yaw, partialTick, poseStack, bufferSource, entityRenderDispatcher.getPackedLightCoords(entity, partialTick))`. |
| same | same | `public boolean isSectionCompiled(BlockPos pos)` | `viewArea.getRenderSectionAt(pos)` non-null and `compiled.get() != CompiledSection.UNCOMPILED`. Entities in sections vanilla has not compiled are NOT drawn. |
| `MC/renderer/entity/EntityRenderDispatcher.java` | `EntityRenderDispatcher` | `public <E extends Entity> boolean shouldRender(E entity, Frustum frustum, double camX, double camY, double camZ)`; `public <E extends Entity> void render(E entity, double x, double y, double z, float rotationYaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int packedLight)`; `prepare(Level, Camera, Entity)`; `getRenderer(T)`; `getPackedLightCoords(E, float)`; `setRenderShadow(boolean)`; `setRenderHitBoxes(boolean)`; `cameraOrientation()`; `overrideCameraOrientation(Quaternionf)`; `distanceToSqr(...)`; `getItemInHandRenderer()`; `public Camera camera` | Culling is delegated to `EntityRenderer.shouldRender`. Flames (`renderFlame`, private), shadows and hitboxes are drawn inside `render`. |
| same | same | `private static void renderShadow(PoseStack, MultiBufferSource, Entity, float weight, float partialTicks, LevelReader level, float size)` / `renderBlockShadow(...)` | Blob shadow: quads on the blocks under the entity into `SHADOW_RENDER_TYPE = RenderType.entityShadow("textures/misc/shadow.png")`. Enabled by `options.entityShadows()` and `shouldRenderShadow`, strength `(1 - distSqr/256) * entityRenderer.shadowStrength`. A shadow-mapped renderer should turn these off with `setRenderShadow(false)` (the flag is public API; `InventoryScreen` l. 190-193 sets it to false and then back to TRUE around GUI entity rendering, so the engine must re-apply its value each frame). |
| `MC/renderer/OutlineBufferSource.java` | `OutlineBufferSource implements MultiBufferSource` | `getBuffer(RenderType)`, `setColor(int r, int g, int b, int a)`, `endOutlineBatch()` | Duplicates geometry of types with `outline()` into an outline RenderType (output `OUTLINE_TARGET` = `LevelRenderer.entityTarget()`), composited by `LevelRenderer.doEntityOutline()` (blend + `entityTarget.blitToScreen(w, h, false)`) from `GameRenderer.render` after the level. |
| `NF/client/event/RenderLivingEvent.java`, `RenderPlayerEvent.java`, `RenderNameTagEvent.java` | | `Pre` (cancellable) / `Post` | Main bus hooks other mods use around entity rendering. |

### 7.2 Block entities

| file | class | method | finding |
|---|---|---|---|
| `MC/renderer/LevelRenderer.java` | `LevelRenderer` | block entity loop (l. 1048-1093) | Source 1: for each section in `visibleSections`, `section.getCompiled().getRenderableBlockEntities()`. Source 2: `this.globalBlockEntities` (synchronized). Each is filtered by `ClientHooks.isBlockEntityRendererVisible(blockEntityRenderDispatcher, be, frustum)`, translated to camera-relative, optionally wrapped for the breaking overlay, and drawn with `blockEntityRenderDispatcher.render(be, partialTick, poseStack, bufferSource)`. |
| `NF/client/ClientHooks.java` | `ClientHooks` | `isBlockEntityRendererVisible(BlockEntityRenderDispatcher dispatcher, BlockEntity blockEntity, Frustum frustum)` (`@ApiStatus.Internal`) | `renderer != null && frustum.isVisible(renderer.getRenderBoundingBox(blockEntity))`. |
| `NF/client/extensions/IBlockEntityRendererExtension.java` | `IBlockEntityRendererExtension<T>` | `default AABB getRenderBoundingBox(T blockEntity)` | Default `new AABB(blockEntity.getBlockPos())`. |
| `MC/renderer/blockentity/BlockEntityRenderDispatcher.java` | `BlockEntityRenderDispatcher` | `getRenderer(E)`, `prepare(Level, Camera, HitResult)`, `public <E extends BlockEntity> void render(E blockEntity, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource)`, `renderItem(...)`, `setLevel(Level)` | `render` checks `blockEntity.hasLevel()`, `getType().isValid(getBlockState())` and `renderer.shouldRender(blockEntity, camera.getPosition())`. |

Both block entity lists are produced only by vanilla section compilation (`SectionCompiler.handleBlockEntity` -> `CompiledSection.renderableBlockEntities`, and `RenderSection.updateGlobalBlockEntities` -> `LevelRenderer.updateGlobalBlockEntities`). If vanilla never compiles a section, its block entities never render.

### 7.3 Hand

| file | class | method | finding |
|---|---|---|---|
| `MC/renderer/GameRenderer.java` | `GameRenderer` | `private void renderItemInHand(Camera camera, float partialTick, Matrix4f frustumMatrix)` (l. 930) | Runs after `AFTER_LEVEL`, after `RenderSystem.clear(256, ...)` (depth cleared, so the hand never depth-tests against the world). Sets its own projection `resetProjectionMatrix(getProjectionMatrix(getFov(camera, partialTick, false)))`; `lightTexture.turnOnLightLayer()`; `itemInHandRenderer.renderHandsWithItems(partialTick, poseStack, renderBuffers.bufferSource(), player, packedLight)`; `turnOffLightLayer()`; then `ScreenEffectRenderer.renderScreenEffect(minecraft, poseStack)` (in-block, water, fire overlays). Skipped in panoramic mode; `setRenderHand(boolean)` is public. |
| `MC/renderer/ItemInHandRenderer.java` | `ItemInHandRenderer` | `public void renderHandsWithItems(float partialTicks, PoseStack poseStack, MultiBufferSource.BufferSource buffer, LocalPlayer player, int combinedLight)` | Fires `RenderHandEvent` per hand (`ClientHooks.renderSpecificFirstPersonHand`), `RenderArmEvent` for the arm; ends with `buffer.endBatch()` (l. 348). |

Timing relative to post effects: level -> `AFTER_LEVEL` -> hand -> (back in `GameRenderer.render`) `doEntityOutline()` -> `postEffect.process` -> GUI. The hand is drawn before the vanilla post effect and into the main target.

### 7.4 GUI order after the level (`GameRenderer.render`, l. 1037-1147)

1. `RenderSystem.clear(256, ON_OSX)`; ortho projection with `ClientHooks.getGuiFarPlane()`; `Lighting.setupFor3DItems()`; `new GuiGraphics(minecraft, renderBuffers.bufferSource())`.
2. Profiler `gui`: nausea overlay (`renderConfusionOverlay`), `renderItemActivationAnimation`, `minecraft.gui.render(guiGraphics, deltaTracker)` (HUD; `RenderGuiEvent.Pre/Post` and `RenderGuiLayerEvent.Pre/Post` are posted from `NF/client/gui/GuiLayerManager.java`), `RenderSystem.clear(256, ...)`.
3. `minecraft.getOverlay().render(...)` if an overlay exists, else `ClientHooks.drawScreen(minecraft.screen, guiGraphics, mouseX, mouseY, partialTick)`.
4. `gui.renderSavingIndicator`, profiler `toasts`: `getToasts().render(guiGraphics)`, `guiGraphics.flush()`.

Then `Minecraft.runTick` posts `RenderFrameEvent.Post`, optionally draws the FPS pie, and blits the main target to the window.

---

## 8. NeoForge client APIs

### 8.1 Event classes under `NF/client/event`

Bus: "mod" = implements `IModBusEvent` (verified in the class declaration); "main" = `NeoForge.EVENT_BUS`.

| class | bus | purpose |
|---|---|---|
| `AddAttributeTooltipsEvent` | main | Add lines after attribute tooltips. |
| `AddSectionGeometryEvent` | main | Add static geometry to a chunk section mesh (fired on the client thread per rebuild; renderers run on the meshing thread). |
| `CalculateDetachedCameraDistanceEvent` | main | Third-person camera distance. |
| `CalculatePlayerTurnEvent` | main | Mouse sensitivity / cinematic camera values. |
| `ClientChatEvent` | main | Outgoing chat (cancellable). |
| `ClientChatReceivedEvent` (+ `Player`, `System`) | main | Incoming chat (cancellable). |
| `ClientPauseChangeEvent` (`Pre` cancellable, `Post`) | main | Pause state change. |
| `ClientPlayerChangeGameTypeEvent` | main | Game mode change for the local player. |
| `ClientPlayerNetworkEvent` (`LoggingIn`, `LoggingOut`, `Clone`) | main | Connection lifecycle of the local player. |
| `ClientTickEvent` (`Pre`, `Post`) | main | Start/end of `Minecraft.tick()` (`ClientHooks.fireClientTickPre/Post`, Minecraft l. 1787 / 1915). |
| `ComputeFovModifierEvent` | main | FOV modifier. |
| `ContainerScreenEvent` (`Render.Foreground`, `Render.Background`) | main | Container screen draw hooks. |
| `CustomizeGuiOverlayEvent` (`BossEventProgress`, `DebugText`, `Chat`) | main | HUD overlay tweaks. |
| `EntityRenderersEvent` (`RegisterLayerDefinitions`, `RegisterRenderers`, `AddLayers`, `CreateSkullModels`) | mod | Register entity/block-entity renderers, layers, models. |
| `GatherEffectScreenTooltipsEvent` | main | Effect tooltips. |
| `GatherSkippedAttributeTooltipsEvent` | main | Hide attribute tooltip lines. |
| `InputEvent` (`MouseButton.Pre/Post`, `MouseScrollingEvent`, `Key`, `InteractionKeyMappingTriggered`) | main | Raw input. |
| `ModelEvent` (`ModifyBakingResult`, `BakingCompleted`, `RegisterAdditional`, `RegisterGeometryLoaders`) | mod | Model baking hooks; `ModifyBakingResult` lets a mod wrap/replace baked models. |
| `MovementInputUpdateEvent` | main | Player input update. |
| `RecipesUpdatedEvent` | main | Recipes synced. |
| `RegisterClientCommandsEvent` | main | Client commands. |
| `RegisterClientReloadListenersEvent` | mod | `registerReloadListener(PreparableReloadListener)` on the client resource manager. Posted once in `ClientHooks.initClientHooks` (after all vanilla listeners were registered). |
| `RegisterClientTooltipComponentFactoriesEvent` | mod | Tooltip components. |
| `RegisterColorHandlersEvent` (`Block`, `Item`, `ColorResolvers`) | mod | Block/item tint handlers and custom `ColorResolver`s. |
| `RegisterDimensionSpecialEffectsEvent` | mod | Custom `DimensionSpecialEffects`. |
| `RegisterDimensionTransitionScreenEvent` | mod | Dimension transition screens. |
| `RegisterEntitySpectatorShadersEvent` | mod | Post effect used when spectating an entity type. |
| `RegisterGuiLayersEvent` | mod | HUD layers. |
| `RegisterItemDecorationsEvent` | mod | Item decorators. |
| `RegisterJsonAnimationTypesEvent` | mod | JSON entity animation targets/interpolations. |
| `RegisterKeyMappingsEvent` | mod | `register(KeyMapping)`. |
| `RegisterMaterialAtlasesEvent` | mod | Extra texture atlases in the `ModelManager` atlas set. |
| `RegisterMenuScreensEvent` | mod | Menu screen factories. |
| `RegisterNamedRenderTypesEvent` | mod | Named render type groups for model JSON (`register(ResourceLocation key, RenderType blockRenderType, RenderType entityRenderType[, RenderType fabulousEntityRenderType])`; the block type must be a chunk layer with BLOCK format). |
| `RegisterParticleProvidersEvent` | mod | Particle providers. |
| `RegisterPresetEditorsEvent` | mod | World preset editors. |
| `RegisterRecipeBookCategoriesEvent` | mod | Recipe book categories. |
| `RegisterRenderBuffersEvent` | mod | `registerRenderBuffer(RenderType)` / `registerRenderBuffer(RenderType, ByteBufferBuilder)`: dedicated fixed buffer in the main `BufferSource`. Posted in the `RenderBuffers` constructor. |
| `RegisterShadersEvent` | mod | Register core `ShaderInstance`s on each resource reload. |
| `RegisterSpriteSourceTypesEvent` | mod | Custom atlas sprite source types. |
| `RenderArmEvent` | main | Before the first-person arm (cancellable). |
| `RenderBlockScreenEffectEvent` | main | In-block / fire / water screen overlay (cancellable). |
| `RenderFrameEvent` (`Pre`, `Post`) | main | Around `GameRenderer.render` in `Minecraft.runTick`; `getPartialTick()` returns `DeltaTracker`. Not fired when `noRender`. |
| `RenderGuiEvent` (`Pre` cancellable, `Post`) | main | Around the HUD. |
| `RenderGuiLayerEvent` (`Pre` cancellable, `Post`) | main | Around each HUD layer. |
| `RenderHandEvent` | main | Before each first-person hand (cancellable). |
| `RenderHighlightEvent` (`Block` cancellable, `Entity`) | main | Block/entity selection outline. |
| `RenderItemInFrameEvent` | main | Item in item frame (cancellable). |
| `RenderLevelStageEvent` (+ `RegisterStageEvent` on the mod bus, `Stage`) | main | World render stages (section 1.3). |
| `RenderLivingEvent` (`Pre` cancellable, `Post`) | main | Living entity render. |
| `RenderNameTagEvent` | main | Name tag render. |
| `RenderPlayerEvent` (`Pre` cancellable, `Post`) | main | Player render. |
| `RenderTooltipEvent` (`GatherComponents`, `Pre`, `Color`) | main | Tooltips. |
| `ScreenEvent` (`Init`, `Render`, `BackgroundRendered`, `RenderInventoryMobEffects`, mouse/key/char sub-events, `Opening`, `Closing`) | main | Screen lifecycle and input. |
| `ScreenshotEvent` | main | Screenshot taken (cancellable). |
| `SelectMusicEvent` | main | Music selection (cancellable). |
| `TextureAtlasStitchedEvent` | mod | After an atlas is stitched and uploaded; `getAtlas()`. |
| `ToastAddEvent` | main | Toast queued (cancellable). |
| `ViewportEvent` (`RenderFog` cancellable, `ComputeFogColor`, `ComputeCameraAngles`, `ComputeFov`) | main | Fog, camera angles, FOV. |
| `sound/PlaySoundEvent`, `sound/PlaySoundSourceEvent`, `sound/PlayStreamingSourceEvent`, `sound/SoundEvent` | main | Sound engine. |
| `sound/SoundEngineLoadEvent` | mod | Sound engine (re)loaded. |

Related events outside that package (read): `NF/event/AddPackFindersEvent.java` (mod bus; `getPackType()`, `addRepositorySource(RepositorySource)`, `addPackFinders(ResourceLocation packLocation, PackType packType, Component packNameDisplay, PackSource packSource, boolean alwaysActive, Pack.Position packPosition)`, `isTrusted()`), `NF/event/level/ChunkEvent.java` (`Load` with `isNewChunk()`, `Unload`; main bus; posted on the client from `ClientChunkCache`), `NF/event/level/LevelEvent.java` (`Load` posted from the `ClientLevel` constructor, `Unload` from `Minecraft`).

### 8.2 Registration timing (`Minecraft` constructor)

Order verified in `MC/Minecraft.java` l. 481-606: `RenderSystem.initRenderer` -> `new MainTarget` -> resource manager -> `ClientModLoader.begin(...)` -> `TextureManager` -> `ModelManager` (posts `RegisterMaterialAtlasesEvent`) -> `RenderBuffers` (posts `RegisterRenderBuffersEvent`) -> `BlockRenderDispatcher` -> `EntityRenderDispatcher` -> `ParticleEngine` -> `GameRenderer` (+ its reload listener) -> `LevelRenderer` -> `RenderLevelStageEvent.RegisterStageEvent` -> `Gui` -> `ClientHooks.initClientHooks(this, resourceManager)` (client extensions, `RegisterClientReloadListenersEvent`, entity renderer events, `RegisterKeyMappingsEvent`, dimension effects, named render types, colour resolvers, ...) -> `resizeDisplay()` -> `gameRenderer.preloadUiShader(...)`.

Reload listeners registered through `RegisterClientReloadListenersEvent` run after the vanilla listeners that were registered earlier (texture manager, model manager, `GameRenderer` shader loader, `LevelRenderer`).

### 8.3 Config, extensions, AT, mixins

| file | class | member | finding |
|---|---|---|---|
| `NF/common/ModConfigSpec.java` | `ModConfigSpec implements IConfigSpec` | nested `Builder`, `ConfigValue<T> implements Supplier<T>`, `BooleanValue`, `IntValue`, `LongValue`, `DoubleValue`, `EnumValue<T>`, `Range`, `ValueSpec`, `ListValueSpec` | Config spec builder. |
| `NF/common/NeoForgeMod.java` | `NeoForgeMod` | l. 568-570 | Usage evidence: `container.registerConfig(ModConfig.Type.CLIENT, NeoForgeConfig.clientSpec)`. |
| `NF/common/NeoForgeConfig.java` | `NeoForgeConfig.Client` | `experimentalForgeLightPipelineEnabled`, `useCombinedDepthStencilAttachment` | Client options that change rendering behaviour (3.2, 5.4). |
| `NF/client/gui/IConfigScreenFactory.java` | `IConfigScreenFactory extends IExtensionPoint` | `Screen createScreen(ModContainer container, Screen modListScreen)` | Usage evidence in `NF/client/ClientNeoForgeMod.java` l. 57: `container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new)`; that class is declared `@Mod(value = "neoforge", dist = Dist.CLIENT)` with constructor `(IEventBus modEventBus, ModContainer container)`. `NF/client/gui/ConfigurationScreen.java` is the built-in generic config screen. |
| `NF/client/extensions/common/RegisterClientExtensionsEvent.java` | `RegisterClientExtensionsEvent` (mod bus, final) | `registerBlock(IClientBlockExtensions, Block...)`, `registerItem(IClientItemExtensions, Item...)`, `registerMobEffect(IClientMobEffectExtensions, MobEffect...)`, `registerFluidType(IClientFluidTypeExtensions, FluidType...)` (+ `Holder` varargs overloads) | Posted from `ClientExtensionsManager.init()`. |
| `NF/client/extensions/` | | files | `IAbstractWidgetExtension`, `IBakedModelExtension`, `IBlockEntityRendererExtension`, `IDimensionSpecialEffectsExtension`, `IFontExtension`, `IGuiGraphicsExtension`, `IKeyMappingExtension`, `IMenuProviderExtension`, `IMinecraftExtension`, `IModelBakerExtension`, `IPoseStackExtension`, `IVertexConsumerExtension`, `ModelStateExtension`; `common/IClientBlockExtensions`, `IClientFluidTypeExtensions`, `IClientItemExtensions`, `IClientMobEffectExtensions`. |
| `META-INF/accesstransformer.cfg` | | 545 lines | NeoForge's own AT lives at `META-INF/accesstransformer.cfg`. Line syntax as evidenced: `public net.minecraft.client.renderer.LevelRenderer shouldShowEntityOutlines()Z # shouldShowEntityOutlines`, `public net.minecraft.client.renderer.GameRenderer loadEffect(Lnet/minecraft/resources/ResourceLocation;)V # loadEffect`, `public-f net.minecraft.client.Options keyMappings # keyMappings`, `protected-f net.minecraft.client.renderer.RenderStateShard$TextureStateShard blur # blur`, `default net.minecraft.client.KeyMapping isDown # isDown`, class-level `public net.minecraft.client.renderer.RenderStateShard$OutputStateShard`, wildcard `public net.minecraft.client.renderer.RenderType *`. Modifiers seen: `public`, `protected`, `default`, with `-f` to remove final. Methods use JVM descriptors, fields are bare names. |
| `META-INF/neoforge.mods.toml` | | whole file | `modLoader="javafml"`, `loaderVersion="[3,]"`, `license=...`, `[[mods]]` block with `modId`, `version`, `displayName`, `authors`, `description`; mixins declared as a top-level array table: `[[mixins]]` / `config = "neoforge.mixins.json"`. There is no `[[accessTransformers]]` entry in NeoForge's own file. |
| `neoforge.mixins.json` (jar root) | | whole file | `{"required": true, "package": "net.neoforged.neoforge.mixins", "mixins": ["BlockEntityTypeAccessor", "MappedRegistryAccessor"], "client": [], "injectors": {"defaultRequire": 1}, "minVersion": "0.8"}`. |
| `META-INF/injected-interfaces.json` | | | Maps vanilla classes to NeoForge extension interfaces (e.g. `com/mojang/blaze3d/vertex/PoseStack` -> `IPoseStackExtension`, `VertexConsumer` -> `IVertexConsumerExtension`). |

---

## 9. Threading

| thread | what runs there | evidence |
|---|---|---|
| "Render thread" (= client main thread = game thread) | Everything GL, `Minecraft.runTick`, client ticks (`Minecraft.tick()` is called from inside `runTick`), packet handlers (after `PacketUtils.ensureRunningOnSameThread`), light queue polling and `runLightUpdates`, section upload, sync section builds, `AddSectionGeometryEvent`, all NeoForge render events. | `Main.main` names the thread and calls `RenderSystem.initRenderThread()`; `Minecraft.run()` sets `gameThread = Thread.currentThread()`; `BlockableEventLoop.isSameThread()` compares with `getRunningThread()` (= `gameThread`). There is no separate tick thread on the client. |
| `Worker-Main-N` (`Util.backgroundExecutor()`, ForkJoinPool) | Section meshing (`RebuildTask.doTask` -> `SectionCompiler.compile`), translucent resort (`ResortTransparencyTask`), full occlusion graph rebuild (`SectionOcclusionGraph.scheduleFullUpdate`), atlas stitching and mip generation, model baking during reload. Shared with the rest of the game. | `SectionRenderDispatcher` constructor argument; `Util.makeExecutor("Main")`. |
| `ProcessorMailbox` "Section Renderer" | Queue bookkeeping of the section dispatcher (`runTask`, `schedule`), executed on the same executor. | `SectionRenderDispatcher` constructor. |
| Netty threads | Packet decode only; handlers re-dispatch to the game thread. | `PacketUtils.ensureRunningOnSameThread` at the top of each `ClientPacketListener.handle*`. |
| Integrated server thread | Server light engine and world; the client `LevelLightEngine` is a separate instance owned by `ClientChunkCache`. | `ClientChunkCache` l. 43. |

Assertions and guards:

- `RenderSystem.assertOnRenderThread()` / `assertOnRenderThreadOrInit()`: used by nearly every `GlStateManager` method, `VertexBuffer` constructor/upload, `ShaderInstance.apply/clear/getUniform`, `RenderTarget` operations, `LevelRenderer.renderSectionLayer`, `GameRenderer.reloadShaders`.
- `Minecraft.getInstance().isSameThread()` checks with explicit exceptions in `ViewArea.createSections` and `LevelRenderer.applyFrustum`.
- `AddSectionGeometryEvent.getLevel()`: `Preconditions.checkState(Minecraft.getInstance().isSameThread())`.
- `ModelDataManager`: owner-thread checks (`requestRefresh`, `snapshotSectionRegion` throw).
- `RenderSystem.recordRenderCall(RenderCall)`: off-thread callers queue work that is replayed in `flipFrame`.
- Cross-thread data written by workers and read by the render thread: `RenderSection.compiled` (`AtomicReference`), `LevelRenderer.globalBlockEntities` (synchronized), `SectionOcclusionGraph.currentGraph` / `nextGraphEvents` (`AtomicReference`), `SectionRenderDispatcher.toUpload` (concurrent queue).
- Worker threads read live light data. The light engine is mutated only on the render thread at the top of `renderLevel`, while workers may be meshing; vanilla accepts the race and re-dirties sections through `onLightUpdate`.

---

## 10. Injection points for a renderer that replaces terrain drawing

All of this section is derived from the verified facts above.

### 10.1 What later vanilla passes assume

| assumption | source |
|---|---|
| The main render target is bound as draw framebuffer when entities, block entities, particles and the hand draw. `RenderStateShard.MAIN_TARGET` binds nothing; non-main output shards and every `PostChain` pass re-bind `Minecraft.getInstance().getMainRenderTarget()` (or framebuffer 0) when they finish. | 5.6, 5.5 |
| The main target's DEPTH contains the opaque terrain. Entities, block entities, particles, clouds, weather and translucent terrain depth-test against it; Fabulous copies it with `copyDepthFrom(main)` into `itemEntity`, `translucent` and `particles` targets (blit, so formats must match the vanilla depth format). | 1.2, 5.4 |
| The main target's COLOUR already holds sky, and is cleared to the fog colour by `renderLevel` itself (section `clear`). | 1.2 |
| Fog start/end/shape/colour live in RenderSystem globals set at sections `clear` and `fog`; every later shader copies them in `setDefaultUniforms`. | 5.5, 6 |
| Lightmap = shader texture slot 2, rebuilt by `LightTexture.updateLightTexture` before `renderLevel`; overlay = slot 1; block atlas = slot 0 via `TextureStateShard`. | 4, 5.6 |
| `Lighting.setupLevel()` / `setupNetherLevel()` has set `RenderSystem.shaderLightDirections` after the cutout layer. | 1.2 |
| `RenderSystem.getProjectionMatrix()` is the level projection and `RenderSystem.getModelViewMatrix()` is the camera rotation from step 15 on; buffered geometry is drawn with whatever these are at flush time. | 1.2, 5.6 |
| GlStateManager's cache matches real GL state; `BufferUploader.lastImmediateBuffer` matches the bound VAO; no program is left in use that `ShaderInstance.lastProgramId` does not know about. | 5.3 |
| Sections that hold entities are "compiled" in the vanilla sense, and `CompiledSection.renderableBlockEntities` / `LevelRenderer.globalBlockEntities` are populated by vanilla meshing. `SectionOcclusionGraph` needs each section's `VisibilitySet`. | 7.1, 7.2, 2.1 |
| Stage events `AFTER_SOLID_BLOCKS`, `AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS`, `AFTER_CUTOUT_BLOCKS`, `AFTER_TRANSLUCENT_BLOCKS`, `AFTER_TRIPWIRE_BLOCKS` are fired from inside `renderSectionLayer`, with that layer's render state still set up. | 1.3, 2.4 |

### 10.2 (a) Skipping vanilla section drawing

Options, narrowest first:

1. Keep vanilla section compilation running, and take over only the draw. Mixin `@Inject` at HEAD of `LevelRenderer.renderSectionLayer(RenderType, double, double, double, Matrix4f, Matrix4f)` (private; 5 call sites, all in `renderLevel`), cancellable. When cancelling you must reproduce what other mods rely on: `renderType.setupRenderState()`, then `ClientHooks.dispatchRenderStage(renderType, levelRenderer, frustumMatrix, projectionMatrix, levelRenderer.getTicks(), gameRenderer.getMainCamera(), levelRenderer.getFrustum())`, then `renderType.clearRenderState()`. Cost: vanilla still meshes and uploads every visible section (CPU and VRAM for buffers nobody draws), but block entities, entity gating, occlusion data and `AddSectionGeometryEvent` keep working untouched.
2. Take the mesh at the source. Hook the return of `SectionCompiler.compile(SectionPos, RenderChunkRegion, VertexSorting, SectionBufferBuilderPack, List<AdditionalSectionRenderer>)` (public, runs on the worker or on the render thread for sync builds). `Results.renderedLayers` is a mutable public `Map<RenderType, MeshData>` in BLOCK format containing every mod's models, fluids and additional geometry. Converting those meshes to the engine's format and removing them from the map (closing each `MeshData`, and clearing `transparencyState`) makes `RebuildTask` upload nothing and leave `hasBlocks` empty, so `renderSectionLayer` draws nothing by itself while still firing its stage event, and `CompiledSection` still carries block entities and the visibility set. Side effects to accept: `LevelRenderer.countRenderedSections()` reports 0 (debug text, and `GameRenderer.takeAutoScreenshot` requires `countRenderedSections() > 10`), and anything else that reads `CompiledSection.hasNoRenderableLayers()`. Material data is lost at this point (3.3), so a PBR path needs an additional hook earlier (wrapping the `VertexConsumer`, or a mixin around `ModelBlockRenderer.putQuadData` / `VertexConsumer.putBulkData` which still see the `BakedQuad`).
3. Replace meshing entirely (own snapshot + own mesher). Highest performance, lowest compatibility: you must then reproduce `handleBlockEntity`, `VisGraph`/`VisibilitySet`, model data, `getRenderTypes`, `IClientFluidTypeExtensions.renderFluid`, `AddSectionGeometryEvent`, and keep `RenderSection.compiled` meaningful for `isSectionCompiled`.

Only visible sections are compiled by vanilla (`compileSections` iterates `visibleSections`), and `visibleSections` is frustum-culled. Shadow cascades need sections outside the camera frustum, so option 1 or 2 alone cannot feed a shadow pass; the engine needs its own section set, or must drive extra `RenderSection` compiles itself.

### 10.3 (b) Learning about section dirty / load / unload

| signal | hook |
|---|---|
| Section content or light changed | `ViewArea.setDirty(int sectionX, int sectionY, int sectionZ, boolean playerChanged)` (public). Every external dirty request funnels through it (via `LevelRenderer.setSectionDirty(int,int,int,boolean)`, private). Coordinates are true section coordinates before the modulo. Inject at HEAD. Covers block changes, light updates (`ClientChunkCache.onLightUpdate`), chunk light enable, biome packets. |
| Chunk column loaded | `ChunkEvent.Load` on `NeoForge.EVENT_BUS` (client: `ClientChunkCache.replaceWithPacketData`), or `LevelRenderer.onChunkLoaded(ChunkPos)` (public). Light for the column arrives later through the light queue, followed by `setSectionDirtyWithNeighbors`. |
| Chunk column unloaded | `ChunkEvent.Unload` (`ClientChunkCache.drop`). Not fired when `updateViewRadius` shrinks storage, so also handle "everything changed". |
| Section left / entered the render grid | `SectionRenderDispatcher.RenderSection.setOrigin(int,int,int)` (public), called from `ViewArea.repositionCamera`. |
| Everything invalid | `LevelRenderer.allChanged()` (public) and `LevelRenderer.setLevel(ClientLevel)` (public). |
| Vanilla finished compiling a section | `LevelRenderer.addRecentlyCompiledSection(RenderSection)` (public, called from `RenderSection.setCompiled`, may run on a worker thread). |
| Light data ready for meshing | `LevelLightEngine.lightOnInSection(SectionPos)` is the vanilla gate in `compileSections`. |

No NeoForge event exists for section-level dirty/compile; the hooks above need mixins (or `ChunkEvent` for column granularity).

### 10.4 (c) Camera and projection matrices

- `RenderLevelStageEvent.getModelViewMatrix()`, `getProjectionMatrix()`, `getCamera()`, `getFrustum()`, `getPartialTick()` at any stage (first available at `AFTER_SKY`).
- The arguments of `LevelRenderer.renderLevel(DeltaTracker, boolean, Camera, GameRenderer, LightTexture, Matrix4f frustumMatrix, Matrix4f projectionMatrix)` (inject at HEAD to have them before the sky).
- `Minecraft.getInstance().gameRenderer.getMainCamera()` (`Camera.getPosition()`, `rotation()`, `getBlockPosition()`, `getFluidInCamera()`), `GameRenderer.getProjectionMatrix(double fov)`, `getDepthFar()`, `getRenderDistance()`.
- `RenderSystem.getProjectionMatrix()` / `getModelViewMatrix()` (render thread only).
- Near plane 0.05, far `renderDistance * 4`. The model-view has no translation; world positions are camera-relative. The supplied projection includes bobbing/nausea (1.1).

### 10.5 (d) Custom passes

| goal | point | caveats |
|---|---|---|
| G-buffer fill instead of vanilla opaque terrain | HEAD of the first `renderSectionLayer(RenderType.solid(), ...)`, or inside the cancelled `renderSectionLayer` handlers. Fog (`FOG_TERRAIN`) and sky are already done; main target is bound. | Afterwards restore: main target bound with `bindWrite(false)` semantics, viewport, GlStateManager-tracked state, `BufferUploader.invalidate()`, program 0. Write terrain depth into the main depth texture (`getMainRenderTarget().getDepthTextureId()`) so later passes test correctly. |
| Lighting resolve before translucents | Just before the `renderSectionLayer(RenderType.translucent(), ...)` call (both branches), i.e. HEAD of `renderSectionLayer` when `renderType == RenderType.translucent()`. In Fabulous, all buffered entity geometry has been flushed by then. In Fast/Fancy, solid particles have been drawn, but `RenderType.lines()` and remaining fixed buffers flush after translucent terrain. `AFTER_BLOCK_ENTITIES` is the nearest NeoForge stage but it is earlier: destroy-progress, block outline, debug renderer and the translucent entity sheets (`Sheets.translucentCullBlockSheet()`, banners, shields, glints, water mask) are drawn after it. | Entities and block entities are forward-shaded by vanilla shaders straight into the main colour buffer; they are not in the G-buffer unless their shaders are replaced. A deferred resolve at this point must composite with what is already in main colour. |
| After the whole level, before the hand | `RenderLevelStageEvent.Stage.AFTER_LEVEL` (no mixin needed). Model-view stack is already popped; fog is `setupNoFog()`; blend disabled; depth mask true. | In Fabulous the transparency chain has already composited into main and main is re-bound. |
| After the hand, before GUI | No NeoForge event. Mixin in `GameRenderer.render(DeltaTracker, boolean)` after the `this.renderLevel(deltaTracker)` call (the hand is drawn at the end of `GameRenderer.renderLevel`), before or after `levelRenderer.doEntityOutline()` / `postEffect.process`. | The spectator `postEffect` and the outline blit run here too. |
| After everything including GUI | `RenderFrameEvent.Post` (main target still current; blit to window follows). | |
| Start of frame (resize targets, update uniforms) | `RenderFrameEvent.Pre`. | Fired after `mainRenderTarget.bindWrite(true)`. |

---

## Not found / unverified

- Vanilla shader assets. `assets/minecraft` in this tree holds only `atlases/` and `sounds.json`; there is no `assets/minecraft/shaders`. GLSL-side facts (attribute names used in `.vsh`, which samplers each core shader declares, how fog/lightmap are applied in GLSL, the contents of `shaders/post/transparency.json` and `entity_outline.json`) could not be read. Only the Java side (`"Sampler0".."Sampler11"`, uniform names, attribute names from `VertexFormat`) is verified.
- FML classes. `net.neoforged.fml.*` (`ImmediateWindowHandler`, `ModLoader`, `ModContainer`, `IModBusEvent`, `@Mod`, `@EventBusSubscriber`, `ModConfig`) and `net.neoforged.bus.*` are referenced but not present. So: the real GL context version created by the FML early window, how mod-bus vs main-bus listeners are registered, and the exact signatures of `ModContainer.registerConfig` / `registerExtensionPoint` are known only from their call sites in NeoForge code.
- LWJGL and JOML sources are not present. GLFW hint names were decoded from numeric constants; `GLCapabilities` access for feature tests is not shown anywhere in these sources beyond `GL.createCapabilities()` in `Window`. JOML's clip-space convention for `Matrix4f.perspective` (4-argument form) was not verified here.
- Access transformer declaration for a mod. NeoForge's own `neoforge.mods.toml` contains no `[[accessTransformers]]` block; only the file location `META-INF/accesstransformer.cfg` and the line syntax are evidenced. Whether a mod may point to a different path is not shown.
- MixinExtras. No reference in the tree (`grep -i mixinextras` returned nothing), so its availability on NeoForge 21.1.248 is unverified. Only plain Mixin config (`[[mixins]]` + JSON with `minVersion "0.8"`) is evidenced.
- No NeoForge event or API was found for: disabling/replacing vanilla terrain rendering; section dirty / compiled / uploaded notifications; a stage between opaque geometry and translucent terrain; a stage after the hand and before the GUI; adding a chunk buffer layer; MRT or HDR render targets; a sun/moon direction accessor; replacing `SectionCompiler` (`SectionRenderDispatcher.sectionCompiler` is a package-private final field with no setter).
- `GlStateManager` has a `CullState.mode` field but no cull-face setter was found; front-face / cull-face mode are not managed.
- Behaviour of other rendering mods (their mixins into the same methods) cannot be derived from these sources.
- Not read in full (only outlined): `SectionOcclusionGraph.runUpdates`, `ModelBlockRenderer.AmbientOcclusionFace.calculate`, `LiquidBlockRenderer.tesselate` body, `FogRenderer.setupColor` body before the NeoForge hook, `PostChain.load/parsePassNode`, `EffectInstance` internals, `Stitcher`, `MeshData`, `ByteBufferBuilder`, `BufferBuilder`, `ParticleRenderType`, `Gui.render`.

---

## Compatibility risks

1. Block entities and entities depend on vanilla section compilation. `LevelRenderer` draws block entities only from `CompiledSection.getRenderableBlockEntities()` of visible sections plus `globalBlockEntities`, and skips entities whose section is `UNCOMPILED` (`isSectionCompiled`). A renderer that stops vanilla from compiling sections makes both disappear.
2. Stage events are emitted inside `renderSectionLayer`. Cancelling that method without re-dispatching removes `AFTER_SOLID_BLOCKS`, `AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS`, `AFTER_CUTOUT_BLOCKS`, `AFTER_TRANSLUCENT_BLOCKS`, `AFTER_TRIPWIRE_BLOCKS` for every other mod. They also expect that layer's `RenderType` state (atlas on slot 0, lightmap on slot 2, shader set, Fabulous target bound for translucent/tripwire) to be active during the event.
3. Other mods draw world geometry in those stages with vanilla shaders into the currently bound framebuffer, expecting main colour + main depth. If the engine's G-buffer is bound instead, their output lands in the wrong attachment set; if main is bound but its depth lacks terrain, their geometry shows through walls.
4. `MAIN_TARGET` binds nothing and every other output shard / `PostChain` / `RenderTarget.clear` / `copyDepthFrom` ends by binding main or framebuffer 0. Any vanilla or modded draw between two of the engine's own passes can silently change the bound framebuffer.
5. GL state cache desynchronisation. Raw GL calls for blend, depth, cull, polygon offset, colour logic, stencil, scissor, colour mask, active texture or 2D texture bindings (units 0-11) must be mirrored through `RenderSystem`/`GlStateManager` or restored exactly. Program, VAO, buffer and framebuffer binds are not cached by GlStateManager but are cached higher up (`ShaderInstance.lastProgramId`, `BufferUploader.lastImmediateBuffer`). `GlStateBackup` does not cover textures, program, VAO, FBO or viewport.
6. The projection matrix passed around contains bobbing, hurt tilt and nausea distortion; `ViewportEvent.ComputeFov` and `ComputeCameraAngles` let other mods change FOV and add roll. Depth reconstruction must use the matrix actually used for rasterisation; temporal effects need a stable, un-bobbed one.
7. Fabulous mode changes the pass structure (extra targets, depth copies by blit, `transparencyChain.process`), flushes buffers at a different point, and writes translucent terrain, particles, clouds and weather into separate RGBA8 targets. Depth blits require the engine not to change the main depth attachment format. Either support it explicitly or force/handle the Fast/Fancy path.
8. Stencil. `RenderTarget.enableStencil()` recreates the main target's textures (ids change) and switches depth to `DEPTH32F_STENCIL8`; another mod may call it at any time. Cache no texture ids across frames without checking, and reserve bits through `StencilManager`.
9. Light and tint are read live by worker threads. A custom mesher inherits the same races as vanilla and must re-mesh on `onLightUpdate`-driven dirty marks. `ModelDataManager` snapshots must be taken on the render thread.
10. Modded models may return several chunk layers per block (`getRenderTypes`), depend on `ModelData`, on the `RenderType` argument of `getQuads`, and on per-quad `hasAmbientOcclusion()`. Fluids may bypass vanilla meshing with `IClientFluidTypeExtensions.renderFluid`. `AddSectionGeometryEvent` renderers write straight into BLOCK-format chunk buffers. A mesher that bypasses `SectionCompiler` loses these unless it re-implements each.
11. Vanilla fluid vertices always carry the normal (0, 1, 0), and the BLOCK format has no tangents or material ids. G-buffer normals for fluids and PBR material lookup cannot come from the vanilla vertex stream alone.
12. Atlas dependence. Animated sprites re-upload into the block atlas every tick; atlas layout and mip count change on resource reload and on the mipmap option; `LevelRenderer.renderLevel` itself toggles the block atlas filter around the cutout-mipped layer (`setBlurMipmap` / `restoreLastBlurMipmap`). Companion atlases must be rebuilt on every `TextureAtlasStitchedEvent` for `TextureAtlas.LOCATION_BLOCKS`.
13. Dimension effects. `IDimensionSpecialEffectsExtension.renderSky/renderClouds/renderSnowAndRain` and `adjustLightmapColors` let mods fully replace sky, clouds, weather and lightmap colours with forward rendering. An engine sky/atmosphere must defer to them when they return true, or those dimensions break.
14. Fog events. `ViewportEvent.RenderFog` only takes effect when cancelled; `ComputeFogColor` changes the clear colour. The engine's own fog must read the final values from `RenderSystem.getShaderFogStart/End/Shape/Color()` after `setupFog`, not recompute them.
15. Entity blob shadows (`EntityRenderDispatcher.renderShadow`) and the vanilla lightmap darkening will double up with real shadow maps unless disabled (`setRenderShadow(false)`), and that flag is also toggled by vanilla GUI code.
16. Minimum GL. Vanilla requests only OpenGL 3.2 core. GPU-driven features need runtime capability checks and a fallback path; the reported string in `RenderSystem.getCapsString()` is a constant and tells nothing about the real context.
17. Shared worker pool. Section meshing shares `Util.backgroundExecutor()` with occlusion-graph rebuilds, atlas stitching and model baking; adding heavy engine jobs to it delays vanilla work, and the pool size is `availableProcessors - 1`.
18. Resource reload. `GameRenderer.reloadShaders` closes and rebuilds all core shaders and fires `RegisterShadersEvent` each reload; `LevelRenderer.onResourceManagerReload` rebuilds outline/transparency chains; models and atlases are replaced. All engine GPU resources derived from them must be rebuilt, and in-flight meshing tasks holding old `BakedModel`s cancelled.
