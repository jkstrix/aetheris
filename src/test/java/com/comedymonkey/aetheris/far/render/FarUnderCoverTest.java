package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Level-0 patches deep under the game's own terrain are not asked for, meshed or held (review FAR11): the patch one level
 * coarser is held in their place, not drawn, and drawn as soon as the game's terrain over it goes, when the finer ones
 * are asked for again. The finer patches within two patches of the edge of the game's terrain are kept as they were.
 */
class FarUnderCoverTest {
	private static final double X = 8.5, Y = 70.6, Z = 8.5;
	/** The game's own terrain reaches 16 chunks; far terrain 32; columns are a block wide out to 256 blocks. */
	private static final int NEAR = 16, REACH = 32, DETAIL = 256;

	@Test
	void finerPatchesDeepUnderTheGamesTerrainAreLetGoAndTheCoarserOneStandsIn() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, path -> Optional.of("#version 460 core\nvoid main() {}\n"));
			DevFarSource source = new DevFarSource()) {
			far.want(source, true, 1, NEAR, REACH, DETAIL);
			for (int z = -NEAR; z <= NEAR; z++)
				for (int x = -NEAR; x <= NEAR; x++)
					far.nearChunk(x, z, 1);
			FarCullMeasurements.settle(far, X, Y, Z);
			// (the chunks count as drawn once their while is over)
			Thread.sleep(400);
			FarCullMeasurements.settle(far, X, Y, Z);
			// (and those no longer wanted are kept a while, in case the camera turns back)
			Thread.sleep(2100);
			for (int i = 0; i < 64; i++)
				far.frame(X, Y, Z);
			// the camera's patch, chunks 0 to 3, with eight chunks of the game's terrain round it every way
			assertFalse(far.holds(0, 0, 0), "deep under the game's terrain: not held");
			assertFalse(far.holds(0, -1, -1));
			assertTrue(far.holds(1, 0, 0) && far.standingIn(1, 0, 0), "the coarser patch under it is held in its place, not drawn");
			assertTrue(far.holds(1, -1, -1) && far.standingIn(1, -1, -1));
			// chunks 12 to 15, at the edge of the game's 16: kept, as is everything beyond
			assertTrue(far.holds(0, 3, 0), "near the edge of the game's terrain: kept");
			assertTrue(far.holds(0, 0, -4));
			assertTrue(far.holds(0, 4, 0), "beyond it");
			assertTrue(far.levelsLinked());

			// the game's terrain goes (the render distance turned down to nothing): the coarser patch is drawn that frame,
			// and the finer ones are asked for again
			for (int z = -NEAR; z <= NEAR; z++)
				for (int x = -NEAR; x <= NEAR; x++)
					far.nearChunk(x, z, -1);
			far.frame(X, Y, Z);
			assertTrue(far.holds(0, 0, 0), "asked for again at once");
			assertTrue(far.holds(1, 0, 0) && !far.standingIn(1, 0, 0), "the coarser patch drawn under it until it is whole");
			FarCullMeasurements.settle(far, X, Y, Z);
			assertTrue(far.holds(0, 0, 0) && far.holds(0, -1, -1));
			assertFalse(far.standingIn(1, 0, 0), "nothing stands in with nothing over it");
			assertTrue(far.levelsLinked());
		}
	}
}
