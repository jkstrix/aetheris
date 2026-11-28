# 02 - How Create 6.0.10 and Flywheel 1.0.6 render (source-verified)

Scope: NeoForge 1.21.1. Every class, method, field and signature below was opened and read in the extracted sources. Nothing was run; statements about runtime behaviour are read from code, not measured.

Source roots (all under `...\scratchpad\analysis\`):

| Short name | Folder | Notes |
|---|---|---|
| FLW | `flywheel\dev\engine_room\flywheel\` | Flywheel 1.0.6 full mod, Vineflower decompile |
| FLW-API | `flywheel-api\dev\engine_room\flywheel\` | Flywheel 1.0.6 `api` and `lib` sources with Javadoc |
| FLW-GLSL | `flywheel\assets\flywheel\flywheel\` | Flywheel GLSL |
| CREATE | `create\com\simibubi\create\` | Create 6.0.10 sources |
| CATNIP | `ponder\net\createmod\catnip\` | Catnip (ships with Ponder) |
| MC | `minecraft-neoforge\net\minecraft\` | Decompiled Minecraft, cross-reference only |

GL enum names in this report were decoded by hand from the integer constants in the decompile (for example `37074` = `GL_SHADER_STORAGE_BUFFER`). The integers are quoted so you can check them.

## Summary for the implementer

1. With a Flywheel backend on, Create draws through **two paths in the same frame**: Flywheel instancing (contraption structure, kinetic parts, belts, tracks, bogeys, pipe fluids) and vanilla `MultiBufferSource` (the rest of each contraption, block entity renderers that still "render normally", overlays). With the backend off, everything goes through `MultiBufferSource` using `SuperByteBuffer`.
2. Flywheel draws once per frame, inside `LevelRenderer.renderLevel`, at the profiler marker `"blockentities"`: after entities, before block entities. It draws into **whatever framebuffer is bound**, except for order-independent transparency (OIT), which binds its own FBO and then binds the **vanilla main render target**.
3. Flywheel fragment shaders have **one colour output**, `out vec4 _flw_outputColor;`, with lighting, diffuse, overlay and fog already applied. There is **no official hook** for extra fragment outputs and **no depth-only or shadow pass** in the `Engine` API.
4. Official extension points that matter: `Backend.REGISTRY` (register your own backend), and `VisualizationManager.RenderDispatcher` (call Flywheel's frame stages yourself; documented as being for "mods which heavily rewrite rendering").
5. Flywheel disables both built-in backends when `IrisApi.isShaderPackInUse()` is true. Nothing else is checked. A renderer that is not Iris gets no automatic adaptation from either mod.
6. Kinetic rotation is computed **in the vertex shader** from `flw_renderSeconds`. You cannot rebuild rotating geometry on the CPU from instance data without re-implementing Create's instance shaders.

---

## A. Flywheel

### A1. Entry points, mixins, and where Flywheel draws in the frame

Mixin configs: `flywheel\flywheel.backend.mixins.json`, `flywheel\flywheel.impl.mixins.json`, `flywheel\flywheel.impl.neoforge.mixins.json`. All are `"client"` mixins, `defaultRequire: 1`.

#### Complete mixin list

| file (under FLW) | mixin class -> target | method / injection point | purpose |
|---|---|---|---|
| `impl\mixin\LevelRendererMixin.java` | `LevelRendererMixin` -> `LevelRenderer` (`priority = 1001`) | `renderLevel`, `@At(value="INVOKE_ASSIGN", target="Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I")` -> `flywheel$beginRender(DeltaTracker, boolean, Camera, GameRenderer, LightTexture, Matrix4f modelMatrix, Matrix4f projectionMatrix, CallbackInfo)` | Builds `RenderContextImpl`, calls `manager.renderDispatcher().onStartLevelRender(ctx)` |
| same | same | `renderLevel`, `@At("RETURN")` -> `flywheel$endRender` | Clears the stored context |
| same | same | `allChanged`, `@At("RETURN")` -> `flywheel$reload` | Posts `ReloadLevelRendererEvent` (NeoForge bus) |
| same | same | `renderLevel`, `@At(value="INVOKE_STRING", target="...ProfilerFiller;popPush(Ljava/lang/String;)V", args="ldc=blockentities")` -> `flywheel$beforeBlockEntities` | **The main draw**: `manager.renderDispatcher().afterEntities(ctx)` |
| same | same | `renderLevel`, same `INVOKE_STRING` with `args="ldc=destroyProgress"` -> `flywheel$beforeRenderCrumbling` | `manager.renderDispatcher().beforeCrumbling(ctx, this.destructionProgress)` |
| same | same | `renderEntity`, `@At("HEAD")`, cancellable -> `flywheel$decideNotToRenderEntity(Entity, double, double, double, float, PoseStack, MultiBufferSource, CallbackInfo)` | Cancels the vanilla entity renderer when `VisualizationManager.supportsVisualization(entity.level()) && VisualizationHelper.skipVanillaRender(entity)` |
| `impl\mixin\fix\FixFabulousDepthMixin.java` | -> `LevelRenderer` | `renderLevel`, `@At(value="INVOKE", target="Lnet/minecraft/client/renderer/PostChain;process(F)V", ordinal=1)` | `GlStateManager._depthMask(false)` before the transparency post chain |
| `impl\mixin\visualmanage\LevelRendererMixin.java` | -> `LevelRenderer` | `setBlockDirty(BlockPos, BlockState, BlockState)`, `@At("TAIL")` | Queues remove+add, or update, of the block entity visual at that position |
| `impl\mixin\visualmanage\SectionCompilerMixin.java` | -> `SectionCompiler` | `handleBlockEntity`, `@At("HEAD")`, cancellable | `VisualizationHelper.tryAddBlockEntity(blockEntity)`; if it returns true the block entity is **not** added to the section's renderable list |
| `impl\mixin\visualmanage\LevelChunkMixin.java` | -> `LevelChunk` | `setBlockEntity(BlockEntity)`, `INVOKE_ASSIGN` on `Map.put` | `manager.blockEntities().queueAdd(blockEntity)` |
| `impl\mixin\visualmanage\BlockEntityMixin.java` | -> `BlockEntity` | `setRemoved()V`, `@At("TAIL")` | `manager.blockEntities().queueRemove(...)` |
| `impl\mixin\ClientChunkCacheMixin.java` | -> `ClientChunkCache` | `onLightUpdate`, `@At("HEAD")` (`LightLayer layer, SectionPos pos`) | `VisualizationManagerImpl.onLightUpdate(pos, layer)` |
| `impl\mixin\MinecraftMixin.java` | -> `Minecraft` | `<init>`, `INVOKE` of `ReloadableResourceManager.createReload(...)` | `FlwImpl.freezeRegistries()` (registries freeze here) |
| same | same | `lambda$new$8` and `lambda$reloadResourcePacks$21`, `@At("HEAD")`, `remap=false` | Posts `EndClientResourceReloadEvent` on the **mod** bus via `ModLoader.postEvent` |
| `impl\mixin\LevelMixin.java` | -> `Level` | implements `LevelExtension.flywheel$getAllLoadedEntities()` | Enumerates loaded entities |
| `impl\mixin\BlockEntityTypeMixin.java` | -> `BlockEntityType` | adds `flywheel$visualizer` field, `flywheel$getVisualizer` / `flywheel$setVisualizer` | Visualizer storage; also installs a Sodium render predicate through `SodiumCompat` |
| `impl\mixin\EntityTypeMixin.java` | -> `EntityType` | same pattern | Visualizer storage |
| `impl\mixin\PoseStackMixin.java`, `PoseStackAccessor.java` | -> `PoseStack` | `flywheel$transformStack()`; `@Accessor("poseStack")` | `TransformStack.of(PoseStack)` support |
| `impl\mixin\ModelPartAccessor.java` | -> `ModelPart` | `@Accessor("children")`, `@Invoker("compile")` | Model part meshing |
| `impl\mixin\neoforge\ModelBlockRendererMixin.java` | -> `ModelBlockRenderer` | 12-argument `tesselateBlock(..., ModelData, RenderType)`, `INVOKE` of `BlockState.getOffset`, `require = 0` | Tells `NeoforgeMeshEmitter` the AO flag while meshing block models |
| `backend\mixin\GlStateManagerMixin.java` | -> `GlStateManager` (`remap=false`) | `_glBindBuffer(II)V`, `_glBindVertexArray(I)V`, `_glUseProgram(I)V`, all `@At("RETURN")` | Mirrors bindings into `GlStateTracker` |
| same | same | `setupLevelDiffuseLighting`, `@At("HEAD")` | Copies the two light directions into `LevelUniforms.LIGHT0_DIRECTION` / `LIGHT1_DIRECTION` |
| `backend\mixin\RenderSystemMixin.java` | -> `RenderSystem` (`remap=false`) | `initRenderer(IZ)V` RETURN | `GlCompat.init()` |
| same | same | `setShaderFogStart(F)V`, `setShaderFogEnd(F)V`, `setShaderFogShape`, `setShaderFogColor(FFFF)V`, RETURN | `FogUniforms.update()` |
| `backend\mixin\OptionsMixin.java` | -> `Options` | `load()V` RETURN, `save` HEAD | `OptionsUniforms.update(...)` |
| `backend\mixin\LevelRendererAccessor.java` | -> `LevelRenderer` | `@Accessor("ticks") flywheel$getTicks()` | Time uniforms |
| `backend\mixin\AbstractClientPlayerAccessor.java` | -> `AbstractClientPlayer` | `@Invoker("getPlayerInfo")` | Player uniforms |
| `backend\mixin\light\LightEngineAccessor.java` | -> `LightEngine` | `@Accessor("storage")` | Fast light collection |
| `backend\mixin\light\LayerLightSectionStorageAccessor.java` | -> `LayerLightSectionStorage` | `@Invoker("getDataLayer") flywheel$callGetDataLayer(long, boolean)` | Fast light collection |
| `backend\mixin\light\SkyDataLayerStorageMapAccessor.java` | -> `SkyLightSectionStorage.SkyDataLayerStorageMap` | `@Accessor("currentLowestY")`, `@Accessor("topSections")` | Sky light collection |
| `backend\mixin\light\SkyLightSectionStorageMixin.java` | -> `SkyLightSectionStorage` | implements `SkyLightSectionStorageExtension.flywheel$skyDataLayer(long)` | Sky light collection |

#### Frame order (cross-checked against `MC\client\renderer\LevelRenderer.java`)

| LevelRenderer.java line | What happens |
|---|---|
| 926 | `runLightUpdates()` -> Flywheel `flywheel$beginRender` -> `onStartLevelRender` (starts the off-thread frame plan) |
| 965-969 | vanilla terrain `renderSectionLayer(solid / cutoutMipped / cutout)` |
| 976 | `popPush("entities")`; entity loop (calls `renderEntity`, which Flywheel may cancel per entity) |
| 1045 | `RenderLevelStageEvent.Stage.AFTER_ENTITIES` dispatched |
| 1046 | `popPush("blockentities")` -> **Flywheel `afterEntities` -> `Engine.render`** |
| after 1046 | vanilla block entity loop, then buffer `endBatch` calls |
| 1117 | `Stage.AFTER_BLOCK_ENTITIES` |
| 1118 | `popPush("destroyProgress")` -> Flywheel `beforeCrumbling` -> `Engine.renderCrumbling` |
| 1177 / 1196 | translucent terrain |
| 1185 / 1203 | `Stage.AFTER_PARTICLES` (Create and Ponder overlays draw here, see B3) |

Flywheel does not use `RenderLevelStageEvent` at all. Its draw sits one statement after `AFTER_ENTITIES`.

If WorldRender replaces or skips `LevelRenderer.renderLevel`, none of Flywheel's injections run. You must then drive `RenderDispatcher` yourself (A2).

#### How `RenderContext` is built

| file | class | method | finding |
|---|---|---|---|
| `FLW\impl\event\RenderContextImpl.java` | `RenderContextImpl` (public record implementing `RenderContext`) | `public static RenderContextImpl create(LevelRenderer renderer, ClientLevel level, RenderBuffers buffers, Matrix4fc modelView, Matrix4f projection, Camera camera, float partialTick)` | `viewProjection = new Matrix4f(projection).mul(modelView)`. Record components: `renderer, level, buffers, modelView, projection, viewProjection, camera, partialTick` |
| `FLW\impl\mixin\LevelRendererMixin.java` | `LevelRendererMixin` | `flywheel$beginRender` | Passes `renderLevel`'s own `modelMatrix` and `projectionMatrix` arguments and `deltaTracker.getGameTimeDeltaPartialTick(false)` |

#### NeoForge events Flywheel listens to (`FLW\impl\FlywheelNeoForge.java`)

The lambdas are untyped in the decompile, so event class names are inferred from the methods called on `e` and are listed under "Not found / unverified". What is verifiable:

| bus | handler body | purpose |
|---|---|---|
| game | `BackendManagerImpl.onReloadLevelRenderer(e.level())` | on `ReloadLevelRendererEvent`: re-choose backend, reset that level's `VisualizationManagerImpl` |
| game | `VisualizationEventHandler.onClientTick(Minecraft.getInstance(), e.getLevel())` when `e.getLevel().isClientSide()` | per-level tick -> `VisualizationManagerImpl.tick()` |
| game | `onEntityJoinLevel(e.getLevel(), e.getEntity())` / `onEntityLeaveLevel(...)` | queue entity visuals |
| game | `Uniforms.onReloadLevelRenderer()` | deletes all uniform buffers |
| game | `LevelAttached.invalidateLevel(e.getLevel())` | level unload |
| mod | `BackendManagerImpl.onEndClientResourceReload(e.error().isPresent())` | on `EndClientResourceReloadEvent`: choose backend, reset all managers |
| mod | `e.registerReloadListener(FlwProgramsReloader.INSTANCE)` | shader (re)compilation on resource reload |

---

### A2. API surface for backends

Annotation that marks what a third party may implement: `FLW-API\api\backend\BackendImplemented.java` - "must not be extended, implemented or overridden, **except by backend implementations**".

| file (under FLW-API) | type | signature(s) read | extension point for other mods? |
|---|---|---|---|
| `api\backend\Backend.java` | `interface Backend` (`@BackendImplemented`) | `IdRegistry<Backend> REGISTRY = FlwApiLink.INSTANCE.createIdRegistry();` `Engine createEngine(LevelAccessor level);` `int priority();` `boolean isSupported();` | **Yes.** Implement and register |
| `api\registry\IdRegistry.java` | `interface IdRegistry<T>` (`@ApiStatus.NonExtendable`) | `void register(ResourceLocation id, T object);` `<S extends T> S registerAndGet(ResourceLocation id, S object);` `T get(ResourceLocation id);` `ResourceLocation getId(T object);` `Collection<T> getAll();` `boolean isFrozen();` | Use, do not implement |
| `lib\backend\SimpleBackend.java` | `final class SimpleBackend implements Backend` | `SimpleBackend.builder().engineFactory(Function<LevelAccessor, Engine>).priority(int \| IntSupplier).supported(BooleanSupplier).register(ResourceLocation id)` -> calls `Backend.REGISTRY.registerAndGet(id, ...)` | **Yes**, the intended helper |
| `api\backend\BackendManager.java` | `final class BackendManager` | `static Backend currentBackend()`, `static boolean isBackendOn()`, `static Backend offBackend()`, `static Backend defaultBackend()` | Read only. **There is no API to set the backend** |
| `api\backend\Engine.java` | `interface Engine` (`@BackendImplemented`) | `VisualizationContext createVisualizationContext();` `Plan<RenderContext> createFramePlan();` `Vec3i renderOrigin();` `boolean updateRenderOrigin(Camera camera);` `void lightSections(LongSet sections);` `void onLightUpdate(SectionPos sectionPos, LightLayer layer);` `void render(RenderContext context);` `void renderCrumbling(RenderContext context, List<CrumblingBlock> crumblingBlocks);` `void delete();` | **Yes**, for a backend author |
| `api\backend\RenderContext.java` | `interface RenderContext` | `LevelRenderer renderer(); ClientLevel level(); RenderBuffers buffers(); Matrix4fc modelView(); Matrix4fc projection(); Matrix4fc viewProjection(); Camera camera(); float partialTick();` | Plain interface, no annotation. Anyone can implement it |
| `api\visualization\VisualizationManager.java` | `interface VisualizationManager` (`@ApiStatus.NonExtendable`) | `static boolean supportsVisualization(@Nullable LevelAccessor level)`, `static VisualizationManager get(@Nullable LevelAccessor level)`, `static VisualizationManager getOrThrow(...)`, `Vec3i renderOrigin();` `VisualManager<BlockEntity> blockEntities();` `VisualManager<Entity> entities();` `VisualManager<Effect> effects();` `RenderDispatcher renderDispatcher();` | Use |
| same | `interface VisualizationManager.RenderDispatcher` | `void onStartLevelRender(RenderContext ctx);` `void afterEntities(RenderContext ctx);` `void beforeCrumbling(RenderContext ctx, Long2ObjectMap<SortedSet<BlockDestructionProgress>> destructionProgress);` | **Yes.** Javadoc on `renderDispatcher()`: "This should only be used by mods which heavily rewrite rendering to restore compatibility with Flywheel without mixins." |
| `api\visualization\VisualizationContext.java` | `interface VisualizationContext` (`@BackendImplemented`) | `InstancerProvider instancerProvider();` `Vec3i renderOrigin();` `VisualEmbedding createEmbedding(Vec3i renderOrigin);` | Backend implements |
| `api\visualization\VisualEmbedding.java` | `interface VisualEmbedding extends VisualizationContext` (`@BackendImplemented`) | `void transforms(Matrix4fc pose, Matrix3fc normal);` `void delete();` | Backend implements. Used by contraptions (B1) |
| `api\visualization\VisualizationLevel.java` | `interface VisualizationLevel extends LevelAccessor` | `default boolean supportsVisualization() { return true; }` | Marker for virtual levels |
| `api\visualization\VisualizerRegistry.java` | `final class VisualizerRegistry` | `static getVisualizer(BlockEntityType<T>)`, `getVisualizer(EntityType<T>)`, `setVisualizer(BlockEntityType<T>, @Nullable BlockEntityVisualizer<? super T>)`, `setVisualizer(EntityType<T>, @Nullable EntityVisualizer<? super T>)` | **Yes** for content mods. A renderer mod could also *replace or null* a visualizer here |
| `api\visualization\BlockEntityVisualizer.java` / `EntityVisualizer.java` | interfaces | `createVisual(VisualizationContext ctx, T obj, float partialTick);` `boolean skipVanillaRender(T obj);` | Content mods |
| `api\visual\Visual.java` | `interface Visual` | `void update(float partialTick);` `void delete();` | Content mods |
| `api\visual\BlockEntityVisual.java` | `interface BlockEntityVisual<T extends BlockEntity> extends Visual` | `void collectCrumblingInstances(Consumer<@Nullable Instance> consumer);` | Content mods |
| `api\visual\EntityVisual.java`, `EffectVisual.java` | marker sub-interfaces of `Visual` | - | Content mods |
| `api\visual\Effect.java` | `interface Effect` | `LevelAccessor level();` `EffectVisual<?> visualize(VisualizationContext ctx, float partialTick);` | Content mods (add with `VisualizationHelper.queueAdd(Effect)`) |
| `api\visual\DynamicVisual.java` | `interface DynamicVisual extends Visual` | `Plan<Context> planFrame();` `Context`: `Camera camera(); FrustumIntersection frustum(); float partialTick(); DistanceUpdateLimiter limiter();` | Content mods. Runs off-thread |
| `api\visual\TickableVisual.java` | `interface TickableVisual extends Visual` | `Plan<Context> planTick();` | Content mods |
| `api\visual\SectionTrackedVisual.java` | `sealed interface ... permits LightUpdatedVisual, ShaderLightVisual` | `void setSectionCollector(SectionCollector collector);` `SectionCollector.sections(LongSet sections)` | Light tracking |
| `api\visual\LightUpdatedVisual.java` | `non-sealed interface` | `void updateLight(float partialTick);` | CPU light callbacks |
| `api\visual\ShaderLightVisual.java` | `non-sealed interface` (marker) | - | Requests sections be uploaded to the GPU for `flw_light*` |
| `api\instance\Instancer.java` | `interface Instancer<I extends Instance>` (`@BackendImplemented`) | `I createInstance();` `default void createInstances(I[] arr);` `void stealInstance(@Nullable I instance);` | Backend implements |
| `api\instance\InstancerProvider.java` | `@BackendImplemented` | `<I extends Instance> Instancer<I> instancer(InstanceType<I> type, Model model, int bias);` plus the 2-arg default | Backend implements |
| `api\instance\InstanceType.java` | `interface InstanceType<I extends Instance>` | `I create(InstanceHandle handle);` `Layout layout();` `InstanceWriter<I> writer();` `ResourceLocation vertexShader();` `ResourceLocation cullShader();` | **Yes** for content mods. Create defines four (B2) |
| `api\instance\InstanceWriter.java` | interface | `void write(final long ptr, final I instance);` | Content mods |
| `api\instance\InstanceHandle.java` | `@BackendImplemented` | `setChanged(); setDeleted(); setVisible(boolean); isVisible();` | Backend implements |
| `api\material\Material.java` | `interface Material` | `MaterialShaders shaders(); FogShader fog(); CutoutShader cutout(); LightShader light(); ResourceLocation texture(); boolean blur(); boolean mipmap(); boolean backfaceCulling(); boolean polygonOffset(); DepthTest depthTest(); Transparency transparency(); WriteMask writeMask(); boolean useOverlay(); boolean useLight(); CardinalLightingMode cardinalLightingMode(); default boolean ambientOcclusion()` | Content mods |
| `api\material\MaterialShaders.java` | interface | `ResourceLocation vertexSource(); ResourceLocation fragmentSource();` (path gets `flywheel/` prepended) | **Yes**: a mod can supply `flw_materialVertex` / `flw_materialFragment` |
| `api\material\FogShader.java`, `CutoutShader.java`, `LightShader.java` | interfaces | each: `ResourceLocation source();` | **Yes** |
| `api\material\Transparency.java` | enum | `OPAQUE, ADDITIVE, LIGHTNING, GLINT, CRUMBLING, TRANSLUCENT, ORDER_INDEPENDENT` | - |
| `api\material\WriteMask.java`, `DepthTest.java`, `CardinalLightingMode.java` | enums | `COLOR_DEPTH, COLOR, DEPTH`; `OFF..ALWAYS`; `OFF, CHUNK, ENTITY` | - |
| `api\model\Model.java` | interface | `List<ConfiguredMesh> meshes();` `Vector4fc boundingSphere();` `record ConfiguredMesh(Material material, Mesh mesh)` | Content mods |
| `api\model\Mesh.java` | interface | `int vertexCount(); void write(MutableVertexList vertexList); IndexSequence indexSequence(); int indexCount(); Vector4fc boundingSphere();` | Content mods. A backend can read any mesh through `write(...)` |

#### How a third-party mod registers a backend

| file | class | method | finding |
|---|---|---|---|
| `FLW-API\lib\backend\SimpleBackend.java` | `SimpleBackend.Builder` | `public Backend register(ResourceLocation id)` | The registration call. `engineFactory` and `supported` are required (`Objects.requireNonNull`) |
| `FLW\impl\registry\IdRegistryImpl.java` | `IdRegistryImpl` | `register(...)` | Throws `IllegalStateException("Cannot register to frozen registry!")` once frozen; throws on duplicate id |
| `FLW\impl\mixin\MinecraftMixin.java` | `MinecraftMixin` | `flywheel$onBeginInitialResourceReload` | Freeze point: `Minecraft.<init>` just before the first `createReload(...)`. **Register from your mod constructor** (Flywheel's own backends register in `Backends` static init, called from `FlywheelNeoForge`'s constructor through `FlwImpl.init()`) |
| `FLW\impl\BackendManagerImpl.java` | `BackendManagerImpl` | `defaultBackend()` | Sorts `Backend.REGISTRY.getAll()` by `priority()` descending and returns the first |
| same | same | `chooseBackend()` (private) | `preferred = FlwConfig.INSTANCE.backend()`; if `preferred.isSupported()` use it, else walk **lower**-priority backends, else `OFF_BACKEND` |
| same | same | `onEndClientResourceReload(boolean didError)`, `onReloadLevelRenderer(ClientLevel level)` | The only two places the backend is chosen |
| `FLW\impl\NeoForgeFlwConfig.java` | `NeoForgeFlwConfig` | `backend()` / `parseBackend(String)` | Client config key `backend`, default `"DEFAULT"` = `BackendManager.defaultBackend()`; otherwise a backend id such as `flywheel:off` |
| `FLW\backend\Backends.java` | `Backends` | fields `INSTANCING`, `INDIRECT` | Built-in priorities: instancing `500`; indirect `GlCompat.DRIVER == Driver.INTEL ? 1 : 1000` |
| `FLW\impl\BackendManagerImpl.java` | - | field `OFF_BACKEND` | id `flywheel:off`; its engine factory throws `UnsupportedOperationException` |

Consequence: a backend registered with priority above 1000 and `supported -> true` becomes the default **when the user's config says `DEFAULT`**. A user config naming another backend wins.

`VisualizationManagerImpl.LateInit` (FLW `impl\visualization\VisualizationManagerImpl.java`) creates the engine lazily: `this.engine = BackendManager.currentBackend().createEngine(level);` then `engine.createVisualizationContext()`.

---

### A3. Built-in backends

Shared engine: `FLW\backend\engine\EngineImpl.java`, `public EngineImpl(LevelAccessor level, DrawManager<? extends AbstractInstancer<?>> drawManager, int maxOriginDistance)`. Both backends construct it with `maxOriginDistance = 256`.

`EngineImpl.render(RenderContext context)`:

```java
try (GlStateTracker.State state = GlStateTracker.getRestoreState()) {
   Uniforms.update(context);
   this.environmentStorage.flush();
   this.drawManager.render(this.lightStorage, this.environmentStorage);
} catch (Exception e) {
   FlwBackend.LOGGER.error("Falling back", e);
   this.triggerFallback();
}
```

`triggerFallback()` kills that backend's programs and calls `Minecraft.getInstance().levelRenderer.allChanged()`, so any exception thrown during a draw silently drops to the next backend.

#### Capability checks (`FLW\backend\gl\GlCompat.java`)

| field / method | rule |
|---|---|
| `SUPPORTS_INSTANCING` / `isInstancingSupported()` | `CAPABILITIES.OpenGL33` or `GL_ARB_shader_bit_encoding` |
| `SUPPORTS_INDIRECT` / `isIndirectSupported()` | `CAPABILITIES.OpenGL46`, or all of: `GL_ARB_compute_shader`, `GL_ARB_direct_state_access`, `GL_ARB_gpu_shader5`, `GL_ARB_multi_bind`, `GL_ARB_multi_draw_indirect`, `GL_ARB_shader_draw_parameters`, `GL_ARB_shader_storage_buffer_object`, `GL_ARB_shading_language_420pack`, `GL_ARB_vertex_attrib_binding`, `GL_ARB_shader_image_load_store`, `GL_ARB_shader_image_size` |
| `SUPPORTS_DSA` | `GL_ARB_direct_state_access` |
| `MAX_GLSL_VERSION` / `maxGlslVersion()` | Highest `GlslVersion` that compiles `#version N\nvoid main() {}`; floor `V150`. **All Flywheel shaders are compiled at this version** |
| `DRIVER` | From `GL_VENDOR`: `AMD`, `NVIDIA`, `INTEL`, `MESA`, `UNKNOWN` |
| `safeMultiDrawElementsIndirect(GlProgram, int mode, int type, int start, int end, long stride)` | Non-Intel: `GL43.glMultiDrawElementsIndirect`. Intel: a loop of `GL40.glDrawElementsIndirect`, setting uniform `_flw_baseDraw` per draw |

`Backends.INSTANCING.supported`: `GlCompat.SUPPORTS_INSTANCING && InstancingPrograms.allLoaded() && !ShadersModHelper.isShaderPackInUse()`.
`Backends.INDIRECT.supported`: `GlCompat.SUPPORTS_INDIRECT && IndirectPrograms.allLoaded() && !ShadersModHelper.isShaderPackInUse()`.

#### Indirect backend (`FLW\backend\engine\indirect\`)

| file | class | method | finding |
|---|---|---|---|
| `IndirectDrawManager.java` | `IndirectDrawManager extends DrawManager<IndirectInstancer<?>>` | `render(LightStorage, EnvironmentStorage)` | Order: flush instancers -> `meshPool.flush()` -> `stagingBuffer.reclaim()` -> upload light, matrices, per-group data -> `stagingBuffer.flush()` -> `depthPyramid.generate()` -> `glMemoryBarrier(8192)` -> per group `dispatchCull()` -> barrier -> apply program, per group `dispatchApply()` -> barrier -> `TextureBinder.bindLightAndOverlay()`, bind VAO, light buffers, matrix buffer, `Uniforms.bindAll()` -> per group `submitSolid()` -> if any OIT draws: the OIT sequence -> `MaterialRenderState.reset()`, `TextureBinder.resetLightAndOverlay()` |
| `IndirectCullingGroup.java` | `IndirectCullingGroup<I>` (one per `InstanceType`) | `dispatchCull()` | `Uniforms.bindAll(); cullProgram.bind(); buffers.bindForCull(); GL43.glDispatchCompute(objectStorage.capacity(), 1, 1)` |
| same | same | `dispatchApply()` | `GL43.glDispatchCompute(GlCompat.getComputeGroupCount(indirectDraws.size()), 1, 1)` |
| same | same | `submitSolid()` | Per `MultiDraw`: program = `programs.getIndirectProgram(instanceType, embedded ? ContextShader.EMBEDDED : ContextShader.DEFAULT, material, OitMode.OFF)`, `MaterialRenderState.setup(material)`, then `GlCompat.safeMultiDrawElementsIndirect(drawProgram, 4, 5125, start, end, 36L)` (triangles, unsigned int indices, 36-byte commands) |
| same | same | `sortDraws()` | Draws with `Transparency.ORDER_INDEPENDENT` go to `oitDraws`; everything else to `multiDraws`. Sort key: embedded, bias, mesh index, material |
| `StagingBuffer.java` | `StagingBuffer` | constructor | `GL45C.glCreateBuffers()`, `glNamedBufferStorage(vbo, capacity, 578)`, `nglMapNamedBufferRange(vbo, 0, capacity, 90)`. Decoded: storage flags 578 = `MAP_WRITE | MAP_PERSISTENT | CLIENT_STORAGE`; map flags 90 = `MAP_WRITE | INVALIDATE_BUFFER | FLUSH_EXPLICIT | PERSISTENT`. So: **persistently mapped, explicitly flushed staging buffer**, copied out with `glCopyNamedBufferSubData` or a scatter compute shader |
| `ResizableStorageBuffer.java` | - | - | `glCreateBuffers` + `glNamedBufferStorage(handle, capacity, 0)` (immutable, no mapping) |
| `BufferBindings.java` | `BufferBindings` | constants | SSBO binding points: `PAGE_FRAME_DESCRIPTOR=0, INSTANCE=1, DRAW_INSTANCE_INDEX=2, MODEL=3, DRAW=4, LIGHT_LUT=5, LIGHT_SECTION=6, MATRICES=7` |
| `DepthPyramid.java` | `DepthPyramid` | `generate()` | Reads `Minecraft.getInstance().getMainRenderTarget()`: its `width`, `height` and `getDepthTextureId()`. Builds an `R32F` (33326) mip pyramid with two compute programs. **Hard dependency on the vanilla main target's depth texture holding this frame's depth** |
| FLW-GLSL `internal\indirect\cull.glsl` | - | `_flw_isVisible(uint instanceIndex, uint modelIndex)` | Sphere-frustum test against `flw_frustumPlanes`, then Hi-Z occlusion using `flw_view`, `_flw_cullData.znear/P00/P11`, and `_flw_depthPyramid`. `projectSphere(...)` is written for a perspective projection |
| FLW-GLSL `internal\indirect\apply.glsl` | - | `main()` | `drawCommands[drawIndex].instanceCount = models[modelIndex].instanceCount;` |
| `IndirectInstancer.java` | - | `writeModel(long ptr)` | Writes instance count `0` each frame, so culling results are rebuilt on every `render` call |

Culling is baked into the draw commands for one view per `render` call. Instances outside the main camera frustum, or hidden behind main-view depth, are **not in the draw list**.

#### Instancing backend (`FLW\backend\engine\instancing\`)

| file | class | method | finding |
|---|---|---|---|
| `InstancedDrawManager.java` | `InstancedDrawManager extends DrawManager<InstancedInstancer<?>>` | `render(...)` | `instancer.updateBuffer()` per instancer -> sort -> `meshPool.flush()` -> `light.flush(lightStorage)` -> `Uniforms.bindAll()`, bind VAO, `TextureBinder.bindLightAndOverlay()`, `light.bind()` -> `submitDraws()` -> OIT sequence if needed -> reset |
| same | same | `submitDraws()` (private) | Per draw: `programs.get(instanceType, environment.contextShader(), material, OitMode.OFF)`, `program.bind()`, `environment.setupDraw(program)`, `uploadMaterialUniform(program, material)`, `program.setUInt("_flw_baseVertex", ...)`, `MaterialRenderState.setup(material)`, `drawCall.render(instanceTexture)` |
| `FLW\backend\engine\MeshPool.java` | `MeshPool.PooledMesh` | `draw(int instanceCount)` | `GL32.glDrawElementsInstancedBaseVertex(...)` (or `glDrawElementsBaseVertex` for one) |
| `FLW\backend\gl\TextureBuffer.java` | `TextureBuffer` | `bind(int buffer)` | `glBindTexture(35882 /*TEXTURE_BUFFER*/, ...)`, `glTexBuffer(35882, format, buffer)`. Instance data is read from a **buffer texture**, not vertex attributes |
| `InstancedLight.java` | `InstancedLight` | fields | Light LUT and sections are two `GlBuffer(DYNAMIC_DRAW)` exposed as buffer textures with format `33334` (`R32UI`) |
| - | - | - | **No GPU or CPU culling in this backend.** Every instance is drawn with whatever `flw_viewProjection` is in the frame UBO |

#### Framebuffer assumptions

| file | class | method | finding |
|---|---|---|---|
| search of all `FLW\**\*.java` | - | - | The only framebuffer binds in Flywheel are in `OitFramebuffer`. Solid, cutout and non-OIT blended draws go to **whatever FBO is bound** when `Engine.render` is called. No `glDrawBuffers`, no `glBindFragDataLocation` outside OIT |
| `FLW\backend\engine\indirect\OitFramebuffer.java` | `OitFramebuffer` | `prepare()` | `renderTarget = Minecraft.useShaderTransparency() ? levelRenderer.getItemEntityTarget() (after copyDepthFrom(main)) : Minecraft.getInstance().getMainRenderTarget()`. Binds its own FBO (`GlStateManager._glBindFramebuffer(36160, this.fbo)`) and attaches **that target's depth texture**: `GL32.glFramebufferTexture(36160, 36096, renderTarget.getDepthTextureId(), 0)` |
| same | same | `maybeResizeFBO(int width, int height)` | Textures: `depthBounds` `RG32F` (33328) at attachment 0; `coefficients` `RGBA16F` (34842) 2D array of 4 layers at attachments 1-4; `accumulate` `RGBA16F` at attachment 5 |
| same | same | `depthRange()`, `renderTransmittance()`, `renderDepthFromTransmittance()`, `accumulate()` | Four sub-passes with their own `glDrawBuffers`, blend equations (`32776` = MAX for depth range, `32774` = ADD otherwise) and masks. `renderDepthFromTransmittance()` **writes depth** (`depthMask(true)`, `depthFunc(519 /*ALWAYS*/)`) into the attached vanilla depth texture |
| same | same | `composite()` | Binds `getItemEntityTarget()` or **`getMainRenderTarget().bindWrite(false)`**, blends the result in with `SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ONE, ONE_MINUS_SRC_ALPHA`, depth func ALWAYS, and ends with `Minecraft.getInstance().getMainRenderTarget().bindWrite(false)` |
| `FLW\backend\engine\uniform\FrameUniforms.java` | `FrameUniforms` | `update(RenderContext)` / `writeCullData(long)` | `flw_viewportSize` comes from `Minecraft.getInstance().getWindow()`; pyramid size from `getMainRenderTarget().width/height`; `zfar` from `gameRenderer.getDepthFar()`; `znear` hardcoded `0.05F` |

OIT is used in practice: `FLW-API\lib\material\Materials.java` sets `TRANSLUCENT_BLOCK` and `TRIPWIRE_BLOCK` to `Transparency.ORDER_INDEPENDENT`, and Create's pipe fluids do too (B2).

#### State handling

| file | class | method | finding |
|---|---|---|---|
| `FLW\backend\gl\GlStateTracker.java` | `GlStateTracker` | `getRestoreState()` / `State.restore()` | Saves and restores only: buffer bindings (except element array), VAO, program, active texture unit. **Not** restored: framebuffer, draw buffers, blend, depth, cull, colour mask, texture bindings |
| `FLW\backend\engine\MaterialRenderState.java` | `MaterialRenderState` | `setup(Material)` | Per draw through `RenderSystem`: texture (`texture.setFilter(blur, mipmap)`, `RenderSystem.setShaderTexture(0, id)`, `bindTexture`), cull, polygon offset `(-1.0F, -10.0F)`, depth test + func, blend, `depthMask`, `colorMask` |
| same | same | `setupOit(Material)` | Same but leaves blend and depth mask to `OitFramebuffer` |
| same | same | `reset()` | Leaves GL at fixed values: cull on, polygon offset off, **depth test disabled** with func LEQUAL (515), blend off + default blend func, depth mask true, colour mask all true, `setShaderTexture(0, 0)` |
| `FLW\backend\engine\TextureBinder.java` | `TextureBinder` | `bindLightAndOverlay()` | Uses `gameRenderer.overlayTexture().setupOverlayColor()` and `gameRenderer.lightTexture().turnOnLightLayer()`, then binds `RenderSystem.getShaderTexture(1)` / `(2)` |
| `FLW\backend\Samplers.java` | `Samplers` | constants | Texture units: `DIFFUSE=T0, OVERLAY=T1, LIGHT=T2, CRUMBLING=T3, INSTANCE_BUFFER=T4, LIGHT_LUT=T5, LIGHT_SECTIONS=T6, DEPTH_RANGE=T7, COEFFICIENTS=T8, NOISE=T9` |

---

### A4. Shader pipeline

#### Loading

| file | class | method | finding |
|---|---|---|---|
| `FLW\backend\glsl\ShaderSources.java` | `ShaderSources` | constructor `ShaderSources(ResourceManager manager)` | `manager.listResources("flywheel", ShaderSources::isShader)` over **all namespaces**; accepts `.glsl`, `.vert`, `.frag`, `.comp`. Key = location with the leading `flywheel/` stripped. So `flywheel:internal/common.frag` is the file `assets/flywheel/flywheel/internal/common.frag` |
| same | `ShaderSources.SourceFinder` | `load(ResourceLocation loc)` | `manager.getResource(loc.withPrefix("flywheel/"))`. Ordinary resource lookup: **the highest-priority resource pack wins** |
| `FLW\backend\glsl\SourceFile.java` | `SourceFile` | `public static LoadResult parse(Function<ResourceLocation, LoadResult> sourceFinder, ResourceLocation name, String stringSource)` | Resolves `#include "namespace:path"` recursively; circular includes produce a `LoadError.CircularDependency` |
| `FLW\backend\compile\FlwProgramsReloader.java` | `FlwProgramsReloader implements ResourceManagerReloadListener` | `onResourceManagerReload(ResourceManager)` | `FlwPrograms.reload(manager); NoiseTextures.reload(manager);` |
| `FLW\backend\compile\FlwPrograms.java` | `FlwPrograms` | `static void reload(ResourceManager)` (package-private) | New `ShaderSources`; fragment components = `[internal/components_header.frag]`; then `InstancingPrograms.reload(...)` and `IndirectPrograms.reload(...)` |

Programs are compiled lazily, keyed by `PipelineCompiler.PipelineProgramKey(InstanceType<?> instanceType, ContextShader contextShader, LightShader light, MaterialShaders materialShaders, boolean useCutout, boolean debugEnabled, OitMode oit)`.

#### Assembly (`FLW\backend\compile\PipelineCompiler.java`, `static PipelineCompiler create(ShaderSources, Pipeline, List<SourceComponent> vertexComponents, List<SourceComponent> fragmentComponents, Collection<String> extensions)` - **package-private**)

Vertex shader, in order:

1. `#version` (= `GlCompat.MAX_GLSL_VERSION`), required extensions, defines (context define, `_FLW_LIGHT_SMOOTHNESS`, optional `_FLW_DEBUG`)
2. `flywheel:internal/api_impl.vert`
3. `InstanceStructComponent` (generated `FlwInstance` struct from `InstanceType.layout()`)
4. `key.instanceType().vertexShader()` - supplies `void flw_instanceVertex(in FlwInstance i)`
5. `key.materialShaders().vertexSource()` - supplies `void flw_materialVertex()`
6. `vertexComponents` (empty)
7. `InternalVertex.LAYOUT_SHADER` (= `ResourceUtil.rl("internal/vertex_input.vert")`: attributes `_flw_aPos, _flw_aColor, _flw_aTexCoord, _flw_aOverlay, _flw_aLight, _flw_aNormal`)
8. `pipeline.assembler().assemble(instanceType)` - `SsboInstanceComponent` (indirect) or `BufferTextureInstanceComponent` (instancing): generated `_flw_unpackInstance`
9. `pipeline.vertexMain()` - `internal/indirect/main.vert` or `internal/instancing/main.vert`, both include `internal/common.vert`

Fragment shader, in order:

1. `#version`, extensions (plus `#extension GL_ARB_conservative_depth : enable`), defines (`_FLW_USE_DISCARD` if the cutout is not `CutoutShaders.OFF`; `_FLW_OIT` plus one of `_FLW_DEPTH_RANGE` / `_FLW_COLLECT_COEFFS` / `_FLW_EVALUATE`; `_FLW_CRUMBLING` or `FLW_EMBEDDED`)
2. `flywheel:internal/api_impl.frag`
3. `key.materialShaders().fragmentSource()` - supplies `void flw_materialFragment()`
4. `fragmentComponents` (`internal/components_header.frag`: `uint _flw_uberFogIndex; uint _flw_uberCutoutIndex;`)
5. `FOG` uber component - `vec4 flw_fogFilter(vec4 color)` switching over every registered fog source
6. `key.light().source()` - supplies `void flw_shaderLight()`
7. `CUTOUT` uber component or `cutout/off.glsl` - `bool flw_discardPredicate(vec4 color)`
8. `pipeline.fragmentMain()` - `internal/indirect/main.frag` or `internal/instancing/main.frag`, both `#include "flywheel:internal/common.frag"` and call `_flw_main()`

`preLink`: `bindAttribLocation` for the six vertex attributes at 0-5. Nothing is done for fragment outputs.
`postLink`: `Uniforms.setUniformBlockBindings(program)`, sampler bindings (`flw_diffuseTex`, `flw_overlayTex`, `flw_lightTex`, `_flw_depthRange`, `_flw_coefficients`, `_flw_blueNoise`), `pipeline.onLink()`, `contextShader.onLink()`.

`FLW\backend\compile\Pipelines.java`: two constants, `INSTANCING` and `INDIRECT`, built with the public `Pipeline.builder()`. `Pipeline` is a public record `(ResourceLocation vertexMain, ResourceLocation fragmentMain, Pipeline.InstanceAssembler assembler, String compilerMarker, Consumer<GlProgram> onLink)`.

`FLW\backend\compile\ContextShader.java`: `DEFAULT(null)`, `CRUMBLING("_FLW_CRUMBLING")`, `EMBEDDED("FLW_EMBEDDED")`.

#### Vertex side (FLW-GLSL `internal\common.vert`, `void _flw_main(in FlwInstance instance, in uint stableInstanceID, in uint baseVertex)`)

```glsl
_flw_layoutVertex();
flw_instanceVertex(instance);
flw_materialVertex();
#ifdef FLW_EMBEDDED
flw_vertexPos = _flw_modelMatrix * flw_vertexPos;
flw_vertexNormal = _flw_normalMatrix * flw_vertexNormal;
#endif
flw_vertexNormal = normalize(flw_vertexNormal);
flw_distance = fogDistance(flw_vertexPos.xyz, flw_cameraPos, flw_fogShape);
gl_Position = flw_viewProjection * flw_vertexPos;
```

`flw_vertexPos` is world position **relative to the render origin**. Varyings (FLW-GLSL `internal\api_impl.vert`): `out vec4 flw_vertexPos; out vec4 flw_vertexColor; out vec2 flw_vertexTexCoord; flat out ivec2 flw_vertexOverlay; out vec2 flw_vertexLight; out vec3 flw_vertexNormal; out float flw_distance;`. The normal is a world-space geometric normal. There are no tangents.

The embedding matrix comes from an SSBO (`_flw_matrices[draw.matrixIndex]`, indirect) or uniforms `_flw_modelMatrixUniform` / `_flw_normalMatrixUniform` (instancing).

#### Fragment side (FLW-GLSL `internal\common.frag`, `void _flw_main()`)

Outputs declared, exactly:

```glsl
#ifdef _FLW_OIT
  #ifdef _FLW_DEPTH_RANGE
  out vec2 _flw_depthRange_out;
  #endif
  #ifdef _FLW_COLLECT_COEFFS
  out vec4 _flw_coeffs0; out vec4 _flw_coeffs1; out vec4 _flw_coeffs2; out vec4 _flw_coeffs3;
  #endif
  #ifdef _FLW_EVALUATE
  out vec4 _flw_accumulate;
  #endif
#else
out vec4 _flw_outputColor;
#endif
```

No `layout(location = ...)` on any of them. Also: `layout (depth_greater) out float gl_FragDepth;` is declared when `GL_ARB_conservative_depth` and `_FLW_USE_DISCARD` are defined.

Order inside `_flw_main()`: sample `flw_diffuseTex` -> `flw_fragColor = flw_vertexColor * flw_sampleColor` -> `flw_materialFragment()` -> crumbling -> `flw_shaderLight()` -> `color = flw_fragColor` -> discard test -> `color.rgb *= _flw_diffuseFactor()` (vanilla-style directional darkening chosen by `flw_material.cardinalLightingMode`) -> overlay mix -> `color *= texture(flw_lightTex, clamp(flw_fragLight, 0.5/16.0, 15.5/16.0))` -> debug -> `color = flw_fogFilter(color)` -> `_flw_outputColor = color`.

So the unlit albedo is `flw_fragColor` right after `flw_materialFragment()`; `flw_shaderLight()` may multiply AO into `flw_fragColor.rgb`.

#### Uniform blocks

Binding points (`FLW\backend\engine\uniform\Uniforms.java`): `_FlwFrameUniforms`=0, `_FlwFogUniforms`=1, `_FlwOptionsUniforms`=2, `_FlwPlayerUniforms`=3, `_FlwLevelUniforms`=4. All `layout(std140)`. Bound with `GL32.glBindBufferRange(35345 /*UNIFORM_BUFFER*/, index, ...)` in `UniformBuffer.bind()`. `Uniforms.update(RenderContext)` calls `FrameUniforms.update`, `PlayerUniforms.update`, `LevelUniforms.update`.

| block (FLW-GLSL `internal\uniforms\`) | fields |
|---|---|
| `frame.glsl` `_FlwFrameUniforms` | `FrustumPlanes flw_frustumPlanes; _FlwCullData _flw_cullData {znear, zfar, P00, P11, pyramidWidth, pyramidHeight, pyramidLevels, useMin}; mat4 flw_view, flw_viewInverse, flw_viewPrev, flw_projection, flw_projectionInverse, flw_projectionPrev, flw_viewProjection, flw_viewProjectionInverse, flw_viewProjectionPrev; ivec4 _flw_renderOrigin; vec4 _flw_cameraPos, _flw_cameraPosPrev, _flw_cameraLook, _flw_cameraLookPrev; vec2 flw_cameraRot, flw_cameraRotPrev; vec2 flw_viewportSize; float flw_aspectRatio, flw_defaultLineWidth, flw_viewDistance; uint flw_ticks; float flw_partialTick, flw_renderTicks, flw_renderSeconds, flw_systemSeconds; uint flw_systemMillis, flw_cameraInFluid, flw_cameraInBlock, _flw_debugMode; float _flw_oitNoise;` Macros: `flw_renderOrigin`, `flw_cameraPos`, `flw_cameraLook`, `flw_cameraPosPrev`, `flw_cameraLookPrev` |
| `fog.glsl` `_FlwFogUniforms` | `vec4 flw_fogColor; vec2 flw_fogRange; int flw_fogShape;` |
| `level.glsl` `_FlwLevelUniforms` | `vec4 flw_skyColor, flw_cloudColor, _flw_light0Direction, _flw_light1Direction; uint flw_levelDay; float flw_timeOfDay; uint flw_levelHasSkyLight; float flw_sunAngle, flw_moonBrightness; uint flw_moonPhase, flw_isRaining; float flw_rainLevel; uint flw_isThundering; float flw_thunderLevel, flw_skyDarken; uint flw_constantAmbientLight, flw_dimension;` |
| `player.glsl` `_FlwPlayerUniforms` | `vec4 _flw_eyePos, flw_teamColor; vec2 flw_eyeBrightness; float flw_heldLight; uint flw_playerEyeInFluid, flw_playerEyeInBlock, flw_playerCrouching, flw_playerSleeping, flw_playerSwimming, flw_playerFallFlying, flw_shiftKeyDown, flw_gameMode;` |
| `options.glsl` `_FlwOptionsUniforms` | brightness, fov, distortion, glint speed/strength, biome blend, smooth lighting, view bobbing, accessibility options |

`FrameUniforms.update(RenderContext context)` fills the matrices **entirely from the context**:

```java
VIEW.set(context.modelView());        VIEW.translate(-camX, -camY, -camZ);
PROJECTION.set(context.projection());
VIEW_PROJECTION.set(context.viewProjection()); VIEW_PROJECTION.translate(-camX, -camY, -camZ);
CAMERA_POS.set(camX, camY, camZ);     // camera.getPosition() - renderOrigin
```

`context.modelView()` is expected to be a camera-relative (rotation-only) view matrix, as vanilla supplies. It also calls `setPrev()` first on every update, reads `camera.getLookVector()`, `getXRot()`, `getYRot()`, `isInitialized()`, `getEntity().level()`, `getBlockPosition()`, and `((LevelRendererAccessor) context.renderer()).flywheel$getTicks()`.

#### Can a third party change fragment outputs or supply another pipeline?

| route | supported? | exact code |
|---|---|---|
| Official hook for extra fragment outputs | **No.** | `common.frag` declares one output; `PipelineCompiler.create` has no parameter for it |
| Official depth-only / shadow pass | **No.** | `Engine` has only `render` and `renderCrumbling`. `ShadersModHelper.isRenderingShadowPass()` exists but nothing in Flywheel or Create calls it |
| Custom material fragment code | Yes, per material only | `MaterialShaders.fragmentSource()` -> `flw_materialFragment()`. It can change `flw_fragColor`, `flw_fragOverlay`, `flw_fragLight`; it cannot add outputs (GLSL allows declaring a global `out` there, but nothing sets draw buffers for it and it would apply only to materials using that shader) |
| Replace `internal/common.frag` (or the two `main.frag`) from a resource pack | Works by construction, not an API | `ShaderSources.SourceFinder.load` uses `ResourceManager.getResource` |
| Supply another `Pipeline` to the built-in draw managers | Not without a mixin/accessor | `PipelineCompiler.create` is package-private; `IndirectPrograms` and `InstancingPrograms` build it only from `Pipelines.INDIRECT` / `Pipelines.INSTANCING` |
| Your own backend and `Engine` | **Yes, official** | `Backend.REGISTRY`, `SimpleBackend.builder()` |

---

### A5. Lighting in Flywheel

There are **no 3D textures**. Light is a flat buffer of per-section blocks plus a lookup table.

| file | class | method / field | finding |
|---|---|---|---|
| `FLW\backend\engine\LightStorage.java` | `LightStorage implements Effect` | `BLOCKS_PER_SECTION = 5832` (18^3: a section plus a 1-block border); `SOLID_SIZE_BYTES = ceilingDiv(5832, 32) * 4`; `SECTION_SIZE_BYTES = SOLID_SIZE_BYTES + 5832` | Each tracked section stores a solid-block bitmask and one light byte per block |
| same | same | `sections(LongSet sections)` | Receives the union of sections requested by all `ShaderLightVisual`s (called from `Engine.lightSections`) |
| same | same | `onLightUpdate(long section)` | Records a dirty section (from `Engine.onLightUpdate`, fed by `ClientChunkCacheMixin`) |
| same | same | `<C> Plan<C> createFramePlan()` | Off-thread each frame: drop unrequested sections, collect new ones, re-collect any tracked section within +-1 of an updated one, via `collectSection(long)` |
| `FLW\backend\engine\LightDataCollector.java` | `LightDataCollector` | `static LightDataCollector of(LevelAccessor level)` | Uses `level.getLightEngine().getLayerListener(LightLayer.SKY / BLOCK)`. `Fast` variant reads `DataLayer`s straight out of the light engine through the accessor mixins; otherwise `Slow` |
| `FLW\backend\engine\LightLut.java` | `LightLut` | used through `lut.add / remove / prune / flatten` | Three-level table (the debug visual walks `Layer<Layer<IntLayer>>` indexed Y, X, Z) mapping section position -> arena index |
| `FLW\backend\engine\indirect\LightBuffers.java` | `LightBuffers` | `flush(StagingBuffer, LightStorage)`, `bind()` | Indirect: SSBOs at binding 5 (LUT) and 6 (sections) |
| `FLW\backend\engine\instancing\InstancedLight.java` | `InstancedLight` | `flush(LightStorage)`, `bind()` | Instancing: two `R32UI` buffer textures on units `LIGHT_LUT` (T5), `LIGHT_SECTIONS` (T6) |
| FLW-GLSL `internal\api_impl.glsl` | - | `bool flw_light(vec3 worldPos, vec3 normal, out FlwLightAo light);` `bool flw_lightFetch(ivec3 blockPos, out vec2 light);` | Shader API. `FlwLightAo { vec2 light; float ao; }` |
| FLW-GLSL `light\flat.glsl`, `smooth.glsl`, `smooth_when_embedded.glsl` | - | `void flw_shaderLight()` | `flw_fragLight = max(flw_fragLight, light.light)` and, if `flw_material.ambientOcclusion`, `flw_fragColor.rgb *= light.ao`. `smooth_when_embedded` does this only under `#ifdef FLW_EMBEDDED` |
| `FLW-API\lib\material\SimpleMaterial.java` | `SimpleMaterial.Builder` | constructor defaults | `light = LightShaders.SMOOTH_WHEN_EMBEDDED`, `fog = FogShaders.LINEAR`, `cutout = CutoutShaders.OFF`, `texture = InventoryMenu.BLOCK_ATLAS`, `depthTest = LEQUAL`, `transparency = OPAQUE` |
| `FLW\backend\compile\LightSmoothness.java` | enum | `FLAT(0), TRI_LINEAR(1), SMOOTH(2), SMOOTH_INNER_FACE_CORRECTED(2, true)` | Compiled in as `_FLW_LIGHT_SMOOTHNESS` (+ `_FLW_INNER_FACE_CORRECTION`). Config `flw_backends.lightSmoothness`, default `SMOOTH` |

How light reaches non-embedded instances: per-instance `light` written on the CPU by the visual (for example `vec2(instance.light) / 256.` in the instance vertex shader), then the vanilla lightmap texture.

How embeddings (contraptions) get light: the visual implements `ShaderLightVisual` and reports sections to its `SectionCollector`; Flywheel uploads those sections; the fragment shader, compiled with `FLW_EMBEDDED`, samples real-world light at the **transformed world position** each frame. The end product is still a vanilla block/sky pair fed to the vanilla lightmap.

Light update listeners in `VisualizationManagerImpl.onLightUpdate(SectionPos, LightLayer)`: `engine.onLightUpdate(...)`, then `blockEntities / entities / effects .onLightUpdate(longPos)`.

---

### A6. Shader-mod compatibility code

| file | class | method | finding |
|---|---|---|---|
| `FLW\impl\compat\CompatMod.java` | `enum CompatMod` | `EMBEDDIUM("embeddium"), IRIS("iris"), SODIUM("sodium")` | Detection is by mod id through `LoadingModList.get().getModFileById(modId) != null` (`FlwImplXplatImpl.isModLoaded`). **`oculus` is not referenced anywhere** |
| `FLW\impl\compat\IrisCompat.java` | `IrisCompat` | `isShaderPackInUse()`, `isRenderingShadowPass()` | `IrisApi.getInstance().isShaderPackInUse()` / `.isRenderingShadowPass()` |
| `FLW\impl\compat\OptifineCompat.java` | `OptifineCompat` | static init | Reflection on `net.optifine.shaders.Shaders` fields `shaderPackLoaded`, `isShadowPass` |
| `FLW\impl\FlwLibLinkImpl.java` | `FlwLibLinkImpl` | `isShaderPackInUse()`, `isRenderingShadowPass()` | Iris first, then OptiFine, else `false` |
| `FLW-API\lib\util\ShadersModHelper.java` | `ShadersModHelper` | `IS_IRIS_LOADED`, `IS_OPTIFINE_INSTALLED`, `static boolean isShaderPackInUse()`, `static boolean isRenderingShadowPass()` | The public facade |
| `FLW\backend\Backends.java` | `Backends` | `supported` suppliers | **The whole reaction: both built-in backends report unsupported while a shader pack is in use.** `chooseBackend()` then lands on `flywheel:off` |
| `FLW\impl\compat\SodiumCompat.java` | `SodiumCompat` | `onSetBlockEntityVisualizer(...)` | Adds a Sodium `BlockEntityRenderPredicate` `(getter, pos, be) -> !VisualizationHelper.tryAddBlockEntity(be)` per visualized block entity type |
| `FLW\impl\compat\EmbeddiumCompat.java` | `EmbeddiumCompat` | `init()` | `ChunkDataBuiltEvent.BUS.addListener(event -> event.getDataBuilder().removeBlockEntitiesIf(VisualizationHelper::tryAddBlockEntity))` |

What this tells you about Flywheel's expectations of another renderer:

- With a foreign shader pipeline, Flywheel expects to be **off**, and content mods to fall back to vanilla `MultiBufferSource` rendering. That is what Create does (B4).
- A terrain replacement must stop visualized block entities reaching its own block entity list. In vanilla this is `SectionCompilerMixin`; Sodium and Embeddium get explicit hooks. A WorldRender section builder needs the same: call `VisualizationHelper.tryAddBlockEntity(blockEntity)` and skip the block entity when it returns `true`. This call also *creates* the visual (`manager.blockEntities().queueAdd(blockEntity)`); `LevelChunkMixin.setBlockEntity` queues an add as well.
- Backend selection is only re-run on resource reload end and `LevelRenderer.allChanged()`. A `supported` supplier that changes value at runtime needs one of those to take effect.

---

### A7. Threading

| file | class | method | finding |
|---|---|---|---|
| `FLW\impl\task\FlwTaskExecutor.java` | `FlwTaskExecutor` | `get()` / `AtomicLazy.initialize()` | `workerThreads` config: `0` -> `SerialTaskExecutor.INSTANCE`; `-1` -> `clamp(max(cpus / 3, cpus - 6), 1, 10)`; else clamped. Creates `new ParallelTaskExecutor("Flywheel", threadCount)`; thread names `"Flywheel Task Executor #i"` |
| `FLW\impl\task\TaskExecutorImpl.java` | interface | `boolean syncUntil(BooleanSupplier)`, `boolean syncWhile(BooleanSupplier)`, `void syncPoint()` | Main-thread sync primitives. `ParallelTaskExecutor.syncUntil` runs queued main-thread tasks until the condition holds |
| `FLW\impl\visualization\VisualizationManagerImpl.java` | `VisualizationManagerImpl` | `tick()` | `syncUntil(frameFlag::isRaised)`, lower it, `syncUntil(tickFlag::isRaised)`, lower it, then start `tickPlan` |
| same | same | `beginFrame(RenderContext)` (private; via `onStartLevelRender`) | `syncUntil(tickFlag::isRaised)`, `frameFlag.lower()`, `frameLimiter.tick()`, start `framePlan` with the context. **Returns immediately; the plan runs on workers while vanilla renders terrain and entities** |
| same | same | `render(RenderContext)` (private; via `afterEntities`) | `syncUntil(frameFlag::isRaised)` - **the frame sync point** - then `engine.render(context)` on the render thread |
| same | `LateInit` | constructor | `framePlan` = (if `engine.updateRenderOrigin(ctx.camera())` then recreate all visuals, else update: `blockEntities / entities / effects .framePlan`) -> collect GPU light sections into `engine.lightSections(out)` -> `engine.createFramePlan()` -> `RaisePlan.raise(frameFlag)` |
| same | `LateInit` | `createVisualFrameContext(RenderContext ctx)` | Builds the `DynamicVisual.Context` frustum from `ctx.viewProjection()` translated by `renderOrigin - cameraPos`. **Visuals see only the main camera frustum** |
| `FLW\backend\engine\EngineImpl.java` | `EngineImpl` | `createFramePlan()` | `drawManager.createFramePlan().and(lightStorage.createFramePlan())` |
| `FLW\backend\engine\DrawManager.java` | `DrawManager` | `createFramePlan()` | `ForEachPlan.of(() -> new ArrayList<>(instancers.values()), AbstractInstancer::parallelUpdate)` |
| same | same | `getInstancer(...)` | `ConcurrentHashMap.computeIfAbsent`; GL initialisation is deferred to `render()` through `initializationQueue` |
| `FLW\impl\visualization\VisualManagerImpl.java` | - | `framePlan(VisualizationContext)` | `processQueue(...)` (adds/removes/updates) then `storage.framePlan()` |

Off the render thread: visual creation and deletion, `DynamicVisual.planFrame`, `TickableVisual.planTick`, instance writes, instancer parallel update, light section collection. On the render thread: everything in `Engine.render` and `renderCrumbling`, all GL.

There is no `flushPlan` in this version; the sync mechanism is the `Flag` / `RaisePlan` pair above.

`VisualizationManagerImpl.render` does not lower `frameFlag`, so calling `afterEntities` more than once between two `onStartLevelRender` calls does not block. Each call re-runs `Uniforms.update`, `EnvironmentStorage.flush` and the full `DrawManager.render`.

---

## B. Create

Create decides between its two paths with one call everywhere: `VisualizationManager.supportsVisualization(level)`. That is `BackendManager.isBackendOn() && level.isClientSide() && (level instanceof VisualizationLevel l && l.supportsVisualization() || level == Minecraft.getInstance().level)` (`VisualizationManagerImpl.supportsVisualization`).

### B1. Contraption rendering

Entity types (`CREATE\AllEntityTypes.java`):

| field | entity class | renderer | visual |
|---|---|---|---|
| `ORIENTED_CONTRAPTION` (`"contraption"`) | `OrientedContraptionEntity` | `OrientedContraptionEntityRenderer` | `ContraptionVisual` |
| `CONTROLLED_CONTRAPTION` (`"stationary_contraption"`) | `ControlledContraptionEntity` | `ContraptionEntityRenderer` | `ContraptionVisual` |
| `GANTRY_CONTRAPTION` (`"gantry_contraption"`) | `GantryContraptionEntity` | `ContraptionEntityRenderer` | `ContraptionVisual` |
| `CARRIAGE_CONTRAPTION` (`"carriage_contraption"`) | `CarriageContraptionEntity` | `CarriageContraptionEntityRenderer` | `CarriageContraptionVisual` |

All four are registered with `.visual(() -> XVisual::new)`, which is `visual(factory, true)` in `CREATE\foundation\data\CreateEntityBuilder.java`: `renderNormally = true`, so `skipVanillaRender(entity)` is `false`. **With Flywheel on, the vanilla entity renderer still runs for every contraption, in addition to the visual.** Visualizers are registered in `FMLClientSetupEvent` (`CreateEntityBuilder.registerVisualizer()`, `CreateBlockEntityBuilder.registerVisualizer()`).

#### Vanilla-side renderer (both modes)

| file (under CREATE) | class | method | finding |
|---|---|---|---|
| `content\contraptions\render\ContraptionEntityRenderer.java` | `ContraptionEntityRenderer<C extends AbstractContraptionEntity> extends EntityRenderer<C>` | `shouldRender(C entity, Frustum frustum, double cameraX, double cameraY, double cameraZ)` | False if `getContraption() == null`, `!isAliveOrStale()`, `!isReadyForRender()`; then vanilla frustum test |
| same | same | `render(C entity, float yaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffers, int overlay)` | 1. `matrices.setup(poseStack, entity)`. 2. **Only if `!VisualizationManager.supportsVisualization(level)`**: for each `RenderType.chunkBufferLayers()`, `getBuffer(contraption, renderWorld, renderType)` then `sbb.transform(matrices.getModel()).useLevelLight(level, matrices.getWorld()).renderInto(poseStack, buffers.getBuffer(renderType))`. 3. Always: `BlockEntityRenderHelper.renderBlockEntities(clientContraption.renderedBlockEntityView, ..., renderWorld, level, matrices.getModelViewProjection(), matrices.getLight(), buffers, AnimationTickHolder.getPartialTicks())`. 4. Always: `renderActors(...)`. 5. `matrices.clear()` |
| same | same | `public static SuperByteBuffer getBuffer(Contraption contraption, VirtualRenderWorld renderWorld, RenderType renderType)` | Cached in `SuperByteBufferCache` compartment `CONTRAPTION`, key `Pair.of(contraption, renderType)` |
| same | same | `buildStructureBuffer(...)` (private static) | Meshes with `ModelBlockRenderer.tesselateBlock(renderWorld, model, state, pos, poseStack, sbbBuilder, true, random, randomSeed, OverlayTexture.NO_OVERLAY, modelData, layer)` into a `ShadedBlockSbbBuilder`, for every block whose model's `getRenderTypes(...)` contains the layer. Positions are contraption-local |
| same | same | `renderActors(...)` (private static) | For each `c.getActors()` pair with a non-null context: `MovementBehaviour.REGISTRY.get(blockInfo.state())`, skip if `c.isHiddenInPortal(pos)`, translate the model stack, `movementBehaviour.renderInContraption(context, renderWorld, matrices, buffer)` |
| `content\contraptions\render\ContraptionMatrices.java` | `ContraptionMatrices` | `void setup(PoseStack viewProjection, AbstractContraptionEntity entity)` (package-private) | `model` = `entity.applyLocalTransforms(model, partialTicks)`; `modelViewProjection` = incoming pose * model; `world` = translation to the lerped entity position (`xOld..getX()`); `light = world * model`. Getters: `getModelViewProjection()`, `getViewProjection()`, `getModel()`, `getWorld()`, `getLight()` |
| `foundation\render\BlockEntityRenderHelper.java` | `BlockEntityRenderHelper` | `renderBlockEntities(List<BlockEntity>, BitSet shouldRenderBEs, BitSet erroredBEsOut, @Nullable VirtualRenderWorld renderLevel, Level realLevel, PoseStack ms, @Nullable Matrix4f lightTransform, MultiBufferSource buffer, float pt)` | Skips a block entity when `supportsVisualization(realLevel) && VisualizationHelper.skipVanillaRender(blockEntity)`. Otherwise calls the normal `BlockEntityRenderer.render(...)`. Light = real-world light at the transformed position (`getLightPos`), pushed with `renderLevel.setExternalLight(...)`, then `LevelRenderer.getLightColor(renderLevel, pos)` |
| `content\contraptions\render\ClientContraption.java` | `ClientContraption` | constructor, `getRenderLevel()`, `getMatrices()`, `getRenderedBlocks()`, `getBlockEntity(BlockPos localPos)`, `renderedBlockEntityView`, `structureVersion()`, `childrenVersion()`, `invalidateStructure()`, `invalidateChildren()` | Owns the `VirtualRenderWorld`, the block entity instances created in it, and version counters. `invalidateStructure()` evicts the cached `SuperByteBuffer`s and bumps `structureVersion` |
| same | same | `setupRenderLevelAndRenderedBlockEntities()` (private) | For each `contraption.getBlocks().values()`: `renderLevel.setBlock(...)`, create the block entity, and add it to the rendered list unless `movementBehaviour.disableBlockEntityRendering()`. Ends with `renderLevel.runLightEngine()` |
| `foundation\virtualWorld\VirtualRenderWorld.java` | `VirtualRenderWorld extends Level implements VisualizationLevel` | `VirtualRenderWorld(Level level, int minBuildHeight, int height, Vec3i biomeOffset, Runnable onBlockUpdated)`, `setExternalLight(int)`, `resetExternalLight()`, `runLightEngine()`, `getBrightness(LightLayer, BlockPos)`, `getModelData(BlockPos)`, `getBlockState`, `getBlockEntity`, `getLightEngine()` | A real `Level` with its own light engine, holding contraption-local blocks. `ClientContraption` overrides `supportsVisualization()` to `VisualizationManager.supportsVisualization(level)` of the real level |

#### Flywheel-side visual (backend on)

| file | class | method | finding |
|---|---|---|---|
| `content\contraptions\render\ContraptionVisual.java` | `ContraptionVisual<E extends AbstractContraptionEntity> extends AbstractEntityVisual<E> implements DynamicVisual, TickableVisual, ShaderLightVisual` | constructor | `embedding = ctx.createEmbedding(Vec3i.ZERO)` |
| same | same | `setupStructure(ClientContraption)` (private) | Builds **one model for the whole structure**: `new BlockModelBuilder(modelWorld, blocks.positions()).materialFunc(...).build()`, then one `TransformedInstance` from `embedding.instancerProvider().instancer(InstanceTypes.TRANSFORMED, model)`. Materials from `ModelUtil.getMaterial(renderType, shaded, ao)`, with `CardinalLightingMode.ENTITY` rewritten to `CHUNK` |
| same | same | `setupChildren(...)` / `setupVisualizer(T be, float partialTicks)` | For each rendered block entity with a registered visualizer: `visualizer.createVisual(this.embedding, be, partialTicks)`. Children use the same visual classes as in the world, inside the embedding |
| same | same | `setupActor(...)` | `movementBehaviour.createVisual(this.embedding, renderLevel, context)` -> `ActorVisual` |
| same | same | `setEmbeddingMatrices(float partialTick)` (private) | Translate to lerped entity position (`xo..getX()`, or current position when `entity.isPrevPosInvalid()`) minus `renderOrigin()`, then `entity.applyLocalTransforms(contraptionMatrix, partialTick)`, then `embedding.transforms(pose, normal)`. **Called every frame from `beginFrame`** |
| same | same | `checkAndUpdateLightSections()` (private) | Sections covering `entity.getBoundingBox()` inflated by `lightPaddingBlocks` (1; 2 for carriages) -> `sectionCollector.sections(longSet)` |
| same | same | `planFrame()` / `planTick()` | Runs own `beginFrame`, then actors and child dynamic/tickable visuals |
| `content\contraptions\render\ActorVisual.java` | `abstract class ActorVisual implements Visual` | `ActorVisual(VisualizationContext visualizationContext, BlockAndTintGetter world, MovementContext context)`, `tick()`, `beginFrame()`, `localBlockLight()` | Base for actor visuals (for example `DrillActorVisual`) |
| `api\behaviour\movement\MovementBehaviour.java` | `interface MovementBehaviour` | `SimpleRegistry<Block, MovementBehaviour> REGISTRY`; `default boolean disableBlockEntityRendering()`; `default void renderInContraption(MovementContext context, VirtualRenderWorld renderWorld, ContraptionMatrices matrices, MultiBufferSource buffer)`; `default ActorVisual createVisual(VisualizationContext visualizationContext, VirtualRenderWorld simulationWorld, MovementContext movementContext)` | The two actor render hooks. Implementations of `renderInContraption` typically guard themselves, e.g. `DrillMovementBehaviour`: `if (!VisualizationManager.supportsVisualization(context.world)) DrillRenderer.renderInContraption(...)` |
| `content\kinetics\drill\DrillRenderer.java` | `DrillRenderer` | `renderInContraption(...)` | Typical actor draw: `CachedBuffers.partial(...).transform(matrices.getModel())...light(LevelRenderer.getLightColor(renderWorld, context.localPos)).useLevelLight(context.world, matrices.getWorld()).renderInto(matrices.getViewProjection(), buffer.getBuffer(RenderType.solid()))` |
| `api\behaviour\interaction\MovingInteractionBehaviour.java` | `abstract class MovingInteractionBehaviour` | `REGISTRY` | Interaction only. No render methods (searched for "render") |

#### SuperByteBuffer (Catnip)

| file (under CATNIP `render\`) | class | method | finding |
|---|---|---|---|
| `SuperByteBuffer.java` | `interface SuperByteBuffer extends TransformStack<SuperByteBuffer>` | `void renderInto(PoseStack ms, VertexConsumer consumer);` `light(int)`, `useLevelLight(BlockAndTintGetter level)`, `useLevelLight(BlockAndTintGetter level, Matrix4f lightTransform)`, `color(...)`, `disableDiffuse()`, `shiftUV...`, `overlay(int)`, `reset()` | A CPU template mesh re-transformed and re-emitted into a `VertexConsumer` every frame |
| `ShadeSeparatingSuperByteBuffer.java` | `ShadeSeparatingSuperByteBuffer implements SuperByteBuffer` | `renderInto(PoseStack input, VertexConsumer builder)` | Per vertex: transform position and normal by `input.last() * transforms.last()`, optional UV shift, light = template light maxed with custom light and with world light looked up at the transformed position, then `builder.addVertex(...).setColor(r, g, b, a).setUv(u, v).setOverlay(overlay).setLight(light).setNormal(...)` |
| same | same | same, line 116 | `boolean applyDiffuse = !disableDiffuse && !ShadersModHelper.isShaderPackInUse();` When true, **directional shading is multiplied into the vertex colour on the CPU** using `RenderSystemAccessor.catnip$getShaderLightDirections()` |
| `SuperBufferFactory.java` | `SuperBufferFactory` | `createForBlock(BlockState)`, `createForBlock(BakedModel, BlockState)`, `createForBlock(BakedModel model, BlockState state, @Nullable PoseStack poseStack)`, `create(MeshData)` | Meshes with Flywheel's `BakedModelBufferer.bufferModel(model, BlockPos.ZERO, EmptyVirtualBlockGetter.FULL_DARK, state, poseStack, sbbBuilder)` |
| `CachedBuffers.java` | `CachedBuffers` | `block(BlockState)`, `block(Compartment<BlockState>, BlockState)`, `partial(PartialModel, BlockState)`, `partialFacing(...)`, `partialDirectional(...)`; compartments `GENERIC_BLOCK`, `PARTIAL`, `DIRECTIONAL_PARTIAL` | Cache front end |
| `SuperByteBufferCache.java` | `SuperByteBufferCache` | `getInstance()`, `registerCompartment(...)`, `get(Compartment<T>, T key, Callable<SuperByteBuffer>)`, `invalidate(...)` | Guava caches per compartment. `PonderClient.invalidateRenderers()` clears all on level load/unload |
| `ShadedBlockSbbBuilder.java` | `ShadedBlockSbbBuilder implements VertexConsumer` (`@Deprecated(forRemoval = true)`) | `begin()`, `end()`, `putBulkData(...)` | `BufferBuilder` in `DefaultVertexFormat.BLOCK`, quads; records where shaded/unshaded quads switch |

Render types used for contraption structure: exactly `RenderType.chunkBufferLayers()` obtained from the entity `MultiBufferSource`. Actors and kinetics use `RenderType.solid()`, `cutoutMipped()` and so on, also from the entity/block-entity buffer source.

#### Lighting of a moving contraption

| mode | mechanism | code |
|---|---|---|
| Backend on, structure and child visuals | GPU: sections around the entity AABB uploaded; fragment shader samples world light at the transformed position | `ContraptionVisual.checkAndUpdateLightSections()`; `light/smooth_when_embedded.glsl` |
| Backend off, structure | CPU per vertex per frame: `useLevelLight(level, matrices.getWorld())` | `ContraptionEntityRenderer.render`; `ShadeSeparatingSuperByteBuffer.renderInto` |
| Both, vanilla block entity renderers | One packed light per block entity from the real world at the transformed block centre, maxed with the virtual level's own light | `BlockEntityRenderHelper.renderBlockEntities`; `VirtualRenderWorld.getBrightness` |
| Both, actors | `LevelRenderer.getLightColor(renderWorld, context.localPos)` plus `useLevelLight` | e.g. `DrillRenderer.renderInContraption` |

---

### B2. Kinetic block entities and other machinery

#### Kinetics

| file (under CREATE) | class | method | finding |
|---|---|---|---|
| `content\kinetics\base\KineticBlockEntityRenderer.java` | `KineticBlockEntityRenderer<T extends KineticBlockEntity> extends SafeBlockEntityRenderer<T>` | `renderSafe(T be, float partialTicks, PoseStack ms, MultiBufferSource buffer, int light, int overlay)` | First line: `if (VisualizationManager.supportsVisualization(be.getLevel())) return;`. Otherwise `renderRotatingBuffer(be, getRotatedModel(be, state), ms, buffer.getBuffer(type), light)` |
| same | same | `getRenderType(T be, BlockState state)` | Last chunk layer the block model declares (searching `RenderType.chunkBufferLayers()` reversed); default `RenderType.cutoutMipped()` |
| same | same | `static float getAngleForBe(KineticBlockEntity be, final BlockPos pos, Axis axis)` | `((time * be.getSpeed() * 3f / 10 + offset) % 360) / 180 * PI`, `time = AnimationTickHolder.getRenderTime(be.getLevel())`. CPU rotation for the fallback path |
| same | same | `kineticRotationTransform(SuperByteBuffer buffer, KineticBlockEntity be, Axis axis, float angle, int light)` | `buffer.light(light); buffer.rotateCentered(angle, ...)`, plus overstress colour tint |
| `content\kinetics\base\KineticBlockEntityVisual.java` | `abstract class KineticBlockEntityVisual<T extends KineticBlockEntity> extends AbstractBlockEntityVisual<T>` | `rotationOffset(BlockState, Axis, Vec3i)`, `shouldOffset(Axis, Vec3i)`, `rotationAxis(BlockState)`, `applyOverstressEffect(KineticBlockEntity, RotatingInstance...)` | Base class for kinetic visuals |
| `content\kinetics\base\RotatingInstance.java` | `RotatingInstance extends ColoredLitOverlayInstance` | fields `rotationAxisX/Y/Z` (byte), `x, y, z`, `rotationalSpeed` (deg/s), `rotationOffset` (deg), `rotation` (Quaternionf); `SPEED_MULTIPLIER = 6`; `setup(KineticBlockEntity ...)` | Instance data is **speed and offset, not an angle** |
| `assets\create\flywheel\instance\rotating.vert` | - | `flw_instanceVertex(in FlwInstance instance)` | `float degrees = instance.offset + flw_renderSeconds * instance.speed;` then two quaternion rotations about the block centre. **The angle is evaluated on the GPU each frame** |
| `content\kinetics\base\SingleAxisRotatingVisual.java`, `OrientedRotatingVisual.java` | - | `of(PartialModel)`, `ofZ(...)`, `backHorizontal(...)` returning `SimpleBlockEntityVisualizer.Factory<T>` | Generic visual factories |

#### Create's Flywheel instance types (`CREATE\foundation\render\AllInstanceTypes.java`)

| field | instance class | vertex shader | cull shader | layout |
|---|---|---|---|---|
| `ROTATING` | `RotatingInstance` | `create:instance/rotating.vert` | `create:instance/cull/rotating.glsl` | `color` 4x unorm8, `light` 2x i16, `overlay` 2x i16, `rotation` vec4, `pos` vec3, `speed` float, `offset` float, `axis` 3x snorm8 |
| `SCROLLING` | `ScrollInstance` | `create:instance/scrolling.vert` | `create:instance/cull/scrolling.glsl` | `color`, `light`, `overlay`, `pos` vec3, `rotation` vec4, `speed` vec2, `diff` vec2, `scale` vec2, `offset` vec2 |
| `SCROLLING_TRANSFORMED` | `ScrollTransformedInstance` | `create:instance/scrolling_transformed.vert` | `create:instance/cull/scrolling_transformed.glsl` | `pose` mat4, `color`, `light`, `overlay`, `speed`, `diff`, `scale`, `offset` (vec2 each) |
| `FLUID` | `FluidInstance` | `create:instance/fluid.vert` | `create:instance/cull/fluid.glsl` | `pose` mat4, `color`, `light`, `overlay`, `progress`, `vScale`, `v0` (floats) |

All built with `SimpleInstanceType.builder(...)`. Complete list of `assets\create\flywheel\`:

```
instance/fluid.vert
instance/rotating.vert
instance/scrolling.vert
instance/scrolling_transformed.vert
instance/cull/fluid.glsl
instance/cull/rotating.glsl
instance/cull/scrolling.glsl
instance/cull/scrolling_transformed.glsl
```

Create ships **no** Flywheel material, fog, cutout or light shaders and no fragment code for Flywheel. It also uses Flywheel's stock `InstanceTypes.TRANSFORMED` (contraption structure) and other `lib` types.

Users of the non-rotating types (by grep): `SCROLLING` / `SCROLLING_TRANSFORMED` / `FLUID` appear in `ElevatorPulleyVisual`, `HosePulleyVisual`, `RopePulleyVisual`, `GlassPipeVisual`, `BeltVisual`, `BlazeBurnerVisual`, `StandardBogeyVisual`.

Materials: Create builds `SimpleMaterial`s in three places - `ContraptionVisual` (above), `foundation\render\SpecialModels.java`, and `content\fluids\FluidMesh.java`:

```java
SimpleMaterial.builder()
    .cardinalLightingMode(CardinalLightingMode.OFF)
    .texture(sprite.atlasLocation())
    .transparency(Transparency.ORDER_INDEPENDENT)
    .build();
```

So Create pipe fluids go through Flywheel's OIT path.

#### Belts, tracks, trains, glue, fluids, overlays

| thing | backend off | backend on | files read |
|---|---|---|---|
| Belt | `BeltRenderer`: guarded by `if (!VisualizationManager.supportsVisualization(be.getLevel()))`, draws `SuperByteBuffer`s into `buffer.getBuffer(RenderType.solid())` | `BeltVisual` (uses `AllInstanceTypes.SCROLLING`) | `content\kinetics\belt\BeltRenderer.java` (grep of key lines); `BeltVisual.java` (existence and instance type only) |
| Track | `TrackRenderer`: `if (VisualizationManager.supportsVisualization(level)) return;` else `buffer.getBuffer(RenderType.cutoutMipped())` | `TrackVisual` | `content\trains\track\TrackRenderer.java` (grep); `TrackVisual.java` (existence only) |
| Train carriage | `CarriageContraptionEntityRenderer.render(...)`: returns early if `!entity.validForRender || entity.firstPositionUpdate`; `super.render` (contraption); bogeys through `bogey.getStyle().render(bogey.getSize(), partialTicks, ms, buffers, light, overlay, bogey.wheelAngle.getValue(partialTicks), bogey.bogeyData, true)` only when `!supportsVisualization` and not hidden in a portal. It **always** calls `bogey.updateCouplingAnchor(...)`, which the coupling renderer depends on | `CarriageContraptionVisual extends ContraptionVisual<CarriageContraptionEntity>`: bogeys as `BogeyVisual`s from `bogey.getStyle().createVisual(bogey.getSize(), visualizationContext, pt, true)`, posed each frame in `animate(float partialTick)` with `CarriageContraptionEntityRenderer.translateBogey(...)` | `content\trains\entity\CarriageContraptionEntityRenderer.java`, `CarriageContraptionVisual.java` (full) |
| Bogeys in world | `BogeyBlockEntityRenderer`, `BogeyRenderer`, `StandardBogeyRenderer` | `BogeyBlockEntityVisual`, `BogeyVisual`, `StandardBogeyVisual`, `BogeyVisualizer` | existence only (directory listing) |
| Carriage couplings | `CarriageCouplingRenderer.renderAll(ms, buffer, camera)` from `ClientEvents.onRenderWorld` at `AFTER_PARTICLES` | same | call site read; renderer body not read |
| Super glue | `SuperGlueRenderer.shouldRender(...)` returns `false`: the entity is never drawn. Selection outlines come from the Outliner | same | `content\contraptions\glue\SuperGlueRenderer.java` (full) |
| Fluids (tanks, streams, block entity renderers) | `FluidRenderer.renderFluidStream(FluidStack, Direction, float radius, float progress, boolean inbound, MultiBufferSource buffer, PoseStack ms, int light)` -> `FluidRenderHelper.getFluidBuilder(buffer)` = `buffer.getBuffer(PonderRenderTypes.fluid())`; that type uses `RENDERTYPE_TRANSLUCENT_SHADER`, `DefaultVertexFormat.BLOCK` | Pipe fluids: `GlassPipeVisual` + `FluidMesh` + `AllInstanceTypes.FLUID` (OIT) | `foundation\fluid\FluidRenderer.java` (first 60 lines), `CATNIP\render\FluidRenderHelper.java` line 77, `PonderRenderTypes.java` (grep) |
| Ghost blocks | `GhostBlockRenderer`: `BakedModelBufferer.bufferModel(..., (layer, shade) -> buffer.getEarlyBuffer(layer))`, or `buffer.getEarlyBuffer(RenderType.translucent())` wrapped in a `ColoringVertexConsumer` | same | `CATNIP\ghostblock\GhostBlockRenderer.java` (grep) |
| Outlines | `Outliner.getInstance().renderOutlines(ms, buffer, cameraPos, partialTicks)`; outlines use `PonderRenderTypes.outlineSolid()` (`RENDERTYPE_ENTITY_SOLID_SHADER`, `NEW_ENTITY`) and `PonderRenderTypes.outlineTranslucent(texture, cull)` (`RENDERTYPE_ENTITY_TRANSLUCENT[_CULL]_SHADER`) | same | `CATNIP\outliner\*.java` (grep), `ponder\net\createmod\ponder\PonderClient.java` |

Ghost blocks, outlines and Create's `AFTER_PARTICLES` overlays are drawn into `DefaultSuperRenderTypeBuffer.getInstance()` (`CATNIP\render\DefaultSuperRenderTypeBuffer.java`): three private `MultiBufferSource.BufferSource` phases (early, default, late), flushed with `buffer.draw()`. **This is not the vanilla `RenderBuffers` buffer source**, so a WorldRender that only wraps vanilla's `bufferSource()` will not see these vertices.

#### Custom vanilla `RenderType`s and core shaders

`CREATE\foundation\render\RenderTypes.java` (`RenderTypes extends RenderStateShard`):

| accessor | name | format | shader state | notes |
|---|---|---|---|---|
| `entitySolidBlockMipped()` | `create:entity_solid_block_mipped` | `NEW_ENTITY` | `RENDERTYPE_ENTITY_SOLID_SHADER` | `BLOCK_SHEET_MIPPED` |
| `entityCutoutBlockMipped()` | `create:entity_cutout_block_mipped` | `NEW_ENTITY` | `RENDERTYPE_ENTITY_CUTOUT_SHADER` | |
| `entityTranslucentBlockMipped()` | `create:entity_translucent_block_mipped` | `NEW_ENTITY` | `RENDERTYPE_ENTITY_TRANSLUCENT_CULL_SHADER` | translucent |
| `additive()` | `create:additive` | `BLOCK` | `RENDERTYPE_SOLID_SHADER` | `ADDITIVE_TRANSPARENCY`, `NO_CULL` |
| `itemGlowingSolid()` | `create:item_glowing_solid` | `NEW_ENTITY` | **`GLOWING_SHADER`** (custom) | |
| `itemGlowingTranslucent()` | `create:item_glowing_translucent` | `NEW_ENTITY` | **`GLOWING_SHADER`** (custom) | translucent |
| `chain(ResourceLocation)` | `chain_conveyor_chain` | `BLOCK` | `RENDERTYPE_CUTOUT_MIPPED_SHADER` | per-texture, memoized |
| `TRAIN_MAP` / `getTrainMap(ResourceLocation, boolean)` | `create_train_map` | `POSITION_COLOR_TEX_LIGHTMAP` | `RENDERTYPE_TEXT_SHADER` | map UI |

Users (by grep): `TrainMapRenderer`, `ChainConveyorRenderer`, `FactoryPanelRenderer`, `LinkBulbRenderer`, `NixieTubeRenderer`, `PartialItemModelRenderer`.

One custom core shader: `RenderTypes.Shaders.onRegisterShaders(RegisterShadersEvent event)` registers `new ShaderInstance(resourceProvider, Create.asResource("glowing_shader"), DefaultVertexFormat.NEW_ENTITY)`. Files: `assets\create\shaders\core\glowing_shader.json`, `.vsh`, `.fsh`. The fragment shader has a single output `out vec4 fragColor;` and computes `texture(Sampler0, texCoord0) * vertexColor * ColorModulator * lightMapColor`, then `linear_fog`.

Ponder's types (`CATNIP\render\PonderRenderTypes.java`): `outlineSolid()`, `outlineTranslucent(ResourceLocation, boolean)`, `fluid()`. All use vanilla shader states.

---

### B3. Create's rendering mixins and client event hooks

Config: `create\create.mixins.json` (plugin `CreateMixinPlugin` only gates the Xaero mixins).

| file (under CREATE `foundation\mixin\`) | target | method / injection | purpose |
|---|---|---|---|
| `client\LevelRendererMixin.java` | `LevelRenderer` | `destroyBlockProgress(ILnet/minecraft/core/BlockPos;I)V`, `INVOKE` of `BlockDestructionProgress.updateTick(I)V` shift AFTER | Adds extra positions to `destructionProgress` for multi-block breaking overlays |
| same | same | `removeProgress(BlockDestructionProgress)V`, RETURN | Removes them again |
| `client\BlockDestructionProgressMixin.java` | `BlockDestructionProgress` | adds `create$extraPositions` | Storage for the above |
| `client\GameRendererMixin.java` | `GameRenderer` | `pick(F)V`, TAIL | `BigOutlines.pick(); TrackBlockOutline.pickCurves();` (hit testing, not drawing) |
| `client\CameraMixin.java` | `Camera` | `setup(BlockGetter, Entity, ZZF)V`, `@ModifyArg` on `Camera.getMaxZoom(F)F` | Camera distance multiplier |
| `client\HumanoidArmorLayerMixin.java` | `HumanoidArmorLayer` | `renderArmorPiece(...)`, `INVOKE` of `ItemStack.getItem()`, cancellable | Custom armour rendering |
| `client\HumanoidModelMixin.java` | `HumanoidModel` | `setupAnim*` HEAD and RETURN | Skyhook pose |
| `client\PlayerRendererMixin.java` | `PlayerRenderer` | `getArmPose(...)`, `INVOKE_ASSIGN` of `getItemInHand` | Custom arm poses |
| `client\EntityContraptionInteractionMixin.java` | `Entity` | `move` (two injections), `spawnSprintParticle` TAIL | Step sounds, grounding and particles on contraptions. Not rendering |
| `client\HeavyBootsOnPlayerMixin.java` | `LocalPlayer` | `isUnderWater()Z` HEAD | Gameplay |
| `accessor\LevelRendererAccessor.java` | `LevelRenderer` | `@Accessor("cullingFrustum") create$getCullingFrustum()`, `@Accessor("capturedFrustum") create$getCapturedFrustum()` | Reads vanilla frustums |
| `accessor\EntityRenderDispatcherAccessor.java` | `EntityRenderDispatcher` | `@Accessor("renderers")` | Renderer map |

Create has **no** mixin into `renderLevel`, terrain rendering, section compilation, framebuffers or shaders.

Client events that draw or depend on a render stage:

| file | handler | event / stage | what it does |
|---|---|---|---|
| `CREATE\foundation\events\ClientEvents.java` | `onRenderWorld(RenderLevelStageEvent event)` | **`Stage.AFTER_PARTICLES`** | With `event.getPoseStack()` and `DefaultSuperRenderTypeBuffer.getInstance()`: `TrackBlockOutline.drawCurveSelection`, `TrackTargetingClient.render`, `CouplingRenderer.renderAll`, `CarriageCouplingRenderer.renderAll`, `CreateClient.SCHEMATIC_HANDLER.render`, `ChainConveyorInteractionHandler.drawCustomBlockSelection`; then `buffer.draw()`, `RenderSystem.enableCull()`, `ContraptionPlayerPassengerRotation.frame()` |
| `ponder\net\createmod\ponder\NeoForgePonderClient.java` | `ClientEvents.onRenderWorld(RenderLevelStageEvent event)` | **`Stage.AFTER_PARTICLES`** | `PonderClient.onRenderWorld(event.getPoseStack())`: `GHOST_BLOCKS.renderAll(ms, buffer, cameraPos)`, `Outliner.getInstance().renderOutlines(...)`, `buffer.draw()` |
| `CREATE\content\equipment\symmetryWand\SymmetryHandler.java` | `onRenderWorld(RenderLevelStageEvent event)` | **`Stage.AFTER_PARTICLES`** | Draws the symmetry wand mirror using `mc.renderBuffers()` |
| `CREATE\compat\sodium\SodiumCompat.java` | lambda in `init(IEventBus, IEventBus)` | **`Stage.AFTER_ENTITIES`** | Marks two animated sprites active for Sodium (`SpriteUtil.INSTANCE.markSpriteActive`). No drawing |
| `CREATE\foundation\events\ClientEvents.java` | `getFogDensity(ViewportEvent.RenderFog)`, `onCameraSetup(ViewportEvent.ComputeCameraAngles)`, `onRenderFrame(RenderFrameEvent.Pre)` | - | Fog and camera tweaks |
| `CREATE\foundation\render\RenderTypes.java` | `Shaders.onRegisterShaders(RegisterShadersEvent)` | - | Registers `create:glowing_shader` |
| `CREATE\foundation\events\ClientEvents.java` | `onTick(boolean isPreEvent)` | `ClientTickEvent.Pre/Post` | Calls `ContraptionHandler.tick(world)` (line 156) |

If WorldRender does not fire `RenderLevelStageEvent` with `AFTER_PARTICLES` and a valid `PoseStack`, the outlines, ghost blocks, schematics preview, couplings and track selection disappear, and `ContraptionPlayerPassengerRotation.frame()` stops running.

---

### B4. How Create detects shader mods and adapts

Create has no shader-mod detection of its own. A search of `create\com` and `ponder\net` for `ShadersModHelper`, `isShaderPackInUse`, `isRenderingShadowPass`, `IrisApi`, `irisshaders`, `oculus`, `OptiFine` finds two files:

| file | class | line | finding |
|---|---|---|---|
| `CATNIP\render\ShadeSeparatingSuperByteBuffer.java` | `ShadeSeparatingSuperByteBuffer` | 116 | `boolean applyDiffuse = !disableDiffuse && !ShadersModHelper.isShaderPackInUse();` - stops baking directional shade into vertex colours under a shader pack |
| `CREATE\content\equipment\bell\CustomRotationParticle.java` | `CustomRotationParticle` | 68 | `int brightness = ShadersModHelper.isShaderPackInUse() ? LightTexture.pack(12, 15) : getLightColor(partialTicks);` |

`CREATE\compat\Mods.java` has no Iris or Oculus entry (it has `SODIUM`).

Everything else is indirect: when Flywheel turns its backends off under Iris, `VisualizationManager.supportsVisualization(level)` becomes `false` and every Create renderer takes its `SuperByteBuffer` / `MultiBufferSource` branch.

Unrelated but visible: `CreateClient.checkGraphicsFanciness()` warns in chat when graphics mode is `GraphicsStatus.FABULOUS` ("Some of Create's visual features will not be available while Fabulous graphics are enabled!").

---

### B5. Reading contraption position, rotation and content from a third party

#### Enumerating loaded contraptions on the client

| file | class | member | finding |
|---|---|---|---|
| `CREATE\content\contraptions\ContraptionHandler.java` | `ContraptionHandler` | `public static WorldAttached<Map<Integer, WeakReference<AbstractContraptionEntity>>> loadedContraptions;` | Keyed by entity id, per level: `ContraptionHandler.loadedContraptions.get(level).values()` -> `Reference::get`, filter null. Filled from `CommonEvents.onEntityAdded(EntityJoinLevelEvent)` through `addSpawnedContraptionsToCollisionList`, moved into the map on the next `ContraptionHandler.tick(world)` (client: `ClientEvents.onTick`). Entries stay while `isAliveOrStale()` |
| vanilla (`MC\client\multiplayer\ClientLevel.java` line 269) | `ClientLevel` | `public Iterable<Entity> entitiesForRendering()` / `getEntitiesOfClass(AbstractContraptionEntity.class, aabb)` | Standard alternative; Create itself uses `level.getEntitiesOfClass(AbstractContraptionEntity.class, ...)` in `EntityContraptionInteractionMixin` |

#### Transform for the current partial tick

| file | class | method | finding |
|---|---|---|---|
| `CREATE\content\contraptions\AbstractContraptionEntity.java` | `abstract class AbstractContraptionEntity extends Entity implements IEntityWithComplexSpawn` | `@OnlyIn(Dist.CLIENT) public abstract void applyLocalTransforms(PoseStack matrixStack, float partialTicks);` | **The authoritative local rotation/offset.** Used by both `ContraptionMatrices.setup` and `ContraptionVisual.setEmbeddingMatrices` |
| same | same | `public Vec3 toGlobalVector(Vec3 localVec, float partialTicks)` and `(Vec3, float, boolean prevAnchor)` | Local -> world: subtract block centre of `BlockPos.ZERO`, `applyRotation`, add it back, add anchor |
| same | same | `public Vec3 toLocalVector(Vec3 localVec, float partialTicks)` and `(Vec3, float, boolean prevAnchor)` | World -> local |
| same | same | `public abstract Vec3 applyRotation(Vec3 localPos, float partialTicks);` `public abstract Vec3 reverseRotation(Vec3 localPos, float partialTicks);` | Rotation only |
| same | same | `public Vec3 getAnchorVec()` (= `position()`), `public Vec3 getPrevAnchorVec()`, `public Vec3 getPrevPositionVec()` (returns `position()` when `prevPosInvalid`, else `new Vec3(xo, yo, zo)`), `public boolean isPrevPosInvalid()` | Position inputs. Neither anchor is interpolated; lerp yourself as below |
| same | same | `public abstract ContraptionRotationState getRotationState();` (`asMatrix()` -> `Matrix3d`, `hasVerticalRotation()`, `getYawOffset()`) | Rotation as a matrix, used by collision |
| same | same | `public Contraption getContraption()`, `public boolean isReadyForRender()`, `public boolean isAliveOrStale()` | Gate rendering on these, as `shouldRender` does |
| `ControlledContraptionEntity.java` | - | `applyLocalTransforms` | `TransformStack.of(matrixStack).nudge(getId())`; if `getRotationAxis() != null`: `.center().rotateDegrees(getAngle(partialTicks), axis).uncenter()` |
| `OrientedContraptionEntity.java` | - | `applyLocalTransforms` | `translate(-.5f, 0, -.5f)`; reposition on cart or parent contraption; `.nudge(getId()).center().rotateYDegrees(getViewYRot(pt)).rotateZDegrees(getViewXRot(pt)).rotateYDegrees(getInitialYaw())...` |
| `gantry\GantryContraptionEntity.java` | - | `applyLocalTransforms` | Empty body (translation only, from entity position) |
| `content\trains\entity\CarriageContraptionEntity.java` | `public class CarriageContraptionEntity extends OrientedContraptionEntity` | - | Does **not** override `applyLocalTransforms` (grep finds none), so it uses `OrientedContraptionEntity`'s. Has `getCarriage()`, `validForRender`, `firstPositionUpdate`, `getInitialOrientation()`, `getLightProbePosition(float)` (seen used in the renderer) |

Exact recipe for a world-space model matrix, copied from `ContraptionVisual.setEmbeddingMatrices`:

```java
// x,y,z: if entity.isPrevPosInvalid() use entity.getX()/getY()/getZ(),
// else Mth.lerp(partialTick, entity.xo, entity.getX()) etc.  Subtract your own render origin.
poseStack.setIdentity();
poseStack.translate(x, y, z);
entity.applyLocalTransforms(poseStack, partialTick);
// poseStack.last().pose() / .normal() map contraption-local block coordinates to world
```

`ContraptionMatrices.translateToEntity` uses `entity.xOld / yOld / zOld` instead of `xo / yo / zo`. The two paths therefore differ slightly in which previous-position fields they lerp from.

`ClientContraption.getMatrices()` returns a `ContraptionMatrices` that is only valid between `setup` and `clear` inside `ContraptionEntityRenderer.render` (its Javadoc: "must be cleared and setup per-contraption per-frame"). Do not read it from outside.

#### Bounds

| member | finding |
|---|---|
| `Contraption.bounds` (`public AABB`, `Contraption.java` line 139) | Contraption-local bounds |
| `Entity.getBoundingBox()` on the contraption entity | World-space AABB; this is what `ContraptionVisual.checkAndUpdateLightSections()` uses |

#### Block content

| file | class | member | finding |
|---|---|---|---|
| `CREATE\content\contraptions\Contraption.java` | `abstract class Contraption` | `public Map<BlockPos, StructureBlockInfo> getBlocks()` (line 1411) | Local position -> `StructureTemplate.StructureBlockInfo` (`pos()`, `state()`, `nbt()`) |
| same | same | `public List<MutablePair<StructureBlockInfo, MovementContext>> getActors()` (line 1419) | Actors |
| same | same | `public final ClientContraption getOrCreateClientContraptionLazy()` (line 1518) | Client render data, held in `private final AtomicReference<ClientContraption> clientContraption`. Javadoc (lines 170-178): "care must be taken to not call `getOrCreateClientContraptionLazy()` from the server. The only references to that method should be in rendering code." Create calls it from `ContraptionVisual` (Flywheel worker threads) and from the entity renderer |
| same | same | `public AbstractContraptionEntity entity;` `public BlockPos anchor;` `public boolean stalled;` `public boolean isHiddenInPortal(BlockPos localPos)`; `public abstract ContraptionType getType();` `public Object2BooleanMap<BlockPos> getIsLegacy()`; `invalidateClientContraptionStructure()`, `invalidateClientContraptionChildren()` | Other useful members |
| `ClientContraption.java` | `ClientContraption` | `getRenderLevel()` -> `VirtualRenderWorld`; `getRenderedBlocks()` -> `record RenderedBlocks(Function<BlockPos, BlockState> lookup, Iterable<BlockPos> positions)`; `renderedBlockEntityView` (`List<BlockEntity>`); `getBlockEntity(BlockPos localPos)`; `structureVersion()`; `childrenVersion()` | The virtual level and the block list actually rendered. Poll `structureVersion()` to know when to remesh, as `ContraptionVisual.beginFrame` does |

---

### B6. Compatibility risks and integration options

#### What breaks

| situation | effect | code |
|---|---|---|
| Vanilla terrain not drawn by vanilla, but `LevelRenderer.renderLevel` still runs | Flywheel's injections still fire (they key on `runLightUpdates` and the `blockentities` / `destroyProgress` profiler markers, not terrain calls). Create is unaffected | `impl\mixin\LevelRendererMixin.java` |
| `renderLevel` bypassed or those markers removed | Flywheel never starts a frame or draws. The mixins have `defaultRequire: 1`, so a class transform that removes the targets fails at load; a call-site bypass fails silently | same; `flywheel.impl.mixins.json` |
| Your section builder does not consult Flywheel | Visualized block entities are drawn twice (Flywheel visual + block entity renderer). Create's own renderers mostly self-guard with `supportsVisualization`, other mods' may not | `visualmanage\SectionCompilerMixin.java`, `VisualizationHelper.tryAddBlockEntity` |
| Main render target depth is empty or stale when `Engine.render` runs (indirect backend) | Hi-Z culling uses wrong depth. Cleared depth (1.0) = no occlusion culling, still correct. Stale depth = **instances wrongly culled** | `DepthPyramid.generate()`, `cull.glsl` |
| G-buffer with multiple colour attachments bound during `Engine.render` | Solid draws do land in your FBO, but each program writes one output (`_flw_outputColor`, no explicit location) holding **fully lit, fogged colour**. Other attachments receive undefined values unless masked | `common.frag` |
| Any OIT material visible (Create pipe fluids, Flywheel translucent block models) | `OitFramebuffer` binds its own FBO with the **vanilla main target's depth texture**, writes depth into it, composites into the **vanilla main colour target**, and leaves the vanilla main target bound. Your FBO binding and draw-buffer state are gone after `Engine.render`; OIT geometry is depth-tested against the wrong depth and never reaches your G-buffer | `OitFramebuffer.prepare()`, `renderDepthFromTransmittance()`, `composite()` |
| GL state after `Engine.render` | Depth test **disabled**, blend off, cull on, masks all on, texture 0 unset. Only VAO, program, buffer bindings and active unit are restored | `MaterialRenderState.reset()`, `GlStateTracker.State.restore()` |
| An exception inside `Engine.render` (for example from unexpected FBO state) | Caught; backend killed; `levelRenderer.allChanged()`; Flywheel falls to the next backend or off | `EngineImpl.render`, `IndirectDrawManager.triggerFallback()` |
| Vanilla-path geometry (`SuperByteBuffer`, block entity renderers) into a G-buffer | Uses vanilla core shaders bound by `RenderType`s - `rendertype_solid`, `rendertype_cutout_mipped`, `rendertype_entity_*`, `rendertype_translucent`, `rendertype_text`, plus `create:glowing_shader`. All single-output. You must substitute those shaders or intercept the `MultiBufferSource`, as for any vanilla entity | `RenderTypes.java`, `PonderRenderTypes.java` |
| Directional shade baked into vertex colour | `ShadeSeparatingSuperByteBuffer.renderInto` multiplies diffuse into RGB unless `ShadersModHelper.isShaderPackInUse()`. A PBR pipeline gets pre-darkened albedo. The switch only recognises Iris and OptiFine | `ShadeSeparatingSuperByteBuffer.java` line 116 |
| Shader fog and vanilla lightmap | Flywheel fragment code applies `flw_fogFilter` and `flw_lightTex`; fog state is mirrored from `RenderSystem` fog setters. A deferred pipeline must neutralise both or replace the fragment main | `common.frag`, `RenderSystemMixin` |
| No `AFTER_PARTICLES` stage event | Create/Ponder overlays vanish (B3) | `ClientEvents.onRenderWorld` |
| Overlays drawn into a G-buffer | They use `DefaultSuperRenderTypeBuffer`'s private buffer sources and entity/translucent render types; they are unlit helper geometry and should be composited after lighting | `DefaultSuperRenderTypeBuffer.java` |
| Shadow or reflection views | Nothing in either mod renders a second view. `ContraptionEntityRenderer.shouldRender` uses the frustum it is given; Flywheel visuals are updated against the main camera frustum only (`createVisualFrameContext`), and `AbstractEntityVisual.isVisible(FrustumIntersection)` exists for visuals to skip work off-screen | `VisualizationManagerImpl.LateInit`, `FLW-API\lib\visual\AbstractEntityVisual.java` |

#### Options, with the code that makes each possible

**(a) Extra G-buffer outputs**

| # | option | what makes it possible | limits |
|---|---|---|---|
| a1 | **Keep Flywheel off; render Create through the vanilla path into your own entity/block-entity pipeline.** Set the backend to `flywheel:off` | `BackendManagerImpl.OFF_BACKEND`; config key `backend` (`NeoForgeFlwConfig.ClientConfig.backend`); every Create renderer's `supportsVisualization` branch. This is exactly the state Create runs in under Iris | No public API sets the backend; you must write the config value (impl class `NeoForgeFlwConfig.INSTANCE.client.backend`) or instruct the user, then trigger `levelRenderer.allChanged()`. All geometry is re-transformed on the CPU every frame (`SuperByteBuffer.renderInto`), and contraption structure does a per-vertex light lookup. Baked diffuse stays on (line 116) unless you address it. Complete, not simplified: it is Create's own full renderer |
| a2 | **Register your own Flywheel backend** whose `Engine` draws instances with your G-buffer shaders | `Backend.REGISTRY` / `SimpleBackend.builder()...register(id)` in your mod constructor; `Engine`, `VisualizationContext`, `InstancerProvider`, `Instancer`, `InstanceHandle`, `VisualEmbedding` are `@BackendImplemented`. All inputs you need are API: `InstanceType.layout()`, `.writer()`, `.vertexShader()`, `.cullShader()`; `Model.meshes()`; `Mesh.write(MutableVertexList)`; `Material.*`; `VisualEmbedding.transforms(pose, normal)`; `Engine.lightSections` / `onLightUpdate` | Largest effort: you re-implement instancers, mesh pooling, instance struct generation from `Layout`, the `flw_*` GLSL API that instance/material/light shaders are written against (`api_impl.vert/.frag/.glsl`, the five uniform blocks, `flw_light`, `flw_lightFetch`). The reference implementation classes (`EngineImpl`, `IndirectDrawManager`, `InstancedDrawManager`) are public but live in the non-API `backend` package. Most robust long-term because nothing of Flywheel's own GL pipeline is involved, and you control passes, outputs and culling per view |
| a3 | **Override Flywheel's fragment main from a resource pack**: ship `assets/flywheel/flywheel/internal/common.frag` (or both `internal/indirect/main.frag` and `internal/instancing/main.frag`) in a higher-priority pack and add outputs | `ShaderSources` loads through `ResourceManager`; `SourceFinder.load` -> `manager.getResource(...)`. Available in the shader: `flw_vertexPos` (render-origin-relative world position), `flw_vertexNormal`, `flw_fragColor` (albedo after `flw_materialFragment()`), `flw_fragLight`, `flw_fragOverlay`, `flw_material`, all uniform blocks | Not an API; tied to Flywheel 1.0.6 internals. Shaders compile at `GlCompat.MAX_GLSL_VERSION` (may be 150 on weak drivers), and no `glBindFragDataLocation` is called, so use `layout(location = n)` and accept the version requirement. Does **not** fix OIT (separate programs and FBO), Hi-Z culling against the vanilla depth, or shadow views. Crumbling shares the same file |
| a4 | **Mixin Flywheel** to swap `Pipeline.fragmentMain` or wrap `PipelineCompiler.create` | `Pipelines.INDIRECT` / `INSTANCING` are `public static final`; `Pipeline.builder()` is public; `PipelineCompiler.create` is package-private static | Unsupported; same limits as a3 except you can keep the original file intact |
| - | Official hook for extra outputs | **No supported path exists** | - |

**(b) Rendering into shadow cascades with a different view-projection**

| # | option | what makes it possible | limits |
|---|---|---|---|
| b1 | **Backend off: re-invoke the entity and block-entity renderers per cascade** with your own `PoseStack`, buffer source and frustum | `ContraptionEntityRenderer.render(entity, yaw, partialTicks, poseStack, buffers, overlay)` takes all view state from its arguments; `SuperByteBuffer.renderInto(PoseStack, VertexConsumer)` is view-agnostic; `KineticBlockEntityRenderer.renderSafe(...)` likewise. `matrices.setup` / `clear` bracket each call so repeated calls per frame are safe by construction | CPU cost multiplies by the number of views. `CarriageContraptionEntityRenderer.shouldRender` mutates coupling anchors (`bogey.couplingAnchors.replace(v -> null)`) and `render` updates them, so call it in a consistent order or skip `shouldRender` for shadow views. World-light lookups repeat per view |
| b2 | **Backend on: call Flywheel's dispatcher again with your own `RenderContext`** | `VisualizationManager.get(level).renderDispatcher().afterEntities(ctx)`; `RenderContext` is an unannotated interface and `RenderContextImpl.create(...)` is public; `FrameUniforms.update` takes view, projection, view-projection and camera position **only from the context**; `VisualizationManagerImpl.render` does not lower `frameFlag`, so repeat calls do not block; `IndirectInstancer.writeModel` zeroes instance counts so culling is redone per call | Read from code, **not tested**. Problems: (1) indirect backend still Hi-Z culls against the vanilla main depth with perspective maths (`projectSphere`, `znear = 0.05`) - wrong for an orthographic light view; the instancing backend has no culling and avoids this. (2) OIT materials will bind `OitFramebuffer`, write into the vanilla main target and leave it bound - during a shadow pass that corrupts the main image. (3) Full colour shaders run (wasteful, harmless for depth-only targets). (4) `Uniforms.update` runs `setPrev()` each call, so `flw_*Prev` values are those of the previous *call*. (5) `FrameUniforms` needs a real `net.minecraft.client.Camera` (`getPosition`, `getLookVector`, `getXRot`, `getYRot`, `isInitialized`, `getEntity`, `getBlockPosition`). (6) Visuals were updated for the main frustum only; casters outside it can be stale or hidden. (7) You must restore frame uniforms by letting the normal `afterEntities` call run last, or call it again with the main context |
| b3 | **Own backend (a2)**: render the same instance buffers once per view | Same API as a2 | Same effort as a2. The only route where shadow, reflection and G-buffer passes are all first-class and culled per view |
| - | Official shadow / depth-only pass in Flywheel | **No supported path exists.** `ShadersModHelper.isRenderingShadowPass()` is a query only; neither Flywheel nor Create calls it | - |

Reading these together:

- The only combination that needs no Flywheel internals and covers G-buffer, shadows and reflections for **all** Create geometry today is **a1 + b1** (backend off, vanilla path, your own multi-view entity/block-entity pipeline). It is what both mods already expect under a shader mod.
- The only route that keeps GPU instancing and is built on declared extension points is **a2 / b3** (own backend). Note that even then, the vanilla-path half of every contraption (block entity renderers and `renderInContraption` actors) still arrives through `MultiBufferSource`, so the b1 machinery is needed regardless.
- a3/a4 and b2 are patches on the stock backends; each leaves OIT and Hi-Z problems open.

---

## Not found / unverified

| item | status |
|---|---|
| `ContraptionRenderInfo`, `ContraptionRenderDispatcher`, `ContraptionRenderingWorld` | **Do not exist in Create 6.0.10.** The equivalents are `ClientContraption`, `ContraptionEntityRenderer`, `ContraptionVisual` |
| `flushPlan` | Not present in Flywheel 1.0.6. Sync uses `Flag` + `RaisePlan` + `TaskExecutorImpl.syncUntil` |
| 3D light textures | Not present. Light is SSBO / buffer-texture data (`LightStorage`, `LightLut`) |
| Oculus detection | Not present in Flywheel (`CompatMod` has only `embeddium`, `iris`, `sodium`) or Create |
| Any Flywheel hook for extra fragment outputs, depth-only passes, shadow passes, or per-view rendering | Not found |
| Public API to change the active backend | Not found (`BackendManager` is read-only); only the config value and the `/flywheel backend` client command |
| Exact NeoForge event classes for the lambdas in `FlywheelNeoForge.registerImplEventListeners` | Lambdas are untyped in the decompile. Inferred only from member calls (`e.level()`, `e.getLevel()`, `e.getEntity()`, `e.getRight()`, `e.registerReloadListener`). `ReloadLevelRendererEvent` and `EndClientResourceReloadEvent` are confirmed by their own source files |
| `InstancingPrograms.java`, `LightLut.java`, `MeshPool.java` (beyond draw calls), `IndirectBuffers.java`, `IndirectInstancer.java` (beyond `writeModel`), `InstancedInstancer.java`, `AbstractInstancer.java` (beyond signatures), `CompilationHarness.java`, `ShaderCache.java`, `ProgramLinker.java`, `PlayerUniforms.java`, `LevelUniforms.java`, `OptionsUniforms.java` | Not read in full. Statements about them are limited to the lines quoted |
| FLW-GLSL `internal/light_lut.glsl`, `internal/instancing/light.glsl`, `internal/diffuse.glsl`, `internal/wavelet.glsl`, `internal/oit_depth.frag`, fog and cutout sources, `instance/oriented.vert`, `instance/posed.vert`, material `lines` / `wireframe` / `glint` | Not read |
| Create GLSL `scrolling.vert`, `scrolling_transformed.vert`, `fluid.vert` and their cull shaders; `glowing_shader.vsh` | Listed, not read. Only `rotating.vert` and `cull/rotating.glsl` were read |
| `BeltVisual`, `TrackVisual`, `BogeyVisual`, `StandardBogeyVisual`, `BogeyBlockEntityRenderer`, `GlassPipeVisual`, `CouplingRenderer`, `CarriageCouplingRenderer`, `SchematicHandler` render code, `Outliner.renderOutlines` body | Existence and call sites verified; bodies not read |
| `OrientedContraptionEntity.applyLocalTransforms` after its first 23 lines; `repositionOnCart`, `repositionOnContraption` | Not read. Call the method rather than re-deriving it |
| `BeltRenderer`, `TrackRenderer` | Only the grep-matched lines were read (guards and render types) |
| `FluidRenderer` beyond `renderFluidStream`; tank fluid rendering call sites | Not read |
| `AnimationTickHolder` (source of `getPartialTicks()` / `getRenderTime()`) | Not read. Relevant if you render at a partial tick different from the main view |
| Behaviour of calling `RenderDispatcher.afterEntities` several times per frame (option b2) | Derived from reading; **not executed** |
| Whether a second `ResourceManager` pack reliably overrides `flywheel:` shader files at the pack order WorldRender can guarantee | Mechanism verified in `ShaderSources`; pack ordering is a Minecraft question outside these sources |
| Minecraft / NeoForge side (`RenderLevelStageEvent` internals, `RenderTarget`, section compile) | Out of scope here; only `LevelRenderer.renderLevel` line positions were cross-checked |

## Compatibility risks (ranked)

1. **OIT rebinding the vanilla main target.** Any visible Create pipe fluid or translucent Flywheel block model makes `OitFramebuffer` attach the vanilla depth texture, write depth, composite to the vanilla colour target and leave `getMainRenderTarget()` bound. With a custom G-buffer this breaks both the OIT geometry and everything drawn after it in the same phase. Applies to both built-in backends.
2. **Single lit colour output.** Flywheel programs emit one fogged, lightmapped, diffuse-shaded colour. No normal, material or unlit albedo output exists and there is no supported way to add one.
3. **No second view.** Neither mod can render shadow cascades or reflections. Kinetic animation lives in Create's instance vertex shaders (`flw_renderSeconds`), so shadow passes for instanced geometry must run those same shaders.
4. **Hi-Z culling tied to `Minecraft.getMainRenderTarget()` depth** (indirect backend, default on non-Intel GPUs). Stale or foreign depth there causes missing machinery.
5. **Dual-path contraptions.** With a backend on, each contraption is drawn partly by Flywheel and partly by `ContraptionEntityRenderer` in the same frame. Any integration must handle both or force one.
6. **Shader-mod switches recognise only Iris/OptiFine.** `SuperByteBuffer` keeps baking directional shade into vertex colours under WorldRender, and Flywheel keeps its backends on, unless WorldRender intervenes.
7. **Frame-hook dependence.** Flywheel hangs on `renderLevel` profiler markers; Create/Ponder overlays hang on `RenderLevelStageEvent.Stage.AFTER_PARTICLES`; visualized block entities are filtered in `SectionCompiler.handleBlockEntity`. A renderer that replaces any of these must reproduce the call (`RenderDispatcher`, the stage event, `VisualizationHelper.tryAddBlockEntity`).
8. **GL state left behind.** After `Engine.render` depth testing is disabled and only VAO/program/buffers/active unit are restored. After an OIT frame the bound framebuffer has changed.
9. **Silent backend fallback.** Exceptions in `Engine.render` are logged as "Falling back" and switch backend through `allChanged()`, which also rebuilds all visuals. An integration bug can look like a performance drop rather than an error.
10. **Private buffer sources.** Create/Ponder overlays draw through `DefaultSuperRenderTypeBuffer`, not vanilla `RenderBuffers`; intercepting only the vanilla buffer source misses them.
