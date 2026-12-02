package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class EncodedTileCacheTest {
	private static EncodedTileCache.Entry entry(int bytes) {
		return new EncodedTileCache.Entry(new byte[bytes], (byte) 2, 5, new long[0]);
	}

	@Test
	void holdsNoMoreThanItsCapacityAndLetsGoOfTheLeastRecentlyUsed() {
		EncodedTileCache cache = new EncodedTileCache(1000);
		cache.put(1, entry(400), cache.changes());
		cache.put(2, entry(400), cache.changes());
		assertNotNull(cache.get(1));
		cache.put(3, entry(400), cache.changes());
		assertNull(cache.get(2), "the one not looked at since went first");
		assertNotNull(cache.get(1));
		assertNotNull(cache.get(3));
		assertEquals(800, cache.heldBytes());
		// replacing an entry counts the difference, not the sum
		cache.put(1, entry(100), cache.changes());
		assertEquals(500, cache.heldBytes());
		// something larger than the whole cache is not kept, and pushes nothing out
		cache.put(4, entry(5000), cache.changes());
		assertNull(cache.get(4));
		assertEquals(500, cache.heldBytes());
	}

	@Test
	void aChangeDropsTheTileAndRefusesBytesMadeFromWhatWasReadBeforeIt() {
		EncodedTileCache cache = new EncodedTileCache(1000);
		cache.put(1, entry(100), cache.changes());
		long seen = cache.changes();
		cache.changed(1);
		assertNull(cache.get(1));
		assertEquals(0, cache.heldBytes());
		// an encoding that began before the change finishes after it
		cache.put(1, entry(100), seen);
		assertNull(cache.get(1));
		cache.put(1, entry(100), cache.changes());
		assertNotNull(cache.get(1));
	}

	@Test
	void aCacheOfNoSizeKeepsNothing() {
		EncodedTileCache cache = new EncodedTileCache(0);
		cache.put(1, entry(1), cache.changes());
		assertNull(cache.get(1));
	}
}
