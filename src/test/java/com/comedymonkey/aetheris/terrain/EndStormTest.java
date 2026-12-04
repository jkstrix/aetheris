package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The End's storm (EndStorm): its bolts are sums of the game's time alone, one a minute on average and never two close
 * together (the owner, 2026-12-04), each flash brightening over several frames and fading smoothly (the plan's Comfort and
 * safety), struck within the storm over the island.
 */
class EndStormTest {
	@Test
	void theSameTimeGivesTheSameBolt() {
		for (long slot = -50; slot < 500; slot++)
			assertEquals(EndStorm.bolt(slot), EndStorm.bolt(slot), "slot " + slot);
	}

	@Test
	void oneAMinuteOnAverageAndNeverTwoClose() {
		double first = EndStorm.bolt(0).start(), last = Double.NEGATIVE_INFINITY;
		int slots = 20000;
		for (long slot = 0; slot < slots; slot++) {
			EndStorm.Bolt bolt = EndStorm.bolt(slot);
			assertTrue(bolt.start() >= slot * EndStorm.SLOT && bolt.start() < (slot + 1) * EndStorm.SLOT, "a bolt strikes within its own slot");
			assertTrue(bolt.start() - last >= 12 - 1.0e-9, "far enough from the last: " + (bolt.start() - last));
			last = bolt.start();
		}
		assertEquals(60, (last - first) / (slots - 1), 0.5, "a minute apart on average");
	}

	@Test
	void aFlashBrightensOverSeveralFramesAndFadesSmoothly() {
		assertEquals(0, EndStorm.envelope(-0.01));
		// at 240 frames a second, the first frame of a flash is a small part of it, and it is full only after several
		assertTrue(EndStorm.envelope(1 / 240.0) < 0.05, "not in one frame: " + EndStorm.envelope(1 / 240.0));
		assertTrue(EndStorm.envelope(1 / 60.0) < 0.15, "not in one frame at sixty either: " + EndStorm.envelope(1 / 60.0));
		assertEquals(1, EndStorm.envelope(EndStorm.RISE), 1.0e-6);
		float before = EndStorm.envelope(EndStorm.RISE);
		for (double t = EndStorm.RISE; t <= EndStorm.GONE + 0.01; t += 0.01) {
			float now = EndStorm.envelope(t);
			assertTrue(now <= before + 1.0e-6, "falling after its peak: " + t);
			assertTrue(before - now < 0.05, "smoothly, never stepping down: " + t);
			before = now;
		}
		assertEquals(0, EndStorm.envelope(EndStorm.GONE + 0.001));
	}

	@Test
	void boltsStrikeInTheStormOverTheIsland() {
		for (long slot = 0; slot < 4000; slot++) {
			EndStorm.Bolt bolt = EndStorm.bolt(slot);
			assertTrue(Math.hypot(bolt.x(), bolt.z()) <= EndStorm.RADIUS + 1.0e-3);
			assertTrue(bolt.y() >= EndStorm.LOW && bolt.y() <= EndStorm.HIGH);
			assertTrue(bolt.peak() > 0.5f && bolt.peak() <= 1);
		}
	}

	@Test
	void theBrightestBoltNowIsFound() {
		EndStorm.Bolt bolt = EndStorm.bolt(3);
		double at = bolt.start() + EndStorm.RISE;
		EndStorm.Lit lit = EndStorm.lit(at);
		assertNotNull(lit);
		assertEquals(bolt, lit.bolt());
		assertTrue(lit.brightness() > 0.5f);
		assertEquals(bolt, EndStorm.newest(at));
		// and between bolts, none lit
		assertEquals(null, EndStorm.lit(bolt.start() - 1));
	}
}
