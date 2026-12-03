package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

class SectionRegionsTest {
	/**
	 * Whatever is put, put again and taken out, the regions hold what a plain map would; a walk of every region finds each
	 * section once with its latest value; and a walk of some regions finds exactly the sections in those, each in the region
	 * whose corner was asked about.
	 */
	@Test
	void itHoldsWhatAPlainMapWouldAndFindsEachSectionInItsRegion() {
		Random random = new Random(11);
		SectionRegions<Integer> regions = new SectionRegions<>();
		Map<Long, Integer> plain = new HashMap<>();
		for (int round = 0; round < 300; round++) {
			for (int i = random.nextInt(120); i > 0; i--) {
				// (both sides of zero, so that regions of negative coordinates are made and found too)
				long section = SectionKey.pack(random.nextInt(80) - 40, random.nextInt(28) - 8, random.nextInt(80) - 40);
				if (random.nextInt(3) == 0) {
					regions.remove(section);
					plain.remove(section);
				} else {
					int value = random.nextInt();
					regions.put(section, value);
					plain.put(section, value);
				}
			}
			assertEquals(plain.size(), regions.size());

			Map<Long, Integer> found = new HashMap<>();
			regions.forEachIn((x, y, z) -> true, (section, value) -> assertEquals(null, found.put(section, value), "found twice"));
			assertEquals(plain, found);

			// only the regions whose corner's x is a multiple of twice their side
			Map<Long, Integer> some = new HashMap<>();
			regions.forEachIn((x, y, z) -> {
				assertEquals(0, Math.floorMod(x, SectionRegions.SIDE));
				assertEquals(0, Math.floorMod(y, SectionRegions.SIDE));
				assertEquals(0, Math.floorMod(z, SectionRegions.SIDE));
				return Math.floorMod(x, 2 * SectionRegions.SIDE) == 0;
			}, (section, value) -> some.put(section, value));
			Map<Long, Integer> expected = new HashMap<>();
			plain.forEach((section, value) -> {
				if (Math.floorMod(Math.floorDiv(SectionKey.x(section), SectionRegions.SIDE), 2) == 0)
					expected.put(section, value);
			});
			assertEquals(expected, some);
		}
	}

	/** Each section is visited with the corner of the region that holds it: the corner's coordinates, less than a side below its own. */
	@Test
	void eachSectionIsVisitedWithItsOwnRegionsCorner() {
		SectionRegions<Long> regions = new SectionRegions<>();
		Random random = new Random(3);
		for (int i = 0; i < 2000; i++) {
			long section = SectionKey.pack(random.nextInt(200) - 100, random.nextInt(40) - 20, random.nextInt(200) - 100);
			regions.put(section, section);
		}
		int[] corner = new int[3];
		regions.forEachIn((x, y, z) -> {
			corner[0] = x;
			corner[1] = y;
			corner[2] = z;
			return true;
		}, (section, value) -> {
			assertEquals(section, value.longValue());
			int dx = SectionKey.x(section) - corner[0], dy = SectionKey.y(section) - corner[1], dz = SectionKey.z(section) - corner[2];
			assertTrue(dx >= 0 && dx < SectionRegions.SIDE && dy >= 0 && dy < SectionRegions.SIDE && dz >= 0 && dz < SectionRegions.SIDE,
				"section outside the region it was visited in");
		});
	}
}
