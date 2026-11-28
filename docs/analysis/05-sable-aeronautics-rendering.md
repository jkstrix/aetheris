# 05 - Sable 2.0.6 and Create Aeronautics 1.3.2: how sub-levels render

Source-level map for the WorldRender integration. Everything here was read in the Vineflower-decompiled sources. Names of classes, methods and fields are real; local variable names may be synthetic.

Path roots used below:

- `S\` = `C:\Users\bones\AppData\Local\Temp\claude\963e6a0e2d4af93d\7880360a-1f4d-4c73-9d14-b49d5ed7eeea\scratchpad\analysis\sable\dev\ryanhcode\sable\`
- `SR\` = `...\analysis\sable-res\` (mixin json, mods.toml, access widener, assets)
- `C\` = `...\analysis\sable-companion\dev\ryanhcode\sable\companion\`
- `A\` = `...\analysis\aeronautics\`, `SIM\` = `...\analysis\simulated\`, `OFF\` = `...\analysis\offroad\`
- `MC\` = `...\analysis\minecraft-neoforge\net\minecraft\`

Sections 1 to 6, 8 and 9 were read directly. Section 7 (Aeronautics, Simulated, Offroad) was read by a delegated researcher under the same "only report what you opened" rule; I did not re-open those files, except `SimpleSubLevelGroupRenderer.java` lines 18, 131, 146 and 184.

## Summary of what matters for the design

1. Sable does not have its own mesher in use. A sub-level is a set of vanilla `LevelChunk`s in a far-away "plot" of the real `ClientLevel`. Sable builds vanilla `SectionRenderDispatcher.RenderSection` objects for them and draws their vanilla `VertexBuffer`s from inside `LevelRenderer.renderSectionLayer`, with a per-sub-level model-view matrix. If WorldRender never calls `renderSectionLayer`, sub-levels are not drawn at all.
2. The pose API is small and public: `ClientSubLevel.renderPose(float partialTick)` returns position, orientation (quaternion), rotation point (centre of rotation, in plot coordinates) and scale. World position = `position + orientation * (scale * (plotPos - rotationPoint))`.
3. Lighting is computed in plot space by the normal client light engine. Sky light in the plot is then scaled by one number per sub-level (`ClientSubLevel.getLatestSkyLightScale()`, 0 to 15), sampled from the world at the sub-level's world position once per client tick.
4. There is no supported way to plug in a third-party sub-level renderer. `SubLevelRenderer` picks between two built-in dispatchers by enum. The cleanest hook is a mixin on `SubLevelRenderer.getDispatcher()` that returns a WorldRender implementation of `SubLevelRenderDispatcher`; Sable then delivers all create, resize, dirty, rebuild and close callbacks to it.
5. Block entities, entities and Flywheel visuals on sub-levels are transformed by mixins in `LevelRenderer.renderLevel`, `LevelRenderer.renderEntity` and Flywheel's `BlockEntityStorage`. They keep working only if WorldRender still runs those vanilla paths.

## 1. Data model

### 1.1 Classes

| File | Class | Member | Finding |
|---|---|---|---|
| `S\sublevel\SubLevel.java` | `SubLevel` (abstract, implements `SubLevelAccess`) | fields `pose`, `lastPose` (`Pose3d`), `globalBounds`, `lastGlobalBounds` (`BoundingBox3d`), `plot` (`LevelPlot`), `uniqueId` | Base type for both sides. |
| same | `SubLevel` | `Pose3d logicalPose()`, `Pose3dc lastPose()`, `BoundingBox3dc boundingBox()`, `LevelPlot getPlot()`, `Level getLevel()`, `boolean isRemoved()`, `UUID getUniqueId()`, `String getName()` | Current-tick pose, previous-tick pose, world-space AABB. |
| same | `SubLevel` | `void updateLastPose()`, `void updateBoundingBox()` | `updateBoundingBox` transforms the plot's block bounds (max + 1) by `pose` into `globalBounds`. |
| `S\sublevel\ClientSubLevel.java` | `ClientSubLevel extends SubLevel implements ClientSubLevelAccess` | fields `renderData`, `renderPose`, `interpolator`, `sweptBounds`, `latestSkyLightScale`, `lastRenderPosePartialTick`, `lightingSceneId`, `finalized` | Client sub-level. |
| same | `ClientSubLevel` | `Pose3dc renderPose()`, `Pose3dc renderPose(float pt)` | Interpolated render pose, see 1.3. |
| same | `ClientSubLevel` | `BoundingBox3dc boundingBox()` | Overridden: returns `sweptBounds` = union of last-tick and this-tick world AABB. Use this for culling. |
| same | `ClientSubLevel` | `ClientLevelPlot getPlot()`, `ClientLevel getLevel()`, `SubLevelRenderData getRenderData()`, `void updateRenderData()`, `void onPlotBoundsChanged()`, `void onRemove()`, `boolean isFinalized()`, `void setFinalized()` | Render-data lifecycle, see section 6. |
| same | `ClientSubLevel` | `int getLatestSkyLightScale()`, `int computeSubLevelSkyLight(Pose3dc)`, `int scaleSkyLight(int)`, `int scaleLightColor(int)` | Sky-light scaling, see section 3. |
| `S\api\sublevel\SubLevelContainer.java` | `SubLevelContainer` (abstract) | `static ClientSubLevelContainer getContainer(ClientLevel)`, `static SubLevelContainer getContainer(Level)` | Entry point. Returns null if the level is not a `SubLevelContainerHolder`. |
| same | `SubLevelContainer` | `List<? extends SubLevel> getAllSubLevels()`, `SubLevel getSubLevel(UUID)`, `SubLevel getSubLevel(int x, int z)` (plot-grid index), `Iterable<SubLevel> queryIntersecting(BoundingBox3dc)`, `int getLoadedCount()` | Enumeration. Backing list is a fastutil `ReferenceArrayList`, not thread-safe. |
| same | `SubLevelContainer` | `LevelPlot getPlot(int chunkX, int chunkZ)`, `LevelPlot getPlot(ChunkPos)`, `boolean inBounds(int chunkX, int chunkZ)`, `inBounds(ChunkPos)`, `inBounds(BlockPos)`, `inBounds(Vector3dc)`, `LevelChunk getChunk(ChunkPos)`, `PlotChunkHolder getChunkHolder(ChunkPos)` | Plot lookup from real chunk coordinates. `inBounds` is the "is this in the plot grid" test. |
| same | `SubLevelContainer` | `int getLogPlotSize()`, `int getLogSideLength()`, `Vector2i getOrigin()`, constants `DEFAULT_LOG_SIZE_LENGTH = 7`, `DEFAULT_LOG_PLOT_SIZE = 7`, `DEFAULT_ORIGIN = 10000` | Grid is 128 x 128 plots, each plot 128 x 128 chunks. |
| same | `SubLevelContainer` | `void addObserver(SubLevelObserver)`, `void tick()` | Observer hook, see section 6. |
| `S\api\sublevel\ClientSubLevelContainer.java` | `ClientSubLevelContainer` | `List<ClientSubLevel> getAllSubLevels()`, `ClientSableInterpolationState getInterpolation()`, `int getLightingSceneId(ClientSubLevel)` | Client container. `tick()` runs `interpolation.tick()` then `super.tick()`. |
| `S\mixin\plot\container\ClientLevelMixin.java` | mixin into `ClientLevel` | `sable$createPlotContainer()`, `sable$getPlotContainer()` | Container is created in a field initialiser of every `ClientLevel` with `new ClientSubLevelContainer(this, 7, 7, 10000, 10000)`. Returns null for wrapped levels (`SablePlatform.INSTANCE.isWrappedLevel`). |
| `S\mixinterface\plot\SubLevelContainerHolder.java` | `SubLevelContainerHolder` (`@Internal`) | `SubLevelContainer sable$getPlotContainer()` | Implemented by `ClientLevel` and also by `RenderChunkRegion` (`S\mixin\plot\lighting\RenderChunkRegionMixin.java`). |
| `S\sublevel\plot\LevelPlot.java` | `LevelPlot` (abstract) | `public final ChunkPos plotPos`, `getChunkMin()`, `getChunkMax()`, `getCenterChunk()`, `getCenterBlock()`, `toLocal(ChunkPos)`, `toGlobal(ChunkPos)`, `contains(ChunkPos)`, `contains(double x, double z)` | `plotPos` is the global plot index (grid index + origin). First chunk of the plot = `plotPos.x << logSize`. With defaults the plot grid starts at chunk 1,280,000 (block 20,480,000) on X and Z. |
| same | `LevelPlot` | `Collection<PlotChunkHolder> getLoadedChunks()`, `LevelChunk getChunk(ChunkPos local)`, `PlotChunkHolder getChunkHolder(ChunkPos local)` | Chunk access. `loadedChunks` is an `ObjectArrayList`. |
| same | `LevelPlot` | `BoundingBox3ic getBoundingBox()`, `void setBoundingBox(BoundingBox3ic)` | Block bounds of the built blocks in real (plot) block coordinates, inclusive. Returns `BoundingBox3i.EMPTY` when unset. On the client it is set from packets only (`updateBoundingBox()` does nothing client-side). |
| same | `LevelPlot` | `abstract LevelLightEngine getLightEngine()`, `SubLevel getSubLevel()`, `EmbeddedPlotLevelAccessor getEmbeddedLevelAccessor()` | |
| `S\sublevel\plot\ClientLevelPlot.java` | `ClientLevelPlot` | `getLightEngine()` | Returns `getSubLevel().getLevel().getLightEngine()`: the client plot uses the normal client light engine. |
| `S\sublevel\plot\PlotChunkHolder.java` | `PlotChunkHolder extends ChunkHolder` | `LevelChunk getChunk()`, `BoundingBox3ic getBoundingBox()` | Per-chunk holder. The per-chunk bounding box is maintained server-side only. |

### 1.2 Plot to world mapping

| File | Class | Member | Finding |
|---|---|---|---|
| `C\math\Pose3dc.java` | `Pose3dc` (sealed, permits `Pose3d`) | `Vector3dc position()`, `Quaterniondc orientation()`, `Vector3dc rotationPoint()`, `Vector3dc scale()` | The pose. `rotationPoint` is in plot coordinates; `position` is where that point sits in the world. |
| same | `Pose3dc` | `Vector3d transformPosition(Vector3dc local, Vector3d dest)` | `orientation.transform((local - rotationPoint) * scale) + position`. Plot to world. |
| same | `Pose3dc` | `Vector3d transformPositionInverse(Vector3dc global, Vector3d dest)` | World to plot. |
| same | `Pose3dc` | `transformNormal(Vector3dc, Vector3d)`, `transformNormalInverse(Vector3dc, Vector3d)`, plus in-place `Vector3d` and `Vec3` overloads of all four | Direction transforms. |
| same | `Pose3dc` | `Matrix4d bakeIntoMatrix(Matrix4d dest)` | `translate(position).rotate(orientation).scale(scale).translate(-rotationPoint)`. This is the plot-to-world model matrix. |
| same | `Pose3dc` | `Pose3d lerp(Pose3dc pose, double frac, Pose3d dest)` | Uses `nlerp` for orientation. Not what `renderPose` uses (that uses `slerp`). |
| `S\sublevel\render\SubLevelRenderData.java` | `SubLevelRenderData` | `default Matrix4f getTransformation(double camX, double camY, double camZ, Matrix4f store)` | Camera-relative `translate(pos - cam).rotate(orientation).scale(scale)`. It does not include the `-rotationPoint` translation; callers add it separately. |
| same | `SubLevelRenderData` | `default Vector3d getChunkOffset(Vector3d dest)` | `-renderPose().rotationPoint()`. |

### 1.3 Poses and interpolation

| File | Class | Member | Finding |
|---|---|---|---|
| `S\sublevel\ClientSubLevel.java` | `ClientSubLevel` | `tick()` | Once per client tick: `updateLastPose()` (copies `pose` to `lastPose`), resets `lastRenderPosePartialTick = -1`, advances `interpolator.tick(container.getInterpolation().getTickPointer())`, copies `interpolator.getInterpolatedPose()` into `logicalPose()`, updates bounds and swept bounds, recomputes `latestSkyLightScale`. |
| same | `ClientSubLevel` | `renderPose(float pt)` | Sets the shared `renderPose` field to `lastPose`, then `position.lerp`, `orientation.slerp`, `rotationPoint.lerp`, `scale.lerp` towards `logicalPose()` by `pt`. Cached while `pt` is unchanged. Returns the same mutable instance every call. |
| same | `ClientSubLevel` | `renderPose()` | Uses `Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true)`. |
| `S\network\client\SubLevelSnapshotInterpolator.java` | `SubLevelSnapshotInterpolator` | `receiveSnapshot(int gameTick, Pose3dc)`, `getSampleAt(double gameTick, Pose3d dest)`, `tick(double backTick)`, `getInterpolatedPose()` | Snapshot buffer. Interpolates between the two snapshots around the tick pointer; extrapolates up to one tick past the newest one unless stopped; drops snapshots older than 6 ticks. |
| `S\network\client\ClientSableInterpolationState.java` | `ClientSableInterpolationState` | `tick()`, `getTickPointer()`, `getInterpolationDelay()`, public fields `mostRecentInterpolationTick`, `lastInterpolationTick` | Client-side clock that follows the server send rate. Tick pointer = `interpolationTick - delay`; delay is `SableClientConfig.INTERPOLATION_DELAY` (`sub_level_snapshot_interpolation_delay_ticks`, default 1.5). |
| `S\mixin\plot\MinecraftMixin.java` | mixin into `Minecraft` | `@Inject tick` at INVOKE `Tutorial.onLookAt(ClientLevel, HitResult)` | Runs `SableClient.NETWORK_EVENT_LOOP.runAllTasks()` then, when not paused, `sable$getPlotContainer().tick()`. This is where client poses advance. |

Third-party usable calls: `ClientSubLevel.renderPose(float)`, `SubLevel.logicalPose()`, `SubLevel.lastPose()`, `ClientSubLevel.boundingBox()`, `Pose3dc.bakeIntoMatrix(Matrix4d)`.

### 1.4 Companion API (`sablecompanion` 1.6.0, MIT)

Sable declares `sablecompanion` versions above 1.6.0 incompatible (`SR\META-INF\neoforge.mods.toml`). The companion is a `ServiceLoader` facade; `Sable.HELPER` is `(ActiveSableCompanion) SableCompanion.INSTANCE` (`S\Sable.java`). Without Sable, `DefaultSableCompanion` (priority 500) returns "no sub-levels" for everything.

All public types in the jar:

| File | Type | Public members |
|---|---|---|
| `C\SableCompanion.java` | interface `SableCompanion` | `INSTANCE`; `getAllIntersecting(Level, BoundingBox3dc)`; `getContaining(Level, int chunkX, int chunkZ)` plus overloads for `ChunkPos`, `SectionPos`, `Vec3i`, `Position`, `Vector3dc`, `(Level, double blockX, double blockZ)`, `Entity`, `BlockEntity`; `getContainingClient(...)` with the same overload set minus `Level`; `projectOutOfSubLevel(Level, Vector3d)`, `(Level, Vector3dc, Vector3d)`, `(Level, Vec3)` (deprecated), `(Level, Position)`; `runIncludingSubLevels(...)` and `findIncludingSubLevels(...)` (`Vec3` forms deprecated, `Position` forms current); `distanceSquaredWithSubLevels` (5 overloads); `rectilinearDistanceWithSubLevels` (5 overloads); `getVelocity(Level, Vector3dc, Vector3d)` and overloads including `(Level, SubLevelAccess, ...)`; `getVelocityRelativeToAir(...)` (deprecated); `isInPlotGrid(Level, int, int)` and overloads; `getTrackingSubLevel(Entity)`, `getLastTrackingSubLevel(Entity)`, `getTrackingOrVehicleSubLevel(Entity)`, `getVehicleSubLevel(Entity)`; `getEyePositionInterpolated(Entity, float)`; `getFeetPos(Entity, float)`, `getFeetPos(Entity, float, Quaterniondc)`; `getClientLevel()` (`@OverrideOnly`); nested annotation `LoadPriority`. |
| `C\SubLevelAccess.java` | interface `SubLevelAccess` | `Pose3dc logicalPose()`, `Pose3dc lastPose()`, `BoundingBox3dc boundingBox()`, `UUID getUniqueId()`, `String getName()` |
| `C\ClientSubLevelAccess.java` | interface `ClientSubLevelAccess extends SubLevelAccess` | `Pose3dc renderPose()`, `Pose3dc renderPose(float)` |
| `C\math\Pose3dc.java`, `Pose3d.java` | `Pose3dc`, `Pose3d` | See 1.2. `Pose3d.java` was listed but not opened. |
| `C\math\BoundingBox3dc.java`, `BoundingBox3d.java` | `BoundingBox3dc`, `BoundingBox3d` | `intersects`, `contains`, `minX..maxZ`, `expandTo`, `expand`, `move`, `intersect`, `transform(Pose3dc, BoundingBox3d)`, `transform(Matrix4dc, BoundingBox3d)`, `transformInverse(...)`, `center`, `size`, `chunkBoundsFrom`, `width/height/length/volume`, `toMojang()`. `BoundingBox3d.java` not opened. |
| `C\math\BoundingBox3ic.java`, `BoundingBox3i.java` | `BoundingBox3ic`, `BoundingBox3i` | Integer equivalent; `toAABB()` adds 1 to the max, `toMojang()` returns a `BoundingBox`. `BoundingBox3i.java` not opened (`EMPTY` constant seen from callers). |
| `C\math\JOMLConversion.java` | final class `JOMLConversion` | `ZERO`, `ONE`, `HALF`, `QUAT_IDENTITY`; `toJOML(...)`, `toMojang(...)`, `atLowerCornerOf`, `atLowerCornerWithOffset`, `atCenterOf`, `atBottomCenterOf`, `upFromBottomCenterOf`, `getAABBCenter` |
| `C\impl\DefaultSableCompanion.java` | `DefaultSableCompanion` (`@Internal`) | No-op implementation. |
| `C\impl\SableCompanionUtil.java` | `SableCompanionUtil` (`@Internal`) | `VECTOR_3D_CODEC`, `QUATERNIOND_CODEC`, `fixedSize(List, int)` |

The companion does not expose enumeration of all sub-levels, plots, chunks, bounds in plot space, light scale, or lifecycle events. For those WorldRender must compile against Sable itself (`SubLevelContainer`, `ClientSubLevel`, `LevelPlot`).

## 2. Rendering

### 2.1 Architecture

| File | Class | Member | Finding |
|---|---|---|---|
| `S\sublevel\render\SubLevelRenderer.java` | `SubLevelRenderer` | `static SubLevelRenderDispatcher getDispatcher()`, `static void setImpl(SelectedRenderer)`, `static void free()`, enum `SelectedRenderer { VANILLA, SODIUM_REACHAROUND }` | Holds one static dispatcher. `VANILLA` is supported when `SodiumCompat.isLoaded()` is false and creates `VanillaSubLevelRenderDispatcher`; `SODIUM_REACHAROUND` when Sodium is loaded creates `ReachAroundSubLevelRenderDispatcher`. `dispatcher` and `selected` are private static; there is no public setter for a custom dispatcher. |
| `S\sublevel\render\dispatcher\SubLevelRenderDispatcher.java` | interface `SubLevelRenderDispatcher` (`@Internal`, extends `NativeResource`, `ResourceManagerReloadListener`) | `static get()`; `SubLevelRenderData resize(ClientSubLevel, SubLevelRenderData)`; `SubLevelRenderData createRenderData(ClientSubLevel)`; `default void rebuild(Iterable<ClientSubLevel>)`; `void updateCulling(Iterable<ClientSubLevel>, double, double, double, CullFrustum, boolean)`; `void renderSectionLayer(Iterable<ClientSubLevel>, RenderType, ShaderInstance, double, double, double, Matrix4f, Matrix4f, float)`; `void renderAfterSections(Iterable<ClientSubLevel>, double, double, double, Matrix4f, Matrix4f, float)`; `void renderBlockEntities(Iterable<ClientSubLevel>, SubLevelRenderDispatcher.BlockEntityRenderer, double, double, double, float)`; `void addDebugInfo(Consumer<String>)`; `default void preRenderChunks(Camera)`; nested interface `BlockEntityRenderer` | The renderer contract. |
| `S\sublevel\render\SubLevelRenderData.java` | interface `SubLevelRenderData extends Closeable` | `close()`, `rebuild()`, `boolean isSectionCompiled(int, int, int)`, `void setDirty(int x, int y, int z, boolean playerChanged)` (section coordinates), `void compileSections(PrioritizeChunkUpdates, RenderRegionCache, Camera)`, `int getVisibleSectionCount()`, `ClientSubLevel getSubLevel()`, defaults `getTransformation`, `getChunkOffset` | Per-sub-level render state contract. |
| `S\sublevel\render\dispatcher\VanillaSubLevelRenderDispatcher.java` | `VanillaSubLevelRenderDispatcher` | `createRenderData` | Returns `VanillaSingleSubLevelRenderData` for a one-block sub-level whose block is not tagged `SableTags.ALWAYS_CHUNK_RENDERING`; otherwise `new VanillaChunkedSubLevelRenderData(subLevel, Minecraft.getInstance().levelRenderer.getSectionRenderDispatcher())`. So the vanilla dispatcher of `LevelRenderer` meshes sub-levels. |
| `S\sublevel\render\dispatcher\ReachAroundSubLevelRenderDispatcher.java` | `ReachAroundSubLevelRenderDispatcher extends VanillaSubLevelRenderDispatcher` | `getSectionRenderDispatcher(LevelRenderer, ClientLevel)`, `preRenderChunks(Camera)`, `rebuild`, `free` | Sodium variant. Sodium does not own a vanilla `SectionRenderDispatcher`, so Sable constructs its own (`new SectionRenderDispatcher(level, levelRenderer, Util.backgroundExecutor(), renderBuffers, blockRenderer, blockEntityRenderDispatcher)` with its own `SectionBufferBuilderPool`) and calls `setCamera` and `uploadAllPendingUploads()` each frame. Meshing and drawing are otherwise identical to the vanilla variant. |
| `S\sublevel\render\vanilla\VanillaChunkedSubLevelRenderData.java` | `VanillaChunkedSubLevelRenderData` | `resize()` | Allocates one `new RenderSection(sectionRenderDispatcher, -1, x << 4, y << 4, z << 4)` per section inside the plot bounding box, at the real plot coordinates. Keeps existing sections on resize; releases those that fall outside. |
| same | same | `compileSections(...)` | For each dirty section: `sectionRenderDispatcher.rebuildSectionSync(section, renderRegionCache)` when near the camera (distance squared < 768 in plot space) or dirty from a player, else `renderSection.rebuildSectionAsync(...)`. |
| same | same | `renderChunkedSubLevel(RenderType layer, ShaderInstance shader, Matrix4f modelView, double camX, double camY, double camZ)` | The draw. See 2.3. |
| same | same | `allRenderSections()`, `getRenderSection(SectionPos)`, `rebuild()`, `setDirty`, `isSectionCompiled`, `close()` | |
| `S\sublevel\render\vanilla\VanillaSingleSubLevelRenderData.java` | `VanillaSingleSubLevelRenderData` | `renderSingleBlock(RenderType, VertexConsumer, Matrix4f, double, double, double)` | One-block sub-levels are tessellated every frame with `ModelBlockRenderer.tesselateWithoutAO` (through `SableSubLevelRenderPlatformImpl.tesselateBlock`) into an immediate `BufferBuilder`. Light comes from `SingleBlockSubLevelWrapper`, which samples the world light engine at the sub-level's world position. |
| `S\sublevel\render\dispatcher\FancySubLevelRenderDispatcher.java` and `S\sublevel\render\fancy\*` | `FancySubLevelRenderDispatcher`, `FancySubLevelRenderData`, `FancySubLevelSectionCompiler`, `SubLevelMeshBuilder`, `FancySubLevelCommandBuilder`, `FancySubLevelOcclusionData`, `BucketRenderBuffer`, `FancySubLevelShaderProcessor` | constructor | A custom packed-vertex renderer exists in the jar, but nothing constructs `FancySubLevelRenderDispatcher` (no `new` call anywhere in Sable; it is not in `SelectedRenderer`). Treat it as unused in 2.0.6. Only the first 80 lines of the dispatcher were read. |

Answer to "vanilla meshes with a transformed model-view, or own renderer": vanilla section meshes (`RenderSection` + `VertexBuffer`), compiled by a vanilla `SectionRenderDispatcher`, drawn by Sable's own loop with a modified `ModelViewMat` and `ChunkOffset`. There is no Flywheel-based terrain path. Flywheel is used only for block entity and contraption visuals (section 4).

### 2.2 How plot chunks are kept out of normal terrain rendering

Sable has no mixin into `SectionOcclusionGraph`, `Frustum` or `SectionRenderDispatcher`. Nothing explicitly hides plot chunks. They are absent from normal terrain because:

| File | Class | Member | Finding |
|---|---|---|---|
| `S\mixin\plot\ClientChunkCacheMixin.java` | mixin into `ClientChunkCache` | `@Inject getChunk(IILChunkStatus;Z)` HEAD, cancellable | For chunk coordinates inside the plot grid, returns the plot's `LevelChunk` from the container, or `emptyChunk`. Plot chunks are never stored in `ClientChunkCache.Storage`. |
| same | same | `@Inject replaceWithPacketData` HEAD, cancellable | Chunk packets for plot coordinates create a `LevelChunk` and call `container.newPopulatedChunk(chunkPos, levelChunk)`. |
| same | same | `@Inject drop` HEAD | Throws `UnsupportedOperationException` for plot chunks. |
| `S\mixin\sublevel_render\impl\vanilla\ViewAreaMixin.java` | mixin into `ViewArea` | `@Inject setDirty(IIIZ)` HEAD, cancellable | If the section is in a plot, forwards to `subLevel.getRenderData().setDirty(x, y, z, playerChanged)` and cancels. This is how block changes on a sub-level reach its render data. |
| `S\mixin\entity\entity_sublevel_collision\CameraMixin.java`, `S\neoforge\mixin\camera_rotation\CameraMixin.java` | mixins into `Camera` | `setup`, `setPosition(Vec3)` | The camera position is always projected out to world space, so the vanilla `ViewArea` (centred on the camera) never covers plot coordinates. This is an inference from the code read; no explicit exclusion exists. |

For WorldRender: its own chunk tracking must skip chunks where `SubLevelContainer.inBounds(chunkX, chunkZ)` is true (or `Sable.HELPER.isInPlotGrid(level, chunkX, chunkZ)`), otherwise it would mesh sub-levels a second time at 20 million blocks from the origin.

### 2.3 Where in the frame sub-levels are drawn

Vanilla anchor lines are from `MC\client\renderer\LevelRenderer.java`.

| Step | File | Mixin member | Injection | What happens |
|---|---|---|---|---|
| Cull and upload | `S\mixin\sublevel_render\impl\vanilla\LevelRendererMixin.java` (priority 1002) | `sable$cull` | `setupRender`, INVOKE_STRING `ProfilerFiller.popPush("update")` (line 842) | `dispatcher.preRenderChunks(camera)` then `dispatcher.updateCulling(...)`. `VanillaSubLevelRenderDispatcher.updateCulling` is empty: no frustum or occlusion culling of sub-level sections. |
| Compile | same | `sable$compileSections` | `compileSections(Camera)` TAIL (line 1961) | For each sub-level: `getRenderData().compileSections(prioritizeChunkUpdates, new RenderRegionCache(), camera)`. |
| Draw chunk layers | same | `sable$renderSubLevels` | `renderSectionLayer`, INVOKE `ShaderInstance.clear()` (line 1334), captures `@Local ShaderInstance shader` | Calls `SubLevelRenderDispatcher.get().renderSectionLayer(sublevels, renderType, shader, x, y, z, modelView, projection, partialTick)` while the vanilla chunk shader is still bound, after the vanilla sections of that layer were drawn. So sub-levels are drawn once per chunk layer (solid, cutoutMipped, cutout, translucent, tripwire) into whatever framebuffer vanilla terrain is being drawn into, with the vanilla `rendertype_*` shader of that layer. |
| Draw Veil layered types | same | `sable$renderSubLevelLayers` | `renderSectionLayer` TAIL | If the render type unwraps (`VeilRenderType.RenderTypeWrapper`) to a `VeilRenderType.LayeredRenderType`, draws the sub-levels again for each inner layer. |
| Section-compiled query | same | `sable$isSectionCompiled` | `isSectionCompiled(BlockPos)` HEAD, cancellable | Answers from `renderData.isSectionCompiled(...)` for plot positions. |
| Single-block sub-levels | `S\mixin\sublevel_render\LevelRendererMixin.java` | `sable$renderSingleBlockSubLevels` | `renderLevel`, INVOKE `DimensionSpecialEffects.constantAmbientLight()` ordinal 0, shift BEFORE (line 970, right after the cutout layer) | `dispatcher.renderAfterSections(...)`: draws the single-block sub-levels for every layer queued during `renderSectionLayer`. |
| Rebuild on reload | same | `sable$allChanged` | `allChanged` TAIL | `dispatcher.rebuild(allSubLevels)` marks every section dirty. |
| Block entities (sections) | `S\mixin\sublevel_render\block_entity_render\LevelRendererMixin.java` | `sable$preRenderBEs` | `renderLevel`, FIELD `LevelRenderer.globalBlockEntities` ordinal 0, shift BEFORE (line 1081) | `dispatcher.renderBlockEntities(subLevels, sable$subLevelBlockEntityRenderer, camX, camY, camZ, partialTick)`. See section 4. |
| Block entities (global) | same | `sable$renderBlockEntities` | `renderLevel`, `@WrapOperation` on INVOKE `BlockEntityRenderDispatcher.render(BlockEntity, float, PoseStack, MultiBufferSource)` ordinal 1 | Global block entities that are on a sub-level get the sub-level transform. |

`VanillaSubLevelRenderDispatcher.renderSectionLayer` (`S\sublevel\render\dispatcher\VanillaSubLevelRenderDispatcher.java`):

1. Forces the shader's `FOG_SHAPE` to `SPHERE` for the duration.
2. `setupDynamicEffects(shader, true, true)`: sets `SableEnableNormalLighting = 1`, `SableShadowsEnabled = 0`, `SableSkyLightScale = 1`.
3. For each sub-level with `VanillaChunkedSubLevelRenderData`, calls `renderChunkedSubLevel(renderType, shader, modelView, camX, camY, camZ)`. Others are queued for `renderAfterSections`.
4. Restores with `setupDynamicEffects(shader, false, false)`.

`VanillaChunkedSubLevelRenderData.renderChunkedSubLevel`:

1. Reads `subLevel.renderPose()` (the no-argument form).
2. Sets `SableSkyLightScale = getLatestSkyLightScale() / 15`.
3. Builds `transform = translate(...) * rotate(orientation)` and uploads `MODEL_VIEW_MATRIX = modelView * transform`. Scale is not applied here.
4. With Iris loaded, calls `SableIrisCompat.refreshModelMatrices(shader)`.
5. For each `RenderSection` not empty for the layer: uploads `CHUNK_OFFSET` = section origin relative to the render data origin plus a fog offset rotated into local space, then `renderSection.getBuffer(layer).bind(); draw();`.
6. If the camera is inside a water-occlusion region owned by this sub-level, temporarily sets `FOG_COLOR` to zero.

There is no translucent sorting specific to sub-levels and no draw-order sorting between sub-levels.

### 2.4 Every Sable client mixin that touches rendering

From `SR\sable.mixins.json` (package `dev.ryanhcode.sable.mixin`) and `SR\sable-neoforge.mixins.json` (package `dev.ryanhcode.sable.neoforge.mixin`). Both use plugin `dev.ryanhcode.sable.plugin.SableMixinPlugin`, `defaultRequire = 1`.

Conditional application (`S\mixin\AbstractSableMixinPlugin.java`, `shouldApplyMixin`): `sublevel_render.impl.sodium.*` applies only when `SodiumCompat.isLoaded()`, `sublevel_render.impl.vanilla.*` only when it is not. Mixins under `compatibility.<modid>.` apply only when that mod id is loaded.

| Mixin (file under `S\mixin\` unless marked NF = `S\neoforge\mixin\`) | Target | Method and injection point | Purpose |
|---|---|---|---|
| `sublevel_render\LevelRendererMixin` | `LevelRenderer` | `allChanged` TAIL; `renderLevel` at `constantAmbientLight()` | Rebuild; draw single-block sub-levels. |
| `sublevel_render\impl\vanilla\LevelRendererMixin` | `LevelRenderer` | `compileSections` TAIL; `setupRender` at `popPush("update")`; `isSectionCompiled` HEAD; `renderSectionLayer` at `ShaderInstance.clear()` and TAIL | Main sub-level terrain hooks (2.3). |
| `sublevel_render\impl\vanilla\ViewAreaMixin` | `ViewArea` | `setDirty` HEAD cancellable | Route dirty marks to sub-level render data. |
| `sublevel_render\impl\vanilla\water_occlusion\LevelRendererMixin` | `LevelRenderer` | `renderLevel` at `RenderBuffers.crumblingBufferSource()` ordinal 2 shift AFTER; `renderSectionLayer` at `ShaderInstance.apply()` shift BEFORE | Render water-occlusion depth buffers before translucent; bind them to the translucent shader. |
| `sublevel_render\impl\sodium\LevelRendererMixin` | `LevelRenderer` | `@Overwrite isSectionCompiled(BlockPos)` | Sodium variant. |
| `sublevel_render\impl\sodium\SodiumWorldRendererMixin` | `SodiumWorldRenderer` | `getVisibleChunkCount` RETURN; `setupTerrain` at `RenderSectionManager.markGraphDirty()` and TAIL; `scheduleRebuildForChunk(IIIZ)V` TAIL; `drawChunkLayer` TAIL | Sodium variant of cull, compile, dirty and draw. |
| `sublevel_render\RenderSectionMixin` | `SectionRenderDispatcher.RenderSection` | `setDirty` HEAD; `@Overwrite getDistToPlayerSqr()` | Dirty listeners (run on `VeilRenderSystem.renderThreadExecutor()`); distance uses `Sable.HELPER.distanceSquaredWithSubLevels`. |
| `sublevel_render\RenderSectionAccessor` | `RenderSection` | `@Accessor getGlobalBlockEntities()` | |
| `sublevel_render\BlockEntityRenderDispatcherMixin` | `BlockEntityRenderDispatcher` | `@Redirect setupAndRender` at `LevelRenderer.getLightColor`; `@ModifyArg render` at `BlockEntityRenderer.shouldRender` index 1 | Scale sky light for block entities on sub-levels; substitute the camera position (in plot space) for the `shouldRender` distance check. |
| `sublevel_render\block_entity_render\LevelRendererMixin` | `LevelRenderer` | `<init>` TAIL; `renderLevel` (two hooks, see 2.3) | Block entity rendering on sub-levels. |
| `sublevel_render\fancy\ProgramMixin` | `com.mojang.blaze3d.shaders.Program` | adds `sable$getSource()` | Reads GLSL source back; used by the unused fancy renderer. |
| NF `block_entity_visible\LevelRendererMixin` (priority 2000) | `LevelRenderer` | `@Redirect renderLevel` at `ClientHooks.isBlockEntityRendererVisible(...)`, `require = 0` | Frustum test with the render AABB transformed by `subLevel.logicalPose()`. |
| NF `block_outline_render\LevelRendererMixin` (priority 2000) | `LevelRenderer` | `renderLevel` at `ClientHooks.onDrawHighlight`, at `DebugRenderer.render`, and three arg modifiers on `renderHitOutline` | Block outline drawn in sub-level space. Bodies not read. |
| `block_decal_render\LevelRendererMixin` | `LevelRenderer` | `renderLevel` at `PoseStack.last()` shift BEFORE; `@ModifyConstant` 1024.0 ordinal 0 | Crumbling (block damage) overlay transformed for sub-levels and its distance check. Body not read. |
| `debug_render\LevelRendererMixin`, `DebugRendererMixin`, `DebugScreenOverlayMixin` | `LevelRenderer`, `DebugRenderer`, `DebugScreenOverlay` | `renderLevel` TAIL (first one) | Debug drawing. Bodies not read. |
| `entity\entity_rendering\LevelRendererMixin` | `LevelRenderer` | `renderEntity` at `Entity.getYRot()`; `@WrapOperation renderEntity` at `EntityRenderDispatcher.render(...)` | Entities in a plot or tracking a sub-level, see section 4. |
| `entity\entity_rendering\EntityRendererMixin` | `EntityRenderer` | `getPackedLightCoords` RETURN; `@Redirect getSkyLightLevel` and `getBlockLightLevel` at `Level.getBrightness`; `shouldRender` HEAD cancellable | Entity light near sub-levels; frustum test in world space. |
| `entity\entity_rendering\shadows\EntityRenderDispatcherMixin` | `EntityRenderDispatcher` | `renderShadow` TAIL | Blob shadows on sub-level surfaces. Body not read. |
| `entity\entity_rotations_and_riding\EntityRenderDispatcherMixin` | `EntityRenderDispatcher` | `render` at `PoseStack.translate(DDD)` ordinal 0 shift AFTER; at `Entity.isInvisible()`; at `PoseStack.popPose()` shift BEFORE | Rotates entities standing on or riding sub-levels. Body not read. |
| `entity\entity_rotations_and_riding\EntityRendererMixin` | `EntityRenderer` | `renderNameTag` at `EntityRenderDispatcher.cameraOrientation()` | Name tag orientation. |
| `entity\entities_stick_sublevels\EntityRenderDispatcherMixin` | `EntityRenderDispatcher` | `renderHitbox` TAIL | Debug hitbox. |
| `entity\entity_leashing\EntityRendererMixin` | `EntityRenderer` | `renderLeash` at `Entity.getRopeHoldPosition(F)` and `Entity.getEyePosition(F)` | Leash endpoints in world space. |
| `respawn_point\sleeping\LivingEntityRendererMixin` | `LivingEntityRenderer` | `render` at `LivingEntity.getBedOrientation()` | Sleeping pose on sub-level beds. |
| `conduit\ConduitRendererMixin` | `ConduitRenderer` | `render` at `PoseStack.mulPose(Quaternionf)` ordinal 5 | Conduit eye orientation. |
| `dynamic_directional_shading\AmbientOcclusionFaceMixin` | `ModelBlockRenderer.AmbientOcclusionFace` | `@WrapOperation calculate` at `BlockAndTintGetter.getShade(Direction, Z)` | Returns 1.0 while meshing a sub-level section. |
| `dynamic_directional_shading\ModelBlockRendererMixin` | `ModelBlockRenderer` | `@ModifyVariable putQuadData` HEAD (wraps the `VertexConsumer` in `SubLevelVertexConsumer`); `@WrapOperation renderModelFaceFlat` at `getShade` | Same for flat shading; unshaded quads get normal (0, 1, 0). |
| `dynamic_directional_shading\ModelBlockRendererCacheMixin` | `ModelBlockRenderer.Cache` | adds `sable$setOnSubLevel(boolean)`, `sable$getOnSubLevel()` | Thread-local flag "this mesh job is on a sub-level". |
| NF `dynamic_directional_shading\SectionCompilerMixin` | `SectionCompiler` | `compile(SectionPos, RenderChunkRegion, VertexSorting, SectionBufferBuilderPack, List)` HEAD and TAIL | Sets and clears that flag when the section is in a plot. |
| `plot\lighting\RenderChunkRegionMixin` | `RenderChunkRegion` | implements `SubLevelContainerHolder` | So the `BlockAndTintGetter` light overwrite can find the container. |
| `plot\lighting\ClientPacketListenerMixin` | `ClientPacketListener` | `@WrapOperation handleLevelChunkWithLight` at `ClientLevel.queueLightUpdate(Runnable)` | For plot chunks the light task runs immediately followed by `getLightEngine().runLightUpdates()`. |
| `camera\camera_zoom\CameraMixin` | `Camera` | `tick` HEAD; `setup` at `Camera.setPosition(DDD)` shift AFTER; `getMaxZoom` HEAD, RETURN and `@Redirect` at `Vec3.distanceToSqr` | Sub-level camera types and zoom. Body not read. |
| `camera\new_camera_types\GameRendererMixin` | `GameRenderer` | `renderLevel` at `Camera.setup(...)` shift BEFORE | Falls back to first person if the sub-level camera type is no longer valid. |
| `camera\new_camera_types\CameraTypeMixin`, `MinecraftMixin` | `CameraType`, `Minecraft` | `@Overwrite cycle()`; `handleKeybinds` at `Options.setCameraType` | Adds `SableCameraTypes.SUB_LEVEL_VIEW` and `SUB_LEVEL_VIEW_UNLOCKED`. |
| `camera\camera_rotation\GuiMixin`, `EntityMixin`, `CompassItemPropertyFunctionMixin` | `Gui`, `Entity`, `CompassItemPropertyFunction` | `renderCrosshair`; `calculateViewVector` RETURN; `@Overwrite getAngleFromEntityToPos` | View vector and HUD when the player is rotated with a sub-level. |
| NF `camera_rotation\CameraMixin` | `Camera` | `@Redirect setup` at `Camera.setRotation(FFF)` ordinal 1; `@WrapMethod setPosition(Vec3)`; `@Inject setRotation(FFF)` at `Quaternionf.rotationYXZ` shift AFTER | Camera position inside a plot is transformed by `renderPose()`; camera rotation is pre-multiplied by the riding sub-level orientation and `yRot`/`xRot` are rewritten. |
| `entity\entity_sublevel_collision\CameraMixin` | `Camera` | `@WrapOperation setup` at `Camera.setPosition(DDD)` | Camera follows an entity tracking a sub-level: old and new positions are taken into sub-level space with `lastPose`/`logicalPose`, lerped, then put back with `renderPose(partialTicks)`. |
| `entity\entity_swimming\CameraMixin`, `water_occlusion\CameraMixin` | `Camera` | `getFluidInCamera` RETURN | Fluid fog type with sub-level water and occlusion. |
| `water_occlusion\FogRendererMixin` | `FogRenderer` | `@WrapOperation` on `*` at `Camera.getFluidInCamera()` | Same for fog colour and setup. |
| `water_occlusion\GameRendererMixin` | `GameRenderer` | `render` HEAD | Updates the water occlusion manager. |
| `entity\entities_turn_with_sub_levels\GameRendererMixin` | `GameRenderer` | `renderLevel` HEAD | Turns the player view with the sub-level. Body not read. |
| `clip_overwrite\GameRendererMixin` | `GameRenderer` | `@Redirect filterHitResult` at `Vec3.closerThan`; `@Redirect pick(Entity, DDF)` at `Vec3.distanceToSqr` and `Entity.getEyePosition(F)`; `@WrapOperation renderLevel` at `GameRenderer.pick(F)` | Picking uses render poses (pushes a pose supplier around `pick`). |
| `config\GameRendererAccessor` | `GameRenderer` | accessor | Not read. |
| `stop_rain\LevelRenderMixin` | `LevelRenderer` | `@WrapOperation renderSnowAndRain` at `Level.getHeight(Heightmap.Types, II)`; `tickRain` at `LevelReader.getHeightmapPos` | Rain stops at sub-level roofs. |
| `particle\LevelRendererMixin` | `LevelRenderer` | `@Redirect addParticleInternal(ParticleOptions, ZZDDDDDD)` at `Vec3.distanceToSqr(DDD)` | Particle spawn distance with sub-levels. |
| `particle\ParticleEngineMixin` | `ParticleEngine` | `add` TAIL; `@WrapOperation` on `*` at `Particle.tick()`; `crack` at `TerrainParticle.setPower(F)` | Projects new particles out of plots; tracking. |
| `particle\ParticleMixin` | `Particle` | `<init>(ClientLevel, DDDDDD)`; `@WrapMethod move`; `getLightColor` HEAD cancellable | See section 5. |
| `particle\TerrainParticleMixin`, `FlameParticleMixin`, `SuspendedParticleMixin`, `BlockMarkerMixin`, `ClientLevelMixin` | particle classes, `ClientLevel` | `getLightColor` redirect; `@WrapMethod move`; `animateTick` TAIL | Particle details. |
| `loaded_chunk_debug\ChunkBorderRendererMixin` | `ChunkBorderRenderer` | `render` HEAD cancellable | Debug. |
| `sky_light_shadow\LevelRendererMixin` | `LevelRenderer` | empty class | No injections. |
| `compatibility\iris\ExtendedShaderMixin` | Iris `ExtendedShader` | adds `sable$refreshModelMatrices()` | Section 8. |

Sable has no mixin into `SectionOcclusionGraph`, `Frustum`, `LightTexture`, `SectionRenderDispatcher` (the outer class) or any light engine class on the client.

## 3. Lighting on sub-levels

| File | Class | Member | Finding |
|---|---|---|---|
| `S\sublevel\plot\ClientLevelPlot.java` | `ClientLevelPlot` | `getLightEngine()` | Block light and sky light for sub-level blocks are stored in the ordinary client `LevelLightEngine` at plot coordinates. Meshing reads them like any other chunk. |
| `S\mixin\plot\lighting\BlockAndTintGetterMixin.java` | mixin into `BlockAndTintGetter` | `@Overwrite getBrightness(LightLayer, BlockPos)`, `@Overwrite getRawBrightness(BlockPos, int)` | Swaps to a per-plot light engine only when the container's level is a `ServerLevel`. On the client this is the vanilla behaviour. |
| `S\sublevel\ClientSubLevel.java` | `ClientSubLevel` | `computeSubLevelSkyLight(Pose3dc)` | Plot sky light is "as if in the plot" (open sky above, shadowed only by the ship's own blocks). The world's influence is one scalar: for small sub-levels (bounding volume < 9) the world sky light at the pose position (also tried one block up and down); otherwise the maximum of the world sky light at the centre and four XZ corners of the world AABB, at `center.y + 0.1`. Recomputed in `tick()`. |
| same | same | `scaleLightColor(int)`, `scaleSkyLight(int)` | Multiply the sky component of a packed light by `scale / 15`. |
| `S\sublevel\render\vanilla\VanillaChunkedSubLevelRenderData.java` | | `renderChunkedSubLevel` | Uploads uniform `SableSkyLightScale = getLatestSkyLightScale() / 15`. |
| `S\render\dynamic_shade\SableDynamicDirectionalShadingPreProcessor.java` | Veil `ShaderPreProcessor` | `modify(Context, GlslTree)` | Active when `SableClientConfig.SUB_LEVEL_DYNAMIC_SHADING` (`sub_level_dynamic_shading`, default true). For the vertex shader of every `rendertype_<chunk layer>`: includes `veil:light`; adds `uniform float SableEnableNormalLighting`, `uniform float SableSkyLightScale`, and `uniform mat3 NormalMat` if missing; appends `vertexColor.rgb *= mix(vec3(1.0), vec3(block_brightness(inverse(NormalMat) * (ModelViewMat * vec4(Normal, 0.0)).xyz)), SableEnableNormalLighting);`; replaces the `vertexColor = Color * minecraft_sample_lightmap(...)` statement with `vertexColor = Color * minecraft_sample_lightmap(Sampler2, ivec2(UV2 * vec2(1.0, SableSkyLightScale)));`. |
| `S\render\dynamic_shade\SubLevelVertexConsumer.java` | `SubLevelVertexConsumer` | `putBulkData`, `setNormal` | Quads with `isShade() == false` get normal (0, 1, 0) so the shader gives them full brightness. |
| `S\render\sky_light_shadow\SableDynamicSkyLightShadowPreProcessor.java` | Veil `ShaderPreProcessor` | `modify` | Active when `sub_level_skylight_shadows` (default false). Adds `SableShadowSampler`, `SableShadowVolumeSize`, `SableShadowsEnabled`, `SableShadowOrigin` to chunk vertex shaders and darkens world sky light under sub-levels using a top-down depth map. |
| `S\render\sky_light_shadow\SableSkyLightShadows.java` | `SableSkyLightShadows` | `renderShadowMap(Stage, LevelRenderer, BufferSource, MatrixStack, Matrix4fc, Matrix4fc, int, DeltaTracker, Camera, Frustum)` | Registered with `VeilEventPlatform.INSTANCE.onVeilRenderLevelStage` in `S\SableClient.java`. At `Stage.AFTER_LEVEL` renders an orthographic top-down pass (128 block half-extent, camera + 64 Y) with `VeilLevelPerspectiveRenderer.render(...)` into framebuffer `sable:sub_level_shadow`. `bindShadowMapTexture(ShaderInstance)` has no caller in Sable. |
| `S\render\water_occlusion\WaterOcclusionRenderer.java` | `WaterOcclusionRenderer` | `preRenderTranslucent(Matrix4f, Matrix4f)`, `setupTranslucentShader(ShaderInstance)` | Active when `sub_level_water_occlusion` (default true). Renders occlusion volumes into two window-sized `AdvancedFbo`s (`closeBuffer`, `farBuffer`) with the position shader, then binds their depth textures to the translucent chunk shader as `SableCloseSampler` and `SableFarSampler`, with uniforms `SableWaterOcclusionEnabled` and `ScreenSize`. The GLSL is added by `SableWaterOcclusionPreProcessor` (body not read). |
| `S\sublevel\render\fancy\FancySubLevelShaderProcessor.java` | Veil `ShaderPreProcessor` | `modify` | Includes `sable:fancy_sublevel_vertex`; only relevant to the unused fancy renderer. Body mostly not read. |

Normal transformation: chunk-layer shaders get the sub-level rotation through `ModelViewMat` only. Sable does not upload a separate normal matrix for vanilla shaders (it adds a `NormalMat` uniform declaration and relies on Veil to feed it; with Iris it recomputes `normalMatrix` and `modelViewInverse` from the new model-view, section 8). Mesh normals stay in plot space (axis aligned).

Sable asset files (all under `SR\assets\`):

- `sable\pinwheel\shaders\include\fancy_sublevel_vertex.glsl` (the only Veil asset; there is no `pinwheel/shader_modifiers`, no `pinwheel/framebuffers`, no `pinwheel/post` folder).
- `flywheel\flywheel\internal\api_impl.frag`, `api_impl.glsl`, `common.vert`, `indirect\main.vert`, `indirect\matrices.glsl`, `instancing\main.vert`, `light_lut.glsl`, `flywheel\flywheel\light\flat.glsl`, `smooth.glsl`, `smooth_when_embedded.glsl`, and `flywheel\explanation.md`. These override Flywheel's own shaders (section 4).

All Sable changes to vanilla shaders are made in code through Veil `ShaderPreProcessor`s registered in `SableClient.init()` with `VeilEventPlatform.INSTANCE.onVeilAddShaderProcessors`: `SableDynamicDirectionalShadingPreProcessor`, `SableDynamicSkyLightShadowPreProcessor`, `SableWaterOcclusionPreProcessor`, `FancySubLevelShaderProcessor`.

## 4. Block entities, entities and Flywheel visuals

### 4.1 Block entity renderers

| File | Class | Member | Finding |
|---|---|---|---|
| `S\sublevel\render\dispatcher\VanillaSubLevelRenderDispatcher.java` | | `renderBlockEntities(...)` | For each sub-level: `PoseStack` = `data.getTransformation(camX, camY, camZ)`; then for every `RenderSection` in `allRenderSections()` takes `renderSection.getCompiled().getRenderableBlockEntities()` and renders each with camera position `-chunkOffset` = `rotationPoint`. Also sets `BlockEntityRenderDispatcherExtension.sable$setCameraPosition(...)` to the camera position in plot space. The block entity list therefore comes from the vanilla compiled section. |
| `S\mixinhelpers\sublevel_render\vanilla\VanillaSubLevelBlockEntityRenderer.java` | `VanillaSubLevelBlockEntityRenderer implements SubLevelRenderDispatcher.BlockEntityRenderer` | `renderSingleBE(BlockEntity, PoseStack, float, double, double, double)` | `poseStack.translate(pos - camera)` then `blockEntityRenderDispatcher.render(blockEntity, partialTick, poseStack, source)` with `renderBuffers.bufferSource()`; wraps the buffer for crumbling using `LevelRenderer.destructionProgress`. |
| `S\mixin\sublevel_render\BlockEntityRenderDispatcherMixin.java` | | `sable$getLightColor` | Block entity light = `LevelRenderer.getLightColor` at the plot position, sky part scaled by `scaleLightColor`. |

Result: a `BlockEntityRenderer` on a sub-level receives a `PoseStack` already containing camera-relative translation, sub-level rotation and scale, then the block-local translation. Renderers draw in block-local space as usual. Block entities render in the vanilla block entity phase of `renderLevel`, through `RenderBuffers.bufferSource()`.

### 4.2 Flywheel

| File | Class | Member | Finding |
|---|---|---|---|
| `S\neoforge\mixin\compatibility\flywheel\BlockEntityStorageMixin.java` | mixin into Flywheel `BlockEntityStorage` | `@WrapOperation createRaw(...)` at `BlockEntityVisualizer.createVisual(...)` | For a block entity on a sub-level the visual is created with a `VisualEmbedding` instead of the root context: `visualizationContext.createEmbedding(subLevel.getPlot().getCenterBlock())`. One embedding per sub-level, kept in `sable$subLevelEmbeddings`. |
| same | same | `sable$updateEmbeddingTransforms(VisualizationContext, ClientSubLevel, VisualEmbedding)` | Each frame: `embedding.transforms(pose, normal)` where pose = `translate(renderPose.position - renderOrigin) * rotate(orientation) * translate(-(rotationPoint - embedding.renderOrigin))`. Uses `subLevel.renderPose()`. Also passes a "scene matrix", lighting scene id and `skyLightScale / 15` to the embedding. |
| same | same | `sable$preFlywheelFrame()` | Removes embeddings of removed sub-levels (`manager.blockEntities().queueRemove(be)`, `embedding.delete()`); calls `updateLight(0)` on `LightUpdatedVisual`s when the sky-light scale changes. |
| `S\neoforge\mixin\compatibility\flywheel\RenderDispatcherImplMixin.java` | mixin into `VisualizationManagerImpl$RenderDispatcherImpl` | `onStartLevelRender(RenderContext)` HEAD | Calls `FlywheelCompatNeoForge.preVisualizationFrame(level, partialTick)` and `sable$preFlywheelFrame()`. This is the per-frame driver; it runs from Flywheel's own level-render hook. |
| `S\neoforge\mixin\compatibility\flywheel\VisualManagerImplMixin.java` | mixin into `VisualManagerImpl` | `framePlan` HEAD | Captures the `VisualizationContext`. |
| `S\neoforge\mixin\compatibility\flywheel\EngineImplMixin.java` | mixin into `EngineImpl` | `<init>` TAIL | Replaces `lightStorage` with `SableFlywheelLightStorage`, which keys light sections by (scene id, section) so each sub-level has its own lighting "scene". |
| `S\neoforge\mixin\compatibility\flywheel\EmbeddedEnvironmentMixin.java` | mixin into `EmbeddedEnvironment` | `setupDraw(GlProgram)` TAIL; `flush(long)` TAIL | Uploads `_flw_lightingSceneUniform`, `_flw_lightingSkyLightScaleUniform`, `_flw_lightingSceneMatrixUniform`; writes sky scale, scene id and scene matrix into the matrix buffer at offsets 112, 116, 128. |
| `EnvironmentStorageMixin`, `MatrixBufferMixin` (same folder) | `EnvironmentStorage`, `MatrixBuffer` | `<init>` `@ModifyArg` | Per-environment record size raised to 192 bytes. |
| `AbstractBlockEntityVisualMixin` (same folder) | `AbstractBlockEntityVisual` | `@Redirect relight(BlockPos, FlatLit[])` at `LevelRenderer.getLightColor` | Flat-lit visuals use scaled sky light. |
| `SR\assets\flywheel\flywheel\light\smooth_when_embedded.glsl` | | `flw_shaderLight()` | Uses `flw_vertexLightingSceneId`, `flw_light(scene, ...)` and multiplies `flw_fragLight.y` by `flw_skyLightScale`. Sable replaces Flywheel shader sources wholesale (`explanation.md` says so). |

Consequence: Flywheel visuals on sub-levels are placed by Flywheel itself with Sable's embedding transform. They do not depend on Sable's terrain dispatcher. They depend on Flywheel's own render hooks continuing to run and on Flywheel's shaders (Sable's patched versions).

### 4.3 Create contraptions on a sub-level

| File | Class | Member | Finding |
|---|---|---|---|
| `S\neoforge\mixin\compatibility\create\contraptions\ContraptionVisualMixin.java` | mixin into Create `ContraptionVisual` | `setEmbeddingMatrices(float)` HEAD, cancellable | If the contraption entity's chunk is in a plot and `FlywheelCompatNeoForge.getInfo(plotCoord)` exists: entity position lerped (`xo..getX()`), transformed by the cached `renderPose`, minus `renderOrigin()`; `contraptionMatrix` = translate, rotate by sub-level orientation, then `entity.applyLocalTransforms(...)`; `embedding.transforms(...)`; lighting scene info set. |
| `S\neoforge\compatibility\flywheel\FlywheelCompatNeoForge.java` | `FlywheelCompatNeoForge` | `preVisualizationFrame(Level, float)`, `getInfo(long)`, `createRenderInfo(Level, SubLevel)`, class `SubLevelFlwRenderState { sceneID, renderPose, subLevelID, latestSkyLightScale, centerChunk }` | Per-frame cache of `renderPose(partialTicks)` per plot, keyed by plot-grid coordinate. |
| `...\contraptions\VisualizationEventHandlerMixin.java` | mixin into Flywheel `VisualizationEventHandler` | `onEntityJoinLevel` TAIL | Creates that cache entry when an entity joins inside a plot. |
| `S\mixin\entity\entity_rendering\LevelRendererMixin.java` | | `renderEntityOnSubLevel`, `renderEntity` | Non-Flywheel path: for an entity whose position is in a plot, the render position is `renderPose(partialTick).transformPosition(pos)` and the `PoseStack` gets `rotateAround(pose.orientation(), x, y, z)`. A contraption entity rendered by `ContraptionEntityRenderer` gets this like any entity. |
| `...\contraptions\ContraptionControlsRendererMixin.java`, `ContraptionHandlerClientMixin.java`, `AbstractContraptionEntityMixin.java`, `ContraptionColliderMixin.java` | | | Controls rendering, ray tracing and collision fixes. Annotations read, bodies not read. |

### 4.4 Entities

| File | Member | Finding |
|---|---|---|
| `S\mixin\entity\entity_rendering\LevelRendererMixin.java` | `renderEntityOnSubLevel` | Entity inside a plot: transformed by `renderPose(partialTick)`. Entity in the world that tracks a sub-level (standing on it) and is not a passenger: old position through `lastPose` inverse, new through `logicalPose` inverse, lerp in sub-level space, then `renderPose(partialTick).transformPosition`. This removes jitter relative to the deck. |
| `S\mixin\entity\entity_rendering\EntityRendererMixin.java` | `getPackedLightCoords`, `sable$getSubLevelAccountedSkyLight`, `sable$getSubLevelAccountedBlockLight` | Entity light: block light = max of world and nearby sub-levels' plot block light at the probe position; sky light = min of world and scaled plot sky light when there is sub-level geometry above the probe. |
| same | `sable$shouldRender` | Frustum test in world space for entities in plots or tracking sub-levels. |

## 5. Other world-space mappings

| Topic | File | Member | Finding |
|---|---|---|---|
| Plot to world, default pose | `S\ActiveSableCompanion.java` | `Vector3d projectOutOfSubLevel(Level level, Vector3dc pos, Vector3d dest)`, `Vec3 projectOutOfSubLevel(Level, Position)` | If `pos` is in a plot, transforms by `extension.sable$getPose(subLevel)` when the level is a `LevelPoseProviderExtension`, else `logicalPose()`. Returns the input unchanged when not in a plot. |
| Pose supplier stack | `S\mixin\clip_overwrite\ClientLevelMixin.java`, `S\mixinterface\clip_overwrite\LevelPoseProviderExtension.java` | `sable$pushPoseSupplier(Function<SubLevel, Pose3dc>)`, `sable$popPoseSupplier()`, `sable$getPose(SubLevel)` | `ClientLevel` holds a stack; the default entry is `logicalPose()`. Render-time code pushes `renderPose(pt)` around picking and camera zoom. Not thread-safe (plain `ObjectArrayList`). |
| Sub-level lookup | `S\ActiveSableCompanion.java` | `SubLevel getContaining(Level, int chunkX, int chunkZ)` and overloads; `ClientSubLevel getContainingClient(...)` overloads | Array lookup by plot index. `getContainingClient(...)` uses `Minecraft.getInstance().level` through the companion default methods. |
| Intersection query | same | `Iterable<SubLevel> getAllIntersecting(Level, BoundingBox3dc)` | Client: linear filter over `allSubLevels` by `boundingBox().intersects`. |
| Distances | same | `distanceSquaredWithSubLevels(...)`, `rectilinearDistanceWithSubLevels(...)` | Bodies not read. |
| Eye position | same | `Vec3 getEyePositionInterpolated(Entity, float)` | For an entity tracking or riding a client sub-level: lerp in sub-level space, then `renderPose(partialTicks)`. |
| World to plot | `C\math\Pose3dc.java` | `transformPositionInverse`, `transformNormalInverse` | No `Sable.HELPER` wrapper; use the pose. |
| `SubLevelHelper` | `S\api\SubLevelHelper.java` | `pushEntityLocal(SubLevel, Entity)`, `popEntityLocal(SubLevel, Entity)`, `pushEntityLocal(SubLevel, Entity, Anchor)`, `popEntityLocal(SubLevel, Entity, Anchor)`, `getVelocityRelativeToAir(Level, Vector3dc, Vector3d)`, `registerWindProvider(BiFunction<Vector3dc, Level, Vector3dc>)`, `getLoadingDependencyChain(ServerSubLevel)`, `getConnectedChain(SubLevel)` | Signatures only; no coordinate conversion helpers here. |
| Camera | section 2.4 | `Camera` mixins | `Camera.getPosition()` is always a world position. Camera orientation includes the sub-level's rotation when riding, so the view matrix can have roll. |
| Raycasts | `S\mixin\clip_overwrite\BlockGetterMixin.java` (priority 1100) | `@Overwrite default BlockHitResult clip(ClipContext)` | Level raycasts include sub-levels. `ClipContextMixin` adds `sable$setIgnoredSubLevel`, `sable$setSubLevelIgnoring`, `sable$setIgnoreMainLevel`, `sable$setDoNotProject`. `HitResultMixin` overwrites `distanceTo(Entity)`. Body of `clip` not read: whether hit positions are returned in plot or world space is unverified. |
| Particles | `S\mixin\particle\ParticleMixin.java` | `sable$initialKickOut()`, `sable$moveWithSubLevels`, `sable$checkSubLevelLightColor`, `sable$getTrackingSubLevel()` | Particles spawned at plot coordinates are moved to world space (`logicalPose().transformPosition`) and remember a tracking sub-level; `move` carries them with the sub-level between `lastPose` and `logicalPose`. Particles live and render in world space. Light is sampled from both the world and the plot. |
| Sounds | `S\mixin\sublevel_sounds\SoundEngineMixin.java`, `ClientLevelMixin.java`, `AbstractSoundInstanceMixin.java`, NF `sound\MovingSoundInstanceDelegateMixin.java` | `play`, `stop`, `tickNonPaused`; `playSound` distance | Sound instances at plot positions are wrapped and repositioned. Annotations only; bodies not read. |

## 6. Lifecycle

| Event | File | Member | Finding |
|---|---|---|---|
| Container created | `S\mixin\plot\container\ClientLevelMixin.java`; `S\neoforge\platform\SableEventPublishPlatformImpl.java`; `S\neoforge\event\ForgeSableSubLevelContainerReadyEvent.java` | `sable$createPlotContainer()` | Posts `ForgeSableSubLevelContainerReadyEvent(Level level, SubLevelContainer container)` on `NeoForge.EVENT_BUS` (getters `getLevel()`, `getContainer()`). Fires during `ClientLevel` field initialisation, so the level is only partly constructed. This is the place to call `container.addObserver(...)`. |
| Observer | `S\api\sublevel\SubLevelObserver.java` | `default void onSubLevelAdded(SubLevel)`, `default void onSubLevelRemoved(SubLevel, SubLevelRemovalReason)`, `default void tick(SubLevelContainer)` | The only public lifecycle interface. `onSubLevelAdded` fires inside `allocateSubLevel`, before bounds and chunks exist. `onSubLevelRemoved` fires before `subLevel.onRemove()`. `tick` fires after all sub-levels ticked. |
| Sub-level appears | `S\network\packets\tcp\ClientboundStartTrackingSubLevelPacket.java` | `handle(PacketContext)` | `clientContainer.allocateSubLevel(uuid, plotX, plotZ, new Pose3d(lastPose))`, seeds two snapshots (`gameTick - 1`, `gameTick`), `getPlot().setBoundingBox(bounds)`, `forceUpdateBounds()`, `updateRenderData()`, name. |
| Plot chunks arrive | `S\mixin\plot\ClientChunkCacheMixin.java` | `replaceWithPacketData` | Normal chunk packets. Then `level.onChunkLoaded`, `getLightEngine().setLightEnabled(chunkPos, true)`, and `ChunkEvent.Load(chunk, false)` on the NeoForge bus (`SableChunkEventPlatformImpl.onClientChunkPacketReplaced`). |
| All chunks sent | `S\network\packets\tcp\ClientboundFinalizeSubLevelPacket.java` | `handle` | `setFinalized()` then `updateRenderData()` (render data recreated). `isFinalized()` is the readiness flag. When the server sends it was not read. |
| Bounds change | `S\network\packets\tcp\ClientboundChangeBoundsSubLevelPacket.java` | `handle` | `plot.setBoundingBox(bounds)`; if changed, `subLevel.onPlotBoundsChanged()` which is `renderData = SubLevelRenderDispatcher.get().resize(this, renderData)`. No observer callback. |
| Block change | `S\mixin\sublevel_render\impl\vanilla\ViewAreaMixin.java` | `setDirty` | Via the vanilla dirty path into `SubLevelRenderData.setDirty(sectionX, sectionY, sectionZ, playerChanged)`. `LevelPlot.onBlockChange(BlockPos, BlockState)` is also called from `S\mixin\plot\LevelChunkMixin.java` on every `LevelChunk.setBlockState` in a plot (both sides). |
| Split | `S\network\packets\tcp\ClientboundRecentlySplitSubLevelPacket.java`; `ClientSubLevel.wasSplitFrom(ClientSableInterpolationState, ClientSubLevel, Pose3dc)` | `handle` | A split piece is a new sub-level (normal start-tracking), then its interpolator is back-filled from the parent's snapshots so it does not pop. |
| Stop moving | `ClientboundStopMovingSubLevelPacket.java` | `handle` | `receiveServerMovementStop()`: interpolator stops extrapolating. |
| Sub-level disappears | `ClientboundStopTrackingSubLevelPacket.java`; `SubLevelContainer.removeSubLevel(int, int, SubLevelRemovalReason)`; `ClientSubLevel.onRemove()`; `ClientLevelPlot.onRemoveChunkHolder` | `handle` | Observers notified, then `onRemove()`: frees the lighting scene id, `plot.onRemove()` (`chunk.setLoaded(false)` and `ClientLevel.unload(chunk)` per chunk), `markRemoved()`, `renderData.close()`. |
| Pose updates | `S\network\packets\ClientboundSableSnapshotDualPacket.java`, `ClientboundSableSnapshotInfoDualPacket.java`; `S\sublevel\system\SubLevelTrackingSystem.java` | `handleClient`, `receiveSnapshot`, `receiveInfo` | Server builds entries `(plotCoordinate, pose, linearVelocity, angularVelocity)` in `SubLevelTrackingSystem.tick(SubLevelContainer)` (a `SubLevelObserver`, so once per server container tick) and increments `interpolationTick` per send. Sent over UDP when available (`attempt_udp_networking`, default true), else TCP custom payload. UDP packets are queued to `SableClient.NETWORK_EVENT_LOOP` and run on the client thread in `Minecraft.tick`. Whether sends are throttled below once per tick was not read. |
| Dimension change, disconnect | `S\mixin\plot\container\ClientLevelMixin.java` | field initialiser | A new `ClientLevel` gets a new, empty container and a new ready event. No code was found that removes sub-levels or closes their `SubLevelRenderData` when the old level is discarded. `SubLevelRenderer.free()` has no caller other than the path inside `setImpl`. The static dispatcher survives level changes. |
| Renderer switch | `S\SableClientConfig.java` | `onUpdate` | `SubLevelRenderer.setImpl(SELECTED_RENDERER.get())` on the client thread; frees the dispatcher and calls `updateRenderData()` on every sub-level. |
| Resource reload, `allChanged` | `S\mixin\sublevel_render\LevelRendererMixin.java` | `sable$allChanged` | `dispatcher.rebuild(allSubLevels)`. |

Public hooks for a third party: `ForgeSableSubLevelContainerReadyEvent`, `SubLevelContainer.addObserver(SubLevelObserver)`, NeoForge `ChunkEvent.Load` for plot chunks, and polling (`getAllSubLevels()`, `getPlot().getBoundingBox()`, `isFinalized()`, `isRemoved()`).

Needs a mixin (no public hook): bounds changes (`ClientSubLevel.onPlotBoundsChanged()`), render-data recreation (`ClientSubLevel.updateRenderData()`), block dirty marks (`ViewArea.setDirty(IIIZ)`, where Sable cancels at HEAD), level teardown, merge. All of these are delivered for free to a custom `SubLevelRenderDispatcher` / `SubLevelRenderData` (section 9).

## 7. Aeronautics, Simulated and Offroad (1.3.2)

Read by a delegated researcher; paths are under `A\`, `SIM\`, `OFF\`. None of the three declares its own terrain renderer; all rely on Sable's.

### 7.1 Things that draw outside normal block, block entity and entity paths

| Mod | File | Class / member | Finding |
|---|---|---|---|
| Aeronautics | `A\dev\eriksonn\aeronautics\index\client\AeroRenderTypes.java` | `levitite()`, `levititeGhosts()` | Two extra chunk render types, `aeronautics:levitite` and `aeronautics:levitite_ghosts` (`DefaultVertexFormat.BLOCK`, built with `VeilRenderBridge` and `patchState(4)`: a tessellation shader `aeronautics:levitite/levitite`). Registered as chunk layers through `ChunkRenderTypeSetAccessor` (rewrites NeoForge `ChunkRenderTypeSet` lists), `ItemBlockRenderTypes.setRenderLayer(LEVITITE / PEARLESCENT_LEVITITE, ChunkRenderTypeSet.of(SOLID, levitite(), levititeGhosts()))` and `VeilEventPlatform.onVeilRegisterBlockLayers`. |
| Aeronautics | `A\dev\eriksonn\aeronautics\mixin\render\vanilla\LevelRendererMixin.java` (priority 990) | `LevelRenderer.renderSectionLayer` at `ShaderInstance.apply()` shift AFTER, and TAIL | Sets levitite uniforms for the world pass; skips the ghost layer in the world. |
| Aeronautics | `A\dev\eriksonn\aeronautics\mixin\levitite\VanillaChunkedSubLevelRenderDataMixin.java` | `@WrapMethod` on Sable `VanillaChunkedSubLevelRenderData.renderChunkedSubLevel(RenderType, ShaderInstance, Matrix4f, double, double, double)` | Per-sub-level levitite uniforms (`LevititeShaderManager.prepareShaderForSublevel`); ghost layer drawn twice with depth test off. Depends on Sable's vanilla render data class being the one that draws. |
| Aeronautics | `A\dev\eriksonn\aeronautics\content\blocks\hot_air\balloon\effect\ClientBalloonEffectRenderer.java` | `onRenderLevelStage(Stage, Matrix4fc, Matrix4fc, int)` via `VeilEventPlatform.onVeilRenderLevelStage` | At `Stage.AFTER_SOLID_BLOCKS`: renders balloon interiors (`HeatedCulledRenderRegion`, a static `VertexBuffer` in plot-local space, posed with `renderPose()`) into its own `AdvancedFbo` with shader `aeronautics:hot_air_overlay`, then runs post pipeline `aeronautics:soft_light`, which samples `minecraft:main` colour and depth. |
| Aeronautics | `A\dev\eriksonn\aeronautics\content\blocks\hot_air\hot_air_burner\HotAirBurnerRenderer.java` | `renderFlame(PoseStack)` | Immediate draw inside a BER: `Tesselator` + `BufferUploader.drawWithShader` with Veil shader `aeronautics:burner_flame`; toggles depth test and cull directly and leaves depth test disabled. |
| Aeronautics | `A\dev\eriksonn\aeronautics\mixin\render\sodium\*`, `render\iris\WorldRenderingPhaseMixin.java` | | Levitite support for Sodium (`SodiumWorldRenderer.drawChunkLayer`, `DefaultMaterials.forRenderLayer`) and Iris (`WorldRenderingPhase.fromTerrainRenderType` maps both layers to `NONE`). |
| Simulated | `SIM\dev\simulated_team\simulated\content\end_sea\EndSeaFadeTransformer.java` | Veil `ShaderPreProcessor` | Injects into every `rendertype_<chunk layer>` vertex shader: `uniform float EndSeaCameraY`, `uniform mat3 NormalMat` if missing, and a `vertexColor.rgb` mix. |
| Simulated | `SIM\dev\simulated_team\simulated\util\SimpleSubLevelGroupRenderer.java` | `renderGroup(...)`, `renderChain(...)` | Off-screen sub-level rendering into a Veil FBO for the diagram screen and the End Sea shadow map. Calls `SubLevelRenderDispatcher.get().renderSectionLayer(...)` per chunk layer (line 131), checks `instanceof VanillaSingleSubLevelRenderData` (line 146), calls `SubLevelRenderDispatcher.get().renderBlockEntities(...)` (line 184). |
| Simulated | `SIM\...\mixin\diagram\VanillaSubLevelRenderDispatcherMixin.java`, `mixin\end_sea\VanillaSubLevelRenderDispatcherMixin.java` | mixins into Sable `VanillaSubLevelRenderDispatcher` (`renderSectionLayer`, static `setupDynamicEffects(ShaderInstance, boolean, boolean)`) | Diagram and End Sea uniforms. |
| Simulated | `SIM\...\mixin\end_sea\LevelRendererMixin.java`; `content\end_sea\EndSeaRenderer.java`, `EndSeaShadowRenderer.java` | `LevelRenderer.renderLevel` at `renderDebug(...)`; Veil stage `AFTER_LEVEL` | End Sea layers: immediate `Tesselator` draws with shader `simulated:end_sea`; shadow map into `simulated:end_sea_shadows` plus post `simulated:spread_end_sea`. Only when the dimension has End Sea physics data. |
| Simulated | `SIM\...\mixin\diagram\LightTextureMixin.java` | adds `simulated$makeDiagramLightTexture(float)` to `LightTexture` | Overwrites the lightmap during off-screen renders. |
| Simulated | `SIM\...\neoforge\mixin\diagram\VisualizationManagerImplMixin.java` | Flywheel `VisualizationManagerImpl.supportsVisualization` HEAD cancellable | Forces BER fallbacks while a diagram is drawn. |
| Simulated | `SIM\...\content\physics_staff\PhysicsStaffRenderHandler.java` | Veil stage `AFTER_TRANSLUCENT_BLOCKS` | Beams, lock billboards, Create `Outliner` selections. |
| Simulated | `SIM\dev\simulated_team\simulated\index\SimRenderTypes.java` | `laser()`, `lens()`, `rope()`, `spring(ResourceLocation)`, `lock()`, `staffOverlay()` | Custom render types with Veil shaders; fixed buffers registered at Veil stages `AFTER_PARTICLES`, `AFTER_TRANSLUCENT_BLOCKS`, `AFTER_LEVEL`. |
| Offroad | `OFF\dev\ryanhcode\offroad\mixin\client\multimining_destruction_progress\LevelRenderMixin.java` | `LevelRenderer.removeProgress` wrap; writes `destructionProgress` | Borehead break overlays are injected straight into `LevelRenderer.destructionProgress`. |

### 7.2 Renderers

All geometry below is block-local through the BER `PoseStack` or Flywheel `getVisualPosition()`, so it follows the sub-level through section 4. The standard pattern is Create `SuperByteBuffer` from `CachedBuffers.partial(...)` into `RenderType.solid()`, `cutout()`, `cutoutMipped()` or `translucent()`, with Flywheel visuals using `InstanceTypes.ORIENTED` / `TRANSFORMED` and Create `AllInstanceTypes.ROTATING`.

| Mod | Block entity | BER | Flywheel visual | Note |
|---|---|---|---|---|
| Aeronautics | propeller bearing | `PropellerBearingRenderer` | `PropellerBearingVisual` | Blades are a Create contraption entity (`ContraptionVisual` / `ContraptionEntityRenderer`). |
| Aeronautics | gyroscopic propeller bearing | `GyroscopicPropellerBearingRenderer` | `GyroscopicPropellerBearingVisual` | |
| Aeronautics | andesite, wooden propeller | `AndesitePropellerRenderer`, `WoodenPropellerRenderer` | `AndesitePropellerVisual`, `WoodenPropellerVisual` | BER only as fallback. |
| Aeronautics | smart propeller | `SmartPropellerRenderer` | none | Always BER. |
| Aeronautics | steam vent, adjustable burner, mounted potato cannon | `SteamVentRenderer`, `HotAirBurnerRenderer`, `MountedPotatoCannonRenderer` | `MountedPotatoCannonVisual` (cog only) | Burner flame is an immediate draw (7.1). |
| Simulated | rope winch, rope connector | `RopeWinchRenderer`, `RopeConnectorRenderer` -> `RopeStrandRenderer.render(...)` | none | Rope points are world-space; converted into the owner's local space with `renderPose().transformPositionInverse`. Segments are SBBs into `RenderType.solid()`. `shouldRenderOffScreen` is true. |
| Simulated | spring, merging glue | `SpringRenderer`, `MergingGlueRenderer` | none | Connect two sub-levels: other end via partner `renderPose().transformPosition`, back into own space. Raw quads into `SimRenderTypes.spring(...)` / `RenderType.entityCutout(...)`. |
| Simulated | lasers | `AbstractLaserRenderer`, `LaserPointerRenderer` | none | Raw quads into `SimRenderTypes.laser()`; view distance 256. |
| Simulated | launched plunger (entity) | `LaunchedPlungerEntityRenderer.renderRope(...)` | none | Writes camera-relative vertices without applying the `PoseStack`; assumes the active model-view is camera rotation only. |
| Simulated | others (steering wheel, swivel bearing, sensors, throttle lever, etc.) | see `SIM\...\index\SimBlockEntityTypes.java` | several | Standard pattern. |
| Offroad | wheel mount | `WheelMountRenderer` | none | Always BER; suspension, steering and spin are block-local; `getViewDistance()` 512. |
| Offroad | borehead bearing, rockcutting wheel | `BoreheadBearingRenderer`, `RockCuttingWheelRenderer` | `BoreheadBearingVisual`, `RockCuttingWheelActorVisual` | Borehead is a Create contraption entity. |

### 7.3 Blocks that are not a plain baked model in one vanilla layer

- `aeronautics:levitite`, `pearlescent_levitite`: meshed into SOLID plus the two custom layers; Create connected textures (`SimpleCTBehaviour`, `AllCTTypes.OMNIDIRECTIONAL`), so the model needs `ModelData`; tagged `SableTags.ALWAYS_CHUNK_RENDERING`; light level 10.
- `aeronautics:levitite_blend`: a fluid.
- `simulated` `PairedDockingConnectorBlock.getRenderShape` returns `RenderShape.INVISIBLE`.
- Offroad: nothing special.

### 7.4 Idiomatic pose use in these mods

Rendering code calls `Sable.HELPER.getContainingClient(pos or blockEntity)` then `renderPose()` or `renderPose(pt)` and the `transformPosition` / `transformPositionInverse` / `transformNormal` family. Counted across the three mods: `.logicalPose()` 103 uses (mostly tick logic), `.renderPose(` 24, `.lastPose()` 4. They use only `dev.ryanhcode.sable.companion.math.*` from the companion, and Sable's own classes for everything else.

## 8. Compatibility code inside Sable

| Mod | File | Finding |
|---|---|---|
| Sodium | `SR\META-INF\neoforge.mods.toml` | Sodium below `0.8.12-alpha.2+mc1.21.1` is declared incompatible. |
| Sodium | `S\mixin\AbstractSableMixinPlugin.java`; `S\sublevel\render\SubLevelRenderer.java`; `S\sublevel\render\dispatcher\ReachAroundSubLevelRenderDispatcher.java`; `S\mixin\sublevel_render\impl\sodium\*` | Detected with Veil's `SodiumCompat.isLoaded()`. Sable keeps using vanilla section meshing for sub-levels through a private vanilla `SectionRenderDispatcher`, and draws them at the TAIL of `SodiumWorldRenderer.drawChunkLayer(RenderType, ChunkRenderMatrices, double, double, double)` with the vanilla render type's own state and shader (`renderType.setupRenderState()`, `RenderSystem.getShader()`). Dirty marks come from `scheduleRebuildForChunk(IIIZ)V`. What this shows: Sable expects an alternative terrain renderer to (1) ignore plot chunks, (2) give it a per-layer draw hook where it can bind a vanilla `ShaderInstance` and draw vanilla `VertexBuffer`s into the current framebuffer, (3) forward section dirty marks. |
| Sodium Extras | `S\neoforge\mixin\compatibility\sodiumextras\EmbyToolsMixin.java` | Mixin into `EmbyTools`. Body not read. |
| Embeddium | none | No reference found (case-insensitive search for `embeddium` in Sable sources). |
| Iris | `S\compatibility\SableIrisCompat.java`; `S\mixin\compatibility\iris\ExtendedShaderMixin.java`; `S\mixinterface\compatibility\iris\ExtendedShaderExtension.java` | Only one thing: after Sable overwrites `ModelViewMat` for a sub-level, `SableIrisCompat.refreshModelMatrices(shader)` recomputes Iris `ExtendedShader.modelViewInverse` and `normalMatrix` from it. Sable does nothing for the Iris shadow pass explicitly; sub-levels appear in Iris shadows only as far as Iris's shadow terrain pass goes through the hooked draw path. Not verified against Iris source. |
| Oculus | none | No reference found. |
| Distant Horizons | none | No reference found (`distanthorizons`, `distant_horizons`, `seibel`). Sub-levels are not sent to DH. |
| Flywheel | section 4.2 | Embedding per sub-level, replaced light storage with scene ids, replaced shader sources. Optional dependency `[1.0.6,)`. |
| Create | `S\neoforge\mixin\compatibility\create\*` | About 150 mixins, mostly gameplay. Rendering ones: `contraptions\ContraptionVisualMixin`, `ContraptionControlsRendererMixin`, `render_fixes\*` (outlines, value boxes, belt, chain conveyor, filtering, link, placement), `frogports\*`, `depot\DepotRendererMixin`, `schematics\SchematicRendererMixin`. Only the contraption ones were read. Optional dependency `[6.0.10,6.1.0)`. |
| Veil | `S\SableClient.java` and section 3 | Shader pre-processors, `VeilRenderLevelStageEvent` for the shadow map, `AdvancedFbo`, `VeilLevelPerspectiveRenderer`, `VeilRenderBridge.create(Frustum)` / `create(PoseStack)`, `VeilRenderType.LayeredRenderType`, `VeilRenderSystem.renderThreadExecutor()`, `VeilRenderProfiler`, and Veil's packet layer. Sable does not use Veil's light renderer. |
| Others with render impact | `S\mixin\compatibility\shouldersurfing\*`, `exposure\*`, `vista\*`, `S\neoforge\mixin\compatibility\pmweather\RadarRendererMixin.java` | Camera and misc; not read in detail. |
| ScalableLux | `SR\META-INF\neoforge.mods.toml` | Declared incompatible. Sable also disables several Lithium mixin options there. |

## 9. Integration options for WorldRender

### (a) What breaks if vanilla section drawing is cancelled

| If WorldRender... | Effect in Sable | Code |
|---|---|---|
| never calls `LevelRenderer.renderSectionLayer` (or cancels at HEAD) | Chunked sub-levels are not drawn. Single-block sub-levels are not drawn either, because they are only queued inside `renderSectionLayer` (`singleBlockLayers.addLast`). Water occlusion shader setup and Aeronautics levitite uniforms are skipped. | `S\mixin\sublevel_render\impl\vanilla\LevelRendererMixin.java` `sable$renderSubLevels`; `VanillaSubLevelRenderDispatcher.renderSectionLayer`, `renderAfterSections` |
| still runs `LevelRenderer.compileSections` and `setupRender` | Sable keeps compiling vanilla `RenderSection`s and uploading `VertexBuffer`s for every sub-level even though nothing draws them (wasted CPU and VRAM). | `sable$compileSections`, `VanillaChunkedSubLevelRenderData.compileSections` |
| does not run `compileSections` | No sub-level section is ever compiled, so `renderSection.getCompiled().getRenderableBlockEntities()` stays empty and block entity renderers on sub-levels do not draw (Flywheel visuals are unaffected). | `VanillaSubLevelRenderDispatcher.renderBlockEntities` |
| disposes or never creates `LevelRenderer`'s `SectionRenderDispatcher` | `VanillaSubLevelRenderDispatcher.createRenderData` passes `Minecraft.getInstance().levelRenderer.getSectionRenderDispatcher()` into `new RenderSection(...)`; a null dispatcher fails at compile time. | `VanillaSubLevelRenderDispatcher.createRenderData`, `VanillaChunkedSubLevelRenderData.resize` |
| replaces `LevelRenderer.renderLevel` wholesale | All of these stop: sub-level block entities, entity transforms (`renderEntity` hooks still work if WorldRender calls `LevelRenderer.renderEntity`), block outline, crumbling overlay, single-block sub-levels, water occlusion pre-pass, Simulated End Sea. | Section 2.4 |
| removes or rewrites injection targets with `@Overwrite` | Sable's configs use `defaultRequire = 1`: a missing target is a hard failure at mixin apply. Targets that must keep existing: `LevelRenderer.renderSectionLayer` (calls to `ShaderInstance.apply()` and `ShaderInstance.clear()`), `compileSections`, `setupRender` (`popPush("update")`), `isSectionCompiled`, `allChanged`, `renderLevel` (the anchors in 2.3 and 2.4), `renderEntity`, `ViewArea.setDirty`, `SectionCompiler.compile`, `RenderSection.setDirty` / `getDistToPlayerSqr`. Not calling them at run time is safe; removing them is not. | `SR\sable.mixins.json`, `SR\sable-neoforge.mixins.json` |
| changes how dirty sections are tracked and bypasses `ViewArea.setDirty` | Sub-level render data never hears about block changes. | `ViewAreaMixin.sable$setDirty` |
| meshes every loaded chunk it is told about | It would mesh plot chunks at their real coordinates. NeoForge `ChunkEvent.Load` is posted for plot chunks. Filter with `SubLevelContainer.inBounds(chunkX, chunkZ)`. | `SableChunkEventPlatformImpl` |

### (b) Treating each sub-level as a separately meshed, transformed renderable world

Recommended: replace Sable's dispatcher. No supported API exists for this; it needs one mixin.

- Mixin target: `dev.ryanhcode.sable.sublevel.render.SubLevelRenderer`, method `public static SubLevelRenderDispatcher getDispatcher()`. Inject at HEAD, cancellable, return a WorldRender singleton implementing `SubLevelRenderDispatcher`. Also guard `public static void setImpl(SubLevelRenderer.SelectedRenderer)` (it frees and nulls the private static `dispatcher` and calls `updateRenderData()` on all sub-levels; harmless if `getDispatcher()` is redirected, but the user config `sub_level_renderer` would otherwise have no effect).
- Sable then drives WorldRender's objects with no further hooks:
  - `createRenderData(ClientSubLevel)` from `ClientSubLevel.updateRenderData()` (start tracking, finalize, renderer switch).
  - `resize(ClientSubLevel, SubLevelRenderData)` from `ClientSubLevel.onPlotBoundsChanged()`.
  - `SubLevelRenderData.setDirty(sectionX, sectionY, sectionZ, playerChanged)` from `ViewAreaMixin` (vanilla) or `SodiumWorldRendererMixin`. This still requires block changes to reach `ViewArea.setDirty(IIIZ)`; if WorldRender replaces that path it must call `getRenderData().setDirty(...)` itself for plot sections.
  - `SubLevelRenderData.rebuild()` from `LevelRenderer.allChanged`.
  - `SubLevelRenderData.close()` from `ClientSubLevel.onRemove()` and before every `updateRenderData()`.
  - `isSectionCompiled(x, y, z)` from `LevelRenderer.isSectionCompiled`.
  - `renderSectionLayer`, `renderAfterSections`, `renderBlockEntities`, `updateCulling`, `preRenderChunks`, `compileSections` only if the vanilla `LevelRenderer` methods that host Sable's injections run. WorldRender's implementation can make the draw methods no-ops and draw sub-levels in its own G-buffer, shadow and reflection passes.
- Costs of this route:
  - `SubLevelRenderDispatcher` and `SubLevelRenderData` are `@Internal`; expect signature changes between Sable versions.
  - `renderBlockEntities` must be reimplemented: the vanilla implementation gets its block entity list from `RenderSection`. WorldRender must collect renderable block entities per sub-level section itself, then reproduce the transform in `VanillaSubLevelRenderDispatcher.renderBlockEntities` (`getTransformation(cam)`, camera position substitution through `BlockEntityRenderDispatcherExtension.sable$setCameraPosition(Vec3)`, then `VanillaSubLevelBlockEntityRenderer.renderSingleBE(be, poseStack, pt, rotationPoint.x, rotationPoint.y, rotationPoint.z)`). The `VanillaSubLevelBlockEntityRenderer` instance is a private `@Unique` field of Sable's `LevelRenderer` mixin; WorldRender can construct its own (`new VanillaSubLevelBlockEntityRenderer(BlockEntityRenderDispatcher, RenderBuffers, Long2ObjectMap<SortedSet<BlockDestructionProgress>>)`).
  - Simulated's `SimpleSubLevelGroupRenderer` calls `SubLevelRenderDispatcher.get().renderSectionLayer(...)` with a vanilla `ShaderInstance` to draw sub-levels off-screen (diagram screen, End Sea shadows). A no-op dispatcher makes those views empty.
  - Aeronautics wraps `VanillaChunkedSubLevelRenderData.renderChunkedSubLevel` for levitite. With a custom dispatcher that method never runs; WorldRender must render the `aeronautics:levitite` and `aeronautics:levitite_ghosts` layers itself or accept levitite as plain SOLID.

Alternative without replacing the dispatcher (no Sable-internal interface implemented, more mixins): leave Sable's dispatcher in place, never call `renderSectionLayer`, and track sub-levels independently.

- Enumerate: `SubLevelContainer.getContainer(ClientLevel).getAllSubLevels()`.
- Add/remove: `SubLevelObserver` registered in a `ForgeSableSubLevelContainerReadyEvent` handler.
- Bounds, dirty, recreate: mixins on `ClientSubLevel.onPlotBoundsChanged()`, `ClientSubLevel.updateRenderData()` and `ViewArea.setDirty(IIIZ)` (must run before Sable's HEAD cancel, so use a lower priority number than the default 1000 or wrap `SubLevelRenderData.setDirty`).
- Downside: Sable still allocates vanilla `RenderSection`s per sub-level and compiles them if `LevelRenderer.compileSections` runs.

Accessors for either route:

| Need | Accessor | File |
|---|---|---|
| Block data | `ClientLevel.getChunk(chunkX, chunkZ)` at plot coordinates returns the plot `LevelChunk` (or `emptyChunk`); or `subLevel.getPlot().getLoadedChunks()` -> `PlotChunkHolder.getChunk()`; or `SubLevelContainer.getChunk(ChunkPos)`. Block states, block entities and biomes are ordinary `LevelChunk` data at plot coordinates. | `ClientChunkCacheMixin`, `LevelPlot`, `SubLevelContainer` |
| Extent | `subLevel.getPlot().getBoundingBox()` (`BoundingBox3ic`, plot block coordinates, inclusive; `BoundingBox3i.EMPTY` if unset). Sections = `min >> 4 .. max >> 4`, as `VanillaChunkedSubLevelRenderData.resize()` does. | `LevelPlot` |
| Neighbour data for meshing | Vanilla `RenderRegionCache.createRegion(...)` works at plot coordinates (Sable uses it unchanged), because `ClientChunkCache.getChunk` is redirected. Outside the built area the plot is air. | `VanillaChunkedSubLevelRenderData.compileSections` |
| Block light, sky light | `ClientLevel.getLightEngine()` at plot coordinates (`ClientLevelPlot.getLightEngine()` returns the same engine). Sky light there ignores the surrounding world. | `ClientLevelPlot` |
| World sky exposure | `ClientSubLevel.getLatestSkyLightScale()` (0..15, per sub-level, updated each tick). A PBR renderer with real shadow maps can ignore it for direct sun and use it only for ambient sky, or compute its own. | `ClientSubLevel` |
| Pose | `ClientSubLevel.renderPose(float partialTick)`; model matrix `Pose3dc.bakeIntoMatrix(Matrix4d)`. | `ClientSubLevel`, `Pose3dc` |
| World AABB for culling and cascade fitting | `ClientSubLevel.boundingBox()` (swept over the last tick), or transform the plot bounds with the render pose: `BoundingBox3dc.transform(Pose3dc, BoundingBox3d)`. | `ClientSubLevel`, `BoundingBox3dc` |
| "Is this chunk a plot chunk" | `SubLevelContainer.inBounds(chunkX, chunkZ)`; `Sable.HELPER.isInPlotGrid(level, chunkX, chunkZ)` (body not read). | `SubLevelContainer` |
| "Is the mesh on a sub-level" flag for model code | `((ModelBlockRendererCacheExtension) ModelBlockRenderer.CACHE.get()).sable$setOnSubLevel(boolean)`. If WorldRender uses `ModelBlockRenderer` to tessellate plot blocks and leaves the flag false, vanilla directional shade is baked into vertex colours (wrong once the ship rotates). If WorldRender computes shading from normals itself, bake nothing and ignore the flag. | `ModelBlockRendererCacheMixin`, `SectionCompilerMixin` |

Mesh in plot coordinates and apply the full pose at draw time. Do not bake the mesh relative to `rotationPoint`: it is part of the pose, is interpolated, and moves when blocks are added or removed.

### (c) Stable shadows and reflections

- Pose source: `ClientSubLevel.renderPose(partialTick)`. Take it once per sub-level per frame, copy it (`new Pose3d(pose)`; the returned object is a shared mutable field), and use that copy for the main view, every shadow cascade, reflection passes and motion vectors. Calling `renderPose` again with a different partial tick in the same frame overwrites the instance that other code may still hold.
- Partial tick: Sable's own code is not uniform. `renderPose()` uses `getGameTimeDeltaPartialTick(true)`; the entity and Flywheel paths pass the frame's `partialTick` argument; `renderChunkedSubLevel` uses the no-argument form. Use the same value WorldRender uses for the camera, because the camera position is itself derived from `renderPose(partialTicks)` when the player stands on a sub-level (`entity_sublevel_collision\CameraMixin`).
- Interpolation: position lerp, orientation slerp, rotation point lerp, scale lerp between `lastPose()` and `logicalPose()`, both updated in `ClientSubLevel.tick()` on the client thread.
- Previous-frame transform (TAA, motion vectors, temporal reflections): Sable keeps none. WorldRender must store last frame's baked matrix per sub-level UUID (`getUniqueId()`).
- Frustum visibility: `NF block_entity_visible\LevelRendererMixin` tests with `logicalPose()`, not the render pose; for WorldRender use `boundingBox()` (swept) or the render-pose AABB with a margin.
- Discontinuities to handle: first frame after `ClientboundStartTrackingSubLevelPacket`; splits (new UUID, history back-filled by `wasSplitFrom`); render data recreated on `ClientboundFinalizeSubLevelPacket`; snapshot starvation (extrapolation is clamped to one tick, then the pose holds).
- Shadow casters: sub-levels cast shadows onto the world only if WorldRender draws them in its shadow passes. Sable's own "sky light shadow" (off by default) is a vertex-shader lightmap darkening for vanilla chunk shaders and is irrelevant to a deferred pipeline.

### (d) Threading

| Data | Constraint | Evidence |
|---|---|---|
| `SubLevelContainer.allSubLevels`, `subLevelsByUUID`, `subLevels[]` | Plain fastutil collections, mutated on the client thread (packet handlers, `processSubLevelRemovals`). Do not iterate from workers. | `SubLevelContainer` |
| `LevelPlot.loadedChunks`, `chunks[]`, `localBounds` | Unsynchronised; `localBounds` is mutated in place by `setBoundingBox`. | `LevelPlot` |
| `ClientSubLevel.renderPose(...)` | Not thread-safe: mutates a shared `Pose3d` and reads the Minecraft timer. Call on the render thread only. | `ClientSubLevel` |
| `logicalPose()`, `lastPose()` | Mutable `Pose3d` objects updated in place during the client tick. Workers reading them can see torn values. Snapshot on the client thread. | `SubLevel`, `ClientSubLevel.tick` |
| `ClientLevel` pose supplier stack | `ObjectArrayList`, pushed and popped on the render thread. `Sable.HELPER.projectOutOfSubLevel` reads it, so do not call that helper from workers. | `clip_overwrite\ClientLevelMixin` |
| Plot `LevelChunk` contents | Same rules as vanilla chunks. Sable itself builds a `RenderRegionCache` on the render thread and lets vanilla copy sections into a `RenderChunkRegion` before the async compile. WorldRender should snapshot plot sections on the main thread in the same way, then mesh off-thread. | `VanillaChunkedSubLevelRenderData.compileSections` |
| Light data for plot sections | The normal client `LevelLightEngine`; plot chunk light is applied synchronously on packet receipt (`runLightUpdates()` immediately). Same snapshot rule as vanilla. | `plot\lighting\ClientPacketListenerMixin` |
| `ModelBlockRenderer.CACHE` sub-level flag | Thread-local; set it on the worker that tessellates. | `ModelBlockRendererCacheMixin` |
| Dirty notifications | `RenderSection.setDirty` listeners are re-dispatched through `VeilRenderSystem.renderThreadExecutor()`, which implies `setDirty` can arrive off the render thread. A custom `SubLevelRenderData.setDirty` must tolerate that. | `RenderSectionMixin` |
| Snapshot packets | UDP snapshots are queued and run on the client thread (`SableClient.NETWORK_EVENT_LOOP`, drained in `Minecraft.tick`). `SubLevelSnapshotInterpolator.receiveSnapshot` synchronises on its buffer, `getSampleAt` does not. Which thread TCP packet handlers run on (Veil `PacketContext`) was not verified. | `SableUDPChannelHandlerClient` line 41, `SubLevelSnapshotInterpolator` |
| Lighting scene ids | `ClientSubLevelContainer.getLightingSceneId` synchronises on its `BitSet`. | `ClientSubLevelContainer` |

## Not found / unverified

- No sub-level merge packet or merge event on the client. Only split (`ClientboundRecentlySplitSubLevelPacket`) exists.
- No Sable mixin into `SectionOcclusionGraph`, `Frustum`, `LightTexture`, client light engine classes, or the outer `SectionRenderDispatcher`.
- No Distant Horizons, Embeddium or Oculus code in Sable.
- No explicit teardown of client sub-levels or their render data when a `ClientLevel` is discarded (dimension change, disconnect). `SubLevelRenderer.free()` has no external caller.
- No framebuffer definition for `sable:sub_level_shadow` in Sable's assets (no `pinwheel/framebuffers` folder). Whether Veil gets it from elsewhere was not checked; if it is absent `getShadowsFramebuffer()` returns null and the shadow map pass does nothing. `SableSkyLightShadows.bindShadowMapTexture` has no caller in Sable.
- `FancySubLevelRenderDispatcher` is never constructed in Sable 2.0.6. Only its first 80 lines and the head of `fancy_sublevel_vertex.glsl` were read.
- No public API to install a custom sub-level renderer, and no public event for bounds change, block change or render-data recreation.
- Server send rate of pose snapshots: sent from `SubLevelTrackingSystem.tick`; whether it is every tick or throttled was not read. `SubLevelTrackingSystem` was read only at lines 146 to 160 and 236 to 290.
- Not read (annotations or names only): `BlockGetterMixin.clip` body (space of returned hit positions), `block_decal_render`, `block_outline_render`, `debug_render`, entity shadow and rotation mixin bodies, camera zoom body, sound mixin bodies, `SableWaterOcclusionPreProcessor`, `WaterOcclusionRegion` and containers, `SimpleCulledRenderRegion(Builder)`, `SableFlywheelLightStorage` and `SableLightLut` beyond a grep, the Flywheel shader overrides beyond `smooth_when_embedded.glsl`, most Create compatibility mixins, `Pose3d.java`, `BoundingBox3d.java`, `BoundingBox3i.java`, `distanceSquaredWithSubLevels` and `isInPlotGrid` bodies in `ActiveSableCompanion`, `SablePlatform.isWrappedLevel`.
- Iris: only the model-matrix refresh was found. How sub-levels behave in the Iris shadow pass and G-buffer programs was not traced into Iris.
- Section 7 was read by a delegated researcher. From their own list: shader bodies of levitite, burner flame and all Simulated shaders were not fully read; the Sodium and Iris levitite mixins were not checked against Sodium or Iris source; `simulated:staff_overlay/staff_overlay` shader file was not found; `VoidAnchorRenderer` and `AbsorberRenderer` exist but no registration was found; Create's connected-texture model wrapper was not traced; several renderers were seen by grep only (`NameplateRenderer`, `ThrottleLeverRenderer`, `DockingConnectorRenderer`, `PortableEngineRenderer`, item renderers).

## Compatibility risks

1. Sub-levels vanish if `LevelRenderer.renderSectionLayer` is not executed. This is the default outcome for WorldRender and must be replaced by its own sub-level pass.
2. Sable's internal renderer interfaces (`SubLevelRenderDispatcher`, `SubLevelRenderData`, `SubLevelRenderer`) are `@Internal`. The recommended integration depends on them and on one mixin into `SubLevelRenderer.getDispatcher()`. Pin the supported Sable version range (Aeronautics declares `sable [2.0.0,3.0.0)`).
3. Block entity renderers on sub-levels depend on vanilla compiled sections for their block entity list. With a custom dispatcher WorldRender must supply that list and the transform.
4. Flywheel visuals (most Create and Aeronautics kinetics, and contraption-based propellers and boreheads) are drawn by Flywheel with Sable-patched shaders and embeddings. They will not enter WorldRender's G-buffer unless WorldRender integrates Flywheel's output separately; forcing BER fallbacks is possible (`VisualizationManagerImpl.supportsVisualization`, which Simulated already overrides temporarily) but slower.
5. Veil shader pre-processors from Sable and Simulated edit `rendertype_<chunk layer>` vertex shaders and expect `vertexColor`, `Position`/`pos`, `ModelViewMat`, `UV2`, `Sampler2` and a `minecraft_sample_lightmap` call. If WorldRender replaces those core shaders through the vanilla shader system, the pre-processors run against its sources. `SableDynamicSkyLightShadowPreProcessor` and the directional-shading one silently skip the lightmap rewrite when the pattern is missing, but `mainFunction().orElseThrow()` and the appended `vertexColor.rgb *= ...` line will fail to compile if `vertexColor`, `Normal` or `ModelViewMat` do not exist.
6. Levitite needs two extra chunk layers with a tessellation shader and per-sub-level uniforms supplied through a mixin into Sable's vanilla render data. Outside that path it renders as plain SOLID with no glow.
7. Aeronautics' balloon hot-air overlay and Simulated's End Sea and laser passes draw at Veil render stages and sample `minecraft:main` colour and depth. They need the main framebuffer's depth to contain WorldRender's scene at those stages, and they use forward blending that a deferred pipeline will not light.
8. Several renderers do immediate draws and leave GL state changed (burner flame and End Sea leave depth test disabled). WorldRender must reset state after block entity and stage callbacks.
9. `LaunchedPlungerEntityRenderer.renderRope` assumes the active model-view is camera rotation only.
10. The camera can have roll and its position is derived from a sub-level render pose. Any WorldRender code that reconstructs view matrices from yaw and pitch, or assumes world-up equals camera-up, will be wrong while riding.
11. Temporal stability depends on using one copied `renderPose(partialTick)` per sub-level per frame in every pass, and on WorldRender keeping its own previous-frame matrices.
12. Sub-level sky light is one scalar per sub-level updated per tick. Ships entering caves or passing under overhangs change brightness in steps of 1/15 at 20 Hz unless WorldRender smooths it or replaces it with its own sky visibility.
13. Plot chunks are real chunks 20 million blocks from the origin. Meshing or uniform code that uses 32-bit floats for absolute positions will lose precision; keep sub-level meshes section-relative and build the model matrix in doubles, camera-relative.
14. Distant Horizons will not show sub-levels at all; there is no Sable support for it.
15. Level teardown: nothing in Sable closes sub-level render data when the client level is replaced. A custom `SubLevelRenderData` holding GPU resources must be freed by WorldRender on level unload.
