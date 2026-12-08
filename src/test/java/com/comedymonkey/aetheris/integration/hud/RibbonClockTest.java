package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A ribbon shows as long as the game's toast, half that when many wait, and fades in and out. */
class RibbonClockTest {
	@Test
	void aRibbonShowsAsLongAsTheGamesToast() {
		assertEquals(5000, RibbonClock.duration(1, 0));
		assertEquals(5000, RibbonClock.duration(1, 1));
		assertEquals(10000, RibbonClock.duration(2, 0));
		assertEquals(2500, RibbonClock.duration(1, RibbonClock.MANY));
	}

	@Test
	void manyWaitingCutTheOneShowingButNeverWithoutItsFade() {
		assertEquals(5000, RibbonClock.shortened(5000, 1000, 1, 1));
		assertEquals(2500, RibbonClock.shortened(5000, 1000, 2, 1));
		// already past the cut: it still fades out
		assertEquals(4000 + RibbonClock.FADE, RibbonClock.shortened(5000, 4000, 2, 1));
		assertEquals(2500, RibbonClock.shortened(2500, 2400, 3, 1));
	}

	@Test
	void itFadesInAndOut() {
		assertEquals(0, RibbonClock.alpha(0, 5000));
		assertEquals(0.5f, RibbonClock.alpha(125, 5000), 1e-4);
		assertEquals(1, RibbonClock.alpha(2500, 5000));
		assertTrue(RibbonClock.alpha(4900, 5000) < 0.5f);
		assertEquals(0, RibbonClock.alpha(5000, 5000));
	}
}
