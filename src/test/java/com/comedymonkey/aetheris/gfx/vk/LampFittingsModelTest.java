package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * A lamp's picture of its own fitting (gfx.vk.LampKeeping; docs/phases/15-the-lamps-rays.md) against the rays it stands
 * for. A lamp's ray today: from a place on the lamp's little ball chosen afresh each frame, by one of two rules chosen with
 * a grain each frame (thrown down, or not), the lamps' fittings rule within the lamp's own block and everything beyond it.
 * With the lamp kept: the part within the lamp's sphere drawn from the picture's share, made by the same rules from places
 * spread over the ball, and the rest of the ray asked from the sphere on. Over model fittings (a pendant lamp whose shade
 * a block entity draws, a bollard's louvres and cap, a lantern's model with holes in it, with posts and a bench), each
 * floor place's share of frames lit is the same either way, to within what so many frames can tell and the picture's
 * texels: the soft edges of the fittings' light, the disc under a pendant lamp, the louvres' stripes, as before.
 * <p>
 * Things are boxes. A box stops a ray where the ray goes into it by a face (the backs of faces are passed, as the lamps'
 * rays pass them: a ray from within a lamp's fitting leaves by them). Its kind says what counts where, as the shader's
 * rules have it: the terrain's solid quads everywhere; a block entity's (a shade) everywhere but within the lamp's own block
 * for a ray thrown down; the terrain's quads with holes nowhere within the lamp's own block, and beyond it where their
 * texture is solid (here a chequer of sixteenths).
 */
class LampFittingsModelTest {
	enum Kind {
		SOLID, SHAPE, HOLED
	}

	record Box(double[] low, double[] high, Kind kind) {}

	/**
	 * Where a ray from {@code from} along {@code way} first goes into a box that counts for it, between {@code tFrom} and
	 * {@code tTo}: by the rules within the lamp's own block (nearer than {@code clear}) for a ray thrown down or not, and
	 * everything beyond. Whether it is stopped.
	 */
	static boolean stopped(List<Box> boxes, double[] from, double[] way, double tFrom, double tTo, double clear, boolean down) {
		for (Box box : boxes) {
			double enter = Double.NEGATIVE_INFINITY, leave = Double.POSITIVE_INFINITY;
			int face = -1;
			boolean misses = false;
			for (int a = 0; a < 3 && !misses; a++) {
				if (Math.abs(way[a]) < 1.0e-12) {
					if (from[a] < box.low[a] || from[a] > box.high[a])
						misses = true;
					continue;
				}
				double t0 = (box.low[a] - from[a]) / way[a], t1 = (box.high[a] - from[a]) / way[a];
				if (t0 > t1) {
					double swap = t0;
					t0 = t1;
					t1 = swap;
				}
				if (t0 > enter) {
					enter = t0;
					face = a;
				}
				leave = Math.min(leave, t1);
			}
			// (no way in by a face: a miss, or the ray begins within the box and leaves by a face's back)
			if (misses || enter > leave || enter < 0 || face < 0)
				continue;
			if (enter < tFrom || enter >= tTo)
				continue;
			boolean within = enter < clear;
			boolean counts = switch (box.kind) {
				case SOLID -> true;
				case SHAPE -> !(within && down);
				case HOLED -> !within && solidAt(from, way, enter, face);
			};
			if (counts)
				return true;
		}
		return false;
	}

	/** A face with holes, a chequer of sixteenths of a block: solid where the two other axes' sixteenths add to an even number. */
	static boolean solidAt(double[] from, double[] way, double t, int face) {
		int b = (face + 1) % 3, c = (face + 2) % 3;
		long u = (long) Math.floor((from[b] + way[b] * t) * 16), v = (long) Math.floor((from[c] + way[c] * t) * 16);
		return ((u + v) & 1) == 0;
	}

	/** A lamp and what stands about it. */
	record Fitting(String name, double[] centre, List<Box> boxes) {}

	static Box box(double x0, double y0, double z0, double x1, double y1, double z1, Kind kind) {
		return new Box(new double[] {x0, y0, z0}, new double[] {x1, y1, z1}, kind);
	}

	/** A lamp on a post, its head (a block entity's shade, open below) about the light; a bench on the floor. */
	static Fitting pendant() {
		List<Box> boxes = new ArrayList<>();
		double y = 3.5;
		boxes.add(box(-0.3, y + 0.25, -0.3, 0.3, y + 0.3, 0.3, Kind.SHAPE));
		boxes.add(box(0.27, y - 0.12, -0.3, 0.3, y + 0.3, 0.3, Kind.SHAPE));
		boxes.add(box(-0.3, y - 0.12, -0.3, -0.27, y + 0.3, 0.3, Kind.SHAPE));
		boxes.add(box(-0.3, y - 0.12, 0.27, 0.3, y + 0.3, 0.3, Kind.SHAPE));
		boxes.add(box(-0.3, y - 0.12, -0.3, 0.3, y + 0.3, -0.27, Kind.SHAPE));
		// the arm it hangs from, the terrain's, and the post
		boxes.add(box(-0.06, y + 0.3, -0.06, 0.06, y + 1.0, 0.06, Kind.SOLID));
		boxes.add(box(-0.06, y + 0.9, -0.06, 1.06, y + 1.0, 0.06, Kind.SOLID));
		boxes.add(box(0.94, 0, -0.06, 1.06, y + 1.0, 0.06, Kind.SOLID));
		boxes.add(box(2.0, 0, -1.0, 2.6, 0.5, 1.0, Kind.SOLID));
		return new Fitting("pendant lamp", new double[] {0, y, 0}, boxes);
	}

	/** A bollard: a light in a head of louvres (slats a block entity draws) under a cap, on a body of the terrain's. */
	static Fitting bollard() {
		List<Box> boxes = new ArrayList<>();
		double y = 0.75;
		boxes.add(box(-0.25, 0, -0.25, 0.25, 0.5, 0.25, Kind.SOLID));
		boxes.add(box(-0.28, 1.0, -0.28, 0.28, 1.06, 0.28, Kind.SHAPE));
		for (double slat = 0.55; slat < 1.0; slat += 0.1) {
			boxes.add(box(0.22, slat, -0.25, 0.25, slat + 0.04, 0.25, Kind.SHAPE));
			boxes.add(box(-0.25, slat, -0.25, -0.22, slat + 0.04, 0.25, Kind.SHAPE));
			boxes.add(box(-0.25, slat, 0.22, 0.25, slat + 0.04, 0.25, Kind.SHAPE));
			boxes.add(box(-0.25, slat, -0.25, 0.25, slat + 0.04, -0.22, Kind.SHAPE));
		}
		return new Fitting("bollard", new double[] {0, y, 0}, boxes);
	}

	/** A lantern on the floor: its model, with holes, about the light; a post of the terrain's beside it. */
	static Fitting lantern() {
		List<Box> boxes = new ArrayList<>();
		boxes.add(box(-0.19, 0, -0.19, 0.19, 0.44, 0.19, Kind.HOLED));
		boxes.add(box(-0.13, 0.44, -0.13, 0.13, 0.56, 0.13, Kind.HOLED));
		boxes.add(box(1.4, 0, -0.1, 1.6, 1.5, 0.1, Kind.SOLID));
		return new Fitting("lantern", new double[] {0, 0.5, 0}, boxes);
	}

	/** Hammersley's points in three dimensions, as makeNear spreads them: (k + 1/2) / n, and the radical inverses in 2 and 3. */
	static double[] spread(int k, int n) {
		return new double[] {(k + 0.5) / n, radicalInverse(k, 2), radicalInverse(k, 3)};
	}

	static double radicalInverse(int k, int base) {
		double inverse = 1.0 / base, result = 0, scale = inverse;
		while (k > 0) {
			result += (k % base) * scale;
			k /= base;
			scale *= inverse;
		}
		return result;
	}

	/** A share as the picture keeps it: eight bits, of NEAR_WHOLE_NARROW (review LMP9), or sixteen, of NEAR_WHOLE, by the switch. */
	static final double WHOLE = LampKeeping.WIDE_PICTURES ? 65534 : 254;

	/**
	 * The picture as makeNear makes it: for each texel, of WHOLE, the share of its rays stopped within the sphere, each
	 * counted by the rule for a ray thrown down and by the one for a ray not as the chance of its counting as thrown down
	 * goes, from rays side by side (0) and from rays meeting NEAR_MEET out (1).
	 */
	static int[][] picture(Fitting fitting) {
		int size = LampKeeping.NEAR_SIZE, samples = LampKeeping.NEAR_SAMPLES;
		int[][] texels = new int[2][6 * size * size];
		Random shifts = new Random(5);
		for (int face = 0; face < 6; face++)
			for (int j = 0; j < size; j++)
				for (int i = 0; i < size; i++) {
					float[] w = LampArithmetic.wayOf(face, i, j);
					double[] way = {w[0], w[1], w[2]};
					double[] shift = {shifts.nextDouble(), shifts.nextDouble(), shifts.nextDouble()};
					double[] counted = new double[2];
					for (int k = 0; k < samples; k++) {
						double[] s = spread(k, samples), from = new double[3];
						for (int a = 0; a < 3; a++)
							from[a] = fitting.centre[a] + ((s[a] + shift[a]) % 1.0 - 0.5) * 0.07;
						for (int meeting = 0; meeting < 2; meeting++) {
							double[] going = way;
							if (meeting == 1) {
								going = new double[3];
								double l = 0;
								for (int a = 0; a < 3; a++) {
									going[a] = fitting.centre[a] + way[a] * LampKeeping.NEAR_MEET - from[a];
									l += going[a] * going[a];
								}
								for (int a = 0; a < 3; a++)
									going[a] /= Math.sqrt(l);
							}
							double clear = 0.49 / Math.max(Math.abs(going[0]), Math.max(Math.abs(going[1]), Math.abs(going[2])));
							double reach = nearEnd(from, going, fitting.centre);
							double downChance = Math.max(0, Math.min(1, (-going[1] - 0.15) / 0.35));
							if (downChance < 1 && stopped(fitting.boxes, from, going, 0, reach, clear, false))
								counted[meeting] += 1 - downChance;
							if (downChance > 0 && stopped(fitting.boxes, from, going, 0, reach, clear, true))
								counted[meeting] += downChance;
						}
					}
					int at = face * size * size + j * size + i;
					for (int n = 0; n < 2; n++)
						texels[n][at] = (int) ((float) counted[n] * (float) WHOLE / samples + 0.5f);
				}
		return texels;
	}

	static double nearEnd(double[] from, double[] way, double[] centre) {
		float[] f = {(float) from[0], (float) from[1], (float) from[2]}, w = {(float) way[0], (float) way[1], (float) way[2]},
			c = {(float) centre[0], (float) centre[1], (float) centre[2]};
		return LampArithmetic.nearEnd(f, w, c);
	}

	/**
	 * nearStops: the share stopped to a pixel {@code away} from the lamp's middle the way {@code way} goes, read
	 * {@code jitter} texels off, blended between the four texels round it within its face and between the side-by-side
	 * share and the meeting one by NEAR_MEET / away.
	 */
	static double share(int[][] picture, double[] way, double away, double jitterX, double jitterY) {
		double meet = Math.max(0, Math.min(1, LampKeeping.NEAR_MEET / away));
		return share(picture[0], way, jitterX, jitterY) * (1 - meet) + share(picture[1], way, jitterX, jitterY) * meet;
	}

	static double share(int[] texels, double[] way, double jitterX, double jitterY) {
		int size = LampKeeping.NEAR_SIZE;
		int face = LampArithmetic.faceOf((float) way[0], (float) way[1], (float) way[2]);
		float[] across = LampArithmetic.acrossOf((float) way[0], (float) way[1], (float) way[2]);
		double atX = (across[0] * 0.5 + 0.5) * size - 0.5 + jitterX, atY = (across[1] * 0.5 + 0.5) * size - 0.5 + jitterY;
		int lowX = (int) Math.floor(atX), lowY = (int) Math.floor(atY);
		double partX = Math.max(0, Math.min(1, atX - lowX)), partY = Math.max(0, Math.min(1, atY - lowY));
		int highX = Math.max(0, Math.min(size - 1, lowX + 1)), highY = Math.max(0, Math.min(size - 1, lowY + 1));
		lowX = Math.max(0, Math.min(size - 1, lowX));
		lowY = Math.max(0, Math.min(size - 1, lowY));
		int base = face * size * size;
		double a = texels[base + lowY * size + lowX], b = texels[base + lowY * size + highX], c = texels[base + highY * size + lowX],
			d = texels[base + highY * size + highX];
		double top = a + (b - a) * partX, bottom = c + (d - c) * partX;
		return (top + (bottom - top) * partY) / WHOLE;
	}

	/** One place's share of frames lit, today's way and the kept way, over {@code frames} frames. */
	static double[] lit(Fitting fitting, int[][] picture, double[] place, int frames, Random random) {
		int old = 0, kept = 0;
		for (int f = 0; f < frames; f++) {
			double[] from = new double[3];
			for (int a = 0; a < 3; a++)
				from[a] = fitting.centre[a] + (random.nextDouble() - 0.5) * 0.07;
			double[] way = new double[3];
			double far = 0;
			for (int a = 0; a < 3; a++) {
				way[a] = place[a] - from[a];
				far += way[a] * way[a];
			}
			far = Math.sqrt(far);
			for (int a = 0; a < 3; a++)
				way[a] /= far;
			double reach = far - 0.05, clear = Math.min(reach, 0.49 / Math.max(Math.abs(way[0]), Math.max(Math.abs(way[1]), Math.abs(way[2]))));
			boolean down = -way[1] >= 0.15 + 0.35 * random.nextDouble();
			if (!stopped(fitting.boxes, from, way, 0, reach, clear, down))
				old++;
			double near = nearEnd(from, way, fitting.centre);
			if (reach <= near + 0.05) {
				// (within the sphere: sent whole)
				if (!stopped(fitting.boxes, from, way, 0, reach, clear, down))
					kept++;
				continue;
			}
			double[] toPlace = new double[3];
			double away = 0;
			for (int a = 0; a < 3; a++) {
				toPlace[a] = place[a] - fitting.centre[a];
				away += toPlace[a] * toPlace[a];
			}
			away = Math.sqrt(away);
			for (int a = 0; a < 3; a++)
				toPlace[a] /= away;
			// (the rule is in the share: the kept way does not draw its own)
			double stops = share(picture, toPlace, away, random.nextDouble() * 2 - 1, random.nextDouble() * 2 - 1);
			if (random.nextDouble() < stops)
				continue;
			// beyond the sphere every face counts (clear is behind)
			if (!stopped(fitting.boxes, from, way, near, reach, 0, down))
				kept++;
		}
		return new double[] {old / (double) frames, kept / (double) frames};
	}

	/**
	 * Whether the picture's share changes within three texels of the way from the lamp to a place (either share, over the
	 * ball's spread; it is read up to a texel off, and blended between texels): the texels round it, on its face, not all
	 * the same.
	 */
	static boolean nearAnEdge(int[][] picture, double[] centre, double[] place) {
		int size = LampKeeping.NEAR_SIZE;
		for (int corner = 0; corner < 8; corner++) {
			double[] way = new double[3];
			double l = 0;
			for (int a = 0; a < 3; a++) {
				way[a] = place[a] - (centre[a] + (((corner >> a) & 1) - 0.5) * 0.07);
				l += way[a] * way[a];
			}
			for (int a = 0; a < 3; a++)
				way[a] /= Math.sqrt(l);
			int face = LampArithmetic.faceOf((float) way[0], (float) way[1], (float) way[2]);
			float[] across = LampArithmetic.acrossOf((float) way[0], (float) way[1], (float) way[2]);
			int x = (int) Math.floor((across[0] * 0.5 + 0.5) * size - 0.5), y = (int) Math.floor((across[1] * 0.5 + 0.5) * size - 0.5);
			for (int[] texels : picture) {
				int first = -1;
				for (int dy = -3; dy <= 4; dy++)
					for (int dx = -3; dx <= 4; dx++) {
						int value = texels[face * size * size + Math.max(0, Math.min(size - 1, y + dy)) * size + Math.max(0, Math.min(size - 1, x + dx))];
						if (first < 0)
							first = value;
						else if (value != first)
							return true;
					}
			}
		}
		return false;
	}

	@Test
	void eachFloorPlacesShareOfFramesLitIsTheSameWithTheLampsPictureAsWithItsWholeRays() {
		Random random = new Random(1130);
		StringBuilder said = new StringBuilder();
		for (Fitting fitting : List.of(pendant(), bollard(), lantern())) {
			int[][] picture = picture(fitting);
			int frames = 4000, places = 0, deterministic = 0;
			double sumDifference = 0, most = 0, sumLit = 0;
			for (double r = 0.3; r < 12; r += 0.37)
				for (double turn = 0.1; turn < Math.PI * 2; turn += 0.53) {
					double[] place = {fitting.centre[0] + r * Math.cos(turn), 0.01, fitting.centre[2] + r * Math.sin(turn)};
					// (not inside the things on the floor)
					boolean inside = false;
					for (Box box : fitting.boxes)
						inside |= place[0] > box.low[0] - 0.05 && place[0] < box.high[0] + 0.05 && place[2] > box.low[2] - 0.05 && place[2] < box.high[2] + 0.05
							&& box.low[1] < 0.1;
					if (inside)
						continue;
					double[] lit = lit(fitting, picture, place, frames, random);
					double difference = Math.abs(lit[0] - lit[1]);
					double noise = Math.sqrt(Math.max(lit[0] * (1 - lit[0]), 1.0e-4) / frames) * Math.sqrt(2);
					assertTrue(difference <= 5 * noise + 0.04, String.format(Locale.ROOT, "%s at %.2f, %.2f: lit %.3f a frame with whole rays, %.3f with the picture",
						fitting.name(), place[0], place[2], lit[0], lit[1]));
					if (lit[0] == 1.0 || lit[0] == 0.0) {
						// A place always lit by whole rays, or never: so with the picture, but within three texels of where the
						// picture's share changes (its texels, their blending and its reading a texel off soften a fitting's edge
						// by a texel or so), where it may differ by up to one place on the ball's share.
						deterministic++;
						boolean nearAnEdge = nearAnEdge(picture, fitting.centre, place);
						assertEquals(lit[0], lit[1], nearAnEdge ? 1.0 / LampKeeping.NEAR_SAMPLES + 3 * noise + 0.005 : 0.005,
							String.format(Locale.ROOT, "%s at %.2f, %.2f: a place always lit, or never, stays so%s", fitting.name(), place[0], place[2],
								nearAnEdge ? " but by a sample near the picture's edge" : ""));
					}
					places++;
					sumDifference += difference;
					sumLit += lit[0];
					most = Math.max(most, difference);
				}
			double mean = sumDifference / places;
			said.append(String.format(Locale.ROOT, "%-13s %d floor places (%d always lit or never), mean share lit %.3f; difference mean %.4f, most %.3f%n", fitting.name(),
				places, deterministic, sumLit / places, mean, most));
			assertTrue(mean < 0.012, fitting.name() + ": the mean difference is no more than so many frames can tell: " + mean);
		}
		System.out.print(said);
	}
}
