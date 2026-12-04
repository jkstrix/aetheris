package com.comedymonkey.aetheris.far.store;

import static com.comedymonkey.aetheris.far.store.Terrains.DIRT;
import static com.comedymonkey.aetheris.far.store.Terrains.GRASS;
import static com.comedymonkey.aetheris.far.store.Terrains.LEAVES;
import static com.comedymonkey.aetheris.far.store.Terrains.LOG;
import static com.comedymonkey.aetheris.far.store.Terrains.PLANKS;
import static com.comedymonkey.aetheris.far.store.Terrains.SAND;
import static com.comedymonkey.aetheris.far.store.Terrains.STONE;
import static com.comedymonkey.aetheris.far.store.Terrains.WATER;
import static com.comedymonkey.aetheris.far.store.Terrains.describe;
import static com.comedymonkey.aetheris.far.store.Terrains.ground;
import static com.comedymonkey.aetheris.far.store.Terrains.material;
import static com.comedymonkey.aetheris.far.store.Terrains.run;
import static com.comedymonkey.aetheris.far.store.Terrains.runs;
import static com.comedymonkey.aetheris.far.store.Terrains.top;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * The rule by which four columns become one (see {@link FarReducer}), on the shapes it exists for. Each test makes one
 * tile of the level below, reduces it as the north-west quarter of a tile of the level named, and looks at that
 * quarter: its column (x, z) stands for the child's columns (2x, 2z) to (2x + 1, 2z + 1).
 */
class FarReducerTest {
	private static FarTile reduce(int level, Terrains.Columns columns) {
		FarTile child = Terrains.tile(new FarTileKey(level - 1, 0, 0), 7, FarTile.KIND_SEEN, columns);
		FarTile reduced = FarReducer.reduce(new FarTileKey(level, 0, 0), new FarTile[] {child, null, null, null}, null, 7, FarTile.KIND_SEEN);
		FarTileCodec.check(reduced);
		return reduced;
	}

	private static long[][] with(long[] above, long[][] below) {
		long[][] column = new long[below.length + 1][];
		column[0] = above;
		System.arraycopy(below, 0, column, 1, below.length);
		return column;
	}

	private static void assertGround(FarTile tile, int x, int z, int height, long topMaterial) {
		String column = describe(tile, x, z);
		assertEquals(3, runs(tile, x, z), column);
		assertEquals(height, top(tile, x, z), column);
		assertEquals(topMaterial, material(tile, x, z, 0), column);
		// the layers at their true thickness: one block of the top, three of earth
		assertEquals(height - 1, FarTile.bottom(tile.run(tile.start(x, z))), column);
		assertEquals(DIRT, material(tile, x, z, 1), column);
		assertEquals(height - 4, FarTile.bottom(tile.run(tile.start(x, z) + 1)), column);
		assertEquals(STONE, material(tile, x, z, 2), column);
		assertEquals(0, FarTile.bottom(tile.run(tile.start(x, z) + 2)), column);
	}

	/** Over a void (the End): an island one child column wide, and a foliage stalk, reduced at every level. */
	@Test
	void overAVoidASmallIslandComesThroughAndAStalkDoesNot() {
		Terrains.Columns island = (x, z) -> x == 5 && z == 5 ? new long[][] {run(40, 52, STONE)} : new long[0][];
		Terrains.Columns stalk = (x, z) -> x == 5 && z == 5 ? new long[][] {run(52, 70, LEAVES)} : new long[0][];
		for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++) {
			FarTile child = Terrains.tile(new FarTileKey(level - 1, 0, 0), 7, FarTile.KIND_SEEN, island);
			FarTile kept = FarReducer.reduce(new FarTileKey(level, 0, 0), new FarTile[] {child, null, null, null}, null, 7, FarTile.KIND_SEEN, true);
			FarTileCodec.check(kept);
			// the cell holding the child's column (5, 5) keeps it, at its height and thickness; no other cell has anything
			for (int z = 0; z < 8; z++)
				for (int x = 0; x < 8; x++)
					assertEquals(x == 2 && z == 2 ? 1 : 0, runs(kept, x, z), "level " + level + " " + describe(kept, x, z));
			assertEquals(52, top(kept, 2, 2));
			assertEquals(40, FarTile.bottom(kept.run(kept.start(2, 2))));
			// on land the same island is a quarter of its cell, and goes
			assertEquals(0, runs(reduce(level, island), 2, 2), "level " + level + " on land");
			// and a foliage stalk goes even over a void
			FarTile stalkChild = Terrains.tile(new FarTileKey(level - 1, 0, 0), 7, FarTile.KIND_SEEN, stalk);
			FarTile stalkReduced = FarReducer.reduce(new FarTileKey(level, 0, 0), new FarTile[] {stalkChild, null, null, null}, null, 7, FarTile.KIND_SEEN, true);
			assertEquals(0, runs(stalkReduced, 2, 2), "level " + level + " stalk");
		}
	}

	@Test
	void flatGroundComesThroughEveryLevelUnchanged() {
		for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++) {
			FarTile reduced = reduce(level, (x, z) -> ground(64, GRASS));
			for (int z = 0; z < 8; z++)
				for (int x = 0; x < 8; x++)
					assertGround(reduced, x, z, 64, GRASS);
			// and the quarters with no child are empty
			assertEquals(0, runs(reduced, 8, 0));
			assertEquals(0, runs(reduced, 0, 8));
			assertEquals(3, reduced.materialCount());
		}
	}

	@Test
	void aSingleTowerDoesNotBecomeAPillar() {
		for (int level = 1; level <= 2; level++) {
			FarTile reduced = reduce(level, (x, z) -> x == 5 && z == 5 ? new long[][] {run(0, 164, STONE)} : ground(64, GRASS));
			for (int z = 0; z < 8; z++)
				for (int x = 0; x < 8; x++)
					assertGround(reduced, x, z, 64, GRASS);
		}
	}

	/** A tree at (8, 8): a trunk from 64 to 68 and a crown five across from 68 to 72, on flat grass. */
	private static long[][] tree(int x, int z) {
		if (x == 8 && z == 8)
			return with(run(68, 72, LEAVES), with(run(64, 68, LOG), ground(64, GRASS)));
		return Math.abs(x - 8) <= 2 && Math.abs(z - 8) <= 2 ? with(run(68, 72, LEAVES), ground(64, GRASS)) : ground(64, GRASS);
	}

	@Test
	void aTreesCrownStaysApartFromTheGround() {
		FarTile reduced = reduce(1, FarReducerTest::tree);
		// wholly under the crown, and the cell with the trunk in it: leaves, then air, then the ground as it was
		for (int[] cell : new int[][] {{3, 3}, {4, 3}, {3, 4}, {4, 4}}) {
			String column = describe(reduced, cell[0], cell[1]);
			assertEquals(4, runs(reduced, cell[0], cell[1]), column);
			assertEquals(LEAVES, material(reduced, cell[0], cell[1], 0), column);
			assertEquals(72, top(reduced, cell[0], cell[1]), column);
			assertEquals(68, FarTile.bottom(reduced.run(reduced.start(cell[0], cell[1]))), column);
			assertEquals(GRASS, material(reduced, cell[0], cell[1], 1), column);
			assertEquals(64, FarTile.top(reduced.run(reduced.start(cell[0], cell[1]) + 1)), column);
		}
		// the trunk, a quarter of its cell, is gone rather than grown to fill it
		for (int i = 0; i < reduced.materialCount(); i++)
			assertTrue(reduced.material(i) != LOG);
		// away from the tree nothing has changed
		assertGround(reduced, 6, 6, 64, GRASS);
		assertGround(reduced, 1, 4, 64, GRASS);
		// the crown's edge is half of its cells: a tie, kept at an odd level
		assertEquals(72, top(reduced, 5, 4));
		assertEquals(72, top(reduced, 4, 5));
		// its corner, a quarter of its cell, is not
		assertGround(reduced, 5, 5, 64, GRASS);
	}

	@Test
	void aLoneTreeGoesRatherThanSmearingButNeverBecomesAPillar() {
		// at an even level the half-covered edge cells go; the wholly covered ones stay, still clear of the ground
		FarTile reduced = reduce(2, FarReducerTest::tree);
		assertEquals(72, top(reduced, 3, 3));
		assertEquals(64, FarTile.top(reduced.run(reduced.start(3, 3) + 1)));
		assertGround(reduced, 5, 4, 64, GRASS);
		for (int z = 0; z < 8; z++)
			for (int x = 0; x < 8; x++) {
				// every column is the ground, or the ground with leaves above a gap: never solid from crown to floor
				int first = reduced.start(x, z);
				if (top(reduced, x, z) != 64) {
					assertEquals(LEAVES, material(reduced, x, z, 0), describe(reduced, x, z));
					assertTrue(FarTile.bottom(reduced.run(first)) > FarTile.top(reduced.run(first + 1)), describe(reduced, x, z));
				}
			}
	}

	@Test
	void aLoneTreeReducedLevelByLevelShrinksToOneCellAndThenIsGone() {
		FarTile tile = Terrains.tile(new FarTileKey(0, 0, 0), 7, FarTile.KIND_SEEN, FarReducerTest::tree);
		for (int level = 1; level <= 3; level++) {
			tile = FarReducer.reduce(new FarTileKey(level, 0, 0), new FarTile[] {tile, null, null, null}, null, 7, FarTile.KIND_SEEN);
			FarTileCodec.check(tile);
			int crowns = 0;
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					if (runs(tile, x, z) == 0)
						continue;
					if (material(tile, x, z, 0) != LEAVES) {
						assertGround(tile, x, z, 64, GRASS);
						continue;
					}
					crowns++;
					// leaves, air, ground: the crown at its own height at every level
					assertEquals(72, top(tile, x, z), describe(tile, x, z));
					assertEquals(68, FarTile.bottom(tile.run(tile.start(x, z))), describe(tile, x, z));
					assertEquals(64, FarTile.top(tile.run(tile.start(x, z) + 1)), describe(tile, x, z));
				}
			assertEquals(level == 1 ? 8 : level == 2 ? 1 : 0, crowns, "cells with a crown at level " + level);
		}
	}

	@Test
	void aForestsCanopyStaysALayerAboveTheGround() {
		// a canopy everywhere, a block higher on every other column, six blocks clear of the ground
		for (int level = 1; level <= 6; level++) {
			FarTile reduced = reduce(level, (x, z) -> with(run(70 + (x + z & 1), 74 + (x + z & 1), LEAVES), ground(64, GRASS)));
			for (int z = 0; z < 8; z++)
				for (int x = 0; x < 8; x++) {
					String column = describe(reduced, x, z);
					assertEquals(4, runs(reduced, x, z), column);
					assertEquals(LEAVES, material(reduced, x, z, 0), column);
					assertTrue(FarTile.bottom(reduced.run(reduced.start(x, z))) >= 70, column);
					assertEquals(64, FarTile.top(reduced.run(reduced.start(x, z) + 1)), column);
					assertEquals(GRASS, material(reduced, x, z, 1), column);
				}
		}
		// at the coarsest levels a column is 128 and 256 blocks wide and a gap of six is closed, by the leaves coming down
		FarTile coarsest = reduce(8, (x, z) -> with(run(70 + (x + z & 1), 74 + (x + z & 1), LEAVES), ground(64, GRASS)));
		assertEquals(LEAVES, material(coarsest, 0, 0, 0));
		assertEquals(64, FarTile.bottom(coarsest.run(coarsest.start(0, 0))));
		// while one of sixteen blocks is still there
		coarsest = reduce(8, (x, z) -> with(run(80 + (x + z & 1), 84 + (x + z & 1), LEAVES), ground(64, GRASS)));
		assertEquals(64, FarTile.top(coarsest.run(coarsest.start(0, 0) + 1)));
		assertTrue(FarTile.bottom(coarsest.run(coarsest.start(0, 0))) >= 80);
	}

	@Test
	void aCliffStaysACliff() {
		for (int level = 1; level <= 2; level++) {
			// the edge runs through the middle of the cells at x 3
			FarTile reduced = reduce(level, (x, z) -> ground(x < 7 ? 100 : 64, GRASS));
			for (int z = 0; z < 8; z++) {
				for (int x = 0; x < 3; x++)
					assertGround(reduced, x, z, 100, GRASS);
				// at the top or at the bottom, never between, and with grass on it either way
				assertGround(reduced, 3, z, level == 1 ? 100 : 64, GRASS);
				for (int x = 4; x < 8; x++)
					assertGround(reduced, x, z, 64, GRASS);
			}
		}
	}

	@Test
	void anOverhangKeepsTheAirUnderIt() {
		for (int level = 1; level <= 4; level++) {
			FarTile reduced = reduce(level, (x, z) -> x >= 4 && x < 12 ? with(run(90, 95, STONE), ground(64, SAND)) : ground(64, SAND));
			for (int x = 2; x < 6; x++) {
				String column = describe(reduced, x, 3);
				assertEquals(4, runs(reduced, x, 3), column);
				assertEquals(STONE, material(reduced, x, 3, 0), column);
				assertEquals(95, top(reduced, x, 3), column);
				assertEquals(90, FarTile.bottom(reduced.run(reduced.start(x, 3))), column);
				assertEquals(64, FarTile.top(reduced.run(reduced.start(x, 3) + 1)), column);
				assertEquals(SAND, material(reduced, x, 3, 1), column);
			}
			assertGround(reduced, 1, 3, 64, SAND);
			assertGround(reduced, 6, 3, 64, SAND);
		}
	}

	private static long[][] sea() {
		return new long[][] {run(55, 62, WATER), run(52, 55, SAND), run(0, 52, STONE)};
	}

	@Test
	void aShorelineThroughACellIsWaterAtTheWatersHeight() {
		for (int level = 1; level <= 2; level++) {
			FarTile reduced = reduce(level, (x, z) -> x < 7 ? sea() : ground(64, GRASS));
			for (int z = 0; z < 8; z++) {
				for (int x = 0; x <= 3; x++) {
					String column = describe(reduced, x, z);
					assertEquals(WATER, material(reduced, x, z, 0), column);
					assertEquals(62, top(reduced, x, z), column);
					assertEquals(55, FarTile.bottom(reduced.run(reduced.start(x, z))), column);
					assertEquals(SAND, material(reduced, x, z, 1), column);
				}
				assertGround(reduced, 4, z, 64, GRASS);
			}
		}
	}

	@Test
	void aRiverTwoBlocksWideStaysAndAPuddleDoesNot() {
		for (int level = 1; level <= 2; level++) {
			// a river along z, half of the cells at x 3, between banks two blocks above it
			FarTile river = reduce(level, (x, z) -> x == 6 ? sea() : ground(64, GRASS));
			for (int z = 0; z < 8; z++) {
				assertEquals(WATER, material(river, 3, z, 0), describe(river, 3, z));
				assertEquals(62, top(river, 3, z));
				assertGround(river, 2, z, 64, GRASS);
			}
			// one block of water in a cell is a quarter of it: the cell stays land, at the land's height
			FarTile puddle = reduce(level, (x, z) -> x == 6 && z == 6 ? sea() : ground(64, GRASS));
			assertGround(puddle, 3, 3, 64, GRASS);
			// three parts water is water
			FarTile lake = reduce(level, (x, z) -> x == 6 && z == 6 ? ground(64, GRASS) : sea());
			assertEquals(WATER, material(lake, 3, 3, 0));
			assertEquals(62, top(lake, 3, 3));
		}
	}

	@Test
	void somethingBuiltIsKeptWhereBareRockIsNot() {
		// a wall one block thick along the cells at x 3: half of each, a tie
		FarTile wall = reduce(2, (x, z) -> x == 7 ? with(run(64, 70, PLANKS), ground(64, GRASS)) : ground(64, GRASS));
		FarTile rock = reduce(2, (x, z) -> x == 7 ? with(run(64, 70, STONE), ground(64, GRASS)) : ground(64, GRASS));
		for (int z = 0; z < 8; z++) {
			String column = describe(wall, 3, z);
			assertEquals(70, top(wall, 3, z), column);
			assertEquals(PLANKS, material(wall, 3, z, 0), column);
			assertEquals(64, FarTile.bottom(wall.run(wall.start(3, z))), column);
			assertEquals(GRASS, material(wall, 3, z, 1), column);
			// at an even level a tie of plain rock goes
			assertGround(rock, 3, z, 64, GRASS);
			assertGround(wall, 2, z, 64, GRASS);
		}
		// and a floor of planks level with the grass, half of a cell, is what the cell shows
		FarTile floor = reduce(2, (x, z) -> ground(64, x == 7 ? PLANKS : GRASS));
		assertGround(floor, 3, 0, 64, PLANKS);
	}

	@Test
	void aQuarterWithNoChildIsKeptFromTheTileBeingReplaced() {
		FarTile previous = Terrains.tile(new FarTileKey(1, 0, 0), 5, FarTile.KIND_GENERATED, (x, z) -> ground(80 + x, SAND));
		FarTile child = Terrains.tile(new FarTileKey(0, 1, 0), 9, FarTile.KIND_SEEN, (x, z) -> ground(64, GRASS));
		FarTile reduced = FarReducer.reduce(new FarTileKey(1, 0, 0), new FarTile[] {null, child, null, null}, previous, 9, FarTile.KIND_GENERATED);
		FarTileCodec.check(reduced);
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++)
				if (x >= 8 && z < 8)
					assertGround(reduced, x, z, 64, GRASS);
				else
					assertGround(reduced, x, z, 80 + x, SAND);
		assertEquals(9, reduced.stamp());
		assertEquals(FarTile.KIND_GENERATED, reduced.kind());
	}

	@Test
	void anythingAtAllReducesToASoundTileInsideWhatItCameFrom() {
		Random random = new Random(3);
		long[] materials = {GRASS, DIRT, STONE, SAND, WATER, LEAVES, LOG, PLANKS};
		for (int round = 0; round < 300; round++) {
			FarTile[] children = new FarTile[4];
			for (int which = 0; which < 4; which++)
				if (random.nextInt(5) != 0)
					children[which] = Terrains.tile(new FarTileKey(0, which & 1, which >> 1), round, FarTile.KIND_SEEN, (x, z) -> {
						long[][] column = new long[random.nextInt(6)][];
						int y = 200 + random.nextInt(8);
						for (int i = 0; i < column.length; i++) {
							int top = y - random.nextInt(3), bottom = top - 1 - random.nextInt(12);
							column[i] = run(bottom, top, materials[random.nextInt(materials.length)]);
							y = bottom;
						}
						return column;
					});
			int level = 1 + random.nextInt(FarTileKey.MAX_LEVEL);
			FarTile reduced = FarReducer.reduce(new FarTileKey(level, 0, 0), children, null, round, FarTile.KIND_SEEN);
			FarTileCodec.check(reduced);
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					FarTile child = children[x / 8 | z / 8 << 1];
					if (child == null) {
						assertEquals(0, runs(reduced, x, z));
						continue;
					}
					int highest = Integer.MIN_VALUE, lowest = Integer.MAX_VALUE;
					for (int k = 0; k < 4; k++) {
						int childX = x % 8 * 2 + (k & 1), childZ = z % 8 * 2 + (k >> 1);
						if (runs(child, childX, childZ) > 0) {
							highest = Math.max(highest, top(child, childX, childZ));
							lowest = Math.min(lowest, FarTile.bottom(child.run(child.end(childX, childZ) - 1)));
						}
					}
					if (runs(reduced, x, z) > 0) {
						assertTrue(top(reduced, x, z) <= highest, describe(reduced, x, z));
						assertTrue(FarTile.bottom(reduced.run(reduced.end(x, z) - 1)) >= lowest, describe(reduced, x, z));
					}
				}
		}
	}

	@Test
	void theGroundStaysWhereItIsOverManyLevels() {
		// sixteen by sixteen chunks of hills reduced four times, to one tile whose columns are sixteen blocks wide
		int side = 16;
		FarTile[][] tiles = new FarTile[side][side];
		for (int z = 0; z < side; z++)
			for (int x = 0; x < side; x++)
				tiles[z][x] = Terrains.chunk(x, z);
		for (int level = 1; side > 1; level++, side /= 2) {
			FarTile[][] above = new FarTile[side / 2][side / 2];
			for (int z = 0; z < side / 2; z++)
				for (int x = 0; x < side / 2; x++) {
					above[z][x] = FarReducer.reduce(new FarTileKey(level, x, z),
						new FarTile[] {tiles[z * 2][x * 2], tiles[z * 2][x * 2 + 1], tiles[z * 2 + 1][x * 2], tiles[z * 2 + 1][x * 2 + 1]}, null, 0, FarTile.KIND_SEEN);
					FarTileCodec.check(above[z][x]);
				}
			tiles = above;
		}
		FarTile coarse = tiles[0][0];
		double drift = 0, worst = 0;
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				double mean = 0;
				for (int dz = 0; dz < 16; dz++)
					for (int dx = 0; dx < 16; dx++)
						mean += Math.max(Terrains.height(x * 16 + dx, z * 16 + dz), Terrains.SEA) / 256.0;
				// the ground under any canopy: the first run that is not leaves
				int ground = Integer.MIN_VALUE;
				for (int i = coarse.start(x, z); i < coarse.end(x, z) && ground == Integer.MIN_VALUE; i++)
					if (coarse.material(FarTile.materialOf(coarse.run(i))) != LEAVES)
						ground = FarTile.top(coarse.run(i));
				drift += (ground - mean) / 256;
				worst = Math.max(worst, Math.abs(ground - mean));
			}
		assertTrue(Math.abs(drift) < 1.5, "mean drift of the ground, in blocks: " + drift);
		assertTrue(worst < 12, "worst column, in blocks from the mean of what it covers: " + worst);
	}
}
