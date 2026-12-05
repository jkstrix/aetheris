package com.comedymonkey.aetheris.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Opacity micromaps (review LMP7 and RT-A6: OpacityMicromaps), as far as they can be checked without a graphics card:
 * that the micro-triangles are numbered as Vulkan's reference code numbers them; that a micromap never says solid or
 * clear where the ray shader's own test could say otherwise, against a brute-force sample of where rays may meet a
 * triangle and which texel the shader then reads; that a quad laid on a region of the atlas is given that region's
 * micromap for the way it lies; and that every triangle the micromaps cannot answer for is given the unknown one.
 */
class OpacityMicromapsTest {
	private static final int CUTOUT = 1, FLUID = 8;

	/**
	 * Vulkan's reference code for the index of the micro-triangle at barycentrics (u, v) (the specification's appendix to
	 * VK_EXT_opacity_micromap, BarycentricsToSpaceFillingCurveIndex), line for line: what the card does, against which
	 * OpacityMicromaps.microIndex and the micromaps are checked.
	 */
	static int reference(float u, float v, int level) {
		u = Math.min(1f, Math.max(0f, u));
		v = Math.min(1f, Math.max(0f, v));
		int n = 1 << level;
		float fu = u * n, fv = v * n;
		int iu = (int) fu, iv = (int) fv;
		float uf = fu - iu, vf = fv - iv;
		if (iu >= n)
			iu = n - 1;
		if (iv >= n)
			iv = n - 1;
		int iuv = iu + iv;
		if (iuv >= n)
			iu -= iuv - n + 1;
		int iw = ~(iu + iv);
		if (uf + vf >= 1.0f && iuv < n - 1)
			--iw;
		int b0 = ~(iu ^ iw);
		b0 &= n - 1;
		int t = (iu ^ iv) & b0;
		int f = t;
		f ^= f >>> 1;
		f ^= f >>> 2;
		f ^= f >>> 4;
		f ^= f >>> 8;
		int b1 = ((f ^ iu) & ~b0) | t;
		b0 = (b0 | (b0 << 8)) & 0x00ff00ff;
		b0 = (b0 | (b0 << 4)) & 0x0f0f0f0f;
		b0 = (b0 | (b0 << 2)) & 0x33333333;
		b0 = (b0 | (b0 << 1)) & 0x55555555;
		b1 = (b1 | (b1 << 8)) & 0x00ff00ff;
		b1 = (b1 | (b1 << 4)) & 0x0f0f0f0f;
		b1 = (b1 | (b1 << 2)) & 0x33333333;
		b1 = (b1 | (b1 << 1)) & 0x55555555;
		return b0 | (b1 << 1);
	}

	@Test
	void theMicroTrianglesAreNumberedAsVulkansReferenceCodeNumbersThem() {
		for (int level = 0; level <= 8; level++) {
			int n = 1 << level;
			Set<Integer> seen = new HashSet<>();
			for (int v = 0; v < n; v++)
				for (int u = 0; u + v < n; u++)
					for (int flip = 0; flip < 2; flip++) {
						boolean inverted = flip == 1;
						if (inverted && u + v > n - 2)
							continue;
						// (the micro-triangle's middle, a third of the way in from its corners)
						float cu = (3f * u + (inverted ? 2 : 1)) / (3f * n), cv = (3f * v + (inverted ? 2 : 1)) / (3f * n);
						int index = OpacityMicromaps.microIndex(u, v, inverted, level);
						assertEquals(reference(cu, cv, level), index, "level " + level + " at " + u + ", " + v + (inverted ? " upside down" : ""));
						assertTrue(seen.add(index), "each index once");
					}
			assertEquals(n * n, seen.size(), "every micro-triangle of level " + level);
			for (int index : seen)
				assertTrue(index >= 0 && index < n * n);
		}
	}

	@Test
	void theVariantsAreTheTrianglesAQuadRoundARegionMakes() {
		int found = 0;
		for (int i = 0; i < 64; i++)
			if (OpacityMicromaps.VARIANT[i] >= 0) {
				found++;
				int a = i >> 4, b = i >> 2 & 3, c = i & 3;
				assertTrue(a != b && b != c && a != c, "three corners");
				assertTrue((b ^ c) != 3, "the right angle is not at the first vertex");
			}
		assertEquals(OpacityMicromaps.VARIANTS, found);
		// (corners round a region in either way, from any of them; the quad's triangles 0 1 2 and 0 2 3)
		int[] round = {0, 1, 3, 2};
		for (int start = 0; start < 4; start++)
			for (int way = -1; way <= 1; way += 2) {
				int[] q = new int[4];
				for (int k = 0; k < 4; k++)
					q[k] = round[Math.floorMod(start + way * k, 4)];
				assertTrue(OpacityMicromaps.VARIANT[q[0] * 16 + q[1] * 4 + q[2]] >= 0);
				assertTrue(OpacityMicromaps.VARIANT[q[0] * 16 + q[2] * 4 + q[3]] >= 0);
			}
	}

	/** An atlas, red, green, blue and alpha bytes, every alpha 0. */
	private static ByteBuffer atlas(int width, int height) {
		return ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
	}

	private static void alpha(ByteBuffer pixels, int width, int x, int y, int alpha) {
		pixels.put((y * width + x) * 4 + 3, (byte) alpha);
	}

	private static boolean solid(ByteBuffer pixels, int width, int height, float x, float y) {
		int tx = (int) Math.floor(x), ty = (int) Math.floor(y);
		assertTrue(tx >= 0 && ty >= 0 && tx < width && ty < height, "a texel in the atlas");
		// (metThere: texel.a > 0.3)
		return (pixels.get((ty * width + tx) * 4 + 3) & 0xFF) / 255f > 0.3f;
	}

	/** Fills a region with blocks of 2 by 2 texels, each solid or clear by chance, with a few texels just either side of the shader's 0.3. */
	private static void patchy(ByteBuffer pixels, int width, int x, int y, int w, int h, Random random) {
		for (int j = 0; j < h; j += 2)
			for (int i = 0; i < w; i += 2) {
				int value = random.nextBoolean() ? 255 : 0;
				for (int dj = 0; dj < 2; dj++)
					for (int di = 0; di < 2; di++)
						alpha(pixels, width, x + i + di, y + j + dj, value);
			}
		for (int k = 0; k < 6; k++)
			alpha(pixels, width, x + random.nextInt(w), y + random.nextInt(h), random.nextBoolean() ? 76 : 77);
	}

	/**
	 * Brute force: for a patchy region with neighbours, every variant at levels 3 to 7, rays meeting the triangle by chance
	 * (and on the micro-triangles' and texels' own edges), its corners put anywhere within the tolerance of the region's:
	 * where the micromap says solid the texel the shader reads is solid, and where it says clear it is clear.
	 */
	@Test
	void aMicromapNeverSaysSolidOrClearWhereTheShaderCouldSayOtherwise() {
		int width = 64, height = 64;
		ByteBuffer pixels = atlas(width, height);
		Random random = new Random(7);
		patchy(pixels, width, 0, 0, 64, 64, random);
		float tolerance = OpacityMicromaps.tolerance(width, height), reach = OpacityMicromaps.reach(width, height);
		OpacityMicromaps.Texels texels = new OpacityMicromaps.Texels(pixels, width, height, 16, 16, 16, 16);
		for (int level = 3; level <= 7; level++) {
			ByteBuffer data = ByteBuffer.allocate(OpacityMicromaps.bytesOf(level));
			int definite = 0, all = 1 << 2 * level;
			for (int variant = 0; variant < OpacityMicromaps.VARIANTS; variant++) {
				OpacityMicromaps.classify(texels, variant, level, reach, data, 0);
				for (int index = 0; index < all; index++) {
					int state = OpacityMicromaps.stateAt(data, 0, index);
					if (state == OpacityMicromaps.OPAQUE || state == OpacityMicromaps.TRANSPARENT)
						definite++;
				}
				int[] corner = OpacityMicromaps.VARIANT_CORNERS[variant];
				for (int sample = 0; sample < 20_000; sample++) {
					float[] px = new float[3], py = new float[3];
					for (int k = 0; k < 3; k++) {
						px[k] = 16 + (corner[k] & 1) * 16 + (random.nextFloat() * 2 - 1) * tolerance;
						py[k] = 16 + (corner[k] >> 1) * 16 + (random.nextFloat() * 2 - 1) * tolerance;
					}
					float b1, b2;
					if (sample % 4 == 0) {
						// (on the grid of micro-triangles' corners and edges, where the card's choice and the texels' edges fall together)
						int n = 1 << level;
						b1 = random.nextInt(n + 1) / (float) n;
						b2 = random.nextInt(n + 1 - Math.round(b1 * n)) / (float) n;
						if (sample % 8 == 0)
							b2 += random.nextFloat() / n * 0.01f;
					} else {
						b1 = random.nextFloat();
						b2 = random.nextFloat();
						if (b1 + b2 > 1) {
							b1 = 1 - b1;
							b2 = 1 - b2;
						}
					}
					float x = (1 - b1 - b2) * px[0] + b1 * px[1] + b2 * px[2], y = (1 - b1 - b2) * py[0] + b1 * py[1] + b2 * py[2];
					int state = OpacityMicromaps.stateAt(data, 0, reference(b1, b2, level));
					boolean isSolid = solid(pixels, width, height, x, y);
					if (state == OpacityMicromaps.OPAQUE)
						assertTrue(isSolid, "solid where the micromap says so: level " + level + ", variant " + variant + ", at " + b1 + ", " + b2);
					if (state == OpacityMicromaps.TRANSPARENT)
						assertFalse(isSolid, "clear where the micromap says so: level " + level + ", variant " + variant + ", at " + b1 + ", " + b2);
				}
			}
			// (and the micromaps settle a fair share themselves, the more the finer: the point of them)
			double share = definite / (double) (all * OpacityMicromaps.VARIANTS);
			if (level >= 6)
				assertTrue(share > 0.5, "level " + level + " settles " + share);
		}
	}

	@Test
	void theTexelsRoundARegionAndTheAtlassEdgeCount() {
		int width = 64, height = 64;
		ByteBuffer pixels = atlas(width, height);
		for (int y = 0; y < 40; y++)
			for (int x = 0; x < 40; x++)
				alpha(pixels, width, x, y, 255);
		// (solid with its ring solid; solid with one clear texel in its ring; touching the atlas's edge)
		assertEquals(OpacityMicromaps.OPAQUE, new OpacityMicromaps.Texels(pixels, width, height, 16, 16, 16, 16).whole());
		alpha(pixels, width, 32, 20, 0);
		assertEquals(OpacityMicromaps.UNKNOWN_OPAQUE, new OpacityMicromaps.Texels(pixels, width, height, 16, 16, 16, 16).whole());
		assertEquals(OpacityMicromaps.UNKNOWN_OPAQUE, new OpacityMicromaps.Texels(pixels, width, height, 0, 0, 16, 16).whole());
		assertEquals(OpacityMicromaps.TRANSPARENT, new OpacityMicromaps.Texels(pixels, width, height, 44, 44, 16, 16).whole());
		// (a region whose ring reaches past the atlas: its micro-triangles along that edge are unknown, never clear)
		ByteBuffer data = ByteBuffer.allocate(OpacityMicromaps.bytesOf(4));
		OpacityMicromaps.Texels corner = new OpacityMicromaps.Texels(pixels, width, height, 48, 48, 16, 16);
		OpacityMicromaps.classify(corner, 0, 4, OpacityMicromaps.reach(width, height), data, 0);
		int unknown = 0;
		for (int i = 0; i < 256; i++)
			if (OpacityMicromaps.stateAt(data, 0, i) >= OpacityMicromaps.UNKNOWN_TRANSPARENT)
				unknown++;
		assertTrue(unknown > 0 && unknown < 256, "some along the edge, not all: " + unknown);
	}

	/** A quad's four vertices, five words each, its corners' atlas places given; plain: with holes, lit by the sky alone. */
	private static int[] quad(float[] u, float[] v, int material, int block, int sky, int flags) {
		int[] words = new int[20];
		for (int k = 0; k < 4; k++) {
			int pu = Math.round(u[k] * 65535), pv = Math.round(v[k] * 65535);
			words[k * 5 + 1] = material << 16;
			words[k * 5 + 2] = pu | pv << 16;
			words[k * 5 + 4] = block | sky << 8 | 255 << 16 | flags << 24;
		}
		return words;
	}

	private static final int[] ROUND = {0, 1, 3, 2};

	/**
	 * A face showing a whole sprite as the game bakes it (FaceBakery: the texture's corners moved towards its middle by
	 * 4 / the atlas's size), its corners going round from {@code start} one way or the other.
	 */
	private static int[] face(int atlasSize, int x, int y, int w, int h, int start, int way, int material, int block, int sky, int flags) {
		float shrink = 4f / atlasSize;
		float[] u = new float[4], v = new float[4];
		for (int k = 0; k < 4; k++) {
			int c = ROUND[Math.floorMod(start + way * k, 4)];
			float mu = (c & 1) * 16f, mv = (c >> 1) * 16f;
			mu += shrink * (8 - mu);
			mv += shrink * (8 - mv);
			u[k] = (x + mu / 16 * w) / atlasSize;
			v[k] = (y + mv / 16 * h) / atlasSize;
		}
		return quad(u, v, material, block, sky, flags);
	}

	private static int index(OpacityMicromaps.Plan plan, int[] words, int triangle) {
		return OpacityMicromaps.triangleIndex(words, triangle, plan.table(), plan.shift(), plan.probes(), plan.atlasWidth(), plan.atlasHeight(), plan.tolerance());
	}

	@Test
	void aQuadLaidOnARegionIsGivenItsMicromapsAndTheyAgreeWithTheTexels() {
		int size = 1024;
		ByteBuffer pixels = atlas(size, size);
		Random random = new Random(11);
		// a patchy sprite between a solid one and an empty space; a solid one amid solid ones; and one at the atlas's edge
		patchy(pixels, size, 32, 32, 16, 16, random);
		for (int y = 96; y < 144; y++)
			for (int x = 96; x < 144; x++)
				alpha(pixels, size, x, y, 255);
		for (int y = 32; y < 48; y++)
			for (int x = 48; x < 64; x++)
				alpha(pixels, size, x, y, 255);
		patchy(pixels, size, size - 16, 0, 16, 16, random);
		int[] rects = {32, 32, 16, 16, 48, 32, 16, 16, 112, 112, 16, 16, 400, 400, 16, 16, size - 16, 0, 16, 16};
		OpacityMicromaps.Plan plan = OpacityMicromaps.plan(pixels, size, size, rects, 12);
		assertNotNull(plan);
		try {
			assertEquals(6, plan.level(), "a quarter of a texel along a side for the commonest region, 16 texels across");
			assertEquals(5, plan.regions());
			// (only the two patchy ones have micromaps of their own: the solid one beside a patchy one and an empty space
			// is mixed through its ring alone, and is left to the shader all over, as without micromaps)
			assertEquals(2, plan.regionsMapped());
			assertEquals(OpacityMicromaps.CONSTANTS + 2 * OpacityMicromaps.VARIANTS, plan.micromaps());
			int bytes = OpacityMicromaps.bytesOf(plan.level());
			for (int start = 0; start < 4; start++)
				for (int way = -1; way <= 1; way += 2) {
					for (int triangle = 0; triangle < 2; triangle++) {
						assertEquals(OpacityMicromaps.ALL_UNKNOWN, index(plan, face(size, 48, 32, 16, 16, start, way, 0, 0, 240, CUTOUT), triangle), "solid itself, its ring not");
						assertEquals(OpacityMicromaps.ALL_OPAQUE, index(plan, face(size, 112, 112, 16, 16, start, way, 0, 0, 240, CUTOUT), triangle), "solid all over, its ring too");
						assertEquals(OpacityMicromaps.ALL_TRANSPARENT, index(plan, face(size, 400, 400, 16, 16, start, way, 0, 0, 240, CUTOUT), triangle), "clear all over");
					}
					for (int[] patch : new int[][] {{32, 32}, {size - 16, 0}}) {
						int[] words = face(size, patch[0], patch[1], 16, 16, start, way, 0, 0, 240, CUTOUT);
						for (int triangle = 0; triangle < 2; triangle++) {
							int index = index(plan, words, triangle);
							assertTrue(index >= OpacityMicromaps.CONSTANTS && index < plan.micromaps(), "a micromap of the region's: " + index);
							// (rays meeting the triangle as it really lies, its corners as the mesh keeps them, against the texel
							// the shader then reads)
							int[] corner = triangle == 0 ? new int[] {0, 1, 2} : new int[] {0, 2, 3};
							float[] px = new float[3], py = new float[3];
							for (int k = 0; k < 3; k++) {
								int uv = words[corner[k] * 5 + 2];
								px[k] = (uv & 0xFFFF) / 65535f * size;
								py[k] = (uv >>> 16) / 65535f * size;
							}
							int definite = 0;
							for (int sample = 0; sample < 5_000; sample++) {
								float b1 = random.nextFloat(), b2 = random.nextFloat();
								if (b1 + b2 > 1) {
									b1 = 1 - b1;
									b2 = 1 - b2;
								}
								int state = OpacityMicromaps.stateAt(plan.data(), index * bytes, reference(b1, b2, plan.level()));
								float x = (1 - b1 - b2) * px[0] + b1 * px[1] + b2 * px[2], y = (1 - b1 - b2) * py[0] + b1 * py[1] + b2 * py[2];
								boolean isSolid = solid(pixels, size, size, x, y);
								if (state == OpacityMicromaps.OPAQUE) {
									assertTrue(isSolid);
									definite++;
								} else if (state == OpacityMicromaps.TRANSPARENT) {
									assertFalse(isSolid);
									definite++;
								}
							}
							assertTrue(definite > 2_500, "most rays settled by the card: " + definite);
						}
					}
				}
			// (the constants are what they say, all over)
			for (int i = 0; i < 1 << 2 * plan.level(); i++) {
				assertEquals(OpacityMicromaps.UNKNOWN_OPAQUE, OpacityMicromaps.stateAt(plan.data(), OpacityMicromaps.ALL_UNKNOWN * bytes, i));
				assertEquals(OpacityMicromaps.OPAQUE, OpacityMicromaps.stateAt(plan.data(), OpacityMicromaps.ALL_OPAQUE * bytes, i));
				assertEquals(OpacityMicromaps.TRANSPARENT, OpacityMicromaps.stateAt(plan.data(), OpacityMicromaps.ALL_TRANSPARENT * bytes, i));
			}
		} finally {
			plan.free();
		}
	}

	@Test
	void trianglesTheMicromapsCannotAnswerForAreGivenTheUnknownOne() {
		int size = 1024;
		ByteBuffer pixels = atlas(size, size);
		Random random = new Random(3);
		patchy(pixels, size, 32, 32, 16, 16, random);
		patchy(pixels, size, 48, 32, 16, 16, random);
		OpacityMicromaps.Plan plan = OpacityMicromaps.plan(pixels, size, size, new int[] {32, 32, 16, 16, 48, 32, 16, 16}, 12);
		assertNotNull(plan);
		try {
			int unknown = OpacityMicromaps.ALL_UNKNOWN;
			assertTrue(index(plan, face(size, 32, 32, 16, 16, 0, 1, 0, 0, 240, CUTOUT), 0) >= OpacityMicromaps.CONSTANTS, "the plain quad is mapped");
			// a light's own quad (the shader's MARK_OWN_LIGHT: block light 13 or more, more than the sky's), a fluid's, the game's glass
			assertEquals(unknown, index(plan, face(size, 32, 32, 16, 16, 0, 1, 0, 220, 0, CUTOUT), 0));
			assertTrue(index(plan, face(size, 32, 32, 16, 16, 0, 1, 0, 207, 0, CUTOUT), 0) >= OpacityMicromaps.CONSTANTS, "under thirteen it is not a light's own");
			assertTrue(index(plan, face(size, 32, 32, 16, 16, 0, 1, 0, 240, 240, CUTOUT), 0) >= OpacityMicromaps.CONSTANTS, "nor no brighter than the sky");
			assertEquals(unknown, index(plan, face(size, 32, 32, 16, 16, 0, 1, 0, 0, 240, CUTOUT | FLUID), 0));
			assertEquals(unknown, index(plan, face(size, 32, 32, 16, 16, 0, 1, 16, 0, 240, CUTOUT), 0));
			assertEquals(unknown, index(plan, face(size, 32, 32, 16, 16, 0, 1, 16 + 5, 0, 240, CUTOUT), 1), "glass that joins up");
			assertTrue(index(plan, face(size, 32, 32, 16, 16, 0, 1, 15, 0, 240, CUTOUT), 0) >= OpacityMicromaps.CONSTANTS, "another material");
			// part of a sprite, as a torch's (2 by 10 texels of it)
			assertEquals(unknown, index(plan, face(size, 39, 35, 2, 10, 0, 1, 0, 0, 240, CUTOUT), 0));
			// two sprites at once, stretched over both
			assertEquals(unknown, index(plan, face(size, 32, 32, 32, 16, 0, 1, 0, 0, 240, CUTOUT), 0));
			// a region not in the table
			assertEquals(unknown, index(plan, face(size, 64, 32, 16, 16, 0, 1, 0, 0, 240, CUTOUT), 0));
			// turned on the texture: corners at the middles of the region's sides
			float[] u = {40f / size, 48f / size, 40f / size, 32f / size}, v = {32f / size, 40f / size, 48f / size, 40f / size};
			assertEquals(unknown, index(plan, quad(u, v, 0, 0, 240, CUTOUT), 0));
			assertEquals(unknown, index(plan, quad(u, v, 0, 0, 240, CUTOUT), 1));
			// a corner a third of a texel off the region's
			float[] u2 = {32f / size, 48f / size, 48f / size, (32f + 0.33f) / size}, v2 = {32f / size, 32f / size, 48f / size, 48f / size};
			assertTrue(index(plan, quad(u2, v2, 0, 0, 240, CUTOUT), 0) >= OpacityMicromaps.CONSTANTS, "its first triangle is on the corners");
			assertEquals(unknown, index(plan, quad(u2, v2, 0, 0, 240, CUTOUT), 1), "its second has the corner off");
			// corners in an order no quad round the region makes: the right angle at the first vertex
			float[] u3 = {48f / size, 32f / size, 48f / size, 48f / size}, v3 = {32f / size, 32f / size, 48f / size, 48f / size};
			assertEquals(unknown, index(plan, quad(u3, v3, 0, 0, 240, CUTOUT), 0));
			// nothing of a quad at all: every corner at one place
			float[] u4 = {32f / size, 32f / size, 32f / size, 32f / size};
			assertEquals(unknown, index(plan, quad(u4, u4, 0, 0, 240, CUTOUT), 0));
		} finally {
			plan.free();
		}
	}

	/** A full atlas of sprites, every one found in the table by its corner (the probing on the card is triangleIndex's). */
	@Test
	void everyRegionIsFoundInTheTable() {
		int size = 1024;
		ByteBuffer pixels = atlas(size, size);
		int[] rects = new int[64 * 64 * 4];
		for (int i = 0; i < 64 * 64; i++) {
			rects[i * 4] = i % 64 * 16;
			rects[i * 4 + 1] = i / 64 * 16;
			rects[i * 4 + 2] = rects[i * 4 + 3] = 16;
			// (those along the atlas's edge with a solid texel in their middle, so that they have micromaps of their own:
			// one clear itself whose ring alone is not, being past the atlas, is given the unknown one, as one not found is)
			if (i % 64 == 0 || i % 64 == 63 || i / 64 == 0 || i / 64 == 63)
				alpha(pixels, size, rects[i * 4] + 8, rects[i * 4 + 1] + 8, 255);
		}
		OpacityMicromaps.Plan plan = OpacityMicromaps.plan(pixels, size, size, rects, 12);
		assertNotNull(plan);
		try {
			assertEquals(64 * 64, plan.regions());
			assertTrue(plan.probes() <= OpacityMicromaps.MOST_PROBES);
			// (clear all over, but for those along the atlas's edge, which have micromaps)
			for (int i = 0; i < 64 * 64; i++) {
				int x = rects[i * 4], y = rects[i * 4 + 1], index = index(plan, face(size, x, y, 16, 16, i % 4, 1, 0, 0, 240, CUTOUT), i % 2);
				boolean edge = x == 0 || y == 0 || x == size - 16 || y == size - 16;
				if (edge)
					assertTrue(index >= OpacityMicromaps.CONSTANTS, "found: " + x + ", " + y);
				else
					assertEquals(OpacityMicromaps.ALL_TRANSPARENT, index, "found: " + x + ", " + y);
			}
		} finally {
			plan.free();
		}
	}

	@Test
	void theLevelFollowsTheCardAndNothingIsPlannedWithoutRegions() {
		int size = 256;
		ByteBuffer pixels = atlas(size, size);
		patchy(pixels, size, 0, 0, 32, 32, new Random(1));
		int[] rects = {0, 0, 16, 16, 16, 0, 16, 16, 0, 16, 32, 16};
		OpacityMicromaps.Plan fine = OpacityMicromaps.plan(pixels, size, size, rects, 12), coarse = OpacityMicromaps.plan(pixels, size, size, rects, 4);
		try {
			assertEquals(6, fine.level());
			assertEquals(4, coarse.level(), "no finer than the card builds");
			assertEquals(OpacityMicromaps.CONSTANTS + 3 * OpacityMicromaps.VARIANTS, fine.micromaps());
		} finally {
			fine.free();
			coarse.free();
		}
		assertNull(OpacityMicromaps.plan(pixels, size, size, null, 12));
		assertNull(OpacityMicromaps.plan(pixels, size, size, rects, 0), "none where the card builds none");
		assertNull(OpacityMicromaps.plan(pixels, size, size, new int[] {250, 250, 16, 16}, 12), "none for a region past the atlas");
		assertFalse(OpacityMicromaps.ON, "off unless -Daetheris.opacityMicromaps=true");
	}
}
