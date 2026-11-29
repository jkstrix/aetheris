package com.comedymonkey.worldrender.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FarRingsTest {
	@Test
	void levelsDoubleInReachUntilTheReachIsCovered() {
		FarRings rings = new FarRings(384, 1536);
		assertEquals(2, rings.top());
		assertEquals(3, rings.fallbackTop());
		assertEquals(384, rings.takeover(0));
		assertEquals(768, rings.takeover(1));
		assertEquals(0, new FarRings(384, 300).top());
		assertEquals(8, new FarRings(16, 1 << 20).top());
	}

	@Test
	void everyPlaceWithinReachHasAPatchOfTheLevelItsDistanceCallsFor() {
		FarRings rings = new FarRings(384, 1536);
		double cameraX = 1234.5, cameraZ = -987.25;
		for (int step = 0; step < 4000; step++) {
			double angle = step * 2.399963, distance = 1536.0 * step / 4000;
			double x = cameraX + Math.cos(angle) * distance, z = cameraZ + Math.sin(angle) * distance;
			int level = 0;
			while (level < rings.top() && distance >= rings.takeover(level))
				level++;
			assertTrue(wantsAt(rings, level, cameraX, cameraZ, x, z), "level " + level + " at " + distance);
			// and through the band beyond a level's distance, that level is still there to be dissolved out of
			if (level > 0 && distance < rings.takeover(level - 1) * (1 + FarRings.BAND))
				assertTrue(wantsAt(rings, level - 1, cameraX, cameraZ, x, z), "level " + (level - 1) + " in its band at " + distance);
		}
	}

	@Test
	void patchesAreNotWantedFarFromTheirRing() {
		FarRings rings = new FarRings(384, 1536);
		// level 0 a thousand blocks off; level 2 right under the camera; anything beyond the reach
		assertFalse(rings.wants(0, 0, 0, 1024, 0));
		assertFalse(rings.wants(2, 100, 100, 0, 0));
		assertFalse(rings.wants(2, 0, 0, 1792, 0));
		assertTrue(rings.wants(2, 0, 0, 1280, 0));
	}

	private static boolean wantsAt(FarRings rings, int level, double cameraX, double cameraZ, double x, double z) {
		double size = FarMesher.COLUMNS << level;
		return rings.wants(level, cameraX, cameraZ, Math.floor(x / size) * size, Math.floor(z / size) * size);
	}
}
