package com.comedymonkey.aetheris.crossing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.crossing.CrossingStrength.Phase;

/**
 * What happens over time in the crossing (docs/phases/16-the-portal-crossing.md), and above all the promise to people
 * who must not be shown fast flashing: a flash over the whole screen starts at most once in a third of a second, and has
 * faded before the next, whatever the frame rate, the strength and the owner's multipliers; with the game's Hide
 * Lightning Flashes on there is no lightning and no flash at all.
 */
class CrossingTimelineTest {
	private static final CrossingTimeline.Settings LOUDEST = new CrossingTimeline.Settings(1, true, CrossingOverrides.MOST, CrossingOverrides.MOST, 1);

	/** Runs the timeline for so many seconds at this frame step, gathering the game times at which flashes started. */
	private static List<Double> flashStarts(CrossingTimeline timeline, double seconds, double step, float strength, Phase phase, CrossingTimeline.Settings settings,
		double startAt) {
		List<Double> starts = new ArrayList<>();
		int seen = timeline.flashesStarted();
		double lastStart = Double.NEGATIVE_INFINITY;
		for (double t = startAt; t < startAt + seconds; t += step) {
			timeline.advance(t, 12.5f, strength, phase, settings);
			if (timeline.flashesStarted() != seen) {
				assertEquals(seen + 1, timeline.flashesStarted(), "one flash at a time");
				seen = timeline.flashesStarted();
				starts.add(t);
				lastStart = t;
			} else if (t - lastStart >= CrossingTimeline.FLASH_LENGTH - 1e-9) {
				assertEquals(0, timeline.flashAmount(), 0f, "a flash has faded to nothing before the next may start, at " + t);
			}
		}
		return starts;
	}

	private static void neverMoreThanThreeASecond(List<Double> starts) {
		for (int i = 1; i < starts.size(); i++)
			assertTrue(starts.get(i) - starts.get(i - 1) >= CrossingTimeline.FLASH_GAP - 1e-9, "flashes " + starts.get(i - 1) + " and " + starts.get(i));
		for (int i = 3; i < starts.size(); i++)
			assertTrue(starts.get(i) - starts.get(i - 3) > 1.0, "four flashes within a second, ending at " + starts.get(i));
	}

	/** At the full crossing, in its finale, with every bolt and flash multiplied up as far as the owner can, at frame rates from 4 to 500. */
	@Test
	void neverMoreThanThreeFlashesASecond() {
		for (double step : new double[] {1 / 500.0, 1 / 144.0, 1 / 60.0, 1 / 20.0, 0.25}) {
			CrossingTimeline timeline = new CrossingTimeline();
			List<Double> starts = flashStarts(timeline, 60, step, 1, Phase.BETWEEN, LOUDEST, 1000);
			assertTrue(starts.size() > 100, "flashes come at the limit in the finale (" + starts.size() + " at a step of " + step + ")");
			neverMoreThanThreeASecond(starts);
		}
	}

	/** Going in from nothing to the full crossing and arriving, as in the game, at 60 frames a second. */
	@Test
	void aWholeCrossingKeepsTheRation() {
		CrossingTimeline timeline = new CrossingTimeline();
		List<Double> starts = new ArrayList<>();
		double t = 50;
		int seen = 0;
		for (int frame = 0; frame < 60 * 7; frame++, t += 1 / 60.0) {
			float s;
			Phase phase;
			if (frame < 240) {
				s = frame / 240f;
				phase = Phase.GOING_IN;
			} else if (frame < 300) {
				s = 1;
				phase = Phase.BETWEEN;
			} else {
				s = Math.max(0, 1 - (frame - 300) / 60f);
				phase = Phase.ARRIVING;
			}
			if (s <= 0 && phase == Phase.ARRIVING)
				break;
			timeline.advance(t, 0, s, phase, LOUDEST);
			if (timeline.flashesStarted() != seen) {
				seen = timeline.flashesStarted();
				starts.add(t);
			}
		}
		assertTrue(starts.size() >= 5);
		neverMoreThanThreeASecond(starts);
	}

	/** A crossing begun at once after another may not flash sooner than the ration allows. */
	@Test
	void theRationHoldsFromOneCrossingToTheNext() {
		CrossingTimeline timeline = new CrossingTimeline();
		List<Double> first = flashStarts(timeline, 2, 1 / 60.0, 1, Phase.BETWEEN, LOUDEST, 10);
		double last = first.get(first.size() - 1);
		timeline.forget();
		List<Double> second = flashStarts(timeline, 2, 1 / 60.0, 1, Phase.BETWEEN, LOUDEST, last + 0.05);
		assertTrue(second.get(0) - last >= CrossingTimeline.FLASH_GAP - 1e-9, "the next crossing's first flash waited");
	}

	/** Hide Lightning Flashes: no bolt, no flash, and a heartbeat at the portal's own slow rate. */
	@Test
	void hiddenFlashesMeanNoneAtAll() {
		CrossingTimeline timeline = new CrossingTimeline();
		CrossingTimeline.Settings hidden = new CrossingTimeline.Settings(1, false, CrossingOverrides.MOST, CrossingOverrides.MOST, 1);
		for (double t = 0; t < 20; t += 1 / 60.0) {
			float s = (float) Math.min(1, t / 4);
			timeline.advance(t, 0, s, t < 5 ? Phase.GOING_IN : Phase.ARRIVING, hidden);
			assertTrue(timeline.bolts().isEmpty());
			assertEquals(0, timeline.flashAmount(), 0f);
			assertEquals(1, timeline.beatRate(), 0f);
		}
		assertEquals(0, timeline.flashesStarted());
		assertEquals(0, timeline.boltsStarted());
	}

	/** Bolts come only above a little strength, more as it rises, more with the owner's multiplier, and never more than the shader can draw. */
	@Test
	void boltsComeWithTheStrength() {
		assertEquals(0, CrossingTimeline.boltsASecond(0.1f, false, false));
		assertTrue(CrossingTimeline.boltsASecond(0.5f, false, false) < CrossingTimeline.boltsASecond(0.9f, false, false));
		assertTrue(CrossingTimeline.boltsASecond(0.9f, false, true) > CrossingTimeline.boltsASecond(0.9f, false, false), "the finale has more");
		assertTrue(CrossingTimeline.boltsASecond(0.9f, true, false) < CrossingTimeline.boltsASecond(0.9f, false, false), "arriving has a few");
		int quiet = boltsIn(1), many = boltsIn(4);
		assertTrue(quiet > 20, "bolts at the full crossing: " + quiet);
		assertTrue(many > quiet * 2, "more with the multiplier: " + many + " against " + quiet);
		CrossingTimeline low = new CrossingTimeline();
		for (double t = 0; t < 10; t += 1 / 60.0)
			low.advance(t, 0, 0.1f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		assertEquals(0, low.boltsStarted(), "none at the first touch of the portal");
	}

	private static int boltsIn(float multiplier) {
		CrossingTimeline timeline = new CrossingTimeline();
		for (double t = 0; t < 5; t += 1 / 60.0) {
			timeline.advance(t, 0, 0.8f, Phase.GOING_IN, new CrossingTimeline.Settings(1, true, multiplier, 1, 1));
			assertTrue(timeline.bolts().size() <= CrossingTimeline.MOST_BOLTS);
		}
		return timeline.boltsStarted();
	}

	/** Bolts are chosen by the clock in steps, not by frames: much the same count at 30 and at 300 frames a second. */
	@Test
	void boltsDoNotDependOnTheFrameRate() {
		int[] counts = new int[2];
		double[] steps = {1 / 30.0, 1 / 300.0};
		for (int i = 0; i < 2; i++) {
			CrossingTimeline timeline = new CrossingTimeline();
			for (double t = 7; t < 17; t += steps[i])
				timeline.advance(t, 0, 0.7f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
			counts[i] = timeline.boltsStarted();
		}
		assertTrue(counts[0] > 30, "bolts: " + counts[0]);
		assertEquals(counts[1], counts[0], counts[1] * 0.1, "about the same: " + counts[0] + " and " + counts[1]);
	}

	/** The turning is added up: a jump in the strength changes the speed, not where the tear has got to. */
	@Test
	void theTurningIsAddedUp() {
		CrossingTimeline timeline = new CrossingTimeline();
		timeline.advance(1, 0, 0.2f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		float step = 1 / 60f;
		for (int i = 1; i < 60; i++)
			timeline.advance(1 + i * step, 0, 0.2f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		float before = timeline.turn();
		timeline.advance(1 + 60 * step, 0, 0.95f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		assertEquals(step * CrossingTimeline.turnSpeed(0.95f), timeline.turn() - before, 1e-4f);
		assertTrue(CrossingTimeline.turnSpeed(1) / CrossingTimeline.turnSpeed(0) > 10, "much faster at the full crossing");
		assertEquals((float) (2 * Math.PI * 6 / 180), CrossingTimeline.turnSpeed(0), 1e-6f, "the portal's own turn at the start");
	}

	/** Distortion Effects at 0: the tear does not turn and its depth does not rush; the owner's turn multiplier likewise. */
	@Test
	void noDistortionIsStill() {
		for (CrossingTimeline.Settings settings : new CrossingTimeline.Settings[] {new CrossingTimeline.Settings(0, true, 1, 1, 1),
			new CrossingTimeline.Settings(1, true, 1, 1, 0)}) {
			CrossingTimeline timeline = new CrossingTimeline();
			for (double t = 0; t < 5; t += 1 / 60.0)
				timeline.advance(t, 0, 0.9f, Phase.GOING_IN, settings);
			assertEquals(0, timeline.turn(), 0f);
			if (settings.distortion() == 0)
				assertEquals(0, timeline.rush(), 0f);
		}
	}

	/** The heartbeat starts in step with the portal's own, and quickens to three times its rate at the full crossing. */
	@Test
	void theHeartbeatStartsWithThePortalsAndQuickens() {
		CrossingTimeline timeline = new CrossingTimeline();
		timeline.advance(3, 7.0f, 0.01f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		float portal = 7.0f * 54f / 180f;
		assertEquals(portal - (float) Math.floor(portal), timeline.beatPhase(), 1e-5f);
		timeline.advance(3.01, 7.0f, 1, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		assertEquals(3, timeline.beatRate(), 1e-6f);
	}

	/** The arrival starts with its flash and a few bolts at once. */
	@Test
	void theArrivalStartsWithAFlashAndBolts() {
		CrossingTimeline timeline = new CrossingTimeline();
		timeline.advance(20, 0, 1, Phase.BETWEEN, CrossingTimeline.Settings.PLAIN);
		timeline.advance(20.4, 0, 1, Phase.BETWEEN, CrossingTimeline.Settings.PLAIN);
		int flashes = timeline.flashesStarted();
		timeline.advance(20.42, 0, 1, Phase.ARRIVING, CrossingTimeline.Settings.PLAIN);
		assertTrue(timeline.bolts().size() >= CrossingTimeline.ARRIVAL_BURST);
		double t = 20.42;
		while (timeline.flashesStarted() == flashes && t < 21) {
			t += 1 / 60.0;
			timeline.advance(t, 0, 0.9f, Phase.ARRIVING, CrossingTimeline.Settings.PLAIN);
		}
		assertTrue(t - 20.42 <= CrossingTimeline.FLASH_GAP + 0.02, "the arrival's flash waited at most the gap");
		assertEquals(0, timeline.flashColour(), "white-violet");
	}

	/** A jump in the game's clock (another world's, a command) is not time passing. */
	@Test
	void aJumpInTheClockIsNotTimePassing() {
		CrossingTimeline timeline = new CrossingTimeline();
		timeline.advance(100, 0, 0.5f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		timeline.advance(100.1, 0, 0.5f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		float turned = timeline.turn(), rift = timeline.riftSeconds();
		timeline.advance(5000, 0, 0.5f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		assertEquals(turned, timeline.turn(), 0f);
		assertEquals(rift, timeline.riftSeconds(), 0f);
		timeline.advance(20, 0, 0.5f, Phase.GOING_IN, CrossingTimeline.Settings.PLAIN);
		assertEquals(turned, timeline.turn(), 0f, "nor backwards");
	}
}
