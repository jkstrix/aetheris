package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The culling shader's lists as the CPU lays them out (CulledLists): every list has a count of its own and room of its
 * own, and room enough for every section of its mesh buffer; and the ring a section is put in for drawing nearest first.
 */
class CulledListsTest {
	@Test
	void everyListHasACountAndRoomOfItsOwn() {
		int blocks = 8, capacity = CulledLists.listCapacity(300);
		Set<Integer> counts = new HashSet<>();
		Set<Long> places = new HashSet<>();
		for (int pass = 0; pass < CulledLists.PASSES; pass++)
			for (int ring = 0; ring < CulledLists.RINGS; ring++)
				for (int kind = 0; kind < CulledLists.KINDS; kind++)
					for (int block = 0; block < blocks; block++) {
						int count = CulledLists.countAt(pass, ring, kind, block, blocks), passFirst = CulledLists.countAt(pass, 0, 0, 0, blocks);
						assertTrue(counts.add(count), "a count of its own");
						assertTrue(count >= passFirst && count < passFirst + CulledLists.countsOfPass(blocks), "within its pass's counts, which are emptied together");
						long first = CulledLists.commandAt(ring, kind, block, blocks, capacity);
						// (the passes share the room: each pass's commands are drawn before the next pass's are chosen)
						if (pass == 0)
							for (long command = first; command < first + capacity; command++)
								assertTrue(places.add(command), "room of its own");
						assertTrue(first + capacity <= CulledLists.commandsLength(blocks, capacity));
					}
		for (int pass = 0; pass < CulledLists.PASSES; pass++) {
			int drawn = CulledLists.sectionsDrawnAt(pass, blocks);
			assertTrue(counts.add(drawn), "the sections drawn are counted apart from the commands");
			assertTrue(drawn < CulledLists.countsLength(blocks));
		}
		assertEquals(CulledLists.countsLength(blocks), counts.size(), "and nothing in the counts is left unused");
	}

	@Test
	void aListHasRoomForEverySectionOfItsBuffer() {
		for (int sections : new int[] {0, 1, 255, 256, 257, 1000, 4096, 4097, 100_000}) {
			int capacity = CulledLists.listCapacity(sections);
			assertTrue(capacity >= sections * CulledLists.PER_SECTION, sections + " sections");
			assertEquals(0, capacity & (capacity - 1), "a power of two, so that it is made again seldom");
		}
	}

	/** A section's box as the culling shader makes it: two blocks round the section, the camera at the origin. */
	private static int ringOf(float x, float y, float z) {
		return CulledLists.ring(x - 2, y - 2, z - 2, x + 18, y + 18, z + 18);
	}

	@Test
	void aSectionIsInTheRingOfItsNearestPoint() {
		assertEquals(0, ringOf(-8, -8, -8), "the camera's own section");
		assertEquals(0, ringOf(16, 0, 0), "its neighbour");
		assertEquals(0, ringOf(32, -8, -8), "30 blocks off");
		assertEquals(1, ringOf(34, -8, -8), "32 blocks off: the second ring begins");
		assertEquals(1, ringOf(-112, -8, -8), "94 blocks off the other way, by its far side, which is the nearer");
		assertEquals(2, ringOf(98, -8, -8), "96 blocks off");
		assertEquals(1, ringOf(30, 30, -8), "by the distance to its corner, not along an axis: 28 blocks each way is 39.6 off");
		assertEquals(2, ringOf(1000, 0, 0));
	}

	@Test
	void ringsGoOutward() {
		// along any line out from the camera, a section farther out is in the same ring or a farther one
		for (int way = 0; way < 50; way++) {
			double angle = way * 0.7, rise = Math.sin(way * 1.3) * 0.5;
			int last = 0;
			for (int step = 0; step < 300; step += 4) {
				int ring = ringOf((float) (Math.cos(angle) * step) - 8, (float) (rise * step) - 8, (float) (Math.sin(angle) * step) - 8);
				assertTrue(ring >= last && ring < CulledLists.RINGS, "way " + way + " step " + step);
				last = ring;
			}
		}
	}
}
