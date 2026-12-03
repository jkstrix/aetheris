package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mesh.TerrainVertex;

/** Blended quads of a moving structure's part, put in the order they are drawn in for an eye in the part's own space. */
class QuadOrderTest {
	/**
	 * Quads one block wide, the n-th at height n, each carrying its number as its material, and in its record (its tangent,
	 * and its normals and atlas bounds made from it), laid out as a mesh is: the vertices, then the records.
	 */
	private static ByteBuffer stack(int count) {
		ByteBuffer quads = ByteBuffer.allocateDirect(count * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
		for (int quad = 0; quad < count; quad++) {
			for (int corner = 0; corner < 4; corner++)
				TerrainVertex.put(quads, (quad * 4 + corner) * TerrainVertex.BYTES, corner == 1 || corner == 2 ? 1 : 0, quad, corner >= 2 ? 1 : 0, quad, 0, 0, 255,
					255, 255, 128, 0, 240, 1, 0);
			TerrainVertex.putRecord(quads, TerrainVertex.recordAt(count, quad), quad, quad + 100, quad, quad * 3, quad * 5 + 1);
		}
		return quads;
	}

	private static int number(ByteBuffer quads, int quad) {
		return quads.getShort(quad * 4 * TerrainVertex.BYTES + 6);
	}

	@Test
	void centresAreTheMiddlesOfTheQuads() {
		float[] centres = QuadOrder.centres(stack(3), 12);
		assertArrayEquals(new float[] {0.5f, 0, 0.5f, 0.5f, 1, 0.5f, 0.5f, 2, 0.5f}, centres, 1e-3f);
	}

	@Test
	void theFarthestComesFirst() {
		ByteBuffer quads = stack(5);
		float[] centres = QuadOrder.centres(quads, 20);
		QuadOrder order = new QuadOrder();
		ByteBuffer below = order.farthestFirst(quads, centres, 0.5f, -10, 0.5f);
		assertEquals(4, number(below, 0), "seen from below, the highest is farthest");
		assertEquals(0, number(below, 4));
		for (int place = 0; place < 5; place++)
			assertEquals(number(below, place), TerrainVertex.recordTangent(below, TerrainVertex.recordAt(5, place)), "each quad's record goes with it, after all five");
		ByteBuffer above = order.farthestFirst(quads, centres, 0.5f, 10, 0.5f);
		assertEquals(0, number(above, 0), "and from above, the lowest");
		assertEquals(4, number(above, 4));
	}
}
