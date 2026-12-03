package com.comedymonkey.aetheris.mesh;

import java.nio.ByteBuffer;

/**
 * The way each quad of a solid mesh faces, by which the mesher groups them, so that the culling shader can leave out the
 * groups that face away from the camera (review TR6; cull/sections.comp). The rasteriser drops a triangle that faces away
 * after the vertex shader has run for it; left out of the draw, its vertices are never shaded at all.
 * <p>
 * A quad is in the group of one of the six directions along the axes when all four of its corners lie in one plane square
 * to that axis (as stored, so exactly as the GPU has them) and both of its triangles, wound as they are drawn (corners 0,
 * 1, 2 and 2, 3, 0: terrain.TerrainRenderer's quad indices), face that way. The rasteriser decides which way a triangle
 * faces by its winding (front faces wound counter-clockwise on the screen, back faces dropped: gfx.gl46.Gl46Device), which
 * is the way its cross product (corner 1 less corner 0, by corner 2 less corner 0) points, and not by the normal the quad
 * carries. Such a quad faces the camera only while the camera is on that side of its plane. Every other quad is in the
 * group {@link #OTHER}, which is always drawn: quads at a slant (plants, models), quads whose two triangles disagree, and
 * quads with no area. A quad meant to be seen from both sides is two quads, one each way, each in its own group.
 * <p>
 * The groups go in the order of their numbers, which is chosen so that the groups facing the camera tend to lie side by
 * side and be drawn by one command: the three facing the positive ends of the axes, the others, and the three facing the
 * negative ends, in the reverse order.
 */
public final class QuadGroups {
	public static final int PLUS_X = 0, PLUS_Y = 1, PLUS_Z = 2, OTHER = 3, MINUS_Z = 4, MINUS_Y = 5, MINUS_X = 6;
	/** How many groups there are. */
	public static final int COUNT = 7;
	/**
	 * How many numbers {@link #ends} gives: where each of the first six groups of the quads drawn without discard ends;
	 * where the quads drawn with it begin to be grouped (after the End portal's surface, which is not grouped); and where
	 * each of the first six groups of those ends.
	 */
	public static final int ENDS = 2 * (COUNT - 1) + 1;

	private QuadGroups() {}

	/** The group of the quad whose first vertex is at byte {@code at}. (Run for every quad meshed, so it makes nothing.) */
	public static int of(ByteBuffer quads, int at) {
		int stride = TerrainVertex.BYTES;
		long x0 = quads.getShort(at) & 0xFFFF, y0 = quads.getShort(at + 2) & 0xFFFF, z0 = quads.getShort(at + 4) & 0xFFFF;
		long x1 = quads.getShort(at + stride) & 0xFFFF, y1 = quads.getShort(at + stride + 2) & 0xFFFF, z1 = quads.getShort(at + stride + 4) & 0xFFFF;
		long x2 = quads.getShort(at + 2 * stride) & 0xFFFF, y2 = quads.getShort(at + 2 * stride + 2) & 0xFFFF, z2 = quads.getShort(at + 2 * stride + 4) & 0xFFFF;
		long x3 = quads.getShort(at + 3 * stride) & 0xFFFF, y3 = quads.getShort(at + 3 * stride + 2) & 0xFFFF, z3 = quads.getShort(at + 3 * stride + 4) & 0xFFFF;
		// the component along the axis the quad is square to of each triangle's cross product, (b less a) by (c less a),
		// for the triangles 0, 1, 2 and 2, 3, 0
		long first, second;
		int plus, minus;
		if (x0 == x1 && x0 == x2 && x0 == x3) {
			first = (y1 - y0) * (z2 - z0) - (z1 - z0) * (y2 - y0);
			second = (y3 - y2) * (z0 - z2) - (z3 - z2) * (y0 - y2);
			plus = PLUS_X;
			minus = MINUS_X;
		} else if (y0 == y1 && y0 == y2 && y0 == y3) {
			first = (z1 - z0) * (x2 - x0) - (x1 - x0) * (z2 - z0);
			second = (z3 - z2) * (x0 - x2) - (x3 - x2) * (z0 - z2);
			plus = PLUS_Y;
			minus = MINUS_Y;
		} else if (z0 == z1 && z0 == z2 && z0 == z3) {
			first = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
			second = (x3 - x2) * (y0 - y2) - (y3 - y2) * (x0 - x2);
			plus = PLUS_Z;
			minus = MINUS_Z;
		} else {
			return OTHER;
		}
		// (a triangle with no area draws nothing, and does not count either way)
		if (first >= 0 && second >= 0 && (first > 0 || second > 0))
			return plus;
		if (first <= 0 && second <= 0 && (first < 0 || second < 0))
			return minus;
		return OTHER;
	}

	/**
	 * Where the groups of a solid mesh end, in quads from its first, for the section table (terrain.SectionTable): the
	 * ends of the first six groups of the quads drawn without discard (the seventh ends at the first quad drawn with it,
	 * mesh.SectionMesh.opaquePlainVertices), where the quads drawn with discard begin to be grouped (before that is the End
	 * portal's surface, drawn always; it is where the quads with holes begin, SectionMesh.opaqueSolidVertices), and the ends
	 * of the first six groups of those (the seventh ends at the mesh's end).
	 * <p>
	 * The mesher puts the quads in that order ({@link QuadWriter#takeCutoutLast}). A mesh made otherwise is still told
	 * truly: a run of quads whose groups are not in order is given as all in {@link #OTHER}, which is always drawn.
	 */
	public static int[] ends(ByteBuffer quads, int quadCount) {
		int plain = 0, solid;
		int quadBytes = TerrainVertex.QUAD_VERTEX_BYTES;
		while (plain < quadCount && !TerrainVertex.quadMayDiscard(quads, plain * quadBytes))
			plain++;
		solid = plain;
		while (solid < quadCount && (quads.get(solid * quadBytes + 19) & TerrainVertex.FLAG_CUTOUT) == 0)
			solid++;
		int[] ends = new int[ENDS];
		group(quads, 0, plain, ends, 0);
		ends[COUNT - 1] = solid;
		group(quads, solid, quadCount, ends, COUNT);
		return ends;
	}

	/** Writes the ends of the first six groups of the quads from {@code from} to {@code to} into {@code ends} at {@code at}. */
	private static void group(ByteBuffer quads, int from, int to, int[] ends, int at) {
		int quadBytes = TerrainVertex.QUAD_VERTEX_BYTES, last = 0;
		for (int quad = from; quad < to; quad++) {
			int group = of(quads, quad * quadBytes);
			if (group < last) {
				// not in order: all of them in the group drawn always
				for (int g = 0; g < COUNT - 1; g++)
					ends[at + g] = g < OTHER ? from : to;
				return;
			}
			// every group before this quad's, and not yet ended, ends here
			for (int g = last; g < group; g++)
				ends[at + g] = quad;
			last = group;
		}
		for (int g = last; g < COUNT - 1; g++)
			ends[at + g] = to;
	}
}
