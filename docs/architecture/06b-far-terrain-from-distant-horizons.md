# Far terrain drawn by the engine, with Distant Horizons as the data source

> **Superseded on 2026-11-29** by [14](14-own-far-terrain.md), the same day it was written: Distant Horizons was taken
> out and far terrain's data is the engine's own. Kept as the record of the approach that was tried. (It was numbered 13
> until 2026-12-02, beside the upscaling document; it is numbered after 06, the design it replaced.)

Design for the decision of 2026-11-29 ([10](10-phase-plan.md), "Far terrain is drawn by the engine"). It supersedes [06](06-distant-horizons.md) for far terrain: the engine no longer drives Distant Horizons' draw loop, it reads Distant Horizons' terrain data and draws the ground itself. Nothing here has been run. Distant Horizons is not in the development environment.

Sources read, and how they are cited:

| Prefix | Root |
|---|---|
| `DH/` | `…/scratchpad/analysis/distanthorizons/com/seibel/distanthorizons/` (decompiled Distant Horizons 3.3.3, API 7.2.0; the `_neoforge` files are the NeoForge variants) |
| `DHROOT/` | `…/scratchpad/analysis/distanthorizons/` |
| `MC/` | `…/scratchpad/analysis/minecraft-neoforge/` |
| `WR/` | `src/main/` in this repository |

Every claim is marked **V** (verified: the cited lines were read), **I** (inferred from what was read) or **U** (unknown).

---

## 1. Verified facts

### 1.1 What the terrain queries return

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 1 | The repository is `DhApi.Delayed.terrainRepo`, an `IDhApiTerrainDataRepo` with `getSingleDataPointAtBlockPos`, `getColumnDataAtBlockPos`, `getAllTerrainDataAtChunkPos`, `getAllTerrainDataAtRegionPos`, `getAllTerrainDataAtDetailLevelAndPos`, `raycast`, `overwriteChunkDataAsync`, `createSoftCache` | V | `DH/api/DhApi.java:63`; `DH/api/interfaces/data/IDhApiTerrainDataRepo.java:9-27` |
| 2 | **Every query reads block-resolution data only.** The three area methods differ only in the size of the square. Each loops over every block column of the square and fetches that column at detail level 0 | V | `DH/core/api/external/methods/data/DhApiTerrainDataRepo.java:65-83` (chunk = detail 4, region = detail 9, or the caller's byte), `:94-123` (the loop; column position encoded with `(byte)0` at `:109`), `:166-168` (section level = column detail + 6, so always 6) |
| 3 | Array shape: `DhApiTerrainDataPoint[width][width][]`, indexed `[x][z][i]`, where `width = 2^detailLevel` blocks, `x` and `z` count up from the square's minimum corner, and the minimum corner is `pos * 2^detailLevel` blocks. Chunk: 16×16. Detail 6: 64×64. Region: 512×512 | V | `DhApiTerrainDataRepo.java:98-104`, `:107-115` |
| 4 | "Detail level" `n` means `2^n` blocks. In the area methods it sets the size of the square asked for, **not** the resolution of the answer. There is no public call that returns Distant Horizons' coarser levels | V | Fact 2. `EDhApiDetailLevel` has BLOCK 0, CHUNK 4, REGION 9 (`DH/api/enums/EDhApiDetailLevel.java:4-6`). Its `widthInBlocks` is a `byte`, so REGION's 512 is stored as 0 (`:8-9`, `:13`): do not use that field |
| 5 | Any detail byte is accepted (no range check). Large values mean huge arrays: detail 9 is 262,144 column arrays | V | `DhApiTerrainDataRepo.java:79-83`, `:103-104` |
| 6 | Internally data is stored in "sections" of 64×64 columns. Section detail 6 is 1 block per column; levels up to 14 exist and hold coarser copies. The API only ever loads level 6 | V | `DH/core/dataObjects/fullData/sources/FullDataSourceV2.java:44`; `DH/core/file/fullDatafile/V2/FullDataSourceProviderV2.java:42-43`; fact 2 |
| 7 | A column is a list of vertical spans, **top first** (first span has the highest bottom). One `DhApiTerrainDataPoint` per span | V | Order check `FullDataSourceV2.java:807-825`; one point per list entry `DhApiTerrainDataRepo.java:193-216` |
| 8 | A span has `bottomYBlockPos` and `topYBlockPos` in world Y (level minimum added; top = bottom + height, so exclusive), `blockLightLevel` and `skyLightLevel` 0 to 15, a block state wrapper and a biome wrapper. `detailLevel` is always 0 from these calls | V | `DH/api/objects/data/DhApiTerrainDataPoint.java:7-13`; `DH/core/util/DhApiTerrainDataPointUtil.java:9-17`; bit widths `DH/core/util/FullDataPointUtil.java:10-19`, getters `:100-118` |
| 9 | Spans can be air. Distant Horizons' own ray cast skips them with `blockStateWrapper != null && !isAir()` | V | `DhApiTerrainDataRepo.java:269` |
| 10 | So overhangs, floating islands, water over a sea bed, and leaves over ground are all present in the data as separate spans | I | Facts 7 to 9 |
| 11 | **Ground with no data returns success with zero-length columns.** A missing database row becomes an empty section (`createEmpty`), whose columns are empty lists. "Not generated yet" cannot be told from "nothing there" by the result alone | V | `FullDataSourceProviderV2.java:117-119`; `FullDataSourceV2.java:124-127`, `:148-152` (every column list is created); `DhApiTerrainDataRepo.java:192-216` |
| 12 | Failure results: no world loaded; level not loaded; a null cache ("Missing … cache"); a cache that is not Distant Horizons' own class; the provider shut down or its executor gone ("Unable to find/generate any data"); interruption. An area call that fails part-way returns `success == false` with a partly filled array | V | `DhApiTerrainDataRepo.java:128-164`, `:177-183`, `:220-225`, `:111-113`; `FullDataSourceProviderV2.java:86-100` |
| 13 | **The cache argument is required.** Passing null fails the call | V | `DhApiTerrainDataRepo.java:144-148` |
| 14 | Quirk: `getSingleDataPointAtBlockPos` for a Y that is in no span of a non-empty column returns success with a null payload | V | `DhApiTerrainDataRepo.java:85-92`, `:198-216` |

### 1.2 Threading and cost

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 15 | A query that misses the cache **blocks the calling thread**: it submits the load to Distant Horizons' file ("IO") executor and waits with `.get()` | V | `DhApiTerrainDataRepo.java:178`; `FullDataSourceProviderV2.java:86-101`; `DH/core/util/threading/ThreadPoolUtil.java:87` |
| 16 | The load is a SQLite read by key plus decompression into a new `FullDataSourceV2` (4,096 pooled long lists) | V | `FullDataSourceProviderV2.java:104-125`; `FullDataSourceV2.java:139-171` |
| 17 | **A query never triggers world generation.** The base provider only reads the database. The multiplayer provider additionally asks the server to re-sync a section it has a timestamp for, the first time in 20 minutes it is touched, then returns the local copy as usual | V | `FullDataSourceProviderV2.java:104-220`; `DH/core/file/fullDatafile/RemoteFullDataSourceProvider.java:28`, `:54-76`. `GeneratedFullDataSourceProvider` does not override `get` or `getAsync` (searched) |
| 18 | The calls may be made off the render thread. Nothing in the path touches GL or the client thread, and Distant Horizons itself calls it from a plain `new Thread` | V for the path read; I for full safety | `DhApiTerrainDataRepo.java:125-231`; `:347-445` (`asyncDebugMethod`) |
| 19 | They must **not** be made on the render thread (fact 15), and should not be made from a Distant Horizons IO thread (it would wait on its own pool) | I | Fact 15. `DhApi.isDhThread()` tests for this: `DH/api/DhApi.java:57-59` |
| 20 | `createSoftCache()` returns a map from section position to a `SoftReference` of the loaded section, guarded by a lock. `clear()` and `close()` close every section still referenced | V | `DH/core/api/external/methods/data/DhApiTerrainDataCache.java:16`, `:19-37`, `:40-70`; `DhApiTerrainDataRepo.java:342-345` |
| 21 | **A cached section is never refreshed.** An empty section is cached like any other, so a long-lived cache keeps answering "empty" after the ground has been generated | V | `DhApiTerrainDataRepo.java:173-187` (no staleness check) |
| 22 | So: one cache per tile request, on the worker, closed when the tile is built. Do not hold one across requests | I | Facts 20, 21 |
| 23 | Cost per 64×64 block square (one section): one SQLite read and decompress, then 4,096 small arrays and one `DhApiTerrainDataPoint` object per span (tens of thousands of short-lived objects). Milliseconds per call: **unknown** | I / U | Facts 2, 16; `DhApiTerrainDataPointUtil.java:9-17` |
| 24 | Per column, each call also re-reads the world, level and cache (`getTerrainDataColumnArray` is entered once per column). Cheap next to the load | V | `DhApiTerrainDataRepo.java:107-110`, `:128-175` |

### 1.3 The level wrapper, and when the API is ready

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 25 | `DhApi.Delayed.*` (configs, terrainRepo, worldProxy, renderProxy, wrapperFactory) are assigned in `Initializer.preConfigInit()`, called from `startup()` during Distant Horizons' client initialisation | V | `DH/core/Initializer.java:39`, `:98-107`; `DH/common/AbstractModInitializer_neoforge.java:67-85`, `:113-117` |
| 26 | `DhApiAfterDhInitEvent` fires after that, from the client-started callback. It is a one-time event: binding a handler after it has fired calls the handler at once | V | `AbstractModInitializer_neoforge.java:83`, `:167-176`; `DH/coreapi/DependencyInjection/ApiEventInjector.java:25-33`, `:74-76` |
| 27 | The level wrapper for the client's current level: `DhApi.Delayed.worldProxy.getSinglePlayerLevel()`. Despite the name it returns the wrapper of `Minecraft.level` on any client, single or multiplayer, and throws `IllegalStateException` when no Distant Horizons world is loaded. Check `worldLoaded()` first | V | `DH/core/world/DhApiWorldProxy.java:28-30`, `:67-73`; `DH/common/wrappers/minecraft/MinecraftClientWrapper_neoforge.java:142-158` |
| 28 | `IDhApiLevelWrapper.getWrappedMcObject()` on that wrapper is the `ClientLevel`. Compare it with `Minecraft.level` to be sure the wrapper is the current one. The wrapper also gives `getMinHeight()`, `getMaxHeight()`, `hasCeiling()`, `hasSkyLight()` | V | `DH/common/wrappers/world/ClientLevelWrapper_neoforge.java:327-329`; `DH/api/interfaces/world/IDhApiLevelWrapper.java:22-35` |
| 29 | In single player the repository finds the level by that client wrapper only after Distant Horizons has loaded its client-side level for it, which it does lazily while rendering. Until then queries fail with "Unable to get terrain data before the world has loaded" | V | `DH/core/world/DhClientServerWorld.java:74-109`; `DH/core/world/AbstractDhServerWorld.java:69-71`; `DhApiTerrainDataRepo.java:161-164`; lazy load per [A3](../analysis/03-distant-horizons-and-iris.md) §1.7 |
| 30 | That lazy load still happens with Distant Horizons' drawing switched off: `RENDER_PARAMS.update` runs before the renderer-mode check | V for the order; I for the effect | `DH/core/api/internal/ClientApi.java:266`, `:288-290` |

### 1.4 From wrappers to a block state and a biome

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 31 | Both wrappers extend `IDhApiUnsafeWrapper`, whose one method is `Object getWrappedMcObject()` | V | `DH/api/interfaces/IDhApiUnsafeWrapper.java:4`; `DH/api/interfaces/block/IDhApiBlockStateWrapper.java:5`; `DH/api/interfaces/block/IDhApiBiomeWrapper.java:5` |
| 32 | On NeoForge the block wrapper returns a `net.minecraft.world.level.block.state.BlockState`, **null for air** (the shared `AIR` wrapper is built with a null state) | V | `DH/common/wrappers/block/BlockStateWrapper_neoforge.java:50`, `:64`, `:562-564` |
| 33 | The biome wrapper returns a `Holder<Biome>` | V | `DH/common/wrappers/block/BiomeWrapper_neoforge.java:31`, `:72-74` |
| 34 | Without touching Minecraft types the block wrapper also gives `isAir()`, `isSolid()`, `isLiquid()`, `getOpacity()`, `getSerialString()` and `getMaterialId()` | V | `IDhApiBlockStateWrapper.java:6-16` |
| 35 | `getMaterialId()` is the index of `EDhApiBlockMaterial`: UNKNOWN 0, LEAVES 1, STONE 2, WOOD 3, METAL 4, DIRT 5, LAVA 6, DEEPSLATE 7, SNOW 8, SAND 9, TERRACOTTA 10, NETHER_STONE 11, WATER 12, GRASS 13, AIR 14, ILLUMINATED 15. Water, leaves, snow and lava are therefore known without a `BlockState`. The classes are worked out from tags, sound types and names | V | `DH/api/enums/rendering/EDhApiBlockMaterial.java:4-19`; `BlockStateWrapper_neoforge.java:152`, `:234-300` |
| 36 | Wrapper objects are shared per block state and per biome, so they can key a cache by identity | V | `BlockStateWrapper_neoforge.java:46`; `BiomeWrapper_neoforge.java:23` |
| 37 | Distant Horizons' own colour for a block (`IDhApiLevelWrapper.getBlockColorPreApi`) needs an `IDhApiFullDataSource`, which the terrain queries do not hand out. **Not usable from here**; the engine computes its own colour | V | `IDhApiLevelWrapper.java:41`; `ClientLevelWrapper_neoforge.java:350-372` |
| 38 | Minecraft gives what a colour needs without a loaded chunk: `Biome.getGrassColor(x, z)`, `getFoliageColor()`, `getWaterColor()`; `BlockState.getMapColor`; the block model's particle sprite | V | `MC/net/minecraft/world/level/biome/Biome.java:204`, `:215`, `:233`; `MC/net/minecraft/world/level/block/state/BlockBehaviour.java:564`; `MC/net/minecraft/client/renderer/block/BlockModelShaper.java:26-27` |

### 1.5 Being told that data changed

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 39 | Handlers are registered with `DhApiEventRegister.on(EventClass.class, handler)` (or `DhApi.events.bind`). Events are abstract classes to extend | V | `DH/api/methods/events/DhApiEventRegister.java:8-15`; `DH/api/DhApi.java:21` |
| 40 | `DhApiChunkModifiedEvent` carries the level wrapper and a chunk X and Z | V | `DH/api/methods/events/abstractEvents/DhApiChunkModifiedEvent.java:8-25` |
| 41 | It fires only on the path that turns a real, loaded chunk into Distant Horizons data: after the delayed save (1 second) of that chunk's section completes, once per changed chunk, and only when the unchanged-chunk check is on (the default path) | V | `DH/core/level/AbstractDhLevel.java:41`, `:84-102`, `:127-173` |
| 42 | **It does not fire when the distant generator, or a server, delivers new far terrain.** That path updates the data and calls only an internal listener list | V | `DH/core/file/fullDatafile/GeneratedFullDataSourceProvider.java:68-113`. All `fireAllEvents` call sites were listed; `DhApiChunkModifiedEvent` has one, the one in fact 41 |
| 43 | There is no public event for generation progress or "section now available" | V (by search) | The full list of events is the `abstractEvents` directory; none carries a section or progress. Searched `DH/api/**` |
| 44 | It fires on whichever thread completes the save future: a Distant Horizons worker, not the render thread | I | `AbstractDhLevel.java:127-130` (`thenRun` on the update future) |
| 45 | `DhApiLevelLoadEvent` and `DhApiLevelUnloadEvent` carry a level wrapper. In single player the load event carries the **server** level wrapper; on a multiplayer client, the client one. `DhApiWorldLoadEvent` and `DhApiWorldUnloadEvent` carry nothing | V | `DH/api/methods/events/abstractEvents/DhApiLevelLoadEvent.java:8-21`; `DhApiLevelUnloadEvent.java:8-21`; `DhApiWorldLoadEvent.java:7-17`; `DH/core/world/DhClientServerWorld.java:40-50`; `DH/core/world/DhClientWorld.java:84` |
| 46 | The event list is a plain `ArrayList` in a `HashMap`. Bind once, early, from one thread | V | `ApiEventInjector.java:19`, `:52-67`, `:79` |
| 47 | An exception thrown by a handler is caught and logged; it does not disable anything | V | `ApiEventInjector.java:107-117` |

### 1.6 Switching off Distant Horizons' drawing while it keeps working

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 48 | `DhApi.Delayed.configs.graphics().renderingEnabled()` is a boolean view of the renderer-mode setting; `renderingMode()` is the same setting as `DEFAULT`, `DEBUG_TRIANGLE`, `DISABLED` | V | `DH/api/interfaces/config/client/IDhApiGraphicsConfig.java:26`, `:28`; `DH/core/api/external/methods/config/client/DhApiGraphicsConfig.java:58-65`; `DH/core/config/api/converters/RenderModeEnabledConverter.java:7-13`; `DH/api/enums/rendering/EDhApiRendererMode.java:4-6` |
| 49 | With the mode `DISABLED` the LOD pass returns before drawing anything, and both vanilla-fade passes are skipped | V | `ClientApi.java:288-290`, `:373`, `:388` |
| 50 | Render-thread tasks (buffer uploads) are still drained, because that happens earlier in the same hook | V | `ClientApi.java:195-204` |
| 51 | **Loading and generation carry on.** The quad tree that asks for missing data is ticked from the client tick and reads no renderer-mode setting | V | `DH/core/level/ClientLevelModule.java:41-63`; `DH/core/render/QuadTree/LodQuadTree.java:416-452`; the only readers of the renderer mode are `ClientApi`, the quick-toggle handler and the API config classes (searched) |
| 52 | Distant Horizons therefore keeps building and uploading its own LOD meshes that nobody draws. Their memory and worker time are spent for nothing | V for the upload call; U for the amount | `LodQuadTree.java:408-413` |
| 53 | API config values are a layer over the player's value: `setValue(value, "name")` sets an API value that `get()` prefers, `clearValue()` removes it, `getTrueValue()` reads the player's own | V | `DH/api/interfaces/config/IDhApiConfigValue.java:6-17`; `DH/core/config/api/DhApiConfigValue.java:76-93`; `DH/core/config/types/ConfigEntry.java:85-98`, `:152-158`, `:161` |
| 54 | The renderer mode can be overridden by the API (the builder's default allows it and this entry does not opt out) | V | `ConfigEntry.java:253`; `DH/core/config/Config.java:164-174` |
| 55 | **For this one setting the override is not temporary.** Two change listeners tie the renderer mode to the "quick enable rendering" toggle. Setting the API value to `DISABLED` makes the first listener call `quickEnableRendering.set(false)`, which makes the second call `rendererMode.set(DISABLED)`: that writes the player's own value and saves the config file. After `clearValue()` the player's value is still `DISABLED`, and it survives a restart | V by reading; must be confirmed by running | `DH/core/config/eventHandlers/QuickRenderToggleConfigEventHandler.java:9-17`; `DH/core/config/listeners/ConfigChangeListener.java:20-26`; `ConfigEntry.java:85-98` (API set fires listeners), `:125-136` (`set` saves); `Config.java:73`, `:93-95` |
| 56 | The same chain repairs it: `setValue(DEFAULT, …)` makes the listeners write `DEFAULT` to the player's value; then `clearValue()` | I | Fact 55, run in the other direction |
| 57 | Alternative without the config: cancel `DhApiBeforeRenderEvent`. That skips the LOD draw only. The fade passes still run on a stale picture and Distant Horizons still removes vanilla fog, so it is **not** sufficient on its own | V | `ClientApi.java:293-297`; `DH/api/methods/events/abstractEvents/DhApiBeforeRenderEvent.java:7`; `:373-398`; fact 59 |
| 58 | Vanilla clouds: Distant Horizons turns the player's cloud option off, and Fabulous off, inside `LodRenderer.render` on its first drawn frame. With the mode `DISABLED` that method is never reached, so it does not happen in that session. If it happened in an earlier session the option is already off | V | `DH/core/render/renderer/LodRenderer.java:93-99`; `ClientApi.java:288-297` |
| 59 | Vanilla fog: Distant Horizons cancels vanilla terrain fog only while "quick enable rendering" is true. With the mode `DISABLED` the toggle is false (fact 55), so vanilla fog is left alone | V | `DH/common/commonMixins/MixinVanillaFogCommon_neoforge.java:16-19`; fact 55 |
| 60 | Distant Horizons' own clouds are drawn inside the LOD pass, so they stop with it | V per [11](11-sky-and-atmosphere.md) §1.2 | `LodRenderer.java:128-141` as cited there; not re-read |
| 61 | Distant Horizons draws from an injection at the head of `LevelRenderer.renderSectionLayer`. The engine's injection at the same point does not cancel, so Distant Horizons' hook (and its task draining, fact 50) keeps running | V | `DH/neoforge/mixins/client/MixinLevelRenderer.java:28-53`; `WR/java/com/comedymonkey/aetheris/mixin/LevelRendererMixin.java` (`aetheris$terrainLayer`) |

### 1.7 Mod id and version

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 62 | Mod id `distanthorizons`. Detect with the existing `McHost` check (`ModList.get().isLoaded`) | V | `DHROOT/META-INF/neoforge.mods.toml` (`modId = "distanthorizons"`); `DH/coreapi/ModInfo.java:4`; `WR/java/com/comedymonkey/aetheris/integration/McHost.java:21` |
| 63 | The sources read are mod 3.3.3, API 7.2.0, read at run time with `DhApi.getApiMajorVersion()`, `getApiMinorVersion()`, `getApiPatchVersion()`, `getModVersion()` | V | `DH/api/DhApi.java:33-47`; `ModInfo.java:11-15` |
| 64 | The **minimum** API version that has these calls: unknown. Only one version is on disk. Guard on major 7 and minor at least 2, and treat anything else as "no source" | U | Looked for `@since`-style markers in `DH/api/**`: the decompiled sources have no Javadoc |

### 1.8 Two things found on the way that the design depends on

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 65 | Distant Horizons' built-in generator can produce far terrain at coarse detail only (data detail up to 12) when the generator plan includes surface generation, and the default plan is `SURFACE_THEN_CHUNKS`. A multiplayer server can likewise send coarse sections | V | `DH/core/generation/DhWorldGenerator.java:52-59`; `DH/api/enums/worldGeneration/EDhApiGeneratorPlan.java:4-7`; `Config.java:1167-1169`; `DH/core/generation/queues/RemoteWorldRetrievalQueue.java:39-46`; `GeneratedFullDataSourceProvider.java:206-208` |
| 66 | Whether such coarse data is also written down into the block-detail sections, the only ones the API reads, is **unknown**. If it is not, the API returns empty columns for ground that Distant Horizons itself can show | U | A child-propagation path exists (`DH/core/file/fullDatafile/V2/FullDataUpdatePropagatorV2.java`, near `:321`) but was not read through |
| 67 | The game's projection has its near plane at 0.05 and its far plane at four times the render distance in blocks (12 chunks: 768 blocks; 32 chunks: 2,048) | V | `MC/net/minecraft/client/renderer/GameRenderer.java:93`, `:981-991`, `:1242` |

---

## 2. Design

### 2.1 Shape

```
far/ (engine-neutral)                 compat/dh/ (only loaded with DH)        integration/
  FarTerrainSource  <--------------  DhFarTerrainSource  ------------------>  BlockAppearance
  FarTile, FarTileKey                DhRenderSwitch                           (state -> colour, class)
  FarTileMesher                      DhEvents
  FarTerrainStreamer  (rings, requests, uploads)
  FarTileTable        (GPU list of tiles, as SectionTable is for sections)
terrain/TerrainRenderer: one new pass (far G-buffer), changes to resolve, haze, clouds, shafts
```

`LayeringTest` allows game and mod imports only in the root package, `integration`, `mixin` and `compat` (`WR/../test/java/com/comedymonkey/aetheris/LayeringTest.java:25-26`). All `com.seibel.*` imports go in `compat.dh`. The test's list of game packages does not include `com.seibel.` today; adding it would make the test police this.

`compat.dh` classes are never named in a field, signature or method body outside `compat.dh`. A facade in `compat` with no Distant Horizons types loads `compat.dh.DhFarTerrainSource` by name after the mod-loaded check ([A3](../analysis/03-distant-horizons-and-iris.md) part 3 (e)).

### 2.2 `FarTerrainSource`

In engine terms only: no Minecraft types, no Distant Horizons types.

```java
package com.comedymonkey.aetheris.far;

/** Somewhere far ground can be read from. Every method may be called from any thread. */
public interface FarTerrainSource extends AutoCloseable {
    /** Lowest and one past the highest Y of the world, in blocks. */
    int minY();
    int maxY();

    /**
     * Asks for one tile. Never blocks. The future completes on a thread of the source's choosing,
     * with a tile whose status says how much of it the source had.
     */
    CompletableFuture<FarTile> request(FarTileKey key);

    /** Told, on any thread, when ground already given out may have changed or the whole source has been replaced. */
    void setListener(Listener listener);

    interface Listener {
        void changed(int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ);
        void reset();
    }
}

/** Tile (x, z) at a level of detail covers blocks [x * 64 << lod, (x + 1) * 64 << lod) each way. */
public record FarTileKey(int lod, int x, int z) {}
```

`FarTile`: a 64×64 grid of cells, each cell `1 << lod` blocks wide.

| Field | Per | Meaning |
|---|---|---|
| `status` | tile | `COMPLETE`, `PARTIAL` (some cells had no data), `EMPTY` (none had), `UNAVAILABLE` (the source could not answer: ask again later) |
| `known` | cell, 1 bit | whether the source had data for the cell |
| `spanCount` | cell | 0 to 4 spans, top first |
| `top`, `bottom` | span, 16-bit | world Y in blocks, bottom inclusive, top exclusive |
| `colour` | span, RGB8 | the surface's colour with tint applied, no shading |
| `light` | span, 8-bit | sky light in the high four bits, block light in the low four |
| `kind` | span, 8-bit | a material class (the sixteen of fact 35, kept as the engine's own enum) plus flags: `WATER`, `LEAVES`, `SNOW`, `EMISSIVE` |

Spans are stored in flat arrays (`spanStart[cell]`), not objects. A tile is about 4,096 × (1 to 4) × 9 bytes: 40 to 150 KB before meshing, and is dropped once meshed.

The span limit of four is a rule of the tile format, not of the source: the source merges, see 2.4.

### 2.3 `DhFarTerrainSource` (in `compat.dh`)

**Lifecycle**

| When | What |
|---|---|
| Mod construction, if `distanthorizons` is loaded | Bind a `DhApiAfterDhInitEvent` handler (fact 26). Inside it: check the API version (fact 64), bind `DhApiChunkModifiedEvent`, `DhApiLevelLoadEvent`, `DhApiLevelUnloadEvent`, `DhApiWorldUnloadEvent` (fact 46: once, here) |
| Each time the engine wants a source for the current level | `worldProxy.worldLoaded()`, then `getSinglePlayerLevel()`; accept it only if `getWrappedMcObject() == Minecraft.level` (facts 27, 28). Otherwise there is no source yet; try again in a second |
| Level or world unload event, or `Minecraft.level` changed | `listener.reset()`; outstanding futures complete `UNAVAILABLE` |
| `DhApiChunkModifiedEvent` for the current level | `listener.changed(chunkX * 16, chunkZ * 16, +15, +15)`. Called on a Distant Horizons thread (fact 44): the listener only records the rectangle |

**Requests**

- Two worker threads named `Aetheris Far 1` and `2` (not `DH-…`, fact 19). At most two requests in flight, so Distant Horizons' IO pool is never flooded by the engine.
- One `createSoftCache()` per request, in try-with-resources (facts 13, 21, 22).
- Level of detail 0: one call, `getAllTerrainDataAtDetailLevelAndPos(level, (byte) 6, tileX, tileZ, cache)`. The tile is exactly one Distant Horizons section (facts 3, 6), so this is one database read.
- Level of detail `n` > 0: the tile covers `4^n` sections. For each cell, read a 2×2 pattern of block columns inside it with `getColumnDataAtBlockPos` (for `n` = 1 that is every column). That is 16,384 column calls and `4^n` section loads per tile, whatever `n` is. The cell takes the spans of its highest sample, and is water if at least half its samples are water at the top.
- A failed result (fact 12) gives `UNAVAILABLE`. Zero-length columns give cells with `known` clear (fact 11).

**From spans to a cell**

1. Drop air spans (fact 9, 32).
2. Merge spans that touch or are separated by a gap smaller than the cell width, keeping the upper span's colour and kind. This is what keeps floating islands and overhangs (a gap of many blocks survives) while removing caves' worth of thin layers.
3. A water span at the top stays a span of its own with the `WATER` flag, over the sea bed span.
4. A leaves span keeps the `LEAVES` flag. Its gap to the ground is kept only when at least two cells wide, so distant forests become solid canopy, which is how they read from far away.
5. Keep the top four. More are folded into the fourth.

**Colour and kind**

`integration.BlockAppearance` (new, uses Minecraft types, no Distant Horizons types): given a `BlockState`, returns a base colour (the average of the block's top-face or particle sprite, fact 38), a tint kind (none, grass, foliage, water) and whether it gives off light. Sprites must be read on the client thread, so the worker gathers the distinct wrappers of a tile (fact 36: a few dozen), asks for the ones not yet known in one batch that completes on the client thread, and continues when it does. Results are kept for the session in a concurrent map keyed by `BlockState`.

Tint is applied on the worker from the biome holder: `getGrassColor(x, z)`, `getFoliageColor()`, `getWaterColor()` (fact 38). The material class comes from `getMaterialId()` (fact 35) mapped to the engine's enum inside `compat.dh`.

Block states that tint in ways of their own (mods using `BlockColors` with world lookups) get their untinted sprite colour. Accepted for far terrain.

### 2.4 The switch for Distant Horizons' drawing (`DhRenderSwitch`, in `compat.dh`)

Because of fact 55 this is the one place the engine edits another mod's saved setting, so it is written to be undone even after a crash.

| Event | Action |
|---|---|
| Engine becomes active with far terrain on, and a source exists | Read `renderingMode().getTrueValue()`. Store it in Aetheris's own config as `dhRendererModeBefore`. Then `renderingMode().setValue(DISABLED, "Aetheris")` |
| Engine becomes inactive, far terrain turned off, or the source goes away | If the stored value was `DEFAULT`: `setValue(DEFAULT, "Aetheris")` (fact 56), then `clearValue()`. Otherwise just `clearValue()`. Clear the stored value |
| Game start with a stored value still present (a crash, or a kill) | Do the "becomes inactive" action once Distant Horizons has initialised, before anything else |
| Every activation | After the set, check `getValue() == DISABLED`; if not (`getCanBeOverrodeByApi()` false in some version), do not draw far terrain and say why in the log and on the settings screen |

Not cancelled, not overridden, not touched: Distant Horizons' fog, clouds and fade settings. They are all inert while its renderer mode is `DISABLED` (facts 49, 58, 59, 60). `lodChunkRenderDistance` is left to the player: it is also what decides how far Distant Horizons loads and generates (fact 51), so it is the limit of what the engine can show.

Fact 52 stands as a cost: Distant Horizons goes on meshing for nobody. There is no public switch for "data only". See open question 3.

### 2.5 Rings

Tiles are always 64×64 cells. Level of detail `n` has cells of `2^n` blocks and tiles of `64 × 2^n` blocks, aligned to the world grid so a tile at level `n` is exactly four at `n − 1`.

| Level | Cell | Tile | Kept out to (default) | About how many tiles |
|---|---|---|---|---|
| 0 | 1 block | 64 | 384 blocks | 144, less those wholly under near chunks |
| 1 | 2 | 128 | 768 | 108 |
| 2 | 4 | 256 | 1,536 | 108 |
| 3 | 8 | 512 | 3,072 | 108 |
| 4 | 16 | 1,024 | 6,144 | 108 |

At 1080p and a 70 degree view, one block at 384 blocks is a little over two pixels wide; each ring ends where its cell reaches about that size. The ring radii scale with a "far detail" setting and stop at a "far distance" setting, which is capped by Distant Horizons' own render distance (read with `graphics().chunkRenderDistance().getValue()`, `IDhApiGraphicsConfig.java:24`).

`FarTerrainStreamer`, on the render thread each frame:

1. From the camera's block position, work out the wanted set: for each level, the square of tiles whose nearest point is inside that level's outer radius and whose farthest point is outside the previous level's, snapped so a ring's inner edge always falls on the next finer ring's tile grid. The set only changes when the camera crosses a 64-block line.
2. Request wanted tiles that have no mesh, nearest first, finer first, within the in-flight limit.
3. Keep drawing a coarser parent until all four of its children that are wanted have meshes, and a tile that is no longer wanted until its replacement is ready. Then free it. So moving never opens a hole.
4. Rectangles reported through `Listener.changed` mark the tiles they touch dirty; dirty tiles are re-requested at low priority, at most once every two seconds each.
5. Tiles that came back `PARTIAL`, `EMPTY` or `UNAVAILABLE` are asked for again, because nothing announces generation (facts 42, 43): after 2 s, then 4, 8, up to 60 s, nearest first. An `EMPTY` tile costs one database read to re-check.
6. `Listener.reset` drops everything.

### 2.6 Meshing: columns from spans, tops first

**Recommended: stepped columns built from the spans, not a smooth height field.** Each span of each cell is a box: a top face at `top`, a bottom face at `bottom` only when there is a gap beneath it, and side faces only where the neighbouring cell's spans leave them exposed. Reasons:

- The data is spans (fact 7), so overhangs and floating islands cost nothing extra to keep, and a height field would throw them away.
- Near terrain is blocks. A smooth height field next to it reads as a different world at the seam; stepped columns are the same shapes, larger.
- Side faces inside a tile close every gap between cells exactly. Only tile borders need skirts.

Tile borders: the mesher does not read neighbouring tiles (that would be four more section loads per tile). Every border cell gets a side face on the outward side from its top down to its bottom or 32 cells' worth of blocks, whichever is less. This is the skirt; it also hides the crack where two levels of detail meet.

Faces with the same height, colour, light and kind are merged along X (greedy in one direction only: cheap, and it removes most of the faces of water and plains).

**Storage: one 16-byte record per face**, expanded to four corners in the vertex shader from `gl_VertexID`, not the 28-byte `TerrainVertex` four times over. A far face is always an axis-aligned rectangle of one flat colour, so the texture coordinates, tangent, material row and opposite-corner fields of `TerrainVertex` (`WR/java/com/comedymonkey/aetheris/mesh/TerrainVertex.java`, header) would all be dead weight, and its position range of −2 to 18 blocks per section does not fit a tile.

```
far face (16 bytes; proposed lib/far_face.glsl)
 0  u32  x:7 z:7 (cells in the tile)  y:12 (blocks above the world's floor)  face:3  spare:3
 4  u32  sizeU:7 (cells)  sizeV:12 (cells for tops, blocks for sides)  sky:4  block:4  class:4  water:1
 8  u8   r, g, b, occlusion
12  u32  reserved (snow cover, tree cover, a second colour)
```

Faces live in a `GeometryArena` of their own (`MemoryCategory.MESH`), uploaded through the existing `UploadRing`. `FarTileTable` is the GPU-side list, shaped like `SectionTable` (`WR/java/com/comedymonkey/aetheris/terrain/SectionTable.java:19-27`): tile origin in blocks, cell size, lowest and highest Y (for culling), buffer, first face, face count.

Build step 1 emits top faces and skirts only, from the first span of each cell. The format and the mesher's inputs already carry everything for the rest.

### 2.7 Drawing and lighting

One new pass, **far G-buffer**, drawn at the head of `renderSectionLayer(solid)` after the G-buffer clear and before the near terrain's first culling pass (`TerrainRenderer.drawOpaque`).

| Stage | Far terrain | Notes |
|---|---|---|
| Culling | The existing compute culling pattern over `FarTileTable`: frustum test on the tile's box, then the depth pyramid. A tile beyond the game's far plane is tested with its depth clamped to just under 1, so it is hidden by any near terrain in front of it and by nothing else | The pyramid is built from the game's depth (`TerrainRenderer.java:963-968`); last frame's is used, as near terrain's first pass does |
| G-buffer | Writes the same five layers as near terrain: albedo (the face colour, with a small fixed noise so flat colours do not band), normal (the face's axis), material (a row per class: roughness, and water's smoothness), light (sky and block, scaled to the 0 to 240 range near terrain uses), depth layer (2.8) | Layers: `TerrainRenderer.java:1446-1450`. No atlas, no parallax |
| Resolve lighting | Unchanged path: the same `lit(...)`, so sun, sky fill, block light and exposure match near terrain by construction | `WR/resources/assets/aetheris/shaders/terrain/resolve.frag:110` |
| Sun shadow maps | The two existing maps reach at most the shadow distance (default 96 blocks, maximum 256): far pixels are outside them and must read as "no shadow from the map", not "in shadow". Sky light from the data stands in for local shade (under canopy, in ravines) | `TerrainRenderer.java:158-164`, `:803-804`; `WR/java/com/comedymonkey/aetheris/integration/AetherisConfig.java:111-114` |
| Far sun shadows (build step 5) | A third shadow map, orthographic, covering the far distance at 2 to 4 blocks a texel, drawn from far tiles only, redrawn when the sun has moved a step or a tile in it changed. Sampled by far pixels, and by near pixels beyond the second map, so a mountain's evening shadow falls across the near world too | Reuses `TerrainRenderer.ShadowMap` and its "stale" logic (`:256`, `:818`) |
| Cloud shadows | Free: `cloudShadow(position)` is evaluated in the shared lighting from world position | `WR/resources/assets/aetheris/shaders/lib/clouds.glsl:48`; `lib/lighting.glsl:131` |
| Haze | **Must change.** Terrain fog is the game's: it reaches the fog colour at `fogEnd`, which is about the render distance, so far terrain would be invisible. When far terrain is being drawn and the game's fog is its ordinary distance fog, the resolve replaces it with distance haze: `1 − exp(−distance / length)` towards the sky model's colour in that direction, the length set so the farthest ring is nearly gone. Special fogs (under water, lava, Blindness, Darkness, boss fog: recognisable by a `fogEnd` far below the render distance) stay the game's | `WR/resources/assets/aetheris/shaders/lib/terrain_frame.glsl:122-134`; sky model [11](11-sky-and-atmosphere.md) §5 |
| Water | Far water is opaque: a top face with the `water` bit, the smooth water material, colour from the biome's water colour darkened by the depth to the sea bed span. Its look comes from reflecting the sky model in the resolve. No refraction, no waves, no blended pass | Near water is blended in the forward pass (`terrain/forward.frag`); the change of treatment happens at the seam, under haze |
| Engine clouds, light shafts | They read the game's depth and treat 1.0 as "nothing there" (`sky/clouds.frag:24-25`, `sky/volumetric.frag:66-72`). They must read scene distance through the shared function of 2.8, or clouds are drawn over mountains that should hide them | |
| Screen-space reflections | `lib/reflection.glsl:30` turns the depth layer into distance; through the shared function, near water reflects far mountains | |
| Sky | Drawn earlier, in the game's sky slot ([11](11-sky-and-atmosphere.md) §4.1). Far terrain's resolved pixels overwrite it, which is correct: sun and moon set behind mountains | |

### 2.8 The far plane and depth precision

**The problem.** The game's projection ends at four times the render distance (fact 67): 768 blocks at 12 chunks. Anything beyond is clipped. And long before that its depth is too coarse: with a near plane of 0.05 a 24-bit depth buffer resolves about `d² / 840,000` blocks at distance `d`, which is 0.7 blocks at 768 and would be 20 blocks at 4,096 (I: the game's depth format was not checked; the arithmetic assumes 24 bits).

**Recommended: far terrain gets a second projection and a depth buffer of its own, is drawn first, and near terrain is drawn over it.**

| Item | Choice |
|---|---|
| Far projection | The game's projection for this frame with only its depth range replaced: near 16 blocks, far 1.2 × the far distance. Built in clip space by one fixed matrix applied after the game's view-projection (the two differ only in how clip Z is made from clip Z and W), so field of view, zoom and view bobbing are the game's exactly |
| Far depth | A `DEPTH32F` texture the size of the frame (`MemoryCategory.FRAME`; 8 MB at 1080p, 33 MB at 4K). With a near plane of 16 it resolves about 0.06 blocks at 4,096 and 0.25 at 8,192 |
| Far framebuffer | The **same five G-buffer colour layers** as near terrain, with the far depth attached in place of the game's depth. No second G-buffer |
| Order | G-buffer clear → far pass (far framebuffer, far depth cleared) → near terrain exactly as now (game depth). Near terrain's depth test is against the game's depth, where far terrain never wrote, so every near pixel overwrites the far pixel under it. That is right because nothing far is ever in front of something near (2.9) |
| The game's depth buffer | **Not written by far terrain.** Far pixels keep the cleared value 1.0 there. Everything the game or another mod draws afterwards (entities, particles, blended terrain, weather) is within the render distance and draws over far terrain, correctly |
| Telling the two apart | A far pixel is marked in the G-buffer (proposed: albedo alpha between 0 and 1; alpha is only compared with 0 today, `resolve.frag:49-50`). For a marked pixel the depth layer holds depth in the far projection |
| One function for position | New `lib/scene_depth.glsl`: `scenePosition(pixel)` and `sceneDistance(pixel)` pick the game's inverse view-projection or the far one by the mark. Every reader goes through it |

Passes that read depth, and what changes:

| Pass | Reads today | Change |
|---|---|---|
| Resolve (`terrain/resolve.frag:38-40`) | depth layer, game's inverse view-projection | `scenePosition`. The face normal it derives from position differences (`:44`) then works for far pixels too |
| Reflections (`lib/reflection.glsl:30`) | depth layer as distance | `sceneDistance` |
| Blended terrain (`terrain/forward.frag:21`, `uSceneDepth`) | depth layer | `sceneDistance`, so near water's see-through and fog over far ground are right |
| Engine clouds (`sky/clouds.frag:24-25`) | the game's depth | game depth where it is below 1, else the marked far distance, else nothing |
| Light shafts (`sky/volumetric.frag:66-72`) | the game's depth; `sky = depth >= 1.0` | the same rule; a far pixel is not sky |
| Depth pyramid (`TerrainRenderer.java:963-968`) | the game's depth | none. Far terrain is behind everything in it |
| Other mods' geometry, the hand (`foreign/light.frag`) | the game's depth and a copy | to check when building: far-marked pixels must not be taken for another mod's geometry |
| Sun shadow lookup | position | far positions fall outside the maps: must return lit, not shadowed |

Not recommended:

- **Pushing the game's far plane out.** It changes a matrix every other mod reads and makes near depth worse.
- **Encoding far depth as if by the game's projection, beyond 1.0.** A 32-bit float near 1.0 resolves about 20 to 40 blocks at 4,096 with a 0.05 near plane; the position rebuilt from it would be useless.
- **A second full G-buffer and a merge.** That is [06](06-distant-horizons.md) §5, needed there because Distant Horizons owned the draw. Here the engine controls the order, so one G-buffer serves.

A cleaner end state is for the depth layer to hold distance in blocks for every pixel, with no mark and no second inverse matrix. It means changing the near G-buffer shader and every reader at once, so it is left as a later tidy-up.

### 2.9 The seam

The rule "nothing far is in front of something near" is made true by a **coverage map**, not by a radius.

- An 8-bit texture, one texel per chunk column, 128×128, centred on the camera's chunk. A texel is 255 when the engine has drawn-ready meshes for every non-empty section of that chunk column, 0 when it has not, and ramps between over about half a second after the last section arrives. `TerrainStreamer` already knows which sections are meshed, waiting or building (`TerrainStreamer.java:111-121`, `stats()`); it gains a per-column count.
- The far fragment shader looks up its own world X and Z and discards, with a dither against the texel's value, where near terrain covers the ground.
- A far tile whose whole footprint is covered is not drawn at all.

What this gives:

| Case | Result |
|---|---|
| Steady state | Far terrain begins exactly where near chunks end, whatever shape the loaded area is |
| Chunks still loading (new world, fast flight, teleport) | Far terrain shows where the chunks will be, and dissolves chunk by chunk as they are meshed. No sky-coloured gap |
| A chunk the server never sends | Stays far terrain |
| Render distance changed | Follows on the next frames |

Level 0 has one-block cells, so at the seam the far ground has the real ground's shape. What differs is surface detail (flat colour against textures, no plants, opaque water). The haze of 2.7 and the lighting being the same code are what hide it; a larger render distance pushes it further into the haze.

Where far terrain has no data yet and near chunks are not loaded, the sky shows. That is the same as vanilla beyond its render distance.

### 2.10 Budgets

Estimates from the ring table; none measured.

| Budget | Figure | Basis |
|---|---|---|
| Cells at the default distance (6,144 blocks) | about 2.3 million | 560 tiles × 4,096 |
| Faces | about 1.75 per cell before merging: 4 million | one top, and a side on about three edges in four |
| Mesh memory | about 64 MB at 16 bytes a face; a hard cap of 96 MB from `MemoryBudget`, after which the outermost ring is dropped | With 28-byte vertices, four to a face, the same ground would be about 450 MB: the reason for 2.6's record |
| Frame-sized memory | far depth, 8 MB at 1080p; coverage map, 16 KB | |
| Render thread, per frame | ring bookkeeping only when a 64-block line is crossed; uploads limited to 1 MB a frame through `UploadRing`; no Distant Horizons calls ever | Fact 15 |
| Workers | two far threads; meshing a tile is a pass over 4,096 cells, expected well under a millisecond; the time is in the Distant Horizons call (fact 23, unknown) | |
| First fill | every 64-block section inside the far distance is read once: about 7,200 at 3,072 blocks, 29,000 at 6,144. At an assumed 3 ms each on two threads that is 11 s and 43 s; nearest first, so the view fills outwards | The 3 ms is a guess (fact 23) |
| Garbage | tens of thousands of short-lived objects per section read (fact 23): young-generation churn during the fill, none in steady state | |
| GPU | the far pass draws rectangles with no texture lookups; with the depth pyramid most tiles behind near hills are culled. Expected well under the near G-buffer's cost | To measure |

The first fill repeats every session and whenever the player moves far, because the engine keeps nothing. The engine's own cache of what it has seen (the second source, later) should also store finished far tiles, so Distant Horizons is asked once.

### 2.11 Without Distant Horizons

- No source: the far streamer has no tiles, the far pass is skipped, the far depth is not allocated, the haze stays the game's fog, the coverage map is not built. The frame is exactly today's.
- The settings screen shows far terrain as unavailable, with the reason ("needs Distant Horizons, or the engine's own terrain memory, which is not built yet").
- Distant Horizons installed but its API version not accepted (fact 64), or the renderer mode cannot be overridden (2.4): the same, and Distant Horizons' own drawing is left on, which is the "before phase 8" state of [06](06-distant-horizons.md) §9.
- Engine switched to vanilla: `DhRenderSwitch` restores Distant Horizons' drawing (2.4) and the game looks as it would without Aetheris.

---

## 3. Build order

Each step ends with something to look at in game. Steps 1 to 5 need Distant Horizons in the dev environment (section 4).

| Step | Builds | What the owner sees |
|---|---|---|
| 1. Data on screen | `compat.dh` facade and source for level 0 only; `BlockAppearance`; `DhRenderSwitch`; top faces and skirts from the first span; the far pass with its own projection and depth, drawn before near terrain; a fixed 384-block ring; a crude radius clip in place of the coverage map; a debug overlay line with tiles requested, complete, partial, empty, and milliseconds per Distant Horizons call | Distant Horizons' own LODs gone; flat-coloured stepped ground continuing past the render distance for a few hundred blocks, lit by the engine's sun, in the right place. Fogged out by the game's fog at the edge: expected at this step. The overlay answers the two biggest unknowns (facts 23, 66) |
| 2. Distance | Rings 1 to 4 with parent-until-children-ready; re-asking for empty tiles; change events; distance haze in place of the game's fog; clouds and light shafts reading scene distance | Mountains kilometres away, fading into the sky's colour, filling in outwards as Distant Horizons generates; clouds passing behind and in front of peaks correctly |
| 3. Seam | The coverage map with its dissolve; skipping covered tiles; far faces matched to near terrain's brightness | Flying fast or loading a world: far ground stands in for chunks that have not arrived and gives way to them without a gap or a pop |
| 4. Shape and water | All spans: bottoms, sides between cells, overhangs and floating islands, canopy; far water with sky reflection; near water reflecting far terrain | Coasts, lakes and oceans to the horizon; cliffs with real faces; islands that float |
| 5. Far shadows | The third shadow map; near pixels beyond the second map reading it | Low sun: mountains shaded on one side, and their shadows lying across the land |

---

## 4. What cannot be settled without running, and how to add Distant Horizons to the dev environment

### 4.1 Needs a run with Distant Horizons installed

| # | Question | Why it matters | How step 1 answers it |
|---|---|---|---|
| R1 | Milliseconds per `getAllTerrainDataAtDetailLevelAndPos` at detail 6, and how it behaves while Distant Horizons is busy generating | The whole fill-time budget (2.10) | The overlay line |
| R2 | Does far terrain that Distant Horizons generated at coarse detail appear in block-detail queries (facts 65, 66)? | If not, the public API shows much less than Distant Horizons does, and the source needs either the generator plan `CHUNKS_ONLY` or Distant Horizons' internal provider (open question 2) | Compare the overlay's "empty" count with what Distant Horizons draws when re-enabled, in a fresh world |
| R3 | Does setting the renderer mode to `DISABLED` through the API really write the player's saved value (fact 55), and does the repair of fact 56 work? | The correctness of 2.4 | Toggle the engine, read Distant Horizons' config screen and file |
| R4 | Does Distant Horizons keep loading and generating with its renderer mode `DISABLED` for a long session (fact 51)? | The whole approach | Fly outwards with the engine on |
| R5 | Memory and worker time Distant Horizons spends on its own undrawn meshes (fact 52) | Whether open question 3 is worth pursuing | Its F3 lines and the profiler |
| R6 | Do single-player queries succeed with the client level wrapper from the first frames, or only after Distant Horizons' lazy level load (facts 29, 30)? | How long far terrain is absent after joining | The overlay's "unavailable" count |
| R7 | Which thread `DhApiChunkModifiedEvent` arrives on, and how often while building (fact 44) | Listener safety and re-mesh rate | Log thread names |
| R8 | Multiplayer against a server with and without Distant Horizons | Fact 17's server sync; what data exists at all | A server run |
| R9 | Does the vanilla clouds option stay as the player set it (fact 58) | Whether anything needs restoring | Check the option after a session |
| R10 | Is the game's depth 24-bit (2.8) | Only the size of the argument, not the design | Read the format once |

### 4.2 Adding Distant Horizons to the dev environment

What the build has today: `build.gradle` has a `dependencies` block (the Vulkan and Shaderc libraries and JUnit) and **no `repositories` block**; `settings.gradle` declares only plugin repositories. So nothing outside NeoForge's own repositories resolves yet.

What is on disk about where Distant Horizons is published:

| Looked for | Found |
|---|---|
| Modrinth project | Yes: slug `distanthorizons` (`DHROOT/META-INF/neoforge.mods.toml`, `displayURL`; `DH/core/jar/installer/ModrinthGetter.java:30`) |
| Version | 3.3.3 for Minecraft 1.21.1, a merged Fabric and NeoForge jar (`DHROOT/META-INF/MANIFEST.MF`) |
| The Modrinth version identifier for that file | **Not found.** Must be supplied |
| Maven coordinates of the separate API jar that `DhApi.READ_ME` asks developers to compile against (`DH/api/DhApi.java:19`) | **Not found.** Searched `DHROOT/META-INF/**`, `*.json`, `*.toml`, the manifest. Must be supplied |
| The original jar file | Not located; only the decompiled tree was given |

Two ways, either of which the owner can choose. Neither has been tried.

**A. From a jar file (needs nothing but the jar).** Put the Distant Horizons 3.3.3 NeoForge 1.21.1 jar in a new `libs/` folder, and add to `build.gradle`:

```groovy
dependencies {
    // compile against Distant Horizons; never packaged with the mod
    compileOnly files('libs/DistantHorizons-3.3.3-1.21.1.jar')   // the file's real name must be supplied
}
```

and copy the same jar into `run/mods/` when a dev run should have it (the `run/` folder exists; it has no `mods/` folder yet). Removing it from `run/mods/` gives a run without Distant Horizons, which must keep working (2.11).

**B. From Modrinth's Maven (needs the version identifier).**

```groovy
repositories {
    exclusiveContent {
        forRepository { maven { name = 'Modrinth'; url = 'https://api.modrinth.com/maven' } }
        filter { includeGroup 'maven.modrinth' }
    }
}

dependencies {
    compileOnly "maven.modrinth:distanthorizons:${dh_version}"
    // gradlew runClientWorld -Pdh : a dev run with Distant Horizons present
    if (project.hasProperty('dh')) runtimeOnly "maven.modrinth:distanthorizons:${dh_version}"
}
```

with `dh_version=<the Modrinth version identifier>` in `gradle.properties`. The repository URL and the `maven.modrinth` group are Modrinth's usual ones and are not from the sources on disk: confirm them, and the identifier, before relying on this.

Either way:

- `compileOnly` against the full jar exposes Distant Horizons' internals to the compiler. `compat.dh` must import only `com.seibel.distanthorizons.api.**`; a second rule in `LayeringTest` can hold it to that.
- The mod's metadata needs an optional dependency on `distanthorizons` ordered after it, so its initialisation has run before the engine asks (fact 25).
- Whether a production mod jar loads in the ModDevGradle dev client from `run/mods/` as it does in a normal install: expected, not verified here.

---

## 5. Open questions for the project owner

1. **How far, by default?** The table in 2.5 goes to 6,144 blocks (384 chunks across), which is beyond most Distant Horizons setups. The real limit is the player's Distant Horizons render distance. Suggested: follow that setting, capped by a Aetheris "far distance" slider that starts at 256 chunks.
2. **May the Distant Horizons source reach past the public API if run R2 says it must?** Its internal provider can hand over a ready-made coarse section in one read (fact 6), which would make far rings about `4^n` times cheaper to fill and would see coarse-only data. It is not API: it can break on any update. The alternative is to stay on the API and accept a slower fill and possibly less ground.
3. **Distant Horizons will keep meshing terrain it never draws** (fact 52). Accept that for now and measure it (R5), or look for a way to stop it (none found in the public API)?
4. **Editing Distant Horizons' saved "rendering enabled" setting** (fact 55, 2.4) is unavoidable with the config route, and is repaired on switch-off and after a crash. Is that acceptable, given the memory note that Aetheris must be switchable back to vanilla cleanly?
5. **Dimensions with a ceiling** (the Nether): the top span is the bedrock roof. Suggested for now: no engine far terrain there, and leave Distant Horizons' own drawing on in those dimensions. Or nothing far at all?
6. **Far water is opaque** and far forests are solid canopy. Both are the usual look for distant terrain. Acceptable as the target, or should far water be see-through near the seam?
7. **Colour of far ground**: average of the block's texture times its biome tint. Blocks from mods that tint by position will show untinted. Acceptable?
8. **Where the far-terrain setting lives**: one switch and two sliders (distance, detail) on Aetheris's video settings screen, greyed out with a reason when no source exists. Agreed?
9. **The engine's own terrain memory** (the second source): should the first version of it simply store finished far tiles from whichever source is active, so it starts life as a cache for Distant Horizons and later fills itself from chunks the player has seen?

---

## Measured with Distant Horizons installed (2026-11-29)

Distant Horizons 3.3.3 (the version in the project owner's modpack) was added to the development instance and its terrain repository was asked for single chunks at ten distances, a minute after the world loaded (`integration.DevDhProbe`, `-PdevDhProbe`; reached by reflection, one soft cache per question, on a worker thread). One run, one world.

| Distance from the player, chunks | Time for one chunk, ms (east / north) | Columns with data, of 256 | Data points in the chunk |
|---|---|---|---|
| 0 | 451 / 7.4 | 256 / 256 | 3,320 / 3,320 |
| 4 | 5.7 / 6.4 | 256 / 256 | 1,567 / 3,927 |
| 8 | 94 / 70 | 256 / 256 | 834 / 1,604 |
| 16 | 4.4 / 7.1 | 256 / 256 | 1,451 / 1,361 |
| 24 | 5.0 / 463 | 256 / 256 | 1,811 / 2,007 |
| 32 | 10.8 / 3.6 | 256 / 256 | 1,734 / 1,863 |
| 48 | 7.5 / 6.0 | 256 / 256 | 512 / 768 |
| 64 | 1.7 / 2.5 | 256 / 256 | 768 / 688 |
| 96 | 3.4 / 1.7 | 256 / 256 | 512 / 512 |
| 128 | 0.9 / 6.7 | 256 / 256 | 512 / 640 |

What this settles of the unknowns in section 4:

- **Far ground that Distant Horizons has generated only coarsely does come back from a block-detail query.** Every chunk asked for, out to 128 chunks (2,048 blocks), came back with all 256 columns filled. Far out there are only two or three data points a column (a surface and what is under it), against six to fifteen near the player: the data is there, in less detail.
- **A query usually costs 1 to 11 ms a chunk**, and now and then 70 to 460 ms, which fits the design's reading that a query blocks on Distant Horizons' own thread while it loads a stored section from disk. So queries must be made on workers and the results kept by the engine: asked for one chunk at a time on one thread, the ground within 2,048 blocks (about 51,000 chunks) would take several minutes. Larger area queries, and whether they cost less per chunk, were not measured.

Not measured: memory per answer; whether the cost falls when neighbouring chunks are asked for together; a world Distant Horizons has not finished generating; multiplayer.

## What Distant Horizons' own drawing costs, measured (2026-11-29)

The project owner noticed the frame rate stayed low looking straight at the floor, and suspected distant terrain was not being culled. Measured at 3840×2160 from the showcase, looking 85 degrees down, the engine's lighting on, one run each:

| | Frames a second | Whole frame, ms |
|---|---|---|
| Vanilla rendering, no Distant Horizons | 635 | 1.65 |
| Vanilla rendering, Distant Horizons drawing | 291 | 3.45 |
| Aetheris, no Distant Horizons | 338 | 2.89 |
| Aetheris, Distant Horizons drawing | 165 | 4.5 to 5.5 |

- **Distant Horizons' drawing costs about 1.8 ms a frame in this view, in which none of its terrain can be seen.** It culls by the view's edges but not by what is in front: a floor filling the screen hides nothing from it. The owner's suspicion was right, about Distant Horizons' terrain and not the engine's (the engine drew 2 of its 4,066 sections here).
- The engine's own cost in the same view is about 1.2 ms, of which the largest parts are the lighting pass (0.62 ms GPU), water and glass (0.50), the relief pass (0.33), light in the air (0.21), and drawing 28 entities into their shadow map (0.56 to 0.88 ms of CPU, every frame, whether or not any of it can be seen).
- An earlier note in the phase reports of an "unaccounted" cost with Distant Horizons present was this: Distant Horizons' time, inside the game's world pass, plus the entity shadows, which were not timed then.

This is a reason in its own right for the engine to draw far terrain: it can cull far terrain against its depth pyramid as it does near terrain, so that what is hidden costs nothing. The owner's target is 200 frames a second at this size; Distant Horizons drawing as it does leaves about 3.2 ms a frame for everything else.

## Step 1 built (2026-11-29)

The first step of the build order is in: the engine draws far terrain from Distant Horizons' data with Distant
Horizons' own drawing off. What was built, measured and left as debt is in `docs/phases/04-far-terrain-step1.md`.
At 3840×2160 looking straight down the frame rate is 345 a second, against 165 with Distant Horizons drawing.

What it would take to replace Distant Horizons altogether, server part included, is researched in
`docs/research/2026-11-29-replacing-distant-horizons.md`.
