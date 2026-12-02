# Phase 5, own far terrain: storage

Date: 2026-11-29. Design and contract: `docs/architecture/14-own-far-terrain.md`. This is the storage piece's report;
generation, the server component and rendering have their own.

## What was built

Everything is in `src/main/java/com/comedymonkey/aetheris/far/store/`, plain Java with no Minecraft, NeoForge or
new dependency. The public methods of `FarStore` and `FarTileCodec` are as the contract had them; two were added (see
"What the lead must wire").

| Part | File | What it does |
|---|---|---|
| Codec | `FarTileCodec.java` | A tile as bytes and back, versioned (version 2; the stand-in's version 1 is refused). Runs predicted from the neighbouring column, split into streams, deflated. Refuses malformed and hostile bytes with `IllegalArgumentException`. |
| Reduction | `FarReducer.java` | Makes a tile from the four of the level below. The rule is below and in the class comment. |
| Region file | `RegionFile.java` | 32 by 32 tiles of one level in one file, written so that a crash at any moment leaves it readable. |
| Store | `FarStore.java` | Cache with a byte budget, write-behind, the coarser levels built in passes, its own worker threads. |
| Tests | `src/test/java/.../far/store/` | `FarTileCodecTest` (12 tests), `FarReducerTest` (14), `FarStoreTest` (15), `Terrains` (made-up terrain), `FarStoreMeasurements` (prints figures; off unless asked for). |

How a tile moves through it:

1. `accept` checks the tile is well formed (throws `IllegalArgumentException` on the caller if not), and puts it in the
   cache if it `replaces` what is held, all on the calling thread, in about 1.5 microseconds; listeners are told there
   and then. If what it would replace is only on disk, the comparison is done on a worker instead, from the kind and
   stamp kept in the file's slot, without reading the old tile.
2. About a second later (sooner once 16 MB is waiting) workers encode and write it. Until then it cannot be dropped from
   the cache.
3. Taking a tile marks its parent as owed. A pass every 200 ms builds what is owed at level 1; level 2 every other
   pass, and so on to every sixteenth pass (3.2 s) from level 5 up. Each level is split among the workers and the next
   starts when it is done. A built tile is announced through `onChanged`, written like any other, and marks its own
   parent.
4. `request` answers at once from the cache, or hands the read to a worker and answers through the future. For a
   coarser tile that is owed, or missing while anything under it is owed, it answers what it has (null if nothing) and
   brings a pass on immediately for every level up to the one asked for.
5. `has` looks in the cache and then at one bit a tile that each region file keeps in memory. It never reads.

Tiles of any level can be handed in, not only level 0 (a client receiving coarse tiles from a server needs that). The
store orders tiles by a sequence number it gives each as it is taken; a built tile carries the latest number among
its children. A coarser tile is out of date exactly when a child has a later number, which gives three things:

- only the quarters whose child is newer are reduced again, the rest are copied from the tile being replaced;
- a coarse tile handed in from outside is not overwritten by older children the store already had, and a child that
  arrives later replaces just its quarter;
- on opening, the store reads every region file's slots and finds what is owed from the numbers alone. So `close`
  does not build what is still owed, and a killed game's unfinished levels are made the next time the store is opened.

A built tile's kind is the least of its parts' kinds and its stamp the latest of their stamps.

## The file format

One directory per dimension (the directory given to `open`). In it, `r.<level>.<x>.<z>.wrfar`, each holding the tiles
of one level whose x and z, shifted right by 5, are the file's. All numbers little-endian.

| Bytes | What |
|---|---|
| 0 to 63 | Header: `WRFT`, format (2 bytes, 1), level (1 byte), a spare byte, region x and z (4 each), rest zero. |
| 64 to 32,831 | 1,024 slots of 32 bytes, tile (x, z) at index `(z & 31) * 32 + (x & 31)`: record position in 64-byte sectors (4 bytes, 0 for none), encoded length (4), sequence number (8), stamp (8), kind (1), 3 spare, CRC-32 of the 28 bytes before (4). |
| 32,832 on | Records, each starting on a sector: the tile's x and z (4 each), CRC-32 of the encoded tile (4), the encoded tile. |

A tile is never written over: the new record goes into free sectors (first hole large enough), then the slot is pointed
at it in one 32-byte write, then the old sectors are free. Nothing read is trusted: a slot must pass its checksum, point
inside the file and not overlap an earlier slot's sectors; a record must carry the tile's own coordinates and pass its
checksum and the codec's checks. Whatever fails is treated as a tile the store does not have, and the slot is cleared
on disk. A file whose header is not ours is renamed `<name>.damaged` and begun again. Files that are not region files
are ignored.

The encoded tile (`FarTileCodec`, version 2): a version byte, a flags byte (bit 0: deflated), then the body, deflated
(raw, level 6) when that makes it smaller, with its inflated length in front. The body is the key, stamp, kind, the
palette (5 or 8 bytes a material), then five streams: each column's run count, and for each run its bottom, height,
material and light, each as the difference from the run at the same place, counting from the bottom, in the column to
the west. Counting from the bottom makes a tree's crown one extra run rather than a shift of every run. The class
comment has the exact layout.

Limits the codec imposes, which the contract does not state: at most 65,536 runs and 65,536 materials a tile, and kind
must be rough, generated or seen. The bits the contract calls spare are not kept.

## The reduction rule

A column of the coarser tile is a cell twice as wide. It is solid where the cell is mostly solid and open where it is
mostly open, decided at every height separately. For one new column, with the four columns under it:

1. Cut the height into slabs at every top and bottom of every run of the four.
2. A slab solid in three or four of them stays. A slab solid in one or none goes. So a lone tower, a trunk or one tall
   column does not become a pillar the width of the cell: it goes, and what is around it stays as it was.
3. Two of four is a tie: the slab stays if either solid column is something built there; stays if either is water, and
   goes if either open column has water next below (water wins both ways, so a two-block river and a shoreline through
   a cell stay water at the water's height); otherwise it stays at odd levels and goes at even ones, so that ties push
   the ground neither up nor down over many levels.
4. The slabs that stay form bodies with the air between them kept: crown above ground, overhang above beach. A gap is
   closed only when shorter than a sixteenth of the column's width: never below level 5; a 16-block gap survives to
   level 8.
5. Each body's top material is voted on by what each of the four columns shows from above there; ties go to built,
   then water, then the run nearest the body's top. The rest of the body is copied from one real column that is solid
   at the body's top (one with the winning material if there is one), cut to the body. Copying keeps a cliff face's
   layers (a block of grass, three of earth, stone) at their true thickness and makes no new materials.

Four identical columns come through unchanged.

Why this and not something else: the highest of four grows every tree into a block at each level (the melted look);
a mean height turns cliffs into ramps and fills the air under crowns; blending colours would give every column its own
material.

What it gives, as tested in `FarReducerTest`: a lone tree reduced level by level keeps its crown apart from the ground
at levels 1 (eight cells) and 2 (one cell) and is gone at level 3, never a pillar; a forest canopy stays a layer above the ground to level 6; a cliff's columns
are at the top or the bottom, never between, with grass on top either way; an overhang keeps its air; a shoreline cell
is water at the water's height; a one-block puddle does not flood its cell; a plank wall one block thick survives where
bare rock of the same shape does not.

What it costs: anything narrower than half a cell is lost at that level. A trunk goes at level 1, leaving its crown
standing on air; a lone tree goes at level 3; a one-block-wide tower goes at level 1 however tall or however built.
Thin sparse things do not tint what is under them, so open woodland reads as bare ground a few levels up.

## Measurements

One run of `FarStoreMeasurements` on this machine (32 logical processors, NVMe, Windows 11), while the three other
agents were building and testing in the same tree, so the timings are on the slow side and noisy. The terrain is
made up (`Terrains`): hills, water in the hollows, trees on about a third of the 7-block squares, 4.09 runs a column.
Real captured chunks will differ; nothing here has been measured on them.

Codec, one thread, average of 4,096 chunks:

| Body | Bytes a tile | Encode | Decode |
|---|---|---|---|
| Plain arrays (the stand-in) | 9,468 | | |
| Streams, not deflated | 4,493 | 7.5 µs | 8.7 µs |
| Deflate level 1 | 456 | 27 µs | 15 µs |
| Deflate level 4 | 362 | 36 µs | 16 µs |
| **Deflate level 6 (used)** | **329** | **64 µs** | **17 µs** |
| Deflate level 9 | 319 | 358 µs | 13 µs |

Level 6 was chosen: tiles are encoded once and off the caller's thread, and bytes are paid for on disk and on the
network. Level 4 is the one to switch to if encoding ever limits anything (`FarTileCodec.DEFLATE_LEVEL`; the decoder
does not care).

Reduction, one thread:

| Level | Time a tile | Runs a column | Encoded bytes | Ground against the mean height of what the column covers |
|---|---|---|---|---|
| 1 | 59 µs | 4.10 | 454 | +0.07 blocks, 0.11 apart on average |
| 2 | 82 µs | 4.07 | 600 | -0.07, 0.15 |
| 3 | 93 µs | 4.02 | 705 | +0.15, 0.26 |
| 4 | 93 µs | 3.99 | 814 | -0.29, 0.42 |
| 5 | 231 µs (4 tiles) | 3.98 | 977 | +0.06, 0.83 |
| 6 | 165 µs (1 tile) | 3.97 | 1,094 | -1.26, 1.45 |

All 1,365 tiles above 64 by 64 chunks: 90 ms on one thread.

Store, 4,096 tiles, cache large enough for all of them, best of four runs:

| Workers | Written, tiles/s | Read, tiles/s | 64×64 chunks in, to every level built and written |
|---|---|---|---|
| 1 | 13,657 | 50,781 | 599 ms |
| 2 | 22,301 | 78,342 | 326 ms |
| 4 | 37,147 | 141,965 | 187 ms |
| 8 | 42,579 | 176,706 | 149 ms |

"Written" is from the first `accept` to the last tile on disk (tiles handed in under level-8 keys, so that nothing is
built). "Read" is from the first `request` to the last answer, from a store just opened, with the files in the
operating system's cache; reads from a cold disk were not measured. The last column is 4,096 chunks plus the 1,367
coarser tiles (levels 1 to 8).

Writing alone, by number of workers, after FAR6 grouped a flush's tiles by region (review FT6;
`FarStoreMeasurements.writes`, 2026-12-02, 32 processors, Windows, best of five, two runs each). 4,096 tiles under
level-8 keys, so that nothing is built: "together" is 4 region files (tiles arriving in one place), "spread" is 256
files of 16. Before is the same harness on the commit before FAR6:

| Workers | Together, before | Together, after | Spread, before | Spread, after |
|---|---|---|---|---|
| 1 | 15,200-15,300 | 17,500-18,200 | 11,300-12,400 | 13,000-13,500 |
| 2 | 28,000-30,100 | 33,200-34,400 | 19,100 | 24,500-25,200 |
| 4 | 47,600-50,600 | 63,400-64,600 | 26,600-27,500 | 38,800-40,100 |
| 8 | 46,600-52,200 | 105,800-111,700 | 37,700-42,800 | 52,400-57,900 |
| 16 | 52,800-58,500 | 127,600-127,900 | 53,700-56,700 | 77,500-82,000 |

Before, writing into a few files stopped scaling at four workers: each tile was a claim, a record write and a slot
write under the file's lock, with the table of regions locked for every tile as well. A region's tiles are now one claim,
one write of records and one of slots, and eight workers write about twice as fast. Spread over many files the cost is
mostly in opening them. The machine was running other builds at the same time, so the figures are a range.

Other figures:

- `accept` on the calling thread: 1.5 to 1.9 µs a tile.
- `has`: 35 ns for a cached tile, 51 ns for one only on disk, 59 ns for one the store lacks. `request` of a cached
  tile: 123 ns.
- Heap held for a cached tile: 9,887 bytes measured, 9,875 by the cache's own count. A decoded tile is thirty times
  its size on disk; the default cache of 64 MB is about 6,500 tiles.
- On disk, 4,096 chunks with every level: 2,603 KB in 12 files (about 0.64 KB a chunk all told, of which 384 KB is the
  12 files' slot tables).
- Opening: 1.5 to 2.4 ms for those 12 files. For 1,368 region files (one tile each, the worst case for files per
  tile), open and close took 327 ms with 1 worker, 145 ms with 4, 120 ms with 8.

## Verification

- `./gradlew test --tests "com.comedymonkey.aetheris.far.store.*"`: 41 tests pass, 1 skipped (the measurements).
  Run four times over without a failure.
- The whole `./gradlew test`, run at the end: 275 tests, 3 failed, 2 skipped. The three failures are not in this
  piece: `EngineControllerTest.theReportSaysWhatIsRunningOrWhyNot`,
  `EngineControllerTest.switchesOnWhenEnabledAndOffAgainLeavingNothingBehind` and
  `far.render.FarMesherTest.theMadeUpWorldIsWellFormedAtEveryLevelAndHasItsDifficulties` (that one checks rendering's
  own made-up source and does not use the store). `LayeringTest` passes.
- Nothing was run in the game.

Tested: round trips including an empty tile, the limits of height, palette and light, and 200-run columns; every
prefix of an encoding, every single-bit flip, 40,000 random damages and 50,000 random inputs either refused or
decoding to a sound tile; a size lie and a deflate bomb; the replace rule with what is held in memory, only on disk,
and from an earlier run; a region file cut at eleven lengths; files of rubbish, a file under another's name, slots
pointing at the wrong records; levels deleted or left stale and rebuilt on opening; a cache far too small; eight
threads handing in and asking at once.

## What is not done

- Region files are compacted (FT1): one that has been idle for ten seconds with at least 64 KB and a quarter of its
  length in holes is written again whole, its live records one after another, into a file beside it, forced to the
  disk and moved over it in one step; until the move the old file is untouched. The free end is given back whenever a
  file is closed (FAR12). Freed sectors are reused meanwhile, first hole large enough.
- Tiles can be removed (FT2): `remove(minBlockX, minBlockZ, maxBlockX, maxBlockZ)` takes every tile covering an area at
  every level, and makes the coarser tiles that reach outside it again from what is left below; `removeAll()` empties
  the dimension; `removeOlderThan(stamp)` ages out the chunks not seen since a game time and remakes the tiles above
  them. Each runs on the store's workers while no pass is building, answers how many tiles went, and tells the
  listeners of each key as of a change. A write already under way for a removed tile does not bring it back: the
  store says, as the slot is about to be pointed at the record, whether the tile is still the one it holds. A coarser
  tile handed in from outside (a server's, in a client's cache) that reaches outside a removed area is lost with it,
  having no children to be made again from. On a server: `/aetheris far count|remove|age` (operators of level 3).
- `list(level, minX, minZ, maxX, maxZ)` gives the tiles held in an area (FT3), from the cache and the bits each region
  keeps, without reading a tile.
- Nothing stops two games opening the same directory. Within one game it is handled: opening a directory that is
  already open gives the same store, closed when each opener has closed it.
- The disk is forced only on `close`. A killed game loses at most what was not yet written (about a second's tiles).
  A power cut can lose whatever the operating system had not written, and can lose a tile whose old sectors were
  reused; the store still opens and treats those tiles as missing.
- `open` and `close` wait: see the figures above for opening; closing writes what is waiting and forces each open
  file to disk, which was not measured on a slow disk.
- The cache budget is a parameter of a second `open`, not yet a setting.
- Write throughput flattened between 4 and 8 workers; FAR6 and FT6 found and measured the cause (see above): every
  tile was two writes to one file behind three locks. Writing now scales to 16 workers.
- The reduction takes about 60 to 90 µs a tile, which is more than I expected; it was not profiled.
- Light is copied with the runs, not averaged.

## Risks

- **The figures are from made-up terrain.** If capture keeps caves or many thin runs, tiles will be larger and slower
  in proportion to their runs. The first real numbers should come from generation's tiles.
- **A sender can pin a tile.** A tile with a stamp far in the future cannot be replaced within its kind. The codec
  cannot check that; whoever takes tiles from the network must cap the stamp at the present.
- **Floating crowns at level 1.** The trunk is a quarter of its cell and goes. If level 1 is drawn close enough for
  that to show, the fix is in the renderer's choice of where level 1 starts, or a rule for supports in the reducer.
- **A coarse tile is as rough as its roughest part.** One rough chunk makes every tile above it rough. Anything that
  reads kind on coarse tiles to decide what to generate should know that.
- **A change to the reduction rule does not rebuild existing coarse tiles.** They carry no mark of which rule made
  them. Until that exists, changing the rule means deleting the `r.1.*` to `r.8.*` files (they are then rebuilt on
  opening).
- **One test has a time limit**: that a level-6 tile asked for is built within 2 seconds. It passed every run here
  with the machine busy, but it is the one to suspect if a store test ever fails on a slow machine.

## Technical debt

- `FarStore.settle()` (wait until everything owed is built and written) is package-private, for the tests. If the
  game wants to flush on a world save it should become a proper public method, without the 1 ms polling.
- `RegionFile` allocates a 32 KB buffer each time a file's slots are read.
- The pass's cadence (200 ms, doubling to 3.2 s) and the write-behind delay (1 s) are constants chosen by reasoning,
  not tuned against the renderer.
- `FarStoreMeasurements` is switched on by an environment variable because `build.gradle` is not mine to add a
  system property or a tag to.

## What the lead must wire

- **One store per dimension directory**, opened when a world is joined or a server level loads and closed when it is
  left. Suggested places: a folder per dimension under the world's own folder on the server side, and under a
  per-server folder in the game directory on a client connected to a server. In singleplayer the client and the
  integrated server may open the same directory and will share one store.
- **Threads.** The `threads` given to `open` are the store's own workers. Two to four is enough on these figures; they
  run a little below normal priority.
- **Added public methods**, neither changing an existing one: `FarStore.open(Path, int, long cacheBytes)` and the
  constant `FarStore.DEFAULT_CACHE_BYTES` (64 MB).
- **Behaviour the other pieces should know:**
  - `accept` takes tiles of any level and throws `IllegalArgumentException` for a malformed tile, on the caller.
  - `onChanged` listeners are called on the thread that called `accept` when the tile is taken there, otherwise on a
    store worker. They must be quick.
  - `has` is false for a coarser tile that is owed but not yet built; `request` for it is what brings it on.
  - `request` for a tile whose record turns out damaged answers null, after which `has` is false and the tile can be
    supplied again.
  - `FarTileCodec.decode` rejects kinds other than the three, and more than 65,536 runs or materials.
- **To run the measurements:** `AETHERIS_MEASURE=1 ./gradlew test --tests
  "com.comedymonkey.aetheris.far.store.FarStoreMeasurements"` from Git Bash; the figures go to
  `build/reports/far-store-measurements.txt`.

## Changes to the contract I would like

Not made, since the contract is not mine to change:

1. **`FarTileKey.hashCode`.** The record's generated hash is in effect `31 * (31 * level + x) + z`, so neighbouring
   tiles collide in any hash map (4,096 neighbouring keys give about 2,000 distinct values). A mixing hash in the
   record would speed up every map keyed by it, the store's cache and the renderer's alike.
2. **State that `FarTileSink.accept` may be given any level**, and that it throws on a malformed tile.
3. **State the limits** of 65,536 runs and materials a tile, or agree others.
4. **A way to say a tile is gone**, if generation or the server ever needs to withdraw one.
