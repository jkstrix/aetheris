package com.comedymonkey.aetheris.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/**
 * The part of the atlas a quad shows, in its record: the least and greatest of the atlas coordinates of its four corners.
 * For a texture running along the quad's sides that is what its diagonally opposite corners 0 and 2 bound; flowing water's
 * texture is turned on its quad with the flow, and reaches past that (the shaders keep every read inside these bounds:
 * lib/within_texture.glsl). (It was each vertex's last four bytes, the coordinates of the corner opposite it; then corners
 * 0 and 2 alone.)
 */
class OppositeUvTest {
	/** One step of the 16 bits an atlas coordinate is stored in. */
	private static final float STEP = 1 / 65535f;
	private static final int MATERIAL = 6, OWN_UV = 8;

	private static float unit(ByteBuffer mesh, int at) {
		return (mesh.getShort(at) & 0xFFFF) / 65535f;
	}

	/** A floor quad with the given atlas coordinates at its four corners, in order round it. */
	private static void quad(QuadWriter writer, int material, float[][] uvs) {
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (int corner = 0; corner < 4; corner++)
			writer.vertex(corners[corner][0], corners[corner][1], corners[corner][2], material, uvs[corner][0], uvs[corner][1], 255, 255, 255, 255, 240,
				240, 1, 0, 0, 1, 0);
	}

	private static void assertBounds(ByteBuffer mesh, int quad, float[][] uvs) {
		int quads = TerrainVertex.quads(mesh);
		int[] bounds = new int[4];
		TerrainVertex.recordUvBounds(mesh, TerrainVertex.recordAt(quads, quad), bounds);
		float uLeast = 1, vLeast = 1, uMost = 0, vMost = 0;
		for (float[] uv : uvs) {
			uLeast = Math.min(uLeast, uv[0]);
			vLeast = Math.min(vLeast, uv[1]);
			uMost = Math.max(uMost, uv[0]);
			vMost = Math.max(vMost, uv[1]);
		}
		assertEquals(uLeast, bounds[0] / 65535f, STEP, "quad " + quad + ": the least u");
		assertEquals(vLeast, bounds[1] / 65535f, STEP, "quad " + quad + ": the least v");
		assertEquals(uMost, bounds[2] / 65535f, STEP, "quad " + quad + ": the greatest u");
		assertEquals(vMost, bounds[3] / 65535f, STEP, "quad " + quad + ": the greatest v");
		for (int corner = 0; corner < 4; corner++) {
			int at = (quad * 4 + corner) * TerrainVertex.BYTES;
			assertEquals(uvs[corner][0], unit(mesh, at + OWN_UV), STEP, "quad " + quad + " corner " + corner + ": its own u is untouched");
			assertEquals(uvs[corner][1], unit(mesh, at + OWN_UV + 2), STEP, "quad " + quad + " corner " + corner + ": its own v is untouched");
		}
	}

	@Test
	void aVertexIsTwentyBytesAndAQuadNinetySix() {
		assertEquals(20, TerrainVertex.BYTES);
		assertEquals(16, TerrainVertex.RECORD_BYTES);
		assertEquals(96, TerrainVertex.MESH_QUAD_BYTES);
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}});
		ByteBuffer mesh = writer.take();
		assertEquals(4 * 20 + 16, mesh.capacity());
		assertEquals(1, TerrainVertex.quads(mesh));
		assertEquals(4, TerrainVertex.vertices(mesh));
		assertEquals(80, TerrainVertex.recordsOffset(1), "the record follows the quad's four vertices");
	}

	@Test
	void theRecordBoundsTheUvsOfCornersZeroAndTwo() {
		float[][] uvs = {{0.5625f, 0.25f}, {0.1875f, 0.75f}, {0.125f, 0.8125f}, {0.5f, 0.3125f}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		assertBounds(writer.take(), 0, uvs);
	}

	/**
	 * Flowing water's texture, turned on its quad with the flow (the game's: the middle of the flowing texture, a square turned
	 * by the flow's angle), is bounded by all four of its corners: corners 0 and 2 alone bound only part of it.
	 */
	@Test
	void aTextureTurnedOnItsQuadIsBoundedByAllFourCorners() {
		double angle = Math.toRadians(30);
		float s = (float) (Math.sin(angle) * 0.25), c = (float) (Math.cos(angle) * 0.25);
		float[][] uvs = {{0.5f - c - s, 0.5f - c + s}, {0.5f - c + s, 0.5f + c + s}, {0.5f + c + s, 0.5f + c - s}, {0.5f + c - s, 0.5f - c - s}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		assertBounds(writer.take(), 0, uvs);
	}

	/** The writer starts with room for one quad, so the later ones are written after its buffers have grown. */
	@Test
	void everyQuadCarriesItsOwnBoundsAsTheWriterGrows() {
		float[][][] quads = new float[9][4][2];
		QuadWriter writer = new QuadWriter(4);
		for (int quad = 0; quad < quads.length; quad++) {
			for (int corner = 0; corner < 4; corner++) {
				quads[quad][corner][0] = (quad * 4 + corner + 1) / 64f;
				quads[quad][corner][1] = 1 - (quad * 4 + corner + 1) / 48f;
			}
			quad(writer, quad, quads[quad]);
		}
		ByteBuffer mesh = writer.take();
		assertEquals(quads.length * TerrainVertex.MESH_QUAD_BYTES, mesh.capacity());
		for (int quad = 0; quad < quads.length; quad++)
			assertBounds(mesh, quad, quads[quad]);
	}

	/** The bounds are of the coordinates as the vertices store them, so they meet the vertices' exactly. */
	@Test
	void theBoundsAreTheStoredCoordinatesExactly() {
		float[][] uvs = {{0.3f, 0.7f}, {0, 1}, {0.123456f, 0.654321f}, {1, 0}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		ByteBuffer mesh = writer.take();
		int[] bounds = new int[4];
		TerrainVertex.recordUvBounds(mesh, TerrainVertex.recordAt(1, 0), bounds);
		int uLeast = 0xFFFF, vLeast = 0xFFFF, uMost = 0, vMost = 0;
		for (int corner = 0; corner < 4; corner++) {
			int u = mesh.getShort(corner * TerrainVertex.BYTES + OWN_UV) & 0xFFFF, v = mesh.getShort(corner * TerrainVertex.BYTES + OWN_UV + 2) & 0xFFFF;
			uLeast = Math.min(uLeast, u);
			vLeast = Math.min(vLeast, v);
			uMost = Math.max(uMost, u);
			vMost = Math.max(vMost, v);
		}
		assertEquals(uLeast, bounds[0]);
		assertEquals(vLeast, bounds[1]);
		assertEquals(uMost, bounds[2]);
		assertEquals(vMost, bounds[3]);
	}

	@Test
	void coordinatesAtTheAtlassEdgesSurviveExactly() {
		float[][] uvs = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		ByteBuffer mesh = writer.take();
		int[] bounds = new int[4];
		TerrainVertex.recordUvBounds(mesh, TerrainVertex.recordAt(1, 0), bounds);
		assertEquals(0, bounds[0]);
		assertEquals(0, bounds[1]);
		assertEquals(0xFFFF, bounds[2]);
		assertEquals(0xFFFF, bounds[3]);
	}

	@Test
	void theMaterialGivenToTheWriterIsStoredInEveryVertex() {
		float[][] uvs = {{0, 0}, {0, 0.5f}, {0.5f, 0.5f}, {0.5f, 0}};
		int[] materials = {0, 1, 1234, 40000, 65535};
		QuadWriter writer = new QuadWriter(4);
		for (int material : materials)
			quad(writer, material, uvs);
		ByteBuffer mesh = writer.take();
		for (int quad = 0; quad < materials.length; quad++)
			for (int corner = 0; corner < 4; corner++)
				assertEquals(materials[quad], mesh.getShort((quad * 4 + corner) * TerrainVertex.BYTES + MATERIAL) & 0xFFFF,
					"quad " + quad + " corner " + corner + ": sixteen bits, unsigned, at offset 6");
	}

	/** A vertex is written in its own twenty bytes, and touches none beside it. */
	@Test
	void writingAVertexChangesOnlyItsTwentyBytes() {
		ByteBuffer buffer = ByteBuffer.allocateDirect(3 * TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < buffer.capacity(); i++)
			buffer.put(i, (byte) 0x5A);
		int at = TerrainVertex.BYTES;
		TerrainVertex.put(buffer, at, 3, 4, 5, 777, 0.25f, 0.75f, 10, 20, 30, 40, 100, 200, 0.5f, TerrainVertex.FLAG_CUTOUT);
		assertEquals(777, buffer.getShort(at + MATERIAL) & 0xFFFF);
		assertEquals(0.25f, unit(buffer, at + OWN_UV), STEP);
		assertEquals(0.75f, unit(buffer, at + OWN_UV + 2), STEP);
		assertEquals(TerrainVertex.FLAG_CUTOUT, buffer.get(at + 19));
		for (int i = 0; i < buffer.capacity(); i++)
			if (i < at || i >= at + TerrainVertex.BYTES)
				assertEquals((byte) 0x5A, buffer.get(i), "byte " + i + " is not part of the vertex");
	}

	@Test
	void coordinatesOutsideTheAtlasAreClampedToIt() {
		ByteBuffer vertex = ByteBuffer.allocateDirect(TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		TerrainVertex.put(vertex, 0, 0, 0, 0, 0, -0.5f, 1.5f, 0, 0, 0, 0, 0, 0, 1, 0);
		assertEquals(0, unit(vertex, OWN_UV));
		assertEquals(1, unit(vertex, OWN_UV + 2));
	}
}
