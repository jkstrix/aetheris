package com.comedymonkey.worldrender.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.far.FarTileKey;

/** What is taken out of a tile before it is sent, and, as much to the point, what is not. */
class UndergroundFilterTest {
	private static final int LEAVES = 0, GRASS = 1, EARTH = 2, STONE = 3, DIAMOND = 4;
	private static final long[] PALETTE = { FarTile.material(0x208020, 0x208020, FarTile.MATERIAL_FOLIAGE, 0), FarTile.material(0x40A040, 0x806040, 0, 0),
		FarTile.material(0x806040, 0x806040, 0, 0), FarTile.material(0x808080, 0x808080, 0, 0), FarTile.material(0x40E0E0, 0x40E0E0, 0, 0) };

	/** A tile whose column 0 has the given runs, column 1 the second lot, and nothing anywhere else. */
	private static FarTile tile(long[] first, long[] second) {
		int[] starts = new int[FarTile.COLUMNS + 1];
		List<Long> all = new ArrayList<>();
		for (long run : first)
			all.add(run);
		starts[1] = all.size();
		for (long run : second)
			all.add(run);
		for (int column = 2; column <= FarTile.COLUMNS; column++)
			starts[column] = all.size();
		return new FarTile(new FarTileKey(0, 3, -2), starts, all.stream().mapToLong(Long::longValue).toArray(), PALETTE, 1234, FarTile.KIND_GENERATED);
	}

	@Test
	void aTreeKeepsItsCrownAndTheGroundUnderItAndLosesTheCaveBelow() {
		long[] tree = { FarTile.run(70, 75, LEAVES, 15, 0), FarTile.run(63, 64, GRASS, 12, 0), FarTile.run(60, 63, EARTH, 0, 0),
			FarTile.run(30, 60, STONE, 0, 0), FarTile.run(10, 20, DIAMOND, 0, 0), FarTile.run(-60, 5, STONE, 0, 0) };
		FarTile sent = UndergroundFilter.strip(tile(tree, new long[0]), 16);
		assertEquals(4, sent.runCount());
		assertEquals(4, sent.end(0, 0));
		// the gap between crown and ground is still there
		assertEquals(70, FarTile.bottom(sent.run(0)));
		assertEquals(64, FarTile.top(sent.run(1)));
		assertEquals(12, FarTile.skyLight(sent.run(1)));
		// the stone under the earth is carried down to the tile's floor, so its true bottom (the cave's roof) is not told
		assertEquals(60, FarTile.top(sent.run(3)));
		assertEquals(-60, FarTile.bottom(sent.run(3)));
		// and the palette no longer says there are diamonds
		assertEquals(4, sent.materialCount());
		for (int i = 0; i < sent.runCount(); i++)
			assertEquals(PALETTE[new int[] { LEAVES, GRASS, EARTH, STONE }[i]], sent.material(FarTile.materialOf(sent.run(i))));
		assertEquals(new FarTileKey(0, 3, -2), sent.key());
		assertEquals(1234, sent.stamp());
		assertEquals(FarTile.KIND_GENERATED, sent.kind());
	}

	@Test
	void anOverhangAndWhatItHangsOverAreBothKeptBecauseDaylightReachesBoth() {
		long[] cliff = { FarTile.run(120, 140, STONE, 15, 0), FarTile.run(40, 64, STONE, 9, 0), FarTile.run(-20, 10, STONE, 0, 0) };
		FarTile sent = UndergroundFilter.strip(tile(cliff, new long[0]), 16);
		assertEquals(2, sent.runCount());
		assertEquals(120, FarTile.bottom(sent.run(0)), "the overhang keeps its underside");
		assertEquals(-20, FarTile.bottom(sent.run(1)));
	}

	@Test
	void aFloatingIslandKeepsItsTrueBottomBecauseNothingWasTakenFromUnderIt() {
		long[] island = { FarTile.run(100, 110, STONE, 15, 0) };
		long[] ground = { FarTile.run(0, 64, STONE, 15, 0) };
		FarTile sent = UndergroundFilter.strip(tile(island, ground), 16);
		assertEquals(2, sent.runCount());
		assertEquals(100, FarTile.bottom(sent.run(0)));
		assertEquals(0, FarTile.bottom(sent.run(1)));
	}

	@Test
	void aTileWithNothingToHideIsNotCopied() {
		long[] open = { FarTile.run(90, 95, LEAVES, 15, 0), FarTile.run(80, 85, GRASS, 14, 0), FarTile.run(70, 75, EARTH, 13, 0),
			FarTile.run(60, 65, STONE, 12, 0), FarTile.run(50, 55, DIAMOND, 11, 0) };
		FarTile tile = tile(open, new long[0]);
		assertSame(tile, UndergroundFilter.strip(tile, 16));
	}

	@Test
	void aMaterialNobodyUsesIsDroppedEvenWhenNoRunIs() {
		long[] ground = { FarTile.run(0, 64, STONE, 15, 0) };
		FarTile tile = tile(ground, new long[0]);
		FarTile sent = UndergroundFilter.strip(tile, 16);
		assertNotSame(tile, sent);
		assertEquals(1, sent.materialCount());
		assertEquals(PALETTE[STONE], sent.material(FarTile.materialOf(sent.run(0))));
	}

	@Test
	void depthDecidesHowMuchOfTheSurfacesLayersIsKept() {
		long[] layers = { FarTile.run(63, 64, GRASS, 15, 0), FarTile.run(60, 63, EARTH, 0, 0), FarTile.run(0, 60, STONE, 0, 0),
			FarTile.run(-30, -10, STONE, 0, 0) };
		assertEquals(1, UndergroundFilter.strip(tile(layers, new long[0]), 0).runCount());
		assertEquals(2, UndergroundFilter.strip(tile(layers, new long[0]), 2).runCount());
		assertEquals(3, UndergroundFilter.strip(tile(layers, new long[0]), 16).runCount());
		assertEquals(4, UndergroundFilter.strip(tile(layers, new long[0]), 512).runCount());
		// with only the grass kept, it is the grass that is carried down
		FarTile shallow = UndergroundFilter.strip(tile(layers, new long[0]), 0);
		assertEquals(-30, FarTile.bottom(shallow.run(0)));
		assertEquals(64, FarTile.top(shallow.run(0)));
	}

	@Test
	void aColumnTheSkyNeverReachesKeepsItsTopRun() {
		long[] dark = { FarTile.run(50, 60, STONE, 0, 0), FarTile.run(0, 20, DIAMOND, 0, 0) };
		FarTile sent = UndergroundFilter.strip(tile(dark, new long[0]), 16);
		assertEquals(1, sent.runCount());
		assertEquals(60, FarTile.top(sent.run(0)));
	}

	@Test
	void anEmptyTileIsLeftAlone() {
		FarTile empty = new FarTile(new FarTileKey(0, 0, 0), new int[FarTile.COLUMNS + 1], new long[0], new long[0], 0, FarTile.KIND_ROUGH);
		assertSame(empty, UndergroundFilter.strip(empty, 16));
	}
}
