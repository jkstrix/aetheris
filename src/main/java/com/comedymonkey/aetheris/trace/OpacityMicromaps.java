package com.comedymonkey.aetheris.trace;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.stream.IntStream;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.vk.OpacityMicromapSwitch;

/**
 * Opacity micromaps for the terrain's quads with holes (review LMP7 and RT-A6, work list item 16): the holes of the
 * atlas's textures stored on the triangles of the bottom-level structures (VK_EXT_opacity_micromap), so that the card
 * settles for itself where a ray meets a leaf's solid middle or one of its holes, and asks the ray shader only at the
 * edges between the two. This class is the arithmetic of it, which needs no card and is held by tests; MicromapArray
 * builds what it plans, RayScene attaches it to each structure's quads with holes, and vk/micromap_indices.comp gives
 * each triangle its micromap ({@link #triangleIndex} step for step).
 * <p>
 * <b>Why the picture cannot change.</b> A micromap only answers what the ray shader's own test (metThere: the atlas
 * texel under the place met, solid where its alpha is over 0.3) would answer, and only where that answer is certain:
 * <ul>
 * <li>It is built per texture region of the atlas (a sprite), not per quad: quads with holes repeat the same few tiles
 * (leaves, grass, flowers). For each region there is a micromap for each way a triangle can lie on it, a right
 * triangle with its corners on three of the region's corners in a given order ({@link #VARIANTS}, those a quad's two
 * triangles 0 1 2 and 0 2 3 make when its corners go round the region). A triangle whose texture is not so laid on
 * one region (a part of a sprite, as a torch's, stretched, turned, or a corner farther than {@link #tolerance} from
 * the region's) is given the micromap that is unknown all over: the shader is asked everywhere on it, as now.</li>
 * <li>Each micro-triangle is classed against every texel the ray shader could read anywhere on it: the texels under its
 * bounding box grown by {@link #reach}, which covers how far the quad's real corners may lie from the region's (the
 * game shrinks a face's texture coordinates a little towards its middle, and they are kept in sixteen bits), and the
 * rounding of the shader's arithmetic and of the card's barycentrics. Solid only where every such texel is solid,
 * clear only where every one is clear; anything else, an edge or a place near the atlas's border, is unknown and is
 * left to the shader's test. So the micromap's resolution (a quarter of a texel at the finest) against the texels'
 * edges costs only more unknown micro-triangles, never another answer.</li>
 * <li>Quads whose answer depends on more than the atlas get the unknown micromap: those that belong to a light
 * (MARK_OWN_LIGHT, which the sun's rays pass), fluids (lava, which a lamp's rays pass), and the game's glass (whose
 * clear parts are a face of glass, not nothing). And where a ray's own rule passes quads with holes the card would now
 * settle (a lamp's ray within its own block: holesCountFrom), the ray shader asks that query with every face
 * non-opaque (TracedSun.withMicromaps), which turns a micromap's solid back into a question; a clear micro-triangle is
 * passed by every ray, as the shader would pass it.</li>
 * </ul>
 * The atlas the micromaps are built from is the ray shader's own copy (TracedSun.setAtlas), so they are of the same
 * texels it reads, animated textures included (the copy is taken once, as the shader's is).
 */
final class OpacityMicromaps {
	/**
	 * Whether opacity micromaps are used: {@code -Daetheris.opacityMicromaps=true}, off by default, and held off until after
	 * the first release ({@link OpacityMicromapSwitch}, beside the device, which asks for them).
	 */
	static final boolean ON = OpacityMicromapSwitch.ON;

	/** The alpha, of 255, from which the ray shader takes a texel as solid (metThere: texel.a > 0.3; 76 / 255 is under, 77 / 255 over). */
	static final int SOLID_ALPHA = 77;
	/** A micro-triangle's four states, as the card reads them (two bits each, the first in the lowest bits of a byte). */
	static final int TRANSPARENT = 0, OPAQUE = 1, UNKNOWN_TRANSPARENT = 2, UNKNOWN_OPAQUE = 3;
	/**
	 * The three micromaps every array begins with, all of one state: unknown all over (the shader asked everywhere, as
	 * without micromaps), solid all over and clear all over. Used where Vulkan's special indices would be, because a
	 * structure's geometry must say how many of its triangles use micromaps of each subdivision level, and the indices
	 * are worked out on the card, after that is said: so every triangle uses a micromap, all of one level.
	 */
	static final int ALL_UNKNOWN = 0, ALL_OPAQUE = 1, ALL_TRANSPARENT = 2, CONSTANTS = 3;
	/**
	 * How many ways a triangle may lie on a region, each a micromap of its own: the right triangles with their corners on
	 * three of its corners, the right angle at the triangle's second or third vertex (a quad whose corners go round the
	 * region makes its triangle 0 1 2 with the right angle at 1 and 0 2 3 with it at 3), in each order.
	 */
	static final int VARIANTS = 16;
	/**
	 * For each three corners of a region a triangle's vertices lie on (corner c is its left or right edge by c & 1 and
	 * its top or bottom by c >> 1; at {@code first * 16 + second * 4 + third}), the micromap of the region's it uses, or
	 * -1 where there is none (two vertices on one corner, or the right angle at the first vertex).
	 */
	static final int[] VARIANT = variants();
	/** For each variant, its three corners, in the order of the triangle's vertices. */
	static final int[][] VARIANT_CORNERS = variantCorners();
	/** How much finer than a texel a micro-triangle is made, in subdivision levels (2: a quarter of a texel along a side). */
	static final int EXTRA_LEVELS = 2;
	/** The most memory the micromaps' data may take; past it they are made coarser, and at the coarsest regions are left out. */
	static final long MOST_BYTES = 64L << 20;
	/** The most probes a region's place in the table may be from where its key hashes to; past it the table is made larger. */
	static final int MOST_PROBES = 32;
	/** The words of a region's record in the table: its x, y, width, height and first micromap, and one spare. */
	static final int RECORD_WORDS = 6;
	/** The words of a terrain vertex (mesh.TerrainVertex, as the ray shader reads it). */
	static final int WORDS = 5;

	/**
	 * What {@link #plan} marks a region with whose own texels are all solid or all clear, and only the ring of its
	 * neighbours' is not: it is given the micromap unknown all over, as without micromaps, and none of its own. Most
	 * regions of an atlas are so (4,595 counted as mixed in the test world's, 2,781 with holes of their own), and
	 * sixteen micromaps for each kept the level a step coarser than {@link #EXTRA_LEVELS} asks, within
	 * {@link #MOST_BYTES}: at half a texel a leaf's micro-triangles are seven in ten unknown, at a quarter four in ten
	 * (work list item 16, 2026-12-05).
	 */
	private static final int RING_ONLY = -1;

	private OpacityMicromaps() {}

	private static int[] variants() {
		int[] table = new int[64];
		Arrays.fill(table, -1);
		int next = 0;
		for (int a = 0; a < 4; a++)
			for (int b = 0; b < 4; b++)
				for (int c = 0; c < 4; c++) {
					if (a == b || b == c || a == c)
						continue;
					// (the right angle is at the vertex the other two are diagonally apart from)
					boolean atFirst = (b ^ c) == 3;
					if (!atFirst)
						table[a * 16 + b * 4 + c] = next++;
				}
		if (next != VARIANTS)
			throw new AssertionError(next);
		return table;
	}

	private static int[][] variantCorners() {
		int[][] corners = new int[VARIANTS][];
		for (int i = 0; i < 64; i++)
			if (VARIANT[i] >= 0)
				corners[VARIANT[i]] = new int[] {i >> 4, i >> 2 & 3, i & 3};
		return corners;
	}

	/**
	 * How far, in texels, a triangle's corners may lie from a region's for it to use the region's micromaps: a sixteenth
	 * of a texel, and a sixteen-bit step of the atlas more. The game moves a face's texture coordinates towards its
	 * middle by 32 / the atlas's size of a texel (FaceBakery's uvShrinkRatio, under a sixteenth for an atlas of 512 or
	 * more), and the mesh keeps them in sixteen bits across the atlas (half a step).
	 */
	static float tolerance(int width, int height) {
		return 1f / 16 + Math.max(width, height) / 65535f;
	}

	/**
	 * How far round each micro-triangle texels are looked at when it is classed: the tolerance, and 1/256 of a texel for
	 * the rounding of the ray shader's place on the atlas and of where on the triangle the card says a ray met it.
	 */
	static float reach(int width, int height) {
		return tolerance(width, height) + 1f / 256;
	}

	/**
	 * The index, in a micromap of {@code level}, of the micro-triangle at {@code (u, v)} of the grid of barycentric steps
	 * (u towards the triangle's second vertex, v towards its third, each in 2^level steps): the upright one there, or with
	 * {@code inverted} the one upside down beside it. The order Vulkan keeps a micromap's micro-triangles in (the
	 * specification's reference code, BarycentricsToSpaceFillingCurveIndex, from its integer steps on).
	 */
	static int microIndex(int u, int v, boolean inverted, int level) {
		int w = ~(u + v);
		if (inverted)
			w--;
		int b0 = ~(u ^ w) & ((1 << level) - 1);
		int t = (u ^ v) & b0;
		int f = t;
		f ^= f >>> 1;
		f ^= f >>> 2;
		f ^= f >>> 4;
		f ^= f >>> 8;
		int b1 = ((f ^ u) & ~b0) | t;
		return interleave(b0) | interleave(b1) << 1;
	}

	private static int interleave(int bits) {
		bits = (bits | bits << 8) & 0x00FF00FF;
		bits = (bits | bits << 4) & 0x0F0F0F0F;
		bits = (bits | bits << 2) & 0x33333333;
		return (bits | bits << 1) & 0x55555555;
	}

	/** The bytes of a four-state micromap of {@code level}: two bits a micro-triangle, one byte at the least. */
	static int bytesOf(int level) {
		return level == 0 ? 1 : 1 << 2 * level - 2;
	}

	/** A micro-triangle's state in a micromap's packed data. */
	static int stateAt(ByteBuffer data, int offset, int index) {
		return data.get(offset + (index >> 2)) >> ((index & 3) * 2) & 3;
	}

	/**
	 * What one region's texels are, as the classing reads them: the region with a texel's ring round it, each texel solid,
	 * clear or outside the atlas, summed so that any rectangle of them is counted at once.
	 */
	static final class Texels {
		final int x, y, width, height, across;
		/** For each corner of the ring's grid, how many texels up and left of it are solid, and how many are outside the atlas. */
		private final int[] solid, outside;

		Texels(ByteBuffer pixels, int atlasWidth, int atlasHeight, int x, int y, int width, int height) {
			this.x = x;
			this.y = y;
			this.width = width;
			this.height = height;
			across = width + 3;
			int down = height + 3;
			solid = new int[across * down];
			outside = new int[across * down];
			for (int j = 0; j < height + 2; j++)
				for (int i = 0; i < width + 2; i++) {
					int ax = x - 1 + i, ay = y - 1 + j;
					boolean out = ax < 0 || ay < 0 || ax >= atlasWidth || ay >= atlasHeight;
					boolean isSolid = !out && (pixels.get((ay * atlasWidth + ax) * 4 + 3) & 0xFF) >= SOLID_ALPHA;
					int at = (j + 1) * across + i + 1;
					solid[at] = solid[at - 1] + solid[at - across] - solid[at - across - 1] + (isSolid ? 1 : 0);
					outside[at] = outside[at - 1] + outside[at - across] - outside[at - across - 1] + (out ? 1 : 0);
				}
		}

		/**
		 * The state of the texels from (fromX, fromY) to (toX, toY), atlas texels, both included (clamped to the ring): solid
		 * or clear only if all are, and none outside the atlas.
		 */
		int state(int fromX, int fromY, int toX, int toY) {
			int i0 = Math.max(0, fromX - x + 1), j0 = Math.max(0, fromY - y + 1);
			int i1 = Math.min(width + 1, toX - x + 1), j1 = Math.min(height + 1, toY - y + 1);
			int all = (i1 - i0 + 1) * (j1 - j0 + 1);
			int solidOnes = sum(solid, i0, j0, i1, j1), outOnes = sum(outside, i0, j0, i1, j1);
			if (outOnes > 0)
				return UNKNOWN_OPAQUE;
			if (solidOnes == all)
				return OPAQUE;
			if (solidOnes == 0)
				return TRANSPARENT;
			return solidOnes * 2 >= all ? UNKNOWN_OPAQUE : UNKNOWN_TRANSPARENT;
		}

		/** The state of the region's own texels, without the ring. */
		int own() {
			return state(x, y, x + width - 1, y + height - 1);
		}

		/** The state of the whole region and its ring. */
		int whole() {
			return state(x - 1, y - 1, x + width, y + height);
		}

		private int sum(int[] table, int i0, int j0, int i1, int j1) {
			return table[(j1 + 1) * across + i1 + 1] - table[j0 * across + i1 + 1] - table[(j1 + 1) * across + i0] + table[j0 * across + i0];
		}
	}

	/**
	 * Writes one region's micromap for one variant, of {@code level}, into {@code data} at {@code offset}: each
	 * micro-triangle, laid on the region by the variant's corners, classed by the texels under its bounding box grown by
	 * {@code reach}.
	 */
	static void classify(Texels texels, int variant, int level, float reach, ByteBuffer data, int offset) {
		int[] corner = VARIANT_CORNERS[variant];
		double[] cx = new double[3], cy = new double[3];
		for (int k = 0; k < 3; k++) {
			cx[k] = texels.x + (corner[k] & 1) * texels.width;
			cy[k] = texels.y + (corner[k] >> 1) * texels.height;
		}
		int steps = 1 << level;
		double ux = (cx[1] - cx[0]) / steps, uy = (cy[1] - cy[0]) / steps, vx = (cx[2] - cx[0]) / steps, vy = (cy[2] - cy[0]) / steps;
		for (int i = 0; i < bytesOf(level); i++)
			data.put(offset + i, (byte) 0);
		for (int v = 0; v < steps; v++)
			for (int u = 0; u + v < steps; u++)
				for (int flip = 0; flip < 2; flip++) {
					boolean inverted = flip == 1;
					if (inverted && u + v > steps - 2)
						continue;
					// (its three corners on the grid: upright (u, v), (u + 1, v), (u, v + 1); upside down (u + 1, v), (u, v + 1), (u + 1, v + 1))
					double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
					for (int k = 0; k < 3; k++) {
						int a = u + (inverted ? (k == 1 ? 0 : 1) : (k == 1 ? 1 : 0)), b = v + (inverted ? (k == 0 ? 0 : 1) : (k == 2 ? 1 : 0));
						double px = cx[0] + a * ux + b * vx, py = cy[0] + a * uy + b * vy;
						minX = Math.min(minX, px);
						maxX = Math.max(maxX, px);
						minY = Math.min(minY, py);
						maxY = Math.max(maxY, py);
					}
					int state = texels.state((int) Math.floor(minX - reach), (int) Math.floor(minY - reach), (int) Math.floor(maxX + reach), (int) Math.floor(maxY + reach));
					int index = microIndex(u, v, inverted, level);
					int at = offset + (index >> 2);
					data.put(at, (byte) (data.get(at) | state << (index & 3) * 2));
				}
	}

	/**
	 * What is to be built for one atlas: every micromap, all of {@code level}, in {@code data} one after another (the
	 * three constants first, then {@link #VARIANTS} for each region that needs them), and the table the card looks a
	 * triangle's region up in: {@code slots} pairs of words (a region's key plus one, 0 for an empty slot, and its record's
	 * number), then each region's record ({@link #RECORD_WORDS}: x, y, width, height, and its first micromap or the
	 * constant all of it is).
	 */
	record Plan(int level, int micromaps, ByteBuffer data, int[] table, int slots, int shift, int probes, int atlasWidth, int atlasHeight, float tolerance,
		int regions, int regionsMapped) {
		/** Lets go of the data's memory. */
		void free() {
			MemoryUtil.memFree(data);
		}
	}

	/**
	 * Plans the micromaps of an atlas: for each of its regions ({@code rects}: x, y, width, height, four ints each),
	 * whether all of it is solid or clear (a constant), whether only its neighbours' texels round it differ (the constant
	 * unknown all over: {@link #RING_ONLY}), or which micromaps it has. The level is the finest that makes the
	 * commonest region's micro-triangles {@link #EXTRA_LEVELS} finer than its texels, no finer than {@code mostLevel}, and
	 * coarser while the data would be more than {@link #MOST_BYTES}.
	 *
	 * @return the plan, its data in memory of its own (free it); null if there is nothing to plan
	 */
	static Plan plan(ByteBuffer pixels, int atlasWidth, int atlasHeight, int[] rects, int mostLevel) {
		// (an atlas so large that a corner may lie a texel away is not planned: the classing reads a ring of one texel)
		if (rects == null || mostLevel <= 0 || atlasWidth <= 1 || atlasHeight <= 1 || atlasWidth > 65535 || atlasHeight > 65535 || reach(atlasWidth, atlasHeight) >= 1)
			return null;
		int count = rects.length / 4;
		// (regions that lie within the atlas, each once by its corner)
		int[] kept = new int[count];
		int keptCount = 0;
		java.util.HashSet<Integer> corners = new java.util.HashSet<>();
		for (int r = 0; r < count; r++) {
			int x = rects[r * 4], y = rects[r * 4 + 1], w = rects[r * 4 + 2], h = rects[r * 4 + 3];
			if (w <= 0 || h <= 0 || x < 0 || y < 0 || x + w > atlasWidth || y + h > atlasHeight || !corners.add(x | y << 16))
				continue;
			kept[keptCount++] = r;
		}
		if (keptCount == 0)
			return null;
		float tolerance = tolerance(atlasWidth, atlasHeight), reach = reach(atlasWidth, atlasHeight);
		Texels[] texels = new Texels[keptCount];
		int[] whole = new int[keptCount];
		int[] sides = new int[17];
		IntStream.range(0, keptCount).parallel().forEach(k -> {
			int r = kept[k];
			texels[k] = new Texels(pixels, atlasWidth, atlasHeight, rects[r * 4], rects[r * 4 + 1], rects[r * 4 + 2], rects[r * 4 + 3]);
			whole[k] = texels[k].whole();
			if (whole[k] != OPAQUE && whole[k] != TRANSPARENT) {
				int own = texels[k].own();
				if (own == OPAQUE || own == TRANSPARENT)
					whole[k] = RING_ONLY;
			}
		});
		int mixed = 0;
		for (int k = 0; k < keptCount; k++)
			if (whole[k] != OPAQUE && whole[k] != TRANSPARENT && whole[k] != RING_ONLY) {
				mixed++;
				sides[Math.min(16, ceilLog2(Math.max(texels[k].width, texels[k].height)))]++;
			}
		int common = 4;
		for (int s = 0; s <= 16; s++)
			if (sides[s] > sides[common])
				common = s;
		int level = Math.max(1, Math.min(mostLevel, common + EXTRA_LEVELS));
		while (level > 1 && (CONSTANTS + (long) mixed * VARIANTS) * bytesOf(level) > MOST_BYTES)
			level--;
		if (RayScene.DBG.contains("level3")) level = Math.min(level, 3);
		int room = (int) Math.min(mixed, (MOST_BYTES / bytesOf(level) - CONSTANTS) / VARIANTS);

		int slots = 16;
		while (slots < keptCount * 2)
			slots <<= 1;
		int[] slotOf;
		int probes;
		while (true) {
			slotOf = new int[keptCount];
			probes = place(texels, keptCount, slots, slotOf);
			if (probes <= MOST_PROBES)
				break;
			slots <<= 1;
		}
		int shift = 32 - Integer.numberOfTrailingZeros(slots);
		int[] table = new int[slots * 2 + keptCount * RECORD_WORDS];
		int[] first = new int[keptCount];
		int micromaps = CONSTANTS, mapped = 0;
		for (int k = 0; k < keptCount; k++) {
			if (whole[k] == OPAQUE)
				first[k] = ALL_OPAQUE;
			else if (whole[k] == TRANSPARENT)
				first[k] = ALL_TRANSPARENT;
			else if (whole[k] == RING_ONLY)
				first[k] = ALL_UNKNOWN;
			else if (mapped < room) {
				first[k] = micromaps;
				micromaps += VARIANTS;
				mapped++;
			} else {
				first[k] = ALL_UNKNOWN;
			}
		}
		int bytes = bytesOf(level);
		ByteBuffer data = MemoryUtil.memCalloc(micromaps * bytes);
		int unknownState = UNKNOWN_OPAQUE * 0x55;
		for (int i = 0; i < bytes; i++) {
			data.put(ALL_UNKNOWN * bytes + i, (byte) unknownState);
			data.put(ALL_OPAQUE * bytes + i, (byte) (OPAQUE * 0x55));
			data.put(ALL_TRANSPARENT * bytes + i, (byte) 0);
		}
		int finalLevel = level;
		IntStream.range(0, keptCount).parallel().forEach(k -> {
			if (first[k] >= CONSTANTS)
				for (int variant = 0; variant < VARIANTS; variant++)
					classify(texels[k], variant, finalLevel, reach, data, (first[k] + variant) * bytes);
		});
		if (RayScene.DBG.contains("samedata"))
			for (int m = CONSTANTS + VARIANTS; m < micromaps; m++)
				for (int i = 0; i < bytes; i++)
					data.put(m * bytes + i, data.get((CONSTANTS + (m - CONSTANTS) % VARIANTS) * bytes + i));
		if (RayScene.DBG.contains("no2"))
			for (int i = 0; i < data.capacity(); i++) {
				int b = data.get(i) & 0xFF, o = 0;
				for (int q = 0; q < 4; q++) { int st = b >> q * 2 & 3; o |= (st == 2 ? 3 : st) << q * 2; }
				data.put(i, (byte) o);
			}
		for (int k = 0; k < keptCount; k++) {
			Texels t = texels[k];
			int key = t.x | t.y << 16;
			table[slotOf[k] * 2] = key + 1;
			table[slotOf[k] * 2 + 1] = k;
			int at = slots * 2 + k * RECORD_WORDS;
			table[at] = t.x;
			table[at + 1] = t.y;
			table[at + 2] = t.width;
			table[at + 3] = t.height;
			table[at + 4] = first[k];
		}
		return new Plan(level, micromaps, data, table, slots, shift, probes, atlasWidth, atlasHeight, tolerance, keptCount, mapped);
	}

	/** Gives each region a slot of the table, by linear probing from where its key hashes to; how many probes the farthest took. */
	private static int place(Texels[] texels, int count, int slots, int[] slotOf) {
		boolean[] taken = new boolean[slots];
		int shift = 32 - Integer.numberOfTrailingZeros(slots), most = 0;
		for (int k = 0; k < count; k++) {
			int slot = hash(texels[k].x | texels[k].y << 16, shift), probes = 1;
			while (taken[slot]) {
				slot = slot + 1 & slots - 1;
				probes++;
			}
			taken[slot] = true;
			slotOf[k] = slot;
			most = Math.max(most, probes);
		}
		return most;
	}

	/** Where a region's key (its x, and its y from bit 16) hashes to in a table of 2^(32 - shift) slots. */
	static int hash(int key, int shift) {
		return (key * 0x9E3779B1) >>> shift;
	}

	private static int ceilLog2(int value) {
		return value <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(value - 1);
	}

	/**
	 * Which micromap a triangle of a structure's quads with holes uses (vk/micromap_indices.comp, step for step): the
	 * unknown one for a quad that belongs to a light, a fluid's, the game's glass, or one not laid on one region by its
	 * corners; else its region's for the way it lies on it, or the constant all of the region is.
	 *
	 * @param words    the quads' vertices, five words each (mesh.TerrainVertex), from the first quad with holes
	 * @param triangle the triangle's number among them: quad triangle / 2, corners 0 1 2 or 0 2 3
	 */
	static int triangleIndex(int[] words, int triangle, int[] table, int shift, int probes, int atlasWidth, int atlasHeight, float tolerance) {
		int first = (triangle >>> 1) * 4;
		int lit = words[first * WORDS + 4], flags = lit >>> 24, block = lit & 0xFF, sky = lit >>> 8 & 0xFF;
		int material = words[first * WORDS + 1] >>> 16;
		// (a light's own quad, which the sun's rays pass (the shader's marksOf); a fluid's, lava's among them, which a
		// lamp's rays pass; the game's glass, clear where it is a face of glass: the shader is asked all over them)
		if ((flags & 1) != 0 && block >= 208 && block > sky || (flags & 8) != 0 || (material & 0xFFF0) == 16)
			return ALL_UNKNOWN;
		int[] corner = (triangle & 1) == 0 ? new int[] {0, 1, 2} : new int[] {0, 2, 3};
		float[] px = new float[3], py = new float[3];
		for (int i = 0; i < 3; i++) {
			int uv = words[(first + corner[i]) * WORDS + 2];
			px[i] = (float) (uv & 0xFFFF) / 65535f * atlasWidth;
			py[i] = (float) (uv >>> 16) / 65535f * atlasHeight;
		}
		float lowX = Math.min(px[0], Math.min(px[1], px[2])), lowY = Math.min(py[0], Math.min(py[1], py[2]));
		float highX = Math.max(px[0], Math.max(px[1], px[2])), highY = Math.max(py[0], Math.max(py[1], py[2]));
		int fromX = (int) Math.floor(lowX + 0.5f), fromY = (int) Math.floor(lowY + 0.5f), toX = (int) Math.floor(highX + 0.5f), toY = (int) Math.floor(highY + 0.5f);
		if (toX <= fromX || toY <= fromY)
			return ALL_UNKNOWN;
		int slots = 1 << 32 - shift;
		int key = fromX | fromY << 16, slot = hash(key, shift), record = -1;
		for (int k = 0; k < probes; k++) {
			int held = table[slot * 2];
			if (held == 0)
				break;
			if (held == key + 1) {
				record = table[slot * 2 + 1];
				break;
			}
			slot = slot + 1 & slots - 1;
		}
		if (record < 0)
			return ALL_UNKNOWN;
		int at = slots * 2 + record * RECORD_WORDS;
		if (table[at + 2] != toX - fromX || table[at + 3] != toY - fromY)
			return ALL_UNKNOWN;
		int[] ids = new int[3];
		for (int i = 0; i < 3; i++) {
			int cx = Math.abs(px[i] - fromX) <= tolerance ? 0 : Math.abs(px[i] - toX) <= tolerance ? 1 : 2;
			int cy = Math.abs(py[i] - fromY) <= tolerance ? 0 : Math.abs(py[i] - toY) <= tolerance ? 1 : 2;
			if (cx == 2 || cy == 2)
				return ALL_UNKNOWN;
			ids[i] = cx | cy << 1;
		}
		int variant = VARIANT[ids[0] * 16 + ids[1] * 4 + ids[2]];
		if (variant < 0)
			return ALL_UNKNOWN;
		int base = table[at + 4];
		return base < CONSTANTS ? base : base + variant;
	}

	/** The micromap indices' shader (vk/micromap_indices.comp) as it is compiled: with the variants' table and the constants filled in. */
	static String indexShaderSource() {
		StringBuilder variants = new StringBuilder();
		for (int i = 0; i < 64; i++)
			variants.append(i == 0 ? "" : i % 16 == 0 ? ",\n\t" : ", ").append(VARIANT[i]);
		return VulkanShaderFiles.read("micromap_indices.comp").replace("%VARIANTS%", variants).replace("%ALL_UNKNOWN%", Integer.toString(ALL_UNKNOWN))
			.replace("%CONSTANTS%", Integer.toString(CONSTANTS)).replace("%RECORD_WORDS%", Integer.toString(RECORD_WORDS)).replace("written.index[triangle] = uint(indexOf(triangle));", RayScene.DBG.contains("spread") ? "int got = indexOf(triangle); written.index[triangle] = uint(got >= CONSTANTS ? (got - CONSTANTS) % 16 + CONSTANTS + 16 * (((got - CONSTANTS) / 16) % 2) * " + RayScene.DBG.replaceAll(".*spread([0-9]+).*", "$1") + " : got);" : RayScene.DBG.contains("mod") ? "int got = indexOf(triangle); written.index[triangle] = uint(got >= CONSTANTS ? (got - CONSTANTS) % (16 * " + RayScene.DBG.replaceAll(".*mod([0-9]+).*", "$1") + ") + CONSTANTS : got);" : RayScene.DBG.contains("shift") ? "int got = indexOf(triangle); written.index[triangle] = uint(got >= CONSTANTS ? (got - CONSTANTS) % 16 + CONSTANTS + 16 * " + RayScene.DBG.replaceAll(".*shift([0-9]+).*", "$1") + " : got);" : RayScene.DBG.contains("cap") ? "int got = indexOf(triangle); written.index[triangle] = uint(got >= " + RayScene.DBG.replaceAll(".*cap([0-9]+).*", "$1") + " ? 0 : got);" : RayScene.DBG.contains("constonly") ? "int got = indexOf(triangle); written.index[triangle] = uint(got >= CONSTANTS ? 0 : got);" : RayScene.DBG.contains("unknownonly") ? "int got = indexOf(triangle); written.index[triangle] = 0u;" : "written.index[triangle] = uint(indexOf(triangle));");
	}

	/** The push constants of the indices' shader: three addresses, the triangles, the table's shift, the atlas's size, the tolerance, the probes. */
	static final int INDEX_PUSH_BYTES = 48;
}
