# Replacing Distant Horizons entirely, including its server part

Research for the project owner, 2026-11-29. Nothing was built or run for this document. It asks what it would take for Aetheris (or a companion mod) to own the whole far-terrain pipeline: collecting level-of-detail data, storing it, generating terrain nobody has visited, and supplying it from a server to clients.

**Short answer.** A full replacement is feasible and legally clean, but it is a second product of about the same size as the renderer work done so far: roughly 20 to 30 weeks of focused work, with one part (generating unvisited terrain off the game's own chunk pipeline) that is fragile by nature and that Distant Horizons itself has never made fully reliable with modded world generation. Most of the player-visible gain comes from the first third of that work. The recommendation is a staged path: keep Distant Horizons as a source now, build the engine's own store and seen-chunk capture next (it is needed anyway), add a server part that serves stored data, and only then decide on generation with measurements in hand. See sections 6 and 7.

## 0. How to read this

Sources and how they are cited:

| Prefix | Root |
|---|---|
| `DH/` | `…/scratchpad/analysis/distanthorizons/com/seibel/distanthorizons/` (decompiled Distant Horizons 3.3.3; `_neoforge` files are the NeoForge variants) |
| `DHROOT/` | `…/scratchpad/analysis/distanthorizons/` |
| `MC/` | `…/scratchpad/analysis/minecraft-neoforge/net/minecraft/` (1.21.1) |
| `NF/` | `…/scratchpad/analysis/minecraft-neoforge/net/neoforged/neoforge/` |
| `WR/` | this repository |
| [13] | `docs/architecture/06b-far-terrain-from-distant-horizons.md` (numbered 13 when this was written) |

Line numbers are from the decompiled files. Every claim carries one of these marks:

| Mark | Meaning |
|---|---|
| **V** | Verified: I opened the cited file and read it |
| **VD** | Read from the cited file by a delegated reader working under the same rule (cite or say "not found"). I did not re-open these lines. Treat as verified with slightly less confidence |
| **W** | From the web; the URL is given. Not checked against code |
| **I** | Inferred from what was read |
| **U** | Unknown; listed again in section 8 |

"DH" below means Distant Horizons.

---

## 1. How Distant Horizons works, as it bears on replacing it

### 1.1 Data model

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 1 | The unit of storage is a **section** of 64×64 columns. A leaf section (section detail 6) has one column per block, so it covers 64×64 blocks, which is 4×4 chunks. Each coarser level doubles the column width. Sections exist from detail 6 up to a root at 14; down-sampling stops at data detail 12 (columns 4,096 blocks wide) | V | `DH/core/dataObjects/fullData/sources/FullDataSourceV2.java:44-45`; `DH/core/file/fullDatafile/V2/FullDataSourceProviderV2.java:42-43`; `DH/core/file/fullDatafile/V2/FullDataUpdatePropagatorV2.java:44`; `DH/core/pos/DhSectionPos.java:11-25` |
| 2 | A section position is one packed `long`: detail level, X and Z (28 bits each) | V | `DhSectionPos.java:15-25` |
| 3 | A column is a list of vertical runs ("data points"), top first. Each is one 64-bit value: a 32-bit id, a 12-bit height, a 12-bit bottom Y relative to the world floor, 4 bits of sky light, 4 bits of block light | V | `DH/core/util/FullDataPointUtil.java:10-37` |
| 4 | The id indexes a per-section table of (biome, block state) pairs. Entries are stored as text: `namespace:path_STATE_{property:value}…` for the block state, joined to the biome name with `_DH-BSW_` | V | `DH/core/dataObjects/fullData/FullDataPointIdMap.java:31`, `:81`, `:135-141`; `DH/common/wrappers/block/BlockStateWrapper_neoforge.java:650-663`, `:766-780` |
| 5 | A chunk becomes columns by walking each of its 256 block columns from the top down and starting a new run whenever the block state or biome changes. Air runs are kept (light needs them). Light is read one block above each run | V | `DH/core/dataObjects/transformers/LodDataBuilder.java:35-150` |
| 6 | A lossy option, on by default (`VISUALLY_EQUAL`), merges runs that look the same. The other mode is `MERGE_SAME_BLOCKS` | V for the enum; VD/W for the default | `DH/api/enums/config/EDhApiWorldCompressionMode.java`; default per DH's Config.java on GitLab (W, URL in 1.7) |
| 7 | A coarser section is made from four finer ones: each 2×2 group of columns is merged into one by collecting every Y at which any of the four changes, then choosing the most common id in each slice | V | `FullDataSourceV2.java:350-470`, `:611-668` |
| 8 | Each column also records which generation step produced it (`EMPTY` … `LIGHT`, `DOWN_SAMPLED`), which is how DH knows a column is only a rough guess and should be regenerated properly later | V | `FullDataSourceV2.java:409-421`, `:690-693`; `LodDataBuilder.java:146` |
| 9 | Coarse data is also pushed **down** into finer sections (`applyToChildren`), so a block-detail query over ground that was only generated coarsely still returns columns. This settles fact 66 of [13] and agrees with the measurement recorded there | V | `FullDataSourceV2.java:670-700`; `DHROOT/sqlScripts/0080-sqlite-addApplyToChildrenColumn.sql`; `FullDataUpdatePropagatorV2.java:233-236` |

### 1.2 Gathering data from loaded chunks

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 10 | On NeoForge DH listens to `ChunkEvent.Load`, and has a mixin at the end of chunk saving in `ChunkMap.save`. There is no per-block hook on the server | V / VD | `DH/neoforge/NeoforgeServerProxy.java:72-77`; `DHROOT/DistantHorizons.neoforge.mixins.json` (`server.MixinChunkMap`); `DH/common/commonMixins/MixinChunkMapCommon_neoforge.java:14-32` (VD) |
| 11 | On a client joined to a dedicated server it also re-reads a chunk when the player left- or right-clicks a block in it | V | `DH/neoforge/NeoforgeClientProxy.java:47-88` |
| 12 | Chunk updates are queued and de-duplicated per chunk, debounced (250 ms, 50 ms tick), then skipped if a hash of the chunk's blocks and biomes equals the hash stored for that chunk | V / VD | `DH/core/api/internal/SharedApi.java:109-158`; `DH/core/api/internal/chunkUpdating/ChunkUpdateQueueManager.java:172-177`, `:219-220`; timings `:38-39` (VD) |
| 13 | The built section is merged into the stored one, held in a one-second "delayed save" cache, written, and flagged so the parents are rebuilt | V | `DH/core/level/AbstractDhLevel.java:41`, `:84-102`, `:127-173`; `LodDataBuilder.java:44` |
| 14 | A background loop every 250 ms asks the database for sections flagged "apply to parent" or "apply to children" nearest the player and processes a few per thread | V | `FullDataUpdatePropagatorV2.java:42-43`, `:67-70`, `:92-95`, `:233-236` |
| 15 | DH does not use the game's light for LODs. It bakes its own block light per chunk before building | VD | `DH/common/wrappers/worldGeneration/DhChunkGenerator_neoforge.java:387`; assertion at `LodDataBuilder.java:36` (V) |

### 1.3 Storage on disk

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 16 | One SQLite file per dimension, `DistantHorizons.sqlite`, opened through a copy of the SQLite JDBC driver bundled inside DH under its own name (`jdbc:dh_sqlite`). Write-ahead logging, `synchronous = NORMAL` | V | `FullDataSourceProviderV2.java:60`; `DH/core/file/structure/ISaveStructure.java:7`; `DHROOT/sqlScripts/0031-sqlite-useSqliteWalJournaling.sql`; `DHROOT/dh_sqlite/` |
| 17 | Singleplayer and servers: the file lives in the dimension's own `data` folder inside the world save | V | `DH/common/wrappers/world/ServerLevelWrapper_neoforge.java:54-56`; `DH/core/file/structure/LocalSaveStructure.java:18-33` |
| 18 | Multiplayer clients: `Distant_Horizons_server_data/<server key or server name>/<level key>/` in the game folder | VD | `DH/core/file/structure/ClientOnlySaveStructure.java:31-58`, `:100-147` |
| 19 | Table `FullData`: primary key (detail level, X, Z); a checksum; blobs for the data, four edge strips (a copy of each border row, so a neighbour's mesh can be built without loading the whole section), the per-column generation step, the per-column compression mode and the id table; format version; compression mode; "apply to parent/children" flags; two timestamps | V | `DHROOT/sqlScripts/0020-…sql`, `0080-…sql`, `0090-…sql` |
| 20 | Other tables: `ChunkHash` (one row per chunk, for fact 12) and `BeaconBeam` | V | `DHROOT/sqlScripts/0060-…sql`, `0070-…sql` |
| 21 | Blob encoding: column lengths as varints; then per run an id with two flag bits (has light, breaks the expected Y sequence); then heights; then Y corrections only where flagged; then light bytes only where non-zero; the whole stream compressed. Default compressor Zstandard block mode (LZ4, LZMA2 and none also exist) | V for the layout; VD for the default | `DH/core/sql/dto/FullDataSourceV2DTO.java:267-388`; `DH/core/config/Config.java:1019-1020` (VD) |
| 22 | **Size per area: no figure found in the code or official documents.** Anecdotes only: "1 GB easily reached"; release notes claim 2.4.0 cut new databases by about 40% | W / U | https://www.answeroverflow.com/m/1315052794167820429 ; https://modrinth.com/mod/distanthorizons/version/2.4.0-b-1.20.1 |

### 1.4 Generating terrain nobody has visited

This is the hard part of DH and the part a replacement should think longest about.

**Two generators, used together by default.**

| # | Fact | Mark | Evidence |
|---|---|---|---|
| 23 | Generator modes: `PRE_EXISTING_ONLY` (only read chunks already saved), `SURFACE`, `FEATURES` (default), `INTERNAL_SERVER`. A separate "plan" setting, default `SURFACE_THEN_CHUNKS`, runs a cheap rough pass first and real chunks afterwards | VD | `DH/api/enums/worldGeneration/EDhApiDistantGeneratorMode.java:6-10`; `DH/core/config/Config.java:1167-1169`, `:1184-1186`; `DH/api/enums/worldGeneration/EDhApiGeneratorPlan.java:4-7` |
| 24 | **Rough pass.** No chunks at all. For every second column it finds the ground height by evaluating the world's density function directly (`randomState.router().finalDensity().compute(…) > 0`, stepping down 8 blocks at a time then bisecting), takes the biome from `BiomeSource.getNoiseBiome`, and paints the column with that biome's most common surface block (learned once from one real 4×4-chunk generation and cached). It adds water at sea level and snow or ice in cold biomes. Used for sections coarser than block detail | VD | `DH/common/wrappers/worldGeneration/DhRoughSurfaceGenerator_neoforge.java:88-96`, `:142-189`, `:254-289`, `:359-360`, `:411-438`; `MC/world/level/biome/BiomeSource.java:165`; `DH/core/generation/DhWorldGenerator.java:57-59`, `:104-112` |
| 25 | The rough pass only works where the terrain is described by the vanilla noise router and sea level. DH's own config recommends turning it off (`CHUNKS_ONLY`) for custom worlds | VD | `Config.java:1178-1179` |
| 26 | **Real-chunk pass (`FEATURES`).** DH does not use the game's chunk pipeline. It makes empty `ProtoChunk`s and calls the generator's steps by hand, in order: `createStructures`, `createReferences`, `createBiomes`, `fillFromNoise`, `buildSurface`, `applyBiomeDecoration`. Carvers are not run. Vanilla light is not run | VD | `DhChunkGenerator_neoforge.java:320-369`; `DH/common/wrappers/worldGeneration/step/*.java`; Minecraft methods at `MC/world/level/chunk/ChunkGenerator.java:119`, `:321`, `:425`, `:466`, `:571`, `:606` |
| 27 | A batch is one leaf section (4×4 chunks). Generated chunks are converted to LOD data and thrown away. Nothing is written to the world's region files | VD | `DhWorldGenerator.java:88-89`, `:153-157`; `DH/core/generation/tasks/DataSourceRetrievalTask.java:16-17` |
| 28 | Already-saved chunks are read straight from region files, bypassing chunk loading: DH peeks into the game's private region-file cache or opens its own `RegionFile`, reads the NBT and parses block states and biomes by hand. No data fixer is applied and the chunk's status tag is not checked | VD | `DH/common/wrappers/worldGeneration/chunkFileHandling/ChunkFileReader_neoforge.java:103-154`; `RegionFileStorageExternalCache_neoforge.java:34-103`; `ChunkCompoundTagParser_neoforge.java:57-114` |

**How it runs off the server thread, and what that costs in fragility.**

| # | Trick | Mark | Evidence |
|---|---|---|---|
| 29 | A subclass of `WorldGenRegion` built around a fake chunk cache and a fake generation step. It overrides chunk lookup, block writes, entity adds (ignored), ticks (ignored) and block entities (spawners only) | VD | `DH/common/wrappers/worldGeneration/mimicObject/DhLitWorldGenRegion_neoforge.java:48-232` |
| 30 | A do-nothing light engine, a substitute `StructureManager`, and a per-thread `StructureCheck` | VD | `mimicObject/DummyLightEngine_neoforge.java`; `WorldGenStructFeatManager_neoforge.java:41-88`; `params/ThreadWorldGenParams_neoforge.java:9-41` |
| 31 | A mixin makes `Util.backgroundExecutor()` return a run-on-this-thread executor while on a DH thread, so world-gen code that hands work to the background pool runs inline instead | VD | `DH/neoforge/mixins/server/MixinUtilBackgroundThread.java:15-42` |
| 32 | **One global lock around all structure starts**, not released in a `finally` | VD | `step/StepStructureStart_neoforge.java:18`, `:38`, `:67` |
| 33 | No border chunks are generated around a batch. Neighbours a feature reaches into are empty throw-away chunks, so trees and structures can be cut at batch edges | VD (the cut-off is I) | `DhChunkGenerator_neoforge.java:197-222`, `:488` |
| 34 | A feature that throws is caught and logged once; DH's own comment says concurrency errors from mod features "cannot be resolved from DH's end". More than 20 failures in a row switches generation off | VD | `step/StepFeatures_neoforge.java:48-66`; `DH/common/wrappers/worldGeneration/ChunkGenEvent_neoforge.java:75-76`, `:130-158` |
| 35 | Any generator that is not the vanilla noise, flat or debug generator logs "Distant Generation May Fail" | VD | `DhChunkGenerator_neoforge.java:103-113` |
| 36 | Access transformers open private vanilla fields (region cache, IO worker, distance manager, main-thread executor) | VD | `DHROOT/META-INF/accesstransformer.cfg` |

**`INTERNAL_SERVER` mode: the safe, slow way.** DH asks the real server for the chunk: on the server thread it adds a chunk ticket, runs ticket updates, and schedules the chunk to `ChunkStatus.FULL`, then releases the ticket. These are real chunks, generated by the game's own pipeline with every mod's hooks intact, and they end up saved in the world's region files. (VD: `DH/common/wrappers/worldGeneration/DhInternalServerGenerator_neoforge.java:182-229`; `MC/server/level/DistanceManager.java:182`, `:186`; `MC/server/level/GenerationChunkHolder.java:42`; `Config.java:1193-1194`.) DH's config calls it the most compatible mode and warns it can lag the server and grows the world (W: Config.java on GitLab, URL in 1.7).

**Queue and throttles.** Nearest first with a bias to coarse sections; at most threads + 1 in flight; waiting queue capped at 20 × threads; default threads = half the cores. Generation pauses when the player moves fast, when the LOD build queue is long, or when the server tick is unhealthy. No timeouts. (VD: `DH/core/generation/queues/WorldGenerationQueue.java:165-185`; `DH/core/file/fullDatafile/GeneratedFullDataSourceProvider.java:120-190`; `DH/core/util/threading/ThreadPoolUtil.java:111-152`; `Config.java:1144-1162`, `:1198-1201`.)

**Cost.** No chunks-per-second figure exists in the code or the official documents (U). DH measures its own rate at run time as a rolling average (VD: `DH/core/generation/queues/AbstractLodRequestState.java:99-113`). Community reports of trouble: errors with C2ME and Noisium, heavy tick spikes with Terralith, incompatibility with The Lost Cities, out-of-memory with Chunky and Big Globe (W: https://www.answeroverflow.com/m/1355866727275036753 ; https://www.answeroverflow.com/m/1364779196689420339 ; https://gitlab.com/distant-horizons-team/distant-horizons/-/work_items/693 ; https://answeroverflow.com/m/1290034902628307025 ).

### 1.5 Updates when blocks change

There is no block-level tracking. A change reaches the LODs when its chunk is next loaded or saved (facts 10 to 13), then travels up the tree in the background (fact 14). On the client the public `DhApiChunkModifiedEvent` fires after the save; nothing public fires when generated or server-sent data arrives ([13] facts 41 to 43).

### 1.6 The server side

DH's server part is the same jar, with the same core running on the server (VD: `DH/neoforge/NeoforgeMain.java:39-58`). It keeps its own DH database in the world save (fact 17), builds LODs from server chunks, generates far terrain on request, and talks to DH clients over one custom channel. Server support arrived in 2.3.0 (W: https://modrinth.com/mod/distanthorizons/version/2.3.0-b-1.21.1).

**Transport** (all VD):

| Item | Value | Evidence |
|---|---|---|
| Channel | `distant_horizons:msg`, one payload type both ways | `DH/common/AbstractPluginPacketSender_neoforge.java:22` |
| Registration | `RegisterPayloadHandlersEvent`, `registrar("1").optional()`, `playBidirectional`, sent with `PacketDistributor` | `DH/neoforge/NeoforgePluginPacketSender.java:25-50` |
| Framing | 16-bit protocol version (the literal 16), 16-bit message id, body. Request/response messages carry an int request id | `AbstractPluginPacketSender_neoforge.java:48-77`; `DH/core/network/messages/AbstractTrackableMessage.java:44-60` |
| Documentation | None published; a developer who asked was pointed at the plugin's source | W: https://www.answeroverflow.com/m/1369811985322999809 |

**Messages** (VD: `DH/core/network/messages/MessageRegistry.java:27-47` and the message classes):

| Message | Direction | Purpose |
|---|---|---|
| Session config | both | Negotiate limits: each numeric limit is the smaller of the two sides', each switch is the AND |
| Request level init / Level init | C→S / S→C | The server names the world and dimension ("level key") so the client picks the right local database, and sends its clock |
| Full data source request | C→S | "Send me this section." With no timestamp: generate if missing. With a timestamp: only if yours is newer |
| Full data split | S→C | A slice of a compressed section, at most 1,048,000 bytes |
| Full data source response | S→C | Completes a request; refers to the slices by buffer id |
| Full data partial update | S→C | A section changed; here is the new one (real-time update) |
| Cancel, Exception, Close reason | | Cancel a request; report rate-limited, out of range, rejected, "section too coarse, split it" |

**Sequence** (VD):

1. Player joins. The server creates per-player state and sends nothing unprompted (`DH/neoforge/NeoforgeServerProxy.java:79-82` (V); `DH/core/multiplayer/server/ServerPlayerStateManager.java:32-56`).
2. The client sends its config; the server answers with the merged one (`DH/core/world/DhClientWorld.java:45-46`; `DH/core/multiplayer/server/ServerPlayerState.java:58-89`).
3. Per dimension the client asks for the level key, waits up to one second, and otherwise falls back to an id made from the hashed seed and the dimension name (`DhClientWorld.java:107-135`; `DH/common/wrappers/world/ClientLevelWrapper_neoforge.java:274-276` (V)).
4. The client's quad tree, as the player moves, asks for missing sections nearest first, limited to N in flight and N per second (`DH/core/generation/queues/RemoteWorldRetrievalQueue.java:54-66`; `DH/core/multiplayer/client/AbstractFullDataNetworkRequestQueue.java:104-150`).
5. The server sends stored data if it is complete, otherwise queues generation with its own generator, stores the result in its own database and then sends it (`DH/core/multiplayer/server/FullDataSourceRequestHandler.java:123-216`; `DH/core/level/ServerLevelModule.java:44-52`).
6. The payload is the same compressed blob set as the database row (fact 19), sliced, paced every 50 ms to the bandwidth limit (`DH/core/multiplayer/fullData/FullDataPayloadSender.java:17`, `:41-70`).
7. The client reassembles (30-second expiry), decodes, writes to its local database, and its normal update path redraws (`DH/core/multiplayer/fullData/FullDataPayloadReceiver.java:18-52`; `AbstractFullDataNetworkRequestQueue.java:163-184`; the database write is I).
8. **Sync on login**: the first time the client touches a section it already has (at most once per 20 minutes per section) it sends the section's local timestamp; the server replies with the whole section if its copy is newer, or an empty reply. Timestamps only, no checksum (`DH/core/file/fullDatafile/RemoteFullDataSourceProvider.java:28`, `:54-76`; `FullDataSourceRequestHandler.java:54-118`).
9. **Real-time updates**: when the server saves a changed leaf section it sends that whole section to every ready player in the same dimension within the update radius (`DH/core/level/AbstractDhServerLevel.java:171-199`). With real-time updates on, the client builds LODs from its own chunks only once per chunk per ten minutes (`DH/core/level/DhClientLevel.java:57`, `:239-243` (V for the latter)).

**Limits and their defaults** (VD: `Config.java:1247-1345`; `ServerPlayerState.java:98-108`; `AbstractDhServerLevel.java:100-134`):

| Limit | Default | Enforced by |
|---|---|---|
| Generation requests per player | 20 a second and 20 in flight | both sides |
| Sync-on-login requests | 50 a second | both sides |
| Maximum request distance from the player | 4,096 chunks | both sides |
| Optional generation bounds (centre and radius) | off | both sides |
| Real-time update radius | 256 chunks | server |
| Bandwidth per player | 500 KB/s | server sender |
| Global bandwidth | unlimited | server |

**Security as found** (VD): no authentication beyond the game connection. Requests are checked for distance from the player's X/Z, bounds, rate, and that the named level is loaded. The level check compares only the name in the message, so a player can request another loaded dimension measured against their current position (`AbstractDhServerLevel.java:144-155`; `DH/core/world/AbstractDhServerWorld.java:40-45`). A replacement should check the player's actual dimension.

**Singleplayer and LAN.** The integrated server runs the same server code; the host bypasses the network; LAN guests are served like dedicated-server clients (VD: `DH/core/api/internal/ServerApi.java:24-27`; `DH/core/api/internal/ClientApi.java:156-158`).

**Paper/Spigot.** Nothing in the DH mod jar is a Bukkit plugin (VD: no `plugin.yml`, no Bukkit classes in `DHROOT/`). Support comes from a **separate plugin**, "Distant Horizons Support", now hosted in the DH team's GitLab group, licence GPL-3.0-only, with its own LOD builders written against the Bukkit API and speaking DH's protocol (W: https://modrinth.com/plugin/distant-horizons-support ; https://gitlab.com/distant-horizons-team/distant-horizons-server-plugin/ ).

### 1.7 Licence

- DH is LGPL-3.0 (W: https://modrinth.com/mod/distanthorizons/version/2.3.0-b-1.21.1 ; file headers at https://gitlab.com/distant-horizons-team/distant-horizons-core/-/raw/main/api/src/main/java/com/seibel/distanthorizons/api/DhApi.java ). The jar ships both the GPL and LGPL texts because LGPL-3 is written as additions to GPL-3 (V: `DHROOT/LICENSE.txt`, `DHROOT/LICENSE.LESSER.txt`).
- Aetheris is MIT (V: `WR/gradle.properties:17`).
- What follows is a plain reading, not legal advice (I):
  - **Using DH's API from Aetheris** (the current plan) is what the LGPL is for. No effect on Aetheris's licence.
  - **Copying or translating DH code** into Aetheris would make those parts a derived work that must stay LGPL. Do not do it. That includes pasting from the decompiled tree used for this research.
  - **Reimplementing ideas** (columns of runs, quad tree of sections, timestamps for sync) is not restricted. Write from this document's descriptions, not from the code, and keep our own format different where that is natural anyway (section 2.1).
  - **Reading DH's database** or **speaking DH's protocol** for interoperability is not copying, provided the reader or codec is written independently.
  - **The Bukkit plugin is GPL-3.0-only**, stricter than DH itself. Nothing from it may be copied into an MIT mod.
- DH's server config source used above for defaults and descriptions: https://gitlab.com/distant-horizons-team/distant-horizons-core/-/raw/main/core/src/main/java/com/seibel/distanthorizons/core/config/Config.java (W; current main branch, may differ from 3.3.3).

### 1.8 What other projects prove

| Project | What it does | Licence | What it proves for us | Source (W) |
|---|---|---|---|---|
| **Voxy** | Client-only LOD renderer, Fabric, OpenGL 4.6. LODs from explored chunks or a world import. No generation, no server part. Compute-shader hierarchical traversal with frustum and depth-pyramid culling, then multi-draw indirect. Storage reported as RocksDB (unconfirmed against source) | All rights reserved | A seen-chunks-only design is a real, popular product. A GPU-driven far renderer of the kind [13] plans is proven. No code can be reused | https://modrinth.com/mod/voxy ; https://github.com/MCRcortex/voxy |
| **VoxyServer** | Fabric server mod: voxelises chunks on the server, streams sections to Voxy clients in a spiral, pushes changed sections | Listed inconsistently (LGPL-3 / GPL-3) | A third party built a server feed for an LOD client alone | https://modrinth.com/mod/voxyserver |
| **LoD Server Support** | One server project for Fabric, NeoForge, Paper, Folia. Serves Voxy clients, experimental DH 3.3.x clients, fills map mods. Includes 1.21.1 | MIT | A server that is independent of both client mods is feasible, on NeoForge 1.21.1, and can speak more than one protocol | https://modrinth.com/mod/lod-server-support |
| **Bobby** | Client-only: saves every chunk received and shows them as real chunks beyond the server's view distance | LGPL-3 | The simplest seen-chunks cache is useful on vanilla servers. Full chunks do not scale to LOD distances | https://github.com/Johni0702/bobby |
| **BetterView** | Paper plugin / Fabric mod: server sends real vanilla chunks beyond view distance, read from disk asynchronously | GPL-3.0 | Server-fed far terrain works without any LOD format, within tens of chunks | https://modrinth.com/project/betterview |
| **DH Support plugin** | Section 1.6 | GPL-3.0-only | DH's protocol can be implemented independently of DH's code, and has been kept working across DH versions (protocol 16 for 3.3.x) | https://modrinth.com/plugin/distant-horizons-support ; https://hangar.papermc.io/Dantheman/DHSupportCompat |
| **DH SeedGen** | Generates DH LODs from the seed alone; states that noise-based mods (Tectonic, Terralith) work and custom or mixin-based generators (Big Globe, Farlands) are "incompatible by design" | not checked | The rough-pass idea has a known, documented limit | https://modrinth.com/project/distant-horizons-seedgen |

---

## 2. What a replacement needs, component by component

Sizes are rough lines of Java including tests. Difficulty is relative to what this project has already built. Every Minecraft and NeoForge name below was found in the decompiled 1.21.1 tree at the place cited, unless marked otherwise.

### 2.1 LOD data format and store

| | |
|---|---|
| Must do | Hold, per dimension, a quad tree of 64×64-column tiles (the engine's `FarTileKey` of [13] §2.2 already has this shape), each column a short list of runs with block identity, biome, light. Persist it. Answer "give me tile (lod, x, z)" in well under a millisecond when cached and a few milliseconds from disk. Record per tile a version or timestamp and how complete it is |
| Format choice | **Store block state and biome, not colour.** Colour depends on the resource pack and on the engine's own appearance code; block identity is what a server can send and what survives a pack change. Keep a per-store palette (one table of block-state and biome names per dimension, ids stable for the life of the store) instead of DH's per-section table (fact 4): smaller tiles and no remapping when merging. Limit runs per column at coarse levels; keep all runs at level 0 |
| Storage engine | **Our own region-style files, not SQLite.** Minecraft ships no SQL database (DH has to bundle one, fact 16). A file per 32×32 tiles per level with an offset table, as the game's own region files do, needs no dependency. Compression: Minecraft ships LZ4 (`net.jpountz`, used by `MC/world/level/chunk/storage/RegionFileVersion.java`: to verify, see Q9) and the JDK has Deflate. Zstandard would need bundling |
| Hooks | Server and singleplayer folder: `DimensionType.getStorageFolder(ResourceKey<Level>, Path)` (`MC/world/level/dimension/DimensionType.java:152`) under `MinecraftServer.getWorldPath(LevelResource)` (`MC/server/MinecraftServer.java:1927`). Multiplayer client folder: the game directory, keyed by an id the server sends, or by server address plus `Minecraft.getCurrentServer()` (`MC/client/Minecraft.java:2486`) and the obfuscated seed (`MC/network/protocol/game/CommonPlayerSpawnInfo.java:18`) when the server has none of our code |
| Difficulty | Medium. Ordinary engineering; the care is in crash safety and concurrent readers |
| Risks | Corruption on crash or power loss (write new data then swap the offset; keep a checksum). Palette growth with heavily modded packs. Format changes: put a version in every file from day one |
| Size | 2,500 to 3,500 lines |
| Estimate of disk use | **Not measured.** [13]'s probe saw 2 to 3 runs per column far out and 6 to 15 near the player. At about 3 bytes a run after compression that is very roughly 25 to 150 KB per level-0 tile, so the 16,384 level-0 tiles inside 4,096 blocks would be somewhere between 0.4 and 2.5 GB, plus a third for the coarser levels. This is the first thing to measure (I, wide error bars) |

### 2.2 Capture from loaded chunks, client and server

| | |
|---|---|
| Must do | Turn a loaded chunk into 256 columns of runs and merge them into the level-0 tile; mark the parents stale; rebuild parents in the background (the 2×2 merge of fact 7 is the natural rule and is not DH-specific) |
| Client hooks | `ChunkEvent.Load` is posted when a chunk arrives from the server (`MC/client/multiplayer/ClientChunkCache.java:127`) and `ChunkEvent.Unload` when it is dropped (`:66`). Capturing on **unload** as well as load matters: it records the chunk as the player last saw it. Block changes on the client have no NeoForge event; the vanilla entry points are `ClientLevel.setBlocksDirty` and `sendBlockUpdated` (`MC/client/multiplayer/ClientLevel.java:657`, `:662`) and the packet handlers `handleBlockUpdate`, `handleChunkBlocksUpdate` (`MC/client/multiplayer/ClientPacketListener.java:702`, `:804`). The engine already tracks dirty sections for its own mesher (`WR/src/main/java/com/comedymonkey/aetheris/terrain/TerrainStreamer.java`, `mixin/ViewAreaMixin`), so capture can ride on that with no new mixin (I) |
| Server hooks | `ChunkEvent.Load` for server chunks (`MC/world/level/chunk/status/ChunkStatusTasks.java:215`); `ChunkEvent.Unload` (`MC/server/level/ChunkMap.java:514`); `ChunkDataEvent.Save` on every chunk save (`MC/server/level/ChunkMap.java:764`), which gives DH's save hook (fact 10) **without a mixin**; `ChunkAccess.isUnsaved()` (`MC/world/level/chunk/ChunkAccess.java:273`). Finer-grained: `ServerChunkCache.blockChanged(BlockPos)` (`MC/server/level/ServerChunkCache.java:423`) is where the server learns of every block change it will send to clients; a mixin there gives exact dirty columns |
| Light | The client has the game's light for loaded chunks; the server has it once a chunk is `FULL`. Unlike DH (fact 15) we can read it rather than bake our own. For generated-and-discarded chunks light must be approximated (sky light from the height map) |
| Sable | **Must skip plot chunks.** Sable's moving structures live in real chunks at far-away "plot" coordinates and `ChunkEvent.Load` fires for them; the test is `SubLevelContainer.inBounds(chunkX, chunkZ)` (`WR/docs/analysis/05-sable-aeronautics-rendering.md`, summary point 1 and line 130) |
| Difficulty | Low to medium. The column walk is simple; the care is in threading (read the chunk on the thread that owns it, or copy the palette containers and work elsewhere) and in not doing it twice |
| Risks | Stutter if done on the main or render thread: budget it. Chunks received half-lit. Capturing dimensions that mods create and destroy |
| Size | 1,500 to 2,500 lines |

### 2.3 Server-side store and generation of unvisited terrain

The store is 2.1 again, in the world save. The generation choices, in increasing order of risk:

| Route | What it does | Hooks (verified to exist) | Speed | Compatibility | Risk |
|---|---|---|---|---|---|
| **G0. None** | Serve only what has been captured (2.2) | none | n/a | total | none |
| **G1. Read saved chunks** | Read region files for chunks that exist but are not loaded, without loading them | `ServerChunkCache.chunkScanner()` (`MC/server/level/ServerChunkCache.java:509`) and `IOWorker.loadAsync(ChunkPos)` (`MC/world/level/chunk/storage/IOWorker.java:137`; DH uses it when C2ME is present, fact 28). Whether `IOWorker` is reachable without an access transformer: to verify (Q10). Parse block states with `PalettedContainer.codecRW` (`MC/world/level/chunk/PalettedContainer.java:46`, VD) | Fast, disk-bound | High: no world generation runs | Low. Old worlds need the data fixer for pre-1.18 chunks |
| **G2. Ask the real server** | Ticket a chunk to `FULL` on the server thread, capture, release (DH's `INTERNAL_SERVER`) | `DistanceManager.addTicket` / `removeTicket` (`MC/server/level/DistanceManager.java:182`, `:186`, VD); a public route to the same effect needs checking (`ServerChunkCache.addRegionTicket`: Q11) | Slow: the game's real rate, shared with players | **Highest possible**: it is the game generating, with every mod's hooks | Low for correctness; real for server load and world size. Needs a strict budget per tick and a pause when the tick is slow |
| **G3. Coarse heights from the generator** | No chunks. Ask the generator for a height and a biome per column and paint it | `ChunkGenerator.getBaseHeight(x, z, Heightmap.Types, LevelHeightAccessor, RandomState)` and `getBaseColumn(…)` are abstract on every generator (`MC/world/level/chunk/ChunkGenerator.java:612`, `:614`), implemented for noise worlds at `MC/world/level/levelgen/NoiseBasedChunkGenerator.java:115-122`; `ServerChunkCache.getGenerator()` and `randomState()` (`ServerChunkCache.java:406`, `:414`); `BiomeSource.getNoiseBiome` (`MC/world/level/biome/BiomeSource.java:165`, VD) | Fast, and scales with how coarse it is asked | Better than DH's rough pass on paper, because it uses a method every generator must implement rather than reaching into the noise router (fact 24). Modded generators may implement it slowly or approximately | Medium. Thread safety of calling it off the server thread is unproven (Q5). No trees, no structures, surface block guessed |
| **G4. Hand-run the generator steps off-thread** | DH's `FEATURES` mode (facts 26, 29 to 36) | A fake `WorldGenRegion`, access transformers, a mixin on `Util.backgroundExecutor` | Fastest for full detail | **Lowest.** This is where DH's incompatibility reports come from (1.4) | High, permanently. Every world-gen mod is a potential crash or deadlock, and it must be re-done for every Minecraft version |

Recommendation inside this component: **G0, then G1 and G2, then G3; never G4 unless measurements force it.** G2 plus G3 gives DH's default behaviour (rough first, real chunks later) by a route that cannot corrupt world generation, at the price of speed. Whether that price is acceptable is the central measurement (section 7, M5).

| | |
|---|---|
| Difficulty | G1 low, G2 medium, G3 medium, G4 high |
| Size | G1 600 lines; G2 800; G3 1,000; G4 4,000 and more, plus a compatibility tail that never ends |

### 2.4 Network protocol

| | |
|---|---|
| Must do | Handshake (versions, world id, limits); tile requests with "only if newer than version N"; tile responses; pushed updates; cancel; errors. Request-driven like DH's (the client knows what it can see and already has), with the server free to refuse |
| NeoForge hooks | `RegisterPayloadHandlersEvent` (`NF/network/event/RegisterPayloadHandlersEvent.java:31`, mod bus) → `registrar(version)` (`:40`) → `PayloadRegistrar.optional()` (`NF/network/registration/PayloadRegistrar.java:158`), `playToClient` / `playToServer` (`:44`, `:52`), `executesOn(HandlerThread)` (`:129`) to keep decoding off the main thread. Send with `PacketDistributor.sendToServer` / `sendToPlayer` (`NF/network/PacketDistributor.java:38`, `:50`). Detect the other side with `ICommonPacketListener.hasChannel(type)` (`NF/common/extensions/ICommonPacketListener.java:58-65`). **`optional()` is essential**: without it a client with Aetheris cannot join a server without it (W: https://raw.githubusercontent.com/neoforged/NeoForge/1.21.1/src/main/java/net/neoforged/neoforge/network/registration/PayloadRegistrar.java ) |
| Size limits | Clientbound custom payload 1,048,576 bytes; serverbound 32,767 (`MC/network/protocol/common/ClientboundCustomPayloadPacket.java:36`, `ServerboundCustomPayloadPacket.java:16`; NeoForge docs, W: https://docs.neoforged.net/docs/1.21.1/networking/payload ). Whole-packet caps 2 MiB compressed, 8 MiB uncompressed (`MC/network/CompressionDecoder.java:13-14`). NeoForge has an internal packet splitter (`NF/network/filters/GenericPacketSplitter.java:41`, `:98-123`) but it is internal: **do our own slicing and keep every payload well under 1 MiB**, as DH does (1,048,000-byte slices, 1.6). With a per-store palette (2.1) a tile should be tens of kilobytes, so slicing is the exception |
| Compression | Compress tiles ourselves once, when stored, and send the stored bytes: no per-send CPU. The connection's own compression then finds little to do |
| Throttling | Per player: requests in flight, requests per second, bytes per second, maximum distance. Global: bytes per second, generation budget per tick. DH's defaults (1.6) are a sane starting point |
| Permissions | Check the player's real dimension and position on the server (DH's gap, 1.6). A server setting for maximum far distance and whether generation on request is allowed at all. A permission node for "may trigger generation" (NeoForge `PermissionAPI`: not looked up, Q12) |
| Anti-cheat question | Far terrain reveals nothing a player could not see by walking, **but stored runs include what is underground**. Either strip runs below the surface before sending or accept that the protocol is an X-ray of every sent area. DH sends them (fact 5 and step 6 of 1.6). Decision for the owner (section 8, Q15) |
| Difficulty | Medium. The protocol is small; the work is in back-pressure, cancellation when the player turns or teleports, and tests against packet loss of state (dimension change mid-transfer) |
| Size | 2,000 to 3,000 lines |

### 2.5 Client cache

The client's store (2.1) is the cache: tiles from the server are written to it with the server's version, tiles captured locally (2.2) are written with a "seen locally" mark. Rules needed: server data beats local capture except where the local capture is newer than the server tile's version (the player just watched the change happen); on reconnect, ask "newer than N?" for tiles in view (DH's sync on login, step 8 of 1.6). A per-dimension, per-server size cap with least-recently-seen eviction is worth having from the start; DH has none that was found (U).

Size: 800 to 1,200 lines beyond 2.1. Difficulty: medium, mostly the merge rules.

### 2.6 LOD mesh building and hand-off to the renderer

This already exists in design ([13] §2.5 to §2.9) and partly in code (`WR/src/main/java/com/comedymonkey/aetheris/terrain/FarMesher.java`, `FarTerrain.java`, `FarTerrainSource.java`). A replacement changes nothing here: the new store is one more `FarTerrainSource`. Two gains fall out for free:

- The source can answer a coarse tile in **one** read. Through DH's public API a coarse tile costs `4^n` section loads and 16,384 column calls ([13] §2.3), and each call costs 1 to 11 ms with spikes to 460 ms ([13], measured).
- The source can announce changes and arrivals exactly, so the streamer's re-asking with back-off ([13] §2.5 step 5) is not needed for it.

Size: about 300 lines for the adapter. Difficulty: low.

### 2.7 Modded world generation and dimensions

| Concern | Approach |
|---|---|
| Modded generators | G1 and G2 are immune by construction. G3 depends on each generator's `getBaseHeight`; test it against the owner's pack and fall back to G2 where the answers are wrong or slow. Offer a per-dimension setting: off / saved chunks only / real chunks / rough + real |
| Dimensions | One store per `ResourceKey<Level>`. Dimensions with a ceiling (`DimensionType.hasCeiling`): no generation by G3 (the top surface is the roof; DH's rough pass averages one height there, fact 24), capture only, and [13] open question 5 still applies to drawing |
| Dynamic dimensions (mods that add and remove levels at run time) | Create the store lazily on first capture; close on `LevelEvent.Unload` (`NF/event/level/LevelEvent.java`, used by DH at `NeoforgeServerProxy.java:65-70`, V) |
| World height | 12 bits of height in DH (fact 3) is its cap of 4,096; ours should store 16-bit Y as [13]'s tile format already does |
| Block ids across pack changes | The palette stores names. Unknown names on load (a mod was removed) map to a neutral stone-like appearance rather than air, so mountains do not vanish |

### 2.8 Vanilla servers and servers without our mod

Client-only fallback: capture (2.2) plus the client store (2.5), nothing else. The player sees everything they have seen, forever, and nothing they have not. This is exactly Voxy's and Bobby's proposition (1.8) and what [10] already plans as "the engine's own record of chunks the player has seen". With `optional()` payloads (2.4) the same client jar joins any server. Capturing on chunk unload (2.2) is what makes this good: flying across a continent records it.

If DH is installed on the client it can still be a source for such servers (it will be doing the same seen-chunks capture itself); if the server runs DH or the DH Support plugin, DH on the client is the only way to get that server's data unless we implement DH's protocol (section 5, option e).

### 2.9 Coexisting with, or importing from, an existing DH database

| Route | How | Needs | Verdict |
|---|---|---|---|
| **A. Import through DH's API while DH is installed** | Walk the area with `IDhApiTerrainDataRepo` on a worker ([13] facts 1 to 24) and write our tiles. A one-off "import from Distant Horizons" button with a progress bar, or continuous: every tile the DH source produces is also written to our store ([13] open question 9) | DH installed at import time. Slow: [13] measured 1 to 11 ms a chunk, so about 51,000 chunks within 2,048 blocks is several minutes; 4,096 blocks four times that | **Recommended.** No format dependency, no licence question, and it is the natural first job of the new store |
| B. Read `DistantHorizons.sqlite` directly | Open the file, decode the blobs (facts 19, 21) | A SQLite driver in our jar (the common JDBC driver is large because of its native libraries, and is Apache-2.0: W, not checked here) and an independent decoder for DH's blob format, re-done whenever DH changes its format version | Possible, legally fine if written independently (1.7), but a lot of dependency for a one-off. Only if players without DH installed must be able to import |
| C. Coexist | Both installed: DH's drawing off (already designed, [13] §2.4), our store filling from DH and from our own capture. DH keeps meshing for nobody ([13] fact 52) until the player removes it | nothing new | The transitional state. Once our store covers what the player cares about, the settings screen can say DH is no longer needed |

On a **server**, the same route A works if DH is installed there: the API has the same repository on the server side (`DH/api/DhApi.java:63`, as cited in [13] fact 1, not re-opened here; behaviour on a dedicated server not run, U).

---

## 3. Singleplayer versus dedicated server

### 3.1 What runs where

| Component | Singleplayer | Client on our server | Client on a vanilla / other server | Dedicated server |
|---|---|---|---|---|
| Renderer, mesher, streamer | client | client | client | never loaded |
| Capture from chunks | **server side of the integrated server** (it sees more, and before the client) | client (optional; server data wins) | client | server |
| Store | in the world save | game folder, per server id | game folder, per address | in the world save |
| Generation | integrated server | none | none | server |
| Network | none: the client reads the integrated server's store in-process (DH does the same, 1.6) | yes | none | yes |
| LAN guests | served by the host as by a dedicated server | | | |

### 3.2 One jar or two

**One jar with a server side is the right shape.** Reasons:

- Singleplayer needs the server code inside the client anyway (the integrated server).
- NeoForge already supports it. Aetheris's entry point is `@Mod(value = …, dist = Dist.CLIENT)` (`WR/src/main/java/com/comedymonkey/aetheris/AetherisMod.java:15`). A second entry point without the `dist` restriction (or a common one) can register the payloads, the server events and the store. The mixin file already lists all its mixins under `"client"` (`WR/src/main/resources/aetheris.mixins.json`), so none load on a dedicated server; server mixins, if any, go in a `"mixins"`/`"server"` list.
- What must change: the `side = "CLIENT"` entries in `WR/src/main/templates/META-INF/neoforge.mods.toml`, and a hard rule (worth a `LayeringTest` rule) that the far-data packages import nothing from `net.minecraft.client` or the engine's GL code. DH's own generator has exactly this kind of slip: a client-only call on a server path (VD: `DhLitWorldGenRegion_neoforge.java:272`).
- Whether a dedicated server loads a jar whose other `@Mod` class is client-only without touching it: expected from how the annotation is documented, **not run here** (Q13).

A separate small server jar is the alternative. It is easier to hand to a server owner who does not want "a renderer" on the server, and harder to keep in step. If wanted, it can be the same source built twice (a second Gradle source set) rather than a second codebase. Decide after stage 3; nothing earlier depends on it.

### 3.3 Paper and Spigot

**Out of scope, with one cheap door left open.**

- A Bukkit plugin is a different codebase against a different API (Bukkit events, no NeoForge payload registration, different chunk access). DH itself did not write one into its mod; a separate GPL plugin exists (1.6).
- The owner's stack is NeoForge with Create and Create Aeronautics, which do not run on Paper. A Aetheris player on a Paper server is playing a vanilla-content world; the client-only fallback (2.8) serves them.
- The door: if the wire protocol (2.4) is written down as a short specification and uses only plain bytes over a custom channel (no NeoForge registry ids in payloads; block states by name), anyone, including us later, can write a plugin for it. LoD Server Support (1.8) shows one project can serve several loaders including Paper.
- Hybrid servers that run NeoForge mods under a Bukkit API are not considered.

---

## 4. Compatibility specific to this project

### 4.1 Create contraptions

Contraptions are entities with their own block storage, not chunks (`WR/docs/analysis/02-create-flywheel-rendering.md`, B1). Chunk capture never sees them, in DH or in a replacement. Consequences:

- A stationary contraption (a windmill, a drawbridge) is absent from far terrain and appears when its entity comes into tracking range. This is the same with DH today (I; no documented statement found either way, W search).
- When a contraption disassembles back into blocks the chunk changes and capture picks it up.
- A replacement **could** do better than DH because it owns the format: an optional "far props" layer where the server (or client) records, per tile, a coarse box list for large stationary contraptions. Not needed for a first version; noted so the format leaves room (a per-tile extension block).
- Trains: moving, entity-based, far beyond entity range. Out of scope for any LOD system; would be a separate "far entities" feature. A DH add-on for entities in LODs exists (W: https://www.curseforge.com/minecraft/mc-mods/lodentityrendering ).

### 4.2 Create Aeronautics and Sable

- Sable sub-levels are real chunks at "plot" coordinates far from the origin, drawn with a per-sub-level transform (`WR/docs/analysis/05-sable-aeronautics-rendering.md`, summary 1 and 2). **A chunk-capturing LOD system records them as terrain at the plot's location**, which is junk. Nothing in DH's sources mentions Sable (V: searched `DH/`), so DH presumably does this today (I). A replacement must skip plot chunks (2.2), on the client and on the server.
- No reference to DH exists in the decompiled Create, Aeronautics, Sable, Simulated, Offroad, Flywheel or Veil trees (V: searched all seven under `…/scratchpad/analysis/`). None of them will notice DH's absence.
- An airship seen from far away is the same "far props" question as 4.1, with a moving transform. Later, if ever.
- Flying fast is this pack's normal case. Two consequences: capture-on-unload (2.2) records a great deal per flight, so the seen-chunks cache fills quickly; and generation throttles must not assume a walking player (DH pauses generation above a camera speed, 1.4, which for an airship pilot means "never generates while flying").

### 4.3 Flight Goggles Compat

No file under `E:\Repos\Flight Goggles Compat\src` or its build files mentions Distant Horizons (V: searched). Its coloured lights are Veil point lights near the player (`WR/docs/analysis/04-flight-goggles-compat-and-veil-lighting.md`, §0). It is unaffected by who supplies far terrain. One future link: emissive spans in far tiles ([13] `EMISSIVE` flag) are the far-terrain counterpart of its lamps, and need block identity in the store (2.1), which a colour-only store would lose.

### 4.4 Things that read DH's API today and would lose it

| Reader | What it uses | If DH is absent |
|---|---|---|
| Aetheris itself | `compat/dh/DhFarTerrain.java`, by reflection; `integration/DevDhProbe.java` | Already optional by design ([13] §2.11) |
| Shader packs through Iris | DH's render integration | Not relevant: Aetheris does not run Iris or shader packs (project rule) |
| Other mods in a player's pack that call `DhApi` (LOD entity or block-entity add-ons, map or pregeneration tools that feed DH) | DH's events, overrides, terrain repo | They simply find no DH. A replacement does **not** provide DH's API and should not pretend to. Players who depend on such add-ons keep DH; the staged plan never forces its removal |
| Server tools (Chunky has DH-specific handling inside DH, 1.4) | n/a | For our generator, the equivalent rule: pause our generation while a pregenerator runs, and capture what it generates through `ChunkEvent.Load` |

---

## 5. Options compared

Weeks are focused weeks of the kind this project has been run in, including tests and an in-game check, excluding the far-terrain renderer of [13] (common to all options). They are estimates from component sizes in section 2, not measurements.

| | (a) DH as source, permanently | (b) Own seen-chunks cache only | (c) Full replacement at once | (d) Staged, (a) → (c) | (e) Speak DH's protocol as a client |
|---|---|---|---|---|---|
| What is built | [13] as planned | 2.1, 2.2, 2.5, 2.6 | everything in section 2 | the same, in stages with exits | 2.1, 2.5 plus an independent codec for DH's messages and blobs |
| Effort | 0 beyond [13] | 4 to 6 weeks | 20 to 30 weeks before anything ships | 4 to 6, then 5 to 7, then 6 to 12 | 3 to 5 weeks on top of (b) |
| Risk | Low to build. Permanent dependence on a mod we do not control; internals may change under the reflection | Low | High: big-bang, and the generation part may not pay off | Low per stage; each stage is useful alone | Medium: undocumented protocol (version 16 today), changes with DH releases |
| Unvisited terrain in singleplayer | Yes (DH generates) | **No** | Yes | Only at the last stage | No |
| Multiplayer far terrain | Only on servers running DH or its plugin | Seen chunks, on any server | Our servers; seen chunks elsewhere | Our servers from stage 3; seen chunks elsewhere from stage 1 | Any server running DH or the DH Support plugin, including Paper |
| Works with no other mod installed | No | Yes | Yes | Yes, from stage 1 | Yes |
| Frame cost | DH keeps meshing unseen ([13] fact 52); DH queries cost 1 to 460 ms each | Ours only | Ours only | Ours only once DH is removed | Ours only |
| What the player gains | Everything DH has, now | Independence; instant coarse tiles; exact change notices; works on vanilla servers | All of it, late | (b)'s gains in weeks, the rest in order of value | Server-fed terrain on the existing DH server ecosystem without DH on the client |
| What is lost | Control | Generation of the unexplored | Months before any return | Nothing but calendar time | We track someone else's protocol forever |

Honest notes:

- **(a) is not free in the long run.** [13] measured DH's cost even when used well, and the engine cannot stop DH's own meshing. But it delivers unexplored terrain today with zero generation risk on our side.
- **(b) is the highest value per week** and is on the path to everything else. Its weakness is exactly one thing: a new world shows nothing beyond the render distance until explored.
- **(c) as a single project is not recommended.** The same code arrives through (d) with exits.
- **(e) is a tactical extra**, attractive only if the owner's players are often on DH-equipped servers. It can be added after stage 1 at any time. It needs the DH blob decoder of 2.9 route B minus SQLite.

---

## 6. Recommendation

**Take the staged path (d). Do not commit to own generation yet.** Build the engine's store and seen-chunk capture next, with DH feeding it where installed. Add the server part as "serve what the server has seen or has on disk". Decide on generation only after measuring what G1 and G2 deliver on the owner's real pack.

Reasons, in order of weight:

1. The store and capture are needed under every option except (a)-forever, and [10] already plans them. No work is wasted whichever way the later decision goes.
2. The server part without generation is a modest protocol over the same store, and already gives a multiplayer group the thing they notice most: the base, the railway and the mountains they have all been to, visible to everyone from anywhere, updated live.
3. Generation is where the risk is, and the safe routes (G1, G2) may be enough. A server can pregenerate with any existing tool and our capture records it; a singleplayer world can be filled by G2 in the background at a budget. If that proves too slow, G3 is a contained addition. G4 should need a measured reason.
4. Keeping DH supported as a source throughout means no player loses anything at any stage, and DH's database is drained into ours by simply playing (2.9 route A).

What the owner said, "we would need something on the server also", is right for unexplored terrain and for live updates in multiplayer. It is not needed for the seen-chunks experience, and it does not have to exist before the client side is useful.

---

## 7. Staged plan

Each stage ends with something to look at in game, per the project's rule of validating large steps visually.

| Stage | Builds | Effort | Player sees | Measure before going on |
|---|---|---|---|---|
| **0. Finish [13] on DH** | Already planned: far rendering from DH's data | (planned) | Far terrain drawn by the engine | M1: DH's cost as a data-only source: worker time and memory of its undrawn meshes ([13] R5), query latency under load ([13] R1) |
| **1. Own store + client capture** | 2.1, 2.2 (client, and integrated-server side in singleplayer), 2.5, 2.6. The store is also written by the DH source (route A of 2.9). Sable plot skip. Settings: on/off, size cap | 4 to 6 weeks | With DH removed, everything ever seen stays visible; coarse rings fill instantly; works on any server | M2: bytes per tile at each level on the owner's world. M3: capture cost per chunk (ms, garbage) and whether flight causes stutter. M4: fill time of a 4,096-block view from our store versus through DH's API |
| **2. Saved chunks and "ask the server" in singleplayer** | G1 and G2 on the integrated server, with a per-tick budget and tick-health pause; progress in the overlay | 3 to 4 weeks | A new singleplayer world fills outwards on its own, slowly, and existing worlds fill from disk quickly | **M5: chunks per second from G2 at a budget that keeps the game at 20 ticks a second, on vanilla generation and on the owner's modded pack; world-save growth per 1,000 chunks.** This number decides stage 4 |
| **3. Server part** | Common entry point, payloads (2.4), server store and capture, request/response, "newer than N", pushed updates, limits, server config. No generation on request yet beyond G1 | 5 to 7 weeks | On a server with the mod: far terrain for everyone, of everything the server has on disk, updating live | M6: bytes per player per minute flying; server CPU per player; behaviour at 10 players. M7: join-to-full-view time at DH's default 500 KB/s |
| **4. Generation on request (decision point)** | G2 on demand for dedicated servers with a global budget; G3 rough pass if M5 says G2 alone is too slow; permissions | 3 to 5 weeks for G2; + 3 to 4 for G3 | Unexplored terrain on servers and, with G3, a horizon within seconds in new worlds | M8: G3 correctness against real chunks on the owner's pack (height error, biome error), and its thread safety (Q5) |
| **5. Optional** | DH-protocol client (option e); far props for contraptions (4.1); a protocol specification for a Paper plugin; G4 only on evidence | open | | |

Exits: after stage 1 the engine no longer needs DH for anything except unexplored terrain. After stage 2 it does not need it in singleplayer at all, if M5 is acceptable. After stage 3 DH is not needed on servers that have pregenerated or been explored. Each exit is a place the owner can stop and keep DH for the remainder.

What to build first, concretely: the tile store and its file format with a version field, and the capture path on `ChunkEvent.Unload` for the client. Everything else reads or writes that store.

---

## 8. Open research questions

| # | Question | Why it matters | How to settle it |
|---|---|---|---|
| Q1 | Bytes per tile at each level, in our format, on a real world | Disk budget, network budget, every time estimate in this document | Stage 1 prototype of the encoder run over the owner's world; a day's work before the rest of stage 1 |
| Q2 | DH's real database size per area and its generation rate on the owner's machine | A baseline to beat or to accept | Read the size of the owner's `DistantHorizons.sqlite` against DH's render distance; read DH's own chunks-per-second line in its debug screen during a fresh generation |
| Q3 | How much worker time and memory DH spends when its drawing is off (M1) | Whether option (a) is tolerable for long | [13] R5: profiler and DH's F3 lines |
| Q4 | Cost of real-chunk generation through tickets (M5), vanilla and modded | Decides whether G3 or G4 is ever needed | Stage 2, or sooner as a throw-away dev command that tickets N chunks and times them |
| Q5 | Is `ChunkGenerator.getBaseHeight` / `getBaseColumn` safe and fast off the server thread, for `NoiseBasedChunkGenerator` and for the pack's modded generators? | G3 depends on it | Read `NoiseBasedChunkGenerator.iterateNoiseColumn` (`MC/world/level/levelgen/NoiseBasedChunkGenerator.java:156`) for shared mutable state; then a stress test calling it from 8 threads and comparing with single-threaded results and with real chunks |
| Q6 | Does the DH terrain API work the same on a dedicated server (for server-side import, 2.9)? | Server migration from DH | A dedicated-server dev run with DH installed and the existing probe |
| Q7 | Does DH record Sable plot chunks as terrain today? | Confirms the need for the skip, and whether imported DH data needs filtering at plot coordinates | Look at DH's LODs at the plot origin with a sub-level loaded; filter imports by `SubLevelContainer.inBounds` regardless |
| Q8 | Which mods in the owner's pack call `DhApi` (4.4)? | What a DH-free pack would lose | Search the pack's jars for `com/seibel/distanthorizons/api` references |
| Q9 | Which compressors ship with Minecraft 1.21.1 (LZ4 for region files?) and at what speed and ratio on tile data | Store format without bundling a library | Read `MC/world/level/chunk/storage/RegionFileVersion.java` and the libraries list; benchmark in Q1's prototype |
| Q10 | Can `IOWorker.loadAsync` / `ChunkScanAccess` be reached for arbitrary chunks without an access transformer, and do they return data for chunks not fully generated? | G1 | Read `ServerChunkCache.chunkScanner()` and `ChunkMap` accessors in `MC/server/level/`; test on a saved world |
| Q11 | Is there a public ticket route that takes a chunk to `FULL` and lets us capture it without the private fields DH opens (fact 36)? | G2 without access transformers | Read `ServerChunkCache.addRegionTicket`, `getChunkFuture` and `ChunkTicketLevelUpdatedEvent` (`NF/event/level/ChunkTicketLevelUpdatedEvent.java` exists, V) |
| Q12 | NeoForge's permission API for a "may request generation" node | 2.4 permissions | Read `NF/server/permission/` |
| Q13 | Does a dedicated server load our jar cleanly with a client-only `@Mod` class and client-only mixins present? | 3.2, one jar | A dedicated-server dev run of the current jar with a trivial common entry point added |
| Q14 | Do registered custom payloads share the 1 MiB / 32 KiB limits of unknown ones, and does NeoForge's splitter lift them? | Only matters if a tile ever exceeds the limit; we slice regardless | Read `NF/network/registration/NetworkRegistry.java` and `GenericPacketSplitter.java:98-123` in full |
| Q15 | Owner decision: send underground runs to clients (simple, DH does it) or strip them (anti-X-ray, slightly more work, and near tiles then cannot show cave mouths in cliffs correctly)? | Protocol and server trust model | Decide before stage 3 |
| Q16 | Owner decision: is option (e), speaking DH's protocol, wanted? How often do the owner's players use servers with DH or the DH Support plugin? | Priority of stage 5 | Ask the players; check the protocol's stability by comparing the DH Support plugin's changelog across DH versions (https://hangar.papermc.io/Jckf/distant-horizons-support/versions) |
| Q17 | Voxy's storage engine and exact culling method (reported second-hand here) | Only as a design reference for the renderer | Read its repository directly (https://github.com/MCRcortex/voxy); all rights reserved, so read for ideas only |
| Q18 | How data fixers apply to old region chunks read directly (G1); DH skips them (fact 28) | Old worlds upgraded across versions | Read `MC/world/level/chunk/storage/ChunkStorage.java` `upgradeChunkTag`; test on a pre-1.18 world |

---

## 9. What was and was not verified

- Read directly for this document (V): DH's SQL scripts, data point layout, chunk-to-columns builder, down-sampling entry points, blob encoder, id serialisation, save locations, NeoForge event subscriptions, mixin list, the client chunk-update path; every Minecraft and NeoForge hook named in section 2 unless marked otherwise; Aetheris's mod entry point, mixin file, licence and existing far-terrain classes; searches of Flight Goggles Compat and the seven decompiled companion mods for references to DH.
- Read by delegated readers under the cite-or-say-not-found rule (VD): DH's generation internals (1.4) and network internals (1.6), including the Minecraft methods DH calls. Spot checks against files I opened agreed (the mixin list, the `ChunkEvent.Load` subscription, `shouldProcessChunkUpdate`, the hashed-seed identifier).
- From the web (W): licences, the server plugin, comparable projects, NeoForge documentation, community reports. The DH wiki pages could not be fetched; DH's defaults come from its Config source on GitLab's main branch, which may differ slightly from 3.3.3.
- Nothing in this document was run. All effort figures, sizes and disk estimates are estimates.
