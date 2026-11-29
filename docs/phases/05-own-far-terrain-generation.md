# 05. Own far terrain: generation (capture, materials, making unvisited terrain exist)

Date: 2026-11-29. Piece: generation, as divided in `docs/architecture/14-own-far-terrain.md`.
Owns `integration/far/capture/**`, `integration/far/gen/**` and their tests. Nothing outside those was edited.

**Nothing here has been run in the game.** The code compiles, its unit tests pass (including tests against the game's
real block and container classes), and one cost was measured in a unit test. Everything about behaviour inside a
running client or server is unverified until the lead runs it. Section 4 says exactly which numbers are measured.

## 1. What was built

### 1.1 Chunk to tile (`capture`)

| Class | Runs on | What it does |
|---|---|---|
| `TileBuilder` | worker | Game-free. Tokens for each block, top section down, become runs; then sealed caves and buried layers are taken out. |
| `LightColumns` | filled on the owner thread, read on a worker | Game-free copy of a chunk's sky and block light, with the game's rule for a missing sky section. |
| `MaterialRules` | any | Game-free rules: shape to full block / cover / nothing; material flags from the game's facts and the block's name. |
| `FarMaterials` | any (thread-safe, cached) | Block state to token; material and biome to a palette entry. Colours come from a `Colours` source passed in. |
| `MapColours` | any | Server-safe colour source: the game's map colours, biome water colour, biome grass/foliage overrides. |
| `ChunkSnapshot` | owner thread (`fill`) or any (`fillSaved`) | The copy of a chunk a worker may read: block containers, biome containers, light. From a live chunk or from saved chunk data. |
| `ChunkTiles` | worker | Snapshot to `FarTile`. Reads each section through the game's wire form, not block by block. |
| `ChunkCapture` | service | Bounded worker pool, back-pressure, reused snapshots, cost counters. Same class on client and server. |
| `DirtyChunks` | owner thread | Game-free debounce: a chunk is due after it has been quiet, or after a longest wait. |
| `SablePlots` | any | Whether a chunk is one of Sable's plot chunks. By reflection; false without Sable. |
| `TileRecolour` | any | Palette identities (block state id, biome id) and colouring a tile again from them. |
| `client/TextureColours` | read on render thread, used on any | Client-only colour source: averages of the real textures under the game's tints. |
| `client/ClientFarCapture` | client main thread | The client capture service: events, debounce, hand-off, `KIND_SEEN`. |

**What a run is** (documented in full on `TileBuilder`):

- A block is nothing, a full block, or a cover. The outline shape decides (`MaterialRules.kind`): at least half the
  cube and three quarters of the footprint is a full block (slabs, stairs, chests, cactus, beds, leaves, glass); lying
  on the floor across the whole footprint is a cover (snow layers, carpets, rails, crops, floor trapdoors); everything
  else is left out (air, flowers, grass, torches, fences, panes, walls, doors, ladders, sugar cane, bamboo, vines, lily
  pads, pressure plates, redstone). Invisible blocks (barriers, light blocks) are left out. A block that is not itself
  a full block but holds a fluid (seagrass, kelp, a waterlogged fence) is that fluid; every level of flowing water is
  water.
- A run is a stretch of one material. A change of material ends a run, so grass, earth and stone are three runs, and
  the air under a tree's leaves is a gap. A material is a block, not a block state (all oak leaves are one), except
  that a state giving off different light from the block's usual state is its own material (a lit lamp).
- A cover adds no height: it replaces the top block of what it lies on with a one-block run of its own material. Snow
  on grass is a white run where the grass block was. A cover on nothing is dropped.
- Light is the game's own, read in the space just above the run's top where that space lets light through. A run
  under something solid has light 0.
- **Sealed caves are filled in**: a gap whose floor gets no sky light and that is at most 10 blocks tall. The height
  limit is deliberate: the space under a wide floating island or bridge is also dark in the middle, and filling it
  would put a pillar under the island, which is the melted look the owner rejected. Only in dimensions with a sky.
- **Buried layers become one run**: below the lowest place where the column or one of its four neighbours is open
  (water, glass and leaves count as open, so sea beds stay), less 4 blocks, the column is one run. A neighbour in the
  next chunk is unknown; the chunk's lowest open place stands in for it.

On the synthetic overworld-like chunk of the benchmark these two reductions take 5,098 runs to 990 (19.9 to 3.9 a
column). On real terrain: not measured.

**Thread safety of reading a chunk.** The game lets its meshing threads read a chunk by copying each section's block
container on the main thread (`RenderChunk`'s constructor: `section.hasOnlyAir() ? null : section.getStates().copy()`);
`McTerrainSource.snapshot` gets the same through `RenderRegionCache.createRegion`. `ChunkSnapshot.fill` does exactly
that on the thread that owns the chunk, copies light the way the game does to save a chunk
(`getLayerListener(layer).getDataLayerData(SectionPos)`), and holds biome containers by reference (the game never
changes one in place; it replaces it: `LevelChunkSection.readBiomes`, `fillBiomesFromNoise`). Only the copy crosses
to a worker. `write()` on a live container is **not** used: it takes the container's thread check and would crash
the game on contention; it is used only on the snapshot's private copy.

### 1.2 Materials

- Client: `TextureColours`. Each block-atlas sprite's average (linear light, alpha-weighted) is read once on the
  render thread, on the first client tick in a world and again when the atlas's sprite table changes (a resource
  reload). Workers never touch pixels: the game frees them on reload. A material's top colour is the composite of its
  model's up-facing quads, its side colour the average over the four sides, each quad under
  `BlockColors.getColor` with a one-block one-biome `BlockAndTintGetter`. Fluids use NeoForge's
  `IClientFluidTypeExtensions` still texture and tint. Anything that throws falls back to the map colour.
- Flags: `MATERIAL_WATER` (fluid tag water, or the game's own water whatever the tags say), `MATERIAL_LIQUID` (any other
  `LiquidBlock`), `MATERIAL_FOLIAGE` (`LeavesBlock`, the leaves tag, or "leaves" as a word in the name), `MATERIAL_SNOW`
  (snow and ice tags, map colour snow or ice, or the words), `MATERIAL_BUILT` (planks, wool, stone bricks, stairs,
  slabs, walls tags, or a list of words: bricks, glass, concrete, polished, cut, casing, rail and so on).
- Light given off: the state's emission with no world around it.
- Cached per material and biome in `FarMaterials` (`ConcurrentHashMap`s; each worker also keeps a private table from
  block state to token).

**Dedicated server (no textures).** Within the contract: the server colours with `MapColours`, so its tiles are
drawable by anyone. Because that is coarse (stone, andesite and cobblestone are one grey; usual grass and leaf
colours come from an image a server never loads), capture also hands out, beside each tile, one number per palette
entry saying which block state and biome it stands for (`ChunkCapture.Taker`, `ChunkTiles.identities`). A client
calls `ClientFarCapture.recolour(tile, identities)` to put its own texture colours in. The numbers are the game's
registry ids, valid for the connection only.

**Contract change I would ask for, not made:** those identities cannot be kept in a `FarStore`, so a tile the server
*stored* earlier can only be sent with map colours. To fix that properly the store would keep, per tile or per
dimension, the palette's block state and biome **names** (the research document's recommendation, section 2.1). That
needs either an optional identity array on `FarTile` or a side table in the store and the protocol. Until then:
singleplayer has real colours everywhere (the integrated server uses the client's materials, see wiring); a dedicated
server's generated and stored tiles have map colours, and only what a client has seen itself has texture colours.

### 1.3 Client capture service

`ClientFarCapture.install(sinks)` registers its own listeners on `NeoForge.EVENT_BUS`: `ChunkEvent.Load`,
`ChunkEvent.Unload`, `LevelEvent.Unload`, `ClientTickEvent.Post`.

- A chunk is marked on load and on every section change, and captured after 20 quiet ticks (200 at most for a chunk
  that never stops changing). It is not captured on arrival because its light arrives after its blocks; a chunk whose
  light is not on yet (`LevelLightEngine.lightOnInSection`) is put back to wait.
- A chunk unloaded while marked is captured in the unload handler, as last seen.
- At most 6 chunks are copied per tick on the main thread; the workers (a quarter of the machine's threads, 1 to 4)
  hold at most 48 waiting, and the main thread stops copying while they are full.
- Sable plot chunks are never marked.
- Stamp: `level.getGameTime()`. Kind: `KIND_SEEN`.

### 1.4 Making unvisited terrain exist (`gen`)

`FarGeneration` (the service), `GenQueue` (bounded, nearest-to-a-player first, game-free), `TickGovernor` (how many
chunks may be generating, from tick length, game-free), `FarGenServer` (lifecycle: made on first tick with materials,
ticked, closed on stop; static entry points for the server agent), `FarGenDev` (measuring run).

Routes, in the order tried for each requested chunk:

1. **Loaded**: `ServerChunkCache.getChunkNow` is not null: captured as it stands.
2. **(a) Saved**: `level.getChunkSource().chunkMap.read(ChunkPos)` (`ChunkStorage.read`, public) returns the saved
   NBT from the game's own IO worker without loading the chunk. A worker parses it with the game's codec
   (`PalettedContainer.codecRW` with `Block.BLOCK_STATE_REGISTRY` and `BlockState.CODEC`, as `ChunkSerializer` does)
   and builds the tile. Taken only if the data version is the current one, `Status` is at least `light`, and
   `isLightOn`. Nothing in the world is touched; no data fixer is needed because old chunks are refused and go to (b).
3. **(b) Ask the game**: `addRegionTicket` with our own `TicketType` at the level of `ChunkStatus.LIGHT`, then
   `getChunkFuture(x, z, ChunkStatus.LIGHT, true)`. The game generates (or upgrades) the chunk on its own threads
   with every mod's world generation. The future is polled in our tick; when done the chunk is captured on the server
   thread and the ticket removed. Stopping at `LIGHT` (features and light done) rather than `FULL` means no
   `LevelChunk`, no entity loading, no `ChunkEvent.Load` for other mods. The chunk is real and is saved by the game.
4. **(c) Rough pass from `getBaseHeight`/`getBaseColumn`: not built.** I could not show it is thread-safe, which was
   the condition. What I read: `NoiseBasedChunkGenerator.iterateNoiseColumn` makes a new `NoiseChunk` for each call
   (`MC\world\level\levelgen\NoiseBasedChunkGenerator.java`, about line 189), and the game's structure placement calls
   `getFirstOccupiedHeight` during chunk generation (`MC\world\level\levelgen\structure\Structure.java:114,149`),
   which suggests the vanilla generator tolerates it. I did not trace which thread that runs on, and nothing can be
   said for a modded generator. It is also poor value at level 0: it gives stone, water or air only (no surface
   blocks, no trees), so a tile from it is grey hills, and its cost per column was not measured. It would only pay
   sampled sparsely and coloured by guesswork. Worth revisiting only if (b) measures too slow.

All three built routes are marked `KIND_GENERATED`, as the brief asks. See risk R6 about what that means for a saved
chunk that players have since changed.

Nothing runs world generation steps itself, and nothing reads the world off its owning thread.

### 1.5 Threads, bounds, back-pressure

| Thing | Bound | When full |
|---|---|---|
| Capture workers (client) | 1 to 4 threads, priority below normal, daemon | n/a |
| Chunks waiting or in work per `ChunkCapture` | 48 client, 64 server | `capture` returns false; caller keeps the chunk and retries |
| Snapshot objects | pooled, at most the waiting limit (about 100 KB of light each) | n/a |
| Client dirty set | one entry per changed loaded chunk | bounded by loaded chunks |
| Main-thread copies per client tick | 6 | rest wait a tick |
| Generation queue | 4,096 requests | `request` returns false |
| Saved-chunk reads in flight | 8 | no more started |
| Chunks generating | starts at 2, grows by 1 per second of healthy ticks to cores/2, halves when the average tick passes 42.5 ms, none started when it passes that or a tick passes 50 ms | wait in a list of at most 2 x that + reads |
| Server-thread time per tick (`afterTick`) | 1.5 ms | rest next tick |
| Wait for the game to generate one chunk | 60 s | ticket removed, counted as failed |

On the render thread: nothing but the per-tick work above (the client tick runs on it) and, once per resource load,
reading the sprite averages. On the server thread: the copy of a chunk (measured stand-in: about 5 microseconds,
section 4), ticket add/remove, and polling futures.

## 2. Tests

55 tests of mine, all passing (`integration.far.capture.*`, `integration.far.gen.*`):

- `TileBuilderTest` (15): trees, touching materials, runs across sections, covers, sealed and tall and lit gaps, no
  sky, buried layers beside a pit, kept layers under the surface, sea bed under water, tinted palette entries and
  their keys, builder reuse, many runs and materials.
- `LightColumnsTest` (6), `MaterialRulesTest` (8), `DirtyChunksTest` (7), `GenQueueTest` (9), `TickGovernorTest` (7).
- `ChunkTilesGameTest` (3), against the game's real classes (the NeoForge test launcher provides registries; there
  are no tags, no world and no textures): what grass, a tree, a flower, a torch, snow layers, glass, a slab, a fence,
  glowstone, a pond with seagrass become; every storage form of a section (single value, short palette, hashed
  palette, global ids) reads the same through the fast path as block by block; the benchmark.

Not covered by any test, because they need a running game: `ChunkSnapshot.fill` and `fillSaved`, `TextureColours`,
`ClientFarCapture`, `FarGeneration`, `FarGenServer`, `SablePlots` with Sable present.

Whole suite at the end (`./gradlew test`): 274 tests, 3 failed, 2 skipped. The failures are not in my packages:
`EngineControllerTest.theReportSaysWhatIsRunningOrWhyNot`, `EngineControllerTest.switchesOnWhenEnabledAndOffAgainLeavingNothingBehind`
and `FarMesherTest.theMadeUpWorldIsWellFormedAtEveryLevelAndHasItsDifficulties`. I did not look into them or touch
them. One earlier whole-suite run failed 40 tests, mine among them, with `NoClassDefFoundError`: another session
recompiled while it ran. The run reported here is the one after it.

Note for anyone running tests while other sessions do: two `test` tasks in the same tree fight over
`build/test-results/test/binary`. I ran mine with a Gradle init script that sends results elsewhere
(`-I <file>` setting `binaryResultsDirectory`, `reports.html.outputLocation`, `reports.junitXml.outputLocation`).

## 3. Every Minecraft / NeoForge / Sable API used, and where it was verified

`MC\` = `...\scratchpad\analysis\minecraft-neoforge\net\minecraft\`, `NF\` = `...\net\neoforged\neoforge\`,
`S\` = `...\analysis\sable\dev\ryanhcode\sable\`.

| API | Verified in |
|---|---|
| `LevelChunkSection.hasOnlyAir()`, `getStates()`, `getBiomes()` | `MC\world\level\chunk\LevelChunkSection.java:93,140,144` |
| `PalettedContainer.copy()`, `get(x,y,z)`, `set`, `write(FriendlyByteBuf)`, `codecRW`, `codecRO`, `Strategy.SECTION_STATES/SECTION_BIOMES`, index order `(y<<4|z)<<4|x` | `MC\world\level\chunk\PalettedContainer.java:284,152,136,184,46,51,346,357,377` |
| Wire form of palettes (single: one id; linear and hash: count then ids; global: nothing) | `MC\world\level\chunk\SingleValuePalette.java:64`, `LinearPalette.java:93`, `HashMapPalette.java:82`, `GlobalPalette.java:45` |
| Bit packing: `64 / bits` values a word, low bits first; `writeLongArray` | `MC\util\SimpleBitStorage.java:249,295`; `MC\network\FriendlyByteBuf.java:320` |
| The game's own snapshot for off-thread reading | `MC\client\renderer\chunk\RenderChunk.java:30-45` |
| `ChunkAccess.getSections()`, `getPos()`, `isLightCorrect()`; `getMinSection()`, `getSectionsCount()` | `MC\world\level\chunk\ChunkAccess.java:160,198,396`; `MC\world\level\LevelHeightAccessor.java:15,19` |
| `LevelLightEngine.getLayerListener`, `lightOnInSection(SectionPos)`; `LayerLightEventListener.getDataLayerData(SectionPos)` | `MC\world\level\lighting\LevelLightEngine.java:89,147`; `LayerLightEventListener.java:11` |
| `DataLayer.getData()`, `isDefinitelyHomogenous()`, `get(x,y,z)`, nibble order `y<<8|z<<4|x` | `MC\world\level\chunk\DataLayer.java:33,43,87,134` |
| Missing sky section means "bottom of nearest section above, else 15" | `MC\world\level\lighting\SkyLightSectionStorage.java:26-55` |
| Client light arrives after the chunk; client light runs on the main thread | `MC\client\multiplayer\ClientLevel.java:210`; `MC\client\renderer\LevelRenderer.java:924-926` |
| Server sets `isLightCorrect` when light is done | `MC\server\level\ThreadedLevelLightEngine.java:171-183` |
| `Level.getLightEngine()`, `getGameTime()`, `dimensionType()`, `dimension()`, `registryAccess()`; `DimensionType.hasSkyLight` | `MC\world\level\Level.java:373,955,1110,1118,1186`; `MC\world\level\dimension\DimensionType.java:30` |
| `BlockState`: `isAir`, `getRenderShape`, `getShape(BlockGetter, BlockPos)`, `canOcclude`, `isSolidRender`, `getMapColor`, `getFluidState`, `is(TagKey)`, `getBlock` | `MC\world\level\block\state\BlockBehaviour.java:549,578,645,637,628,564,844,807,494` |
| `getLightEmission(BlockGetter, BlockPos)` | `NF\common\extensions\IBlockStateExtension.java:90` |
| `VoxelShape.isEmpty`, `min`, `max`, `forAllBoxes`; `Shapes.DoubleLineConsumer` | `MC\world\phys\shapes\VoxelShape.java:27,32,71,111`; `Shapes.java:334` |
| `FluidState.isEmpty`, `createLegacyBlock`, `is(TagKey)`, `getType`; `Fluid.isSame`; `Fluids.WATER` | `MC\world\level\material\FluidState.java:33,45,95,104`; `Fluid.java:93`; `Fluids.java:9` |
| `MapColor.col`, `NONE`, `GRASS`, `PLANT`, `WATER`, `DIRT`, `SNOW`, `ICE` | `MC\world\level\material\MapColor.java:7-19,69` |
| `Biome.getWaterColor`, `getSpecialEffects`; `getGrassColorOverride`, `getFoliageColorOverride`; grass colour image is client-loaded | `MC\world\level\biome\Biome.java:204-237`; `BiomeSpecialEffects.java:79,91,95`; `MC\world\level\GrassColor.java` |
| `BlockTags.LEAVES, SNOW, ICE, PLANKS, WOOL, STONE_BRICKS, STAIRS, SLABS, WALLS`; `FluidTags.WATER` | `MC\tags\BlockTags.java`; `MC\tags\FluidTags.java:8` |
| `Block.BLOCK_STATE_REGISTRY`, `Block.getId`, `Block.stateById` | `MC\world\level\block\Block.java:68,116,125` |
| `Registry.getId`, `getHolder(int)`, `asHolderIdMap`, `holderByNameCodec`, `getHolderOrThrow` | `MC\core\Registry.java:33,67,139,147,173` |
| `BakedModel.getQuads(state, side, rand, ModelData, RenderType)` (null render type means all), `getParticleIcon(ModelData)` | `NF\client\extensions\IBakedModelExtension.java:37-41,74` |
| `BakedQuad.getSprite`, `isTinted`, `getTintIndex`, `getDirection` | `MC\client\renderer\block\model\BakedQuad.java:30-46` |
| `TextureAtlasSprite.getPixelRGBA(frame, x, y)`, `contents()`; `SpriteContents.width/height`; pixel layout ABGR | `MC\client\renderer\texture\TextureAtlasSprite.java:48,132`; `SpriteContents.java:137,142`; `com\mojang\blaze3d\platform\NativeImage.java:209` |
| `ModelManager.getAtlas`, `TextureAtlas.getTextures()` (the map is replaced on each upload) | `MC\client\resources\model\ModelManager.java:281`; `MC\client\renderer\texture\TextureAtlas.java:179` |
| `Minecraft.getBlockRenderer`, `getBlockColors`, `getModelManager`; `BlockRenderDispatcher.getBlockModel` | `MC\client\Minecraft.java:2629,2653,2677`; `MC\client\renderer\block\BlockRenderDispatcher.java:125` |
| `BlockColors.getColor(state, BlockAndTintGetter, BlockPos, int)` returns -1 with no provider | `MC\client\color\block\BlockColors.java:112` |
| `BlockAndTintGetter` (methods to implement), `ColorResolver` | `MC\world\level\BlockAndTintGetter.java`; `MC\world\level\ColorResolver.java` |
| `IClientFluidTypeExtensions.of(FluidState)`, `getStillTexture(state, getter, pos)`, `getTintColor(state, getter, pos)` | `NF\client\extensions\common\IClientFluidTypeExtensions.java:38,208,262` |
| `ChunkEvent.Load/Unload` and where posted (client and server) | `NF\event\level\ChunkEvent.java:55,87`; `MC\client\multiplayer\ClientChunkCache.java:66,127`; `MC\world\level\chunk\status\ChunkStatusTasks.java:215` |
| `LevelEvent.Unload`; `ClientTickEvent.Post` (already used by the project); `ServerTickEvent.Pre/Post`; `ServerStartedEvent`, `ServerStoppingEvent`, `getServer()` | `NF\event\level\LevelEvent.java:67`; `NF\event\tick\ServerTickEvent.java`; `NF\event\server\ServerLifecycleEvent.java:18` |
| `ServerChunkCache.chunkMap` (public final), `getChunkNow`, `getChunkFuture`, `addRegionTicket`, `removeRegionTicket` | `MC\server\level\ServerChunkCache.java:55,173,211,442,449` |
| `getChunkFuture(..., true)` adds its own one-tick ticket and schedules generation to the status | `MC\server\level\ServerChunkCache.java` (`getChunkFutureMainThread`) |
| Region ticket level is `byStatus(FULL) - distance`, so a negative distance gives a status short of full | `MC\server\level\DistanceManager.java:194-209`; `ChunkLevel.java:36,50` |
| Levels past the ticking tracker's range are clamped, not rejected | `MC\server\level\TickingTracker.java:19-41`; `MC\world\level\lighting\DynamicGraphMinFixedPoint.java:69-72` |
| `TicketType.create(name, comparator)` (no timeout) | `MC\server\level\TicketType.java:21` |
| `ChunkStorage.read(ChunkPos)` public, `ChunkStorage.getVersion(tag)`; `ChunkMap extends ChunkStorage` | `MC\world\level\chunk\storage\ChunkStorage.java:101,105`; `MC\server\level\ChunkMap.java` |
| Saved chunk layout: `xPos`, `zPos`, `Status`, `isLightOn`, `sections[]` with `Y`, `block_states`, `biomes`, `SkyLight`, `BlockLight`; empty light layers are not written | `MC\world\level\chunk\storage\ChunkSerializer.java:70-150,321-340` |
| `ChunkStatus.byName`, `isOrAfter`, `LIGHT`, `FULL`; `ChunkResult.orElse` | `MC\world\level\chunk\status\ChunkStatus.java:29,31,80,88`; `MC\server\level\ChunkResult.java:24` |
| `SharedConstants.getCurrentVersion().getDataVersion().getVersion()` | `MC\SharedConstants.java:156`; `MC\WorldVersion.java:8`; `MC\world\level\storage\DataVersion.java:25` |
| `MinecraftServer.getLevel`, `getPlayerList`, `getCurrentSmoothedTickTime`; `PlayerList.getPlayers`; `ServerPlayer.serverLevel`; `Entity.chunkPosition` | `MC\server\MinecraftServer.java:1123,1337,1716`; `MC\server\players\PlayerList.java:884`; `MC\server\level\ServerPlayer.java:1546`; `MC\world\entity\Entity.java:3296` |
| Sable: static `SubLevelContainer.getContainer(Level)`, `inBounds(int chunkX, int chunkZ)` | `S\api\sublevel\SubLevelContainer.java:53,224` |

Not found, or not verified:

- That light data for a chunk held at `LIGHT` status by our ticket stays readable on the server thread until we copy
  it. The code path says so (the chunk is loaded while ticketed), but I did not find the line that proves the light
  sections are kept for a proto chunk, and it was not run. **This is the first thing to check in game** (risk R1).
- `IClientFluidTypeExtensions` behaviour for mod fluids with no still texture: not looked into; falls back to the
  map colour if the sprite is missing.
- fastutil's `Reference2IntOpenHashMap`, `Long2LongOpenHashMap`, `LongOpenHashSet`, `LongArrayList`: not in the
  decompiled tree (it holds Minecraft and NeoForge only). They are in the fastutil jar Minecraft ships; the code
  compiles and the tests run against them.

## 4. Measured, and not measured

**Measured** (unit test `ChunkTilesGameTest.howLongAChunkTakes`, one thread, JIT warmed by 3,000 rounds, the owner's
machine while two game instances and other test runs were also using it, five runs):

| What | Figure |
|---|---|
| Worker: snapshot to tile, synthetic overworld-like chunk (10 sections with blocks, hills, ores at 6%, six tunnels, trees, a lake) | 176 to 196 microseconds a chunk |
| of which reading block containers into tokens | 42 to 50 microseconds (about 4.5 a section) |
| Same chunk, reading block by block through `PalettedContainer.get` (first version, replaced) | 315 microseconds a chunk in total |
| Owner thread stand-in: `copy()` of the 10 containers plus copying 50 light sections | 4.4 to 7.1 microseconds a chunk |
| Runs: before reducing / after | 5,098 / 990 |

The owner-thread figure is a stand-in, not `ChunkSnapshot.fill` itself: `fill` also asks the light engine for 50
sections, which needs a world.

**Not measured** (need the game):

- Capture cost on real chunks, client and server. Instrumentation: `ChunkCapture.stats()` (microseconds a chunk on
  the owner thread and on the worker, runs a chunk before and after reducing, refused, failed);
  `ClientFarCapture.stats()`; `-Dworldrender.farCaptureLog=true` logs it every 512 chunks.
- **Chunks a second generated at a budget that holds 20 ticks a second: not measured. I have no number and will not
  guess one.** To get it: call `FarGenDev.install()` once from the mod's constructor (wiring below), then run a
  throwaway world with `-Dworldrender.farGenTest=32 -Dworldrender.farGenLog=true`. Every ten seconds the log has a
  line `far generation: ... made N loaded + N saved + N generated, ... X a second, tick Y ms` and a capture cost
  line. Read: the rate while "generated" is climbing in a new world (route b), the rate on a second run of the same
  world (route a, everything is saved), the tick average during both, and the size of the world folder before and
  after (the generated chunks are saved). With moddev: add
  `if (project.hasProperty('farGenTest')) { systemProperty 'worldrender.farGenTest', project.property('farGenTest').toString(); systemProperty 'worldrender.farGenLog', 'true' }`
  to the `clientWorld` run in `build.gradle` (not mine to edit).
- Sprite-average read time on the render thread (once per resource load).
- Bytes or runs per tile on real terrain.

## 5. Not done

- Route (c), the rough pass (reasons in 1.4).
- Server-side debounce of changed loaded chunks: `FarGenServer.capture` captures when asked. The server agent's
  hooks (chunk load, chunk save) decide when; `DirtyChunks` is there if they want quiet-time debouncing.
- Recapture of stored tiles after a resource pack change: new captures use the new colours; tiles already in the
  store keep the old ones.
- Biome tint blending: a material's tint is its own biome cell's (4 x 4 x 4 blocks), not the game's blended tint.
- Block entities and block-entity-rendered blocks (chests draw from a block entity; their colour comes from the
  particle texture or the map colour).
- No config options: every limit is a constant or a `FarGeneration.Settings` field with a default.
- No networking, as instructed.

## 6. Risks

- **R1. Light of a chunk held at `LIGHT`.** If the light engine has dropped a proto chunk's sections by the time we
  copy, generated tiles will have full sky light everywhere and no sealed caves will be found (more runs, flat
  lighting). Check the first generated tiles' light values in game. Fallback if it fails: request `FULL` (one line:
  the status and ticket distance in `FarGeneration`), at the cost of entity loading and `ChunkEvent.Load` firing.
- **R2. Negative region-ticket distance.** Arithmetically what the game does for its own tickets, and the tracker
  clamps levels, but vanilla never passes a negative distance. Not run.
- **R3. Modded world generation.** Route (b) is the game's own pipeline, so correctness is the game's. Speed is
  unknown and may be much worse with heavy world generation mods; the governor reacts only to tick time, not to
  worker-pool saturation, so player-driven chunk loading can slow while far terrain generates. Whether the game
  ranks our tickets' work behind players' chunks I did not verify. Mods that react to chunk generation events fire as
  usual; mods that generate lazily on `ChunkEvent.Load` do not see these chunks until a player arrives.
- **R4. World size.** Every chunk made by route (b) is saved by the game as a proto chunk. Not measured.
- **R5. Create / Sable.** Contraptions and Sable sub-levels are not in chunks at their drawn position, so capture
  never shows them (as with Distant Horizons). Plot chunks are skipped on the client, in `FarGenServer.capture` and in
  generation requests. `SablePlots` is reflection against Sable 2.0.6's names; if a later Sable renames them it logs
  once and stops skipping. A stationary Create contraption is absent from far terrain until it is disassembled.
- **R6. Kind of saved and loaded chunks.** Route (a) and loaded chunks are `KIND_GENERATED`. A `KIND_SEEN` tile is
  never replaced by them, so an area a client saw long ago and others have since rebuilt stays stale on that client
  until it sees it again or the server pushes a `KIND_SEEN` tile. That is the contract's rule, not a bug here, but
  the lead should know.
- **R7. Chunk-edge columns.** Buried-layer merging at a chunk's edge uses the chunk's lowest open place for the
  unknown neighbour. Beside a pit or cliff that is deeper in the next chunk than anything in this one, an edge column
  shows one material where layers would be. One column wide.
- **R8. Shape rule on mod blocks.** A mod block whose `getShape` needs its block entity throws with no world; it is
  then a full block if it occludes, else nothing. Big see-through machine blocks may vanish.
- **R9. Texture colours off-thread.** Workers call `BakedModel.getQuads` and `BlockColors.getColor`, as the game's
  meshing threads do. A mod model or colour provider that is unsafe there would already be unsafe in vanilla meshing.
- **R10. First tick in a world** reads every block sprite once on the render thread: a one-off hitch, not measured.

## 7. Technical debt

- `ChunkTiles.read` depends on the wire form of `PalettedContainer`. It is the game's network format, verified
  above, and a container that does not decode to 4,096 blocks throws (counted as a failed chunk, logged). A new
  Minecraft version must re-verify it; `ChunkTilesGameTest.everyFormOfSectionReadsTheSameAsBlockByBlock` will fail if
  it changes.
- `TileBuilder.section` still costs about 130 microseconds a chunk of the 180: one compare per block plus a call per
  change. Not optimised further; the machine was too busy to measure small gains honestly.
- `FarMaterials` never forgets materials or biomes; they are bounded by the game's registries.
- `MaterialRules.BUILT_WORDS` is a hand list.
- `FarGenServer` and `ClientFarCapture` are static singletons, like `WorldRenderClient`.
- The identities scheme (1.2) is a workaround for colours-only palettes.

## 8. Wiring

Nothing below is done; I did not edit `WorldRenderClient`, the entry classes or the server agent's files.

**Client (lead), in `WorldRenderClient.install`:**

```java
// sinks: the client's store for this world, or null to capture nothing here (far terrain off, or singleplayer where
// the integrated server captures). Called every client tick on the main thread: a look-up only.
ClientFarCapture.install(level -> /* FarStore of this client world, or null */);
```

and in `WorldRenderClient.sectionChanged(int, int, int)`, as its first line (it runs on the main thread, from the
existing `ViewAreaMixin`):

```java
ClientFarCapture.sectionChanged(sectionX, sectionY, sectionZ);
```

`ClientFarCapture.stats()` gives the capture costs for the overlay. For tiles received from a server with their
identities: `ClientFarCapture.recolour(tile, identities)` (any thread) before the tile goes into the client's store.

**Server side (server agent or lead), in the common entry point, once at mod construction:**

```java
// dedicated server
FarMaterials serverMaterials = new FarMaterials(MapColours.INSTANCE);
FarGenServer.install(FarServer::store, () -> serverMaterials);
// client (singleplayer and LAN host): from a client-only class, so a dedicated server never loads ClientFarCapture
FarGenServer.install(FarServer::store, ClientFarCapture::materials);

FarServer.chunkCapture((level, chunk, sink) -> FarGenServer.capture(level, chunk, sink));
FarServer.generationDriver(new FarGenerationDriver() {
	public boolean request(ResourceKey<Level> dimension, int chunkX, int chunkZ) { return FarGenServer.request(dimension, chunkX, chunkZ); }
	public int pending() { return FarGenServer.pending(); }
});
FarGenDev.install();   // optional: does nothing without -Dworldrender.farGenTest
```

- `FarGenServer.install` registers `ServerStartedEvent`, `ServerTickEvent.Pre/Post`, `ServerStoppingEvent` itself.
- `FarGenServer.capture` is for the **server thread**, returns false when it did nothing (workers full, light not
  ready, a Sable plot, or materials not ready yet); the caller decides whether to offer the chunk again.
- `FarGenServer.request` and `pending` are safe from any thread. `request` returns false for a chunk already waiting
  or in work, as well as when full.
- In singleplayer with `ClientFarCapture::materials`, nothing is generated or captured server-side until the client
  has ticked once in the world (so that no tile is made with map colours). For that the lead must have called
  `ClientFarCapture.install`, even with a `sinks` that returns null.
- In singleplayer decide one capturer of loaded chunks: either the client (`sinks` returns the store) or the server
  hooks; both would capture every chunk twice into the same store.
- If the server agent wants identities to send beside freshly made tiles, use `FarGeneration` and `ChunkCapture`
  directly (`ChunkCapture.capture(level, chunk, kind, Taker)`, `FarGeneration.Output.take` both carry them);
  `FarGenServer` drops them because a `FarStore` cannot hold them.

## 9. Addendum, 2026-11-29: the rough pass (route c), built after the first run in the game

Asked for by the lead after the owner saw route (b) alone fill far terrain far too slowly. Time-boxed; what is
unfinished is listed plainly at the end. **Not run in the game by me.** Unit-tested against the game's real overworld
terrain noise, which is where the rates below come from.

### 9.1 What was built

- `gen/RoughPass`: for a chunk, a `KIND_ROUGH` level-0 tile made on a worker from the world's terrain noise. It does
  not use the game's chunk system and does nothing on the server thread.
- `FarGeneration`: a chunk that is loaded or usably saved is captured as before. A chunk that is not gets its rough
  tile at once (its request is then answered), and is put in a line of up to 65,536 chunks for the game to generate
  for real (route b) under the governor as before; the real tile replaces the rough one by `FarTile.replaces`.
  New setting `Settings.rough` (default on). `Settings.generate` (already there, default on) is the switch for
  real-chunk refinement: off means rough tiles stay rough and the world's save does not grow. Saved-chunk reads in
  flight raised from 8 to 512, since they cost the server thread nothing.
- Rough tiles are made on their own pool: half the machine's threads, priority below normal, at most 1,024 waiting
  before the server thread stops looking for more work.
- `integration/far/FarFrontier` (the lead's): only its two limits raised, 64 to 2,048 pending and 512 to 4,096 chunks
  looked at a tick.
- The `-Dworldrender.farGenLog=true` line now reads: `... N rough waiting to be made real, made N rough + N loaded +
  N saved + N generated, ... rough X a second, real Y a second, tick Z ms`.

### 9.2 How the height is found

The generator works terrain out at the corners of cells 4 blocks wide and 8 high. `RoughPass` asks the same function
(`RandomState.router().finalDensity()`) at 3 by 3 columns a chunk, 8 blocks apart: first the game's own cheap surface
estimate (`initialDensityWithoutJaggedness` over 0.390625, as `NoiseChunk.computePreliminarySurfaceLevel`,
`MC\world\level\levelgen\NoiseChunk.java:200-211`), then the final density at a few heights round it, and the ground
is put where the density crosses zero. Columns between take their height from the four round them. One biome is
asked per sampled column (`BiomeSource.getNoiseBiome` with `RandomState.sampler()`).

### 9.3 Thread safety: what I can say and what I cannot

Shown by the sources:

- The game itself runs this noise on its worker pool, several chunks at once, against the one shared `RandomState`:
  `NoiseBasedChunkGenerator.createBiomes` and `fillFromNoise` both run on `Util.backgroundExecutor()`
  (`MC\world\level\levelgen\NoiseBasedChunkGenerator.java:78-81` and `:329-350`). What each task owns is its
  `NoiseChunk`; what they share is the `RandomState` and the generator's settings.
- `RandomState` builds its router and climate sampler once, in its constructor, and its two tables of noises made on
  demand are `ConcurrentHashMap`s (`MC\world\level\levelgen\RandomState.java:40-41, 101, 118-135`).
- The game computes a router function at single points itself, on workers:
  `NoiseChunk.computePreliminarySurfaceLevel` (`NoiseChunk.java:200-211`).
- The biome search keeps its last answer in a `ThreadLocal` (`MC\world\level\biome\Climate.java:254`), and `Biome`'s
  temperature cache is a `ThreadLocal` (`MC\world\level\biome\Biome.java:69`): both written for many threads.
- `iterateNoiseColumn` (behind `getBaseHeight`/`getBaseColumn`) makes a new `NoiseChunk` for each call
  (`NoiseBasedChunkGenerator.java`, about line 189). I do not call it for tiles: it works a whole column through the
  generator a block at a time, which is the slow way.
- Tested: `RoughPassGameTest.manyThreadsGiveWhatOneGives` makes 400 chunks on one thread and the same 400 three
  times over on 8 threads at once, and every tile is identical.

Not shown:

- I did not read every density function class to confirm each is free of shared changing state when computed
  outside a `NoiseChunk`. In the `RandomState`'s router the cache markers are not yet replaced by a `NoiseChunk`'s
  caches (that replacement is `NoiseChunk.wrap`, `NoiseChunk.java:350-374`); I take them to be pass-throughs there
  and did not open their class. The test above is evidence for the game's own overworld, not proof.
- Nothing can be said for a mod that adds its own density function type with state, or its own `BiomeSource`. Data
  pack terrain (Terralith, Tectonic and the like) uses the game's classes and is covered by the above.
- A generator that is not a `NoiseBasedChunkGenerator` (flat worlds, mod generators with their own class), a
  dimension with a ceiling, and a dimension with no sky get **no rough pass**: `RoughPass.of` answers null and those
  dimensions fill by routes (a) and (b) only, as before. The general `ChunkGenerator.getBaseHeight` route was not
  built: its thread safety on a mod's generator is unknown.

### 9.4 What the rough pass gets wrong

- No trees, plants, structures, caves, overhangs, ores, or lakes and rivers above sea level. Water is always at sea
  level.
- Surface blocks are a guess with no surface rules run: gravel under water more than 6 deep, sand from there to one
  block above sea level, snow where the biome is cold enough at that height, **grass in the biome's colour everywhere
  else**, stone underneath. Deserts, badlands, stony peaks and mushroom fields are green until the real chunk
  arrives. This is the first thing to improve (biome tags, or learning each biome's top block from real tiles as
  they are captured); cut for time.
- Heights come from the terrain function only at the sampled columns, with a straight fill-in over 8 blocks between,
  so small bumps are smoothed and the real chunk will shift the ground a little when it replaces the rough one.
- One biome per 8 blocks, so biome borders are blocky.

### 9.5 Measured

In `RoughPassGameTest` (the game's built-in overworld noise settings, a fixed seed, no world running, the same busy
machine as before):

| What | Figure |
|---|---|
| Height at 400 cell corners spread over 20,000 blocks, against `generator.getBaseHeight(..., OCEAN_FLOOR_WG, ...)` | mean error 0.71 blocks; 392 of 400 within 2; worst 30 |
| Rough tiles, one thread, 3 by 3 samples a chunk | 727 to 755 a second |
| Rough tiles, 16 threads | 7,550 to 7,970 a second |
| The same with 5 by 5 samples (first version) | 259 a second on one thread, 3,025 on 16 |
| Capture benchmark of section 4, run again now | 141 microseconds build, 2.8 copy |

Not measured: any of it in the game. The height check is at sampled columns only; the error of the fill-in between
them was not measured. Expected limits in the game, not measurements: the server thread hands out work inside its
1.5 ms a tick (a store look-up, a loaded-chunk look-up and a saved-chunk read each), which I guess allows a few
hundred chunks a tick; the store must take tiles at that rate; and the rough workers share the machine with the
game's own world generation once refinement starts.

**To measure:** run the singleplayer world with `-Dworldrender.farGenLog=true` and read, every ten seconds, "rough X a
second, real Y a second, tick Z ms", and whether "Can't keep up" appears. To see the rough pass alone, set
`generate` false in `FarGeneration.Settings.defaults()` (there is no config entry for it yet).

### 9.6 Unfinished, plainly

- **Rough tiles from an earlier session are not refined.** Refinement is queued when the rough tile is made. After a
  restart the store has the rough tile, `FarFrontier` sees a tile and asks for nothing, so that chunk stays rough
  until a player loads it. Fixing it needs the frontier (or the store) to tell a rough tile from a real one;
  `FarStore.has` cannot.
- The refinement line is first in, first out, not re-sorted nearest first when the player moves.
- Coarser tiles made directly for far rings: not built. Level 0 only.
- No surface detail beyond the guess in 9.4.
- `Settings.generate` and `Settings.rough` are code defaults, not config entries.
- Handing out work is still on the server thread (inside the tick budget); only making the tiles is off it.
- Tests: `RoughPassGameTest` (4). The changed paths in `FarGeneration` have no test of their own; they need a server.
- Whole suite after these changes: passes (`./gradlew test`, exit 0, results sent to a separate folder as before).
- Sections 1.4 and 5 above say route (c) was not built; this addendum replaces that.

## 10. Addendum, 2026-11-29 afternoon: making rough ground real, quickly

The owner's world stayed treeless: rough tiles filled in seconds and real chunks replaced them at 1 to 2 a second, or
not at all after a restart. Three causes, found by measuring in a copy of that world (`-PfarGenLog`), in this order.

| Step | Real chunks a second | Server |
|---|---|---|
| As it was, after a restart | 0 | idle: every chunk in reach "had a tile", rough or not |
| Rough tiles asked for again (`FarStore.kind`, `FarFrontier`) | 2 to 4 | a tick overran for every pair of chunks |
| Patches of 8 by 8 chunks, tickets kept 100 ticks | 16 to 19 | 6 to 10 overruns in 10 s, longest tick 200 to 650 ms |
| Chunks asked for without the server thread waiting | 30 to 110 | no "Can't keep up", longest tick 89 ms |
| Throttle retuned (pause 10 ticks, overrun at 75 ms) | about 60, steady | no "Can't keep up", longest tick about 110 ms |

- **Rough tiles are refined, also from earlier sessions.** `FarStore.kind(key)` says what kind of tile is held without
  loading it; the frontier asks for chunks whose tile is rough as well as chunks with none; generation gives such a
  chunk no second rough tile and never puts one in line twice (`refining`). A chunk a player loads replaces a rough
  tile too (`FarServer.onChunkLoaded` used to skip it).
- **The server thread waited for every chunk.** `ServerChunkCache.getChunkFuture`, called on the server thread, does
  not return until the chunk is made (`managedBlock(completablefuture::isDone)`). Section 1.4 says the future "is
  polled in our tick"; it was, after the wait. Found by sampling the server thread's stack 60 times: of the 12 samples
  that were not idle, most were inside that wait. It is now asked from another thread, which is the branch of that
  method that does not wait.
- **Nearest patch first.** The line of chunks to be made real is sorted every 100 ticks by the distance of each
  chunk's 8 by 8 patch from the nearest player, so chunks made together share the neighbours the game needs round
  them, and what is made first follows the player.
- Trial switches, dev only: `-PfarHoldOff`, `-PfarOverrun`, `-PfarMost`, `-PfarLinger`.

Not done: `FarServing` (players on a dedicated server) still asks `has`, so a rough tile from an earlier session is
not refined for remote players until someone loads the chunk. C2ME was not tried: the bottleneck it would have
relieved turned out to be our own wait. Stopping at an earlier chunk status was not tried either. The rate was
measured with one player standing still; in flight it was not measured.
