package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * The lamps' rays counted in a model of the owner's street of lights (docs/phases/15-the-lamps-rays.md): how many ray
 * queries the lamps' part of a pixel's work asks, as it was (one for each lamp in reach that the surface faces:
 * docs/phases/15-cost-of-the-frames-rays.md) and with the lamps kept (gfx.vk.LampKeeping): none where the lamp's picture
 * says its fitting stops the ray, none where the grid proves the rest of the way clear, one from the lamp's sphere on
 * otherwise, and one whole where the surface is within the lamp's sphere. What a query costs is the card's to say.
 * <p>
 * The street, as the owner's was described (63 lamps, a gold floor, water channels, a stained glass roof; lamps on posts
 * some 3.5 blocks up and bollards about one, half and half): a floor of full blocks ten wide and 120 long between the
 * walls of houses six high, windows of stained glass in them every six blocks; lamps on posts every eight blocks down each
 * side, each under a shade a block entity draws (open below, as a pendant lamp's), and bollards between, a light in a head
 * of louvres under a cap; a bench every sixteen blocks, a sign on the walls every four, a player standing in the street, a
 * stained glass roof over twenty blocks of it. Every light reaches fifteen blocks.
 */
class LampRaysCountTest {
	/** Places from the window's first block: the floor's top at 33, the street from x 24 to 144, z 40 to 50. */
	static final double FLOOR = 33, POST = FLOOR + 3.5, BOLLARD = FLOOR + 0.75;

	record Lamp(double[] centre, List<LampFittingsModelTest.Box> near) {}

	static final class Street {
		final List<LampFittingsModelTest.Box> boxes = new ArrayList<>();
		final List<Lamp> lamps = new ArrayList<>();
		final Set<Long> marked = new HashSet<>();

		void box(double x0, double y0, double z0, double x1, double y1, double z1, LampFittingsModelTest.Kind kind) {
			LampFittingsModelTest.Box box = LampFittingsModelTest.box(x0, y0, z0, x1, y1, z1, kind);
			boxes.add(box);
			int most = LampKeeping.WINDOW * 16 - 1;
			for (double[][] face : LampKeepingModelTest.boxFaces(x0, y0, z0, x1, y1, z1, null)) {
				float[][] corners = new float[4][3];
				for (int k = 0; k < 4; k++)
					for (int a = 0; a < 3; a++)
						corners[k][a] = (float) face[k][a];
				LampArithmetic.markQuad(corners, new int[] {0, 0, 0}, new int[] {most, most, most}, (x, y, z) -> marked.add(SectionKey.pack(x, y, z)));
			}
		}

		boolean empty(int x, int y, int z) {
			return x >= 16 && y >= 16 && z >= 16 && x < 192 && y < 192 && z < 192 && !marked.contains(SectionKey.pack(x, y, z));
		}
	}

	static Street street() {
		Street street = new Street();
		LampFittingsModelTest.Kind solid = LampFittingsModelTest.Kind.SOLID, shape = LampFittingsModelTest.Kind.SHAPE;
		// the floor (full blocks: their tops alone are drawn, as one box's top here), the walls, the windows, the roof
		street.box(16, FLOOR - 1, 30, 152, FLOOR, 60, solid);
		for (double x = 16; x < 152; x += 6) {
			street.box(x, FLOOR, 38, x + 4, FLOOR + 6, 39, solid);
			street.box(x, FLOOR, 51, x + 4, FLOOR + 6, 52, solid);
			// (stained glass between: the tracer's blended blocks, in its grid as any quad)
			street.box(x + 4, FLOOR + 1, 38, x + 6, FLOOR + 4, 39, LampFittingsModelTest.Kind.SOLID);
			street.box(x + 4, FLOOR + 1, 51, x + 6, FLOOR + 4, 52, LampFittingsModelTest.Kind.SOLID);
			street.box(x + 4, FLOOR, 38, x + 6, FLOOR + 1, 39, solid);
			street.box(x + 4, FLOOR + 4, 38, x + 6, FLOOR + 6, 39, solid);
			street.box(x + 4, FLOOR, 51, x + 6, FLOOR + 1, 52, solid);
			street.box(x + 4, FLOOR + 4, 51, x + 6, FLOOR + 6, 52, solid);
		}
		street.box(70, FLOOR + 7, 39, 90, FLOOR + 7.0625, 51, LampFittingsModelTest.Kind.SOLID);
		// signs on the walls (block entities), a bench every sixteen blocks, a player
		for (double x = 18; x < 150; x += 4) {
			street.box(x, FLOOR + 1.5, 39, x + 1, FLOOR + 2, 39.1, shape);
			street.box(x + 2, FLOOR + 1.5, 50.9, x + 3, FLOOR + 2, 51, shape);
		}
		for (double x = 28; x < 144; x += 16) {
			street.box(x, FLOOR, 40.2, x + 2, FLOOR + 0.5, 40.8, solid);
			street.box(x + 8, FLOOR, 49.2, x + 10, FLOOR + 0.5, 49.8, solid);
		}
		street.box(84.7, FLOOR, 44.7, 85.3, FLOOR + 1.8, 45.3, LampFittingsModelTest.Kind.SHAPE);
		// lamps on posts, every eight blocks each side, and bollards between
		for (double x = 25.5; x < 144; x += 8) {
			for (double z : new double[] {41.5, 48.5}) {
				lamp(street, x, POST, z, true);
				lamp(street, x + 4, BOLLARD, z, false);
			}
		}
		return street;
	}

	/** A lamp on a post (a pendant shade a block entity draws, an arm and a post of the terrain's), or a bollard. */
	static void lamp(Street street, double x, double y, double z, boolean post) {
		LampFittingsModelTest.Kind solid = LampFittingsModelTest.Kind.SOLID, shape = LampFittingsModelTest.Kind.SHAPE;
		int before = street.boxes.size();
		if (post) {
			street.box(x - 0.3, y + 0.25, z - 0.3, x + 0.3, y + 0.3, z + 0.3, shape);
			street.box(x + 0.27, y - 0.12, z - 0.3, x + 0.3, y + 0.3, z + 0.3, shape);
			street.box(x - 0.3, y - 0.12, z - 0.3, x - 0.27, y + 0.3, z + 0.3, shape);
			street.box(x - 0.3, y - 0.12, z + 0.27, x + 0.3, y + 0.3, z + 0.3, shape);
			street.box(x - 0.3, y - 0.12, z - 0.3, x + 0.3, y + 0.3, z - 0.27, shape);
			street.box(x - 0.06, y + 0.3, z - 0.06, x + 0.06, y + 1.0, z + 0.06, solid);
			double side = z < 45 ? -1 : 1;
			street.box(x - 0.06, y + 0.9, z - 0.06, x + 0.06, y + 1.0, z + side * 1.06, solid);
			street.box(x - 0.06, FLOOR, z + side * 0.94, x + 0.06, y + 1.0, z + side * 1.06, solid);
		} else {
			street.box(x - 0.25, FLOOR, z - 0.25, x + 0.25, FLOOR + 0.5, z + 0.25, solid);
			street.box(x - 0.28, FLOOR + 1.0, z - 0.28, x + 0.28, FLOOR + 1.06, z + 0.28, shape);
			for (double slat = FLOOR + 0.55; slat < FLOOR + 1.0; slat += 0.1) {
				street.box(x + 0.22, slat, z - 0.25, x + 0.25, slat + 0.04, z + 0.25, shape);
				street.box(x - 0.25, slat, z - 0.25, x - 0.22, slat + 0.04, z + 0.25, shape);
				street.box(x - 0.25, slat, z + 0.22, x + 0.25, slat + 0.04, z + 0.25, shape);
				street.box(x - 0.25, slat, z - 0.25, x + 0.25, slat + 0.04, z - 0.22, shape);
			}
		}
		street.lamps.add(new Lamp(new double[] {x, y, z}, new ArrayList<>(street.boxes.subList(before, street.boxes.size()))));
	}

	/**
	 * What one pixel's lamps cost: lamps in reach that it faces, queries as it was, and kept (expected over frames); and,
	 * for the approach weighed and not built (docs/phases/15-the-lamps-rays.md, "a lamp too faint to matter"), how many of
	 * its lamps give it less than WEAK of the lamps' light it would have if nothing stood in the way, and how many of the
	 * queries kept are those faint lamps'.
	 */
	record Pixel(int lamps, double before, double kept, double nearStopped, double proven, double whole, double blocks, int weak, double keptWeak) {}

	/** A lamp's share of a pixel's unshadowed lamp light below which it is counted as faint. */
	static final double WEAK = 0.02;

	/**
	 * A pixel's lamps, by the tracer's rules: each in reach (15) whose light the surface faces (the lamps' loop's test); for
	 * each, over {@code frames} draws of the ray's place on the ball and its rule: whether the fitting stops it within the
	 * sphere (the picture's share is the chance of that), else whether the grid proves the rest clear.
	 */
	static Pixel pixel(Street street, double[] place, double[] normal, int frames, Random random) {
		int lamps = 0;
		double kept = 0, nearStopped = 0, proven = 0, whole = 0, blocks = 0;
		// (each lamp's light at the pixel if nothing stood in the way, as lib/lighting.glsl's directBlockLight weighs it:
		// left cubed over 1 + 0.08 d squared, by how the surface faces it)
		List<Double> strengths = new ArrayList<>();
		List<Double> keptEach = new ArrayList<>();
		for (Lamp lamp : street.lamps) {
			double[] to = new double[3];
			double away = 0;
			for (int a = 0; a < 3; a++) {
				to[a] = place[a] - lamp.centre[a];
				away += to[a] * to[a];
			}
			away = Math.sqrt(away);
			if (away >= 15)
				continue;
			double facing = 0;
			for (int a = 0; a < 3; a++)
				facing += normal[a] * (to[a] - normal[a] * 0.6);
			if (facing > 0.2 * away)
				continue;
			lamps++;
			double left = 1 - away / 15, towards = Math.max(0, -(normal[0] * to[0] + normal[1] * to[1] + normal[2] * to[2]) / away);
			strengths.add(left * left * left / (1 + 0.08 * away * away) * towards);
			double keptBefore = kept;
			for (int f = 0; f < frames; f++) {
				double[] from = new double[3], way = new double[3];
				double far = 0;
				for (int a = 0; a < 3; a++) {
					from[a] = lamp.centre[a] + (random.nextDouble() - 0.5) * 0.07;
					way[a] = place[a] - from[a];
					far += way[a] * way[a];
				}
				far = Math.sqrt(far);
				for (int a = 0; a < 3; a++)
					way[a] /= far;
				double reach = far - 0.05, near = LampFittingsModelTest.nearEnd(from, way, lamp.centre);
				if (reach <= near + 0.05) {
					whole += 1.0 / frames;
					kept += 1.0 / frames;
					continue;
				}
				double clear = 0.49 / Math.max(Math.abs(way[0]), Math.max(Math.abs(way[1]), Math.abs(way[2])));
				boolean down = -way[1] >= 0.15 + 0.35 * random.nextDouble();
				if (LampFittingsModelTest.stopped(lamp.near, from, way, 0, near, clear, down)) {
					nearStopped += 1.0 / frames;
					continue;
				}
				float[] begin = new float[3], end = new float[3];
				for (int a = 0; a < 3; a++) {
					begin[a] = (float) (from[a] + way[a] * near);
					end[a] = (float) (from[a] + way[a] * reach);
				}
				int[] visited = {0};
				boolean clearBeyond = LampArithmetic.provenClear(begin, end, (x, y, z) -> {
					visited[0]++;
					return street.empty(x, y, z);
				});
				blocks += visited[0] / (double) frames;
				if (clearBeyond)
					proven += 1.0 / frames;
				else
					kept += 1.0 / frames;
			}
			keptEach.add(kept - keptBefore);
		}
		double total = 0;
		for (double one : strengths)
			total += one;
		int weak = 0;
		double keptWeak = 0;
		for (int k = 0; k < strengths.size(); k++)
			if (strengths.get(k) < WEAK * total) {
				weak++;
				keptWeak += keptEach.get(k);
			}
		return new Pixel(lamps, lamps, kept, nearStopped, proven, whole, blocks, weak, keptWeak);
	}

	@Test
	void theLampsQueriesInTheStreetAsTheyWereAndKept() {
		Street street = street();
		Random random = new Random(63);
		assertTrue(street.lamps.size() >= 56 && street.lamps.size() <= 64, "about 63 lamps: " + street.lamps.size());
		List<double[]> places = new ArrayList<>(), normals = new ArrayList<>();
		// the floor of the street, its start lifted a hundredth as trace/depth.comp lifts it, away from the things on it
		for (double x = 30.25; x < 140; x += 0.5)
			for (double z = 39.25; z < 51; z += 0.5) {
				boolean inside = false;
				for (LampFittingsModelTest.Box box : street.boxes)
					inside |= box.low()[1] <= FLOOR + 0.01 && box.high()[1] > FLOOR + 0.01 && x > box.low()[0] - 0.02 && x < box.high()[0] + 0.02
						&& z > box.low()[2] - 0.02 && z < box.high()[2] + 0.02;
				if (!inside) {
					places.add(new double[] {x, FLOOR + 0.01, z});
					normals.add(new double[] {0, 1, 0});
				}
			}
		int floor = places.size();
		// the houses' walls, either side
		for (double x = 30.25; x < 140; x += 0.5)
			for (double y = FLOOR + 0.25; y < FLOOR + 6; y += 0.5) {
				places.add(new double[] {x, y, 39.01});
				normals.add(new double[] {0, 0, 1});
				places.add(new double[] {x, y, 50.99});
				normals.add(new double[] {0, 0, -1});
			}
		// grouped by where the pixel is and by how many lamps it has, as FrameRaysCountTest's rows are
		int[][] groups = {{0, 64, 0}, {0, 64, 1}, {1, 3, 2}, {7, 9, 2}, {10, 14, 2}, {15, 22, 2}, {0, 64, 2}};
		String[] names = {"the floor", "the walls", "1 to 3 lamps", "7 to 9 lamps", "10 to 14 lamps", "15 to 22 lamps", "every pixel"};
		double[][] sums = new double[groups.length][10];
		double floorBefore = 0, floorKept = 0;
		for (int p = 0; p < places.size(); p += 3) {
			Pixel one = pixel(street, places.get(p), normals.get(p), 24, random);
			if (p < floor) {
				floorBefore += one.before();
				floorKept += one.kept();
			}
			for (int g = 0; g < groups.length; g++)
				if (one.lamps() >= groups[g][0] && one.lamps() <= groups[g][1] && (groups[g][2] == 2 || (groups[g][2] == 0) == (p < floor))) {
					double[] sum = sums[g];
					sum[0]++;
					sum[1] += one.lamps();
					sum[2] += one.before();
					sum[3] += one.kept();
					sum[4] += one.nearStopped();
					sum[5] += one.proven();
					sum[6] += one.whole();
					sum[7] += one.blocks();
					sum[8] += one.weak();
					sum[9] += one.keptWeak();
				}
		}
		StringBuilder table = new StringBuilder("the lamps' queries a pixel in the model street (lamps in reach the surface faces; as it was; kept):\n");
		for (int g = 0; g < groups.length; g++) {
			double[] sum = sums[g];
			if (sum[0] == 0)
				continue;
			double n = sum[0];
			// Reads a pixel beside the queries: for each lamp, its slot and readiness (a 16-byte entry); for each kept, the two
			// hashes (4 bytes each) and the picture's four texels (4 bytes each); for each block walked its section's state and
			// the two grids' words (4 bytes each).
			double kept = sum[1] - sum[6], readBytes = (sum[1] * 16 + kept * (8 + 16) + sum[7] * 12) / n;
			table.append(String.format(Locale.ROOT,
				"%-15s %5d pixels: %5.1f lamps; queries %5.1f -> %4.2f (%.0f%%); of the lamps' rays, %4.1f%% stopped by the fitting, %4.1f%% proven clear beyond, "
					+ "%4.1f%% sent whole (within the sphere); %5.1f blocks walked, %4.0f bytes read; %4.1f lamps under 2%% of its light, %4.2f of the queries kept theirs%n",
				names[g], (int) n, sum[1] / n, sum[2] / n, sum[3] / n, 100 * sum[3] / sum[2], 100 * sum[4] / sum[1], 100 * sum[5] / sum[1], 100 * sum[6] / sum[1],
				sum[7] / n, readBytes, sum[8] / n, sum[9] / n));
		}
		System.out.print(table);
		// the street's floor as a whole: kept, a small part of the queries, the share FrameRaysCountTest's "kept" rows take
		double share = floorKept / floorBefore;
		assertTrue(share >= FrameRaysCountTest.KEPT_LEAST && share <= FrameRaysCountTest.KEPT_MOST, "the floor's lamp queries kept: " + share);
		double[] all = sums[groups.length - 1];
		assertTrue(all[3] < all[2] * 0.4, "every pixel's lamp queries kept: " + all[3] / all[2]);
	}
}
