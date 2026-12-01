package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The lamps' volumes (open item RT28, second round; docs/phases/15-culling-the-lights.md), played against the walk and
 * the picture they stand for, with the volumes shader's arithmetic as LampKeeping spells it out in Java (volume,
 * fittingOpen): over random scenes, no block the volume calls clear holds a pixel from whose lamp's ray the walk
 * (clearUntil) would find anything beyond the sphere, however the ray is formed (the place on the ball, the lamp's true
 * middle up to a 32nd of a block off its known place, the pixel anywhere in the block but within END_MARGIN of its sides);
 * no block whose high bit is set holds a pixel for which nearStops would read a texel that stops anything, whatever its
 * grain; and a block placed changes the volume behind it, one placed out of its reach nothing.
 */
class LampVolumeModelTest {
	static final float R = LampKeeping.NEAR_REACH;

	static float[] keyed(Random random, double low, double high) {
		float[] c = new float[3];
		for (int a = 0; a < 3; a++)
			c[a] = (float) (Math.round((low + random.nextDouble() * (high - low)) * 16) / 16.0);
		return c;
	}

	/** A pixel's place, the end of its lamp's ray as volumeAnswer works it out (from the lamp's middle), and whether the volume answers there. */
	static float[] endOf(double[] place, double[] centre) {
		double length = Math.sqrt((place[0] - centre[0]) * (place[0] - centre[0]) + (place[1] - centre[1]) * (place[1] - centre[1])
			+ (place[2] - centre[2]) * (place[2] - centre[2]));
		float[] end = new float[3];
		for (int a = 0; a < 3; a++)
			end[a] = (float) (place[a] - (place[a] - centre[a]) / length * 0.05);
		return end;
	}

	static int cellOf(float[] end, float[] key) {
		int[] v = new int[3];
		for (int a = 0; a < 3; a++) {
			double within = end[a] - Math.floor(end[a]);
			if (within < LampKeeping.END_MARGIN || within > 1 - LampKeeping.END_MARGIN)
				return -1;
			v[a] = (int) Math.floor(end[a]) - ((int) Math.floor(key[a]) - LampKeeping.VOLUME_HALF);
			if (v[a] < 0 || v[a] >= LampKeeping.VOLUME_SIDE)
				return -1;
		}
		return LampKeeping.volumeIndex(v[0], v[1], v[2]);
	}

	@Test
	void noBlockTheVolumeCallsClearHoldsAPixelFromWhichTheWalkWouldFindAnything() {
		Random random = new Random(28_2);
		int checked = 0, clearCells = 0, cells = 0;
		for (int round = 0; round < 8; round++) {
			// (from an open sky over ground with caves to a scene with something in one block of the air in thirty)
			LampKeepingModelTest.Scene scene = LampKeepingModelTest.randomScene(random, round * 0.06);
			LampKeeping.EmptyBlocks empty = (x, y, z) -> !scene.marked.contains(LampKeepingModelTest.Scene.key(x, y, z));
			for (int lampNumber = 0; lampNumber < 3; lampNumber++) {
				float[] key = keyed(random, 22, 42);
				key[1] = (float) (Math.round((26 + random.nextDouble() * 8) * 16) / 16.0);
				boolean[] volume = LampKeeping.volume(key, empty);
				for (boolean one : volume) {
					cells++;
					clearCells += one ? 1 : 0;
				}
				int[] base = {(int) Math.floor(key[0]) - LampKeeping.VOLUME_HALF, (int) Math.floor(key[1]) - LampKeeping.VOLUME_HALF,
					(int) Math.floor(key[2]) - LampKeeping.VOLUME_HALF};
				for (int n = 0; n < 40_000; n++) {
					double[] centre = new double[3], place = new double[3], from = new double[3];
					for (int a = 0; a < 3; a++) {
						centre[a] = key[a] + (random.nextDouble() - 0.5) / 16;
						place[a] = base[a] + random.nextDouble() * LampKeeping.VOLUME_SIDE;
						from[a] = centre[a] + (random.nextDouble() - 0.5) * 0.07;
					}
					int cell = cellOf(endOf(place, centre), key);
					if (cell < 0 || !volume[cell])
						continue;
					double[] way = new double[3];
					double far = 0;
					for (int a = 0; a < 3; a++) {
						way[a] = place[a] - from[a];
						far += way[a] * way[a];
					}
					far = Math.sqrt(far);
					for (int a = 0; a < 3; a++)
						way[a] /= far;
					double reach = far - 0.05, near = LampFittingsModelTest.nearEnd(from, way, centre);
					if (reach <= near + 0.05)
						continue;
					float[] begin = new float[3], end = new float[3];
					for (int a = 0; a < 3; a++) {
						begin[a] = (float) (from[a] + way[a] * near);
						end[a] = (float) (from[a] + way[a] * reach);
					}
					checked++;
					assertTrue(LampKeeping.clearUntil(begin, end, empty) >= 1, "the volume calls the block clear, the walk does not: lamp " + java.util.Arrays.toString(key)
						+ ", pixel " + java.util.Arrays.toString(place));
				}
			}
		}
		System.out.printf(java.util.Locale.ROOT, "lamps' volumes in random scenes: %.0f%% of the blocks clear; %d rays from clear blocks, every one proven clear by the walk%n",
			100.0 * clearCells / cells, checked);
		assertTrue(checked > 50_000, "checked " + checked);
	}

	@Test
	void aBlockPlacedChangesTheVolumeBehindItAndOneOutOfItsReachNothing() {
		Set<Long> marked = new HashSet<>();
		// an open floor at y 20
		for (int x = 0; x < 64; x++)
			for (int z = 0; z < 64; z++)
				marked.add(LampKeepingModelTest.Scene.key(x, 20, z));
		LampKeeping.EmptyBlocks empty = (x, y, z) -> !marked.contains(LampKeepingModelTest.Scene.key(x, y, z));
		float[] key = {32.5f, 24.5f, 32.5f};
		boolean[] before = LampKeeping.volume(key, empty);
		// the air over the floor is clear, near and far; the floor itself not
		int half = LampKeeping.VOLUME_HALF;
		assertTrue(before[LampKeeping.volumeIndex(half + 6, half - 3, half)], "the air over the floor six blocks off");
		assertTrue(before[LampKeeping.volumeIndex(half + 12, half - 3, half + 5)]);
		assertFalse(before[LampKeeping.volumeIndex(half + 6, half - 4, half)], "the floor's own block");
		// a pillar three blocks off: what lies behind it no longer clear, what lies before it still
		for (int y = 21; y < 27; y++)
			marked.add(LampKeepingModelTest.Scene.key(35, y, 32));
		boolean[] after = LampKeeping.volume(key, empty);
		assertFalse(after[LampKeeping.volumeIndex(half + 8, half - 3, half)], "behind the pillar");
		assertTrue(after[LampKeeping.volumeIndex(half - 6, half - 3, half)], "on the other side of the lamp");
		assertTrue(after[LampKeeping.volumeIndex(half + 1, half - 3, half - 6)], "off to the side");
		int changed = 0;
		for (int n = 0; n < before.length; n++)
			changed += before[n] != after[n] ? 1 : 0;
		assertTrue(changed > 0);
		// one out of reach: nothing
		marked.add(LampKeepingModelTest.Scene.key(60, 22, 60));
		boolean[] far = LampKeeping.volume(key, empty);
		assertTrue(java.util.Arrays.equals(after, far), "a block out of the volume changes nothing");
		// and the same blocks give the same volume (it is made afresh every frame: nothing to go out of date)
		assertTrue(java.util.Arrays.equals(far, LampKeeping.volume(key, empty)));
	}

	@Test
	void noBlockWhoseHighBitIsSetHoldsAPixelForWhichThePictureWouldBeReadAtATexelThatStopsAnything() {
		Random random = new Random(64);
		int checked = 0, open = 0;
		for (int round = 0; round < 20; round++) {
			// a picture: texels that stop something in patches (a shade below, a few posts and slats), the rest open
			Set<Integer> closed = new HashSet<>();
			for (int patch = 0; patch < 30; patch++) {
				int face = random.nextInt(6), x0 = random.nextInt(128), y0 = random.nextInt(128), w = 1 + random.nextInt(20), h = 1 + random.nextInt(20);
				for (int y = y0; y < Math.min(128, y0 + h); y++)
					for (int x = x0; x < Math.min(128, x0 + w); x++)
						closed.add((face * 128 + y) * 128 + x);
			}
			Set<Integer> closedBins = new HashSet<>();
			for (int texel : closed) {
				int face = texel / (128 * 128), y = texel / 128 % 128, x = texel % 128;
				closedBins.add(face * 256 + (y >> 3) * 16 + (x >> 3));
			}
			float[] key = keyed(random, 30, 34);
			double[] keyCentre = {key[0], key[1], key[2]};
			int[] base = {(int) Math.floor(key[0]) - LampKeeping.VOLUME_HALF, (int) Math.floor(key[1]) - LampKeeping.VOLUME_HALF,
				(int) Math.floor(key[2]) - LampKeeping.VOLUME_HALF};
			for (int n = 0; n < 20_000; n++) {
				double[] centre = new double[3], place = new double[3];
				for (int a = 0; a < 3; a++) {
					centre[a] = key[a] + (random.nextDouble() - 0.5) / 16;
					place[a] = base[a] + random.nextDouble() * LampKeeping.VOLUME_SIDE;
				}
				float[] end = endOf(place, centre);
				if (cellOf(end, key) < 0)
					continue;
				double[] low = new double[3], high = new double[3];
				for (int a = 0; a < 3; a++) {
					low[a] = Math.floor(end[a]);
					high[a] = low[a] + 1;
				}
				double nearest = 0;
				for (int a = 0; a < 3; a++) {
					double off = Math.max(Math.max(low[a] - keyCentre[a], keyCentre[a] - high[a]), 0);
					nearest += off * off;
				}
				double[] wideLow = new double[3], wideHigh = new double[3];
				for (int a = 0; a < 3; a++) {
					wideLow[a] = low[a] - LampKeeping.FITTING_SPREAD;
					wideHigh[a] = high[a] + LampKeeping.FITTING_SPREAD;
				}
				if (Math.sqrt(nearest) < LampKeeping.FULL_FROM || !LampKeeping.fittingOpen(wideLow, wideHigh, keyCentre, closedBins::contains))
					continue;
				open++;
				// every texel nearStops may read for this pixel, at the ends and the middle of its grain each way
				float wx = (float) (place[0] - centre[0]), wy = (float) (place[1] - centre[1]), wz = (float) (place[2] - centre[2]);
				int face = LampKeeping.faceOf(wx, wy, wz);
				float[] across = LampKeeping.acrossOf(wx, wy, wz);
				for (float jx = -1; jx <= 1; jx += 0.5f)
					for (float jy = -1; jy <= 1; jy += 0.5f) {
						float ax = (across[0] * 0.5f + 0.5f) * 128 - 0.5f + jx, ay = (across[1] * 0.5f + 0.5f) * 128 - 0.5f + jy;
						int lx = (int) Math.floor(ax), ly = (int) Math.floor(ay);
						for (int k = 0; k < 4; k++) {
							int tx = Math.max(0, Math.min(127, lx + (k & 1))), ty = Math.max(0, Math.min(127, ly + (k >> 1)));
							checked++;
							assertFalse(closed.contains((face * 128 + ty) * 128 + tx), "the high bit set, but a texel read stops something");
						}
					}
			}
		}
		System.out.printf(java.util.Locale.ROOT, "lamps' volumes' high bit: %d pixels in open blocks, %d texels they may read, none stopping anything%n", open, checked);
		assertTrue(open > 10_000);
	}

	@Test
	void theVolumesShaderWorksTheVolumeOutAsTheJavaSideHasIt() {
		String volume = LampKeeping.VOLUME_SOURCE.replaceAll("\\s+", " ");
		assertTrue(volume.contains("float along = float(s) / float(steps), halfWide = mix(0.499, VOLUME_BALL, along);"));
		assertTrue(volume.contains("vec3 hullLow = min(boxLow, nextLow) - TIE, hullHigh = max(boxHigh, nextHigh) + TIE;"));
		assertTrue(volume.contains("return farthestFrom(low, high, c) <= NEAR_REACH - VOLUME_SLACK - 0.01;"));
		assertTrue(volume.contains("if (farthestFrom(hullLow, hullHigh, c) <= inner) break;"));
		assertTrue(volume.contains("clear = mayBeClear(uint((z * VOLUME_SIDE + y) * VOLUME_SIDE + x)) || farthestFrom(max(blockLow, hullLow), min(blockLow + 1.0, hullHigh), c) <= inner;"));
		assertTrue(volume.contains("ivec2 first = clamp(ivec2(floor(least)) - 1, ivec2(0), ivec2(NEAR_SIZE - 1)), last = clamp(ivec2(floor(most)) + 2, ivec2(0), ivec2(NEAR_SIZE - 1));"));
		assertTrue(volume.contains("if (clear && fittingAll(low - FITTING_SPREAD, high + FITTING_SPREAD, c, 0)) bits = 3u; else if (fittingAll(low - FITTING_SPREAD, high + FITTING_SPREAD, c, BIN_WORDS / 2)) bits = 2u;"));
		// (the second mark: a texel not shut, both shares whole; the picture's own two marks, the volume's two tests, the same bins)
		assertTrue(LampKeeping.RAY_SOURCE.replaceAll("\\s+", " ").contains("if (word != (65534u | 65534u << 16)) atomicOr(KeptWords(kept[at].grids.zw).word[binAt + uint(BIN_WORDS / 2)], 1u << (bin & 31u));"));
		// the rays read the bits where it writes them: two a block, x fastest, from the lamp's known block less VOLUME_HALF
		String rays = LampKeeping.RAY_SOURCE.replaceAll("\\s+", " ");
		assertTrue(rays.contains("ivec3 cell = ivec3(floor(end)) - (ivec3(floor(kept[at].lampAt[i].xyz)) - VOLUME_HALF);"));
		assertTrue(rays.contains("return KeptWords(kept[at].volumes.xy).word[kept[at].lamp[i].slot * uint(VOLUME_WORDS) + (n >> 4)] >> ((n & 15u) * 2u) & 3u;"));
		assertTrue(volume.contains("written.word[slot * uint(VOLUME_WORDS) + w] = word;") && volume.contains("uint n = w * 16u + k;"));
		assertEquals(LampKeeping.VOLUME_CELLS * 2, LampKeeping.VOLUME_WORDS * 32 - (LampKeeping.VOLUME_WORDS * 32 - LampKeeping.VOLUME_CELLS * 2));
		assertTrue(LampKeeping.VOLUME_WORDS * 16 >= LampKeeping.VOLUME_CELLS);
		// the bins the pictures mark are the bins the volumes read
		assertTrue(rays.contains("uint bin = uint(face * 256 + (texel.y >> 3) * 16 + (texel.x >> 3));"));
		// a reach of 15 lies within the cube
		assertTrue(LampKeeping.VOLUME_HALF >= 16);
	}
}
