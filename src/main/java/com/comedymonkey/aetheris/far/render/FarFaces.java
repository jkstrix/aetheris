package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;

import com.comedymonkey.aetheris.far.FarTile;

/**
 * Which of a patch's quads can face the camera, face by face, so that those turned away are not sent at all.
 * <p>
 * The GPU drops a triangle turned away from the camera, but only after its vertices have been worked out and the
 * triangle put together; and from a camera a few blocks over a lake a third and more of far terrain's quads are turned
 * away (tops of hills higher than the eye, the far sides of everything in the patches straight ahead), which the test
 * of a whole patch's faces ({@code FarTerrainRenderer.facesSeen}) cannot leave out. Within one face of a patch,
 * FarMesher writes the quads in the order of their planes: tops and undersides by height (flat faces are merged plane by
 * plane, lowest first), the sides of each way line by line (east and west faces by their column across, south and
 * north by their row). So the quads of a face that can be seen from a place are a run at the start of that face's quads
 * or at its end: a top can be seen only from above its plane, an east face only from east of it, and so on. This keeps,
 * for each face, where each plane's quads begin, and gives the run.
 * <p>
 * The run is kept with a block to spare: a quad whose plane is within a block of the camera's is kept whichever side it
 * is on. That covers water's top, which is drawn a ninth of a block below its plane (far/terrain.vert), and the eye
 * moving a little off the camera's place with view bobbing, which the game folds into its projection. A quad left out is
 * turned away from the eye by more than a block, and the GPU would have dropped it: the picture is the same.
 * <p>
 * Should a face's quads ever not be in the order of their planes, that face is kept whole: nothing is left out of it.
 * <p>
 * <b>Curtains.</b> The mesher writes a patch's curtains face by face (east, west, south, north) and each face's line by
 * line along the chunks' edges. far/terrain.frag shows a curtain's fragment only where the chunk it stands in is far
 * terrain's and the chunk it faces is the game's (where the ground is cut). The table also keeps where each line of
 * curtains begins, so that the renderer sends only the lines along which some chunk is cut so; the rest it would have
 * thrown away fragment by fragment.
 */
public final class FarFaces {
	private FarFaces() {}

	/** How far, in blocks, a plane may be on the wrong side of the camera and its quads still be kept. */
	static final double SPARE = 1;

	/**
	 * The table for a mesh: for each of the six faces, the planes of its quads and where each begins. Made on the meshing
	 * workers.
	 * <p>
	 * Laid out as: eight numbers, where each face's pairs begin in the table (the six faces, then the curtains) and where
	 * the last one's end; one number of bits, the faces whose quads are in the order of their planes (bit 6 the curtains);
	 * then, for each face, pairs of a plane (a top's or an underside's height, a side's column or row within the patch; for
	 * curtains, which way they face and their line: {@link #curtainLine}) and the first of that face's quads on it, counted
	 * from the face's first quad.
	 */
	public static int[] table(FarMesher.Mesh mesh) {
		ByteBuffer quads = mesh.quads();
		int[] starts = mesh.faceStarts();
		int pairs = 0;
		int ordered = 0;
		// first how many planes each face has, and whether they come in order
		for (int face = 0; face <= FarMesher.CURTAINS; face++) {
			int last = Integer.MIN_VALUE, count = 0;
			boolean inOrder = true;
			for (int quad = starts[face]; quad < starts[face + 1]; quad++) {
				int plane = plane(face, quads.getInt(quad * FarMesher.QUAD_BYTES));
				if (plane < last)
					inOrder = false;
				if (plane != last)
					count++;
				last = plane;
			}
			if (inOrder) {
				ordered |= 1 << face;
				pairs += count;
			}
		}
		int[] table = new int[9 + pairs * 2];
		int at = 9;
		for (int face = 0; face <= FarMesher.CURTAINS; face++) {
			table[face] = at;
			if ((ordered >> face & 1) != 0) {
				int last = Integer.MIN_VALUE;
				for (int quad = starts[face]; quad < starts[face + 1]; quad++) {
					int plane = plane(face, quads.getInt(quad * FarMesher.QUAD_BYTES));
					if (plane != last) {
						table[at++] = plane;
						table[at++] = quad - starts[face];
						last = plane;
					}
				}
			}
		}
		table[7] = at;
		table[8] = ordered;
		return table;
	}

	/**
	 * The plane a quad lies in, as its first word says: a top's or underside's height, a side's column or row within its
	 * patch; for a curtain ({@code face} CURTAINS), which way it faces and its line, as {@link #curtainLine} reads them.
	 */
	static int plane(int face, int word0) {
		if (face == FarMesher.CURTAINS) {
			int faces = word0 >>> 25 & 7;
			return (faces - FarMesher.FACE_EAST) * 64 + plane(faces, word0);
		}
		return switch (face) {
			case FarMesher.FACE_UP, FarMesher.FACE_DOWN -> (word0 >>> 12 & 8191) - FarTile.Y_BIAS;
			case FarMesher.FACE_EAST, FarMesher.FACE_WEST -> word0 & 63;
			default -> word0 >>> 6 & 63;
		};
	}

	/**
	 * The run of a face's quads that may face a place: from (in the high half) and to (in the low half), counted from the
	 * face's first quad.
	 *
	 * @param table   the patch's table, or null to keep every face whole
	 * @param count   how many quads the face has
	 * @param originX where the patch's first column is, in blocks of the world, east
	 * @param originZ and south
	 * @param scale   how many blocks wide a column is
	 * @param x       the place (the camera), in blocks of the world
	 */
	public static long front(int[] table, int face, int count, double originX, double originZ, int scale, double x, double y, double z) {
		if (table == null || (table[8] >> face & 1) == 0 || count == 0)
			return count;
		// faces seen from their low side (an underside, a west and a north face) keep a run at the end; the others, at the start
		boolean atEnd = face == FarMesher.FACE_DOWN || face == FarMesher.FACE_WEST || face == FarMesher.FACE_NORTH;
		// the planes are in order, so whether one is kept changes once along them: found by halving
		int low = 0, high = (table[face + 1] - table[face]) / 2;
		while (low < high) {
			int middle = (low + high) >>> 1;
			if (kept(face, table[table[face] + middle * 2], originX, originZ, scale, x, y, z) == atEnd)
				high = middle;
			else
				low = middle + 1;
		}
		// low is now the first plane kept (at the end) or the first not kept (at the start), or the number of planes
		int planes = (table[face + 1] - table[face]) / 2;
		int at = low < planes ? table[table[face] + low * 2 + 1] : count;
		return atEnd ? (long) at << 32 | count : at;
	}

	/** Whether the quads on a plane of a face are kept for a place: they may face it, with the block to spare. */
	private static boolean kept(int face, int key, double originX, double originZ, int scale, double x, double y, double z) {
		return switch (face) {
			case FarMesher.FACE_UP -> key < y + SPARE;
			case FarMesher.FACE_DOWN -> key > y - SPARE;
			case FarMesher.FACE_EAST -> originX + (double) (key + 1) * scale < x + SPARE;
			case FarMesher.FACE_WEST -> originX + (double) key * scale > x - SPARE;
			case FarMesher.FACE_SOUTH -> originZ + (double) (key + 1) * scale < z + SPARE;
			default -> originZ + (double) key * scale > z - SPARE;
		};
	}

	/** How many lines of curtains the table keeps: 0 when there are none, or they are not in order (then all are sent). */
	public static int curtainLines(int[] table) {
		return table == null || (table[8] >> FarMesher.CURTAINS & 1) == 0 ? 0 : (table[FarMesher.CURTAINS + 1] - table[FarMesher.CURTAINS]) / 2;
	}

	/**
	 * A line of curtains: which way they face (FarMesher.FACE_EAST to FACE_NORTH) in the high half, and their line (a column
	 * for east and west, a row for south and north) within the patch in the low.
	 */
	public static int curtainLine(int[] table, int line) {
		int key = table[table[FarMesher.CURTAINS] + line * 2];
		return (FarMesher.FACE_EAST + key / 64) << 16 | key % 64;
	}

	/** The first curtain quad of a line, counted from the patch's first curtain quad. */
	public static int curtainLineStart(int[] table, int line) {
		return table[table[FarMesher.CURTAINS] + line * 2 + 1];
	}

	/** The highest block a mesh's curtains reach, or the lowest there can be when it has none. */
	public static int curtainTop(FarMesher.Mesh mesh) {
		int top = -FarTile.Y_BIAS;
		ByteBuffer quads = mesh.quads();
		for (int quad = mesh.faceStarts()[FarMesher.CURTAINS]; quad < mesh.count(); quad++) {
			int word0 = quads.getInt(quad * FarMesher.QUAD_BYTES), word1 = quads.getInt(quad * FarMesher.QUAD_BYTES + 4);
			top = Math.max(top, (word0 >>> 12 & 8191) - FarTile.Y_BIAS + (word1 >>> 6 & 8191));
		}
		return top;
	}
}
