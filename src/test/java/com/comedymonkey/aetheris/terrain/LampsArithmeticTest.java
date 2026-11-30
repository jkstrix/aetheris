package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The lamps' arithmetic (docs/phases/14-lamp-haze-and-lamp-shadows.md), done here in Java step for step as the shaders
 * do it: shaders/sky/volumetric.frag's walk along a lamp's stretch of a line of sight, against the light a fine walk
 * finds; and shaders/trace/lamps.comp's share of the lamps' light that arrives and how it is kept from frame to frame,
 * against what steadying must do (smooth a grain, follow a change at once, take nothing from pixels no lamp lights). The
 * numbers the shaders are built on are read from the shaders themselves, so a change there is a change here.
 */
class LampsArithmeticTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	private static String shader(String path) throws IOException {
		return Files.readString(SHADERS.resolve(path));
	}

	private static float constant(String source, String regex) {
		Matcher matcher = Pattern.compile(regex).matcher(source);
		assertTrue(matcher.find(), "/" + regex + "/ was not found: the shader has changed and this test must learn the new form");
		return Float.parseFloat(matcher.group(1));
	}

	// ---- the light in the air

	/** lib/lamps.glsl's lampFalloff for a light-giving block. */
	private static double falloff(double away, double reach) {
		double left = Math.max(1 - away / reach, 0);
		return left * left * left / (1 + 0.08 * away * away) * (reach / 15);
	}

	/**
	 * volumetric.frag's walk, line for line, for a lamp a distance {@code aside} off the line and {@code along} down it,
	 * the line from {@code from} to {@code to}; residual is what each step weighs (the falloff over its 1 / (1 + 0.08 d²),
	 * and whatever else), given the distance from the lamp.
	 */
	private static double walk(double aside2, double along, double from, double to, double grain, int steps, double spread,
		java.util.function.DoubleUnaryOperator residual) {
		double wide = Math.sqrt(aside2 + spread);
		double angleFrom = Math.atan((from - along) / wide), angleTo = Math.atan((to - along) / wide);
		double sum = 0;
		for (int k = 0; k < steps; k++) {
			double t = along + wide * Math.tan(angleFrom + (angleTo - angleFrom) * (k + grain) / steps);
			double away = Math.sqrt(aside2 + (t - along) * (t - along));
			sum += residual.applyAsDouble(away);
		}
		return sum / steps * spread * (angleTo - angleFrom) / wide;
	}

	/** The same stretch walked finely, evenly: what the walk stands for. */
	private static double fine(double aside2, double along, double from, double to, java.util.function.DoubleUnaryOperator light) {
		int n = 200_000;
		double sum = 0, step = (to - from) / n;
		for (int i = 0; i < n; i++) {
			double t = from + (i + 0.5) * step;
			sum += light.applyAsDouble(Math.sqrt(aside2 + (t - along) * (t - along))) * step;
		}
		return sum;
	}

	@Test
	void theWalksStepsStandForTheWholeStretchOfALampsLight() throws IOException {
		String air = shader("sky/volumetric.frag");
		int steps = (int) constant(air, "const int LAMP_STEPS = (\\d+);");
		float spread = constant(air, "float wide = sqrt\\(aside \\+ ([0-9.]+)\\);");
		// the walk follows the falloff's own 1 / (1 + 0.08 d²): its spread is 1 / 0.08, and what is left of the falloff is
		// weighed at each step by taking that part back out
		assertEquals(1 / 0.08, spread, 1.0e-4);
		assertTrue(air.contains("lampFalloff(lamp, away) * (1.0 + 0.08 * away * away)"), "each step weighs the falloff less its 1 / (1 + 0.08 d²)");
		assertTrue(shader("lib/lamps.glsl").contains("/ (1.0 + 0.08 * away * away)"), "and that is lib/lamps.glsl's falloff");

		// With nothing else to weigh, the walk is exact: the steps stand for 1 / (1 + 0.08 d²) over the stretch, whatever
		// the grain, however near the line passes the lamp, however much of its reach the line holds.
		for (double[] stretch : new double[][] {{0, 5, 0, 30}, {4, 5, 0, 30}, {25, 20, 8, 22}, {0.01, -3, 0, 10}, {100, 40, 30, 41}})
			for (double grain : new double[] {0, 0.37, 0.99}) {
				double walked = walk(stretch[0], stretch[1], stretch[2], stretch[3], grain, steps, spread, away -> 1);
				double whole = fine(stretch[0], stretch[1], stretch[2], stretch[3], away -> 1 / (1 + 0.08 * away * away));
				assertEquals(whole, walked, whole * 1.0e-4, "stretch " + java.util.Arrays.toString(stretch) + ", grain " + grain);
			}

		// With a torch's whole falloff, the walk averaged over the grain (each pixel has its own, and the picture is
		// smoothed over them) is the light a fine walk finds, near the lamp and well off it; and one pixel's walk alone is
		// within a fifth of it.
		double reach = 14;
		for (double aside : new double[] {0, 1, 3, 6}) {
			double along = 10, from = Math.max(along - Math.sqrt(reach * reach - aside * aside), 0), to = along + Math.sqrt(reach * reach - aside * aside);
			double whole = fine(aside * aside, along, from, to, away -> falloff(away, reach));
			double mean = 0;
			int grains = 4000;
			for (int g = 0; g < grains; g++) {
				double one = walk(aside * aside, along, from, to, (g + 0.5) / grains, steps, spread, away -> falloff(away, reach) * (1 + 0.08 * away * away));
				assertEquals(whole, one, whole * 0.2, "one pixel's walk, " + aside + " blocks off");
				mean += one / grains;
			}
			assertEquals(whole, mean, whole * 0.01, "the walk on average, " + aside + " blocks off");
		}
	}

	// ---- the lamps' shadows, steadied

	/** trace/lamps.comp's lampShare, line for line, for one colour of three. */
	private static double[] share(double[] arriving, double[] all) {
		double strongest = Math.max(all[0], Math.max(all[1], all[2]));
		double whole = (arriving[0] + arriving[1] + arriving[2]) / (all[0] + all[1] + all[2]);
		double[] share = new double[3];
		for (int c = 0; c < 3; c++)
			share[c] = Math.max(0, Math.min(1, all[c] >= strongest * 1.0e-3 ? arriving[c] / Math.max(all[c], 1.0e-12) : whole));
		return share;
	}

	@Test
	void theShareIsEachLampsAnswerWeighedByItsLightColourByColour() {
		// one lamp: its share is its answer
		assertEquals(0.75, share(new double[] {0.75, 0.6, 0.45}, new double[] {1, 0.8, 0.6})[1], 1.0e-12);
		// a red lamp reaching and a blue one not: red arrives, blue does not, and neither is taken for the other
		double[] red = {1, 0, 0}, blue = {0, 0, 1};
		double[] both = share(red, new double[] {red[0] + blue[0], red[1] + blue[1], red[2] + blue[2]});
		assertEquals(1, both[0], 1.0e-12);
		assertEquals(0, both[2], 1.0e-12);
		// green, which neither has, takes the share of the light as a whole (half of it arrives)
		assertEquals(0.5, both[1], 1.0e-12);
	}

	/** trace/lamps.comp's keeping, line for line: what was kept, held to what this frame allows, and this frame's mixed in. */
	private static double keep(double kept, double now, double lowest, double highest, double take) {
		return Math.max(lowest, Math.min(highest, kept)) * (1 - take) + now * take;
	}

	@Test
	void keptSharesSmoothAShadowsGrainFollowAChangeAtOnceAndTakeNothingFromUnlitPixels() throws IOException {
		String steadying = shader("trace/lamps.comp");
		double take = constant(steadying, "const float TAKE = ([0-9.]+);");
		assertTrue(steadying.contains("clamp(kept.rgb / kept.a, lowest, highest)"), "kept is divided by its alpha and held to this frame's");
		assertTrue(steadying.contains("mix(steady, share, TAKE)"));

		// On a shadow's edge one ray a frame says yes or no at random, half and half: this frame's share among nine
		// neighbours wanders, the neighbours' answers allow anything from none to all. Kept, the share settles near a half
		// and changes little from frame to frame.
		Random random = new Random(7);
		double kept = 0.5, largestStep = 0, sum = 0;
		int frames = 2000;
		for (int frame = 0; frame < frames; frame++) {
			double yes = 0;
			for (int n = 0; n < 16; n++)
				yes += random.nextBoolean() ? 1 : 0;
			double now = yes / 16, next = keep(kept, now, 0, 1, take);
			largestStep = Math.max(largestStep, Math.abs(next - kept));
			kept = next;
			if (frame >= 100)
				sum += kept;
		}
		assertEquals(0.5, sum / (frames - 100), 0.03, "it settles on what the grain stands for");
		assertTrue(largestStep <= take, "and never moves more than this frame's share of the way in a frame: " + largestStep);

		// A lamp switched off, or one that has moved so that this place is now wholly in its shadow: every neighbour says
		// so, and what was kept follows at once, with no ghost of the light that was.
		assertEquals(0, keep(1, 0, 0, 0, take), 1.0e-12);
		assertEquals(1, keep(0, 1, 1, 1, take), 1.0e-12);

		// A place next to one no lamp lights: last frame's picture read between the two is a blend with "nothing", kept as
		// none (alpha 0, the share multiplied by it), and taken back out it is the lit place's own share, not raised
		// towards "all" nor lowered towards "none".
		double share = 0.3, lit = 0.25, sharedRed = share * 1 * (1 - lit) + 0 * 0 * lit, alpha = 1 * (1 - lit) + 0 * lit;
		assertEquals(share, sharedRed / alpha, 1.0e-12);
		String spaced = spaced(steadying);
		assertTrue(spaced.contains("if (tileDepth[centre] >= 1.0 || listedCount == 0) return vec4(0.0);"), "a pixel no lamp lights holds nothing");
		assertTrue(spaced.contains("if (strongest <= 1.0e-6) return vec4(0.0);"), "nor one they light with nothing");
		// and nor does a pixel of a group no lamp reaches, nor one outside where the lamps reach
		assertTrue(spaced.contains("if (tileWanted == 0u) { if (inside) imageStore(uSteady, pixel, vec4(0.0)); return; }"));
		assertTrue(spaced.contains("if (any(lessThan(corner, uRegion.xy)) || any(greaterThan(corner, uRegion.zw))) { if (inside) imageStore(uSteady, pixel, vec4(0.0)); return; }"));
	}

	/** A source with every run of spaces, tabs and line ends made one space, for finding lines in it however they are laid out. */
	private static String spaced(String source) {
		return source.replaceAll("\\s+", " ");
	}

	// ---- the votes counted in bits' places (docs/phases/15-cost-of-the-lamps-passes.md)

	/** trace/lamps.comp's countIn, line for line, for the bits of one number: ones, twos and fours, in and out. */
	private static int[] countIn(int[] counts, int one) {
		int ones = counts[0], twos = counts[1], fours = counts[2];
		int carry = ones & one;
		ones ^= one;
		int carryOn = twos & carry;
		twos ^= carry;
		fours |= carryOn;
		return new int[] {ones, twos, fours};
	}

	private static int bit(int number, int bit) {
		return number >>> bit & 1;
	}

	@Test
	void theVotesCountedForEveryLampAtOnceAreTheVotesTakenLampByLamp() throws IOException {
		String pass = spaced(shader("trace/lamps.comp"));
		// the counting as the shader has it, and the sum it is read back as
		assertTrue(pass.contains("uvec3 carry = ones & one; ones ^= one; uvec3 carryOn = twos & carry; twos ^= carry; fours |= carryOn;"));
		assertTrue(pass.contains("uint sum = (own[word] >> bit & 1u) * 4u "
			+ "+ ((besideOnes[word] >> bit & 1u) + (besideTwos[word] >> bit & 1u) * 2u + (besideFours[word] >> bit & 1u) * 4u) * 2u "
			+ "+ (cornerOnes[word] >> bit & 1u) + (cornerTwos[word] >> bit & 1u) * 2u + (cornerFours[word] >> bit & 1u) * 4u;"));
		assertTrue(pass.contains("float now = float(sum) / max(counted, 1.0e-3);"));
		assertTrue(pass.contains("float least = float(allReach[word] >> bit & 1u), most = float(someReach[word] >> bit & 1u);"));
		assertTrue(pass.contains("allReach &= answers; someReach |= answers;"));

		// The steadying's vote as trace/lamps.frag took it before: for each lamp, each of the nine pixels on the same surface
		// counted by its weight, and the least and most of their answers. Against the counts in bits' places, over random
		// answers and random neighbours on another surface, for all twenty-one lamps of a number.
		int[] weights = {1, 2, 1, 2, 4, 2, 1, 2, 1};
		Random random = new Random(11);
		for (int trial = 0; trial < 20_000; trial++) {
			int[] answers = new int[9];
			boolean[] same = new boolean[9];
			for (int n = 0; n < 9; n++) {
				// (and above the lamps' bits, what the tracer's red carries there, which no lamp's count may take in)
				answers[n] = random.nextInt(1 << 21) | random.nextInt(1 << 11) << 21;
				same[n] = n == 4 || random.nextInt(3) > 0;
			}
			int[] beside = {0, 0, 0}, corner = {0, 0, 0};
			int all = answers[4], some = answers[4];
			float counted = 4;
			for (int n = 0; n < 9; n++) {
				if (n == 4 || !same[n])
					continue;
				all &= answers[n];
				some |= answers[n];
				if (weights[n] == 2) {
					beside = countIn(beside, answers[n]);
					counted += 2;
				} else {
					corner = countIn(corner, answers[n]);
					counted += 1;
				}
			}
			for (int lamp = 0; lamp < 21; lamp++) {
				float sum = 0, weighed = 0, least = 1, most = 0;
				for (int n = 0; n < 9; n++) {
					if (!same[n])
						continue;
					float one = bit(answers[n], lamp);
					sum += one * weights[n];
					weighed += weights[n];
					least = Math.min(least, one);
					most = Math.max(most, one);
				}
				int counts = bit(answers[4], lamp) * 4 + (bit(beside[0], lamp) + bit(beside[1], lamp) * 2 + bit(beside[2], lamp) * 4) * 2
					+ bit(corner[0], lamp) + bit(corner[1], lamp) * 2 + bit(corner[2], lamp) * 4;
				assertEquals(weighed, counted, "the weights of those on the same surface");
				assertEquals(sum / Math.max(weighed, 1.0e-3f), (float) counts / Math.max(counted, 1.0e-3f), "trial " + trial + ", lamp " + lamp);
				assertEquals(least, bit(all, lamp), "least, trial " + trial);
				assertEquals(most, bit(some, lamp), "most, trial " + trial);
			}
		}
	}

	@Test
	void theAirsAnswerCountedForEveryLampAtOnceIsMostOfTheFourPixelsAsBefore() throws IOException {
		String pass = spaced(shader("trace/lamps.comp"));
		assertTrue(pass.contains("uvec3 reach = answered == 0 ? uvec3(LAMP_BITS) : answered <= 2 ? ones | twos | fours : twos | fours;"));
		// trace/airlamps.frag's rule before: a lamp reaches where twice the pixels saying so are at least as many as answered.
		// Every way four pixels can answer for a lamp, each on the surface or not, yes or no; and random numbers for all
		// twenty-one lamps at once.
		for (int ways = 0; ways < 1 << 8; ways++) {
			int answered = 0, yes = 0;
			int[] counts = {0, 0, 0};
			for (int k = 0; k < 4; k++) {
				if ((ways >> k & 1) == 0)
					continue;
				int says = ways >> 4 + k & 1;
				counts = countIn(counts, says);
				answered++;
				yes += says;
			}
			int reach = answered == 0 ? 1 : answered <= 2 ? counts[0] | counts[1] | counts[2] : counts[1] | counts[2];
			assertEquals(yes * 2 >= answered ? 1 : 0, reach & 1, "answered " + answered + ", yes " + yes);
		}
		Random random = new Random(5);
		int lampBits = (1 << 21) - 1;
		for (int trial = 0; trial < 20_000; trial++) {
			int answered = 1 + random.nextInt(4);
			int[] counts = {0, 0, 0};
			int[] answers = new int[answered];
			for (int k = 0; k < answered; k++) {
				answers[k] = random.nextInt() & lampBits;
				counts = countIn(counts, answers[k]);
			}
			int reach = answered <= 2 ? counts[0] | counts[1] | counts[2] : counts[1] | counts[2];
			for (int lamp = 0; lamp < 21; lamp++) {
				int yes = 0;
				for (int k = 0; k < answered; k++)
					yes += bit(answers[k], lamp);
				assertEquals(yes * 2 >= answered ? 1 : 0, bit(reach, lamp), "trial " + trial + ", lamp " + lamp);
			}
			assertEquals(0, reach & ~lampBits, "nothing above the lamps' bits");
		}
	}
}
