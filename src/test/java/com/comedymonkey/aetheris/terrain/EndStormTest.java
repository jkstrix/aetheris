package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The End's storm (EndStorm): its bolts are sums of the game's time alone, never more than two a second, each flash
 * brightening over several frames and fading smoothly (the plan's Comfort and safety), struck within the storm over the
 * island, and fewer once the dragon is dead (decision 1).
 */
class EndStormTest {
	@Test
	void theSameTimeGivesTheSameBolt() {
		for (long slot = -50; slot < 500; slot++) {
			EndStorm.Bolt one = EndStorm.bolt(slot, 0.7f), other = EndStorm.bolt(slot, 0.7f);
			assertEquals(one, other, "slot " + slot);
		}
	}

	@Test
	void neverMoreThanTwoFlashesASecond() {
		for (float mood : new float[] {0, 0.15f, 0.7f, 1}) {
			double last = Double.NEGATIVE_INFINITY;
			int bolts = 0;
			for (long slot = 0; slot < 20000; slot++) {
				EndStorm.Bolt bolt = EndStorm.bolt(slot, mood);
				if (bolt == null)
					continue;
				bolts++;
				assertTrue(bolt.start() >= slot * EndStorm.SLOT && bolt.start() < (slot + 1) * EndStorm.SLOT, "a bolt strikes within its own slot");
				// (two in neighbouring slots are at least three twentieths of a second apart)
				assertTrue(bolt.start() - last >= 0.15 - 1.0e-9, "far enough from the last: " + (bolt.start() - last));
				last = bolt.start();
			}
			assertTrue(bolts <= 20000 * 0.7, "at most one a slot of half a second, and in most slots none: " + bolts);
		}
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
			EndStorm.Bolt bolt = EndStorm.bolt(slot, 1);
			if (bolt == null)
				continue;
			assertTrue(Math.hypot(bolt.x(), bolt.z()) <= EndStorm.RADIUS + 1.0e-3);
			assertTrue(bolt.y() >= EndStorm.LOW && bolt.y() <= EndStorm.HIGH);
			assertTrue(bolt.peak() > 0.5f && bolt.peak() <= 1);
		}
	}

	@Test
	void theStormBroodsOnceTheDragonIsDead() {
		int brooding = 0, furious = 0, wildest = 0;
		for (long slot = 0; slot < 20000; slot++) {
			brooding += EndStorm.bolt(slot, 0.15f) != null ? 1 : 0;
			furious += EndStorm.bolt(slot, 0.7f) != null ? 1 : 0;
			wildest += EndStorm.bolt(slot, 1) != null ? 1 : 0;
		}
		assertTrue(brooding * 3 < furious && furious < wildest, brooding + ", " + furious + ", " + wildest);
		assertTrue(wildest < 20000 * 0.7, "never a bolt in every slot");
	}

	@Test
	void theBrightestBoltNowIsFound() {
		double at = -1;
		for (long slot = 0; slot < 1000 && at < 0; slot++) {
			EndStorm.Bolt bolt = EndStorm.bolt(slot, 0.7f);
			if (bolt != null)
				at = bolt.start() + EndStorm.RISE;
		}
		EndStorm.Lit lit = EndStorm.lit(at, 0.7f);
		assertNotNull(lit);
		assertTrue(lit.brightness() > 0.5f);
		assertNotNull(EndStorm.newest(at, 0.7f));
	}
}
