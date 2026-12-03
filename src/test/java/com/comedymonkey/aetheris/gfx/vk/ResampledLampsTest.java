package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Resampled lamp selection's arithmetic (LMP8; ResampledLamps, step for step as vk/traced_light_resampled.glsl): the
 * weights are the lamps' loop's and the lighting's, a reservoir holds each lamp by its weight and two merge into the
 * reservoir of both, the strongest are asked exactly and every other lamp goes into a reservoir once, the answers it gives
 * are the light that arrives in expectation, and in a model of a street the warp's loop is three steps where it was a
 * dozen.
 */
class ResampledLampsTest {
	/** Lamp i's weight at a pixel on a floor facing up at the origin, from where it stands. */
	private static float weightAt(float lampX, float lampY, float lampZ, float reach) {
		return ResampledLamps.weight(lampX, lampY, lampZ, reach, 0, 0, 0, 0, 1, 0);
	}

	@Test
	void aLampsWeightIsTheLightingsFalloffWhereTheLoopWouldAskIt() {
		// out of reach, or behind the surface by the loop's own test (the lamp taken to stand 0.6 off it): not asked
		assertTrue(weightAt(0, 15.5f, 0, 15) < 0);
		assertTrue(weightAt(0, -3, 0, 15) < 0, "below the floor");
		assertTrue(weightAt(0, 15, 0, 0) < 0, "a light given no reach is sent no ray");
		// in reach: left cubed over 1 + 0.08 d squared, by its reach, by how the surface faces it from 0.6 off
		float away = (float) Math.sqrt(4 * 4 + 3 * 3);
		float left = 1 - away / 15, facing = (3 + 0.6f) / (float) Math.sqrt(4 * 4 + 3.6f * 3.6f);
		assertEquals(left * left * left / (1 + 0.08f * away * away) * 15 * facing, weightAt(4, 3, 0, 15), 1e-6f);
		// a lamp level with the surface is still asked (the loop lets it stand up to a fifth of its distance behind), and
		// weighs nothing by the falloff: it is given the least weight, so it can still be drawn
		float level = weightAt(5, -0.6f, 0, 15);
		assertEquals(ResampledLamps.LEAST_WEIGHT, level);
		// nearer is stronger
		assertTrue(weightAt(0, 2, 0, 15) > weightAt(0, 6, 0, 15));
	}

	@Test
	void aReservoirHoldsEachLampByItsWeight() {
		float[] weights = {0.5f, 3.0f, 0.01f, 1.5f, 1.0f, 2.0f};
		float total = 0;
		for (float w : weights)
			total += w;
		int[] held = new int[weights.length];
		int trials = 400_000, state = 12345;
		for (int t = 0; t < trials; t++) {
			ResampledLamps.Reservoir reservoir = new ResampledLamps.Reservoir();
			for (int i = 0; i < weights.length; i++) {
				state = ResampledLamps.step(state);
				reservoir.update(i, weights[i], ResampledLamps.unit(state));
			}
			assertEquals(weights.length, reservoir.count);
			assertEquals(total, reservoir.total, 1e-5f);
			held[reservoir.held]++;
		}
		for (int i = 0; i < weights.length; i++) {
			double expected = trials * weights[i] / total, spread = Math.sqrt(expected * (1 - weights[i] / total));
			assertEquals(expected, held[i], 5 * spread + 2, "lamp " + i + " held " + held[i] + " times");
		}
		// the first lamp put in is always held: a draw is below one
		ResampledLamps.Reservoir one = new ResampledLamps.Reservoir();
		one.update(7, 1.0e-7f, 0.9999999f);
		assertEquals(7, one.held);
	}

	@Test
	void twoReservoirsMergeIntoTheReservoirOfAllTheirLamps() {
		float[] weights = {0.5f, 3.0f, 0.25f, 1.5f, 1.0f, 2.0f, 0.75f};
		float total = 0;
		for (float w : weights)
			total += w;
		int[] held = new int[weights.length];
		int trials = 400_000, state = 777;
		for (int t = 0; t < trials; t++) {
			ResampledLamps.Reservoir first = new ResampledLamps.Reservoir(), second = new ResampledLamps.Reservoir();
			for (int i = 0; i < weights.length; i++) {
				state = ResampledLamps.step(state);
				(i % 3 == 0 ? second : first).update(i, weights[i], ResampledLamps.unit(state));
			}
			state = ResampledLamps.step(state);
			first.merge(second, ResampledLamps.unit(state));
			assertEquals(weights.length, first.count);
			assertEquals(total, first.total, 1e-5f);
			held[first.held]++;
		}
		for (int i = 0; i < weights.length; i++) {
			double expected = trials * weights[i] / total, spread = Math.sqrt(expected * (1 - weights[i] / total));
			assertEquals(expected, held[i], 5 * spread + 2, "lamp " + i);
		}
		// an empty reservoir merged takes nothing, and into an empty one gives its own
		ResampledLamps.Reservoir some = new ResampledLamps.Reservoir(), none = new ResampledLamps.Reservoir();
		some.update(3, 2.0f, 0.5f);
		some.merge(none, 0.0f);
		assertEquals(3, some.held);
		none.merge(some, 0.99f);
		assertEquals(3, none.held);
	}

	/** Random lamps' weights for a pixel: some not in reach (less than nothing), the rest spread over three orders. */
	private static float[] lamps(Random random, int count) {
		float[] weights = new float[count];
		for (int i = 0; i < count; i++)
			weights[i] = random.nextFloat() < 0.25f ? -1.0f : (float) Math.pow(10, random.nextFloat() * 3 - 2);
		return weights;
	}

	@Test
	void theStrongestAreAskedExactlyAndEveryOtherLampGoesIntoAReservoirOnce() {
		Random random = new Random(5);
		for (int trial = 0; trial < 2000; trial++) {
			float[] weights = lamps(random, 1 + random.nextInt(63));
			int exact = random.nextInt(ResampledLamps.MOST_EXACT + 1), rays = 1 + random.nextInt(ResampledLamps.MOST_RAYS);
			ResampledLamps.Choice choice = ResampledLamps.choose(weights, null, exact, rays, random.nextInt());
			List<Integer> inReach = new ArrayList<>();
			for (int i = 0; i < weights.length; i++)
				if (weights[i] >= 0)
					inReach.add(i);
			inReach.sort((a, b) -> Float.compare(weights[b], weights[a]));
			long strongest = 0, rest = 0;
			for (int k = 0; k < inReach.size(); k++)
				if (k < exact)
					strongest |= 1L << inReach.get(k);
				else
					rest |= 1L << inReach.get(k);
			long members = 0;
			for (int s = 0; s < rays; s++) {
				assertEquals(0, members & choice.members()[s], "a lamp in two reservoirs");
				members |= choice.members()[s];
				int drawn = choice.drawn()[s];
				assertEquals(choice.members()[s] == 0, drawn < 0, "a reservoir draws where it holds lamps");
				if (drawn >= 0)
					assertTrue((choice.members()[s] >> drawn & 1) != 0);
				float sum = 0;
				for (long left = choice.members()[s]; left != 0; left &= left - 1)
					sum += weights[Long.numberOfTrailingZeros(left)];
				assertEquals(sum, choice.totals()[s], sum * 1e-5f + 1e-9f, "a reservoir's weight is its lamps'");
			}
			assertEquals(rest, members, "every lamp but the strongest goes into a reservoir, once");
			assertEquals(strongest, choice.asked() & ~members, "the strongest are asked");
			assertTrue(Long.bitCount(choice.asked()) <= exact + rays);
		}
	}

	@Test
	void lampsGlassColouredAreAskedExactlyAheadOfTheRest() {
		float[] weights = {0.1f, 5.0f, 0.2f, 4.0f, 0.3f, 3.0f, 0.4f, 0.5f, 0.6f};
		boolean[] glassy = {true, false, true, false, true, false, true, false, false};
		ResampledLamps.Choice choice = ResampledLamps.choose(weights, glassy, 2, 1, 99);
		// the first three glass coloured (lamps 0, 2, 4: at most three), then the two strongest of the rest (1 and 3)
		assertEquals(0b11111L, choice.asked() & 0b11111L);
		// lamp 6 is past the three and goes in with the rest, as do 5, 7 and 8
		assertEquals(0b111100000L, choice.members()[0]);
		assertEquals(6, Long.bitCount(choice.asked()));
	}

	/**
	 * The light that arrives, as the answers' bits give it (each lamp's weight where its bit says it reaches), averaged over
	 * the draws: the same as the lamps' own answers give it, for random lamps, shadows and glass, one reservoir or two.
	 */
	@Test
	void theAnswersGiveTheLightThatArrivesInExpectation() {
		Random random = new Random(11);
		for (int trial = 0; trial < 60; trial++) {
			float[] weights = lamps(random, 4 + random.nextInt(40));
			boolean[] reaches = new boolean[weights.length], glassy = new boolean[weights.length];
			double arrives = 0;
			for (int i = 0; i < weights.length; i++) {
				reaches[i] = random.nextFloat() < 0.6f;
				glassy[i] = random.nextFloat() < 0.05f;
				if (weights[i] >= 0 && reaches[i])
					arrives += weights[i];
			}
			int exact = trial % (ResampledLamps.MOST_EXACT + 1), rays = 1 + trial % 2;
			double sum = 0, squares = 0;
			int draws = 40_000;
			for (int d = 0; d < draws; d++) {
				ResampledLamps.Choice choice = ResampledLamps.choose(weights, glassy, exact, rays, ResampledLamps.seed(d * 0.37f, trial, 1.5f, 1 + d % 256));
				long bits = ResampledLamps.answers(choice, reaches);
				double light = 0;
				for (int i = 0; i < weights.length; i++)
					if (weights[i] >= 0 && (bits >> i & 1) != 0)
						light += weights[i];
				sum += light;
				squares += light * light;
			}
			double mean = sum / draws, error = Math.sqrt(Math.max(squares / draws - mean * mean, 0) / draws);
			assertEquals(arrives, mean, 5 * error + 1e-4 * arrives + 1e-6, "trial " + trial + ": " + Arrays.toString(weights));
		}
	}

	@Test
	void aPixelWithFewLampsAsksThemAllAsBefore() {
		float[] weights = {-1, 2.0f, -1, 0.5f, 0.1f};
		boolean[] reaches = {false, true, false, false, true};
		ResampledLamps.Choice choice = ResampledLamps.choose(weights, null, 2, 1, 3);
		// two strongest exact, the one left drawn by itself: every lamp's own ray, so its own answer
		assertEquals(0b11010L, choice.asked());
		assertEquals(0b10010L, ResampledLamps.answers(choice, reaches));
	}

	@Test
	void theHashIsPcgsOnUnsignedNumbers() {
		// PCG's hash, worked by hand on unsigned 32-bit numbers (as the shader's uint arithmetic): 0 to 129708002
		long state = (0L * 747796405L + 2891336453L) & 0xFFFFFFFFL;
		long word = (((state >>> ((state >>> 28) + 4)) ^ state) * 277803737L) & 0xFFFFFFFFL;
		assertEquals((int) ((word >>> 22) ^ word), ResampledLamps.step(0));
		assertEquals(0.0f, ResampledLamps.unit(0));
		assertTrue(ResampledLamps.unit(-1) < 1.0f);
		// draws of another place, or another frame, differ
		assertTrue(ResampledLamps.seed(1, 2, 3, 1) != ResampledLamps.seed(1, 2, 3, 2));
		assertTrue(ResampledLamps.seed(1, 2, 3, 1) != ResampledLamps.seed(1, 2.0001f, 3, 1));
	}

	/**
	 * A model of the street at night (lamps on posts and bollards down both sides, every four blocks, a reach of 15), seen
	 * on its floor in warps of 8 by 4 pixels a twentieth of a block apart: the lamps' loop takes as many steps a warp as
	 * lamps any of its pixels asks, where each pixel asks every lamp it is in reach of and faces; resampled, as many as the
	 * most any of its pixels chose. The figures are printed; what a step costs is the card's to say.
	 */
	@Test
	void inAModelStreetAWarpTakesAFewStepsWhereItTookADozen() {
		List<float[]> lamps = new ArrayList<>();
		for (int x = 0; x < 120 && lamps.size() < 63; x += 4)
			for (int side = 0; side < 2 && lamps.size() < 63; side++)
				lamps.add(new float[] {x + side * 2, (x / 4 + side) % 2 == 0 ? 3.5f : 0.75f, side == 0 ? 1 : 9, 15});
		Random random = new Random(3);
		long warps = 0, before = 0, after = 0, rays = 0, raysBefore = 0;
		int most = 0;
		for (int w = 0; w < 400; w++) {
			float cornerX = 20 + random.nextFloat() * 80, cornerZ = 1 + random.nextFloat() * 8;
			long anyAsked = 0;
			int warpSteps = 0;
			for (int lane = 0; lane < 32; lane++) {
				float x = cornerX + (lane % 8) * 0.05f, z = cornerZ + (lane / 8) * 0.05f;
				float[] weights = new float[lamps.size()];
				for (int i = 0; i < lamps.size(); i++) {
					float[] lamp = lamps.get(i);
					weights[i] = ResampledLamps.weight(lamp[0], lamp[1], lamp[2], lamp[3], x, 0, z, 0, 1, 0);
					if (weights[i] >= 0) {
						anyAsked |= 1L << i;
						raysBefore++;
					}
				}
				ResampledLamps.Choice choice = ResampledLamps.choose(weights, null, 2, 1, ResampledLamps.seed(x, 0, z, 1 + w % 256));
				warpSteps = Math.max(warpSteps, Long.bitCount(choice.asked()));
				rays += Long.bitCount(choice.asked());
			}
			warps++;
			before += Long.bitCount(anyAsked);
			after += warpSteps;
			most = Math.max(most, warpSteps);
		}
		System.out.printf(Locale.ROOT, "LMP8 model street: steps a warp %.1f -> %.1f; rays a pixel %.1f -> %.1f%n", before / (double) warps, after / (double) warps,
			raysBefore / (warps * 32.0), rays / (warps * 32.0));
		assertTrue(most <= 3, "two exact and one drawn");
		assertTrue(before > 3 * after, "the loop at least three times shorter");
	}
}
