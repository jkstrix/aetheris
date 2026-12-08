package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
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
	 * in the low four bits and sky light in the high four (assets/aetheris/flywheel/gbuffer_body.glsl).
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
	 * <p>
	 * Each vertex is read once, as floats and words, and a quad's corners and look are put down in one go each: reading the
	 * corners back out of the buffer they had just been put in, a quad's look cost several times its corners
	 * (docs/phases/15-cost-of-entities-in-the-ray-scene.md). The bytes are those it gave before (CapturedShapesTest).
	 */
	public static int assemble(ByteBuffer positions, int vertexLimit, List<Draw> draws, ByteBuffer corners, ByteBuffer looks, int mostQuads) {
		FloatBuffer from = whole(positions).asFloatBuffer(), to = whole(corners).asFloatBuffer();
		IntBuffer words = whole(positions).asIntBuffer(), lookWords = looks == null ? null : whole(looks).asIntBuffer();
		float[] quad = new float[12];
		int quads = 0;
		for (Draw draw : draws) {
			if (draw.vertices() <= 0 || draw.instances() <= 0 || (long) draw.base() + (long) draw.vertices() * draw.instances() > vertexLimit)
				continue;
			int[] triangles = draw.triangles();
			for (int instance = 0; instance < draw.instances(); instance++) {
				int first = draw.base() + instance * draw.vertices();
				if (triangles == null) {
					for (int at = 0; at + 4 <= draw.vertices(); at += 4) {
						if (quads == mostQuads)
							return quads;
						int a = first + at;
						corner(from, a, quad, 0);
						corner(from, a + 1, quad, 1);
						corner(from, a + 2, quad, 2);
						corner(from, a + 3, quad, 3);
						to.put(quads * 12, quad, 0, 12);
						if (lookWords != null)
							look(words, a, a + 1, a + 2, a + 3, quad, quads, lookWords);
						quads++;
					}
				} else {
					for (int triangle = 0; triangle + 3 <= triangles.length; triangle += 3) {
						if (quads == mostQuads)
							return quads;
						int one = first + triangles[triangle], two = first + triangles[triangle + 1], three = first + triangles[triangle + 2];
						corner(from, one, quad, 0);
						corner(from, two, quad, 1);
						corner(from, three, quad, 2);
						corner(from, three, quad, 3);
						to.put(quads * 12, quad, 0, 12);
						if (lookWords != null)
							look(words, one, two, three, three, quad, quads, lookWords);
						quads++;
					}
				}
			}
		}
		return quads;
	}

	/** All of a buffer from its start, in its own byte order, whatever its position (its contents are read and written by place). */
	private static ByteBuffer whole(ByteBuffer buffer) {
		return buffer.duplicate().clear().order(buffer.order());
	}

	/** A vertex's place as the {@code corner}th corner of a quad. */
	private static void corner(FloatBuffer from, int vertex, float[] quad, int corner) {
		int at = vertex * (VERTEX_BYTES / Float.BYTES);
		quad[corner * 3] = from.get(at);
		quad[corner * 3 + 1] = from.get(at + 1);
		quad[corner * 3 + 2] = from.get(at + 2);
	}

	/**
	 * A quad's look, from its vertices (the last given twice for a triangle, which then counts once) and its corners: the
	 * mean of the vertices' colours, the most of their light, and which way the corners face, across their diagonals.
	 */
	private static void look(IntBuffer words, int a, int b, int c, int d, float[] quad, int index, IntBuffer looks) {
		int count = c == d ? 3 : 4;
		float red = 0, green = 0, blue = 0;
		int block = 0, sky = 0;
		for (int i = 0; i < count; i++) {
			int word = words.get((i == 0 ? a : i == 1 ? b : i == 2 ? c : d) * (VERTEX_BYTES / Integer.BYTES) + 3);
			red += word & 255;
			green += word >> 8 & 255;
			blue += word >> 16 & 255;
			block = Math.max(block, word >>> 24 & 15);
			sky = Math.max(sky, word >>> 28);
		}
		float most = count * 255f;
		float ax = quad[6] - quad[0], ay = quad[7] - quad[1], az = quad[8] - quad[2];
		float bx = quad[9] - quad[3], by = quad[10] - quad[4], bz = quad[11] - quad[5];
		// (two words a quad, in the order ShapeLooks.put writes them)
		looks.put(index * 2, ShapeLooks.colour(red / most, green / most, blue / most, block, sky));
		looks.put(index * 2 + 1, ShapeLooks.facing(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx));
	}
}
