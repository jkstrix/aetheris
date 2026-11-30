package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Shapes another renderer drew, put together for the ray tracer from where its vertices ended up on the GPU
 * (SunTracer.setParts): what the engine's Flywheel backend writes down while it draws Flywheel's instances into the
 * G-buffer (compat.flywheel.PartCapture). The vertices come back as they were drawn, draw after draw, instance after
 * instance; this makes quads of them again, four corners each, three floats a corner, as the tracer takes them, and says
 * how each quad looks (ShapeLooks) from what each vertex says of itself: the mean of its corners' colours, the most of
 * their light, and which way the quad faces.
 * <p>
 * Plain arithmetic on memory, kept apart so that it can be tested without a graphics card.
 */
public final class CapturedShapes {
	/**
	 * Each vertex as it comes back from the GPU: x, y and z as floats, and a fourth word that says how it looks: red, green
	 * and blue a byte each (its texture's colour there, roughly, times its own), and in the top byte its light, block light
	 * in the low four bits and sky light in the high four (assets/aetheris/flywheel/gbuffer.vert).
	 */
	public static final int VERTEX_BYTES = 16;
	/** Each corner as the tracer takes it: three floats. */
	public static final int CORNER_BYTES = 12;

	/**
	 * One draw as it was written down.
	 *
	 * @param base      the place in the buffer of its first instance's first vertex
	 * @param vertices  how many vertices one instance's mesh has
	 * @param instances how many instances were drawn
	 * @param triangles the mesh's triangles as indices of its vertices, three to a triangle; null for a mesh of quads, four
	 *                  vertices each in order
	 */
	public record Draw(int base, int vertices, int instances, int[] triangles) {}

	private CapturedShapes() {}

	/**
	 * How many quads a draw makes.
	 */
	public static int quadsOf(Draw draw) {
		int perInstance = draw.triangles() == null ? draw.vertices() / 4 : draw.triangles().length / 3;
		return perInstance * draw.instances();
	}

	/**
	 * Puts the quads of the draws into {@code corners}, from its start, up to {@code mostQuads} of them: a quad of a mesh
	 * of quads as its four vertices, a triangle as a quad whose last two corners are the same (the tracer makes two
	 * triangles of each quad, the second of which is then empty). A draw whose vertices lie past {@code vertexLimit} (the
	 * GPU had no room to write them down) is left out.
	 *
	 * @param positions the vertices as written down, {@link #VERTEX_BYTES} each, from the buffer's start
	 * @return how many quads were put in
	 */
	public static int assemble(ByteBuffer positions, int vertexLimit, List<Draw> draws, ByteBuffer corners, int mostQuads) {
		return assemble(positions, vertexLimit, draws, corners, null, mostQuads);
	}

	/**
	 * The same, and how each quad looks put into {@code looks} (ShapeLooks.BYTES a quad, in the order of the corners), when
	 * that is not null.
	 */
	public static int assemble(ByteBuffer positions, int vertexLimit, List<Draw> draws, ByteBuffer corners, ByteBuffer looks, int mostQuads) {
		int quads = 0;
		for (Draw draw : draws) {
			if (draw.vertices() <= 0 || draw.instances() <= 0 || (long) draw.base() + (long) draw.vertices() * draw.instances() > vertexLimit)
				continue;
			int[] triangles = draw.triangles();
			for (int instance = 0; instance < draw.instances(); instance++) {
				int first = draw.base() + instance * draw.vertices();
				if (triangles == null) {
					for (int quad = 0; quad + 4 <= draw.vertices(); quad += 4) {
						if (quads == mostQuads)
							return quads;
						for (int corner = 0; corner < 4; corner++)
							copy(positions, first + quad + corner, corners, quads * 4 + corner);
						if (looks != null)
							look(positions, first + quad, first + quad + 1, first + quad + 2, first + quad + 3, corners, quads, looks);
						quads++;
					}
				} else {
					for (int triangle = 0; triangle + 3 <= triangles.length; triangle += 3) {
						if (quads == mostQuads)
							return quads;
						for (int corner = 0; corner < 4; corner++)
							copy(positions, first + triangles[triangle + Math.min(corner, 2)], corners, quads * 4 + corner);
						if (looks != null) {
							int one = first + triangles[triangle], two = first + triangles[triangle + 1], three = first + triangles[triangle + 2];
							look(positions, one, two, three, three, corners, quads, looks);
						}
						quads++;
					}
				}
			}
		}
		return quads;
	}

	/**
	 * A quad's look, from its vertices (the last given twice for a triangle, which then counts once) and its corners as
	 * already put in: the mean of the vertices' colours, the most of their light, and which way the corners face, across
	 * their diagonals.
	 */
	private static void look(ByteBuffer positions, int a, int b, int c, int d, ByteBuffer corners, int quad, ByteBuffer looks) {
		int count = c == d ? 3 : 4;
		float red = 0, green = 0, blue = 0;
		int block = 0, sky = 0;
		for (int i = 0; i < count; i++) {
			int word = positions.getInt((i == 0 ? a : i == 1 ? b : i == 2 ? c : d) * VERTEX_BYTES + 12);
			red += word & 255;
			green += word >> 8 & 255;
			blue += word >> 16 & 255;
			block = Math.max(block, word >>> 24 & 15);
			sky = Math.max(sky, word >>> 28);
		}
		float most = count * 255f;
		int at = quad * 4 * CORNER_BYTES;
		float ax = corners.getFloat(at + 2 * CORNER_BYTES) - corners.getFloat(at), ay = corners.getFloat(at + 2 * CORNER_BYTES + 4) - corners.getFloat(at + 4),
			az = corners.getFloat(at + 2 * CORNER_BYTES + 8) - corners.getFloat(at + 8);
		float bx = corners.getFloat(at + 3 * CORNER_BYTES) - corners.getFloat(at + CORNER_BYTES),
			by = corners.getFloat(at + 3 * CORNER_BYTES + 4) - corners.getFloat(at + CORNER_BYTES + 4),
			bz = corners.getFloat(at + 3 * CORNER_BYTES + 8) - corners.getFloat(at + CORNER_BYTES + 8);
		ShapeLooks.put(looks, quad, ShapeLooks.colour(red / most, green / most, blue / most, block, sky),
			ShapeLooks.facing(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx));
	}

	private static void copy(ByteBuffer positions, int vertex, ByteBuffer corners, int corner) {
		int from = vertex * VERTEX_BYTES, to = corner * CORNER_BYTES;
		corners.putFloat(to, positions.getFloat(from)).putFloat(to + 4, positions.getFloat(from + 4)).putFloat(to + 8, positions.getFloat(from + 8));
	}
}
