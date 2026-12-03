# 05. Own far terrain: the server component

Date: 2026-11-29. Piece: server component, as set out in `docs/architecture/14-own-far-terrain.md`.

## Summary

- The mod now has a second entry class, `AetherisCommon`, that loads on a dedicated server and on a client. The
  client entry class is unchanged and still client only.
- A server keeps one far terrain store for each dimension in the world's save folder and serves tiles to clients over
  seven custom payloads, all registered optional.
- Serving runs off the server thread. Each player has a byte allowance, a queue with a hard cap, a subscription
  ceiling and a message rate limit. Players are read for in turn.
- By default a server sends only what is open to the sky plus 16 blocks below it. **This is an owner decision**
  (section 9).
- The client has one `FarTileSource` for the renderer (`FarClientLink`) that works the same in singleplayer, on a
  server with the mod and on a server without it.
- 75 unit tests of mine pass. Nothing was run in the game: I cannot launch it. **Loading on a real dedicated server
  is not proven, and there is one known reason it may fail** (section 8, first risk).

## 1. What was built

| File | What it is |
|---|---|
| `AetherisCommon.java` (root package) | `@Mod("aetheris")` with no `dist`: registers the server config and calls `FarServer.install` |
| `src/main/templates/META-INF/neoforge.mods.toml` | The two dependencies' `side` changed from `CLIENT` to `BOTH` |
| `integration/far/net/FarProtocol.java` | Version, size limits, status codes, key packing, distance, "what I hold" |
| `integration/far/net/FarPayloads.java` | The seven messages, their codecs, registration, and the two receiver slots |
| `integration/far/net/TilePacker.java`, `TileAssembler.java` | Batching and slicing on the server; putting slices together on the client |
| `integration/far/net/FarWorldIdentity.java` | Where a client files its cache of a server's world |
| `integration/far/net/FarClientLink.java` | The client's requester and the renderer's `FarTileSource`. No client classes; tested without a game |
| `integration/far/net/client/FarClientNet.java` | Joins `FarClientLink` to the real client (events, connection, store paths). Client only |
| `integration/far/server/FarServing.java` | The serving core: validation, queues, fairness, allowance, pushes, generation feed. No game needed; tested |
| `integration/far/server/FarServer.java` | Joins `FarServing` to the game: stores per dimension, events, threads, world id, the singleplayer short cut |
| `integration/far/server/FarServerConfig.java`, `FarServerLimits.java` | The SERVER config and its values as a plain record |
| `integration/far/server/UndergroundFilter.java` | Takes underground runs out of a tile before it is sent |
| `integration/far/server/EncodedTileCache.java` | Encoded tiles kept for the next asker, bounded by bytes |
| `integration/far/server/FarGenerationDriver.java`, `FarChunkCapture.java` | The two small interfaces I need from generation and capture |
| Tests | `CommonEntryTest` (root), `integration/far/net/*Test`, `integration/far/server/*Test`, `FarServingMeasurements` |

### How the mod loads on each side

- FML collects every class annotated `@Mod` with the mod's id, keeps those whose `dist` includes the running side,
  and constructs them with "all sides" classes first. So a dedicated server constructs `AetherisCommon` only; a
  client constructs `AetherisCommon`, then `AetherisMod`.
- `aetheris.mixins.json` lists every mixin under `"client"`, so none is applied on a server. Its plugin class
  (`AetherisMixinPlugin`) is loaded on a server but names client classes only as strings.
- `CommonEntryTest` reads the sources and follows every class reachable from `AetherisCommon` through the mod's
  own classes. It fails if any of them uses `net.minecraft.client`, `net.neoforged.neoforge.client`,
  `com.mojang.blaze3d`, `org.lwjgl`, the engine's `gfx` package or a mixin. It currently reaches `FarServer`,
  `FarServing`, `FarPayloads`, the store and nothing of the client.
- Clientbound payloads must be registered on the server too. Their handlers call whatever is in
  `FarPayloads.clientReceiver`, which only the client sets, so the server never names a client class.

## 2. The protocol

Version 1. Written so that another implementation can speak it. All numbers are big-endian as Netty writes them. A
"varint" is Minecraft's: 7 bits a byte, low bits first, high bit set when more follow. Strings and UUIDs are as
`FriendlyByteBuf` writes them (varint byte length then UTF-8; two longs, most significant first).

### Channels

| Channel id | Direction | Message |
|---|---|---|
| `aetheris:far/hello` | client to server | Hello |
| `aetheris:far/request` | client to server | Request |
| `aetheris:far/cancel` | client to server | Cancel |
| `aetheris:far/welcome` | server to client | Welcome |
| `aetheris:far/tiles` | server to client | Tiles |
| `aetheris:far/part` | server to client | Part |
| `aetheris:far/status` | server to client | Status |
| `aetheris:far/materials` | server to client | Materials (FS1) |

- All are play-phase, registered `optional()`, NeoForge channel version `"1"`.
- The channel version never changes. NeoForge refuses the whole connection when both sides have a channel at
  different versions, optional or not, so protocol versions are settled by the hello instead.
- A client knows the server has the mod when the connection has the `far/hello` channel.
- No message body is larger than 32,000 bytes. The game's own limits are 32,767 bytes towards the server and
  1,048,576 towards the client for payloads it does not know; one figure under both was chosen.

### Keys and "what I hold"

- A key is one 64-bit number: `level << 60 | (x & 0x3FFFFFFF) << 30 | (z & 0x3FFFFFFF)`. Level is 0 to 8; x and z
  are 30-bit signed tile coordinates as in `FarTileKey`.
- "What I hold" is one 64-bit number: `kind << 56 | stamp`, or `0x8000000000000000` for nothing. The stamp must be
  0 to 2^56 - 1.
- A tile is newer than what is held when its kind is higher, or its kind is equal and its stamp is greater.
- Distance from a player to a tile is the larger of the x and z distances, in blocks, from the player's block
  position to the tile's nearest edge; 0 inside the tile.

### Messages

**Hello**: `varint oldestVersion, varint newestVersion, varint flags`. Flag bit 0: the client would like unvisited
terrain generated. Bit 1: the client understands status 6 (pruned) and would like to be told (FS6). Bit 2: the client would like
Materials messages, to colour tiles again from its own textures (FS1). Optional features
are asked for by such bits rather than by a new version: a server ignores bits it does not know, and a client is never
sent what it did not ask for, so either end can be older.

**Welcome**:

| Field | Type | Meaning |
|---|---|---|
| version | varint | The version to speak: the highest both speak. 0 means none in common; nothing else follows |
| session | varint | Carried by every later message. 0 means no session |
| world | UUID | The world's own id |
| dimension | string, at most 256 | The dimension the server takes the player to be in, `namespace:path` |
| maxDistance | varint | Furthest a requested tile may be, in blocks |
| maxQueue | varint | Most keys the server holds waiting for this player |
| maxSubscriptions | varint | Most keys this player may be subscribed to |
| requestsPerSecond | varint | Request and cancel messages read a second; more are discarded unread |
| bytesPerSecond | varint | What the server will send this player |
| generationLevel | varint | Coarsest level at which a request generates what is missing; -1 for none |
| flags | varint | 1 generates, 2 underground runs are stripped, 4 serving this dimension |

**Request**: `varint session, varint count, count × (long key, long have)`. Count at most 1024.

**Cancel**: `varint session, varint count, count × long key`. Count 0 cancels everything.

**Tiles**: `varint session, varint count, count × (varint length, bytes)`. Each is exactly `FarTileCodec.encode`'s
output; the bytes name their own key.

**Part**: `varint session, varint transfer, varint total, varint offset, varint length, bytes`. A slice of one tile
too large for a message. `total` is at most 2,097,152.

**Materials** (FS1): `varint session, varint count, count × (long entry, long identity)`. Count at most 1024. Sent
only to a client whose hello set bit 2. Each `entry` is a palette entry (`FarTile.material`) that tiles of this session
have; `identity` is what it stands for, `(biomeId + 1) << 32 | blockStateId` in the game's registry numbers, which a
server and its clients share (`TileRecolour.identity`; biome -1 for a material no biome colours). Each entry is told once
a session, in a message sent ahead of the first message of tiles that has it; entries the server does not know are left
out and keep its colours. The server answers by entry, not by tile, because the store keeps no identities: an entry is
made from a block and a biome by the server's materials, and a coarser tile's entries are its children's. Where several
blocks make one entry (map colours give stone and andesite one grey), the server names the one seen in the most runs of
what it has captured; before anything is captured, every entry its materials can make is known from the blocks
themselves, the commonest natural blocks first (`PaletteIdentities`). The client colours each tile again
(`ClientFarCapture.recolour`) before it goes into its cache. A tile cached before the server could name its entries
keeps the server's colours until it is sent again.

**Status**: `varint session, varint count, count × (long key, byte status)`.

| Status | Meaning | Still subscribed |
|---|---|---|
| 0 unchanged | The client's copy is as new as the server's | yes |
| 1 not available | No such tile and none being made; sent if it appears | yes |
| 2 will generate | Its missing chunks are queued for generation; sent when made | yes |
| 3 busy | Queue, subscriptions or generation queue full. Ask again later | no |
| 4 refused | Too far away, or not a key | no |
| 5 too large | The tile exceeds 2 MiB encoded | no |
| 6 pruned | The player went out of reach and the server dropped the subscription; ask again when near. Only to a client whose hello set bit 1 | no |

### Sequence

1. The client, in a world, sends Hello if the connection has the channel. It repeats it once a second until
   answered, and gives up after 5 seconds.
2. The server answers Welcome. Each hello starts a new session and discards the old one's queue and subscriptions.
3. The client sends Requests, nearest tile first. Each key requested is also subscribed.
4. For each key the server sends the tile (in a Tiles message, or as Parts), or a Status.
5. When the server's store announces a change to a subscribed tile, the server sends it again without being asked.
   Changes are gathered and released every `pushIntervalTicks`, so a tile that changes every tick is sent once an
   interval.
6. The client sends Cancel for tiles it no longer wants. The server also drops subscriptions further than
   `maxDistance + 64` blocks from the player, checked once a second, and says so with status 6 to a client that asked
   (FS6); this client asks for such a tile again once the player is back within reach.
7. When the player changes dimension the server ends the session. The client notices its own dimension change and
   says Hello again. Messages carrying an old session number are ignored by both ends.

### Rules a client must keep

- Send no more than `requestsPerSecond` Request and Cancel messages a second. This implementation sends at half
  that.
- Have no more than `maxQueue` keys unanswered and `maxSubscriptions` subscribed.
- Parts of one tile arrive in order with no other tile's parts between them. A part that does not fit discards
  the tile.
- A request unanswered for 30 seconds may be made again.

### Sending in batches

- Tiles are small (a few hundred bytes), so what is ready waits for the server tick and goes as one message.
  Between ticks tiles are sent only once 16,000 bytes of them are ready.
- A tile larger than about 31,965 bytes is sliced. Slicing copies nothing on the server.

## 3. Security model

There is no authentication beyond the game's connection. What a client can and cannot do:

| Threat | Defence |
|---|---|
| Ask for another dimension | Impossible by construction. A request names no dimension; the session is tied to the dimension the server knows the player is in, and ends when that changes. This closes the gap found in Distant Horizons |
| Ask for terrain far away | Every key is checked against the player's position as the server knows it (updated every tick). Beyond `maxDistance`: refused |
| Keep receiving a place after leaving it | Subscriptions out of reach are dropped once a second |
| Fill the server's memory | Queue, subscriptions, generation queue, reads in flight and ready bytes each have a ceiling for each player. A message's counts are checked against its real length before anything is allocated |
| Flood with messages | Messages beyond `requestsPerSecond` are discarded before their keys are looked at. Hellos count too |
| Make the server read disk for nothing | An answer that sends no tile is charged 1,024 bytes of the player's allowance |
| Starve other players | Reads are started one a player in turn. Allowance and in-flight limits are for each player |
| X-ray through far terrain | Underground runs are stripped by default (section 9) |
| Malformed bytes | A message that fails its checks throws in the codec; the game disconnects that client as for any unreadable packet |

What a server can and cannot do to a client:

| Threat | Defence |
|---|---|
| Make the client allocate | Counts checked against message length; a sliced tile is at most 2 MiB and one is assembled at a time |
| Write outside the cache folder | The dimension name from the server is reduced to safe folder names; tested with traversal attempts |
| Poison another server's cache | The cache is filed under the server's address and then the world id, so a server claiming another's id writes only under its own address |
| Send garbage tiles | `FarTileCodec.decode` and `FarStore.accept` both reject them; counted, not fatal |
| Flood the client | Decoding runs on its own thread with a backlog of 256 messages; beyond it messages are dropped |

Not defended:

- A server can fill its own cache folder on the client with wrong terrain. That is its own world.
- No player is ever kicked for misbehaving; excess is dropped.
- Generation is for players who may have it (FS5): the NeoForge permission node `aetheris.far.generate`, whose
  default is the operator level `generationPermissionLevel` (0, everyone). Checked when a player joins and once a
  second; taken away, a player's waiting chunks go at once; given, it counts from the next hello.

## 4. Settings

File: `<server>/config/aetheris-server.toml` (a copy in `<world>/serverconfig/` overrides it for that world), section
`farTerrain`. Read when the server starts; serving's limits
are read again when the file is saved while the server runs (FS4), and players whose welcome told figures that changed
are welcomed again with a new session. `enabled`, `sendUnderground`, `undergroundDepth`, the caches, the threads and
the `generation...` settings of `FarGeneration` take effect at the next start.

| Setting | Default | Range | Meaning |
|---|---|---|---|
| `enabled` | true | | Keep and serve far terrain |
| `maxDistance` | 8192 | 256 to 65536 | Reach in blocks |
| `bytesPerSecond` | 512000 | 16000 to 16000000 | For each player |
| `totalBytesPerSecond` | 0 | 0 to 1000000000 | Tiles sent to all players together, shared a message at a time in turn; 0 for no limit beyond each player's (FS3) |
| `maxQueue` | 1024 | 64 to 8192 | Keys waiting, each player |
| `maxSubscriptions` | 16384 | 256 to 65536 | Each player |
| `maxInFlight` | 8 | 1 to 64 | Reads and encodings at once, each player |
| `requestsPerSecond` | 20 | 1 to 100 | Messages read, each player |
| `generation` | true | | Generate unvisited terrain on request |
| `generationLevel` | 2 | 0 to 4 | Coarsest tile that triggers it (2 is 16 chunks a request) |
| `generationPermissionLevel` | 0 | 0 to 4 | Operator level a player needs for requests to generate; a permissions mod can decide instead through the node `aetheris.far.generate` (FS5) |
| `generationQueue` | 256 | 16 to 4096 | Chunks waiting, each player |
| `generationRadius` | 0 | 0 to 256 | Chunks round each player who asked for generation that the server makes, nearest first, as singleplayer's frontier does (FS2); 0 for none. Off unless set (the owner's decision of 2026-12-02, FS9): it makes real chunks in the save round every such player. `/aetheris far generate` makes an area instead |
| `generationInFlight` | 32 | 1 to 1024 | Chunks handed to the generator at once, whole server |
| `generationWaiting` | 4096 | 64 to 65536 | Chunks waiting to be made, whole server (FG4: `FarGeneration.Settings`) |
| `generationReads` | 512 | 1 to 4096 | Saved chunks read at once |
| `generationChunksAtOnce` | 0 | 0 to 256 | Most chunks the game generates for far terrain at once; 0 is half the processors, at least 2 |
| `generationTickMicros` | 1500 | 100 to 50000 | Server-thread time generation may take a tick |
| `generationNewChunks` | true | | Let the game generate chunks that do not exist (the save grows) |
| `generationFurthestChunks` | 1024 | 16 to 65536 | Waiting chunks further than this from every player are dropped |
| `generationTimeoutTicks` | 1200 | 100 to 72000 | Given up on after this |
| `generationRoughFirst` | true | | A rough tile from the terrain noise first (`RoughPass`) |
| `pushIntervalTicks` | 40 | 1 to 1200 | Debounce of change pushes |
| `sendUnderground` | false | | Send everything, caves included |
| `undergroundDepth` | 16 | 0 to 512 | Blocks below the surface still sent |
| `cacheMegabytes` | 32 | 0 to 1024 | Encoded tiles kept, each dimension |
| `serveThreads` | 2 | 1 to 16 | Encoding threads |
| `storeThreads` | 2 | 1 to 16 | Passed to `FarStore.open` |
| `storeCacheMegabytes` | 64 | 8 to 4096 | Decoded tiles each dimension's store keeps in memory (FT5); `cacheMegabytes` is serving's cache of encoded tiles |

Client side: `FarClientNet.wantGeneration(boolean)`, default true. There is no client config entry for it yet.

### Commands (FT2, FT3)

For operators of level 3 and over: `/aetheris far count <dimension> <from> <to>` (how many tiles cover an area of
columns, by level), `/aetheris far remove <dimension> <from> <to>`, `/aetheris far remove <dimension> all`, and
`/aetheris far age <dimension> <days>` (removes the chunks not seen for that many days of game time). And `/aetheris far generate <dimension> <centre> <radius>` generates every chunk round a column out to a radius in chunks (up to 512) that is not generated or seen already, nearest first, sharing the generator with players' requests and whether or not generation for players is on; `/aetheris far generate status` says how far each request has got, `/aetheris far generate stop` gives them up (FS9). Removing runs on
the store's threads and reports when done. Players subscribed to a removed tile are sent its change; the server has no
tile, so they keep what they have until it is made again.

## 5. Threads

| Thread | Does | Does not |
|---|---|---|
| Server thread | Once a tick: writes each player's position, tops up allowances, hands at most `generationInFlight` chunks to the generator. On chunk load: one call to capture; on chunk save: the chunk is noted, and captured once it has gone 30 s without being saved again (at most 5 minutes after the first save), or as it unloads (FG5) | Read, encode or send a tile |
| Network threads | Decode a message, validate its keys, file them in the player's queue | Read the store |
| `Aetheris far serve` (1) | The pump: starts reads in turn, sends what is ready | Encode |
| `Aetheris far encode N` | Strip underground, encode, fill the cache | |
| Client `Aetheris far decode` (1) | Decode tiles and hand them to the cache | |
| Client network thread | Pass arrays to the decode thread | Decode |

- Sending from the pump thread: `ServerCommonPacketListenerImpl.send` and `Connection.send` hand the packet to the
  channel's event loop when called from another thread (read in the sources, not run).
- Two players wanting the same tile at the same moment share one read and one encoding.
- An encoded tile's array goes from the encoder to the cache to every player's message without being copied. The
  one copy is into Netty's buffer when the packet is written.

## 6. Measured, and not measured

Measured with `FarServingMeasurements` (run with `AETHERIS_MEASURE=1`), on this machine, without a game. The store
was a map in memory and tiles were made up (one sky-lit run and three dark runs a column). One run:

| What | Result |
|---|---|
| Strip underground, one tile | 4.8 µs |
| Encode one tile, unstripped (1,829 bytes) | 102 µs |
| Strip then encode (364 bytes) | 28 µs |
| 50 players each asking for the same 4,096 tiles, cache off | 598,000 tiles/s, 7,303 messages, 12,961 store reads |
| The same, cache on | 884,000 tiles/s, 3,546 messages, 4,096 store reads |
| Server thread, `tick()` with 50 players and 204,800 subscriptions, idle | 43 µs average, including the once-a-second prune |
| Server thread, `tick()` during that load | 96 to 157 µs average |
| One store change announced to 50 players | about 1 µs |

Before sends were batched by the tick and reads shared, the same test gave 72,000 tiles/s in 200,000 messages with
204,800 reads. Both changes came from this measurement.

Not measured, because the game cannot be launched from here:

- Anything on a real server: the real store's disk, a real connection, a real client.
- What capture costs the server thread inside chunk saving.
- Bandwidth as seen on the wire (the allowance counts message bodies, not packet framing or compression).
- Memory in use for each player.
- Whether the mod loads on an installed dedicated server at all.

Dev commands for the lead:

- `./gradlew runServer -PdevGameDir=run-server` (the server in a folder of its own). The first start writes
  `eula.txt` there; set `eula=true`, and `online-mode=false` in `server.properties` so that the dev client can join.
- Join with `./gradlew runClientWorld -PdevJoin=localhost:25565 -PdevGameDir=run-join` (add `-PdevRemote` to drive it:
  joined to a server, the dev remote's `cmd` sends commands as the player, and `far` logs the link's figures).
- `runServer` uses the development classpath, but not the client's libraries: the build gives it LWJGL's own classes,
  which the Vulkan binding's module needs. It does **not** prove that an installed server loads the jar. For that: `./gradlew build`, install a NeoForge 21.1.248 server, put the jar in
  its `mods` folder and start it.

## 7. Verified APIs

Every name used was read in the decompiled 1.21.1 tree (`MC/` is `net/minecraft/`, `NF/` is
`net/neoforged/neoforge/`) or in FML's sources (`FML/`, from `loader-4.0.45-sources.jar` in the Gradle cache).

| API | Where verified |
|---|---|
| `RegisterPayloadHandlersEvent.registrar(String)`; it is a mod-bus event | `NF/network/event/RegisterPayloadHandlersEvent.java` |
| `PayloadRegistrar.optional()`, `executesOn(HandlerThread)`, `playToServer`, `playToClient` | `NF/network/registration/PayloadRegistrar.java` |
| `HandlerThread.NETWORK` | `NF/network/registration/HandlerThread.java` |
| Optional channels missing on one side are dropped; a version mismatch on a shared channel fails the connection | `NF/network/negotiation/NetworkComponentNegotiator.java` |
| `IPayloadContext.player()`; server side returns `ServerPlayer` | `NF/network/handling/IPayloadContext.java`, `ServerPayloadContext.java` |
| `ICommonPacketListener.hasChannel(Type)`, `send(CustomPacketPayload)` | `NF/common/extensions/ICommonPacketListener.java`, `IServerCommonPacketListenerExtension.java`, `IClientCommonPacketListenerExtension.java` |
| `CustomPacketPayload.Type`, `type()` | `MC/network/protocol/common/custom/CustomPacketPayload.java` |
| `StreamCodec.of(encoder, decoder)` | `MC/network/codec/StreamCodec.java` |
| `FriendlyByteBuf` `readVarInt`, `writeVarInt`, `readUUID`, `writeUUID`, `readUtf(int)`, `writeUtf(String, int)`, `readBytes(byte[])`, `writeBytes(byte[], int, int)` | `MC/network/FriendlyByteBuf.java` |
| Payload size limits 1,048,576 and 32,767 (for payloads the game does not know) | `MC/network/protocol/common/ClientboundCustomPayloadPacket.java`, `ServerboundCustomPayloadPacket.java` |
| Whole-packet limits 2,097,152 compressed, 8,388,608 uncompressed | `MC/network/CompressionDecoder.java` |
| Sending from another thread is handed to the event loop | `MC/network/Connection.java` (`sendPacket`), `MC/server/network/ServerCommonPacketListenerImpl.java` (`send`) |
| `ServerPlayer.connection`, `serverLevel()`; `Entity.getBlockX()`, `getUUID()` | `MC/server/level/ServerPlayer.java`, `MC/world/entity/Entity.java` |
| `MinecraftServer.getWorldPath(LevelResource)`, `getPlayerList()`; `PlayerList.getPlayers()` | `MC/server/MinecraftServer.java`, `MC/server/players/PlayerList.java` |
| `LevelResource.ROOT` | `MC/world/level/storage/LevelResource.java` |
| `DimensionType.getStorageFolder(ResourceKey<Level>, Path)`, `hasSkyLight()` | `MC/world/level/dimension/DimensionType.java` |
| `Level.dimension()`, `dimensionType()` | `MC/world/level/Level.java` |
| `ChunkAccess.getPersistedStatus()`, `getPos()`; `ChunkStatus.isOrAfter`, `FULL`; `ChunkPos.x`, `z` | `MC/world/level/chunk/ChunkAccess.java`, `LevelChunk.java`, `status/ChunkStatus.java`, `MC/world/level/ChunkPos.java` |
| `ChunkDataEvent.Save` posted on every chunk save | `NF/event/level/ChunkDataEvent.java`; posted at `MC/server/level/ChunkMap.java:764` |
| `ChunkEvent.Load` on the server | `NF/event/level/ChunkEvent.java`; posted at `MC/world/level/chunk/status/ChunkStatusTasks.java:215` |
| `LevelEvent.Unload` | `NF/event/level/LevelEvent.java`; posted at `MC/server/MinecraftServer.java:627` |
| `ServerAboutToStartEvent` (SERVER configs are loaded just before it), `ServerStoppedEvent`, `getServer()` | `NF/event/server/*.java`, `NF/server/ServerLifecycleHooks.java:92-99` |
| `ServerTickEvent.Post`, `getServer()` | `NF/event/tick/ServerTickEvent.java` |
| `PlayerEvent.PlayerLoggedInEvent`, `PlayerLoggedOutEvent`, `getEntity()` | `NF/event/entity/player/PlayerEvent.java` |
| `ModConfigSpec.Builder` `comment`, `translation`, `push`, `pop`, `define`, `defineInRange`, `build` | `NF/common/ModConfigSpec.java` |
| Config screen looks a setting up as `modid.configuration.<bare name>` unless it names a key | `NF/client/gui/ConfigurationScreen.java:554-557` |
| `NeoForge.EVENT_BUS` | `NF/common/NeoForge.java` |
| `@Mod` with `dist` defaulting to both; several entry classes for one mod; all-sides classes first | `FML/net/neoforged/fml/common/Mod.java`, `FML/net/neoforged/fml/javafmlmod/FMLJavaModLanguageProvider.java:33-34`, `FMLModContainer.java` |
| `ModConfig.Type.SERVER`: in the game's `config` folder (the world's `serverconfig` overrides it), loaded at server start, synced to clients | `FML/net/neoforged/fml/config/ModConfig.java` |
| `ModContainer.registerConfig(Type, IConfigSpec)` | `FML/net/neoforged/fml/ModContainer.java` |
| Dependency `side` accepts `CLIENT`, `SERVER`, `BOTH` | `FML/net/neoforged/neoforgespi/language/IModInfo.java` |
| Client: `Minecraft.level`, `player`, `gameDirectory`, `hasSingleplayerServer()`, `getCurrentServer()`, `execute` | `MC/client/Minecraft.java` |
| Client: `LocalPlayer.connection`; `ServerData.ip` | `MC/client/player/LocalPlayer.java`, `MC/client/multiplayer/ServerData.java` |
| Client: `ClientTickEvent.Post`, `ClientPlayerNetworkEvent.LoggingOut` | `NF/client/event/ClientTickEvent.java`, `ClientPlayerNetworkEvent.java` |

Not found or not confirmed:

- Which FML version NeoForge 21.1.248 resolves. 4.0.45 is the newest 4.x in the Gradle cache; 4.0.43 is there too.
- Whether a dedicated server's library set contains LWJGL. The sources cannot say. See the first risk below.
- `PermissionAPI`: not looked up, not used.
- The hashed seed is not reachable on the client without an access transformer (`BiomeManager`'s field is private),
  so it is not part of a cache's identity.

## 8. Risks

1. **The jar may not load on an installed dedicated server.** `build.gradle` puts `lwjgl-vulkan` inside the jar
   (jar-in-jar). Its module descriptor says `requires transitive org.lwjgl` (checked with `jar --describe-module`).
   A dedicated server does not, as far as I know, ship LWJGL, and then the module layer cannot be built. I could not
   test this. `build.gradle` is the lead's. It must be tried on an installed server before anything else is
   believed about server loading.
2. **The singleplayer short cut shares the server's store with the client.** The server closes it when it stops.
   `FarClientNet` detaches on `LoggingOut` and when the level goes away; if the integrated server stops first, the
   renderer could ask a closed store. `FarStore.request` on a closed store answers null today, which is safe.
3. **`FarStore.has` is called on the server thread** (once for each loaded chunk, and for each chunk fed to
   generation). Today it is a cache and index lookup. If storage ever makes it touch the disk, the server thread
   pays.
4. **Capture runs inside the game's chunk saving.** I call the capture interface on the server thread; what it
   costs there is capture's to keep small.
5. **A player's position is one tick stale** to the network threads. A request in the tick a player changes
   dimension may be served from the dimension just left. They were there a tick ago.
6. **SERVER configs are synced to clients.** Nothing secret is in ours.
7. **A world folder that is copied keeps its id.** Two servers running copies of one world share a client cache
   only if they also share an address.

## 9. Owner decisions needed

1. **Underground.** Implemented as a server setting, `sendUnderground`, default **off**: a tile is sent with every
   run down to the lowest one the sky's light reaches, plus runs that begin within `undergroundDepth` (16) blocks
   below that. Where anything was removed, the lowest kept run is extended to the tile's floor so that the depth of
   the first cave is not given away, and unused materials leave the palette so that it does not list ores.
   - Consequence: a large dark space under a roof more than 16 blocks thick is drawn solid from far away.
   - Dimensions without sky light (the Nether) are sent whole, because "open to the sky" means nothing there. The
     alternative is to send nothing for them. Please confirm or choose.
   - Singleplayer is not stripped: the client reads the store directly.
2. **One jar or two**, in the light of risk 1.
3. **Defaults**: reach 8,192 blocks, 512,000 bytes a second a player, generation on at level 2.
4. **Misbehaving clients** are throttled and never kicked. Say if a kick is wanted.
5. **A server that changes address** is downloaded again by its players. This is the price of risk-free cache
   identity (section 3). The alternative trusts the server's claimed id.

## 10. Not done

- **Colours from the client's textures** (FS1, done): see the Materials message. What is not done: an entry several
  blocks share is coloured as the commonest of them, and a client keeps the colours a tile arrived with.
- **Generation for coarse tiles** (FS2, done): a request still sets generation going only for tiles of level 0 to
  `generationLevel`, but the server also walks outward from each player whose client asked for generation, nearest
  chunks first, out to `generationRadius` chunks, and has every chunk it lacks or knows only roughly made, the rough
  pass first; coarse tiles are made from those. Beyond the radius, far terrain is what players have visited.
- **Paper or Spigot.** Out of scope; the protocol uses plain bytes and, but for the optional Materials message, no
  registry ids, so a plugin could speak it.
- **`STATUS_TOO_LARGE` has no test.** A tile over 2 MiB encoded cannot be made cheaply with the real codec.

## 11. Technical debt

- `FarStore` gives tiles, not bytes. With `sendUnderground` on, the server decodes from disk and encodes again for
  nothing. A `FarStore` method returning the stored bytes would remove that. With stripping on, encoding again is
  needed anyway.
- `FarTileCodec.decode(byte[])` needs an exact array, so a received tile is copied once out of the packet. A public
  `decode(byte[], offset, length)` exists package-private in the codec already.
- The encoded cache keys are boxed `Long`s.
- Serving does not remember which chunks it handed to the generator; the driver must count a repeated chunk once.
- `FarClientLink` asks again for refused keys every 10 seconds while they are within twice the server's reach.
- A LAN world joined without a server entry is filed under the address `unknown`.
- Folder names are not checked against Windows' reserved names (`con`, `nul`).

## 12. Wiring the lead must do

Nothing is needed for the server to load and serve: FML finds `AetherisCommon` by its annotation.

### a. Client (in `AetherisClient.install`, on the client, during mod construction)

```java
FarClientLink far = FarClientNet.install();
```

- `far` is the renderer's `FarTileSource`. It stays the same object across dimensions and servers.
- `far.onSwitched(runnable)`: called on the client thread when what is behind it changed. The renderer must drop
  every far tile it holds.
- `far.release(key)`: call when the renderer stops showing a tile, from any thread. Without it subscriptions end
  only by distance or when the furthest are dropped at seven eighths of the ceiling.
- `far.sink()`: where client capture hands tiles. Run client capture when `far.mode()` is `LOCAL`. It is harmless in
  `REMOTE`. In `SHARED` the sink discards.
- `far.stats()` and `FarServer.stats()`: one line each for the debug overlay.
- `FarClientNet.wantGeneration(boolean)` if a client setting is added.

### b. Capture on the server

`FarServer.chunkCapture(FarChunkCapture)`, once, from code reachable from `AetherisCommon` (so that
`CommonEntryTest` covers it). The adapter, given a server-side `ChunkCapture capture`:

```java
FarServer.chunkCapture((level, chunk, sink) -> {
	if (!SablePlots.isPlot(level, chunk.getPos().x, chunk.getPos().z))
		capture.capture(level, chunk, FarTile.KIND_SEEN, sink);
});
```

It is called on the server thread for full chunks: for a saved chunk once it has gone quiet or as it unloads (FG5), and on a chunk load when the store has no
tile for that chunk.

### c. Generation on the server

`FarServer.generationDriver(FarGenerationDriver)`. The adapter around `FarGeneration`:

- `request(dimension, x, z)` returns `generation.request(dimension, x, z)`.
- `pending()` returns `progress().waiting() + progress().reading() + progress().generating()`.
- `FarGeneration.Output.has` is `FarServer.store(dimension)` not null and `.has(new FarTileKey(0, x, z))`;
  `take` is `FarServer.store(dimension).accept(tile)` when not null.
- `FarGeneration` needs the `MinecraftServer`, so make it on `ServerAboutToStartEvent`, call `beforeTick` and
  `afterTick` from `ServerTickEvent.Pre` and `Post`, and close it on `ServerStoppingEvent`. `FarServer` closes the
  stores on `ServerStoppedEvent`, which is later.
- Both driver methods are called on the server thread, at most once a tick.
- The welcome says "generates" only if a driver was set when the hello arrived.

### d. Language file

`FarServerConfig` names its own translation keys. Add to `en_us.json` (names only; the config comments serve as
tooltips): `aetheris.configuration.far` and `aetheris.configuration.far.<name>` for each of `enabled`,
`maxDistance`, `bytesPerSecond`, `maxQueue`, `maxSubscriptions`, `maxInFlight`, `requestsPerSecond`, `generation`,
`generationLevel`, `generationQueue`, `generationInFlight`, `pushIntervalTicks`, `sendUnderground`,
`undergroundDepth`, `cacheMegabytes`, `serveThreads`, `storeThreads`.

### e. Build

The server run in section 6, and the installed-server trial in risk 1.

## 13. Test results

- Mine: 76 tests in 7 classes; 75 pass and 1 (`FarServingMeasurements`) is skipped unless asked for.
- Whole suite, one run at the end: 275 tests, 3 failed, 2 skipped. The three failures are
  `EngineControllerTest` (2) and `far/render/FarMesherTest` (1), in files other pieces were editing at the time.
- While I worked, `FarTileCodec.encode` returned garbage for the first tile on a thread that was larger than its
  scratch buffer (the array was read before the call that replaced it). Storage has since fixed it: the method now
  takes the length first, and my test that caught it passes.
