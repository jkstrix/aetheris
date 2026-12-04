package com.comedymonkey.aetheris.far.store;

import static com.comedymonkey.aetheris.far.store.Terrains.assertSameTile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.testing.Measuring;

@Timeout(120)
class FarStoreTest {
	@TempDir
	Path directory;

	private static FarTile ask(FarStore store, FarTileKey key) throws Exception {
		return store.request(key).get(30, TimeUnit.SECONDS);
	}

	private static FarTileKey chunk(int x, int z) {
		return new FarTileKey(0, x, z);
	}

	@Test
	void aTileHandedInCanBeAskedForAtOnceAndAfterReopening() throws Exception {
		FarTile tile = Terrains.chunk(3, -2);
		List<FarTileKey> told = new ArrayList<>();
		try (FarStore store = FarStore.open(directory, 2)) {
			assertFalse(store.has(tile.key()));
			assertNull(ask(store, tile.key()));
			AutoCloseable listening = store.onChanged(told::add);
			store.accept(tile);
			// told on this thread, before accept returned
			assertEquals(List.of(tile.key()), told);
			listening.close();
			store.accept(Terrains.chunk(40, 40));
			assertEquals(1, told.size());
			assertTrue(store.has(tile.key()));
			assertSameTile(tile, ask(store, tile.key()));
			assertFalse(store.has(chunk(3, -3)));
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			assertTrue(store.has(tile.key()));
			assertFalse(store.has(chunk(3, -3)));
			assertSameTile(tile, ask(store, tile.key()));
			assertNull(ask(store, chunk(3, -3)));
		}
	}

	@Test
	void aTileCapturedAgainUnchangedIsNotAnnouncedButKeepsItsNewerStamp() throws Exception {
		FarTileKey key = chunk(7, -3);
		FarTile first = Terrains.tile(key, 100, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(70, Terrains.GRASS));
		FarTile again = Terrains.tile(key, 200, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(70, Terrains.GRASS));
		FarTile staleButDifferent = Terrains.tile(key, 150, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(90, Terrains.SAND));
		FarTile changed = Terrains.tile(key, 300, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(71, Terrains.GRASS));
		List<FarTileKey> told = new ArrayList<>();
		try (FarStore store = FarStore.open(directory, 2)) {
			store.accept(first);
			AutoCloseable listening = store.onChanged(told::add);
			store.accept(again);
			// nothing changed: nobody told (so nothing meshed again or reduced), and counted as such
			assertEquals(List.of(), told);
			assertEquals(1, store.unchangedTiles());
			// the newer stamp is held, so a tile older than it that says something else cannot win
			assertEquals(200, ask(store, key).stamp());
			store.accept(staleButDifferent);
			assertSameTile(again, ask(store, key));
			assertEquals(List.of(), told);
			// a real change is taken and told as before
			store.accept(changed);
			assertEquals(List.of(key), told);
			assertSameTile(changed, ask(store, key));
			listening.close();
		}
		// and what is written is the latest
		try (FarStore store = FarStore.open(directory, 2)) {
			assertSameTile(changed, ask(store, key));
		}
	}

	@Test
	void anUnchangedTileReplacingOneNotYetWrittenIsStillWritten() throws Exception {
		FarTileKey key = chunk(-4, 9);
		FarTile first = Terrains.tile(key, 10, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(64, Terrains.GRASS));
		FarTile again = Terrains.tile(key, 20, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(64, Terrains.GRASS));
		try (FarStore store = FarStore.open(directory, 2)) {
			// straight after the first, before anything can have been written
			store.accept(first);
			store.accept(again);
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			FarTile held = ask(store, key);
			assertSameTile(again, held);
			assertEquals(20, held.stamp());
		}
	}

	@Test
	void aMalformedTileIsRefusedOnTheSpot() {
		int[] starts = new int[FarTile.COLUMNS + 1];
		java.util.Arrays.fill(starts, 1, starts.length, 2);
		FarTile upsideDown = new FarTile(chunk(0, 0), starts, new long[] {FarTile.run(0, 10, 0, 0, 0), FarTile.run(20, 30, 0, 0, 0)}, new long[] {Terrains.STONE}, 0,
			FarTile.KIND_SEEN);
		try (FarStore store = FarStore.open(directory, 1)) {
			assertThrows(IllegalArgumentException.class, () -> store.accept(upsideDown));
			assertFalse(store.has(chunk(0, 0)));
		}
	}

	/** Kind first, then stamp, whether what is held is in memory, only on disk in an open store, or from an earlier run. */
	@Test
	void aTileReplacesOnlyWhatItShould() throws Exception {
		FarTileKey key = chunk(5, 5);
		FarTile generated = Terrains.tile(key, 100, FarTile.KIND_GENERATED, (x, z) -> Terrains.ground(70, Terrains.GRASS));
		FarTile rough = Terrains.tile(key, 900, FarTile.KIND_ROUGH, (x, z) -> Terrains.ground(71, Terrains.GRASS));
		FarTile olderGenerated = Terrains.tile(key, 50, FarTile.KIND_GENERATED, (x, z) -> Terrains.ground(72, Terrains.GRASS));
		FarTile newerGenerated = Terrains.tile(key, 100, FarTile.KIND_GENERATED, (x, z) -> Terrains.ground(73, Terrains.GRASS));
		FarTile seen = Terrains.tile(key, 1, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(74, Terrains.GRASS));

		// in memory
		try (FarStore store = FarStore.open(directory.resolve("memory"), 2)) {
			store.accept(generated);
			store.accept(rough);
			store.accept(olderGenerated);
			assertSameTile(generated, ask(store, key));
			// the same stamp is enough
			store.accept(newerGenerated);
			assertSameTile(newerGenerated, ask(store, key));
			store.accept(seen);
			store.accept(newerGenerated);
			assertSameTile(seen, ask(store, key));
		}

		// on disk only: a cache with room for nothing, so that what is held has to be compared from its slot
		Path disk = directory.resolve("disk");
		try (FarStore store = FarStore.open(disk, 2, 0)) {
			store.accept(generated);
			store.settle();
			assertEquals(0, store.cachedTiles());
			assertTrue(store.has(key));
			store.accept(rough);
			store.accept(olderGenerated);
			store.settle();
			assertSameTile(generated, ask(store, key));
			store.settle();
			store.accept(newerGenerated);
			store.settle();
			assertSameTile(newerGenerated, ask(store, key));
		}
		// from an earlier run
		try (FarStore store = FarStore.open(disk, 2)) {
			store.accept(rough);
			store.accept(olderGenerated);
			store.settle();
			assertSameTile(newerGenerated, ask(store, key));
			store.accept(seen);
			store.settle();
			assertSameTile(seen, ask(store, key));
		}
		try (FarStore store = FarStore.open(disk, 2)) {
			assertSameTile(seen, ask(store, key));
		}
	}

	@Test
	void theCoarserLevelsAreMadeAndAnnounced() throws Exception {
		Set<FarTileKey> told = ConcurrentHashMap.newKeySet();
		try (FarStore store = FarStore.open(directory, 4)) {
			store.onChanged(told::add);
			for (int z = 0; z < 8; z++)
				for (int x = 0; x < 8; x++)
					store.accept(Terrains.chunk(x, z, 10 + x, x == 0 && z == 0 ? FarTile.KIND_GENERATED : FarTile.KIND_SEEN));
			store.settle();
			for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++) {
				int side = Math.max(1, 8 >> level);
				for (int z = 0; z < side; z++)
					for (int x = 0; x < side; x++) {
						FarTileKey key = new FarTileKey(level, x, z);
						assertTrue(store.has(key), key.toString());
						assertTrue(told.contains(key), key.toString());
						FarTile tile = ask(store, key);
						assertNotNull(tile, key.toString());
						FarTileCodec.check(tile);
						assertEquals(key, tile.key());
						// the latest stamp of what it is made from, and the least kind
						assertEquals(level >= 3 ? 17 : 10 + x * (1 << level) + (1 << level) - 1, tile.stamp(), key.toString());
						assertEquals(x == 0 && z == 0 ? FarTile.KIND_GENERATED : FarTile.KIND_SEEN, tile.kind(), key.toString());
					}
				assertFalse(store.has(new FarTileKey(level, 1 + (8 >> level), 0)));
			}
			// a level-1 tile is exactly what the rule makes of its four chunks
			FarTile expected = FarReducer.reduce(new FarTileKey(1, 2, 1),
				new FarTile[] {Terrains.chunk(4, 2), Terrains.chunk(5, 2), Terrains.chunk(4, 3), Terrains.chunk(5, 3)}, null, 15, FarTile.KIND_SEEN);
			assertSameTile(expected, ask(store, new FarTileKey(1, 2, 1)));
			// in a level-4 tile only the quarter there are chunks under has anything in it
			FarTile wide = ask(store, new FarTileKey(4, 0, 0));
			assertTrue(Terrains.runs(wide, 3, 3) > 0);
			assertEquals(0, Terrains.runs(wide, 8, 3));
		}
		// and they were written
		try (FarStore store = FarStore.open(directory, 4)) {
			for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++)
				assertNotNull(ask(store, new FarTileKey(level, 0, 0)));
		}
	}

	@Test
	void askingForACoarserTileNotYetMadeAnswersNullThenAnnouncesIt() throws Exception {
		try (FarStore store = FarStore.open(directory, 2)) {
			FarTileKey wanted = new FarTileKey(6, 0, 0);
			CountDownLatch announced = new CountDownLatch(1);
			store.onChanged(key -> {
				if (key.equals(wanted))
					announced.countDown();
			});
			store.accept(Terrains.chunk(1, 1));
			// level 6 is not due for seconds, and nothing has run yet: the answer is null, and asking brings the building on
			assertNull(ask(store, wanted));
			long asked = System.nanoTime();
			assertTrue(announced.await(30, TimeUnit.SECONDS));
			// (unasked, level 6 comes at the store's sixteenth pass, up to 3.2 s on; held only in a run of measuring, where a
			// busy machine is not taken for a slow store: testing.Measuring)
			if (Measuring.on())
				assertTrue(System.nanoTime() - asked < 2_000_000_000L, "built when asked for, not when its turn came");
			assertNotNull(ask(store, wanted));
		}
	}

	@Test
	void aNewerChunkBringsEveryLevelAboveItUpToDate() throws Exception {
		try (FarStore store = FarStore.open(directory, 2)) {
			for (int z = 0; z < 2; z++)
				for (int x = 0; x < 2; x++)
					store.accept(Terrains.tile(chunk(x, z), 1, FarTile.KIND_SEEN, (cx, cz) -> Terrains.ground(64, Terrains.GRASS)));
			store.settle();
			assertEquals(64, Terrains.top(ask(store, new FarTileKey(1, 0, 0)), 12, 3));
			store.accept(Terrains.tile(chunk(1, 0), 2, FarTile.KIND_SEEN, (cx, cz) -> Terrains.ground(90, Terrains.SAND)));
			store.settle();
			FarTile above = ask(store, new FarTileKey(1, 0, 0));
			assertEquals(90, Terrains.top(above, 12, 3));
			assertEquals(64, Terrains.top(above, 3, 3));
			assertEquals(64, Terrains.top(above, 12, 12));
			assertEquals(2, above.stamp());
			assertEquals(90, Terrains.top(ask(store, new FarTileKey(4, 0, 0)), 1, 0));
			assertEquals(64, Terrains.top(ask(store, new FarTileKey(4, 0, 0)), 0, 1));
		}
	}

	@Test
	void aCoarserTileHandedInIsKeptUntilAChildIsNewer() throws Exception {
		// what a client gets from a server: a coarse tile with nothing under it
		FarTileKey key = new FarTileKey(1, 0, 0);
		FarTile sent = Terrains.tile(key, 500, FarTile.KIND_GENERATED, (x, z) -> Terrains.ground(80, Terrains.SAND));
		try (FarStore store = FarStore.open(directory, 2)) {
			store.accept(Terrains.tile(chunk(0, 0), 1, FarTile.KIND_GENERATED, (x, z) -> Terrains.ground(64, Terrains.GRASS)));
			store.settle();
			assertEquals(64, Terrains.top(ask(store, key), 2, 2));
			store.accept(sent);
			store.settle();
			// the chunk the store already had is older than the tile sent, and does not overwrite its quarter
			assertSameTile(sent, ask(store, key));
			assertEquals(80, Terrains.top(ask(store, new FarTileKey(2, 0, 0)), 1, 1));
			// a chunk that arrives afterwards replaces its quarter and no other
			store.accept(Terrains.tile(chunk(1, 1), 600, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(64, Terrains.GRASS)));
			store.settle();
			FarTile mixed = ask(store, key);
			assertEquals(80, Terrains.top(mixed, 2, 2));
			assertEquals(80, Terrains.top(mixed, 12, 2));
			assertEquals(64, Terrains.top(mixed, 12, 12));
			assertEquals(600, mixed.stamp());
			assertEquals(FarTile.KIND_GENERATED, mixed.kind());
		}
	}

	private static List<FarTile> fill(Path directory, int side) {
		List<FarTile> tiles = new ArrayList<>();
		try (FarStore store = FarStore.open(directory, 4)) {
			for (int z = 0; z < side; z++)
				for (int x = 0; x < side; x++) {
					tiles.add(Terrains.chunk(x - side / 2, z - side / 2));
					store.accept(tiles.get(tiles.size() - 1));
				}
			store.settle();
		}
		return tiles;
	}

	private static List<Path> files(Path directory) throws IOException {
		try (Stream<Path> files = Files.list(directory)) {
			return files.filter(path -> path.getFileName().toString().endsWith(".wrfar")).sorted().toList();
		}
	}

	private static void copy(Path from, Path to) throws IOException {
		Files.createDirectories(to);
		for (Path file : files(from))
			Files.copy(file, to.resolve(file.getFileName()));
	}

	@Test
	void tilesAreGroupedIntoFewFiles() throws Exception {
		fill(directory, 40);
		// 1,600 chunks across four regions of level 0, and their 500-odd coarser tiles: nine levels, a handful of files each
		List<Path> files = files(directory);
		assertTrue(files.size() <= 4 + 4 * FarTileKey.MAX_LEVEL, files.toString());
		long bytes = 0;
		for (Path file : files)
			bytes += Files.size(file);
		assertTrue(bytes < 4L << 20, "bytes on disk: " + bytes);
	}

	/** A file cut off at any length, as a write that never finished leaves it, still opens, and what it has is whole. */
	@Test
	void aFileCutShortStillOpensAndLosesOnlyWhatWasCut() throws Exception {
		Path whole = directory.resolve("whole");
		List<FarTile> tiles = fill(whole, 24);
		Path level0 = files(whole).stream().filter(file -> file.getFileName().toString().equals("r.0.0.0.wrfar")).findFirst().orElseThrow();
		long size = Files.size(level0);
		long[] cuts = {0, 1, 63, 64, 100, RegionFile.FILE_HEADER + 7 * RegionFile.SLOT + 5, RegionFile.DATA_START - 1, RegionFile.DATA_START, RegionFile.DATA_START + 100,
			RegionFile.DATA_START + (size - RegionFile.DATA_START) / 2, size - 1};
		for (long cut : cuts) {
			Path damaged = directory.resolve("cut" + cut);
			copy(whole, damaged);
			try (FileChannel file = FileChannel.open(damaged.resolve(level0.getFileName()), StandardOpenOption.WRITE)) {
				file.truncate(cut);
			}
			int kept = 0, lost = 0;
			try (FarStore store = FarStore.open(damaged, 3)) {
				for (FarTile tile : tiles) {
					FarTile read = ask(store, tile.key());
					if (read == null) {
						lost++;
						assertFalse(store.has(tile.key()), "a tile that cannot be read is not claimed");
						assertTrue(tile.key().x() >= 0 && tile.key().z() >= 0, "only the file that was cut lost anything");
					} else {
						kept++;
						assertSameTile(tile, read);
					}
				}
				assertEquals(144, lost + (kept - 432), "cut at " + cut);
				if (cut <= RegionFile.DATA_START)
					assertEquals(144, lost, "cut at " + cut);
				if (cut == size - 1)
					assertEquals(1, lost);
				// it is a working store: what was lost can be handed in again, and the levels above follow
				for (FarTile tile : tiles)
					if (!store.has(tile.key()))
						store.accept(tile);
				store.settle();
				for (FarTile tile : tiles)
					assertSameTile(tile, ask(store, tile.key()));
				assertNotNull(ask(store, new FarTileKey(5, 0, 0)));
			}
			try (FarStore store = FarStore.open(damaged, 3)) {
				for (FarTile tile : tiles)
					assertSameTile(tile, ask(store, tile.key()));
			}
		}
	}

	@Test
	void filesOfRubbishAreSetAsideNotFatal() throws Exception {
		List<FarTile> tiles = fill(directory, 8);
		Random random = new Random(1);
		byte[] rubbish = new byte[50_000];
		random.nextBytes(rubbish);
		Files.write(directory.resolve("r.0.0.0.wrfar"), rubbish);
		// another region's file under this one's name
		Files.copy(directory.resolve("r.1.-1.-1.wrfar"), directory.resolve("r.1.0.0.wrfar"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		Files.write(directory.resolve("r.0.5.5.wrfar"), new byte[0]);
		Files.write(directory.resolve("r.9.0.0.wrfar"), rubbish);
		Files.write(directory.resolve("notes.txt"), rubbish);
		Files.write(directory.resolve("r.0.x.0.wrfar"), rubbish);
		// slots that are plausible but point at records that are not the tiles': a whole file's slots moved along by one
		byte[] shifted = Files.readAllBytes(directory.resolve("r.0.-1.-1.wrfar"));
		System.arraycopy(shifted, RegionFile.FILE_HEADER, shifted, RegionFile.FILE_HEADER + RegionFile.SLOT, RegionFile.TILES * RegionFile.SLOT - RegionFile.SLOT);
		Files.write(directory.resolve("r.0.-1.-1.wrfar"), shifted);

		try (FarStore store = FarStore.open(directory, 2)) {
			int kept = 0;
			for (FarTile tile : tiles) {
				FarTile read = ask(store, tile.key());
				if (read != null) {
					assertSameTile(tile, read);
					kept++;
				} else
					assertFalse(store.has(tile.key()));
			}
			// the two untouched level-0 files, 16 tiles each
			assertTrue(kept >= 32, "kept " + kept);
			assertTrue(Files.exists(directory.resolve("r.0.0.0.wrfar.damaged")));
			for (FarTile tile : tiles)
				store.accept(tile);
			store.settle();
			for (FarTile tile : tiles)
				assertSameTile(tile, ask(store, tile.key()));
			assertNotNull(ask(store, new FarTileKey(1, 0, 0)));
		}
	}

	/** What a killed game leaves: chunks written, the levels above them not, or older than the chunks. */
	@Test
	void coarserLevelsLeftUnmadeAreMadeOnReopening() throws Exception {
		List<FarTile> tiles = fill(directory, 8);
		for (Path file : files(directory))
			if (!file.getFileName().toString().startsWith("r.0.") && !file.getFileName().toString().startsWith("r.2."))
				Files.delete(file);
		// every level but 0 and 2 is missing: opening finds what is owed, and nothing has to be handed in for it to be made
		Set<FarTileKey> told = ConcurrentHashMap.newKeySet();
		try (FarStore store = FarStore.open(directory, 2)) {
			store.onChanged(told::add);
			store.settle();
			for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++) {
				assertNotNull(ask(store, new FarTileKey(level, 0, 0)), "level " + level);
				// level 2 was there and as new as the chunks, so it was left alone
				assertEquals(level != 2, told.contains(new FarTileKey(level, 0, 0)), "level " + level);
			}
			assertSameTile(FarReducer.reduce(new FarTileKey(1, -2, -2), new FarTile[] {tiles.get(0), tiles.get(1), tiles.get(8), tiles.get(9)}, null, 1000,
				FarTile.KIND_SEEN), ask(store, new FarTileKey(1, -2, -2)));
		}
		// a chunk replaced by a store that is closed straight away, most likely before it has made anything above it
		try (FarStore store = FarStore.open(directory, 2)) {
			store.accept(Terrains.tile(chunk(0, 0), 2000, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(200, Terrains.SAND)));
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			store.settle();
			for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++) {
				FarTile tile = ask(store, new FarTileKey(level, 0, 0));
				assertEquals(2000, tile.stamp(), "level " + level);
				// up to level 4 a column is no wider than the chunk; above that the chunk is a quarter of its column or less
				if (level <= 4)
					assertEquals(200, Terrains.top(tile, 0, 0), "level " + level);
			}
		}
	}

	@Test
	void aSmallCacheStillAnswersEverythingFromDisk() throws Exception {
		List<FarTile> tiles = new ArrayList<>();
		long budget = 200_000;
		try (FarStore store = FarStore.open(directory, 4, budget)) {
			for (int z = 0; z < 20; z++)
				for (int x = 0; x < 20; x++) {
					tiles.add(Terrains.chunk(x, z));
					store.accept(tiles.get(tiles.size() - 1));
				}
			store.settle();
			for (int round = 0; round < 3; round++)
				for (FarTile tile : tiles)
					assertSameTile(tile, ask(store, tile.key()));
			store.settle();
			// one more read can land after the last trim
			assertTrue(store.cacheBytes() <= budget + 100_000, "cache holds " + store.cacheBytes());
			assertTrue(store.tilesRead() >= 1200 - 100, "read from disk " + store.tilesRead());
		}
	}

	@Test
	void manyThreadsHandingInAndAskingAtOnceAgreeOnTheLatestTile() throws Exception {
		int threads = 8, keys = 300, rounds = 1500;
		AtomicReference<Throwable> failure = new AtomicReference<>();
		long[] latest = new long[keys];
		try (FarStore store = FarStore.open(directory, 4, 300_000)) {
			store.onChanged(key -> {
				if (key.level() < 0)
					failure.set(new AssertionError());
			});
			CountDownLatch done = new CountDownLatch(threads);
			long[][] sent = new long[threads][keys];
			for (int t = 0; t < threads; t++) {
				int thread = t;
				new Thread(() -> {
					try {
						Random random = new Random(thread);
						for (int round = 0; round < rounds; round++) {
							int which = random.nextInt(keys);
							FarTileKey key = chunk(which % 20 - 10, which / 20 - 7);
							if (random.nextInt(3) == 0) {
								// each tile's ground is at a height that says which stamp it is
								long stamp = 1 + random.nextInt(100);
								store.accept(Terrains.tile(key, stamp, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(100 + (int) stamp, Terrains.GRASS)));
								sent[thread][which] = Math.max(sent[thread][which], stamp);
							} else {
								FarTile tile = store.request(random.nextInt(4) == 0 ? new FarTileKey(1 + random.nextInt(8), 0, 0) : key).get(30, TimeUnit.SECONDS);
								if (tile != null) {
									FarTileCodec.check(tile);
									if (tile.key().level() == 0 && (!tile.key().equals(key) || Terrains.top(tile, 3, 3) != 100 + tile.stamp()))
										throw new AssertionError("the wrong tile for " + key);
								}
							}
							store.has(key);
						}
					} catch (Throwable e) {
						failure.compareAndSet(null, e);
					} finally {
						done.countDown();
					}
				}).start();
			}
			assertTrue(done.await(100, TimeUnit.SECONDS));
			if (failure.get() != null)
				throw new AssertionError(failure.get());
			for (long[] one : sent)
				for (int i = 0; i < keys; i++)
					latest[i] = Math.max(latest[i], one[i]);
			store.settle();
			check(store, latest);
		}
		try (FarStore store = FarStore.open(directory, 4)) {
			check(store, latest);
			// nothing is owed after a clean run: the levels above were all made before closing
			long builtBefore = store.tilesBuilt();
			store.settle();
			assertEquals(builtBefore, store.tilesBuilt());
		}
	}

	/**
	 * The same, harder and many times over, for the race it found (FarStore.build: a coarser tile made between a child's
	 * tile being numbered and being seen took itself to hold it): twenty runs of 48 threads with every core kept busy
	 * besides, each run in a store of its own, every coarser tile checked against the latest of its children after each. Run only with the environment's
	 * AETHERIS_STRESS set (it takes a minute or more): {@code AETHERIS_STRESS=1 ./gradlew test --tests '*FarStoreTest.underStress*'}.
	 */
	@Test
	void underStressTheCoarserTilesHoldTheLatestOfEveryChild() throws Exception {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("AETHERIS_STRESS") != null, "AETHERIS_STRESS not set");
		int runs = 20, threads = 48, keys = 300, rounds = 3000;
		// (every core kept busy as well, as in a full build, where it was seen: threads are then put off mid-step)
		java.util.concurrent.atomic.AtomicBoolean loading = new java.util.concurrent.atomic.AtomicBoolean(true);
		for (int i = 0; i < Runtime.getRuntime().availableProcessors(); i++) {
			Thread busy = new Thread(() -> {
				long spin = 0;
				while (loading.get())
					spin += System.nanoTime() & 1;
				if (spin == 42)
					System.out.print("");
			});
			busy.setDaemon(true);
			busy.start();
		}
		// (and the moment between a tile's numbering and its being seen widened now and then, where the race was)
		FarStore.numberedPause = () -> {
			if (java.util.concurrent.ThreadLocalRandom.current().nextInt(50) == 0)
				try {
					Thread.sleep(1);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
		};
		try {
		for (int run = 0; run < runs; run++) {
			Path folder = Files.createDirectory(directory.resolve("run" + run));
			AtomicReference<Throwable> failure = new AtomicReference<>();
			long[][] sent = new long[threads][keys];
			try (FarStore store = FarStore.open(folder, 4, 300_000)) {
				CountDownLatch done = new CountDownLatch(threads);
				for (int t = 0; t < threads; t++) {
					int thread = t, seed = run * 1000 + t;
					new Thread(() -> {
						try {
							Random random = new Random(seed);
							for (int round = 0; round < rounds; round++) {
								int which = random.nextInt(keys);
								FarTileKey key = chunk(which % 20 - 10, which / 20 - 7);
								if (random.nextInt(2) == 0) {
									long stamp = 1 + random.nextInt(100);
									store.accept(Terrains.tile(key, stamp, FarTile.KIND_SEEN, (x, z) -> Terrains.ground(100 + (int) stamp, Terrains.GRASS)));
									sent[thread][which] = Math.max(sent[thread][which], stamp);
								} else {
									store.request(random.nextInt(4) == 0 ? new FarTileKey(1 + random.nextInt(8), 0, 0) : key).get(30, TimeUnit.SECONDS);
								}
							}
						} catch (Throwable e) {
							failure.compareAndSet(null, e);
						} finally {
							done.countDown();
						}
					}).start();
				}
				assertTrue(done.await(200, TimeUnit.SECONDS));
				if (failure.get() != null)
					throw new AssertionError(failure.get());
				long[] latest = new long[keys];
				for (long[] one : sent)
					for (int i = 0; i < keys; i++)
						latest[i] = Math.max(latest[i], one[i]);
				store.settle();
				try {
					check(store, latest);
				} catch (AssertionError e) {
					throw new AssertionError("run " + run + ": " + e.getMessage(), e);
				}
			}
		}
		} finally {
			loading.set(false);
			FarStore.numberedPause = null;
		}
	}

	private static void check(FarStore store, long[] latest) throws Exception {
		for (int which = 0; which < latest.length; which++) {
			FarTileKey key = chunk(which % 20 - 10, which / 20 - 7);
			FarTile tile = ask(store, key);
			if (latest[which] == 0) {
				assertNull(tile);
				assertFalse(store.has(key));
			} else {
				assertEquals(latest[which], tile.stamp(), key.toString());
				assertEquals(100 + latest[which], Terrains.top(tile, 9, 9));
			}
		}
		// the level above shows each chunk's latest ground
		for (int which = 0; which < latest.length; which++)
			if (latest[which] != 0) {
				FarTileKey key = chunk(which % 20 - 10, which / 20 - 7);
				FarTile above = ask(store, key.parent());
				assertNotNull(above);
				assertEquals(100 + latest[which], Terrains.top(above, (key.x() & 1) * 8 + 2, (key.z() & 1) * 8 + 2), key.toString());
			}
	}

	/** A singleplayer world's client and server may both open the dimension's directory; two stores on it would wreck each other's files. */
	@Test
	void aDirectoryOpenedTwiceIsOneStoreUntilBothHaveClosedIt() throws Exception {
		FarStore first = FarStore.open(directory, 2);
		FarStore second = FarStore.open(directory.resolve("..").resolve(directory.getFileName()), 1);
		assertTrue(first == second);
		first.accept(Terrains.chunk(0, 0));
		first.close();
		assertSameTile(Terrains.chunk(0, 0), ask(second, chunk(0, 0)));
		second.accept(Terrains.chunk(1, 0));
		second.close();
		assertNull(ask(second, chunk(1, 0)));
		try (FarStore third = FarStore.open(directory, 2)) {
			assertTrue(third != first);
			assertSameTile(Terrains.chunk(1, 0), ask(third, chunk(1, 0)));
		}
	}

	/**
	 * A tile's kind is known without reading its file (review FAR5): from the cache, and otherwise from what each region
	 * keeps in memory, also once its file has been let go; a tile replaced by one of another kind says the new kind.
	 */
	@Test
	void aTilesKindIsKnownWithoutReadingItsFile() throws Exception {
		byte[] kinds = {FarTile.KIND_ROUGH, FarTile.KIND_GENERATED, FarTile.KIND_SEEN};
		try (FarStore store = FarStore.open(directory, 2)) {
			for (int z = 0; z < 6; z++)
				for (int x = 0; x < 6; x++) {
					int height = 64 + x;
					store.accept(Terrains.tile(chunk(x - 3, z - 3), 1, kinds[Math.floorMod(x * 5 + z, 3)], (cx, cz) -> Terrains.ground(height, Terrains.GRASS)));
				}
			store.settle();
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			store.letRegionsGo();
			assertEquals(0, store.regionsLoaded());
			for (int z = 0; z < 6; z++)
				for (int x = 0; x < 6; x++)
					assertEquals(kinds[Math.floorMod(x * 5 + z, 3)], store.kind(chunk(x - 3, z - 3)), "chunk " + (x - 3) + " " + (z - 3));
			assertEquals(-1, store.kind(chunk(3, 0)), "none there");
			assertEquals(-1, store.kind(chunk(500, 500)), "nor in a region with no file");
			assertEquals(0, store.regionsLoaded(), "no file was opened to say so");
			// replaced by a tile of another kind, written, and let go again
			store.accept(Terrains.tile(chunk(-3, -3), 2, FarTile.KIND_SEEN, (cx, cz) -> Terrains.ground(70, Terrains.GRASS)));
			store.settle();
			store.letRegionsGo();
			assertEquals(FarTile.KIND_SEEN, store.kind(chunk(-3, -3)));
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			store.letRegionsGo();
			assertEquals(FarTile.KIND_SEEN, store.kind(chunk(-3, -3)), "and after opening again");
			assertEquals(0, store.regionsLoaded());
		}
	}

	/**
	 * A store closed on a thread of its own (review FAR5) gives the caller back at once and stops taking tiles at once; it
	 * writes out everything it held, and whoever opens the directory again waits for that and finds it all.
	 */
	@Test
	void aStoreClosedInTheBackgroundWritesEverythingBeforeItsDirectoryOpensAgain() throws Exception {
		List<FarTile> tiles = new ArrayList<>();
		FarStore store = FarStore.open(directory, 2);
		for (int z = 0; z < 20; z++)
			for (int x = 0; x < 20; x++) {
				tiles.add(Terrains.chunk(x - 10, z - 10));
				store.accept(tiles.get(tiles.size() - 1));
			}
		store.closeInBackground();
		store.accept(Terrains.chunk(100, 100));
		assertNull(ask(store, chunk(-10, -10)), "closed at once");
		try (FarStore again = FarStore.open(directory, 2)) {
			assertTrue(again != store, "a store of its own, opened once the other had finished");
			for (FarTile tile : tiles)
				assertSameTile(tile, ask(again, tile.key()));
			assertFalse(again.has(chunk(100, 100)));
		}
		// a store opened twice is closed in the background only by its last holder
		FarStore first = FarStore.open(directory, 2), second = FarStore.open(directory, 2);
		first.closeInBackground();
		assertSameTile(tiles.get(0), ask(second, tiles.get(0).key()));
		second.closeInBackground();
		FarStore.awaitClosing();
		try (FarStore again = FarStore.open(directory, 2)) {
			assertTrue(again != first);
		}
	}

	@Test
	void aClosedStoreTakesAndGivesNothing() throws Exception {
		FarStore store = FarStore.open(directory, 1);
		store.close();
		store.close();
		store.accept(Terrains.chunk(0, 0));
		assertNull(ask(store, chunk(0, 0)));
	}
}
