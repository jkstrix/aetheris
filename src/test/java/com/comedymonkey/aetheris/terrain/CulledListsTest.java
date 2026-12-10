package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.QuadGroups;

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

	@Test
	void roomGrowsAtOnceAndShrinksOnlyOnceAQuarterIsUsed() {
		// (review TR10: the lists and the buffers' share of them held the largest world visited for the session)
		assertEquals(4, CulledLists.roomFor(0, 4), "none made yet");
		assertEquals(32, CulledLists.roomFor(16, 32), "grown as soon as it is outgrown");
		assertEquals(16, CulledLists.roomFor(16, 16));
		assertEquals(16, CulledLists.roomFor(16, 8), "half used: kept, so that a little coming and going makes nothing again");
		assertEquals(4, CulledLists.roomFor(16, 4), "a quarter: made smaller, as after leaving a large world");
		assertEquals(1024 * CulledLists.PER_SECTION,
			CulledLists.roomFor(CulledLists.listCapacity(8192), CulledLists.listCapacity(1000)), "the lists, by the most sections any buffer holds");
		// growing again from what it shrank to, and settling: no size it keeps is one it would at once change
		for (int room : new int[] {4, 8, 16, 64})
			for (int wanted : new int[] {4, 8, 16, 32, 64}) {
				int kept = CulledLists.roomFor(room, wanted);
				assertTrue(kept >= wanted, "room for what is wanted");
				assertEquals(kept, CulledLists.roomFor(kept, wanted), "settled");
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
	void aBoxSeesTheFacesTurnedTowardsTheCamera() {
		int all = (1 << QuadGroups.COUNT) - 1;
		assertEquals(all, CulledLists.seen(-10, -10, -10, 10, 10, 10), "the camera's own section: every way");
		// a section wholly east of the camera, level with it: its faces turned west and the others, and those up, down,
		// north and south, which it straddles
		int east = CulledLists.seen(30, -10, -10, 50, 10, 10);
		assertEquals(all & ~(1 << QuadGroups.PLUS_X), east, "not the faces turned east, away from the camera");
		// one below and to the south-west: faces turned up, east and north, and the others
		int below = CulledLists.seen(-50, -50, -50, -30, -30, -30);
		assertEquals(1 << QuadGroups.OTHER | 1 << QuadGroups.PLUS_X | 1 << QuadGroups.PLUS_Y | 1 << QuadGroups.PLUS_Z, below);
		// within the margin of a plane, both ways
		assertEquals(all, CulledLists.seen(0.5f, -10, -10, 20.5f, 10, 10), "half a block off a plane: faces turned east still drawn");
		assertTrue((CulledLists.seen(300, -10, -10, 320, 10, 10) & 1 << QuadGroups.PLUS_X) == 0, "far off, turned away");
		assertTrue((CulledLists.seen(6, -10, 300, 26, 10, 320) & 1 << QuadGroups.PLUS_X) != 0, "far off along z, the margin grows: six blocks east is within it");
	}

	@Test
	void theCommandsDrawTheWantedGroupsAndNothingElseInFourAtMost() {
		java.util.Random random = new java.util.Random(5);
		for (int trial = 0; trial < 400; trial++) {
			int[] ends = new int[QuadGroups.ENDS];
			int first = random.nextInt(5), lead = first + (random.nextBoolean() ? 0 : random.nextInt(3));
			int[] starts = new int[QuadGroups.COUNT + 1];
			starts[0] = lead;
			for (int g = 0; g < QuadGroups.COUNT; g++)
				starts[g + 1] = starts[g] + (random.nextInt(3) == 0 ? 0 : random.nextInt(4));
			for (int g = 0; g < QuadGroups.COUNT - 1; g++)
				ends[QuadGroups.COUNT + g] = starts[g + 1];
			int last = starts[QuadGroups.COUNT];
			for (int wanted = 0; wanted < 1 << QuadGroups.COUNT; wanted++) {
				java.util.List<int[]> commands = CulledLists.commands(ends, QuadGroups.COUNT, first, lead, last, wanted);
				assertTrue(commands.size() <= CulledLists.PER_SECTION, commands.size() + " commands");
				int[] drawn = new int[last];
				for (int[] command : commands) {
					assertTrue(command[1] > 0, "no empty command");
					for (int quad = command[0]; quad < command[0] + command[1]; quad++)
						drawn[quad]++;
				}
				for (int quad = first; quad < last; quad++) {
					int group = -1;
					for (int g = 0; g < QuadGroups.COUNT; g++)
						if (quad >= starts[g] && quad < starts[g + 1])
							group = g;
					boolean want = group < 0 || (wanted >> group & 1) != 0;
					assertEquals(want ? 1 : 0, drawn[quad], "trial " + trial + ", wanted " + wanted + ", quad " + quad + " of group " + group);
				}
			}
		}
	}

	/** A section's ring for a sun map, its box made as the culling shader makes it. */
	private static int sunRingOf(float x, float y, float z, float lightX, float lightY, float lightZ) {
		return CulledLists.sunRing(x - 2, y - 2, z - 2, x + 18, y + 18, z + 18, lightX, lightY, lightZ);
	}

	@Test
	void aSunMapDrawsWhatStandsTowardsTheSunFirst() {
		// the sun overhead: by the height of the box's top
		assertEquals(1, sunRingOf(-8, -8, -8, 0, 1, 0), "the camera's own section");
		assertEquals(0, sunRingOf(-8, 20, -8, 0, 1, 0), "a roof above the camera, its top 38 blocks up");
		assertEquals(0, sunRingOf(500, 20, 500, 0, 1, 0), "however far off across the map");
		assertEquals(1, sunRingOf(-8, -24, -8, 0, 1, 0), "the ground under the camera, its top 6 blocks down");
		assertEquals(2, sunRingOf(-8, -40, -8, 0, 1, 0), "what lies deep under the ground");
		// a low sun in the east: by the box's east side
		float low = (float) Math.sqrt(0.5);
		assertEquals(0, sunRingOf(40, -8, -8, low, low, 0), "a hill to the east");
		assertEquals(2, sunRingOf(-60, -8, -8, low, low, 0), "the ground to the west, behind it");
		// the switch for timing it both ways leaves the sun's maps as a light's pictures are drawn
		assertEquals(CulledLists.SUN_ORDER ? CulledLists.RINGS : 1, CulledLists.ringsOf(2));
		assertEquals(CulledLists.ringsOf(2), CulledLists.ringsOf(3));
		assertEquals(1, CulledLists.ringsOf(CulledLists.LIGHT_PASS), "a light's pictures all in the first ring");
	}

	@Test
	void aSunMapLeavesOutOnlyTheFacesTurnedFromTheSun() {
		int all = (1 << QuadGroups.COUNT) - 1;
		assertEquals(1 << QuadGroups.OTHER | 1 << QuadGroups.PLUS_X | 1 << QuadGroups.PLUS_Y | 1 << QuadGroups.PLUS_Z, CulledLists.sunSeen(1, 2, 3),
			"faces turned east, up and south");
		assertEquals(all & ~(1 << QuadGroups.MINUS_Y), CulledLists.sunSeen(0, 1, 0), "noon over the east-west line: all but the faces turned down");
		assertEquals(all & ~(1 << QuadGroups.MINUS_Y), CulledLists.sunSeen(0, 5, 0), "the light's length makes no difference");
		assertEquals(all & ~(1 << QuadGroups.MINUS_X), CulledLists.sunSeen(1, 0.015f, 0.01f), "within the margin of a plane: drawn both ways");
		assertEquals(all & ~(1 << QuadGroups.MINUS_X | 1 << QuadGroups.MINUS_Y), CulledLists.sunSeen(1, 0.03f, 0), "beyond it, left out");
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
