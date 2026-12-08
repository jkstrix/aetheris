package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.world.BossEvent;

/** A boss bar's row: its tag fits the widest name within the screen, its notches, its share and the trail of health lost. */
class BossRowTest {
	@Test
	void theTagFitsTheWidestNameButNeverLeavesTheScreen() {
		assertEquals(BossRow.LEAST_TAG, BossRow.tagWidth(10, 640, 24));
		assertEquals(108, BossRow.tagWidth(100, 640, 24));
		int narrow = 300;
		int tag = BossRow.tagWidth(400, narrow, 24);
		assertTrue(BossRow.fixedWidth(24) + tag <= narrow - 2 * BossRow.MARGIN, "the row stays on a narrow screen");
	}

	@Test
	void notchesCutTheBarEvenly() {
		assertArrayEquals(new int[0], BossRow.notchPlaces(BossRow.notches(BossEvent.BossBarOverlay.PROGRESS), 125));
		assertArrayEquals(new int[] { 25, 50, 75, 100 }, BossRow.notchPlaces(5, 125));
		assertEquals(9, BossRow.notchPlaces(BossRow.notches(BossEvent.BossBarOverlay.NOTCHED_10), 125).length);
		assertEquals(19, BossRow.notchPlaces(BossRow.notches(BossEvent.BossBarOverlay.NOTCHED_20), 125).length);
	}

	@Test
	void anyHealthLeftShows() {
		assertEquals(0, BossRow.filled(0, 125));
		assertEquals(1, BossRow.filled(0.001f, 125));
		assertEquals(125, BossRow.filled(1.5f, 125));
		assertEquals("62%", BossRow.percent(0.62f));
	}

	@Test
	void everyColourHasItsOwn() {
		assertEquals(BossEvent.BossBarColor.values().length,
			java.util.Arrays.stream(BossEvent.BossBarColor.values()).mapToInt(BossRow::colour).distinct().count());
	}

	@Test
	void theTrailHoldsThenFallsToTheBar() {
		BossRow.Trail trail = new BossRow.Trail();
		assertEquals(1f, trail.update(1f, 0));
		// a hit: the trail holds at the health before it
		assertEquals(1f, trail.update(0.6f, 100));
		assertEquals(1f, trail.update(0.6f, 100 + BossRow.TRAIL_HOLD_MILLIS - 10));
		// then falls, and meets the bar
		float falling = trail.update(0.6f, 100 + BossRow.TRAIL_HOLD_MILLIS + 250);
		assertTrue(falling < 1f && falling > 0.6f, "falling: " + falling);
		assertEquals(0.6f, trail.update(0.6f, 100 + BossRow.TRAIL_HOLD_MILLIS + 2000));
		// healing has no trail
		assertEquals(0.9f, trail.update(0.9f, 5000));
	}
}
