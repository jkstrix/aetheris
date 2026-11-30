package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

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
 * blocks; the fourth number is not used by the build, and its own shader reads the quad's words from there.
 */
public final class FarRayMesh {
	public static final int VERTEX_BYTES = 8, QUAD_BYTES = 4 * VERTEX_BYTES;
	/** A column's step in the packed x and z, and a block's in the packed y: whole numbers both, so nothing is rounded. */
	public static final int COLUMN_STEP = 1023, Y_STEP = 8;

	/** The outward normal of each face, in FarMesher.FACE_*'s order. */
	private static final int[][] OUTWARD = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

	/** @param vertices the quads, ready to be read from the start; quads how many */
	public record Mesh(ByteBuffer vertices, int quads) {}

	private FarRayMesh() {}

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
		ByteBuffer from = mesh.quads();
		// each kept quad as five words: the four of the quad and its area, sides merged, the rest as they are
		java.util.List<long[]> sides = new java.util.ArrayList<>();
		java.util.List<int[]> others = new java.util.ArrayList<>();
		for (int quad = 0; quad < mesh.count(); quad++) {
			int at = quad * FarMesher.QUAD_BYTES;
			int word0 = from.getInt(at), word1 = from.getInt(at + 4), word2 = from.getInt(at + 8), word3 = from.getInt(at + 12);
			if (!kept(word0, word1, word2))
				continue;
			if (FarQuads.face(word0) >= FarMesher.FACE_EAST)
				sides.add(piece(word0, word1, word2, word3));
			else
				others.add(new int[] {word0, word1, word2, word3});
		}
		merge(sides);
		int count = sides.size() + others.size();
		if (count == 0)
			return null;
		ByteBuffer out = ByteBuffer.allocateDirect(count * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
		int[] corners = new int[12];
		int written = 0;
		for (int[] quad : others)
			write(out, written++, quad[0], quad[1], quad[2], quad[3], corners);
		for (long[] side : sides) {
			boolean alongZ = side[5] == FarMesher.FACE_EAST || side[5] == FarMesher.FACE_WEST;
			long x = alongZ ? side[0] : side[1], z = alongZ ? side[1] : side[0];
			write(out, written++, (int) (x | z << 6 | side[2] + FarTile.Y_BIAS << 12 | side[5] << 25), (int) (side[4] - side[2] << 6 | side[3] - 1), (int) side[6],
				(int) side[7], corners);
		}
		return new Mesh(out, count);
	}

	/**
	 * A piece of side as numbers merging works on: its line (columns, across the face), where it starts along the line and
	 * how far it goes (columns), its bottom and top (blocks), its face, and words 2 and 3 of the quad it came from, and its
	 * area. For a side facing east or west the line is x and it runs along z; facing south or north, the line is z and it
	 * runs along x.
	 */
	private static long[] piece(int word0, int word1, int word2, int word3) {
		int face = FarQuads.face(word0), x = word0 & 63, z = word0 >>> 6 & 63, y = (word0 >>> 12 & 8191) - FarTile.Y_BIAS;
		int along = (word1 & 63) + 1, across = word1 >>> 6 & 8191;
		boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
		return new long[] {alongZ ? x : z, alongZ ? z : x, y, along, y + across, face, word2 & 0xFFFFFFFFL, word3 & 0xFFFFFFFFL, (long) along * across};
	}

	/** Merges pieces of side: those stacked with the same extent along their line, then those side by side with the same heights. */
	private static void merge(java.util.List<long[]> pieces) {
		// [0] line, [1] start along it, [2] bottom, [3] length along it, [4] top, [5] face; [8] the largest piece's area
		for (int pass = 0; pass < 2; pass++) {
			pieces.sort(java.util.Comparator.<long[]>comparingLong(p -> p[5]).thenComparingLong(p -> p[0]).thenComparingLong(p -> p[1]).thenComparingLong(p -> p[3])
				.thenComparingLong(p -> p[2]));
			join(pieces, true);
			pieces.sort(java.util.Comparator.<long[]>comparingLong(p -> p[5]).thenComparingLong(p -> p[0]).thenComparingLong(p -> p[2]).thenComparingLong(p -> p[4])
				.thenComparingLong(p -> p[1]));
			join(pieces, false);
		}
	}

	/** Joins neighbours in the list's order: one on top of the other ({@code upwards}), or one after the other along the line. */
	private static void join(java.util.List<long[]> pieces, boolean upwards) {
		java.util.List<long[]> joined = new java.util.ArrayList<>(pieces.size());
		long[] open = null;
		for (long[] next : pieces) {
			boolean same = open != null && open[5] == next[5] && open[0] == next[0];
			boolean fits = same && (upwards ? open[1] == next[1] && open[3] == next[3] && open[4] == next[2]
				: open[2] == next[2] && open[4] == next[4] && open[1] + open[3] == next[1] && open[3] + next[3] <= FarMesher.COLUMNS);
			if (fits && (upwards ? next[4] - open[2] <= 8191 : true)) {
				if (next[8] > open[8]) {
					open[6] = next[6];
					open[7] = next[7];
					open[8] = next[8];
				}
				if (upwards)
					open[4] = next[4];
				else
					open[3] += next[3];
				continue;
			}
			if (open != null)
				joined.add(open);
			open = next.clone();
		}
		if (open != null)
			joined.add(open);
		pieces.clear();
		pieces.addAll(joined);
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
		int[] data = {colour & 0xFFFF, colour >>> 16 | FarQuads.materialFlags(word2) << 8, (word3 & 15) | (word3 >>> 4 & 15) << 4 | FarQuads.emission(word3) << 8 | face << 12,
			0};
		for (int corner = 0; corner < 4; corner++) {
			int to = written * QUAD_BYTES + corner * VERTEX_BYTES;
			out.putShort(to, (short) (corners[corner * 3] * COLUMN_STEP));
			out.putShort(to + 2, (short) ((Math.min(Math.max(corners[corner * 3 + 1], -FarTile.Y_BIAS), FarTile.Y_BIAS - 1) + FarTile.Y_BIAS) * Y_STEP));
			out.putShort(to + 4, (short) (corners[corner * 3 + 2] * COLUMN_STEP));
			out.putShort(to + 6, (short) data[corner]);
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
