package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import com.comedymonkey.aetheris.far.FarTile;

/**
 * A patch of far terrain as the ray tracer holds it (terrain.SunTracer.farStored; docs/phases/14-far-terrain-in-the-ray-scene.md):
 * the patch's own quads, as drawn, less those no ray needs.
 * <p>
 * <b>Which quads.</b> Rays into far terrain are sent with back faces passed by: a ray meets a face only from the side it
 * faces. So a ray going up (towards the sun or the moon, or mirrored off water) can enter a box of far terrain only by an
 * underside or by a side that faces it, and never by a top; and a ray that begins inside a box, as one from finer ground
 * under the coarser copy of a level of detail may, leaves it unhindered. Tops are therefore left out, which is two fifths of
 * a patch's quads. So are the curtains (drawn only along a cut the game's own terrain makes, which rays do not see) and
 * water, which the game's own water is not, either: neither stops the sun. What is kept is the undersides and the four
 * sides.
 * <p>
 * <b>Vertices.</b> Eight bytes, four to a quad, in the order far/quad.glsl goes round a quad and wound as the game winds
 * its faces (the triangles 0 1 2 and 0 2 3, whose (v1 - v0) x (v2 - v0) points out of the box), so that the tracer counts
 * them as it counts the terrain's:
 * <pre>
 * 0  u16 x   columns within the patch, times {@link #COLUMN_STEP} (0 to 64)
 * 2  u16 y   blocks of the world plus FarTile.Y_BIAS, times {@link #Y_STEP}
 * 4  u16 z   as x
 * 6  u16     what the quad says of itself, spread over its four corners:
 *            corner 0: the colour's low sixteen bits; corner 1: its high eight, and the material's flags above them;
 *            corner 2: sky light (4 bits), block light (4), light given off (4), the face (3); corner 3: nothing
 * </pre>
 * The tracer reads x, y and z as R16G16B16A16_UNORM, and places a patch with a transform that scales them back into
 * blocks; the fourth number is not used by the build.
 * <p>
 * <b>Records.</b> Once a patch's structure is built nothing reads its corners' places: the tracer keeps only a record of
 * {@link #RECORD_BYTES} a quad beside the structure, the fourth numbers of its four corners in order, sixteen bits each
 * (corner 0's lowest), which its shader reads (farMeet, farPassedBy), and lets the vertices go (review RT-A7).
 */
public final class FarRayMesh {
	public static final int VERTEX_BYTES = 8, QUAD_BYTES = 4 * VERTEX_BYTES;
	/** A quad's record: what the quad says of itself, the fourth number of each of its corners (records). */
	public static final int RECORD_BYTES = 8;
	/** A column's step in the packed x and z, and a block's in the packed y: whole numbers both, so nothing is rounded. */
	public static final int COLUMN_STEP = 1023, Y_STEP = 8;

	/** The outward normal of each face, in FarMesher.FACE_*'s order. */
	private static final int[][] OUTWARD = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

	/** @param vertices the quads, ready to be read from the start; quads how many */
	public record Mesh(ByteBuffer vertices, int quads) {}

	private FarRayMesh() {}

	/**
	 * Writes the records of the first {@code quads} quads of {@code vertices} (as {@link #of} makes them) into {@code into}
	 * from its start, {@link #RECORD_BYTES} a quad: the fourth number of corner 0, 1, 2 and 3, little-endian as the GPU
	 * reads them, so that a record's first word is corners 0 and 1 and its second corners 2 and 3.
	 */
	public static void records(ByteBuffer vertices, int quads, ByteBuffer into) {
		ByteBuffer from = vertices.duplicate().order(ByteOrder.LITTLE_ENDIAN), to = into.duplicate().order(ByteOrder.LITTLE_ENDIAN);
		for (int quad = 0; quad < quads; quad++) {
			int at = quad * QUAD_BYTES + 6;
			to.putShort(quad * RECORD_BYTES, from.getShort(at));
			to.putShort(quad * RECORD_BYTES + 2, from.getShort(at + VERTEX_BYTES));
			to.putShort(quad * RECORD_BYTES + 4, from.getShort(at + 2 * VERTEX_BYTES));
			to.putShort(quad * RECORD_BYTES + 6, from.getShort(at + 3 * VERTEX_BYTES));
		}
	}

	/** Whether a quad of far terrain is one the tracer holds. */
	static boolean kept(int word0, int word1, int word2) {
		int face = FarQuads.face(word0);
		return face != FarMesher.FACE_UP && face <= FarMesher.FACE_NORTH && !FarQuads.curtain(word1)
			&& (FarQuads.materialFlags(word2) & FarTile.MATERIAL_WATER) == 0;
	}

	/**
	 * A patch's quads (FarMesher.mesh) as the tracer holds them; null when none is kept.
	 * <p>
	 * The sides are merged again first. The mesher keeps apart pieces of side that differ in colour or light (a cliff's
	 * grass, earth and stone; the shade under an overhang), which a ray that only asks whether it is stopped does not need:
	 * pieces of one line stacked one on another with the same extent along it become one, and then pieces side by side with
	 * the same heights. A merged piece says of itself what the largest of its pieces said (what a mirrored ray shows).
	 */
	public static Mesh of(FarMesher.Mesh mesh) {
		// Allocates nothing but its result, as FarMesher does (review FAR7): the pieces of side are packed in a scratch of the
		// thread's, sorted as numbers and joined in place. They were an array each, sorted four times through chains of boxed
		// comparators and copied at every join: some gigabytes of garbage in a few seconds of fast flight.
		Scratch s = SCRATCH.get();
		ByteBuffer from = mesh.quads();
		int pieces = 0, others = 0;
		for (int quad = 0; quad < mesh.count(); quad++) {
			int at = quad * FarMesher.QUAD_BYTES;
			int word0 = from.getInt(at), word1 = from.getInt(at + 4), word2 = from.getInt(at + 8);
			if (!kept(word0, word1, word2))
				continue;
			if (FarQuads.face(word0) >= FarMesher.FACE_EAST)
				piece(s, pieces++, word0, word1, word2, from.getInt(at + 12));
			else
				others++;
		}
		pieces = merge(s, pieces);
		int count = pieces + others;
		if (count == 0)
			return null;
		ByteBuffer out = ByteBuffer.allocateDirect(count * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
		int[] corners = s.corners;
		int written = 0;
		// the quads that are not sides as they are, in the mesh's order; then the sides, merged
		for (int quad = 0; quad < mesh.count() && written < others; quad++) {
			int at = quad * FarMesher.QUAD_BYTES;
			int word0 = from.getInt(at), word1 = from.getInt(at + 4), word2 = from.getInt(at + 8);
			if (kept(word0, word1, word2) && FarQuads.face(word0) < FarMesher.FACE_EAST)
				write(out, written++, word0, word1, word2, from.getInt(at + 12), corners);
		}
		int[] p = s.pieces;
		for (int i = 0; i < pieces; i++) {
			int at = i * PIECE;
			int face = p[at + FACE], line = p[at + LINE], start = p[at + START], bottom = p[at + BOTTOM];
			boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
			int x = alongZ ? line : start, z = alongZ ? start : line;
			write(out, written++, x | z << 6 | bottom + FarTile.Y_BIAS << 12 | face << 25, p[at + TOP] - bottom << 6 | p[at + LENGTH] - 1, p[at + WORD2], p[at + WORD3],
				corners);
		}
		return new Mesh(out, count);
	}

	/**
	 * A piece of side as numbers merging works on, {@link #PIECE} ints in the scratch: its line (columns, across the face),
	 * where it starts along the line, its bottom (blocks), how far it goes along the line (columns), its top (blocks), its
	 * face, words 2 and 3 of the quad it came from, and the area of the largest piece it was made from. For a side facing
	 * east or west the line is x and it runs along z; facing south or north, the line is z and it runs along x.
	 */
	private static final int LINE = 0, START = 1, BOTTOM = 2, LENGTH = 3, TOP = 4, FACE = 5, WORD2 = 6, WORD3 = 7, AREA = 8, PIECE = 9;

	/** A thread's working arrays, kept from one patch to the next. */
	private static final class Scratch {
		int[] pieces = new int[PIECE << 12], sorted = new int[PIECE << 12];
		long[] keys = new long[1 << 12], keysSorted = new long[1 << 12];
		int[] order = new int[1 << 12], orderSorted = new int[1 << 12];
		final int[] counts = new int[1 << RADIX];
		final int[] corners = new int[12];

		void room(int pieces) {
			if (pieces * PIECE < this.pieces.length)
				return;
			int size = Math.max(pieces + 1, this.pieces.length / PIECE * 2);
			this.pieces = Arrays.copyOf(this.pieces, size * PIECE);
			sorted = new int[size * PIECE];
			keys = new long[size];
			keysSorted = new long[size];
			order = new int[size];
			orderSorted = new int[size];
		}
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private static void piece(Scratch s, int i, int word0, int word1, int word2, int word3) {
		s.room(i + 1);
		int face = FarQuads.face(word0), x = word0 & 63, z = word0 >>> 6 & 63, y = (word0 >>> 12 & 8191) - FarTile.Y_BIAS;
		int along = (word1 & 63) + 1, across = word1 >>> 6 & 8191;
		boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
		int[] p = s.pieces;
		int at = i * PIECE;
		p[at + LINE] = alongZ ? x : z;
		p[at + START] = alongZ ? z : x;
		p[at + BOTTOM] = y;
		p[at + LENGTH] = along;
		p[at + TOP] = y + across;
		p[at + FACE] = face;
		p[at + WORD2] = word2;
		p[at + WORD3] = word3;
		p[at + AREA] = along * across;
	}

	/**
	 * Merges pieces of side: those stacked with the same extent along their line, then those side by side with the same
	 * heights; twice. Gives how many pieces are left, at the start of the scratch.
	 */
	private static int merge(Scratch s, int pieces) {
		for (int pass = 0; pass < 2; pass++) {
			pieces = join(s, sort(s, pieces, true), true);
			pieces = join(s, sort(s, pieces, false), false);
		}
		return pieces;
	}

	/**
	 * Sorts the pieces for a join: by face, line, start, length and bottom for joining upwards; by face, line, bottom, top
	 * and start for joining along the line. Each is a whole number within its own bits (a piece's line and start are 0 to
	 * 63, its length 1 to 64, its bottom and top at most 8,191 and 16,382 above the lowest block a tile holds), so one
	 * number of 42 bits at most sorts as the five did one after another. Pieces with the same numbers keep their order, as
	 * they did in the list's sort.
	 */
	private static int sort(Scratch s, int pieces, boolean upwards) {
		int[] p = s.pieces;
		long[] keys = s.keys;
		int[] order = s.order;
		for (int i = 0; i < pieces; i++) {
			int at = i * PIECE;
			long face = p[at + FACE], line = p[at + LINE], start = p[at + START], bottom = p[at + BOTTOM] + FarTile.Y_BIAS;
			keys[i] = upwards ? (((face << 6 | line) << 6 | start) << 7 | p[at + LENGTH]) << 13 | bottom
				: (((face << 6 | line) << 13 | bottom) << 14 | p[at + TOP] + FarTile.Y_BIAS) << 6 | start;
			order[i] = i;
		}
		radixSort(s, pieces);
		// the pieces in their new order
		int[] sorted = s.sorted;
		order = s.order;
		for (int i = 0; i < pieces; i++)
			System.arraycopy(p, order[i] * PIECE, sorted, i * PIECE, PIECE);
		s.sorted = p;
		s.pieces = sorted;
		return pieces;
	}

	/** Digits of a sort key, and how many: four of eleven bits hold the 42 of the keys. */
	private static final int RADIX = 11, DIGITS = 4;

	/** Sorts the first {@code n} keys, and the order beside them, least digit first; each pass keeps equal digits in order, so the whole sort does. */
	private static void radixSort(Scratch s, int n) {
		int[] counts = s.counts;
		for (int digit = 0; digit < DIGITS; digit++) {
			long[] keys = s.keys, keysTo = s.keysSorted;
			int[] order = s.order, orderTo = s.orderSorted;
			int shift = digit * RADIX;
			Arrays.fill(counts, 0);
			for (int i = 0; i < n; i++)
				counts[(int) (keys[i] >>> shift) & (1 << RADIX) - 1]++;
			for (int value = 0, sum = 0; value < counts.length; value++) {
				int count = counts[value];
				counts[value] = sum;
				sum += count;
			}
			for (int i = 0; i < n; i++) {
				int to = counts[(int) (keys[i] >>> shift) & (1 << RADIX) - 1]++;
				keysTo[to] = keys[i];
				orderTo[to] = order[i];
			}
			s.keys = keysTo;
			s.keysSorted = keys;
			s.order = orderTo;
			s.orderSorted = order;
		}
	}

	/**
	 * Joins neighbours in their order, in place: one on top of the other ({@code upwards}), or one after the other along the
	 * line. A joined piece says what the largest of its pieces said. Gives how many pieces are left.
	 */
	private static int join(Scratch s, int pieces, boolean upwards) {
		int[] p = s.pieces;
		int open = -1;
		for (int i = 0; i < pieces; i++) {
			int next = i * PIECE;
			if (open >= 0) {
				int o = open * PIECE;
				boolean same = p[o + FACE] == p[next + FACE] && p[o + LINE] == p[next + LINE];
				boolean fits = same && (upwards ? p[o + START] == p[next + START] && p[o + LENGTH] == p[next + LENGTH] && p[o + TOP] == p[next + BOTTOM]
					&& p[next + TOP] - p[o + BOTTOM] <= 8191
					: p[o + BOTTOM] == p[next + BOTTOM] && p[o + TOP] == p[next + TOP] && p[o + START] + p[o + LENGTH] == p[next + START]
						&& p[o + LENGTH] + p[next + LENGTH] <= FarMesher.COLUMNS);
				if (fits) {
					if (p[next + AREA] > p[o + AREA]) {
						p[o + WORD2] = p[next + WORD2];
						p[o + WORD3] = p[next + WORD3];
						p[o + AREA] = p[next + AREA];
					}
					if (upwards)
						p[o + TOP] = p[next + TOP];
					else
						p[o + LENGTH] += p[next + LENGTH];
					continue;
				}
			}
			// (a piece is never written over before it has been read: the pieces kept are never more than those read)
			if (++open != i)
				System.arraycopy(p, next, p, open * PIECE, PIECE);
		}
		return open + 1;
	}

	/** Writes one quad's four corners, wound outwards, with what it says of itself spread over them. */
	private static void write(ByteBuffer out, int written, int word0, int word1, int word2, int word3, int[] corners) {
		int face = FarQuads.face(word0);
		FarQuads.corners(word0, word1, corners);
		// wound outwards: if the corners go round the other way, the second and fourth change places
		if (outward(corners, face) < 0)
			for (int axis = 0; axis < 3; axis++) {
				int kept = corners[3 + axis];
				corners[3 + axis] = corners[9 + axis];
				corners[9 + axis] = kept;
			}
		int colour = word2 & 0xFFFFFF;
		int said = (word3 & 15) | (word3 >>> 4 & 15) << 4 | FarQuads.emission(word3) << 8 | face << 12;
		for (int corner = 0; corner < 4; corner++) {
			int to = written * QUAD_BYTES + corner * VERTEX_BYTES;
			out.putShort(to, (short) (corners[corner * 3] * COLUMN_STEP));
			out.putShort(to + 2, (short) ((Math.min(Math.max(corners[corner * 3 + 1], -FarTile.Y_BIAS), FarTile.Y_BIAS - 1) + FarTile.Y_BIAS) * Y_STEP));
			out.putShort(to + 4, (short) (corners[corner * 3 + 2] * COLUMN_STEP));
			int data = switch (corner) {
				case 0 -> colour & 0xFFFF;
				case 1 -> colour >>> 16 | FarQuads.materialFlags(word2) << 8;
				case 2 -> said;
				default -> 0;
			};
			out.putShort(to + 6, (short) data);
		}
	}

	/** Which way the corners go round, against the face's outward normal: above 0 outwards. */
	static long outward(int[] c, int face) {
		long ax = c[3] - c[0], ay = c[4] - c[1], az = c[5] - c[2], bx = c[6] - c[0], by = c[7] - c[1], bz = c[8] - c[2];
		long nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		int[] out = OUTWARD[face];
		return nx * out[0] + ny * out[1] + nz * out[2];
	}
}
