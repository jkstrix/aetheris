package com.comedymonkey.aetheris.integration.far.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Which dimensions a server keeps far terrain for (review FAR9): those with a sky, the only ones the client draws it in;
 * a dimension with none (the Nether, the End) is neither captured, stored nor served, until the switch kept for their
 * own far terrain (O4, O6) is turned on.
 */
class FarServerLimitsTest {
	@Test
	void farTerrainIsKeptOnlyUnderASkyByDefault() {
		assertTrue(FarServerLimits.keeps(true), "the Overworld");
		assertFalse(FarServerLimits.KEEP_WITHOUT_SKY, "off until the Nether and the End have far terrain of their own");
		assertFalse(FarServerLimits.keeps(false), "the Nether and the End");
	}
}
