# 04 — Flight Goggles Compat coloured light and Veil 4.3.2 lighting

Source-level research for WorldRender. Everything below was read from the files named. Nothing is filled in from memory. Items that could not be confirmed are in "Not found / unverified" at the end.

Path prefixes used in the tables:

| Prefix | Meaning |
|---|---|
| `FGC/` | `E:\Repos\Flight Goggles Compat\src\main\java\com\comedymonkey\createaddons\` |
| `FGC-res/` | `E:\Repos\Flight Goggles Compat\src\main\resources\` |
| `FGC-test/` | `E:\Repos\Flight Goggles Compat\src\test\java\com\comedymonkey\createaddons\` |
| `VEIL/` | `<scratchpad>\analysis\veil\foundry\veil\` (Veil 4.3.2, NeoForge 1.21.1, Vineflower) |
| `VEIL-res/` | `<scratchpad>\analysis\veil\assets\veil\pinwheel\` |
| `MC/` | `<scratchpad>\analysis\minecraft-neoforge\` |
| `FLW/` | `<scratchpad>\analysis\flywheel\` |

`<scratchpad>` = `C:\Users\bones\AppData\Local\Temp\claude\963e6a0e2d4af93d\7880360a-1f4d-4c73-9d14-b49d5ed7eeea\scratchpad`

Veil version confirmed from `analysis\veil\META-INF\neoforge.mods.toml`: `modId="veil"`, `version="4.3.2"`, Minecraft `[1.21.1,1.21.3]`, NeoForge `[21.1.1,)`.

---

## 0. The short version

1. FGC's coloured light is **only** a set of Veil `PointLightData` objects, one per lit lamp, registered through `VeilRenderSystem.renderer().getLightRenderer().addLight(...)`. FGC draws nothing itself for the cast light. Veil draws it.
2. Veil's light list is publicly readable every frame: `LightRenderer.getLights(LightTypeRegistry.POINT.get())`. Position, colour, brightness, radius and the occlusion flag all have public getters. WorldRender can shade these lights in its own clustered pass with no mixin.
3. Veil's own light pass is a screen-space deferred pass that needs three inputs: an albedo texture and a view-space normal texture (written by rewritten **vanilla** shaders into extra colour attachments), and the main render target's depth. If WorldRender draws terrain with its own shaders, Veil's albedo buffer has alpha 0 over terrain and the point-light shader `discard`s those pixels. Terrain then gets no coloured light from Veil.
4. Veil composites with `main.rgb + light` at the tail of `LevelRenderer.renderLevel` and again after the first-person hand. There is no public switch to turn that off. Stopping it needs a mixin on `VeilRenderSystem.drawLights` (or a resource-pack override of the composite pipeline).
5. Only single-block lamps (`LightBlockEntity` of block `LightBlock`) get a Veil light. Light Strips, Edge Lights, Festoon hooks and Festoon light spots do **not**. They only emit vanilla block light, plus a per-blockstate colour in `emitters.json` for the Colorful Lighting mod.

---

# Part 1 — Flight Goggles Compat (mod id `comedymonkeysaddons`)

## 1.1 When the coloured light runs

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/compat/veil/VeilFlywheelOutputs.java` | `VeilFlywheelOutputs` | `public static boolean colouredLight()` | True only when `veil` is loaded and neither `iris` nor `colorful_lighting` is loaded. |
| `FGC/client/ComedyMonkeysCreateAddonsClient.java` (l.151-152) | `ComedyMonkeysCreateAddonsClient` | client setup | `if (VeilFlywheelOutputs.colouredLight()) LightGlow.install(modBus);` This is the only caller of `install`. |
| `FGC/compat/veil/LightGlow.java` | `LightGlow` | `public static void install(IEventBus modBus)` | Sets `installed = true`; assigns `LightBlockEntity.clientLooks = LightGlow::changed`; adds `NeoForge.EVENT_BUS` listeners `frame(RenderFrameEvent.Pre)`, `unload(LevelEvent.Unload)`, `bindForFlywheel(RenderLevelStageEvent)`; mod-bus listeners for `ModelEvent.BakingCompleted` and `AddPackFindersEvent`; sets `VeilFlywheelOutputs.unbind = LightGlow::unbindAfterFlywheel`. |
| same | `LightGlow` | `public static volatile boolean installed` | Read by `VeilRenderSystemMixin` to scope its `clearTextureSupported` patch. |
| `FGC/config/CMConfig.java` (l.1247-1289) | `CMConfig.CLIENT` | `ModConfigSpec.BooleanValue lightColouredLight` (default `true`) | Master switch. When false, every glow's Veil handle is freed each frame (`LightGlow.frame`). |
| same | `CMConfig.CLIENT` | `ModConfigSpec.BooleanValue lightColouredLightShadows` (default `true`) | Copied to `PointLightData.setOcclusionEnabled(...)` on every light. "Solid blocks stop the coloured light". |

There is **no** WorldRender-aware switch. FGC does not know about WorldRender. It will keep registering Veil lights whenever Veil is present and Iris/Colorful Lighting are not.

## 1.2 `LightGlow` — what is registered and how it is updated

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/compat/veil/LightGlow.java` | `LightGlow` | `private static final float DYED = 0.5f, PLAIN = 0.2f, REACH = 0.55f` | Brightness of a dyed light, of an undyed light, and radius factor. |
| same | `LightGlow` | `private static final Map<LightBlockEntity, Glow> GLOWS` (`IdentityHashMap`) | One entry per lit lamp in the player's level. Private. No accessor. |
| same | `LightGlow.Glow` | `LightRenderHandle<PointLightData> handle; int step; float r,g,b,brightness; double x,y,z` | Private cache of what was last pushed to Veil. |
| same | `LightGlow` | `private static void changed(LightBlockEntity be)` | Called from `LightBlockEntity.clientLooks`. Ignores a BE when `be.getLevel() == null`, when `be.getLevel() != Minecraft.getInstance().level`, when it is a `LightStripBlockEntity`, or when it is a `FestoonBlockEntity`. Adds a `Glow` when `!be.isRemoved() && be.phase() != Phase.DARK`, else frees and removes it. |
| same | `LightGlow` | `private static void frame(RenderFrameEvent.Pre event)` | Runs every frame before rendering. Removes glows whose BE is removed, in another level, or DARK. If `lightColouredLight` is off, frees handles. Otherwise calls `update(be, glow, shadows, pt)` with `pt = event.getPartialTick().getGameTimeDeltaPartialTick(false)`. Then calls `hold(lit)`. |
| same | `LightGlow` | `private static void hold(boolean on)` | `VeilRenderSystem.renderer().enableBuffers(HOLD, DynamicBufferType.ALBEDO, DynamicBufferType.NORMAL)` / `disableBuffers(HOLD)` with `HOLD = comedymonkeysaddons:light_glow`. Keeps Veil's albedo and normal buffers on while any FGC glow has a valid handle, so Veil does not rebuild framebuffers and shaders as lights enter and leave view. |
| same | `LightGlow` | `private static void update(LightBlockEntity be, Glow glow, boolean shadows, float pt)` | Creates the light with `VeilRenderSystem.renderer().getLightRenderer().addLight(new PointLightData())` when the handle is null or `!handle.isValid()`. Then sets, only when changed: radius, position, occlusion, colour, brightness; calls `glow.handle.markDirty()` if anything changed. |
| same | `update` | radius | `light.setRadius(be.kind().level(be.step()) * REACH + 1)`. For a level-15 lamp the four steps give radius 9.25, 7.6, 5.4, 3.2 blocks. |
| same | `update` | position | `Vec3.atLowerCornerOf(be.getBlockPos()).add(lens(be))`. For `LightKind.FLOODLIGHT` it is `Vec3.atCenterOf(be.spot())` (where the beam lands); with no spot the light is "not placed". With Sable loaded the position goes through `SableSoundPositions.heardFrom(x,y,z)`; a `null` result also means "not placed". |
| same | `update` | colour | `LightColours.cast(be.dye(), LightRenderer.warming(be, time, pt))`, 0–1 RGB normalised so the largest channel is 1. While a dyed lamp warms up (`w < 1`) it is blended from `LightColours.cast(null, LightColours.SODIUM)` with smoothstep `k = w*w*(3-2*w)`. |
| same | `update` | brightness | `0` when not placed or `!LightRenderer.lit(be, time, pt)` (a flicker "off" frame). Otherwise `(be.dye() == null ? PLAIN : DYED) * (0.25f + 0.75f * w)` where `w = LightRenderer.warmth(be, time, pt)`. A flickering lamp keeps its light registered at brightness 0, it is not removed. |
| same | `update` | occlusion | `light.setOcclusionEnabled(shadows)` from `lightColouredLightShadows`. |
| same | `LightGlow` | `private static Vec3 lens(LightBlockEntity be)` / `lensAsBuilt(LightKind kind)` | Lens centre = centre of the bounds of the baked model `LightRenderer.glow(kind)`, rotated with `LightRenderer.turn(ms, kind, facing)`. Cached per kind in `LENSES`, cleared on `ModelEvent.BakingCompleted`. Falls back to block centre `(0.5,0.5,0.5)`. |
| same | `LightGlow` | `private static void unload(LevelEvent.Unload event)` | Frees every handle and clears `GLOWS` when a client level unloads. |
| same | `LightGlow` | `private static void addPack(AddPackFindersEvent event)` | Registers built-in pack `comedymonkeysaddons:resourcepacks/veil_light_depth`, `PackSource.BUILT_IN`, always on (`true`), `Pack.Position.TOP`, title "Coloured light fix for Veil". |
| `FGC-res/resourcepacks/veil_light_depth/assets/veil/pinwheel/framebuffers/light.json` | — | whole file | `{"depth":{"type":"RENDER_BUFFER","format":"DEPTH32F_STENCIL8"},"autoClear":false,"format":"RGB16F"}`. Veil's own file has the same content without the `format` under `depth`. This makes the `veil:light` framebuffer's depth match a main target that has a stencil (Ponder enables one), so the depth blit in `LightRenderer.render` succeeds. |

### What `LightGlow` deliberately leaves out

| excluded | where | reason given in source |
|---|---|---|
| Lamps on Create contraptions | `changed`: `be.getLevel() != Minecraft.getInstance().level` | Class comment: "Only for lights in the world the player is in: Ponder's and contraptions' lamps keep just their lens." |
| Ponder scene lamps | same check | same |
| Light Strips | `be instanceof LightStripBlockEntity` | "a point light a block along a whole run would be far too many" |
| Festoon hooks | `be instanceof FestoonBlockEntity` | "their light is their spots" |
| Edge Lights | not excluded by `changed` | `EdgeLightBlockEntity` is a `RunLightBlockEntity`/`LightBlockEntity` and is **not** filtered out. `be.kind()` on it returns `LightKind.BULKHEAD` (the fallback in `LightBlockEntity.kind()`, because its block is not a `LightBlock`). So a lit Edge Light does get a Veil point light, sized as a Bulkhead (level 14). See "Not found / unverified" — not run in game. |
| Festoon / Floodlight `LightSpotBlockEntity` | never passed to `changed` | `LightSpotBlockEntity extends BlockEntity`, not `LightBlockEntity`, and never calls `clientLooks`. Festoon spots therefore have no Veil light. A Floodlight's own Veil light is placed at its spot by `update`. |

## 1.3 Flywheel and Veil state patches made by FGC

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/compat/veil/LightGlow.java` | `LightGlow` | `private static void bindForFlywheel(RenderLevelStageEvent event)` | At `RenderLevelStageEvent.Stage.AFTER_ENTITIES`, unless `Veil.platform().hasErrors()` or `VeilLevelPerspectiveRenderer.isRenderingPerspective()`: if `getDynamicBufferManger().isEnabled()` and both ALBEDO and NORMAL masks are active, does `FramebufferStack.push(DynamicBufferManager.MAIN_WRAPPER)` then `buffers.setupRenderState(wrapper, Minecraft.getInstance().getMainRenderTarget(), true)` and sets `VeilFlywheelOutputs.boundForFlywheel = true`. This binds Veil's `veil:dynamic_main` FBO so Flywheel's instanced draw writes attachments 1 and 2. |
| same | `LightGlow` | `private static void unbindAfterFlywheel()` | `FramebufferStack.pop(DynamicBufferManager.MAIN_WRAPPER)`. |
| `FGC/mixin/LevelRendererVeilFlywheelMixin.java` | `LevelRendererVeilFlywheelMixin` | `@Mixin(LevelRenderer.class)`; `@Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", args = "ldc=blockentities", shift = At.Shift.AFTER), require = 0)` | Calls `VeilFlywheelOutputs.afterFlywheel()`, which runs `unbind` if `boundForFlywheel`. `require = 0`, so it silently does nothing if the target is gone. |
| `MC/net/minecraft/client/renderer/LevelRenderer.java` (l.1045-1046) | `LevelRenderer` | `renderLevel` | Confirms the order: `ClientHooks.dispatchRenderStage(Stage.AFTER_ENTITIES, ...)` is immediately followed by `profilerfiller.popPush("blockentities")`. |
| `FGC/compat/veil/VeilFlywheelOutputs.java` | `VeilFlywheelOutputs` | `static final String COMMON_FRAG = "flywheel:internal/common.frag"`, `OUTPUT = "out vec4 _flw_outputColor;"`, `BEFORE_LIGHTING = "vec4 color = flw_fragColor;"`, `WRITE = "_flw_outputColor = color;"` | The three anchor strings. Each must occur exactly once, and `cmca_veil` must not already be present, or the source is returned unchanged. |
| same | `VeilFlywheelOutputs` | `static String patch(String source)` | Rewrites to `layout(location = 0) out vec4 _flw_outputColor;` plus `layout(location = 1) out vec4 cmca_veilAlbedo;` and `layout(location = 2) out vec4 cmca_veilNormal;`; captures `vec4 cmca_albedo = color;` before lighting; after the colour write adds, inside `#ifndef _FLW_CRUMBLING`, `cmca_veilAlbedo = cmca_albedo;` and `cmca_veilNormal = vec4(normalize(mat3(flw_view) * flw_vertexNormal), 1.0);`. |
| same | `VeilFlywheelOutputs` | `public static String onLoad(String name, String source)` | Only patches when `name` equals `COMMON_FRAG` and `colouredLight()` is true. Logs once at WARN if the shader text does not match. |
| `FLW/assets/flywheel/flywheel/internal/common.frag` | — | lines 69, 105, 207 | Confirms the three anchors exist exactly at `out vec4 _flw_outputColor;` (l.69), `vec4 color = flw_fragColor;` (l.105), `_flw_outputColor = color;` (l.207) in Flywheel 1.0.6. |
| `FGC/mixin/FlywheelSourceFileMixin.java` | `FlywheelSourceFileMixin` | `@Pseudo @Mixin(targets = "dev.engine_room.flywheel.backend.glsl.SourceFile", remap = false)`; `@ModifyVariable(method = "parse", at = @At("HEAD"), argsOnly = true, require = 0, remap = false) private static String comedymonkeysaddons$veilOutputs(String source, @Local(argsOnly = true) ResourceLocation name)` | Routes every Flywheel shader source through `VeilFlywheelOutputs.onLoad`. |
| `FLW/dev/engine_room/flywheel/backend/glsl/SourceFile.java` (l.38) | `SourceFile` | `public static LoadResult parse(Function<ResourceLocation, LoadResult> sourceFinder, ResourceLocation name, String stringSource)` | Target method exists with a `ResourceLocation name` and a `String` source argument. |
| `FGC/mixin/VeilRenderSystemMixin.java` | `VeilRenderSystemMixin` | `@Pseudo @Mixin(targets = "foundry.veil.api.client.render.VeilRenderSystem", remap = false)`; `@Inject(method = "drawLights", at = @At("HEAD"), require = 0, remap = false) private static void comedymonkeysaddons$defaultUnpackState(CallbackInfoReturnable<Boolean> cir)` | Before Veil draws lights, resets `GL_UNPACK_ROW_LENGTH`, `GL_UNPACK_SKIP_PIXELS`, `GL_UNPACK_SKIP_ROWS`, `GL_UNPACK_SKIP_IMAGES`, `GL_UNPACK_IMAGE_HEIGHT` to 0 and unbinds `GL_PIXEL_UNPACK_BUFFER`. Reason in the comment: `VoxelShadowGrid.ensureTexture` uploads a 64³ texture without setting unpack state and crashed the NVIDIA driver. Does not cancel. |
| same | `VeilRenderSystemMixin` | `@Inject(method = "clearTextureSupported", at = @At("HEAD"), cancellable = true, require = 0, remap = false) private static void comedymonkeysaddons$noTextureClearWithStencil(CallbackInfoReturnable<Boolean> cir)` | When `LightGlow.installed` and `Minecraft.getInstance().getMainRenderTarget().isStencilEnabled()`, forces `clearTextureSupported()` to return `false` so Veil clears through the framebuffer instead of `glClearTexImage` on a depth-stencil texture. |
| `FGC-res/comedymonkeysaddons.mixins.json` (l.27-29) | — | mixin list | `VeilRenderSystemMixin`, `FlywheelSourceFileMixin`, `LevelRendererVeilFlywheelMixin` are registered. |

## 1.4 Light-emitting blocks and block entities

### Block-light emission (vanilla light engine)

All of these emit through the blockstate's light-emission function set at registration. None use hidden light sources other than `light_spot`.

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/content/light/LightBlock.java` | `LightBlock` | `public static final IntegerProperty LIGHT = IntegerProperty.create("light", 0, LightKind.STEPS.length)` | `light` = 0 when dark, else brightness step + 1 (1..4). |
| same | `LightBlock` | `public static final EnumProperty<LightDye> COLOR = EnumProperty.create("color", LightDye.class)` | Dye is in the **blockstate**, so it can be read from chunk data without the block entity. |
| same | `LightBlock` | `public static final DirectionProperty FACING = BlockStateProperties.FACING`, `WATERLOGGED` | Other state properties. |
| same | `LightBlock` | `public static int lightLevel(LightKind kind, BlockState state)` | `light == 0 ? 0 : kind.level(light - 1)`. |
| `FGC/registry/ModBlocks.java` (l.477-495) | `ModBlocks` | `registerLights()` | Every `LightKind` is registered as block id `kind.id()` with `.lightLevel(state -> LightBlock.lightLevel(kind, state))` and `.noOcclusion()`. Street heads are `LampHeadBlock`; `PENDANT` and `CHANDELIER` are `HangingLampBlock`; the rest are plain `LightBlock`. Map: `public static final Map<LightKind, DeferredBlock<LightBlock>> LIGHTS`. |
| `FGC/content/light/LightKind.java` | `LightKind` | `public static final double[] STEPS = {1.0, 0.8, 0.5, 0.25}` | Full, Bright, Dim, Glow. |
| same | `LightKind` | `public int level()`, `public int level(int step)` | `level(step) = Math.max(1, (int) Math.round(level * STEPS[step]))`. |
| same | `LightKind` | `public boolean warms()` | True for `HIGH_BAY` and `YARD_HEAD` only (sodium warm-up). |
| same | `LightKind` | `public String id()`, `public Mount mount()`, `public VoxelShape shape()`, `public double draw(int step)` | Id, mount type, outline, FE per tick. |
| `FGC/content/light/LightStripBlock.java` | `LightStripBlock` | `public static final int LEVEL = 15`; `public static int lightLevel(BlockState state)` | `light == 0 ? 0 : Math.max(1, (int) Math.round(LEVEL * LightKind.STEPS[light - 1]))`. Uses `LightBlock.LIGHT` and `LightBlock.COLOR` plus six face booleans `FACES` (`PowerLineBlock.FACES`). Registered as `light_strip` with `.lightLevel(LightStripBlock::lightLevel)`. |
| `FGC/content/light/EdgeLightBlock.java` | `EdgeLightBlock` | `public static int lightLevel(BlockState state)` | Returns `LightStripBlock.lightLevel(state)`. Registered as `edge_light`. Edges live in the block entity (`EdgeLightBlockEntity.edges()`), not the state. |
| `FGC/content/light/FestoonHookBlock.java` + `ModBlocks.java` (l.428-437) | `FestoonHookBlock` | state has `FACING`, `POST`, `LightBlock.LIGHT`, `LightBlock.COLOR` | Registered as `festoon_hook` with **no** `.lightLevel(...)`. The hook emits no block light. Its light is `light_spot` blocks. |
| `FGC/content/light/LightSpotBlock.java` | `LightSpotBlock` | `public static final IntegerProperty LIGHT = IntegerProperty.create("light", 1, 15)`; state also has `LightBlock.COLOR`, `WATERLOGGED` | Invisible (`RenderShape.INVISIBLE`), empty shape, replaceable. Registered as `light_spot` with `.lightLevel(state -> state.getValue(LightSpotBlock.LIGHT))`. |
| same | `LightSpotBlock` | `public static boolean place(Level level, BlockPos pos, BlockPos owner, int light, @Nullable DyeColor dye)` / `public static void remove(Level level, BlockPos pos, BlockPos owner)` | Server-side placement into air or source water. Re-checks its owner every 40 ticks (`CHECK`) and clears itself if the owner no longer owns it. |
| `FGC/content/light/Floodlights.java` | `Floodlights` | `static void beam(LightBlockEntity be, boolean lit)` | While lit, places one spot at `landing(level, be)` with level `be.kind().level(be.step())` and the lamp's dye. Range `CMConfig.SERVER.floodlightRange()` (default 32, 4..64). |
| `FGC/content/light/FestoonBlockEntity.java` | `FestoonBlockEntity` | `protected void shown(boolean lit)` | While lit, places a spot every 4 blocks along each string it holds (`Festoons.spotCells`), level `Math.max(1, (int) Math.round(Festoons.LIGHT * LightKind.STEPS[step()]))` with `Festoons.LIGHT = 10`. |

### `LightKind` values (from `FGC/content/light/LightKind.java`)

| enum | block id | mount | level at full | warms |
|---|---|---|---|---|
| `BULKHEAD` | `bulkhead_light` | WALL | 14 | no |
| `WALL_SCONCE` | `wall_sconce` | WALL | 14 | no |
| `GOOSENECK` | `gooseneck_lamp` | WALL | 14 | no |
| `HIGH_BAY` | `high_bay_lamp` | CEILING | 15 | **yes** |
| `CAGE` | `cage_lamp` | CEILING | 15 | no |
| `FLUSH` | `flush_ceiling_light` | CEILING | 15 | no |
| `BOLLARD` | `bollard_light` | FLOOR | 13 | no |
| `FLOOR_LIGHT` | `floor_light` | FULL | 12 | no |
| `INDICATOR` | `indicator_lamp` | ANY | 4 | no |
| `LANTERN_HEAD` | `lantern_head` | TOP | 15 | no |
| `COBRA_HEAD` | `cobra_head` | TOP_FACING | 15 | no |
| `GLOBE_HEAD` | `globe_head` | TOP | 15 | no |
| `YARD_HEAD` | `yard_light_head` | TOP_FACING | 15 | **yes** |
| `PENDANT` | `pendant_lamp` | CEILING | 15 | no |
| `CHANDELIER` | `chandelier` | CEILING | 15 | no |
| `WARNING_BEACON` | `warning_beacon` | ANY | 10 | no |
| `FLOODLIGHT` | `floodlight` | ANY | 15 | no |

### Colour storage

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/content/light/LightDye.java` | `LightDye` (enum, `StringRepresentable`) | `NONE` + 16 dyes; `public DyeColor dye()`; `public static LightDye of(@Nullable DyeColor dye)`; `getSerializedName()` | Serialized name is `"none"` or the vanilla dye name. `of(dye)` = `values()[dye.getId() + 1]`. |
| `FGC/content/light/LightColours.java` | `LightColours` | `public static final int WARM = 0xD99A4A`, `SODIUM = 0x8A2F22`; private `DYES[16]`, `BLACK_LIGHT = 0x5B3AA8`, `GREEN_LIGHT = 0x5E9E6A`, `SATURATE = 4.0f` | Lens palette and cast-light constants. |
| same | `LightColours` | `public static int lens(@Nullable DyeColor dye)` | Lit lens RGB before the brightness step darkens it. |
| same | `LightColours` | `public static float[] cast(@Nullable DyeColor dye, int lens)` | Cast colour. Starts from `lens` (or `BLACK_LIGHT` for black, `GREEN_LIGHT` for green), pushes each channel away from Rec.709 luminance by `SATURATE` (1 for undyed), clamps at 0, divides by the max channel. Returns `{1,1,1}` if all zero. |
| same | `LightColours` | `public static String castHex(@Nullable DyeColor dye)` | `"#RRGGBB"` of `cast(dye, lens(dye))`. Same values as `emitters.json`. |

### Block entity state and its public client-side accessors

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/content/light/LightBlockEntity.java` | `LightBlockEntity` | `public enum Phase { DARK, LIT, FADING }` | `FADING` = starved, flickering for one second before going dark. |
| same | `LightBlockEntity` | `public static final int FLICKER_TICKS = 20`, `WARM_TICKS = 80` | Flicker length and sodium warm-up length in ticks. |
| same | `LightBlockEntity` | `public LightKind kind()` | From the block if it is a `LightBlock`, else `LightKind.BULKHEAD`. |
| same | `LightBlockEntity` | `public DyeColor dye()` | From blockstate `LightBlock.COLOR`; `null` when undyed or when the state has no `COLOR`. |
| same | `LightBlockEntity` | `public int step()` | Brightness step 0..3. Synced in the update tag as `"Step"`. |
| same | `LightBlockEntity` | `public Phase phase()` | Synced as `"Phase"` (ordinal). |
| same | `LightBlockEntity` | `public long flickerAt()`, `public boolean flickerOn()`, `public long warmAt()` | Game-time stamps for the flicker and warm-up, synced as `"FlickerAt"`, `"FlickerOn"`, `"WarmAt"`. |
| same | `LightBlockEntity` | `public boolean isCut()` | Switched off. Client value synced as `"Cut"`. |
| same | `LightBlockEntity` | `public BlockPos aim()`, `public BlockPos spot()`, `public Direction aimFace()` | Floodlight target, landing spot (synced as `"Spot"`), target face. |
| same | `LightBlockEntity` | `public float[] aimShown(long time, float pt, float yaw, float pitch)`, `public float yawShown()`, `public float pitchShown()` | Client-side eased floodlight head angles. |
| same | `LightBlockEntity` | `public float spin(long time, float pt, boolean turning)` | Warning Beacon rotor angle. |
| same | `LightBlockEntity` | `public double draw()`, `public IEnergyStorage energy()`, `public boolean ownsSpot(BlockPos p)` | Power draw, energy handler, spot ownership. |
| same | `LightBlockEntity` | `public static java.util.function.ObjIntConsumer<LightBlockEntity> clientCue`; `CUE_FLICKER = 1`, `CUE_WARM = 2`, `CUE_LIT = 3` | Single static slot. Set by the client to `LightSounds::cue`. |
| same | `LightBlockEntity` | `public static java.util.function.Consumer<LightBlockEntity> clientLooks` | **Single static slot**. `LightGlow.install` assigns it. Called from `onLoad()` (client) and at the end of `readLooks`. A third party that assigns this field would break FGC's coloured light. |
| same | `LightBlockEntity` | `private void show(boolean lit)` → `setState(LightBlock.LIGHT, lit ? step + 1 : 0)` | The world's block light changes only through this. A FADING lamp keeps `LIGHT > 0` until the flicker ends ("the world's light changes once, at the end: P28"). So the blockstate does **not** flicker; only the lens and the Veil light do. |
| same | `LightBlockEntity` | `public void setDye(@Nullable DyeColor dye)` | Server: `setState(LightBlock.COLOR, LightDye.of(dye))`, then `show(true)` if lit so Floodlight and Festoon spots take the new colour. |
| same | `LightBlockEntity` | `private void readLooks(CompoundTag tag)` | Client: fires `clientCue`, calls `phaseShown()` on a phase change, and — when the dye differs from the last seen `dyeShown` while not DARK — calls `level.getChunkSource().getLightEngine().checkBlock(worldPosition)`. Comment: a colour change alone is not a light change to the light engine, so a coloured-light mod (Colorful Lighting) is asked to look at the block again. Finally calls `clientLooks.accept(this)`. |
| `FGC/content/light/RunLightBlockEntity.java` | `RunLightBlockEntity` (abstract, extends `LightBlockEntity`) | `public static final int MAX_RUN = 1024`; `public List<RunLightBlockEntity> run()`; `protected void phaseShown()` | A piece of a run. On the client `phaseShown()` calls `requestModelDataUpdate()` and `level.sendBlockUpdated(..., 8)` so the baked strip model swaps between baked glow and the flicker renderer. |
| `FGC/content/light/LightStripBlockEntity.java` | `LightStripBlockEntity` (extends `RunLightBlockEntity`) | `joined(BlockPos p, BlockState state)` → `StripLinks.joined(level, p, state)` | Strip piece. |
| `FGC/content/light/EdgeLightBlockEntity.java` | `EdgeLightBlockEntity` (extends `RunLightBlockEntity`) | `public int edges()` | Bitmask of the block's lit edges, synced as `"Edges"`. |
| `FGC/content/light/FestoonBlockEntity.java` | `FestoonBlockEntity` (extends `RunLightBlockEntity`) | `public record Span(BlockPos other, Direction facing, boolean held, boolean paid)`; `public List<Span> spans()`; `public List<BlockPos> partners()` | A hook and its strings. Spans are synced in the update tag (`"Spans"`). The spot list is saved (`"Spots"`) but not in the update tag. |
| `FGC/content/light/LightSpotBlockEntity.java` | `LightSpotBlockEntity` (extends `BlockEntity`) | `public BlockPos owner()` | Owner lamp. Saved as `"Owner"`. No client sync method is overridden in this class. |

## 1.5 `client/LightRenderer.java` — lens, flicker, warm-up

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/client/LightRenderer.java` | `LightRenderer extends SafeBlockEntityRenderer<LightBlockEntity>` | `renderSafe(...)` | Calls `parts(be, partialTicks, ms, PartSink.forRenderer(be, buffer, overlay), light)`; for a Floodlight also `cone(...)`. |
| same | `LightRenderer` | `public static boolean active(LightBlockEntity be)` | True when not DARK, or the kind is `WARNING_BEACON` or `FLOODLIGHT`. Dark lamps show the unlit glass baked into the block model and cost nothing. |
| same | `LightRenderer` | `public static void parts(LightBlockEntity be, float pt, PoseStack ms, PartSink sink, int light)` | The lit lens is drawn as model `block/light/<id>_glow` with `sink.part(GLOW.get(kind), ms, LightTexture.FULL_BRIGHT, RenderType.cutout(), tint(be, time, pt))`. It is **full-bright `RenderType.cutout()`**, tinted, not an emissive/bloom type. When not lit this frame the `_glass` model is drawn at the block's own light. Heads on a lamp-post arm use `armLens(kind, arm, lit)`. |
| same | `LightRenderer` | `public static ModelResourceLocation glow(LightKind kind)` | `ModelResourceLocation.standalone(comedymonkeysaddons:block/light/<id>_glow)`. |
| same | `LightRenderer` | `public static boolean lit(LightBlockEntity be, long time, float pt)` | Steady: `phase != FADING`. Inside `FLICKER_TICKS` after `flickerAt()`: frame = `(int)(t / 1.8f)` (`FRAME = 1.8f` ticks, "90 ms"); chance = `flickerOn ? 0.35f + frame*0.06f : 0.65f - frame*0.06f`; lit when a hash of `getBlockPos().asLong()` and the frame is below the chance. Deterministic per block and frame. |
| same | `LightRenderer` | `public static float warmth(LightBlockEntity be, long time, float pt)` | 1 unless `be.kind().warms()` and less than `WARM_TICKS` since `warmAt()`; else `((time - warmAt) + pt) / WARM_TICKS` clamped to ≤1 (and 1 if negative). |
| same | `LightRenderer` | `public static int warming(LightBlockEntity be, long time, float pt)` | Lens colour at full: `LightColours.lens(be.dye())`, mixed from `LightColours.SODIUM` with smoothstep while `warmth < 1`. |
| same | `LightRenderer` | `static int tint(LightBlockEntity be, long time, float pt)` | `warming(...)` times `STEP_SHADE[step]` with `STEP_SHADE = {1f, 0.7f, 0.45f, 0.25f}`. |
| same | `LightRenderer` | `public static int lens(DyeColor dye, int step)`, `public static int runGlow(DyeColor dye, int step)` | Lens tint at a step; `runGlow` uses the **cast** colour (full strength) for Strips, Edge Lights and Festoon bulbs. |
| same | `LightRenderer` | `public static int dome(BlockState state)` | Warning Beacon dome tint from blockstate (`COLOR`, darker ×0.72 when `LIGHT == 0`). |
| same | `LightRenderer` | `public static void turn(PoseStack ms, LightKind kind, Direction facing)`, `static void turnAway(PoseStack ms, Direction facing)` | Model rotation by mount type. Used by `LightGlow.lens`. |
| same | `LightRenderer` | `private static void cone(...)`; inner `ConeType.CONE` | Floodlight haze: `RenderType` named `comedymonkeysaddons_floodlight_cone`, `DefaultVertexFormat.POSITION_COLOR`, QUADS, `RENDERTYPE_LIGHTNING_SHADER`, `LIGHTNING_TRANSPARENCY`, `COLOR_WRITE`, `NO_CULL`. 12 sides, alpha 0.14 at the apex fading to 0. |
| same | `LightRenderer` | `getViewDistance()` = 256; `getRenderBoundingBox` | Lens is drawn out to 256 blocks. |
| `FGC/client/parts/PartSink.java` | `PartSink` | `void part(ModelResourceLocation model, PoseStack ms, int light, RenderType type, int rgb)`; `static PartSink forRenderer(BlockEntity be, MultiBufferSource buffers, int overlay)`; `static boolean instanced(BlockEntity be)` | `forRenderer` returns `NONE` when `VisualizationManager.supportsVisualization(be.getLevel())` (Flywheel draws it), else `screen(...)` which calls `ModelBlockRenderer.renderModel(...)`. |
| `FGC/client/parts/MachineVisuals.java` (l.71-74) | `MachineVisuals` | `visualWhen(ModBlockEntities.LIGHT, LightRenderer::parts, be -> be.kind() != LightKind.FLOODLIGHT, LightRenderer::active)` | Flywheel visual for lamps: a `PartsVisual` built from the same `parts` method while `active`, an `IdleVisual` otherwise. Vanilla BER is skipped for all kinds except the Floodlight (which still needs its cone). |
| `FGC/client/ComedyMonkeysCreateAddonsClient.java` (l.261-264) | — | renderer registration | `LIGHT → LightRenderer`, `FESTOON → FestoonRenderer`, `LIGHT_STRIP` and `EDGE_LIGHT → client.line.RunFlickerRenderer`. |
| `FGC/client/line/RunFlickerRenderer.java` (l.36-43) | `RunFlickerRenderer` | render | Flickering strip/edge diffuser: `RenderType.cutout()`, `LightTexture.FULL_BRIGHT` when lit, tint `LightRenderer.runGlow(be.dye(), be.step())`. |
| `FGC/client/line/StripModel.java` (l.89-119) | `StripModel extends BakedModelWrapper<BakedModel>` | block colour handler; `getRenderTypes` → `ChunkRenderTypeSet.of(RenderType.cutout())` | Steady strips and edges are **baked chunk geometry** in `cutout`, tinted through a block colour handler with `LightRenderer.runGlow(state.getValue(LightBlock.COLOR).dye(), Math.max(0, light - 1))`. WorldRender's terrain mesher will see these as ordinary tinted block quads. |
| `FGC/client/FestoonVisual.java` (l.117, 149, 256) | `FestoonVisual` | — | Flywheel instances for festoon strings; lit bulbs use `LightTexture.FULL_BRIGHT` and `runGlow`. |

## 1.6 Contraptions and Sable sub-levels

| file | class | method/field | finding |
|---|---|---|---|
| `FGC/content/light/LightMovement.java` | `LightMovement` | `public static void register()` | `BlockMovementChecks.registerAttachedCheck(LightMovement::attached)` and `registerBrittleCheck(...)` for `LightBlock`, `LightStripBlock`, `EdgeLightBlock`, `FestoonHookBlock`, `HangingCableBlock`. Called from `ComedyMonkeysCreateAddons.java` l.337. |
| same | `LightMovement` | `static CheckResult attached(BlockState state, Level level, BlockPos pos, Direction dir)` | Each light is attached towards its support (`LightBlock.support(state, pos)`, strip face, edge face, hook wall, cable axis). Class comment: "On the move they keep their glow and light nothing". This file only decides how lights are carried; it does not render anything. |
| `FGC/mixin/ContraptionMixin.java` | `ContraptionMixin` | `@Mixin(value = Contraption.class, remap = false)`; `@WrapOperation(method = "addBlocksToWorld", ...)` | **Not about lights.** It makes a dyed Helper Bot drop with its data when a contraption disassembles onto an unbreakable block. |
| `FGC/compat/sable/client/SableSoundPositions.java` | `SableSoundPositions` | `@Nullable public static Vec3 heardFrom(double x, double y, double z)` | If `Sable.HELPER.getContaining(mc.level, at) != null` returns `Sable.HELPER.projectOutOfSubLevel(mc.level, at)` (the point moved from the far-away plot to where the ship really is). Otherwise returns `null` when `Sable.HELPER.isInPlotGrid(mc.level, Mth.floor(x) >> 4, Mth.floor(z) >> 4)` (in the plot grid but on no ship the client knows), else the point unchanged. Any `RuntimeException` gives `null`. |
| `LightGlow.update` | — | Sable handling | A lamp on a Sable ship keeps `be.getLevel() == mc.level` (its blocks live in a plot inside the same level), so it **does** get a Veil light, and its position is re-projected to the ship's real world position **every frame**. |
| `<scratchpad>\analysis\sable\dev\ryanhcode\sable\Sable.java` l.31; `ActiveSableCompanion.java` l.90, l.179, l.381 | `Sable`, `ActiveSableCompanion` | `public static final ActiveSableCompanion HELPER`; `getContaining(Level, Position)`, `projectOutOfSubLevel(Level, Vec3)`, `isInPlotGrid(Level, int, int)` | The three helper methods exist. |
| `E:\Repos\Flight Goggles Compat\design\specs\electric-lights.md` | spec | P11, D13, l.150-152, l.239, l.268 | P11: on an Aeronautics ship lights work from the ship's own network; on a moving Create contraption "they keep their glow but light nothing and draw nothing". l.239: "Aeronautics ships not yet tried in game". l.268: the remote light block under ships and in flowing water still needs a game test. |

Consequence for WorldRender: a lamp on a Sable ship appears in Veil's list at its **projected world position**, while its blockstate and block light exist only in the plot chunks. Veil's `VoxelShadowGrid` samples `Minecraft.level` around the camera, so ship hull blocks (which sit in the plot) are not in the grid and do not occlude that light.

## 1.7 `emitters.json` (Colorful Lighting path)

| file | class | method/field | finding |
|---|---|---|---|
| `FGC-res/assets/comedymonkeysaddons/light/emitters.json` | — | whole file | One flat JSON object, 340 string entries. Keys are `"<namespace>:<block>"` (undyed) and `"<namespace>:<block>[color=<dye>]"` for the 16 dyes. Values are `"#RRGGBB"`. Only the `color` property appears in keys; `light`, `facing`, `waterlogged` are not listed. |
| same | — | blocks covered (17 entries each) | The 17 `LightKind` ids, plus `light_spot`, `light_strip`, `edge_light`. `festoon_hook` is not present (it emits no light). |
| same | — | sample values | undyed `#FFB557`; white `#FFF1BF`; orange `#FF4300`; magenta `#FF36D9`; light_blue `#15AFFF`; yellow `#FFA600`; lime `#76FF00`; pink `#FF5580`; gray `#DEF2FF`; light_gray `#FFF9D2`; cyan `#00FFFF`; purple `#9B37FF`; blue `#2A50FF`; brown `#FF7400`; green `#00FF03`; red `#FF1E00`; black `#5207FF`. Every block uses the same 17 colours. |
| `E:\Repos\Flight Goggles Compat\design\models\electric-lights.export.js` (l.283-307) | exporter | `castHex(dye)`; `writeJson('light/emitters.json', emitters)` | The file is generated by this script, which re-implements `LightColours.castHex` in JavaScript and iterates `KINDS`, `HANGING`, `BEACON`, `FLOOD`, `'light_spot'`, `'light_strip'`, `'edge_light'`. |
| `FGC-test/content/light/LightColoursTest.java` | `LightColoursTest` | `emittersMatchTheCastColours()` | For every `LightKind` id plus `light_strip` and `edge_light`, asserts the undyed key equals `LightColours.castHex(null)` and each `[color=<dye>]` key exists and equals `LightColours.castHex(dye)`. `light_spot` is in the file but is not checked by this test. |
| `FGC/content/light/LightBlockEntity.java` | `LightBlockEntity` | `readLooks` → `getLightEngine().checkBlock(worldPosition)` | The re-light on re-dye described in 1.4. |

## 1.8 Tests that pin behaviour

| file | test | what it pins |
|---|---|---|
| `FGC-test/content/light/LightColoursTest.java` | `castLightIsAtFullAndKeepsTheLensHue` | Every dye's cast colour has max channel exactly 1 and stays in 0..1; red and blue cast red and blue. |
| same | `castLightIsStrongerThanTheMutedLens`, `undyedIsWarmAndBlackIsUltraviolet`, `greenAndLimeCastDifferentLight`, `lightDyesFollowTheDyes`, `emittersMatchTheCastColours` | Saturation, warm undyed, violet black, green ≠ lime, `LightDye` ↔ `DyeColor` mapping, emitters file. |
| `FGC-test/compat/veil/VeilFlywheelOutputsTest.java` | `theColourOutputKeepsLocationZeroAndTheTwoBuffersFollow` | Locations 0, 1, 2 after patching the Flywheel 1.0.6 fixture (`/fixtures/flywheel-1.0.6-common.frag`). |
| same | `albedoIsTheColourBeforeLightingAndBothAreWrittenWithTheColour`, `theTransparencyPassesAreLeftAsTheyWere`, `anUnexpectedShaderIsLeftAlone`, `patchingIsDoneOnce`, `otherFilesAreNeverTouched` | Albedo captured before `color.rgb *= diffuseFactor;` and `color *= lightColor;`; OIT outputs untouched; idempotent; other files untouched. |
| `FGC/gametest/LightGameTests.java` | 50+ `@GameTest` methods, e.g. `floodlightLightsWhereItsBeamLands`, `festoonLightsAlongItsString`, `lightsMoveWithTheirBlock`, `starvedLightFlickersOut`, `dyeIsKeptAndWaterWashes`, `brightnessStepsDimIt` | Server-side behaviour (power, block light, spots, dye, contraption attachment). None of them references Veil, `LightGlow` or coloured light (grep for `Veil`, `LightGlow`, `glow` found only dye assertions). |

No test covers `LightGlow` itself.

## 1.9 What a third-party renderer can read

| needed fact | via Veil's light list (public Veil API) | via blockstates + `emitters.json` (no FGC classes) | needs FGC classes |
|---|---|---|---|
| Which lamps cast coloured light now | Yes: every `PointLightData` in `getLights(LightTypeRegistry.POINT.get())`. No owner tag, so FGC's lights cannot be told apart from another mod's. | Yes for all light blocks including strips, edges and spots: state `light > 0` (or `light_spot`). | — |
| Position | Yes: `getPosition()` in world space, already at the lens centre and already projected out of a Sable sub-level. | Block position only (block centre). No lens offset. Sable plot position, not ship position. | Lens offset: `LightGlow.lens` (private). |
| Colour | Yes: `getColor()`, hue with max channel 1, including the warm-up blend. | Yes: `color` property → `emitters.json` hex (steady colour only). | Warm-up colour: `LightRenderer.warming`. |
| Brightness | Yes: `getBrightness()` (0.2 undyed, 0.5 dyed, ×(0.25+0.75·warmth), 0 in flicker-off frames). | Block light level from `BlockState.getLightEmission` (1..15). | — |
| Radius | Yes: `getRadius()` = `level(step) * 0.55 + 1`. | Derivable from the light level if you copy the formula. | — |
| On/off | A dark lamp has no light in the list. | `light == 0`. | `LightBlockEntity.phase()` for LIT vs FADING. |
| Flicker frames | Yes, as brightness 0. | No. The blockstate does not flicker. | `LightRenderer.lit(be, time, pt)`. |
| Occlusion wanted | Yes: `isOcclusionEnabled()`. | No. | `CMConfig.CLIENT.lightColouredLightShadows`. |
| Light Strips, Festoon spots | **Not in the list.** | Yes (block light + colour). | — |
| Contraption / Ponder lamps | **Not in the list**, and they emit no block light. | No. | Lens only, drawn by `LightRenderer`/Flywheel. |

---

# Part 2 — Veil 4.3.2

## 2.1 Light API

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/api/client/render/VeilRenderSystem.java` | `VeilRenderSystem` | `public static VeilRenderer renderer()` | Global renderer. Created in `@Internal public static void init()`. |
| `VEIL/api/client/render/VeilRenderer.java` | `VeilRenderer` | `public LightRenderer getLightRenderer()` | The one light renderer. |
| `VEIL/api/client/render/light/renderer/LightRenderer.java` | `LightRenderer` (final, `NativeResource`) | `public <T extends LightData> LightRenderHandle<T> addLight(T lightData)` | Adds a light. Creates the type's `LightTypeRenderer` on first use via `lightData.getType().rendererFactory().createRenderer()`. Asserts render thread. |
| same | `LightRenderer` | `public <T extends LightData> LightRenderHandle<T> addLight(LightRenderHandle<T> handle)` | Re-homes an existing handle (`steal`). |
| same | `LightRenderer` | `public <T extends LightData> Collection<? extends LightRenderHandle<T>> getLights(LightTypeRegistry.LightType<? extends T> type)` | **Enumerate all lights of one type.** Empty list if no renderer exists for that type yet. |
| same | `LightRenderer` | `public @UnmodifiableView Map<LightTypeRegistry.LightType<?>, LightTypeRenderer<?>> getRenderers()` | **Enumerate all types that have lights**; each value has `getLights()`. Together these let a third party list every registered light. |
| same | `LightRenderer` | `@Internal public boolean render(CullFrustum frustum, AdvancedFbo lightFbo)` | The light pass (see 2.3). |
| same | `LightRenderer` | `public void free()`; `@Internal public void addDebugInfo(Consumer<String> consumer)` | Frees all type renderers (all handles become invalid); F3 line "Lights: visible / all". |
| same | `LightRenderer` | removal | There is no `removeLight`. A light is removed with `LightRenderHandle.free()`. |
| `VEIL/api/client/render/light/renderer/LightRenderHandle.java` | `LightRenderHandle<T extends LightData> extends NativeResource` | `T getLightData()`, `void markDirty()`, `boolean isValid()`, inherited `free()` | Handle. `isValid()` is false after the owning type renderer was freed. |
| `VEIL/api/client/render/light/renderer/LightTypeRenderer.java` | `LightTypeRenderer<T extends LightData> extends NativeResource` | `LightRenderHandle<T> addLight(T)`, `LightRenderHandle<T> steal(LightRenderHandle<T>)`, `@OverrideOnly void prepareLights(LightRenderer, CullFrustum)`, `void renderLights(LightRenderer)`, `Collection<? extends LightRenderHandle<T>> getLights()`, `int getVisibleLights()`; statics `createQuad(VertexConsumer)`, `createInvertedCube(VertexConsumer)` | Per-type renderer interface. |
| `VEIL/api/client/registry/LightTypeRegistry.java` | `LightTypeRegistry` | `REGISTRY_KEY` = registry `veil:light_type`; `public static final Registry<LightType<?>> REGISTRY`; `DIRECTIONAL`, `POINT`, `AREA` (`Supplier<LightType<...>>`) | Three types registered: `veil:directional` → `DirectionalLightRenderer`, `veil:point` → `InstancedPointLightRenderer`, `veil:area` → `AreaLightRenderer`. |
| same | `LightTypeRegistry.LightType<T>` (record) | `RendererFactory<T> rendererFactory`, `@Nullable DebugLightFactory debugLightFactory` | Type descriptor. |

### `LightData` and subclasses

| file | class | fields / methods | units and meaning |
|---|---|---|---|
| `VEIL/api/client/render/light/data/LightData.java` | `LightData` (abstract) | `protected final Color color` (white), `protected float brightness = 1.0F`, `private long revision` | `getColor()`, `getColorMutable()`, `getBrightness()`, `setColor(...)` (4 overloads), `setBrightness(float)`, `getRevision()`, `@Deprecated markDirty()` (revision++), `abstract boolean isVisible(CullFrustum)`, `setTo(Camera)`, `abstract LightTypeRegistry.LightType<?> getType()`. Colour is linear 0–1 floats multiplied by brightness when uploaded. No unit beyond "added to the RGB16F light buffer". |
| `VEIL/api/client/color/Colorc.java`, `Color.java` | `Colorc` / `Color` | `float red()`, `float green()`, `float blue()` | Colour getters. |
| `VEIL/api/client/render/light/data/PointLightData.java` | `PointLightData extends LightData implements IndirectLightData, DDALightData, EditorAttributeProvider` | `protected final Vector3d position`, `protected float radius = 1.0F`, `protected boolean occlusionEnabled = false` | `Vector3dc getPosition()` (absolute world space, blocks, doubles), `float getRadius()` (blocks; light is exactly 0 at this distance), `boolean isOcclusionEnabled()`. Setters `setPosition(Vector3dc)`, `setPosition(double,double,double)`, `setRadius(float)`, `setOcclusionEnabled(boolean)`, `setColor(...)`, `setBrightness(float)`. `isVisible` = `frustum.testSphere(position, radius * 1.4F)`. |
| same | `PointLightData` | `public void store(ByteBuffer buffer)` | 32 bytes per instance: `vec3` position **as floats**, `vec3` colour×brightness, `float` radius, `float` occluded (1.0/0.0). |
| `VEIL/api/client/render/light/data/AreaLightData.java` | `AreaLightData extends LightData implements InstancedLightData, DDALightData, EditorAttributeProvider` | `Vector3d position`, `Quaternionf orientation`, `Vector2f size` (1,1), `float angle` (radians, default 45°), `float distance` (1), `boolean occlusionEnabled` | Getters `getPosition()`, `getOrientation()`, `getSize()`, `getAngle()`, `getDistance()`, `isOcclusionEnabled()`. `store` writes 94 bytes: `mat4` (rotation then translate), `vec3` colour×brightness, `vec2` size, `ushort` angle×10430.219, `float` distance, `float` occluded. Visible test uses an AABB of half-size `max(size.x,size.y)+distance`. |
| `VEIL/api/client/render/light/data/DirectionalLightData.java` | `DirectionalLightData extends LightData implements EditorAttributeProvider` | `protected final Vector3f direction` (0,-1,0) | `getDirection()`, `setDirection(...)`. Always visible. No occlusion flag. |
| `VEIL/api/client/render/light/DDALightData.java` | `DDALightData` | `boolean isOcclusionEnabled()` | Marker for lights that can use the voxel shadow grid. |
| `VEIL/api/client/render/light/IndirectLightData.java` | `IndirectLightData extends InstancedLightData` | `Vector3dc getPosition()`, `float getRadius()` | Position+radius interface. |
| `VEIL/api/client/render/light/InstancedLightData.java` | `InstancedLightData` | `void store(ByteBuffer)` | Instance upload. |

### Type renderers

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/api/client/render/light/renderer/InstancedLightRenderer.java` | `InstancedLightRenderer<T extends LightData & InstancedLightData>` (abstract) | `private final List<LightHandle> lights`, `visibleLights`, `lastVisibleLights`; `MAX_UPLOADS = 400` | `prepareLights` frustum-culls with `data.isVisible(frustum)`. `renderLights` uploads instance data (all, or only handles whose `uploadedRevision != data.getRevision()`), then `vertexArray.drawInstancedWithRenderType(renderType, visibleLights.size())`. Buffer grows to at least 100 lights, then ×1.5. |
| same | `InstancedLightRenderer` | `public List<? extends LightRenderHandle<T>> getLights()` | Returns the live internal list (not a copy). Do not mutate; iterate on the render thread. |
| same | `InstancedLightRenderer.LightHandle` (private inner) | `isValid()` = `!freed`; `free()` removes from `lights` and `lastVisibleLights` | Handle implementation. |
| `VEIL/impl/client/render/light/InstancedPointLightRenderer.java` | `InstancedPointLightRenderer extends InstancedLightRenderer<PointLightData> implements DDALightRenderer<PointLightData>` (`@Internal`) | `super(32)`; `RENDER_TYPE = veil:light/point`; mesh = `createInvertedCube` as `TRIANGLE_STRIP`, `POSITION` | Instance attributes: 1 = vec3 position (offset 0), 2 = vec3 colour (12), 3 = float radius (24), 4 = float occluded (28). |
| `VEIL/impl/client/render/light/AreaLightRenderer.java` | `AreaLightRenderer` (`@Internal`) | `super(94)`; `RENDER_TYPE = veil:light/area` | Instanced inverted cube; attributes 1–9. |
| `VEIL/impl/client/render/light/DirectionalLightRenderer.java` | `DirectionalLightRenderer` (`@Internal`) | `RENDER_TYPE = veil:light/directional`; uniforms `LightColor`, `LightDirection` | One full-screen quad per light. `getVisibleLights()` = all lights. |
| `VEIL/api/client/render/light/renderer/DDALightRenderer.java` | `DDALightRenderer<T extends LightData & DDALightData>` | `void uploadVoxelGridUniforms(int voxelGridTexture, Vector3fc gridOrigin)`; `default boolean hasOccludedLights()`; static helpers setting `program.setTexture("BlockGrid", 32879, tex)` and uniform `GridOrigin` | Uploads the shadow grid to the light shader. `hasOccludedLights()` is true if there are visible lights and **any** light of the type (visible or not) has occlusion on. |

No "indirect" (compute-culled) point light renderer class exists in this build. `VEIL-res/shaders/program/light/indirect_sphere.comp` and `indirect_sphere.json` (requires `compute`, `shader_storage`, `atomic_counter`) are shipped, but `LightTypeRegistry.POINT` is registered with `InstancedPointLightRenderer`.

### `VoxelShadowGrid` — the "coloured shadowing"

`VEIL/impl/client/render/light/VoxelShadowGrid.java`, `@Internal public final class`, all static.

| member | finding |
|---|---|
| `public static final int GRID_SIZE = 64` | 64×64×64 voxels, one voxel per block. Private constants: `HALF = 32`, `GRID_VOLUME = 262144`, `MAX_SLICE_UPDATES_PER_FRAME = 2`, `BUILD_BUDGET_NS = 2000000L` (2 ms), `MAX_DIRTY_UPDATES_PER_FRAME = 512`, `MAX_DIRTY_BACKLOG = 16384`. |
| `private static void ensureTexture()` | `GL_TEXTURE_3D`, internal format `33321` (`GL_R8`), `GL_RED`/`GL_UNSIGNED_BYTE`, `NEAREST` min/mag, `CLAMP_TO_EDGE` on S/T/R. Also creates a pixel-unpack buffer `pboId`. |
| `private static byte voxelOccupancy(ClientLevel level, BlockPos pos, BlockState state)` | 0 if `!state.canOcclude()`; 0 if the state has a fluid; else `-1` (255) if `state.isSolidRender(level, pos)`, else 0. Binary occupancy only. No colour, no partial blocks. |
| `public static void setup()` | Called once per light pass (see `LightRenderer.render`). Uses `Minecraft.level` and the main camera's block position. If `hasOccludedLights()`: starts a full build when requested, when none exists, or when the camera is ≥32 blocks from the build/grid centre; continues a full build inside the 2 ms budget (`continueFullBuild`); otherwise scrolls the grid towards the camera by at most 2 one-block slices per frame (`shiftTowards`). Then applies up to 512 queued block changes and re-uploads the whole 262144-byte buffer when anything changed. Sets `uniformGridPos` to the grid origin (`cam − 32` on each axis when no grid is ready). |
| `public static void markBlockDirty(BlockPos pos)` | Thread-safe queue. If the backlog passes 16384 a full rebuild is requested. Called from `PipelineLevelRendererMixin` at the tail of `LevelRenderer.blockChanged`. |
| `public static void clearLevel()`, `public static void close()` | Free buffers / GL objects. `clearLevel` is called from `VeilRenderSystem.clearLevel()` (on `LevelRenderer.setLevel`). |
| `public static Vector3fc getUniformGridPos()`, `public static int getTextureId()` | World-space origin (integer block coordinates as floats) and GL texture id. Public static, so readable by WorldRender, but the class is `@Internal`. |
| `VEIL-res/shaders/include/voxel_shadow.glsl` | `uniform sampler3D BlockGrid; uniform vec3 GridOrigin; float voxelshadowVisibility(vec3 fragPos, vec3 lightPos)` | 3D DDA from the fragment to the light, at most `VOXELSHADOW_MAX_STEPS 128` steps. `texelFetch(BlockGrid, cell, 0).r > 0.5` in any cell after the first returns 0.0. Leaving the 64³ grid ends the march and returns 1.0 (lit). The result is a hard 0/1 visibility. |

So "coloured shadowing" is: a hard, block-resolution shadow test inside a 64-block cube centred on the camera, applied only to lights whose `occlusionEnabled` is true. Geometry outside the cube, non-full blocks, entities, Create contraptions and Sable ships do not cast these shadows.

## 2.2 Point-light GLSL — exact maths

Files: `VEIL-res/shaders/program/light/point.json`, `point.vsh`, `point.fsh`, `VEIL-res/shaders/include/light.glsl`, `space_helper.glsl`.

**Samplers** (`point.json`): `AlbedoSampler` = `veil:dynamic_buffer/albedo`; `NormalSampler` = `veil:dynamic_buffer/normal`; `DepthSampler` = `{"type":"framebuffer","name":"minecraft:main:depth"}`.

**Vertex** (`point.vsh`), uniform block `VeilCamera` (`#veil:buffer veil:camera VeilCamera`):

```glsl
vec3 size = Position * Distance;
gl_Position = VeilCamera.ProjMat * (VeilCamera.ViewMat * vec4(LightPosition - VeilCamera.CameraPosition, 1.0) + vec4(size, 0.0));
```

The cube (half-size = radius) is added **after** the view transform, so it is a view-aligned box, not a world-aligned one.

**Fragment** (`point.fsh`):

```glsl
vec2 screenUv = gl_FragCoord.xy / ScreenSize;
vec4 albedoColor = texture(AlbedoSampler, screenUv);
if (albedoColor.a == 0) { discard; }
float depth = texture(DepthSampler, screenUv).r;
vec3 pos = screenToWorldSpace(screenUv, depth).xyz;
vec3 offset = lightPos - pos;
vec3 normalVS = texture(NormalSampler, screenUv).xyz;
vec3 lightDirection = normalize((VeilCamera.ViewMat * vec4(offset, 0.0)).xyz);
float diffuse = clamp(dot(normalVS, lightDirection), 0.0, 1.0);
diffuse = (diffuse + MINECRAFT_AMBIENT_LIGHT) / (1.0 + MINECRAFT_AMBIENT_LIGHT);
diffuse *= attenuate_no_cusp(length(offset), radius);
if (occluded > 0.5) {
    vec3 normalWS = normalize((VeilCamera.IViewMat * vec4(normalVS, 0.0)).xyz);
    diffuse *= voxelshadowVisibility(pos + normalWS * 0.01, lightPos);
}
float reflectivity = 0.05;
vec3 diffuseColor = diffuse * lightColor;
fragColor = vec4(albedoColor.rgb * diffuseColor * (1.0 - reflectivity) + diffuseColor * reflectivity, 1.0);
```

In words, with `N` = view-space normal, `L` = view-space direction to the light, `d` = distance, `r` = radius, `C` = colour × brightness, `A` = albedo:

- Lambert term `l = clamp(N·L, 0, 1)`, then wrapped with ambient: `l' = (l + 0.4) / 1.4`. A surface facing away from the light still receives `0.4/1.4 ≈ 0.286` of the light.
- Attenuation (`light.glsl`): `s = d / r`; `att = 0` if `s >= 1`, else `(1 − s)³`. No inverse-square term.
- Occlusion: multiply by `voxelshadowVisibility` (0 or 1) when the per-light flag is set. The ray starts 0.01 along the world normal.
- Output: `A.rgb · (l'·att·C) · 0.95 + (l'·att·C) · 0.05`, alpha 1.
- `screenToWorldSpace(uv, depth)` (`space_helper.glsl`): `viewPos = IProjMat * (vec4(uv, depth, 1) * 2 − 1)`, divided by w; world = `CameraPosition + IViewMat * viewPos`. It assumes a standard OpenGL depth range (0..1 window depth, −1..1 NDC) and the projection stored in `VeilCamera`.
- `MINECRAFT_LIGHT_POWER (0.6)` and `MINECRAFT_AMBIENT_LIGHT (0.4)` are defined in `light.glsl`.

**Render type** (`VEIL-res/rendertypes/light/point.json`): shader `veil:light/point`; `minecraft:write_mask` with `"depth": false`; `minecraft:depth_test` mode `"greater"`; `minecraft:transparency` mode `"additive"`. (The area type also has `minecraft:cull` face `"back"`; the point type lists no cull layer.) Depth test "greater" on an inverted cube means: shade a pixel only where the cube's far faces are behind the scene depth copied into the light FBO.

**Area light** (`area.fsh`): same structure; diffuse is `(N·L + 1) * 0.5` before the same ambient wrap; attenuation `attenuate_no_cusp(d, maxDistance)`; extra angular falloff `smoothstep(1.0, 0.0, clamp(angle, 0, maxAngle) / maxAngle)`; same occlusion and output formula.

**Directional light** (`directional.fsh`): `diffuse = clamp(smoothstep(-0.2, 0.2, -dot(normalVS, lightDirectionVS)), 0, 1)`; same output formula; no depth, no attenuation, no occlusion.

## 2.3 When and how lights are drawn in the frame

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/api/client/render/VeilRenderSystem.java` | `VeilRenderSystem` | `@Internal public static boolean drawLights(ProfilerFiller profiler, CullFrustum cullFrustum)` | Gets `framebufferManager.getFramebuffer(VeilFramebuffers.LIGHT)`. If null: `AdvancedFbo.unbind()`, return false. Else returns `renderer.getLightRenderer().render(cullFrustum, lightFbo)` wrapped in debug group "Veil Draw Lights" and profiler section `draw_lights`. |
| same | `VeilRenderSystem` | `@Internal public static void compositeLights(ProfilerFiller profiler)` | `postProcessingManager.getPipeline(VeilRenderer.COMPOSITE)` (`veil:core/composite`); if not null, `postProcessingManager.runPipeline(compositePipeline)`. |
| `VEIL/api/client/render/light/renderer/LightRenderer.java` | `LightRenderer` | `render(CullFrustum frustum, AdvancedFbo lightFbo)` | For each type renderer: `prepareLights`. On the first type with `getVisibleLights() > 0`: call `renderer.enableBuffers(veil:lights, ALBEDO, NORMAL)`; **if that returns true (the buffer set just changed) return false and draw nothing this frame**; otherwise `lightFbo.bind(true)`, `lightFbo.clear(16384)` (colour only), `AdvancedFbo.getMainFramebuffer().resolveToAdvancedFbo(lightFbo, 256, 9728)` — a **depth blit** (`GL_DEPTH_BUFFER_BIT`, `GL_NEAREST`) from the main render target into the light FBO. For `DDALightRenderer` types: `VoxelShadowGrid.setup()` once, then `uploadVoxelGridUniforms(VoxelShadowGrid.getTextureId(), VoxelShadowGrid.getUniformGridPos())`. Then `renderLights`. If nothing was visible: `renderer.disableBuffers(veil:lights, ALBEDO, NORMAL)` and return false. |
| `VEIL/impl/client/render/framebuffer/DSAAdvancedFboImpl.java` (l.170-174) | `DSAAdvancedFboImpl` | `resolveToAdvancedFbo(AdvancedFbo target, int mask, int filtering)` | `ARBDirectStateAccess.glBlitNamedFramebuffer(this.id, target.getId(), 0,0,w,h, 0,0,tw,th, mask, filtering)`. A depth blit needs matching depth formats on both framebuffers, which is why FGC overrides `light.json`. |
| `VEIL/mixin/pipeline/client/PipelineLevelRendererMixin.java` | `PipelineLevelRendererMixin` | `@Mixin(value = LevelRenderer.class, priority = 800)`; `@Inject(method = "renderLevel", at = @At("TAIL")) public void blit(CallbackInfo ci, @Local ProfilerFiller profiler)` | **Main trigger.** Unless `VeilLevelPerspectiveRenderer.isRenderingPerspective()`: `if (VeilRenderSystem.drawLights(profiler, VeilRenderSystem.getCullingFrustum())) VeilRenderSystem.compositeLights(profiler); else AdvancedFbo.unbind();`. Runs after the whole level (terrain, entities, block entities, translucents, particles, weather) is drawn. |
| `VEIL/impl/client/render/pipeline/VeilFirstPersonRenderer.java` | `VeilFirstPersonRenderer` (`@Internal`) | `public static void unbind()` | **Second trigger**, after the hand is drawn: `drawLights(...)`, `veil$setWrapper(null)` on the main target, `compositeLights(...)` if rendered, then pipeline `veil:core/first_person` with `runPipeline(pipeline, false)`, then `AdvancedFbo.unbind()`. |
| `VEIL/mixin/pipeline/client/PipelineGameRendererMixin.java` | `PipelineGameRendererMixin` | `@Mixin(GameRenderer.class)`; `@Redirect(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V", remap = false)) public void bindFirstPerson(int mask, boolean checkError)`; `@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/Camera;FLorg/joml/Matrix4f;)V", shift = Shift.AFTER)) public void unbindFirstPerson(CallbackInfo ci)` | The depth clear before the hand is replaced by `VeilFirstPersonRenderer.bind(mask)` and the hand is followed by `unbind()`, both skipped when `panoramicMode` or when Iris shaders are loaded. `bind` builds an FBO "Veil First Person" wrapping the main colour texture with its own depth texture, wraps it with `getDynamicFbo`, registers it as `veil:first_person`, and installs it as the main target's wrapper. |
| `VEIL/api/client/render/VeilLevelPerspectiveRenderer.java` (l.145-152) | `VeilLevelPerspectiveRenderer` | `render(..., boolean drawLights)` | **Third trigger**, only for mods that render extra perspectives through Veil. |
| `VEIL-res/post/core/composite.json` | pipeline `veil:core/composite` | one stage `{"type":"veil:blit","shader":"veil:core/composite","in":"minecraft:main"}` | No `out`, so the output is the default `VeilFramebuffers.POST` (`veil:post`) and `clear` defaults to true (`BlitPostStage.CODEC`). |
| `VEIL-res/shaders/program/core/composite.json` + `composite.fsh` | shader `veil:core/composite` | `LightSampler` = framebuffer `veil:light`; `fragColor = vec4(main.rgb + light, main.a); gl_FragDepth = mainDepth;` | **Blend is a plain add** of the RGB16F light buffer onto the main colour. `DiffuseSampler0` and `DiffuseDepthSampler` come from the `in` framebuffer (`shader.setFramebufferSamplers(in)` in `FramebufferPostStage.setupFramebuffer`). No tone mapping, no clamp other than the 8-bit target. |
| `VEIL/api/client/render/post/PostProcessingManager.java` | `PostProcessingManager` | `public void runPipeline(PostPipeline pipeline, boolean resolvePost)` | `setup()` sets depth test on with func `519` (`GL_ALWAYS`), depth mask off, blend on with `ONE, ZERO`, and `FramebufferStack.push(veil:post)`. After the stages: `clear()` restores state and pops. Then, when `resolvePost`, `postFramebuffer.resolveToRenderTarget(Minecraft.getInstance().getMainRenderTarget(), 16384, 9728)` — a **colour blit of `veil:post` onto the main render target**. |
| `VEIL-res/framebuffers/light.json`, `post.json` | — | — | `veil:light`: `{"depth":{"type":"RENDER_BUFFER"},"autoClear":false,"format":"RGB16F"}`. `veil:post`: `{"depth":false,"autoClear":false,"format":"RGB16F"}`. Both are screen-sized. |

Inputs and outputs of the light pass, summarised:

| role | object | where it comes from |
|---|---|---|
| reads albedo | texture named `veil:dynamic_buffer/albedo` | `ShaderTextureSource.Context.getTexture` → `DynamicBufferManager.getBufferTexture(DynamicBufferType.ALBEDO)` |
| reads normal | `veil:dynamic_buffer/normal` | same, `NORMAL` |
| reads depth (sampled) | `minecraft:main:depth` | `FramebufferSource.getId` → depth attachment of the `AdvancedFbo` registered as `minecraft:main` (= `AdvancedFbo.getMainFramebuffer()`, a wrapper around `Minecraft.getMainRenderTarget()`, set in `FramebufferManager.apply`) |
| reads depth (tested) | depth renderbuffer of `veil:light` | blitted from the main framebuffer each pass |
| reads camera | uniform block `veil:camera` (`CameraMatrices`) | updated in `PipelineLevelRendererMixin.veil$setupLevelCamera` at HEAD of `LevelRenderer.prepareCullFrustum(Vec3, Matrix4f, Matrix4f)` |
| writes | `veil:light` colour (RGB16F), additive | — |
| composite | `veil:post` = main + light, then blitted onto the main render target | — |

## 2.4 Dynamic buffers

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/api/client/render/dynamicbuffer/DynamicBufferType.java` | `DynamicBufferType` (enum) | `ALBEDO("Albedo", VEC4, RGBA8)`, `NORMAL("Normal", VEC4, RGB8_SNORM)`, `LIGHT_UV("LightUV", VEC4, RG8)`, `LIGHT_COLOR("LightColor", VEC4, RGB8)`, `DEBUG("Debug", VEC4, RGBA16F)` | Five buffers. `getMask()` = `1 << ordinal()`. GLSL output name `getSourceName()` = `"VeilDynamic" + name` (e.g. `VeilDynamicAlbedo`). Macro `VEIL_<NAME>`. `getOutputDeclaration(int location)` = `layout(location = N) out vec4 VeilDynamic<Name>`. `encode(...)`, `decode(int)`. |
| `VEIL/api/client/render/VeilRenderer.java` | `VeilRenderer` | `public boolean enableBuffers(ResourceLocation name, DynamicBufferType... buffers)`, `public boolean disableBuffers(ResourceLocation name, DynamicBufferType... buffers)`, `public boolean disableBuffers(ResourceLocation name)`, `public int getActiveBuffers()` | **Public API.** Requests are layered by `name`; the active set is the OR of all layers. Return value is true only when the overall active set changed. |
| same | `VeilRenderer` | `@Internal public DynamicBufferManager getDynamicBufferManger()` (spelled "Manger") | Accessor used by FGC. Public but marked internal. |
| same | `VeilRenderer` | constants `ALBEDO_BUFFER_TEXTURE = veil:dynamic_buffer/albedo`, `NORMAL_BUFFER_TEXTURE`, `LIGHT_UV_BUFFER_TEXTURE`, `LIGHT_COLOR_BUFFER_TEXTURE`, `DEBUG_BUFFER_TEXTURE`, `COMPOSITE = veil:core/composite` | Names shaders use to sample the buffers. |
| `VEIL/impl/client/render/dynamicbuffer/DynamicBufferManager.java` | `DynamicBufferManager` (`@Internal`) | `public static final ResourceLocation MAIN_WRAPPER = veil:dynamic_main` | Name of the FBO that wraps the main render target plus the dynamic attachments. |
| same | `DynamicBufferManager` | constructor / `DynamicBuffer.init` | Creates one `GL_TEXTURE_2D` per buffer type at window size, `NEAREST`, `CLAMP_TO_EDGE`, with the type's internal format. These textures belong to the manager, not to the main render target. |
| same | `DynamicBufferManager` | `public boolean setActiveBuffers(ResourceLocation name, int activeBuffers)` | Returns false immediately when `Veil.IRIS`. When the overall set changes: `deleteFramebuffers()`; asks every vanilla `ShaderInstance` in `GameRenderer.shaders` (`DynamicBufferGameRendererAccessor.getShaders()`) to `veil$swapBuffers(activeBuffers)` and schedules recompiles through `VanillaShaderCompiler.reload(...)`; calls `ShaderManager.setActiveBuffers(...)` for Veil's own shaders; posts `onVeilDynamicBuffersChanged(new DynamicBuffersChange(old, new))`. |
| same | `DynamicBufferManager` | `public boolean isEnabled()` = `activeBuffers != 0 && enabled`; `public void setEnabled(boolean)` | A per-frame gate. Set by mixins (below). No-op under Iris. |
| same | `DynamicBufferManager` | `public void setupRenderState(ResourceLocation name, @Nullable RenderTarget renderTarget, boolean setViewport)` | Only when `isEnabled()`. Lazily builds an `AdvancedFbo` per `name`: attachment 0 = `renderTarget.getColorTextureId()` (wrapped), then one wrapped attachment per **active** buffer type in enum order, depth = `renderTarget.getDepthTextureId()` (wrapped). Registers it with `FramebufferManager.setFramebuffer(name, fbo)` and binds it. A null `renderTarget` falls back to `MAIN_WRAPPER` on the main target. |
| same | `DynamicBufferManager` | attachment order | Attachment index of a buffer = `1 + bitCount(activeBuffers & (mask − 1))`. With only ALBEDO+NORMAL active: 0 = main colour, 1 = albedo, 2 = normal. This is what FGC's Flywheel patch hard-codes. If `LIGHT_UV`, `LIGHT_COLOR` or `DEBUG` are also enabled by another mod, albedo and normal stay at 1 and 2 (they are the lowest ordinals). |
| same | `DynamicBufferManager` | `public int getBufferTexture(DynamicBufferType buffer)` | If the buffer is active: asks the main render target's wrapper (`RenderTargetExtension.veil$getTexture(index)`) first; if that is 0, returns the manager's own texture id. If inactive: the missing-texture atlas id. |
| same | `DynamicBufferManager` | `public AdvancedFbo getDynamicFbo(AdvancedFbo framebuffer)` | For first-person and perspective rendering: a pooled FBO with the given colour 0 and depth, plus **new** dynamic colour buffers. |
| same | `DynamicBufferManager` | `public void endFrame()` | Clears every wrapper FBO's dynamic attachments to (0,0,0,0) with `clearBuffers` = `GL_COLOR_ATTACHMENT1 + ordinal` for each type; frees unused pooled FBOs; applies ready shader recompiles within 2 ms. So albedo alpha is 0 wherever nothing wrote it that frame. |
| same | `DynamicBufferManager` | `public void resizeFramebuffers(int width, int height)` | Deletes wrapper FBOs and re-allocates the textures. |
| `VEIL/impl/client/render/dynamicbuffer/DynamicBufferShard.java` | `DynamicBufferShard extends RenderStateShard` (`@Internal`) | setup: `FramebufferStack.push(name); dynamicBufferManager.setupRenderState(name, targetSupplier.get(), true);` clear: `FramebufferStack.pop(name)` | Skipped when `Veil.platform().hasErrors()`, when rendering a perspective, or when `!isEnabled()`. |
| `VEIL/VeilClient.java` (l.61-85 of the decompile) | `VeilClient` | `RenderTypeShardRegistry.addGenericShard(renderType -> "main_target".equals(getOutputName(renderType)), new DynamicBufferShard(DynamicBufferManager.MAIN_WRAPPER, () -> Minecraft.getInstance().getMainRenderTarget()))` and the same for `translucent_target`, `particles_target`, `weather_target`, `clouds_target`, `item_entity_target` | **Which vanilla render types write the buffers:** every `RenderType.CompositeRenderType` whose output state is one of those six names gets the shard. That covers all ordinary render types (`main_target` is the default output). |
| `VEIL/mixin/rendertype/client/RenderTypeMixin.java` | `RenderTypeMixin` | `@Mixin(RenderType.class)`; `@Inject(method = "create(Ljava/lang/String;Lcom/mojang/blaze3d/vertex/VertexFormat;Lcom/mojang/blaze3d/vertex/VertexFormat$Mode;IZZLnet/minecraft/client/renderer/RenderType$CompositeState;)Lnet/minecraft/client/renderer/RenderType$CompositeRenderType;", at = @At("RETURN"))` | Calls `RenderTypeShardRegistry.inject(...)` on every created composite render type. |
| `VEIL/impl/client/render/dynamicbuffer/DynamicBufferProcessor.java` | `DynamicBufferProcessor implements ShaderPreProcessor` (`@Internal`) | `modify(ShaderPreProcessor.Context ctx, GlslTree tree)` | **How vanilla shaders are rewritten.** Forces `#version` ≥ 330 core. For each active type `i` it declares `layout(location = 1 + i) out vec4 VeilDynamic<Name>` in the fragment shader and feeds it from the vertex shader through `Pass<VeilDynamicName>` varyings. |
| same | `DynamicBufferProcessor` | ALBEDO rule | Vertex: if `minecraft_mix_light(a, b, c, color)` is called, pass its 4th argument; else pass the vertex `Color` attribute if the format has one. Fragment: `VeilDynamicAlbedo = texture(Sampler0, …) [* ColorModulator] * PassVeilDynamicAlbedo` when a `texture(Sampler0, …)` call is found, else `PassVeilDynamicAlbedo [* ColorModulator]`. So albedo = texture × vertex colour **before** lightmap and fog. |
| same | `DynamicBufferProcessor` | NORMAL rule | Vertex (formats with a normal element): adds `uniform mat3 NormalMat` and `PassVeilDynamicNormal = NormalMat * Normal`. Fragment: `VeilDynamicNormal = vec4(PassVeilDynamicNormal, 1.0)`. Shaders `particle`, `rendertype_leash`, `rendertype_text` write `vec4(0,0,1,1)`. `rendertype_lines` writes `vec4(0,0,0,1)` and gets only ALBEDO otherwise. |
| same | `DynamicBufferProcessor` | LIGHT_UV / LIGHT_COLOR rules | Derived from `minecraft_sample_lightmap(sampler, uv)` or a `texelFetch(sampler, UV2 / 16, 0)` in the vertex shader. |
| same | `DynamicBufferProcessor` | markers | A shader can mark a variable with `#veil:albedo`, `#veil:normal`, etc. (`tree.getMarkers()`, key `"veil:" + type.getName()`); the marked value is copied to the buffer output instead of the automatic rule. |
| `VEIL/mixin/pipeline/client/PipelineShaderInstanceMixin.java` | `PipelineShaderInstanceMixin` | `@Mixin(ShaderInstance.class)`; `@Inject(method = "setDefaultUniforms", at = @At("TAIL"))` | Sets `NormalMat` to `projectionMatrix.normal(...)` of the **first** matrix argument (the model-view matrix in `setDefaultUniforms(Mode, Matrix4f, Matrix4f, Window)`), `VeilRenderTime`, and `VeilBlockFaceBrightness[0..5]` from `level.getShade(direction, true)`. The normal buffer is therefore **view space**. |
| `VEIL/mixin/shader_recompile/client/ShaderRecompileShaderInstanceMixin.java` | `ShaderRecompileShaderInstanceMixin` | `@Mixin(ShaderInstance.class)`; `veil$swapBuffers(int)`, `veil$applyCompile()`, `veil$isRecompileReady(int)`; `@Inject(method = "apply", at = @At("HEAD"))` | Each vanilla `ShaderInstance` keeps one GL program per buffer mask (`veil$programCache`). New sources are compiled off-thread by `VanillaShaderCompiler` and linked on the render thread at `apply` or in `DynamicBufferManager.endFrame`. |
| `VEIL/impl/client/render/dynamicbuffer/VanillaShaderCompiler.java` | `VanillaShaderCompiler` | `public CompletableFuture<?> reload(Collection<ShaderInstance> shaders)` | Thread pool "VeilVanillaShaderCompile"; shaders used last frame are compiled first. Skips `ShaderProgramImpl.Wrapper` (Veil's own shaders). |
| `VEIL/api/client/render/VeilRenderSystem.java` (bootstrap) | `VeilRenderSystem` | `VeilEventPlatform.INSTANCE.onVeilDynamicBuffersChanged(change -> { ... if (change.hasChanged(DynamicBufferType.NORMAL)) rebuildChunks(); ... })` | Turning the NORMAL buffer on or off rebuilds all chunk meshes. Also forwards the mask to `SodiumCompat.INSTANCE.setActiveBuffers(...)` when Sodium is present. |
| `VEIL/forge/mixin/client/dynamicbuffer/ModelBlockRendererMixin.java` | `ModelBlockRendererMixin` | `@Mixin(ModelBlockRenderer.class)`; injects on `tesselateBlock(...ModelData, RenderType)V` HEAD/RETURN; four `@ModifyArg(method = "renderModelFaceFlat", ... putQuadData ..., index = 6..9)` | While the NORMAL buffer is active, the four per-vertex shade values passed to `putQuadData` by `renderModelFaceFlat` are forced to `1.0F`. Vanilla face shading is removed from non-AO block quads. Any code that meshes through `ModelBlockRenderer.tesselateBlock` gets unshaded quads while Veil's normal buffer is on. |

### When the buffers are bound during a frame

| file | class | injection | effect |
|---|---|---|---|
| `VEIL/mixin/dynamicbuffer/client/DynamicBufferLevelRendererMixin.java` | `@Mixin(value = LevelRenderer.class, priority = 200)` | `@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "...LevelRenderer;setupRender(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;ZZ)V", shift = Shift.BEFORE)) setupOpaque` | `setEnabled(true)` just before terrain setup. |
| same | same | two `@WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "...RenderStateShard$OutputStateShard;setupRenderState()V"))` (`setupState`, `clearState`) | Redirects the weather target to Veil's own `DynamicBufferShard("weather", ...)`; skips the particles target's vanilla output state while buffers are enabled. |
| same | same | `@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "...OutlineBufferSource;endOutlineBatch()V", ordinal = 0)) endOpaque` | `setEnabled(false)` after entities and block entities. |
| same | same | `@Inject(method = "renderLevel", at = @At("TAIL")) blit` | `setEnabled(false)`. |
| `VEIL/forge/mixin/client/dynamicbuffer/LevelRendererMixin.java` | `@Mixin(LevelRenderer.class)` | `@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/neoforged/neoforge/client/ClientHooks;dispatchRenderStage(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V", ordinal = 2, shift = Shift.BEFORE)) beginTranslucent` | `setEnabled(true)` again. In `MC/.../LevelRenderer.java` the calls with that exact signature are, in order, `AFTER_SKY` (l.957), `AFTER_ENTITIES` (l.1045), `AFTER_BLOCK_ENTITIES` (l.1117). Ordinal 2 is `AFTER_BLOCK_ENTITIES`. |
| same | same | two `@Inject` on `ParticleEngine.render(LightTexture, Camera, float, Frustum, Predicate)` BEFORE / AFTER | Binds / unbinds `DynamicBufferShard("particles", this::getParticlesTarget)` around particle rendering. |

Net result: buffers are bindable from before `setupRender` until the first `endOutlineBatch`, and again from `AFTER_BLOCK_ENTITIES` to the end of `renderLevel`. Inside those windows every draw through a vanilla render type binds `veil:dynamic_main` (or the matching transparency wrapper) and writes albedo/normal.

## 2.5 Veil mixins that touch rendering

All configs use `"plugin": "foundry.veil.VeilMixinPluginImpl"` and `"injectors": {"defaultRequire": 1}` — **every injection is required**; if a target instruction is missing (for example because another mod overwrote the method), the game fails to start. Mixin package list comes from `analysis\veil\veil.*.mixins.json`.

`VEIL/impl/VeilMixinPlugin.java` `shouldApplyMixin`: packages `foundry.veil.forge.mixin.client.{stage,perspective,debug}` apply their `.vanilla` variant without Sodium and their `.sodium` variant with it; **all of `foundry.veil.mixin.dynamicbuffer` is skipped when Iris is loaded**; `foundry.veil.forge.mixin.compat.<modid>` applies only when that mod is loaded; `PerformanceRenderTargetMixin` and `PerformanceLevelRendererMixin` are skipped when mod `affinity`, `hdr_mod` or `soulshade` is loaded.

| file | target | method / injection point | purpose |
|---|---|---|---|
| `VEIL/mixin/pipeline/client/PipelineLevelRendererMixin.java` (priority 800) | `LevelRenderer` | `renderLevel` @ `INVOKE_STRING popPush("entities")` | `FramebufferStack.push(null)` (save bound FBO). |
| same | `LevelRenderer` | `renderLevel` @ `INVOKE RenderSystem.getModelViewStack()` | `FramebufferStack.pop(null)`. |
| same | `LevelRenderer` | `prepareCullFrustum` HEAD | Update `CameraMatrices` (uniform block `veil:camera`). |
| same | `LevelRenderer` | `renderLevel` TAIL | Draw and composite lights. |
| same | `LevelRenderer` | `renderLevel` @ `INVOKE_STRING popPush("weather")` | Set a blend function for rain. |
| same | `LevelRenderer` | `renderWorldBorder` `@ModifyArg` on `RenderSystem.setShader(Supplier)` | Use `VeilVanillaShaders::getWorldborder`. |
| same | `LevelRenderer` | `initTransparency` / `deinitTransparency` RETURN | Register / remove `minecraft:translucent`, `item_entity`, `particles`, `weather`, `clouds` in `FramebufferManager`. |
| same | `LevelRenderer` | `blockChanged` TAIL | `VoxelShadowGrid.markBlockDirty(pos)`. |
| same | `LevelRenderer` | `setLevel` @ `INVOKE SectionOcclusionGraph.waitAndReset(ViewArea)` | `VeilRenderSystem.clearLevel()`. |
| same | `LevelRenderer` | `renderSectionLayer` TAIL | Draw extra layers of a `VeilRenderType.LayeredRenderType`. Also implements `veil$drawBlockLayer`, `veil$getCullFrustum`, `veil$markChunksDirty` (uses shadowed `visibleSections`). |
| `VEIL/mixin/dynamicbuffer/client/DynamicBufferLevelRendererMixin.java` (priority 200) | `LevelRenderer` | see 2.4 | Enable / disable dynamic buffers. |
| `VEIL/forge/mixin/client/dynamicbuffer/LevelRendererMixin.java` | `LevelRenderer` | see 2.4 | Re-enable for translucents; particles shard. |
| `VEIL/forge/mixin/client/dynamicbuffer/ModelBlockRendererMixin.java` | `ModelBlockRenderer` | see 2.4 | Remove flat-face shade while NORMAL is active. |
| `VEIL/forge/mixin/client/perspective/vanilla/LevelRendererMixin.java` | `LevelRenderer` | `setupRender` @ `INVOKE_STRING push("camera")` AFTER (cancellable); `renderLevel` TAIL | Own section occlusion graph for `LevelPerspectiveCamera`; swaps `visibleSections`. Vanilla-only variant. |
| `VEIL/mixin/performance/client/PerformanceLevelRendererMixin.java` | `LevelRenderer` | three `@Redirect` on `renderLevel` → `RenderTarget.clear(Z)V` ordinals 0, 3, 4 | Clear only the colour buffer of the item-entity, translucent and particles targets. |
| `VEIL/mixin/pipeline/client/PipelineGameRendererMixin.java` | `GameRenderer` | `renderLevel` HEAD; `bobView` HEAD/TAIL/`@ModifyArgs`; `resize` TAIL; `render` `@WrapWithCondition` and `@Inject` AFTER on `LevelRenderer.doEntityOutline()`; `render` AFTER `Lighting.setupFor3DItems()`; `render` TAIL; `renderLevel` `@Redirect RenderSystem.clear(IZ)V`; `renderLevel` AFTER `renderItemInHand`; `close` TAIL | Camera bob offset; resize Veil framebuffers; run default post pipelines (`VeilRenderSystem.renderPost(null)`) after entity outlines; GUI camera block; first-person FBO. |
| `VEIL/mixin/pipeline/client/PipelineMinecraftMixin.java` | `Minecraft` | `runTick` @ `INVOKE RenderTarget.bindWrite(Z)V` (slice from `RenderSystem.clear` to `GameRenderer.render`); `runTick` BEFORE `Window.updateDisplay()` | `VeilRenderSystem.beginFrame()` / `endFrame()`. `endFrame` clears auto-clear framebuffers, clears dynamic buffers, updates post-pipeline buffer requests, and reports "Did not pop all bound framebuffers" if the `FramebufferStack` is not empty. |
| `VEIL/mixin/pipeline/client/PipelineRenderTargetMixin.java` | `RenderTarget` | `destroyBuffers` HEAD, `createBuffers` RETURN, `bindRead` HEAD (cancellable), `bindWrite` HEAD (cancellable), `getColorTextureId` HEAD (cancellable), `getDepthTextureId` HEAD (cancellable); implements `RenderTargetExtension.veil$setWrapper(@Nullable AdvancedFbo)` and `veil$getTexture(int)` | Lets Veil substitute an `AdvancedFbo` for any vanilla `RenderTarget`: while a wrapper is set, bind and texture-id calls go to the wrapper and `frameBufferId`/`width`/`height` are swapped. |
| `VEIL/mixin/performance/client/PerformanceRenderTargetMixin.java` | `RenderTarget` | `copyDepthFrom` HEAD, `clear` HEAD, `_blitToScreen` HEAD (all cancellable); adds `veil$clearColorBuffer(boolean)` | Faster depth copy (`glCopyImageSubData` / `glBlitNamedFramebuffer`), texture clears (`glClearTexImage`), and screen blit (`glDrawTextureNV`, DSA blit, or shader `veil:blit_screen`). See "Not found / unverified" about its `MainTarget` guard. |
| `VEIL/mixin/pipeline/client/PipelineShaderInstanceMixin.java` | `ShaderInstance` | `setDefaultUniforms` TAIL | `NormalMat`, `VeilRenderTime`, `VeilBlockFaceBrightness`. |
| `VEIL/mixin/shader/client/ShaderInstanceMixin.java` (priority 800) | `ShaderInstance` | `getOrCreate` HEAD ×2 and RETURN; `close` HEAD; `apply` TAIL; `updateLocations` HEAD and TAIL | Runs vanilla shader sources through `VanillaShaderProcessor`; discovers uniforms and samplers that were added by Veil's rewrite. |
| `VEIL/mixin/shader_recompile/client/ShaderRecompileShaderInstanceMixin.java` | `ShaderInstance` | `<init>` TAIL, `apply` HEAD, `close` HEAD | Per-mask program cache and recompile. |
| `VEIL/mixin/shader_recompile/client/ShaderRecompileGameRendererMixin.java` | `GameRenderer` | `reloadShaders` RETURN | Body not read. |
| `VEIL/mixin/shader/client/ShaderGameRendererMixin.java` | `GameRenderer` | `@ModifyExpressionValue(method = {"lambda$reloadShaders$56", "method_36512"}, at = @At(value = "INVOKE", target = "Lcom/mojang/datafixers/util/Pair;getFirst()Ljava/lang/Object;"))` | Vanilla shader replacement hook (body only skimmed). |
| `VEIL/mixin/shader/client/ShaderProgramManagerMixin.java` | `ProgramManager` | `createProgram` HEAD, `linkShader` HEAD (cancellable) | Body not read. |
| `VEIL/mixin/shader/client/ShaderEffectInstanceMixin.java` | `EffectInstance` | `getOrCreate` HEAD/RETURN | Body not read. |
| `VEIL/mixin/pipeline/client/PipelineRenderSystemMixin.java` | `RenderSystem` | `setShader` TAIL; `setShaderLights` HEAD | Track current shader; capture `Light0/Light1` directions. |
| `VEIL/mixin/rendertype/client/RenderTypeMixin.java` | `RenderType` | `create(...)` RETURN | Inject shards (dynamic buffer shard) into every composite render type. |
| `VEIL/mixin/rendertype/client/CompositeStateBuilderMixin.java`, `CompositeStateMixin.java` | `RenderType.CompositeState.CompositeStateBuilder`, `RenderType.CompositeState` | `createCompositeState(OutlineProperty)` RETURN; `states` made `@Mutable` | Extra shard layers on render types; accessor interface. |
| `VEIL/forge/mixin/client/RenderTypeMixin.java` (priority 500) | `RenderType` | `chunkBufferLayers` RETURN (cancellable) | Appends custom block layers registered through `VeilRegisterBlockLayersEvent`. |
| `VEIL/forge/mixin/client/RenderBuffersMixin.java` | `RenderBuffers` | `<init>` HEAD | Body not read. |
| `VEIL/mixin/pipeline/client/PipelineVertexBufferMixin.java` | `VertexBuffer` | `draw` HEAD (cancellable); `@ModifyArg` on `RenderSystem.drawElements(III)V` | Instanced / indirect draws. Body not read. |
| `VEIL/mixin/pipeline/client/PipelineParticleRenderTypeMixin.java` | `ParticleRenderType$1`, `ParticleRenderType$3` | `begin` `@Redirect RenderSystem.defaultBlendFunc()` | Body not read. |
| `VEIL/mixin/pipeline/client/PipelineGlStateManagerMixin.java` | `GlStateManager` | `@WrapOperation` on `_glGenBuffers`, `_glGenVertexArrays`, `glGenFramebuffers`, `glGenRenderbuffers` | Body not read (object creation, likely DSA). |
| `VEIL/mixin/pipeline/client/PipelineWindowMixin.java`, `VEIL/mixin/fix/WindowMixin.java` | `Window` | `@ModifyArg` on `<init>` → `GLFW.glfwWindowHint(II)V` ordinals 2/3 and 4/5 | If the requested GL major version is 3, the minor version is raised to at least 3 (GL 3.3). |
| `VEIL/mixin/pipeline/client/PipelineTextureManagerMixin.java`, `PipelineAbstractTextureMixin.java`, `PipelineAutoStorageIndexBufferMixin.java`, `PipelineFrustumMixin.java`, `PipelinePoseStackMixin.java`, `PipelineDebugScreenOverlayMixin.java`, `VEIL/mixin/performance/client/PerformanceAbstractTextureMixin.java`, `PerformanceScreenEffectRendererMixin.java`, `VEIL/mixin/perspective/client/FrustumMixin.java` | `TextureManager`, `AbstractTexture`, `AutoStorageIndexBuffer`, `Frustum`, `PoseStack`, `DebugScreenOverlay`, `ScreenEffectRenderer` | — | Targets confirmed from the `@Mixin` lines; bodies not read. |
| Accessors | `GameRenderer` (`DynamicBufferGameRendererAccessor`, `perspective.accessor.GameRendererAccessor`), `LevelRenderer` (`perspective.accessor.LevelRendererAccessor`), `RenderTarget` (`FramebufferRenderTargetAccessor`), `BufferSource`, `NativeImage`, `ReloadableResourceManager`, `RenderStateShard`, `RenderType`, `Program` | `@Accessor` / `@Invoker` | Used by the code above. |

## 2.6 Events and hooks

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/platform/VeilEventPlatform.java` | `VeilEventPlatform` | `VeilEventPlatform INSTANCE = ServiceLoader.load(VeilEventPlatform.class)...` | Loader-neutral registration front end. |
| `VEIL/forge/platform/NeoForgeVeilEventPlatform.java` | `NeoForgeVeilEventPlatform` (`@Internal`) | `onVeilRenderLevelStage(VeilRenderLevelStageEvent)` | Registered on **`NeoForge.EVENT_BUS`** as a listener of NeoForge's own `RenderLevelStageEvent`; stages are translated through `STAGE_MAPPING`. Veil has no separate NeoForge stage event class. |
| same | `NeoForgeVeilEventPlatform` | `onFreeNativeResources`, `preVeilPostProcessing`, `postVeilPostProcessing` | `NeoForge.EVENT_BUS`. |
| same | `NeoForgeVeilEventPlatform` | `onVeilAddShaderProcessors`, `onVeilRegisterBlockLayers`, `onVeilRegisterFixedBuffers`, `onVeilRegisterGlobalControllers`, `onVeilRegisterInspectors`, `onVeilRendererAvailable`, `onVeilShaderCompile`, `onVeilDynamicBuffersChanged` | The calling mod's **mod event bus** (`getModBus()` throws "Veil platform events must be registered from mod constructor" outside a mod constructor). |
| `VEIL/api/event/VeilRenderLevelStageEvent.java` | `VeilRenderLevelStageEvent` (`@FunctionalInterface`) | `void onRenderLevelStage(Stage, LevelRenderer, BufferSource, MatrixStack, Matrix4fc, Matrix4fc, int, DeltaTracker, Camera, Frustum)`; `enum Stage { AFTER_SKY, AFTER_SOLID_BLOCKS, AFTER_CUTOUT_MIPPED_BLOCKS, AFTER_CUTOUT_BLOCKS, AFTER_ENTITIES, AFTER_BLOCK_ENTITIES, AFTER_TRANSLUCENT_BLOCKS, AFTER_TRIPWIRE_BLOCKS, AFTER_PARTICLES, AFTER_WEATHER, AFTER_LEVEL }` | Stage names used by post pipelines (`"stage"` field). |
| `VEIL/forge/event/*.java` | NeoForge event classes | `ForgeFreeNativeResourcesEvent`, `ForgeVeilAddShaderProcessorsEvent` (`IModBusEvent`), `ForgeVeilDynamicBuffersChangedEvent` (`IModBusEvent`, `getChange()`), `ForgeVeilPostProcessingEvent` with nested `Pre` and `Post` (`getName()`, `getPipeline()`, `getContext()`; game bus), `ForgeVeilRegisterBlockLayersEvent`, `ForgeVeilRegisterFixedBuffersEvent`, `ForgeVeilRegisterGlobalControllersEvent`, `ForgeVeilRegisterInspectorsEvent`, `ForgeVeilRendererAvailableEvent` (`IModBusEvent`, `getRenderer()`), `ForgeVeilShaderCompileEvent` | Package `foundry.veil.forge.event`. A NeoForge mod can subscribe to these classes directly. Only the four whose source was opened have their members listed. |
| `VEIL/forge/platform/NeoForgeVeilClientPlatform.java` | `NeoForgeVeilClientPlatform` | posts `ForgeVeilPostProcessingEvent.Pre/Post` on `NeoForge.EVENT_BUS`; the others with `ModLoader.postEvent(...)` | Where the events are fired. |
| `VEIL/forge/impl/ForgeRenderTypeStageHandler.java` | `ForgeRenderTypeStageHandler` | `@EventBusSubscriber(modid = "veil", value = Dist.CLIENT)`; `@SubscribeEvent(priority = EventPriority.LOWEST) public static void onRenderLevelStageEnd(RenderLevelStageEvent event)` | At every NeoForge render stage: flushes fixed-buffer render types registered for that stage, then (unless rendering a perspective) calls `VeilRenderSystem.renderPost(veilStage)` → `PostProcessingManager.runDefaultPipeline(stage)`. **Stage-bound post pipelines only run if NeoForge's `RenderLevelStageEvent` is still dispatched.** |

### Framebuffers, post pipelines, shaders

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/api/client/render/framebuffer/VeilFramebuffers.java` | `VeilFramebuffers` | `MAIN = minecraft:main`, `FIRST_PERSON = veil:first_person`, `BLOOM = veil:bloom`, `LIGHT = veil:light`, `POST = veil:post`, `TRANSLUCENT_TARGET = minecraft:translucent`, `ITEM_ENTITY_TARGET = minecraft:item_entity`, `PARTICLES_TARGET = minecraft:particles`, `WEATHER_TARGET = minecraft:weather`, `CLOUDS_TARGET = minecraft:clouds` | Well-known names. |
| `VEIL/api/client/render/framebuffer/FramebufferManager.java` | `FramebufferManager extends CodecReloadListener<FramebufferDefinition>` | `FRAMEBUFFER_LISTER = FileToIdConverter.json("pinwheel/framebuffers")` | **Packs define framebuffers** as `assets/<ns>/pinwheel/framebuffers/<name>.json` (`FramebufferDefinition.CODEC`). Normal pack priority applies, so a higher pack replaces a definition (that is how FGC replaces `veil:light`). |
| same | `FramebufferManager` | `@Nullable public AdvancedFbo getFramebuffer(ResourceLocation name)`, `public Map<ResourceLocation, AdvancedFbo> getFramebuffers()`, `@Nullable public FramebufferDefinition getFramebufferDefinition(ResourceLocation name)` | Public lookups. |
| same | `FramebufferManager` | `public void setFramebuffer(ResourceLocation name, AdvancedFbo fbo)`, `@Nullable public AdvancedFbo removeFramebuffer(ResourceLocation name)`, `public void setDefinition(ResourceLocation name, FramebufferDefinition definition)` | **Public way to register your own FBO under a name** (marked "manual": never auto-cleared, never freed by Veil; replacing a pack-defined one frees the old and logs a warning). `apply` ends with `setFramebuffer(MAIN, AdvancedFbo.getMainFramebuffer())`. |
| same | `FramebufferManager` | `@Internal public void resizeFramebuffers(int, int)`, `@Internal public void clear()` | Screen-sized definitions are rebuilt on resize; auto-clear framebuffers are cleared at end of frame. |
| `VEIL/api/client/render/framebuffer/AdvancedFbo.java` | `AdvancedFbo` | `static AdvancedFbo.Builder withSize(int width, int height)`; `Builder.addColorTextureWrapper(int textureId)`, `Builder.setDepthTextureWrapper(int textureId)`, `Builder.build(boolean create)`; `static AdvancedFbo getMainFramebuffer()`; `static void unbind()`; `resolveToAdvancedFbo(AdvancedFbo, int mask, int filtering)`; `resolveToRenderTarget(RenderTarget, int, int)` | Lets a mod wrap its own GL textures in a Veil FBO. `unbind()` binds the main render target (`mainTarget.bindWrite(true)`). |
| `VEIL/api/client/render/post/PostProcessingManager.java` | `PostProcessingManager extends CodecReloadListener<CompositePostPipeline>` | `FileToIdConverter.json("pinwheel/post")` | **Packs define pipelines** as `assets/<ns>/pinwheel/post/<name>.json`. Several packs' files for the same id are merged by priority unless one sets replace (`prepare`). |
| same | `PostProcessingManager` | `public boolean add(ResourceLocation pipeline)`, `add(int priority, ResourceLocation pipeline)`, `remove(ResourceLocation)`, `isActive(ResourceLocation)`, `@Nullable public PostPipeline getPipeline(ResourceLocation)`, `public void runPipeline(PostPipeline)`, `runPipeline(PostPipeline, boolean resolvePost)`, `getPipelines()`, `getActivePipelines()` | Active pipelines run in `runDefaultPipeline(stage)` at the pipeline's `getRenderStage()`; `null` stage = after `LevelRenderer.doEntityOutline()` in `GameRenderer.render`. A pipeline only runs when the dynamic buffers it needs are already active; `endFrame()` requests them under the name `veil:post`. |
| `VEIL/api/client/render/post/stage/` | stage types | `BlitPostStage`, `CopyPostStage`, `DepthFunctionPostStage`, `MaskPostStage`, `CompositePostPipeline`, `FramebufferPostStage` | JSON stage types seen: `veil:blit`, `veil:mask`, `veil:depth_function`. |
| `VEIL/api/client/render/shader/ShaderManager.java` | `ShaderManager` | `PROGRAM_SET = new ShaderSourceSet("pinwheel/shaders/program")`; `INCLUDE_LISTER = new FileToIdConverter("pinwheel/shaders/include", ".glsl")`; `@Internal public void setActiveBuffers(int activeBuffers)` | Veil shader programs live in `assets/<ns>/pinwheel/shaders/program/<name>.json` (+ `.vsh`/`.fsh`), includes in `pinwheel/shaders/include`. A pack can replace `veil:light/point` by shipping those paths. |
| `VEIL/api/client/render/shader/texture/ShaderTextureSource.java`, `FramebufferSource.java` | `ShaderTextureSource`, `FramebufferSource` | program JSON `"textures"`: either a plain id (location source) or `{"type":"framebuffer","name":"<fbo>[:depth]","sampler":N}` | `FramebufferSource` resolves `name` through `FramebufferManager.getFramebuffer` (global context); `:depth` selects the depth texture attachment; `sampler` selects the colour attachment index. |
| `VEIL/api/event/VeilAddShaderPreProcessorsEvent.java` | `VeilAddShaderPreProcessorsEvent.Registry` | `addPreprocessorFirst(ShaderPreProcessor, boolean)`, `addPreprocessor(ShaderPreProcessor, boolean)` | Hook to add GLSL pre-processors (the dynamic-buffer rewrite is one). |
| `VEIL/api/client/render/VeilRenderer.java` | `VeilRenderer` | `@Deprecated(forRemoval = true) @ScheduledForRemoval(inVersion = "5.0.0") public ShaderModificationManager getShaderModificationManager()`; `@Internal public ShaderInjectionManager getShaderInjectionManager()` | Shader modification system. `ShaderModificationManager.applyModifiers(ResourceLocation shaderId, GlslTree tree, int flags)` is deprecated; `ShaderInjectionManager` (`applyModifiers(ResourceLocation, GlslTree, boolean)`, `getModifiers(ResourceLocation)`, `getReplacement(ResourceLocation)`) is the current one. Their resource paths and formats were not read. |
| `VEIL/api/client/render/CameraMatrices.java` | `CameraMatrices` | layout: `ProjMat`, `IProjMat`, `ViewMat`, `IViewMat`, `IViewRotMat`, `CameraPosition`, `NearPlane`, `CameraBobOffset`, `FarPlane`; `public void update(Matrix4fc projection, Matrix4fc modelView, double x, double y, double z)` | Uniform block `veil:camera` (`VeilShaderBufferRegistry.CAMERA`). `VeilRenderer.getCameraMatrices()` is public. |
| `VEIL/api/client/render/VeilLevelPerspectiveRenderer.java` | `VeilLevelPerspectiveRenderer` | `public static AdvancedFbo render(AdvancedFbo framebuffer, @Nullable Entity cameraEntity, Matrix4fc modelView, Matrix4fc projection, Vector3dc cameraPosition, Quaternionfc cameraOrientation, float renderDistance, DeltaTracker deltaTracker, boolean drawLights)`; `public static boolean isRenderingPerspective()` | Renders the level a second time into a given FBO by calling `levelRenderer.prepareCullFrustum(...)` and `levelRenderer.renderLevel(deltaTracker, false, CAMERA, gameRenderer, gameRenderer.lightTexture(), ...)` with the main render target wrapped (`veil$setWrapper(drawFbo)`), window size and projection swapped. Any mod that uses it (mirrors, portals, cameras) re-enters `LevelRenderer.renderLevel`. WorldRender must tolerate a re-entrant `renderLevel` with a different camera and a wrapped main target, and can detect it with `isRenderingPerspective()`. |

## 2.7 Compatibility code and GL requirements

| file | class | method/field | finding |
|---|---|---|---|
| `VEIL/Veil.java` | `Veil` | `public static final boolean SODIUM = PLATFORM.isModLoaded("sodium")`, `IRIS = PLATFORM.isModLoaded("iris")`, `IMGUIMC` | Mod-presence flags. |
| `VEIL/impl/client/render/dynamicbuffer/DynamicBufferManager.java` | `DynamicBufferManager` | `setActiveBuffers`: `if (Veil.IRIS) return false;` `setEnabled`: `if (!Veil.IRIS) ...` | **With Iris installed, dynamic buffers never turn on**, shader pack or not. Albedo/normal lookups then return the missing-texture id. This matches FGC's statement that Veil's light pass does not work under Iris. |
| `VEIL/api/compat/IrisCompat.java` | `IrisCompat` | `getLoadedShaders()`, `getRenderTargets()`, `areShadersLoaded()`, `recompile()`, `getPipelineClass()` | Service interface; implementation `VEIL/forge/compat/iris/VeilForgeIrisCompat.java` (not read). Mixins: `forge/mixin/compat/iris/IrisRenderingPipelineMixin` (`destroy` TAIL), `IrisRenderTargetMixin` (target `RenderTarget`), `ShaderWrapperMixin`, `IrisRenderingPipelineAccessor`, and `forge/mixin/client/perspective/iris/PipelineManagerMixin` (`preparePipeline`). |
| `VEIL/api/compat/SodiumCompat.java` | `SodiumCompat` | `getLoadedShaders()`, `recompile()`, `@Internal setActiveBuffers(int)`, `markChunksDirty()`, render-list getters/setters | Service interface; implementation `VEIL/forge/compat/sodium/VeilForgeSodiumCompat.java` (not read). Sodium chunk shaders and vertex format are patched to write the dynamic buffers by `forge/mixin/compat/sodium/*` (`ShaderChunkRendererMixin`, `ShaderLoaderMixin`, `ShaderParserMixin`, `ChunkMeshFormatsMixin`, `ChunkShaderOptionsMixin`, `ChunkVertexConsumerMixin`, `BlockRendererMixin`, `DefaultFluidRendererMixin`, `DefaultShaderInterfaceMixin`, …) and `VEIL/impl/compat/sodium/SodiumShaderPreProcessor.java`. This is the precedent: **a replacement terrain renderer has to be taught to write Veil's buffers; Veil does not do it generically.** |
| `analysis\veil\META-INF\neoforge.mods.toml` | — | dependencies | `rubidium`, `embeddium`, `celeritas` are declared `incompatible`; `sodium` optional `[0.8.12-alpha.2+mc1.21.1,)`. |
| `VEIL/api/compat/FlashbackCompat.java` | `FlashbackCompat` | `backup(Matrix4f, Quaternionf)`, `restore(...)` | Used only by the perspective renderer. |
| `VEIL/impl/client/render/pipeline/VeilShaderBlockState.java` | `VeilShaderBlockState` | `public static final int RESERVED_BINDINGS = Veil.platform().isModLoaded("flywheel") ? 8 : 0` | **The only Flywheel-aware code in Veil**: it leaves uniform-buffer binding points 0–7 to Flywheel. Veil does not make Flywheel write the dynamic buffers; FGC does that. |
| `VEIL/api/client/render/VeilRenderSystem.java` | `VeilRenderSystem` | `directStateAccessSupported()` (GL 4.5 or `ARB_direct_state_access`), `clearTextureSupported()` (4.4 / `ARB_clear_texture`), `copyImageSupported()` (4.3 / `ARB_copy_image`), `computeSupported()`, `shaderStorageBufferSupported()`, `atomicCounterSupported()`, `multibindSupported()`, `nvDrawTextureSupported()`, `drawIndirectSupported()`, … | Capability checks, each a memoised `glCapability(...)`. They choose between code paths (`DSAAdvancedFboImpl` vs `LegacyAdvancedFboImpl`, `DSAVanillaAdvancedFboWrapper` vs `LegacyVanillaAdvancedFboWrapper`); none of the light path hard-requires more than what the window provides. |
| `VEIL/mixin/pipeline/client/PipelineWindowMixin.java`, `fix/WindowMixin.java` | — | — | Requested context is raised to GL 3.3 when Minecraft asks for 3.x. The dynamic-buffer rewrite sets `#version 330 core`. |
| `VEIL/api/client/render/shader/ShaderFeature.java` | `ShaderFeature` | `COMPUTE, SHADER_STORAGE, ATOMIC_COUNTER, BINDLESS_TEXTURE, CUBE_MAP_ARRAY, FLOAT64, INT64, VERTEX_ATTRIBUTE64, TESSELLATION`; `isSupported()` | `required_features` in a program JSON. The point/area/directional light programs declare none. |
| `VEIL/forge/platform/NeoForgeVeilPlatform.java` | `NeoForgeVeilPlatform` | `hasErrors()` → `ModLoader.hasErrors()` | Veil skips most of its frame work when mod loading failed. |

## 2.8 What breaks in Veil's light pass

### (a) Terrain is not drawn through vanilla shaders

- Albedo and normal are written only by (1) rewritten vanilla `ShaderInstance`s drawn through vanilla render types, (2) Sodium via Veil's Sodium mixins, (3) Veil shaders with `#veil:` markers, (4) Flywheel via FGC's patch. A custom terrain pipeline is none of these.
- `DynamicBufferManager.endFrame()` clears the buffers to 0 each frame. `point.fsh` does `if (albedoColor.a == 0) discard;`. **Result: no Veil light on any terrain pixel.** Entities, block entities, particles and Flywheel instances still drawn by vanilla keep receiving it, so lamps would light mobs but not the ground.
- Worse case: if WorldRender draws terrain into the main colour texture while `veil:dynamic_main` happens to be bound and its fragment shader does not declare outputs 1 and 2, the values written to those attachments are undefined by GL.
- `ModelBlockRendererMixin` removes flat-face shade while NORMAL is active. If WorldRender's mesher calls `ModelBlockRenderer.tesselateBlock`, its vertex colours change whenever a lamp turns Veil's buffers on, and `VeilRenderSystem` calls `rebuildChunks()` at that moment.

### (b) The main render target's depth is written by another renderer

- The light volume depth test uses a **blit** of the main framebuffer's depth into `veil:light`. The blit needs the same depth format on both sides (FGC forces `DEPTH32F_STENCIL8` on `veil:light` for the stencil-enabled main target). If WorldRender replaces the main target's depth attachment with another format, the blit fails with a GL error every frame and no light is drawn — the exact failure FGC's pack fixes.
- The shader samples `minecraft:main:depth` = the main `RenderTarget`'s depth texture id. If WorldRender keeps scene depth only in its own G-buffer, Veil reconstructs positions from whatever is in the main depth (cleared = far plane), and both the depth test and the position are wrong.
- `screenToWorldSpace` assumes conventional depth (near = 0, far = 1 in window space) and the `ProjMat`/`ViewMat` captured at `LevelRenderer.prepareCullFrustum`. Reversed-Z, a jittered projection (TAA), or a different near/far than the matrices passed to `prepareCullFrustum` shift every reconstructed position; lights then slide or vanish.
- The depth test is `greater` with depth writes off, so the main depth must already hold all opaque geometry when `renderLevel` reaches its tail.

### (c) Another mod composites its own lighting

- `composite.fsh` adds the light buffer to whatever is in the main colour texture at the tail of `renderLevel`: `main.rgb + light`. If WorldRender has already shaded the same Veil lights in its own pass, they are added twice.
- The add happens in the main target's colour space after WorldRender's tone mapping (if WorldRender tone-maps before `renderLevel` returns) with albedo taken from Veil's buffer, not from WorldRender's PBR material. It ignores roughness, metalness, AO and WorldRender's exposure.
- `runPipeline` copies main → `veil:post` (RGB16F, no alpha: `"format": "RGB16F"`) and blits `veil:post` back onto the main colour buffer. The main target's alpha channel is not preserved through an RGB16F intermediate. A renderer that stores data in main alpha loses it on frames where Veil composites.
- The pass runs twice per frame (level tail, and after the hand through `VeilFirstPersonRenderer.unbind`).
- Veil leaves `AdvancedFbo.unbind()` (main target bound) and restores depth func `515`, depth test off, blend off, default blend func in `PostProcessingManager.clear()`. WorldRender must not assume GL state survives the tail of `renderLevel`.

## 2.9 Integration options for WorldRender

### (i) Read Veil's lights each frame and shade them in WorldRender's clustered deferred pass

Feasible with **public Veil API only**.

| step | member | file |
|---|---|---|
| Get the renderer | `VeilRenderSystem.renderer()` → `VeilRenderer.getLightRenderer()` | `VEIL/api/client/render/VeilRenderSystem.java`, `VeilRenderer.java` |
| Enumerate point lights | `LightRenderer.getLights(LightTypeRegistry.POINT.get())` → `Collection<? extends LightRenderHandle<PointLightData>>` | `LightRenderer.java`, `LightTypeRegistry.java` |
| Enumerate every type | `LightRenderer.getRenderers()` → `Map<LightType<?>, LightTypeRenderer<?>>`, then `LightTypeRenderer.getLights()`; also `LightTypeRegistry.AREA`, `DIRECTIONAL` | same |
| Read one light | `handle.getLightData()` → `getPosition()` (`Vector3dc`, world), `getRadius()`, `getColor().red()/green()/blue()`, `getBrightness()`, `isOcclusionEnabled()`; `handle.isValid()` | `PointLightData.java`, `LightData.java`, `Colorc.java`, `LightRenderHandle.java` |
| Change detection | `LightData.getRevision()` (incremented by every setter) | `LightData.java` |
| Timing | FGC updates its lights in `RenderFrameEvent.Pre`, before `GameRenderer.render`. Reading during `renderLevel` sees this frame's values. All access is render-thread only (`RenderSystem.assertOnRenderThreadOrInit()` in `addLight`). | `LightGlow.java` |

To match Veil's look, reproduce 2.2: Lambert wrapped with 0.4 ambient, `(1 − d/r)³` falloff, radiance = `color × brightness`, 5% non-albedo term. WorldRender is free to substitute a physically based BRDF, but FGC's brightness values (0.2 / 0.5) were tuned by eye against this exact formula.

Occlusion flag: read `isOcclusionEnabled()` and honour it with WorldRender's own shadows. To reuse Veil's grid instead, `VoxelShadowGrid.getTextureId()` and `getUniformGridPos()` are public static (class is `@Internal`, package `foundry.veil.impl.client.render.light`). The grid is only refreshed inside `LightRenderer.render` → `VoxelShadowGrid.setup()`. If Veil's own pass is suppressed, WorldRender must call `VoxelShadowGrid.setup()` itself on the render thread each frame (it is `public static`), and should first reset GL unpack state as FGC's mixin does.

Missing piece: this option alone does not stop Veil from also drawing and compositing the lights (2.8 c). On terrain Veil discards anyway (alpha 0), but entities, block entities and Flywheel parts would be lit twice. To stop Veil's pass:

| approach | members needed | public? |
|---|---|---|
| Mixin: `@Inject(method = "drawLights", at = @At("HEAD"), cancellable = true)` on `foundry.veil.api.client.render.VeilRenderSystem`, `cir.setReturnValue(false)`. Signature: `public static boolean drawLights(ProfilerFiller profiler, CullFrustum cullFrustum)`. Covers the level tail, the first-person pass and perspectives. | one mixin | No (mixin). FGC already injects (non-cancelling, `require = 0`) at the same HEAD; ordering between the two decides whether FGC's unpack-state reset still runs. |
| Caveat of cancelling | `PipelineLevelRendererMixin.blit` calls `AdvancedFbo.unbind()` when `drawLights` returns false; `LightRenderer.render` is what calls `enableBuffers(veil:lights, …)` / `disableBuffers(...)` and `VoxelShadowGrid.setup()`. With the method cancelled, Veil's own `veil:lights` buffer request never changes, but FGC's `comedymonkeysaddons:light_glow` hold still turns ALBEDO+NORMAL on whenever a lamp is lit, with its shader recompiles and `rebuildChunks()`. | — | — |
| Resource pack: replace `assets/veil/pinwheel/post/core/composite.json` so the stage copies main → `veil:post` without adding `LightSampler` (the pipeline must still write `veil:post`, because `runPipeline` always blits `veil:post` onto the main target afterwards). | data only | Yes. Veil still renders the light buffer (wasted work), and WorldRender must rank its pack against other packs. |

### (ii) Keep Veil's pass and feed it WorldRender's G-buffer

Feasible. Three ways, in rising order of intrusion.

| way | what to bind or substitute | members | public? |
|---|---|---|---|
| A. Write into Veil's own buffers | While `DynamicBufferManager.isEnabled()` and ALBEDO+NORMAL are active, bind `veil:dynamic_main` and have WorldRender's G-buffer resolve pass output location 0 = lit colour, location 1 = albedo (RGBA8, alpha ≠ 0), location 2 = **view-space** normal (RGB8_SNORM). This is exactly what FGC does for Flywheel. | `VeilRenderer.getDynamicBufferManger()`; `DynamicBufferManager.isEnabled()`, `getActiveBuffers()`, `setupRenderState(DynamicBufferManager.MAIN_WRAPPER, Minecraft.getInstance().getMainRenderTarget(), true)`; `FramebufferStack.push(...)` / `pop(...)`; or get raw texture ids with `DynamicBufferManager.getBufferTexture(DynamicBufferType.ALBEDO / NORMAL)` and blit into them | Public Java, but `@Internal` classes (`foundry.veil.impl.client.render.dynamicbuffer.DynamicBufferManager`). No mixin. |
| B. Re-point the light shaders with a pack | Register WorldRender's G-buffer FBO: `VeilRenderSystem.renderer().getFramebufferManager().setFramebuffer(<id>, AdvancedFbo.withSize(w,h).addColorTextureWrapper(albedoTex).addColorTextureWrapper(normalTex).setDepthTextureWrapper(depthTex).build(true))`. Ship `assets/veil/pinwheel/shaders/program/light/point.json` (and `area.json`, `directional.json`) whose `textures` use `{"type":"framebuffer","name":"<id>","sampler":N}` and `"<id>:depth"`. | `FramebufferManager.setFramebuffer`, `AdvancedFbo.Builder`, `FramebufferSource` | Fully public API + data. Replaces Veil assets, so pack order against FGC's and others' packs matters. The stock shader still expects a view-space normal and a non-zero albedo alpha. |
| C. Wrap the main render target | `((RenderTargetExtension) Minecraft.getInstance().getMainRenderTarget()).veil$setWrapper(fbo)` with an `AdvancedFbo` whose attachments 1 and 2 are WorldRender's albedo and normal; `getBufferTexture` then returns those. | `foundry.veil.ext.RenderTargetExtension` (mixin-implemented interface) | Internal. Veil itself sets and clears this wrapper for the first-person pass and perspectives, so it would fight with WorldRender. Not recommended. |

Depth for all three: the main render target's **depth texture** must contain WorldRender's scene depth, conventional (non-reversed) range, same format the `veil:light` definition expects, before the tail of `renderLevel`. The view and projection given to `LevelRenderer.prepareCullFrustum` must be the ones WorldRender rasterised with. WorldRender must also leave `LevelRenderer.renderLevel`'s tail, `prepareCullFrustum`, and `blockChanged` reachable (Veil's injections there are `require = 1`).

Limits of (ii): the light is still Veil's ad-hoc Lambert, added after WorldRender's shading as `main + light`. It does not go through WorldRender's BRDF, exposure, or tone mapping, and shadows are the 64³ voxel grid only.

### (iii) Both

Do (i) for all surfaces WorldRender shades itself (terrain and anything else in its G-buffer), and leave Veil's pass running for what vanilla, Flywheel and other mods draw afterwards (entities, block entities, particles, the first-person hand). No suppression mixin is needed **provided WorldRender's pixels have albedo alpha 0 in Veil's buffer** — which is automatically true when WorldRender never writes attachment 1 — because `point.fsh` discards those pixels. Requirements:

- WorldRender terrain draws must not have `veil:dynamic_main` bound, or must write alpha 0 to location 1. (Draw to WorldRender's own FBO and blit colour + depth to the main target.)
- The main depth texture must hold WorldRender's depth so Veil's light volumes are depth-tested and entity pixels reconstruct correctly.
- Result: each pixel is lit by exactly one system. The two systems use different BRDFs, so a mob standing on the ground is lit by Veil's formula and the ground by WorldRender's.

| option | public API only | needs `@Internal` Veil classes | needs a mixin |
|---|---|---|---|
| (i) read lights | Yes | Only if reusing `VoxelShadowGrid` | Only to stop Veil's own pass (`VeilRenderSystem.drawLights`) |
| (ii-A) write Veil's buffers | No | `DynamicBufferManager`, `FramebufferStack` | No |
| (ii-B) pack + `setFramebuffer` | Yes | No | No |
| (ii-C) wrap main target | No | `RenderTargetExtension` | No (interface cast) |
| (iii) both, split by alpha | Yes | No | No |

For the hard requirement ("integrates with, never replaces or bypasses FGC's coloured lighting"), option (iii) — or option (i) for everything with Veil's pass suppressed — keeps FGC untouched: FGC keeps registering its `PointLightData`, and WorldRender consumes the same objects.

Lights that never reach Veil's list (Light Strips, Festoon spots, `light_spot` blocks) can only be coloured from blockstate: block namespace `comedymonkeysaddons`, property `color`, property `light`, and the hex table in `assets/comedymonkeysaddons/light/emitters.json` (readable through the resource manager with no FGC class). FGC itself gives those no coloured cast light under Veil, so colouring them would be an addition, not parity.

---

## Not found / unverified

| item | status |
|---|---|
| A Veil class for "indirect" point lights (`IndirectLightRenderer` or similar) | Not found in 4.3.2. Only the `IndirectLightData` interface and the `light/indirect_sphere` compute program exist. `POINT` uses `InstancedPointLightRenderer`. |
| Veil compatibility code for Flywheel | Not found, apart from `VeilShaderBlockState.RESERVED_BINDINGS`. |
| A public switch to disable Veil's light pass or composite | Not found. |
| A `removeLight` method | Not found; removal is `LightRenderHandle.free()`. |
| Any tag or owner on a Veil light | Not found. FGC's lights cannot be distinguished from other mods' lights through Veil. |
| Tests for `LightGlow` (game tests or unit tests) | Not found. |
| `ContraptionMixin` as light-related code | It is not. It concerns Helper Bot drops only. |
| Whether a lit `EdgeLightBlockEntity` really gets a Veil light in game | Derived from reading `LightGlow.changed` (no `instanceof EdgeLightBlockEntity` filter) and `LightBlockEntity.kind()` (fallback `BULKHEAD`). Not run. |
| Where Veil's `ShaderProgram` sets the `ScreenSize` uniform used by `point.fsh` | Not traced. `ScreenSize` appears in vanilla `ShaderInstance` (`SCREEN_SIZE`) and `PostPass`; no literal `"ScreenSize"` in Veil's Java. |
| Default cull state of a Veil JSON render type that lists no `minecraft:cull` layer (`light/point`) | Not traced (`DynamicRenderTypeManager` / layer codecs not read). |
| `RenderTypeShardRegistry` internals | Only its callers were read (`VeilClient`, `RenderTypeMixin`). |
| `PerformanceRenderTargetMixin` guard | Decompiles as `if (this.getClass() instanceof MainTarget)`, which cannot be true as written. Likely a Vineflower artefact for a class check; the real condition is unverified, so whether these fast paths apply to the main target is unverified. |
| `DynamicBufferManager.setActiveBuffers` passes the per-name `activeBuffers` parameter (not the combined field) to `ShaderManager.setActiveBuffers` | As decompiled. Could be a local-variable naming artefact. Unverified. |
| Bodies of `VeilForgeSodiumCompat`, `VeilForgeIrisCompat`, the Sodium/Iris mixins, `ShaderInjectionManager`, `ShaderModificationManager`, `DynamicRenderTypeManager`, `VanillaShaderProcessor`, `VeilBloomRenderer`, `LegacyAdvancedFboImpl` | Class names, targets and signatures confirmed; bodies not read. |
| Members of `ForgeVeilRegisterBlockLayersEvent`, `ForgeVeilRegisterFixedBuffersEvent`, `ForgeVeilRegisterGlobalControllersEvent`, `ForgeVeilRegisterInspectorsEvent`, `ForgeVeilShaderCompileEvent`, `ForgeFreeNativeResourcesEvent` | Files exist in `VEIL/forge/event/`; not opened. |
| Where NeoForge dispatches `Stage.AFTER_LEVEL` | Not checked. |
| Flywheel's own hook position relative to `popPush("blockentities")` | FGC's comment says Flywheel draws just before it. Only the vanilla side (`MC/.../LevelRenderer.java` l.1045-1046) was verified. |
| Colorful Lighting's reader for `light/emitters.json` | That mod is not among the decompiled sources. The format is known only from FGC's file, exporter and test. |
| Lights on Sable ships in game | FGC's spec says "Aeronautics ships not yet tried in game" (`design/specs/electric-lights.md` l.239). |
| `LightSpotBlockEntity` client sync | The class overrides no `getUpdateTag` / `getUpdatePacket`; whether `owner` reaches the client was not investigated (not needed for rendering). |

## Compatibility risks

1. **Required injections into `LevelRenderer.renderLevel`.** Veil's mixins use `defaultRequire: 1` and target specific instructions: `popPush("entities")`, `popPush("weather")`, `RenderSystem.getModelViewStack()`, `setupRender(Camera, Frustum, boolean, boolean)`, `OutlineBufferSource.endOutlineBatch()` ordinal 0, `ClientHooks.dispatchRenderStage(Stage, LevelRenderer, PoseStack, Matrix4f, Matrix4f, int, Camera, Frustum)` ordinal 2, `ParticleEngine.render(...)`, `RenderStateShard$OutputStateShard.setupRenderState()`, `RenderTarget.clear(Z)V` ordinals 0/3/4, and TAIL. If WorldRender `@Overwrite`s `renderLevel` or redirects those same calls, Veil fails to apply and the game does not start. Prefer wrapping individual terrain calls (`renderSectionLayer`) over replacing the method.
2. **FGC's Flywheel bind depends on two things in `renderLevel`**: NeoForge's `RenderLevelStageEvent` at `AFTER_ENTITIES`, and the `popPush("blockentities")` call that follows it. If the stage fires but the profiler call is skipped, `veil:dynamic_main` stays bound and the `FramebufferStack` is left unbalanced until `VeilRenderSystem.endFrame()` logs "Did not pop all bound framebuffers".
3. **Double lighting** if WorldRender shades Veil lights and Veil's pass also reaches the same pixels (2.8 c).
4. **No light on terrain** if WorldRender ignores Veil lights and leaves Veil's pass as the only consumer (2.8 a).
5. **Depth format and convention.** The depth blit into `veil:light` needs a matching depth format; FGC forces `DEPTH32F_STENCIL8` for stencil-enabled main targets. Reversed-Z or a replaced depth attachment breaks both the blit and position reconstruction.
6. **Shader recompile and chunk rebuild storms.** Every change of the active dynamic-buffer set deletes Veil's wrapper FBOs, recompiles all vanilla shaders asynchronously, and (for NORMAL) calls `rebuildChunks()`. FGC holds ALBEDO+NORMAL on while any lamp glows precisely to avoid this. If WorldRender also calls `enableBuffers` / `disableBuffers`, use a stable own name and keep the set constant.
7. **`ModelBlockRenderer` shade override.** While NORMAL is active, flat-shaded block quads tessellated through `ModelBlockRenderer.tesselateBlock` have shade 1.0. A WorldRender mesher built on that method sees its input change when the first lamp lights up.
8. **Attachment locations.** FGC's Flywheel patch hard-codes locations 1 (albedo) and 2 (normal). That holds for any active set, because ALBEDO and NORMAL have the lowest ordinals. A WorldRender shader writing to `veil:dynamic_main` must use the same locations and must write a view-space normal.
9. **`LightBlockEntity.clientLooks` and `clientCue` are single static slots.** Assigning them from WorldRender would disconnect FGC's `LightGlow` or its sounds. Read from Veil instead.
10. **Sable.** Ship lamps appear in Veil's list at their projected world position, updated every frame. Their blockstates live in far-away plot chunks. Anything WorldRender derives from blockstates (block light, `emitters.json` colour) is at the plot position, not where the ship is drawn. Veil's voxel grid does not contain ship blocks.
11. **Iris.** With Iris installed, Veil never enables dynamic buffers and FGC does not install `LightGlow` at all. There are then no Veil lights from FGC to read; only blockstate + `emitters.json` remain. The same holds when `colorful_lighting` is installed.
12. **Perspective re-entry.** `VeilLevelPerspectiveRenderer.render` calls `LevelRenderer.renderLevel` recursively with a wrapped main target and a different window size. WorldRender should check `VeilLevelPerspectiveRenderer.isRenderingPerspective()` before assuming the main camera.
13. **Main target wrapper.** While Veil has a wrapper set (first-person pass, perspectives), `RenderTarget.bindWrite`, `bindRead`, `getColorTextureId`, `getDepthTextureId`, `frameBufferId`, `width` and `height` of the main target all refer to Veil's FBO. Code that caches the main target's GL ids across the hand pass will read stale values.
14. **GL unpack state.** `VoxelShadowGrid` uploads without setting row length / skip values (FGC patches this at `drawLights` HEAD). If WorldRender calls `VoxelShadowGrid.setup()` itself, it must reset unpack state first. If WorldRender cancels `drawLights` at HEAD with a higher-priority mixin, FGC's reset may not run; that only matters if the grid upload still happens.
15. **Float precision.** `PointLightData.store` uploads the absolute world position as 32-bit floats, and Veil subtracts the camera position in the shader. WorldRender should read the `Vector3d` and subtract the camera in doubles.
16. **Veil 5.0.0.** `LightData.markDirty()` and `VeilRenderer.getShaderModificationManager()` are marked `@ScheduledForRemoval(inVersion = "5.0.0")`; `InstancedPointLightRenderer`, `DynamicBufferManager`, `VoxelShadowGrid` and `VeilFirstPersonRenderer` are `@Internal`. Anything beyond the public light getters should be version-gated to 4.3.x.
