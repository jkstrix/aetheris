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

/** The tiles of an area: listing them (review FT3). */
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
}
