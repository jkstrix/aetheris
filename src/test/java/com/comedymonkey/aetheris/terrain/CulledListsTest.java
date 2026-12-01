package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The culling shader's lists as the CPU lays them out (CulledLists): every list has a count of its own and room of its
 * own, and room enough for every section of its mesh buffer.
 */
class CulledListsTest {
	@Test
	void everyListHasACountAndRoomOfItsOwn() {
		int blocks = 8, capacity = CulledLists.listCapacity(300);
		Set<Integer> counts = new HashSet<>();
		Set<Long> places = new HashSet<>();
		for (int pass = 0; pass < CulledLists.PASSES; pass++)
			for (int kind = 0; kind < CulledLists.KINDS; kind++)
				for (int block = 0; block < blocks; block++) {
					int count = CulledLists.countAt(pass, kind, block, blocks);
					assertTrue(counts.add(count), "a count of its own");
					assertTrue(count >= CulledLists.countAt(pass, 0, 0, blocks) && count < CulledLists.countAt(pass, 0, 0, blocks) + CulledLists.countsOfPass(blocks),
						"within its pass's counts, which are emptied together");
					long first = CulledLists.commandAt(kind, block, blocks, capacity);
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
}
