# 14. Aetheris's own far terrain

Date: 2026-11-29. Replaces the approach of `06b-far-terrain-from-distant-horizons.md` (Distant Horizons as the data source; numbered 13 until 2026-12-02).

## Decision

The owner looked at far terrain drawn from Distant Horizons' data and rejected it: trees and cliffs looked melted.
The cause was the data kept, not the shading: only the top of each column was stored, so a tree was a pillar from
crown to ground. The owner's decision, 2026-11-29: take Distant Horizons out and build our own, in four pieces
(generation, server component, storage, rendering), with these priorities:

1. It must not look melted.
2. Delicate, efficient shadow passes.
3. Distant clouds are shown.
4. Multi-threading and efficiency at all times. The frame budget is 5 ms at 3840×2160 (200 fps) for the whole engine.

Distant Horizons has been removed from the dev environment and nothing in the mod refers to it. Background on how it
works and what a replacement involves: `docs/research/2026-11-29-replacing-distant-horizons.md`. Its code is LGPL and
must not be copied or translated; the design below is our own.

## The contract between the four pieces

The code is the contract: `far/FarTileKey.java`, `far/FarTile.java`, `far/FarTileSource.java`, `far/FarTileSink.java`,
and the public methods of `far/store/FarStore.java` and `far/store/FarTileCodec.java`. A piece that needs the contract
changed says so in its report instead of changing it.

- **A tile** is 16 by 16 columns at one level of detail. Level 0 is one chunk, one block a column. Each level up
  doubles the column width; level n tile (x, z) covers the four level n-1 tiles (2x, 2z) to (2x+1, 2z+1). Levels 0 to 8.
- **A column** is a list of runs of solid material, highest first, with the gaps between them kept. A run has a bottom,
  a top, a material, and the sky and block light on top of it.
- **A material** is a colour seen from above, a colour seen from the side, flags (water, foliage, snow, liquid, built)
  and how much light it gives off. Materials are in the tile's own palette, so a tile needs no game registry to be
  stored, sent or drawn.
- **Kind and stamp.** A tile is rough, generated or seen, and carries the game time it was true at. A higher kind
  replaces a lower; within a kind the later stamp wins.
- **Flow.** Capture, generation and the network hand level-0 tiles to a `FarTileSink` (the store). The store keeps
  them, makes the coarser levels, and is the `FarTileSource` the renderer asks. Nothing waits: requests answer later,
  changes are announced to listeners.

## Who owns what

| Piece | Owns (may create and edit) | Delivers |
|---|---|---|
| Storage | `far/store/**`, its tests | On-disk store per dimension, compression, the coarser levels, cache, threads. Keeps `FarStore` and `FarTileCodec`'s public methods. |
| Generation | `integration/far/capture/**`, `integration/far/gen/**`, its tests | Chunk to level-0 tile (client and server), materials from block states, making unvisited terrain exist on a server level, measured rates. |
| Server component | `integration/far/net/**`, `integration/far/server/**`, the mod's common entry class, `neoforge.mods.toml`, its tests | Mod loads on a dedicated server; protocol; per-player serving with limits; client requester with fallback where the server lacks the mod. |
| Rendering | `far/render/**`, `shaders/far/**`, `terrain/TerrainRenderer.java`, `terrain/Far*.java` (to remove), shader libraries where far terrain needs them, its tests | Meshing from runs, levels of detail without seams, GPU buffers and culling, far shadows, distant clouds, haze. Only this piece launches the game. |
| Lead (main session) | Everything else, including `integration/AetherisClient.java` wiring between the pieces, and fixes from the 2026-11-29 reviews | Integration, measurement, the owner's validation. |

Layering (`LayeringTest`): `far/**` must not import Minecraft or NeoForge; only `integration/**`, `mixin/**` and the
mod's root package may.

Each piece writes a report to `docs/phases/05-own-far-terrain-<piece>.md`: what was built, what was measured, what is
not done, risks, debt, and any wiring the lead must do.

## Two jars (owner's decision, 2026-11-29)

The owner chose two jars over one: "one client and one server".

- **Client jar** (`aetheris-<mc>-<version>-client.jar`, the `jar` task): the whole mod, with the Vulkan binding
  inside it. It includes the server side as well, for the client's own integrated server.
- **Server jar** (`…-server.jar`, the `serverJar` task): only what `gradle/server-jar.txt` lists, which is the common
  entry class, the tile contract, the store, and capture, generation, the protocol and serving, without their client
  subpackages. No mixins, no graphics code, no Vulkan binding. Its own `neoforge.mods.toml` is
  `src/server/templates/META-INF/neoforge.mods.toml`.
- Both are the mod `aetheris`, so a game takes one or the other. Both in one mods folder is a duplicate mod.
- `ServerJarTest` holds the list closed: nothing in it may use a client class, a graphics library, a mixin, or one of
  the mod's own classes that is not in it too. `FarWiring` joins serving, capture and generation and is installed
  from the common entry class.

Why two: a real NeoForge 21.1.248 dedicated server was installed with the official installer and has no LWJGL jar in
its libraries at all (0 found), and the Vulkan binding the single jar carried declares that it requires LWJGL. Checked
on the built server jar: its 82 compiled classes name no LWJGL, client, blaze3d, mixin or engine graphics class.

**Started on that dedicated server, 2026-11-29** (the owner accepted Mojang's EULA for it): the mod loaded, reported
"Far terrain on", captured chunks into 18 region files, and logged no errors.
