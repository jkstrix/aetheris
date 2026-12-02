package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Half the lamps at each pixel, in turn (the setting tracedLampRays at 2; docs/phases/15-cost-of-the-frames-rays.md):
 * the tracer asks each pixel about half the lamps, by its column and the turn, and the passes that read the answers take
 * each lamp's answer from the pixels that asked about it. Here the three rules for which pixel asked about which lamp
 * are held to one another, and trace/lamps.comp's votes in bits' places, done in Java step for step, to the votes taken
 * lamp by lamp from the pixels that asked.
 */
class LampHalvesTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));
	private static final Path SHADERS = SOURCES.resolveSibling("resources").resolve("assets/aetheris/shaders");

	private static String spaced(String source) {
		return source.replaceAll("\\s+", " ");
	}

	private static String tracer() throws ReflectiveOperationException {
		Field field = com.comedymonkey.aetheris.gfx.vk.TracedSun.class.getDeclaredField("SHADER");
		field.setAccessible(true);
		return (String) field.get(null);
	}

	// The three rules, as written in the three places.

	/** The tracer: lamp i is skipped at column x where (x + i + lampTurn - 1) is odd; the renderer gives lampTurn = 1 + half. */
	private static boolean tracerAsks(int x, int lamp, int half) {
		int lampTurn = 1 + half;
		return ((x + lamp + lampTurn - 1) & 1) == 0;
	}

	/** trace/lamps.comp's askedIn: for each number of 21 lamps, the even bits or the odd, by (column + number + uArea.w - 1); uArea.w = 1 + half. */
	private static int[] askedIn(int column, int half) {
		int turn = 1 + half - 1;
		int[] asked = new int[3];
		for (int word = 0; word < 3; word++)
			asked[word] = ((column + word + turn) & 1) == 0 ? 0x155555 : 0x0AAAAA;
		return asked;
	}

	/** lib/lighting.glsl's tracedAskedHere, with resolve.frag's parity (pixel.x + uRayShares.y) & 1, uRayShares.y = half. */
	private static boolean lightingAsks(int x, int lamp, int half) {
		int parity = (x + half) & 1;
		return lamp >= 63 || ((lamp + parity) & 1) == 0;
	}

	@Test
	void theTracerTheSteadyingAndTheLightingPassAgreeWhichPixelAskedAboutWhichLamp() throws IOException, ReflectiveOperationException {
		// the rules' text, as the three have them
		String tracer = spaced(tracer()), lamps = spaced(Files.readString(SHADERS.resolve("trace/lamps.comp"))),
			lighting = spaced(Files.readString(SHADERS.resolve("lib/lighting.glsl"))), resolve = spaced(Files.readString(SHADERS.resolve("terrain/resolve.frag")));
		assertTrue(tracer.contains("int lampTurn = int(frame.overhead.w + 0.5); uvec2 left = groupList; while ((left.x | left.y) != 0u) { "
			+ "int i = left.x != 0u ? findLSB(left.x) : 32 + findLSB(left.y); if (i < 32) left.x &= left.x - 1u; else left.y &= left.y - 1u; "
			+ "if (lampTurn != 0 && ((pixel.x + i + lampTurn - 1) & 1) != 0) continue;"));
		assertTrue(lamps.contains("int turn = uArea.w - 1;") && lamps.contains("asked[word] = ((column + word + turn) & 1) == 0 ? 0x155555u : 0x0AAAAAu;"));
		assertTrue(lighting.contains("return i >= 63 || !tracedLampsHalved || ((i + tracedLampsParity) & 1) == 0;"));
		assertTrue(resolve.contains("tracedLampsParity = (pixel.x + int(uRayShares.y + 0.5)) & 1;"));
		// and what the renderer gives each: the tracer 1 + half, the steadying 1 + half, the lighting pass the half itself
		String renderer = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("sunTracer.setRayShares(half < 0 ? 0 : 1 + half, settings.tracedBounceRays());"));
		assertTrue(renderer.contains(".putInt(28, lampsHalf < 0 ? 0 : 1 + lampsHalf);"));
		assertTrue(renderer.contains("u.putFloat(FrameUniforms.RAY_SHARES, tracedLight != null && lampsHalf >= 0 ? 2 : 1).putFloat(FrameUniforms.RAY_SHARES + 4, Math.max(lampsHalf, 0))"));
		// (lamp i's bit is i % 21 of number i / 21: 0x155555 is the even bits of 21, 0x0AAAAA the odd)
		assertEquals((1 << 21) - 1, 0x155555 | 0x0AAAAA);
		assertEquals(0, 0x155555 & 0x0AAAAA);
		for (int half = 0; half < 2; half++)
			for (int x = 0; x < 9; x++)
				for (int lamp = 0; lamp < 63; lamp++) {
					boolean asked = tracerAsks(x, lamp, half);
					assertEquals(asked, (askedIn(x, half)[lamp / 21] >> lamp % 21 & 1) != 0, "the steadying, column " + x + " lamp " + lamp);
					assertEquals(asked, lightingAsks(x, lamp, half), "the lighting pass, column " + x + " lamp " + lamp);
					// each lamp is asked about in every other column, the other columns the next frame
					assertEquals(!asked, tracerAsks(x + 1, lamp, half), "the column beside");
					assertEquals(!asked, tracerAsks(x, lamp, 1 - half), "the next frame");
				}
	}

	private static int bit(int number, int bit) {
		return number >>> bit & 1;
	}

	/** trace/lamps.comp's countIn, line for line. */
	private static int[] countIn(int[] counts, int one) {
		int carry = counts[0] & one;
		int ones = counts[0] ^ one;
		int carryOn = counts[1] & carry;
		return new int[] {ones, counts[1] ^ carry, counts[2] | carryOn};
	}

	@Test
	void theVotesForHalfTheLampsAreTakenFromThePixelsThatAskedAboutThem() throws IOException {
		String pass = spaced(Files.readString(SHADERS.resolve("trace/lamps.comp")));
		assertTrue(pass.contains("bool sameHalf = ((clamp(pixel.x + dx, 0, lastColumn) - pixel.x) & 1) == 0;"));
		assertTrue(pass.contains("float sameCounted = 4.0, otherCounted = 0.0;"));
		assertTrue(pass.contains("now = float(sum) / sameCounted;") && pass.contains("now = float(sum) / otherCounted;"));
		// The 3 by 3 round a pixel in column x of a frame `width` wide: dx, dy, and the weights 4, 2, 1. Each pixel has a
		// true answer for each of 21 lamps; the tracer gives the answers for the lamps its column asked about, nothing for
		// the rest. The shader's counts in bits' places, step for step, against the vote over the pixels that asked.
		Random random = new Random(21);
		for (int trial = 0; trial < 20_000; trial++) {
			int width = 4 + random.nextInt(6), x = random.nextInt(width), half = random.nextInt(2), word = random.nextInt(3);
			int[] truth = new int[9], answers = new int[9], column = new int[9];
			boolean[] same = new boolean[9];
			for (int n = 0; n < 9; n++) {
				int dx = n % 3 - 1;
				// (the frame's edge stands in for what lies beyond it)
				column[n] = Math.max(0, Math.min(width - 1, x + dx));
				truth[n] = random.nextInt(1 << 21);
				answers[n] = truth[n] & askedIn(column[n], half)[word];
				same[n] = n == 4 || random.nextInt(4) > 0;
			}
			// the shader's way
			int own = answers[4], sameAll = own, sameSome = own, otherAll = -1, otherSome = 0;
			int[] sameBeside = {0, 0, 0}, sameCorner = {0, 0, 0}, otherBeside = {0, 0, 0}, otherCorner = {0, 0, 0};
			float sameCounted = 4, otherCounted = 0;
			for (int n = 0; n < 9; n++) {
				int dx = n % 3 - 1, dy = n / 3 - 1;
				if (n == 4 || !same[n])
					continue;
				boolean sameHalf = ((column[n] - x) & 1) == 0, beside = dx == 0 || dy == 0;
				if (sameHalf) {
					sameAll &= answers[n];
					sameSome |= answers[n];
					if (beside) {
						sameBeside = countIn(sameBeside, answers[n]);
						sameCounted += 2;
					} else {
						sameCorner = countIn(sameCorner, answers[n]);
						sameCounted += 1;
					}
				} else {
					otherAll &= answers[n];
					otherSome |= answers[n];
					if (beside) {
						otherBeside = countIn(otherBeside, answers[n]);
						otherCounted += 2;
					} else {
						otherCorner = countIn(otherCorner, answers[n]);
						otherCounted += 1;
					}
				}
			}
			int asked = askedIn(x, half)[word];
			for (int lamp = 0; lamp < 21; lamp++) {
				float now, least, most;
				if (bit(asked, lamp) != 0) {
					int sum = bit(own, lamp) * 4 + (bit(sameBeside[0], lamp) + bit(sameBeside[1], lamp) * 2 + bit(sameBeside[2], lamp) * 4) * 2
						+ bit(sameCorner[0], lamp) + bit(sameCorner[1], lamp) * 2 + bit(sameCorner[2], lamp) * 4;
					now = sum / sameCounted;
					least = bit(sameAll, lamp);
					most = bit(sameSome, lamp);
				} else if (otherCounted > 0) {
					int sum = (bit(otherBeside[0], lamp) + bit(otherBeside[1], lamp) * 2 + bit(otherBeside[2], lamp) * 4) * 2 + bit(otherCorner[0], lamp)
						+ bit(otherCorner[1], lamp) * 2 + bit(otherCorner[2], lamp) * 4;
					now = sum / otherCounted;
					least = bit(otherAll, lamp);
					most = bit(otherSome, lamp);
				} else {
					now = 1;
					least = 0;
					most = 1;
				}
				// the vote over the pixels on the same surface whose column asked about this lamp, by their true answers
				float sum = 0, weighed = 0, lowest = 1, highest = 0;
				for (int n = 0; n < 9; n++) {
					if (!same[n] || bit(askedIn(column[n], half)[word], lamp) == 0)
						continue;
					int dx = n % 3 - 1, dy = n / 3 - 1;
					float weight = n == 4 ? 4 : dx == 0 || dy == 0 ? 2 : 1;
					float one = bit(truth[n], lamp);
					sum += one * weight;
					weighed += weight;
					lowest = Math.min(lowest, one);
					highest = Math.max(highest, one);
				}
				if (weighed == 0) {
					assertEquals(1, now, "no pixel asked: taken as reaching");
					assertEquals(0, least);
					assertEquals(1, most);
					continue;
				}
				assertEquals(sum / weighed, now, 1e-6, "trial " + trial + ", lamp " + lamp);
				assertEquals(lowest, least, "least, trial " + trial);
				assertEquals(highest, most, "most, trial " + trial);
			}
		}
	}

	@Test
	void onASurfaceEveryLampLightsAlikeHalfTheLampsVoteAsAllOfThemDid() {
		// Where every pixel of the nine has the same answer for a lamp (the middle of a lit floor, the middle of a shadow),
		// the vote from those that asked is that answer, as the vote from all nine was: the picture is the same there, and
		// differs only along shadows' edges, where fewer answers are taken in this frame.
		Random random = new Random(22);
		for (int trial = 0; trial < 2000; trial++) {
			int x = 1 + random.nextInt(6), half = random.nextInt(2), word = random.nextInt(3), truth = random.nextInt(1 << 21);
			for (int lamp = 0; lamp < 21; lamp++) {
				float sum = 0, weighed = 0;
				for (int n = 0; n < 9; n++) {
					int dx = n % 3 - 1, dy = n / 3 - 1;
					if (bit(askedIn(x + dx, half)[word], lamp) == 0)
						continue;
					float weight = n == 4 ? 4 : dx == 0 || dy == 0 ? 2 : 1;
					sum += bit(truth, lamp) * weight;
					weighed += weight;
				}
				assertEquals(8, weighed, "either half is counted from eight of the sixteen");
				assertEquals(bit(truth, lamp), sum / weighed, 1e-6);
			}
		}
	}

	@Test
	void theAirTakesEachLampFromTheTwoOfTheFourPixelsThatAskedAboutIt() throws IOException {
		String pass = spaced(Files.readString(SHADERS.resolve("trace/lamps.comp")));
		assertTrue(pass.contains("uvec3 sameReach = sameAnswered == 0 ? uvec3(LAMP_BITS) : sameAnswered <= 2 ? sameOnes | sameTwos | sameFours : sameTwos | sameFours;"));
		assertTrue(pass.contains("uvec3 reach = (sameReach & asked) | (otherReach & ~asked & uvec3(LAMP_BITS));"));
		// The rule before, most of those that answered with a tie counting as reaching, taken over the pixels that asked
		// about the lamp, each on the surface or not, for every way the four can answer; with the frame's last column
		// standing in for the one beyond it.
		int lampBits = (1 << 21) - 1;
		Random random = new Random(23);
		for (int trial = 0; trial < 20_000; trial++) {
			int width = 2 + random.nextInt(5), x = 2 * random.nextInt((width + 1) / 2), half = random.nextInt(2), word = random.nextInt(3);
			int[] truth = new int[4], column = new int[4];
			boolean[] on = new boolean[4];
			int[] sameCounts = {0, 0, 0}, otherCounts = {0, 0, 0};
			int sameAnswered = 0, otherAnswered = 0;
			for (int k = 0; k < 4; k++) {
				column[k] = Math.min(x + (k & 1), width - 1);
				truth[k] = random.nextInt(1 << 21);
				on[k] = random.nextInt(4) > 0;
				int answers = truth[k] & askedIn(column[k], half)[word];
				if (!on[k])
					continue;
				if (column[k] == x) {
					sameCounts = countIn(sameCounts, answers);
					sameAnswered++;
				} else {
					otherCounts = countIn(otherCounts, answers);
					otherAnswered++;
				}
			}
			int sameReach = sameAnswered == 0 ? lampBits : sameAnswered <= 2 ? sameCounts[0] | sameCounts[1] | sameCounts[2] : sameCounts[1] | sameCounts[2];
			int otherReach = otherAnswered == 0 ? lampBits : otherAnswered <= 2 ? otherCounts[0] | otherCounts[1] | otherCounts[2] : otherCounts[1] | otherCounts[2];
			int asked = askedIn(x, half)[word];
			int reach = (sameReach & asked) | (otherReach & ~asked & lampBits);
			for (int lamp = 0; lamp < 21; lamp++) {
				int answered = 0, yes = 0;
				for (int k = 0; k < 4; k++)
					if (on[k] && bit(askedIn(column[k], half)[word], lamp) != 0) {
						answered++;
						yes += bit(truth[k], lamp);
					}
				int expected = answered == 0 || yes * 2 >= answered ? 1 : 0;
				assertEquals(expected, bit(reach, lamp), "trial " + trial + ", lamp " + lamp);
			}
		}
	}
}
