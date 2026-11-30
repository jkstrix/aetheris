package com.comedymonkey.aetheris.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Sable's grid of plots, asked as Sable asks it (SubLevelContainer.inBounds, Sable 2.0.6), with Sable's own defaults. */
class PlotGridTest {
	/** Sable's defaults: the grid starts 10,000 plots out, plots are 128 chunks wide, and it is 128 plots wide. */
	private final PlotGrid grid = new PlotGrid(10_000, 10_000, 7, 7);

	/** Sable's own sum, written out as it writes it. */
	private static boolean inBounds(int originX, int originZ, int logPlotSize, int logSideLength, int x, int z) {
		int plotX = (x >> logPlotSize) - originX;
		int plotZ = (z >> logPlotSize) - originZ;
		int sideLength = 1 << logSideLength;
		return plotX >= 0 && plotX < sideLength && plotZ >= 0 && plotZ < sideLength;
	}

	@Test
	void theWorldsOwnChunksAreNotInIt() {
		assertFalse(grid.contains(0, 0));
		assertFalse(grid.contains(-5, 12));
		assertFalse(grid.contains(1_279_999, 1_280_000));
	}

	@Test
	void itsFirstAndLastChunksAreAndTheNextAreNot() {
		int first = 10_000 << 7, last = (10_000 + 128 << 7) - 1;
		assertTrue(grid.contains(first, first));
		assertTrue(grid.contains(last, last));
		assertFalse(grid.contains(last + 1, first));
		assertFalse(grid.contains(first, first - 1));
	}

	@Test
	void itAgreesWithSablesSumEverywhere() {
		for (int x = -3_000_000; x <= 3_000_000; x += 12_347)
			for (int z = -3_000_000; z <= 3_000_000; z += 99_991)
				assertEquals(inBounds(10_000, 10_000, 7, 7, x, z), grid.contains(x, z), x + ", " + z);
		PlotGrid small = new PlotGrid(-3, 2, 4, 2);
		for (int x = -200; x <= 200; x++)
			for (int z = -200; z <= 200; z += 7)
				assertEquals(inBounds(-3, 2, 4, 2, x, z), small.contains(x, z), x + ", " + z);
	}
}
