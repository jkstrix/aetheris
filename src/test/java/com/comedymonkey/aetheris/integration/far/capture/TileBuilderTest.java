package com.comedymonkey.aetheris.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

class TileBuilderTest {
	private static final int MIN_Y = -32, MAX_Y = 96;
	// materials: the palette entry of material m in biome b is m * 100 + b + 1, so a test can read both back
	private static final int STONE = TileBuilder.token(1, TileBuilder.FULL, false, true);
	private static final int GRASS = TileBuilder.token(2, TileBuilder.FULL, true, true);
	private static final int LEAVES = TileBuilder.token(3, TileBuilder.FULL, true, false);
	private static final int WATER = TileBuilder.token(4, TileBuilder.FULL, true, false);
	private static final int ORE = TileBuilder.token(5, TileBuilder.FULL, false, true);
	private static final int SAND = TileBuilder.token(6, TileBuilder.FULL, false, true);
	private static final int SNOW = TileBuilder.token(7, TileBuilder.COVER, false, false);

	/** A chunk of tokens with the light a simple world would have: full sky light wherever nothing solid is above. */
	private static class World implements TileBuilder.Light, TileBuilder.Biomes {
		final int[][] blocks = new int[MAX_Y - MIN_Y][256];
		boolean hasSky = true;
		int biome = 0;

		void set(int x, int y, int z, int token) {
			blocks[y - MIN_Y][z * 16 + x] = token;
		}

		void fill(int x, int z, int fromY, int toY, int token) {
			for (int y = fromY; y < toY; y++)
				set(x, y, z, token);
		}

		/** Every column: this token from the bottom of the world up to (not including) topY. */
		void ground(int topY, int token) {
			for (int column = 0; column < 256; column++)
				fill(column & 15, column >> 4, MIN_Y, topY, token);
		}

		@Override
		public int sky(int x, int y, int z) {
			for (int above = y; above < MAX_Y; above++)
				if ((blocks[above - MIN_Y][z * 16 + x] & TileBuilder.OPAQUE) != 0)
					return 0;
			return 15;
		}

		@Override
		public int block(int x, int y, int z) {
			return 3;
		}

		@Override
		public int biome(int x, int y, int z) {
			return biome;
		}

		FarTile build(TileBuilder builder) {
			return build(builder, (material, biome) -> material * 100L + biome + 1);
		}

		FarTile build(TileBuilder builder, TileBuilder.Palette palette) {
			builder.begin(MIN_Y, MAX_Y, this, this);
			int[] tokens = new int[4096];
			for (int top = MAX_Y; top > MIN_Y; top -= 16) {
				boolean any = false;
				for (int y = 0; y < 16; y++)
					for (int column = 0; column < 256; column++) {
						int token = blocks[top - 16 + y - MIN_Y][column];
						tokens[y << 8 | column] = token;
						any |= token != 0;
					}
				if (any)
					builder.section(tokens);
				else
					builder.emptySection();
			}
			return builder.finish(new FarTileKey(0, 3, -7), 1234, FarTile.KIND_SEEN, hasSky, palette);
		}

		FarTile build() {
			return build(new TileBuilder());
		}
	}

	/** A column's runs as text: "material bottom..top sky/block", highest first. */
	private static List<String> column(FarTile tile, int x, int z) {
		List<String> runs = new ArrayList<>();
		for (int i = tile.start(x, z); i < tile.end(x, z); i++) {
			long run = tile.run(i);
			runs.add(tile.material(FarTile.materialOf(run)) + " " + FarTile.bottom(run) + ".." + FarTile.top(run) + " " + FarTile.skyLight(run) + "/"
				+ FarTile.blockLight(run));
		}
		return runs;
	}

	@Test
	void anEmptyChunkHasNoRuns() {
		FarTile tile = new World().build();
		assertEquals(0, tile.runCount());
		assertEquals(0, tile.materialCount());
		assertEquals(new FarTileKey(0, 3, -7), tile.key());
		assertEquals(1234, tile.stamp());
		assertEquals(FarTile.KIND_SEEN, tile.kind());
	}

	@Test
	void aTreeIsLeavesAGapAndTheGround() {
		World world = new World();
		world.ground(63, STONE);
		for (int column = 0; column < 256; column++)
			world.set(column & 15, 63, column >> 4, GRASS);
		world.fill(5, 5, 68, 71, LEAVES);
		FarTile tile = world.build();
		// leaves with sky above them, the air kept, grass lit through the leaves, and everything under the grass as one run
		assertEquals(List.of("301 68..71 15/3", "201 63..64 15/3", "100 -32..63 0/0"), column(tile, 5, 5));
		assertEquals(List.of("201 63..64 15/3", "100 -32..63 0/0"), column(tile, 6, 5));
	}

	@Test
	void aRunCrossesSectionsAndTouchingMaterialsStaySeparate() {
		World world = new World();
		world.fill(0, 0, 10, 40, STONE);
		world.fill(0, 0, 40, 50, SAND);
		FarTile tile = world.build();
		assertEquals(List.of("600 40..50 15/3", "100 10..40 0/0"), column(tile, 0, 0));
	}

	@Test
	void aRunEndsWhereAnEmptySectionFollows() {
		World world = new World();
		world.fill(2, 2, 32, 48, STONE);
		FarTile tile = world.build();
		assertEquals(List.of("100 32..48 15/3"), column(tile, 2, 2));
	}

	@Test
	void aCoverTakesTheTopBlockAndAddsNoHeight() {
		World world = new World();
		world.ground(63, STONE);
		world.set(4, 63, 4, GRASS);
		world.set(4, 64, 4, SNOW);
		// on stone two blocks deep, and at the bottom of a section with the ground in the section below
		world.set(8, 63, 8, SNOW);
		FarTile tile = world.build();
		assertEquals(List.of("700 63..64 15/3", "100 -32..63 0/0"), column(tile, 4, 4));
		assertEquals(List.of("700 62..63 15/3", "100 -32..62 0/0"), column(tile, 8, 8));
	}

	@Test
	void aCoverOnNothingIsDropped() {
		World world = new World();
		world.set(1, 20, 1, SNOW);
		world.set(1, 10, 1, STONE);
		FarTile tile = world.build();
		assertEquals(List.of("100 10..11 15/3"), column(tile, 1, 1));
	}

	@Test
	void aSmallDarkGapIsFilledInAndATallOneIsKept() {
		World world = new World();
		world.ground(60, STONE);
		// a cave four blocks high, and under another column a hall twenty high: both dark
		world.fill(3, 3, 20, 24, 0);
		world.fill(9, 9, 20, 40, 0);
		FarTile tile = world.build();
		assertEquals(List.of("100 -32..60 15/3"), column(tile, 3, 3));
		assertEquals(List.of("100 40..60 15/3", "100 -32..20 0/3"), column(tile, 9, 9));
	}

	@Test
	void aLitGapIsKept() {
		World world = new World() {
			@Override
			public int sky(int x, int y, int z) {
				// light from the side, as under an overhang
				return y == 20 ? 9 : super.sky(x, y, z);
			}
		};
		world.ground(60, STONE);
		world.fill(3, 3, 20, 24, 0);
		FarTile tile = world.build();
		assertEquals(List.of("100 24..60 15/3", "100 -32..20 9/3"), column(tile, 3, 3));
	}

	@Test
	void withNoSkyEveryGapIsKept() {
		World world = new World();
		world.hasSky = false;
		world.ground(60, STONE);
		world.fill(3, 3, 20, 24, 0);
		FarTile tile = world.build();
		assertEquals(2, column(tile, 3, 3).size());
	}

	@Test
	void buriedLayersBecomeOneRunAndLayersBesideAPitAreKept() {
		World world = new World();
		world.ground(60, STONE);
		for (int column = 0; column < 256; column++) {
			world.fill(column & 15, column >> 4, 30, 32, ORE);
			world.fill(column & 15, column >> 4, 50, 52, ORE);
		}
		// a pit in the middle, open to the sky down to y 40
		world.fill(8, 8, 40, 60, 0);
		FarTile tile = world.build();
		// far from the pit nothing under the surface can be seen: one run
		assertEquals(List.of("100 -32..60 15/3"), column(tile, 2, 2));
		// beside the pit the ore at 50 shows in the pit's wall and is kept; the ore at 30 is under the pit's floor and is not
		assertEquals(List.of("100 52..60 15/3", "500 50..52 0/0", "100 -32..50 0/0"), column(tile, 7, 8));
		assertEquals(List.of("100 -32..40 15/3"), column(tile, 8, 8));
	}

	@Test
	void keepsAFewBlocksOfTrueLayersUnderTheSurface() {
		World world = new World();
		world.ground(60, STONE);
		for (int column = 0; column < 256; column++) {
			world.fill(column & 15, column >> 4, 57, 59, SAND);
			world.set(column & 15, 59, column >> 4, GRASS);
		}
		FarTile tile = world.build();
		assertEquals(List.of("201 59..60 15/3", "600 57..59 0/0", "100 -32..57 0/0"), column(tile, 0, 0));
	}

	@Test
	void aSeaBedStaysUnderItsWater() {
		World world = new World();
		world.ground(40, STONE);
		for (int column = 0; column < 256; column++) {
			world.fill(column & 15, column >> 4, 40, 42, SAND);
			world.fill(column & 15, column >> 4, 42, 62, WATER);
		}
		FarTile tile = world.build();
		// the water is not solid: the sand under it is lit through it and stays its own run
		assertEquals(List.of("401 42..62 15/3", "600 40..42 15/3", "100 -32..40 0/0"), column(tile, 5, 9));
	}

	@Test
	void aTintedMaterialIsAPaletteEntryForEachBiomeAndAnUntintedOneIsOne() {
		World world = new World() {
			@Override
			public int biome(int x, int y, int z) {
				return x < 8 ? 0 : 6;
			}
		};
		world.ground(10, STONE);
		for (int column = 0; column < 256; column++)
			world.set(column & 15, 10, column >> 4, GRASS);
		TileBuilder builder = new TileBuilder();
		FarTile tile = world.build(builder);
		assertEquals(3, tile.materialCount());
		assertEquals(List.of("201 10..11 15/3", "100 -32..10 0/0"), column(tile, 0, 0));
		assertEquals(List.of("207 10..11 15/3", "100 -32..10 0/0"), column(tile, 15, 0));
		// what each entry stands for: material in the low half, biome + 1 in the high half, 0 for none
		assertArrayEquals(new long[] {1L << 32 | 2, 1, 7L << 32 | 2}, builder.lastPaletteKeys());
		assertEquals(512, builder.lastRunCount());
	}

	@Test
	void aBuilderIsUsedAgainWithNothingLeftOver() {
		TileBuilder builder = new TileBuilder();
		World full = new World();
		full.ground(90, STONE);
		full.build(builder);
		World world = new World();
		world.fill(2, 2, 32, 48, SAND);
		FarTile tile = world.build(builder);
		assertEquals(1, tile.runCount());
		assertEquals(1, tile.materialCount());
		assertEquals(List.of("600 32..48 15/3"), column(tile, 2, 2));
	}

	@Test
	void manyRunsAndManyMaterialsFit() {
		World world = new World();
		// every other block a different material, in every column, with no sky so that every gap stays
		world.hasSky = false;
		for (int column = 0; column < 256; column++)
			for (int y = MIN_Y; y < MAX_Y; y += 2)
				world.set(column & 15, y, column >> 4, TileBuilder.token(100 + (column + y - MIN_Y) % 300, TileBuilder.FULL, false, true));
		FarTile tile = world.build();
		assertEquals(256 * 64, tile.runCount());
		assertEquals(300, tile.materialCount());
		for (int i = 0; i < tile.runCount(); i++)
			assertEquals(1, FarTile.top(tile.run(i)) - FarTile.bottom(tile.run(i)));
	}

	/**
	 * Open item FG2: with tints blended, a tinted material near a border between biomes takes the colours of the biomes
	 * of the columns five by five round it, weighted by how many are in each; away from a border, and for what no biome
	 * colours, nothing changes. Biome 0 is black and biome 6 red 240 here, so a column's red says its share of biome 6.
	 */
	@Test
	void aTintNearABorderBetweenBiomesIsBlendedOverTheColumnsRoundIt() {
		World world = new World() {
			@Override
			public int biome(int x, int y, int z) {
				// (asked beside the chunk too, up to two columns: as a chunk with neighbours of the same biomes would answer)
				return x < 8 ? 0 : 6;
			}
		};
		world.ground(10, STONE);
		for (int column = 0; column < 256; column++)
			world.set(column & 15, 10, column >> 4, GRASS);
		TileBuilder.Palette palette = (material, biome) -> FarTile.material(biome * 40, biome * 40 << 8, 3 + biome, 0);
		TileBuilder builder = new TileBuilder();
		builder.blendTints(true);
		FarTile tile = world.build(builder, palette);
		int[] red = new int[16];
		for (int x = 0; x < 16; x++) {
			long top = tile.material(FarTile.materialOf(tile.run(tile.start(x, 5))));
			red[x] = FarTile.topColour(top) & 0xFF;
			assertEquals(red[x] << 8, FarTile.sideColour(top), "the side colour is blended alike");
			assertEquals(x < 8 ? 3 : 9, FarTile.flags(top), "the flags are the block's own biome's");
		}
		// 0, 1, 2, 3 and 4 of the five columns across in biome 6, and as much in every row (the border runs along z)
		assertArrayEquals(new int[] {0, 0, 0, 0, 0, 0, 48, 96, 144, 192, 240, 240, 240, 240, 240, 240}, red);
		for (int z = 0; z < 16; z++)
			assertEquals(tile.run(tile.start(7, 0)), tile.run(tile.start(7, z)), "the same entry along the border");
		// stone, the two biomes' grass, and the four blends; each reported as its material in the block's own biome
		assertEquals(7, tile.materialCount());
		List<Long> reported = new ArrayList<>();
		for (long key : builder.lastPaletteKeys())
			reported.add(key);
		assertEquals(List.of(1L << 32 | 2, 1L, 1L << 32 | 2, 1L << 32 | 2, 7L << 32 | 2, 7L << 32 | 2, 7L << 32 | 2).stream().sorted().toList(),
			reported.stream().sorted().toList());

		// the builder used again starts its blends again, and without blending a tint is its cell's, as before
		assertEquals(tile.materialCount(), world.build(builder, palette).materialCount());
		builder.blendTints(false);
		FarTile plain = world.build(builder, palette);
		assertEquals(3, plain.materialCount());
		assertEquals(0, FarTile.topColour(plain.material(FarTile.materialOf(plain.run(plain.start(7, 0))))) & 0xFF);
		assertEquals(240, FarTile.topColour(plain.material(FarTile.materialOf(plain.run(plain.start(8, 0))))) & 0xFF);
	}
}
