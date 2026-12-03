package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.comedymonkey.aetheris.mesh.TerrainVertex;

/**
 * Blended quads put in the order they must be drawn in: farthest from the eye first, so that nearer ones are mixed over
 * those behind them. The same rule the terrain's blended sections follow (TerrainStreamer), for meshes that are not
 * sections: the parts of moving structures, whose eye is the camera taken into the structure's own space.
 * <p>
 * One instance keeps its working memory from call to call; it is not to be shared between threads.
 */
final class QuadOrder {
	private long[] keys = new long[256];
	private ByteBuffer scratch = ByteBuffer.allocateDirect(256 * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());

	/** The middle of each quad of a mesh, in the mesh's own blocks: three numbers a quad. */
	static float[] centres(ByteBuffer quads, int vertexCount) {
		int count = vertexCount / 4;
		float[] centres = new float[count * 3];
		for (int quad = 0; quad < count; quad++)
			for (int axis = 0; axis < 3; axis++) {
				float sum = 0;
				for (int corner = 0; corner < 4; corner++)
					sum += TerrainVertex.unpackPosition(quads.getShort((quad * 4 + corner) * TerrainVertex.BYTES + axis * 2));
				centres[quad * 3 + axis] = sum / 4;
			}
		return centres;
	}

	/**
	 * The quads of a mesh (every quad it holds, as mesh.TerrainVertex lays a mesh out) in drawing order for an eye at (x,
	 * y, z) in the mesh's own blocks, each with its record, in a buffer used again by the next call. It is laid out as a
	 * mesh of {@code centres.length / 3} quads, their vertices and then their records; nothing past them is meaningful.
	 */
	ByteBuffer farthestFirst(ByteBuffer quads, float[] centres, float x, float y, float z) {
		int count = centres.length / 3, given = TerrainVertex.quads(quads);
		if (keys.length < count)
			keys = new long[count];
		if (scratch.capacity() < count * TerrainVertex.MESH_QUAD_BYTES)
			scratch = ByteBuffer.allocateDirect(count * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
		for (int quad = 0; quad < count; quad++) {
			float dx = centres[quad * 3] - x, dy = centres[quad * 3 + 1] - y, dz = centres[quad * 3 + 2] - z;
			// a distance is never negative, so its bits sort as it does; the quad's number rides along below them
			keys[quad] = (long) Float.floatToRawIntBits(dx * dx + dy * dy + dz * dz) << 32 | quad;
		}
		java.util.Arrays.sort(keys, 0, count);
		for (int place = 0; place < count; place++)
			TerrainVertex.copyQuad(quads, given, (int) keys[count - 1 - place], scratch, count, place);
		return scratch;
	}
}
