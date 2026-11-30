package com.comedymonkey.aetheris.far.render;

import com.comedymonkey.aetheris.far.FarTile;

/**
 * Far terrain's quads (FarMesher's sixteen bytes) taken apart on the CPU as far/quad.glsl takes them apart on the GPU:
 * where a quad's four corners are, which way it faces, and what it says of itself. The two must be changed together.
 */
public final class FarQuads {
	private FarQuads() {}

	/** Which face of its box a quad is (FarMesher.FACE_*). */
	public static int face(int word0) {
		return word0 >>> 25 & 7;
	}

	/** Its flags beyond the face's own: a curtain is drawn only where the game's terrain is cut (FarMesher.SIDE_CURTAIN). */
	public static boolean curtain(int word1) {
		return (word1 & FarMesher.SIDE_CURTAIN) != 0;
	}

	/** The material's flags (FarTile.MATERIAL_*). */
	public static int materialFlags(int word2) {
		return word2 >>> 24;
	}

	/** How much light it gives off, 0 to 15. */
	public static int emission(int word3) {
		return word3 >>> 8 & 15;
	}

	/**
	 * The box (least x, y, z, then greatest: columns within the patch and blocks of the world) of a mesh's quads that give
	 * off the strongest light, which far/terrain.frag may draw as lava (the most light there is, and lava's orange); null
	 * if there are none. Curtains among them: they are drawn where the game's terrain is cut.
	 */
	public static int[] hottest(FarMesher.Mesh mesh) {
		int[] box = null, corners = new int[12];
		java.nio.ByteBuffer quads = mesh.quads();
		for (int quad = 0; quad < mesh.count(); quad++) {
			int at = quad * FarMesher.QUAD_BYTES;
			if (emission(quads.getInt(at + 12)) != 15)
				continue;
			corners(quads.getInt(at), quads.getInt(at + 4), corners);
			if (box == null)
				box = new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
			for (int corner = 0; corner < 4; corner++)
				for (int axis = 0; axis < 3; axis++) {
					box[axis] = Math.min(box[axis], corners[corner * 3 + axis]);
					box[axis + 3] = Math.max(box[axis + 3], corners[corner * 3 + axis]);
				}
		}
		return box;
	}

	/**
	 * The quad's four corners, in the order far/quad.glsl's farVertex goes round them ((0, 0), (0, 1), (1, 1), (1, 0) of
	 * the quad), without the fraction of a pixel the drawing grows it by: x and z in columns within the patch (0 to 64), y
	 * in blocks of the world. Into {@code out}, three numbers a corner.
	 */
	public static void corners(int word0, int word1, int[] out) {
		int face = face(word0);
		int x = word0 & 63, z = word0 >>> 6 & 63, y = (word0 >>> 12 & 8191) - FarTile.Y_BIAS;
		int along = (word1 & 63) + 1, across = word1 >>> 6 & 8191;
		for (int corner = 0; corner < 4; corner++) {
			int atX = corner >> 1, atY = (corner + 1) >> 1 & 1;
			int px = x, py = y, pz = z;
			switch (face) {
				case FarMesher.FACE_UP -> {
					px += atX * along;
					pz += atY * across;
				}
				case FarMesher.FACE_DOWN -> {
					px += atY * along;
					pz += atX * across;
				}
				case FarMesher.FACE_EAST -> {
					px += 1;
					py += atY * across;
					pz += atX * along;
				}
				case FarMesher.FACE_WEST -> {
					py += atY * across;
					pz += along - atX * along;
				}
				case FarMesher.FACE_SOUTH -> {
					px += along - atX * along;
					py += atY * across;
					pz += 1;
				}
				default -> {
					px += atX * along;
					py += atY * across;
				}
			}
			out[corner * 3] = px;
			out[corner * 3 + 1] = py;
			out[corner * 3 + 2] = pz;
		}
	}
}
