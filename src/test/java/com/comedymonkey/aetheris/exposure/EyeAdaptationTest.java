package com.comedymonkey.aetheris.exposure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Automatic exposure's arithmetic, against the rule it is anchored to (0.62 by day, 1.0 at night): what the histogram's
 * trimmed average is, what exposure scenes ask for, how the exposure follows over the game's time, and when it is taken
 * at once.
 */
class EyeAdaptationTest {
	private static final double DAY = 0.62, NIGHT = 1.0;
	private static final double LOW = ExposureMeter.LOG2_LOW, HIGH = ExposureMeter.LOG2_HIGH;
	/** Scenes by the lighting's own numbers (EyeAdaptation's notes): a usual day, a usual moonlit night, a torchlit cave, a lava lake. */
	private static final double USUAL_DAY = EyeAdaptation.DAY_SCENE, USUAL_NIGHT = -7.5, TORCHLIT_CAVE = -5.0, LAVA = 0.3;

	private static double log2(double value) {
		return Math.log(value) / Math.log(2);
	}

	/** A histogram with all its weight in the bin that holds this brightness. */
	private static long[] all(double log2, long weight) {
		long[] bins = new long[ExposureMeter.BINS];
		bins[bin(log2)] = weight;
		return bins;
	}

	private static int bin(double log2) {
		return (int) Math.floor((log2 - LOW) * ExposureMeter.BINS / (HIGH - LOW));
	}

	private static double centre(int bin) {
		return LOW + (bin + 0.5) * (HIGH - LOW) / ExposureMeter.BINS;
	}

	@Test
	void theTrimmedAverageOfOneBinIsThatBinsMiddle() {
		assertEquals(centre(bin(-3)), EyeAdaptation.trimmedMeanLog2(all(-3, 1000), LOW, HIGH), 1e-12);
		assertTrue(Double.isNaN(EyeAdaptation.trimmedMeanLog2(new long[ExposureMeter.BINS], LOW, HIGH)), "an empty histogram has no average");
	}

	@Test
	void theSunsDiscAndTheDarkestShadowAreLeftOut() {
		long[] bins = all(-3, 1000);
		// the sun's disc, a twentieth of the weight less a little, at the brightest the curve can say: left out whole
		bins[bin(2.5)] += 50;
		// and the black of a cave's far end, a tenth of the weight less a little: left out whole too
		bins[0] += 110;
		assertEquals(centre(bin(-3)), EyeAdaptation.trimmedMeanLog2(bins, LOW, HIGH), 1e-9);
	}

	@Test
	void aBinCutByALimitCountsWithThePartInside() {
		long[] bins = new long[ExposureMeter.BINS];
		bins[10] = 50;
		bins[20] = 50;
		// 100 in all: the darkest 10 and the brightest 5 are left out, so 40 of bin 10 and 45 of bin 20 count
		double expected = (40 * centre(10) + 45 * centre(20)) / 85;
		assertEquals(expected, EyeAdaptation.trimmedMeanLog2(bins, LOW, HIGH), 1e-9);
	}

	@Test
	void aUsualDayAndAUsualNightKeepTheRulesExposureExactly() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		// looking down at the grass, across a valley, or up into a bright sky with the land in view
		for (double scene = USUAL_DAY - EyeAdaptation.DAY_WIDTH; scene <= USUAL_DAY + EyeAdaptation.DAY_WIDTH; scene += 0.25)
			assertEquals(0.0, eye.targetStops(scene, DAY, 0), 0.0, "a usual day at " + scene);
		for (double scene = USUAL_NIGHT - 1.5; scene <= USUAL_NIGHT + 2.5; scene += 0.25)
			assertEquals(0.0, eye.targetStops(scene, NIGHT, 0), 0.0, "a usual night at " + scene);
	}

	@Test
	void aSettledUsualSceneIsExactlyTheRulesExposure() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		eye.update(0, TORCHLIT_CAVE, DAY, 0);
		double t = 0;
		for (int frame = 0; frame < 600; frame++)
			eye.update(t += 1 / 60.0, USUAL_DAY, DAY, 0);
		assertEquals(0.0, eye.stops(), 0.0);
		// so the renderer's exposure, multiplied by this, is the very number it is with automatic exposure off
		assertEquals(1.0f, (float) Math.pow(2, eye.stops()), 0.0f);
	}

	@Test
	void aCaveByDayOpensToTheNightExposureAndAtNightStaysAsItIs() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		assertEquals(log2(NIGHT / DAY), eye.targetStops(TORCHLIT_CAVE, DAY, 0), 1e-12);
		assertEquals(0.0, eye.targetStops(TORCHLIT_CAVE, NIGHT, 0), 0.0);
	}

	@Test
	void lavaAtNightIsTurnedDownAndHalfwayScenesAreNearlyTheRule() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		assertTrue(eye.targetStops(LAVA, NIGHT, 0) < -0.75, "lava at night: " + eye.targetStops(LAVA, NIGHT, 0));
		// and a sky full of sun by day, a stop and a half above a usual day, a little
		assertTrue(eye.targetStops(USUAL_DAY + 1.5, DAY, 0) < -0.2, "a bright sky: " + eye.targetStops(USUAL_DAY + 1.5, DAY, 0));
		// at dusk (daylight a half, the rule's exposure 0.81) a scene between a day's and a cave's brightness
		assertTrue(Math.abs(eye.targetStops(-3, 0.81, 0)) < 0.05, "dusk: " + eye.targetStops(-3, 0.81, 0));
	}

	@Test
	void theExposureStaysWithinItsLimits() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		assertEquals(log2(DAY) - EyeAdaptation.MOST_CLOSED, eye.wantedLog2(50), 1e-12);
		assertEquals(log2(NIGHT) + EyeAdaptation.MOST_OPEN, eye.wantedLog2(-50), 1e-12);
		for (double scene = -30; scene <= 10; scene += 0.1) {
			double wanted = eye.wantedLog2(scene);
			assertTrue(wanted >= log2(DAY) - EyeAdaptation.MOST_CLOSED - 1e-12 && wanted <= log2(NIGHT) + EyeAdaptation.MOST_OPEN + 1e-12, "at " + scene);
		}
	}

	@Test
	void theCurveHasNoStepsAndNeverOpensForABrighterScene() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		double before = eye.wantedLog2(-30);
		for (double scene = -30; scene <= 10; scene += 0.01) {
			double wanted = eye.wantedLog2(scene);
			assertTrue(wanted <= before + 1e-12, "brighter but more open at " + scene);
			assertTrue(before - wanted < 0.01, "a step at " + scene);
			before = wanted;
		}
	}

	@Test
	void compensationIsAddedWhole() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		assertEquals(0.7, eye.targetStops(USUAL_DAY, DAY, 0.7), 1e-12);
		assertEquals(log2(NIGHT / DAY) - 1, eye.targetStops(TORCHLIT_CAVE, DAY, -1), 1e-12);
	}

	@Test
	void theEyeOpensSlowlyAndClosesQuickly() {
		double open = log2(NIGHT / DAY);
		// into a cave by day: after the closing time, still under half way
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		eye.update(0, USUAL_DAY, DAY, 0);
		eye.update(EyeAdaptation.CLOSING_SECONDS, TORCHLIT_CAVE, DAY, 0);
		assertTrue(eye.stops() < 0.25 * open, "opened by " + eye.stops());
		// and after the opening time, all but 1/e of the way
		eye.update(EyeAdaptation.OPENING_SECONDS, Double.NaN, DAY, 0);
		assertEquals(open * (1 - Math.exp(-1)), eye.stops(), 1e-9);
		// out into daylight: all but 1/e of the way back in the closing time
		EyeAdaptation out = new EyeAdaptation(DAY, NIGHT);
		out.update(0, TORCHLIT_CAVE, DAY, 0);
		out.update(EyeAdaptation.CLOSING_SECONDS, USUAL_DAY, DAY, 0);
		assertEquals(open * Math.exp(-1), out.stops(), 1e-9);
	}

	@Test
	void theFrameRateDoesNotMatterOnlyTheGamesTime() {
		double slow = walkIntoACave(30), fast = walkIntoACave(240);
		assertEquals(slow, fast, 1e-9);
		assertTrue(slow > 0.3, "it has opened: " + slow);
	}

	/** Two seconds into a cave by day at this many frames a second; the stops at the end. */
	private static double walkIntoACave(int framesPerSecond) {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		eye.update(0, USUAL_DAY, DAY, 0);
		for (int frame = 1; frame <= 2 * framesPerSecond; frame++)
			eye.update(frame / (double) framesPerSecond, TORCHLIT_CAVE, DAY, 0);
		return eye.stops();
	}

	@Test
	void aPausedGameHoldsStillAndTimeGoingBackMovesNothing() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		eye.update(10, USUAL_DAY, DAY, 0);
		for (int frame = 0; frame < 100; frame++)
			eye.update(10, TORCHLIT_CAVE, DAY, 0);
		assertEquals(0.0, eye.stops(), 0.0);
		eye.update(9.5, TORCHLIT_CAVE, DAY, 0);
		assertEquals(0.0, eye.stops(), 0.0);
		// and when the clock catches up, only the time beyond where it had been counts
		eye.update(10 + EyeAdaptation.OPENING_SECONDS, TORCHLIT_CAVE, DAY, 0);
		assertEquals(log2(NIGHT / DAY) * (1 - Math.exp(-1)), eye.stops(), 1e-9);
	}

	@Test
	void afterAResetTheRuleHoldsUntilTheFirstReadingWhichIsTakenAtOnce() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		assertEquals(0.3, eye.update(0, Double.NaN, DAY, 0.3), 0.0);
		assertEquals(log2(NIGHT / DAY) + 0.3, eye.update(0.01, TORCHLIT_CAVE, DAY, 0.3), 1e-12);
		eye.reset();
		assertEquals(0.3, eye.update(0.02, Double.NaN, DAY, 0.3), 0.0);
		assertTrue(Double.isNaN(eye.sceneLog2()));
		assertEquals(0.3, eye.update(0.03, USUAL_DAY, DAY, 0.3), 1e-12);
		// another world's clock may stand behind this one's: after a reset it is taken as it is
		eye.reset();
		eye.update(0.001, LAVA, NIGHT, 0);
		eye.update(0.001 + EyeAdaptation.OPENING_SECONDS, USUAL_NIGHT, NIGHT, 0);
		assertEquals(eye.targetStops(LAVA, NIGHT, 0) * Math.exp(-1), eye.stops(), 1e-9);
	}

	@Test
	void jitterInTheReadingsDoesNotMakeTheExposureFlicker() {
		// a cave a little brighter than torchlit, where the exposure is on the slope between night and day; the readings
		// go up and down by a hundredth of a stop from frame to frame, as an upscaler's jitter might make them
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		double scene = -4;
		eye.update(0, scene, DAY, 0);
		double t = 0, low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
		for (int frame = 0; frame < 2000; frame++) {
			double stops = eye.update(t += 1 / 240.0, scene + (frame % 2 == 0 ? 0.01 : -0.01), DAY, 0);
			if (frame > 1000) {
				low = Math.min(low, stops);
				high = Math.max(high, stops);
			}
		}
		assertTrue(high - low < 1e-4, "the exposure moved by " + (high - low) + " stops from frame to frame");
	}

	@Test
	void theSameReadingsAndTimesGiveTheSameExposure() {
		double[] first = record(), second = record();
		assertEquals(first.length, second.length);
		for (int i = 0; i < first.length; i++)
			assertEquals(first[i], second[i], 0.0);
	}

	private static double[] record() {
		EyeAdaptation eye = new EyeAdaptation(DAY, NIGHT);
		double[] stops = new double[300];
		for (int frame = 0; frame < stops.length; frame++)
			stops[frame] = eye.update(frame / 60.0, frame < 100 ? USUAL_DAY : frame < 200 ? TORCHLIT_CAVE : LAVA, frame < 150 ? DAY : NIGHT, 0);
		return stops;
	}

	/**
	 * One made anew, as integration.AutoExposure makes it with each engine and whenever it stops (review TD18), follows
	 * every scene, step for step, exactly as one that is reset does.
	 */
	@Test
	void oneMadeAnewIsAsOneReset() {
		EyeAdaptation reset = new EyeAdaptation(DAY, NIGHT);
		for (int frame = 0; frame < 90; frame++)
			reset.update(frame / 60.0, frame < 40 ? TORCHLIT_CAVE : LAVA, NIGHT, 0.3);
		reset.reset();
		EyeAdaptation made = new EyeAdaptation(DAY, NIGHT);
		assertEquals(made.stops(), reset.stops());
		assertEquals(Double.doubleToLongBits(made.sceneLog2()), Double.doubleToLongBits(reset.sceneLog2()));
		for (int frame = 0; frame < 300; frame++) {
			double seconds = 40 + frame / 60.0, scene = frame % 7 == 3 ? Double.NaN : frame < 100 ? USUAL_DAY : frame < 200 ? TORCHLIT_CAVE : LAVA;
			double rule = frame < 150 ? DAY : NIGHT;
			assertEquals(Double.doubleToLongBits(made.update(seconds, scene, rule, 0)), Double.doubleToLongBits(reset.update(seconds, scene, rule, 0)), "frame " + frame);
		}
	}
}
