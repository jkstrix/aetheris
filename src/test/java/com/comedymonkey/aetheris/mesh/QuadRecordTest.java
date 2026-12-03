package com.comedymonkey.aetheris.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

/**
 * Each quad's record (TerrainVertex): what each of its vertices carried until the record took it over (a normal, the
 * tangent, the atlas coordinates of the corner opposite), as the vertex shaders now read it for each corner.
 */
class QuadRecordTest {
	private static final float[][] FLOOR = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};

	/** A floor quad, u running along x and v along z, with a normal of its own at each corner, as a model may give. */
	private static void quad(QuadWriter writer, int material, int flags, float[][] normals, float uvShift) {
		for (int corner = 0; corner < 4; corner++) {
			float[] n = normals[corner];
			writer.vertex(FLOOR[corner][0], FLOOR[corner][1], FLOOR[corner][2], material, uvShift + FLOOR[corner][0] / 8, uvShift + FLOOR[corner][2] / 8, 255,
				255, 255, 255, 240, 240, 1, flags, n[0], n[1], n[2]);
		}
	}

	private static float[] unit(float x, float y, float z) {
		float length = (float) Math.sqrt(x * x + y * y + z * z);
		return new float[] {x / length, y / length, z / length};
	}

	@Test
	void theRecordHoldsWhatTheVerticesOnceDid() {
		float[][] normals = {unit(0, 1, 0), unit(0.1f, 1, 0), unit(0.2f, 1, 0.1f), unit(0, 1, -0.3f)};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, 0, normals, 0.25f);
		ByteBuffer mesh = writer.take();
		int at = TerrainVertex.recordAt(1, 0);
		int n0 = TerrainVertex.packNormal(normals[0][0], normals[0][1], normals[0][2]);
		int n2 = TerrainVertex.packNormal(normals[2][0], normals[2][1], normals[2][2]);
		assertNotEquals(n0, n2, "the test's corners 0 and 2 have normals of their own");
		// the flat outputs are taken at corners 2 and 0, which keep their own normals; 1 and 3 never give one
		assertEquals(n0, TerrainVertex.recordNormal(mesh, at, 0), "corner 0's own normal");
		assertEquals(n2, TerrainVertex.recordNormal(mesh, at, 2), "corner 2's own normal");
		assertEquals(n2, TerrainVertex.recordNormal(mesh, at, 1), "corner 1 is given corner 2's");
		assertEquals(n0, TerrainVertex.recordNormal(mesh, at, 3), "corner 3 is given corner 0's");
		// the tangent is worked out with corner 0's normal: u runs along x
		assertEquals(TerrainVertex.packTangent(normals[0][0], normals[0][1], normals[0][2], 1, 0, 0) & 0xFF,
			TerrainVertex.recordTangent(mesh, at), 1, "the tangent, as every vertex had it");
		assertEquals(0, mesh.getInt(at + 4) >>> 8, "the rest of the tangent's word is nought");
		int[] bounds = new int[4];
		TerrainVertex.recordUvBounds(mesh, at, bounds);
		assertEquals(TerrainVertex.packUnit(0.25f) & 0xFFFF, bounds[0]);
		assertEquals(TerrainVertex.packUnit(0.25f) & 0xFFFF, bounds[1]);
		assertEquals(TerrainVertex.packUnit(0.375f) & 0xFFFF, bounds[2]);
		assertEquals(TerrainVertex.packUnit(0.375f) & 0xFFFF, bounds[3]);
	}

	/** The normals as the old vertices had them decode to the same directions as the record's for corners 0 and 2. */
	@Test
	void theRecordsNormalsDecodeAsTheVerticesDid() {
		float[][] normals = {unit(1, 2, 3), unit(-1, 0.5f, -2), unit(0.3f, -1, 0.2f), unit(0, 0, 1)};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, 0, normals, 0);
		ByteBuffer mesh = writer.take();
		float[] fromRecord = new float[3], fromVertex = new float[3];
		for (int corner : new int[] {0, 2}) {
			TerrainVertex.unpackNormal(TerrainVertex.recordNormal(mesh, TerrainVertex.recordAt(1, 0), corner), fromRecord);
			TerrainVertex.unpackNormal(TerrainVertex.packNormal(normals[corner][0], normals[corner][1], normals[corner][2]), fromVertex);
			for (int axis = 0; axis < 3; axis++)
				assertEquals(fromVertex[axis], fromRecord[axis], 0, "corner " + corner + ", axis " + axis);
		}
	}

	/** Putting quads in order, with holes last and by the way they face, takes each quad's record with it. */
	@Test
	void takingCutoutLastKeepsEachRecordWithItsQuad() {
		int count = 12;
		QuadWriter plain = new QuadWriter(4), ordered = new QuadWriter(4);
		for (QuadWriter writer : new QuadWriter[] {plain, ordered})
			for (int quad = 0; quad < count; quad++) {
				float tilt = quad / 20f;
				float[][] normals = {unit(tilt, 1, 0), unit(0, 1, tilt), unit(-tilt, 1, 0), unit(0, 1, -tilt)};
				quad(writer, quad, quad % 3 == 1 ? TerrainVertex.FLAG_CUTOUT : 0, normals, quad / 32f);
			}
		ByteBuffer before = plain.take(), after = ordered.takeCutoutLast();
		assertEquals(before.capacity(), after.capacity());
		boolean moved = false;
		for (int place = 0; place < count; place++) {
			int quad = after.getShort(place * TerrainVertex.QUAD_VERTEX_BYTES + 6) & 0xFFFF;
			moved |= quad != place;
			for (int i = 0; i < TerrainVertex.RECORD_BYTES; i += 4)
				assertEquals(before.getInt(TerrainVertex.recordAt(count, quad) + i), after.getInt(TerrainVertex.recordAt(count, place) + i),
					"quad " + quad + " at place " + place + ", word " + i / 4 + " of its record");
		}
		assertEquals(true, moved, "the quads with holes went after the others");
	}
}
