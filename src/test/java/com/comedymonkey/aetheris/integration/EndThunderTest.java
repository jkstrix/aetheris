package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The End's thunder (EndThunder, decision 4): as late as sound takes to come from the bolt at 343 blocks a second, softer
 * and lower far off, never silent, never louder than the game's own.
 */
class EndThunderTest {
	@Test
	void thunderComesAsLateAsSoundFromTheBolt() {
		assertEquals(0, EndThunder.delayTicks(1));
		assertEquals(20, EndThunder.delayTicks(343), "a second from 343 blocks");
		assertEquals(Math.round(600 / 343.0 * 20), EndThunder.delayTicks(600));
	}

	@Test
	void farThunderIsSofterAndLower() {
		assertEquals(1, EndThunder.volume(200, 1), 1.0e-6, "full over the island");
		assertTrue(EndThunder.volume(800, 1) < EndThunder.volume(300, 1));
		assertTrue(EndThunder.volume(100000, 1) >= 0.2f - 1.0e-6, "never silent");
		assertTrue(EndThunder.volume(10, 1) <= 1, "never louder than the game's own");
		assertTrue(EndThunder.pitch(1200, 0.5f) < EndThunder.pitch(200, 0.5f), "lower far off, where it rolls");
		for (float seed = 0; seed <= 1; seed += 0.1f)
			for (double away = 1; away < 5000; away *= 2) {
				float pitch = EndThunder.pitch(away, seed);
				assertTrue(pitch >= 0.5f && pitch <= 2, "within what the game plays: " + pitch);
			}
	}
}
