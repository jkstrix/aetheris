package com.comedymonkey.aetheris.gfx.vk;

import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.EDGE;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.NEAR_REACH;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.NEAR_SIZE;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.PACKING;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.TIE;
import static com.comedymonkey.aetheris.gfx.vk.LampKeeping.WINDOW;

/**
 * The lamps' keeping's arithmetic as its shaders have it (shaders/vk/traced_light_lamps.glsl and lamps_kept.comp, with
 * LampKeeping's numbers put in), restated in Java: which face of a lamp's picture a way is on, how far a ray goes before
 * it leaves the sphere, which blocks a quad marks, the walk that proves a stretch clear, the hashes of what lies near a
 * lamp, and a section's place in the window. The tests play it against rays (LampKeepingModelTest and the rest); the
 * keeping itself takes a section's place and a lamp's place from here, so that the CPU and the shaders reckon alike.
 * Plain Java, no Vulkan.
 */
final class LampArithmetic {
	private LampArithmetic() {
	}

	/** Which face of a lamp's picture a way is on: twice the axis it is most along, and 1 more for the way down that axis. */
	static int faceOf(float x, float y, float z) {
		float ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
		int axis = ax >= ay && ax >= az ? 0 : ay >= az ? 1 : 2;
		float along = axis == 0 ? x : axis == 1 ? y : z;
		return axis * 2 + (along >= 0 ? 0 : 1);
	}

	/** Where on its face a way is: the two other axes' parts over the face's own, in their order after it, -1 to 1. */
	static float[] acrossOf(float x, float y, float z) {
		float[] way = {x, y, z};
		int axis = faceOf(x, y, z) / 2;
		float size = Math.abs(way[axis]);
		return new float[] {way[(axis + 1) % 3] / size, way[(axis + 2) % 3] / size};
	}

	/** The way a texel's middle looks (makeNear), made to length 1. */
	static float[] wayOf(int face, int texelX, int texelY) {
		int axis = face / 2;
		float s = (texelX + 0.5f) / NEAR_SIZE * 2 - 1, t = (texelY + 0.5f) / NEAR_SIZE * 2 - 1;
		float[] way = new float[3];
		way[axis] = (face & 1) == 0 ? 1 : -1;
		way[(axis + 1) % 3] = s;
		way[(axis + 2) % 3] = t;
		float length = (float) Math.sqrt(way[0] * way[0] + way[1] * way[1] + way[2] * way[2]);
		for (int k = 0; k < 3; k++)
			way[k] /= length;
		return way;
	}

	/** How far along a ray from {@code from} going {@code way} (length 1) it leaves the sphere round {@code centre} (nearEnd). */
	static float nearEnd(float[] from, float[] way, float[] centre) {
		float ox = from[0] - centre[0], oy = from[1] - centre[1], oz = from[2] - centre[2];
		float along = way[0] * ox + way[1] * oy + way[2] * oz;
		return -along + (float) Math.sqrt(Math.max(along * along - (ox * ox + oy * oy + oz * oz) + NEAR_REACH * NEAR_REACH, 0));
	}

	/** Places a quad marks, as markQuad does. */
	interface BlockMarks {
		void mark(int x, int y, int z);
	}

	/**
	 * Marks the blocks a quad touches as the keeping shader does (markQuad): its corners in blocks, the least and most block
	 * it may mark (inclusive).
	 */
	static void markQuad(float[][] corners, int[] least, int[] most, BlockMarks marks) {
		float[] low = new float[3], high = new float[3], middle = new float[3], thick = new float[3];
		for (int a = 0; a < 3; a++) {
			low[a] = Math.min(Math.min(corners[0][a], corners[1][a]), Math.min(corners[2][a], corners[3][a]));
			high[a] = Math.max(Math.max(corners[0][a], corners[1][a]), Math.max(corners[2][a], corners[3][a]));
			middle[a] = (low[a] + high[a]) * 0.5f;
			thick[a] = high[a] - low[a];
			low[a] = Math.min(low[a] + PACKING, middle[a]);
			high[a] = Math.max(high[a] - PACKING, middle[a]);
		}
		float[] e1 = new float[3], e2 = new float[3];
		for (int a = 0; a < 3; a++) {
			e1[a] = corners[1][a] - corners[0][a];
			e2[a] = corners[2][a] - corners[0][a];
		}
		float[] normal = {e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0]};
		float size = (float) Math.sqrt(normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2]);
		if (size > 1.0e-10f) {
			for (int a = 0; a < 3; a++) {
				float n = normal[a] / size;
				if (Math.abs(n) > 0.9999f && thick[a] < 0.001f) {
					float behind = middle[a] - Math.signum(n) * EDGE;
					low[a] = behind;
					high[a] = behind;
				}
			}
		}
		int fromX = Math.max((int) Math.floor(low[0]), least[0]), toX = Math.min((int) Math.floor(high[0]), most[0]);
		int fromY = Math.max((int) Math.floor(low[1]), least[1]), toY = Math.min((int) Math.floor(high[1]), most[1]);
		int fromZ = Math.max((int) Math.floor(low[2]), least[2]), toZ = Math.min((int) Math.floor(high[2]), most[2]);
		for (int z = fromZ; z <= toZ; z++)
			for (int y = fromY; y <= toY; y++)
				for (int x = fromX; x <= toX; x++)
					marks.mark(x, y, z);
	}

	/** What a stretch's walk asks of each block (clearUntil): whether it can be said to hold nothing. */
	interface EmptyBlocks {
		boolean empty(int x, int y, int z);
	}

	/**
	 * Whether a stretch from {@code begin} to {@code end} passes through no block that does not say it is empty, by the
	 * walk clearUntil makes; the window's edge is the caller's to say (as a block not empty).
	 */
	static boolean provenClear(float[] begin, float[] end, EmptyBlocks blocks) {
		return clearUntil(begin, end, blocks) >= 1;
	}

	/**
	 * How far along a stretch nothing can lie, as a share of it, by the walk the ray shader's clearUntil makes: 1 or more
	 * where the whole is clear, else where it comes into the first block that does not say it is empty.
	 */
	static float clearUntil(float[] begin, float[] end, EmptyBlocks blocks) {
		float[] span = new float[3], next = new float[3], delta = new float[3];
		int[] cell = new int[3], last = new int[3], step = new int[3];
		for (int k = 0; k < 3; k++) {
			span[k] = end[k] - begin[k];
			cell[k] = (int) Math.floor(begin[k]);
			last[k] = (int) Math.floor(end[k]);
		}
		float stretch = (float) Math.sqrt(span[0] * span[0] + span[1] * span[1] + span[2] * span[2]);
		for (int k = 0; k < 3; k++) {
			int[] across = new int[3];
			across[k] = 1;
			float b = begin[k] - cell[k], e = end[k] - last[k];
			if (b < TIE && !emptyBeside(blocks, cell, across, -1) || b > 1 - TIE && !emptyBeside(blocks, cell, across, 1))
				return 0;
			if (e < TIE && !emptyBeside(blocks, last, across, -1) || e > 1 - TIE && !emptyBeside(blocks, last, across, 1))
				return 0;
			step[k] = (int) Math.signum(span[k]);
			if (step[k] == 0) {
				next[k] = 2;
				delta[k] = 2;
			} else {
				next[k] = (cell[k] + (step[k] > 0 ? 1 : 0) - begin[k]) / span[k];
				delta[k] = Math.abs(1 / span[k]);
			}
		}
		if (!blocks.empty(cell[0], cell[1], cell[2]))
			return 0;
		for (int guard = 0; guard < 96; guard++) {
			if (cell[0] == last[0] && cell[1] == last[1] && cell[2] == last[2])
				return 2;
			int k = next[0] <= next[1] && next[0] <= next[2] ? 0 : next[1] <= next[2] ? 1 : 2;
			if (next[k] > 1)
				return 2;
			float crossing = next[k];
			int[] tied = new int[3];
			int ties = 0;
			for (int j = 0; j < 3; j++)
				if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
					tied[j] = step[j];
					ties++;
					int[] instead = cell.clone();
					instead[j] += step[j];
					if (!blocks.empty(instead[0], instead[1], instead[2]))
						return crossing;
				}
			if (ties == 2 && !blocks.empty(cell[0] + tied[0], cell[1] + tied[1], cell[2] + tied[2]))
				return crossing;
			cell[k] += step[k];
			next[k] += delta[k];
			if (!blocks.empty(cell[0], cell[1], cell[2]))
				return crossing;
		}
		return 0;
	}

	private static boolean emptyBeside(EmptyBlocks blocks, int[] cell, int[] across, int way) {
		return blocks.empty(cell[0] + across[0] * way, cell[1] + across[1] * way, cell[2] + across[2] * way);
	}

	/** The keeping shader's mixing of a hash's bits (mixed), on 32-bit whole numbers. */
	static int mixed(int x) {
		x ^= x >>> 16;
		x *= 0x7feb352d;
		x ^= x >>> 15;
		x *= 0x846ca68b;
		x ^= x >>> 16;
		return x;
	}

	/** Whether a box comes within {@code reach} of a point (the keeping shader's nearPoint). */
	static boolean nearPoint(float[] low, float[] high, float[] point, float reach) {
		float sum = 0;
		for (int a = 0; a < 3; a++) {
			float off = Math.max(Math.max(low[a] - point[a], point[a] - high[a]), 0);
			sum += off * off;
		}
		return sum < reach * reach;
	}

	/**
	 * A terrain quad's hash for what lies near a lamp (the keeping shader's terrainHash): {@code words} the quad's four
	 * vertices as they are kept, seven words each (mesh.TerrainVertex); {@code kind} 0 solid, 1 with holes, 2 stained glass.
	 */
	static int terrainHash(int[] words, int kind, int sectionX, int sectionY, int sectionZ) {
		int h = mixed(0x9e3779b9 ^ sectionX * 0x85ebca6b ^ sectionY * 0xc2b2ae35 ^ sectionZ * 0x27d4eb2f ^ kind);
		for (int k = 0; k < 4; k++) {
			int at = k * 7;
			h = mixed(h ^ words[at]);
			h = mixed(h ^ (words[at + 1] & (kind == 1 ? 0xFFFFFFFF : 0xFFFF)) * 0x85ebca6b);
			if (kind == 1)
				h = mixed(h ^ words[at + 2] * 0xc2b2ae35);
		}
		if (kind == 1)
			h = mixed(h ^ (words[4] >>> 24));
		return h;
	}

	/** A shape's quad's hash for a lamp (the keeping shader's quadHash): its corners measured from the lamp, to a 64th of a block. */
	static int quadHash(float[][] corners, float[] lamp) {
		int h = 0x9e3779b9;
		for (int k = 0; k < 4; k++) {
			int qx = (int) Math.floor((corners[k][0] - lamp[0]) * 64.0f + 0.5f), qy = (int) Math.floor((corners[k][1] - lamp[1]) * 64.0f + 0.5f),
				qz = (int) Math.floor((corners[k][2] - lamp[2]) * 64.0f + 0.5f);
			h = mixed(h ^ qx);
			h = mixed(h ^ qy * 0x85ebca6b);
			h = mixed(h ^ qz * 0xc2b2ae35);
		}
		return h;
	}

	/**
	 * The lights a Flywheel part's quad marks as having their own moving parts near them (the keeping shader's markQuad for
	 * a job of OWN_MOVER_JOB, LMP19): the bits of the two words OWN_MOVERS, light i's bit i of the 64, for each light given a
	 * reach (lampAt's w above nothing) whose place the quad's corners' box comes within OWN_MOVERS_NEAR of.
	 *
	 * @param lamps each light's place as its picture is known by and its w, four numbers (the shaders' lampAt)
	 */
	static long ownMovers(float[][] corners, float[][] lamps) {
		float[] low = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, high = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
		for (float[] corner : corners)
			for (int a = 0; a < 3; a++) {
				low[a] = Math.min(low[a], corner[a]);
				high[a] = Math.max(high[a], corner[a]);
			}
		long marked = 0;
		for (int i = 0; i < Math.min(lamps.length, LampKeeping.LAMPS); i++)
			if (lamps[i][3] > 0 && nearPoint(low, high, lamps[i], LampKeeping.OWN_MOVERS_NEAR))
				marked |= 1L << i;
		return marked;
	}

	/** Whether light i is marked in the two words OWN_MOVERS (the ray shader's ownMoversOf). */
	static boolean ownMoversOf(int lowWord, int highWord, int i) {
		return ((i < 32 ? lowWord >>> i : highWord >>> (i - 32)) & 1) != 0;
	}

	/** Where a lamp is known to be, to a sixteenth of a block, from the window's first block: where its shapes are hashed from. */
	static float keyPlace(long sixteenths, int origin) {
		return (float) (sixteenths - origin * 16L) / 16;
	}

	/** A section's place in the window: each axis's number modulo WINDOW. */
	static int placeOf(int sectionX, int sectionY, int sectionZ) {
		return (Math.floorMod(sectionX, WINDOW) * WINDOW + Math.floorMod(sectionY, WINDOW)) * WINDOW + Math.floorMod(sectionZ, WINDOW);
	}

	/** A block's bit in its section's 128 numbers (by its place within the section). */
	static int bitOf(int localX, int localY, int localZ) {
		return (localY * 16 + localZ) * 16 + localX;
	}
}
