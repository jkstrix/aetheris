package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Which dimensions a server keeps far terrain for (review FAR9): those with a sky, where the client draws it; and the End
 * (work list O6, the owner's decision 2), where the client draws it while End Atmosphere is on. Another dimension with none
 * (the Nether) is neither captured, stored nor served, until the switch kept for its own far terrain (O4) is turned on.
 */
class FarServerLimitsTest {
	@Test
	void farTerrainIsKeptUnderASkyAndInTheEndByDefault() {
		assertTrue(FarServerLimits.keeps(true, false), "the Overworld");
		assertFalse(FarServerLimits.KEEP_WITHOUT_SKY, "off until the Nether has far terrain of its own");
		assertFalse(FarServerLimits.keeps(false, false), "the Nether");
		assertTrue(FarServerLimits.KEEP_IN_THE_END, "the End's, on at the owner's word");
		assertTrue(FarServerLimits.keeps(false, true), "the End");
	}
}
