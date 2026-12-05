package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FrameRateTargetTest {
	private static final int[] DLSS = {67, 58, 50}, AETHERIS = {100, 67, 58, 50};
	private static final long MS = 1_000_000L;

	/** Runs frames at a steady rate for a while; the scale at the last of them. */
	private static int run(FrameRateTarget target, int fps, int[] scales, int player, long[] clock, double seconds) {
		int scale = player;
		long step = 1_000_000_000L / fps;
		for (long end = clock[0] + (long) (seconds * 1.0e9); clock[0] < end; clock[0] += step)
			scale = target.scale(120, scales, player, 1, clock[0]);
		return scale;
	}

	@Test
	void noTargetGivesThePlayersScale() {
		FrameRateTarget target = new FrameRateTarget();
		assertEquals(67, target.scale(0, DLSS, 67, 1, 0));
		assertEquals(100, target.scale(0, AETHERIS, 100, 1, 0));
		assertEquals(100, target.scale(120, new int[0], 100, 1, 0), "no upscaler, no scales to move between");
	}

	@Test
	void itStepsDownWhenShortAndNotFasterThanTheSettling() {
		FrameRateTarget target = new FrameRateTarget();
		long[] clock = {0};
		assertEquals(67, run(target, 100, DLSS, 67, clock, 0.95), "nothing before a second's measure");
		assertEquals(58, run(target, 100, DLSS, 67, clock, 0.1), "then one step");
		assertEquals(58, run(target, 100, DLSS, 67, clock, 1.5), "settling after the change");
		assertEquals(50, run(target, 100, DLSS, 67, clock, 2.5));
		assertEquals(50, run(target, 100, DLSS, 67, clock, 5), "and no lower than the last step");
	}

	@Test
	void itStepsBackUpOnlyWhenTheStepUpWouldHoldTheTarget() {
		FrameRateTarget target = new FrameRateTarget();
		long[] clock = {0};
		assertEquals(58, run(target, 100, DLSS, 67, clock, 1.05));
		// 130 at 58: 130 * (58/67)^2 = 97, short of 126: stays
		assertEquals(58, run(target, 130, DLSS, 67, clock, 10));
		// 175 at 58: 175 * 0.749 = 131, over 126: back to the player's 67
		assertEquals(67, run(target, 175, DLSS, 67, clock, 7));
		assertEquals(67, run(target, 300, DLSS, 67, clock, 10), "never above the player's own scale");
	}

	@Test
	void framesShownCountWithFrameGeneration() {
		FrameRateTarget target = new FrameRateTarget();
		long clock = 0;
		int scale = 67;
		for (int i = 0; i < 200; i++, clock += 10 * MS)
			scale = target.scale(120, DLSS, 67, 2, clock);
		assertEquals(67, scale, "100 drawn, 200 shown: over 120");
		assertEquals(200, target.measured(), 1);
	}

	@Test
	void aPauseStartsTheMeasureAgain() {
		FrameRateTarget target = new FrameRateTarget();
		long clock = 0;
		target.scale(120, DLSS, 67, 1, clock);
		// a frame now and then across a menu: never a second's measure of real frames
		for (int i = 0; i < 20; i++)
			assertEquals(67, target.scale(120, DLSS, 67, 1, clock += 400 * MS));
	}

	@Test
	void aLowerPlayerScaleIsTheBestItGives() {
		FrameRateTarget target = new FrameRateTarget();
		assertEquals(58, target.scale(120, DLSS, 58, 1, 0));
		assertEquals(0, FrameRateTarget.firstStep(AETHERIS, 100));
		assertEquals(2, FrameRateTarget.firstStep(AETHERIS, 60));
	}
}
