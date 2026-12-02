package com.comedymonkey.aetheris.far.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/** The tiles of an area: listing them (review FT3), and removing them or ageing them out (review FT2). */
class FarStoreAreaTest {
	@TempDir
	Path directory;

	private static Set<FarTileKey> keys(int level, int fromX, int fromZ, int toX, int toZ) {
		Set<FarTileKey> keys = new HashSet<>();
		for (int z = fromZ; z <= toZ; z++)
			for (int x = fromX; x <= toX; x++)
				keys.add(new FarTileKey(level, x, z));
		return keys;
	}

	@Test
	void theTilesOfAnAreaAreListedFromMemoryWrittenOrNot() throws Exception {
		try (FarStore store = FarStore.open(directory, 2)) {
			// chunks from -40 to 39 along x, across region edges, and two rows along z
			for (int z = 0; z < 2; z++)
				for (int x = -40; x < 40; x++)
					store.accept(Terrains.chunk(x, z));
			// not written yet: found in the cache
			assertEquals(keys(0, -35, 0, 35, 1), new HashSet<>(store.list(0, -35, -10, 35, 10)));
			store.settle();
			assertEquals(keys(0, -35, 0, 35, 1), new HashSet<>(store.list(0, -35, -10, 35, 10)));
			assertEquals(keys(0, 38, 1, 39, 1), new HashSet<>(store.list(0, 38, 1, 100, 1)), "only what is held");
			assertEquals(Set.of(), new HashSet<>(store.list(0, 100, 0, 200, 50)));
			assertEquals(Set.of(), new HashSet<>(store.list(0, 5, 0, 4, 1)), "bounds the wrong way round hold nothing");
			// the coarser levels are listed by their own coordinates
			assertEquals(keys(1, -20, 0, 19, 0), new HashSet<>(store.list(1, -100, -100, 100, 100)));
			assertEquals(keys(FarTileKey.MAX_LEVEL, -1, 0, 0, 0), new HashSet<>(store.list(FarTileKey.MAX_LEVEL, -5, -5, 5, 5)));
		}
		// after reopening, from the bits each file keeps, without reading a tile
		try (FarStore store = FarStore.open(directory, 2)) {
			assertEquals(keys(0, -40, 0, 39, 1), new HashSet<>(store.list(0, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE)));
			assertEquals(0, store.tilesRead());
			assertTrue(store.list(0, 0, 0, 0, 0).contains(new FarTileKey(0, 0, 0)));
			FarTile one = Terrains.chunk(0, 0);
			assertTrue(store.has(one.key()));
		}
	}

	private static FarTile at(int x, int z, long stamp) {
		FarTile from = Terrains.chunk(x, z);
		return new FarTile(new FarTileKey(0, x, z), from.columnStarts(), from.runs(), from.palette(), stamp, from.kind());
	}

	private static java.util.List<FarTileKey> all(FarStore store, int level) {
		return store.list(level, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
	}

	/**
	 * Removing an area takes every tile covering it at every level. A coarser tile reaching outside it is made again from
	 * what is left below, with nothing of the area in it; one wholly inside stays gone; the rest is untouched.
	 */
	@Test
	void removingAnAreaTakesItFromEveryLevelAndRemakesWhatReachesOutside() throws Exception {
		java.util.List<FarTileKey> told = new java.util.concurrent.CopyOnWriteArrayList<>();
		try (FarStore store = FarStore.open(directory, 2)) {
			for (int z = 0; z < 2; z++)
				for (int x = -40; x < 40; x++)
					store.accept(Terrains.chunk(x, z));
			store.settle();
			store.onChanged(told::add);
			// chunks 0 to 15, rows 0 and 1: blocks 0 to 255 by 0 to 31
			int removed = store.remove(0, 0, 255, 31).get(30, java.util.concurrent.TimeUnit.SECONDS);
			store.settle();
			assertEquals(Set.of(), new HashSet<>(store.list(0, 0, 0, 15, 1)));
			assertEquals(keys(0, -40, 0, -1, 1).size() + keys(0, 16, 0, 39, 1).size(), all(store, 0).size(), "the rest untouched");
			assertEquals(Set.of(), new HashSet<>(store.list(4, 0, 0, 0, 0)), "level 4 (0, 0) is chunks 0 to 15: wholly inside, gone");
			assertEquals(1, store.list(4, 1, 0, 1, 0).size(), "level 4 (1, 0) is chunks 16 to 31: untouched");
			// level 5 (0, 0) is chunks 0 to 31: made again from what is left, with nothing in the part removed
			FarTile remade = store.request(new FarTileKey(5, 0, 0)).get(30, java.util.concurrent.TimeUnit.SECONDS);
			assertTrue(remade != null);
			for (int x = 0; x < 8; x++)
				assertEquals(remade.start(x, 0), remade.end(x, 0), "column " + x + " covers chunks removed");
			assertTrue(remade.end(12, 0) > remade.start(12, 0), "column 12 covers chunks left");
			// 32 chunks, and over the levels above them the tiles wholly inside (8 + 4 + 2 + 1) and those reaching out (5 to 8)
			assertEquals(32 + 15 + 4, removed);
			assertTrue(told.contains(new FarTileKey(0, 3, 1)), "whoever holds tiles is told");
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			assertEquals(Set.of(), new HashSet<>(store.list(0, 0, 0, 15, 1)), "gone after reopening too");
			assertTrue(store.has(new FarTileKey(5, 0, 0)));
		}
	}

	@Test
	void removingEverythingLeavesNothing() throws Exception {
		try (FarStore store = FarStore.open(directory, 2)) {
			for (int x = -40; x < 40; x++)
				store.accept(Terrains.chunk(x, 0));
			store.settle();
			int removed = store.removeAll().get(30, java.util.concurrent.TimeUnit.SECONDS);
			store.settle();
			assertTrue(removed > 80, removed + " removed");
			for (int level = 0; level <= FarTileKey.MAX_LEVEL; level++)
				assertEquals(java.util.List.of(), all(store, level), "level " + level);
			// and it fills again
			store.accept(Terrains.chunk(1, 1));
			store.settle();
			assertTrue(store.has(new FarTileKey(FarTileKey.MAX_LEVEL, 0, 0)));
		}
		try (FarStore store = FarStore.open(directory, 2)) {
			assertEquals(1, all(store, 0).size());
		}
	}

	/** Ageing out: the chunks not seen since a time go, and the coarser tiles over them are made from what is left. */
	@Test
	void chunksNotSeenSinceATimeAreAgedOut() throws Exception {
		try (FarStore store = FarStore.open(directory, 2)) {
			for (int x = -16; x < 16; x++)
				store.accept(at(x, 0, x < 0 ? 100 : 900));
			store.settle();
			// one old chunk seen again since, not yet written: not old
			store.accept(at(-1, 0, 950));
			int removed = store.removeOlderThan(500).get(30, java.util.concurrent.TimeUnit.SECONDS);
			store.settle();
			assertEquals(keys(0, -1, 0, 15, 0), new HashSet<>(all(store, 0)));
			assertTrue(removed >= 15, removed + " removed");
			// level 4 (-1, 0) covers chunks -16 to -1, of which only -1 is left: made from it alone
			FarTile remade = store.request(new FarTileKey(4, -1, 0)).get(30, java.util.concurrent.TimeUnit.SECONDS);
			assertEquals(950, remade.stamp());
		}
	}

	/**
	 * A write already under way for a tile when it is removed does not bring it back: the store says, as the slot is
	 * about to be pointed at the record, whether the tile is still the one it holds.
	 */
	@Test
	void aWriteUnderWayWhenATileIsRemovedDoesNotBringItBack() throws Exception {
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile region = new RegionFile(directory, 0, 0, 0);
		FarTile tile = Terrains.chunk(2, 2), other = Terrains.chunk(3, 2);
		byte[] bytes = FarTileCodec.encode(tile), otherBytes = FarTileCodec.encode(other);
		region.write(tile.key(), bytes, bytes.length, 1, tile.stamp(), tile.kind(), scratch);
		assertEquals(1, region.remove(new int[] { RegionFile.index(tile.key()) }, 1, 5));
		assertTrue(!region.has(RegionFile.index(tile.key())));
		assertEquals(0, region.remove(new int[] { RegionFile.index(tile.key()) }, 1, 6), "not there to remove");
		// a batch made before the removal, whose first tile the store no longer holds when it is written
		RegionFile.Batch batch = new RegionFile.Batch();
		batch.add(tile.key(), bytes, bytes.length, 3, tile.stamp(), tile.kind(), scratch.crc);
		batch.add(other.key(), otherBytes, otherBytes.length, 3, other.stamp(), other.kind(), scratch.crc);
		batch.current = at -> at != 0;
		region.write(batch);
		assertTrue(!region.has(RegionFile.index(tile.key())));
		assertTrue(region.has(RegionFile.index(other.key())));
		// a tile later than the removal is not removed by it
		region.write(tile.key(), bytes, bytes.length, 9, tile.stamp(), tile.kind(), scratch);
		assertEquals(0, region.remove(new int[] { RegionFile.index(tile.key()) }, 1, 8));
		assertTrue(region.has(RegionFile.index(tile.key())));
	}
}
