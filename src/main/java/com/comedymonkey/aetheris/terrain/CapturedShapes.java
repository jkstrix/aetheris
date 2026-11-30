package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * Shapes another renderer drew, put together for the ray tracer from where its vertices ended up on the GPU
 * (SunTracer.setParts): what the engine's Flywheel backend writes down while it draws Flywheel's instances into the
 * G-buffer (compat.flywheel.PartCapture). The vertices come back as they were drawn, draw after draw, instance after
 * instance; this makes quads of them again, four corners each, three floats a corner, as the tracer takes them.
 * <p>
 * Plain arithmetic on memory, kept apart so that it can be tested without a graphics card.
 */
public final class CapturedShapes {
	/** Each vertex as it comes back from the GPU: four floats (x, y, z and a fourth that is not read). */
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
						quads++;
					}
				} else {
					for (int triangle = 0; triangle + 3 <= triangles.length; triangle += 3) {
						if (quads == mostQuads)
							return quads;
						for (int corner = 0; corner < 4; corner++)
							copy(positions, first + triangles[triangle + Math.min(corner, 2)], corners, quads * 4 + corner);
						quads++;
					}
				}
			}
		}
		return quads;
	}

	private static void copy(ByteBuffer positions, int vertex, ByteBuffer corners, int corner) {
		int from = vertex * VERTEX_BYTES, to = corner * CORNER_BYTES;
		corners.putFloat(to, positions.getFloat(from)).putFloat(to + 4, positions.getFloat(from + 4)).putFloat(to + 8, positions.getFloat(from + 8));
	}
}
