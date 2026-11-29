package com.comedymonkey.worldrender.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/** The terrain vertex's last four bytes: the atlas coordinates of the corner diagonally opposite in its quad. */
class OppositeUvTest {
	/** One step of the 16 bits an atlas coordinate is stored in. */
	private static final float STEP = 1 / 65535f;
	private static final int MATERIAL = 6, OWN_UV = 8, OPPOSITE_UV = 24;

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

	private static void assertOpposites(ByteBuffer mesh, int quad, float[][] uvs) {
		for (int corner = 0; corner < 4; corner++) {
			int at = (quad * 4 + corner) * TerrainVertex.BYTES;
			float[] opposite = uvs[(corner + 2) % 4];
			assertEquals(opposite[0], unit(mesh, at + OPPOSITE_UV), STEP, "quad " + quad + " corner " + corner + ": the opposite corner's u");
			assertEquals(opposite[1], unit(mesh, at + OPPOSITE_UV + 2), STEP, "quad " + quad + " corner " + corner + ": the opposite corner's v");
			assertEquals(uvs[corner][0], unit(mesh, at + OWN_UV), STEP, "quad " + quad + " corner " + corner + ": its own u is untouched");
			assertEquals(uvs[corner][1], unit(mesh, at + OWN_UV + 2), STEP, "quad " + quad + " corner " + corner + ": its own v is untouched");
		}
	}

	@Test
	void aVertexIsTwentyEightBytes() {
		assertEquals(28, TerrainVertex.BYTES);
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}});
		assertEquals(4 * 28, writer.take().capacity());
	}

	@Test
	void eachCornerOfAQuadCarriesTheUvOfTheCornerTwoOn() {
		float[][] uvs = {{0.125f, 0.25f}, {0.1875f, 0.75f}, {0.5f, 0.8125f}, {0.5625f, 0.3125f}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		assertOpposites(writer.take(), 0, uvs);
	}

	/** The writer starts with room for one quad, so the later ones are written after its buffer has grown. */
	@Test
	void everyQuadCarriesItsOwnOppositeCornersAsTheWriterGrows() {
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
		assertEquals(quads.length * 4 * TerrainVertex.BYTES, mesh.capacity());
		for (int quad = 0; quad < quads.length; quad++)
			assertOpposites(mesh, quad, quads[quad]);
	}

	@Test
	void coordinatesAtTheAtlassEdgesSurviveExactly() {
		float[][] uvs = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, uvs);
		ByteBuffer mesh = writer.take();
		assertEquals((short) 0xFFFF, mesh.getShort(OPPOSITE_UV), "corner 0's opposite is corner 2, at u = 1");
		assertEquals((short) 0xFFFF, mesh.getShort(OPPOSITE_UV + 2));
		assertEquals(0, mesh.getShort(2 * TerrainVertex.BYTES + OPPOSITE_UV), "corner 2's opposite is corner 0, at u = 0");
		assertEquals(0, mesh.getShort(2 * TerrainVertex.BYTES + OPPOSITE_UV + 2));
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

	/** Until its quad is complete a vertex's opposite corner is its own; setting it changes those four bytes and no others. */
	@Test
	void settingTheOppositeUvChangesOnlyItsFourBytes() {
		ByteBuffer before = ByteBuffer.allocateDirect(3 * TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		ByteBuffer after = ByteBuffer.allocateDirect(3 * TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		int at = TerrainVertex.BYTES;
		for (ByteBuffer buffer : new ByteBuffer[] {before, after})
			TerrainVertex.put(buffer, at, 3, 4, 5, 777, 0.25f, 0.75f, 10, 20, 30, 40, 100, 200, 0.5f, TerrainVertex.FLAG_CUTOUT, 0, 0, 1, 9);
		assertEquals(777, before.getShort(at + MATERIAL) & 0xFFFF);
		assertEquals(0.25f, unit(before, at + OPPOSITE_UV), STEP, "its own u, until the quad is complete");
		assertEquals(0.75f, unit(before, at + OPPOSITE_UV + 2), STEP, "its own v, until the quad is complete");

		TerrainVertex.putOppositeUv(after, at, 0.625f, 0.375f);
		assertEquals(0.625f, unit(after, at + OPPOSITE_UV), STEP);
		assertEquals(0.375f, unit(after, at + OPPOSITE_UV + 2), STEP);
		for (int i = 0; i < before.capacity(); i++)
			if (i < at + OPPOSITE_UV || i >= at + OPPOSITE_UV + 4)
				assertEquals(before.get(i), after.get(i), "byte " + i + " is not part of the opposite corner");
	}

	@Test
	void anOppositeUvOutsideTheAtlasIsClampedToIt() {
		ByteBuffer vertex = ByteBuffer.allocateDirect(TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
		TerrainVertex.putOppositeUv(vertex, 0, -0.5f, 1.5f);
		assertEquals(0, unit(vertex, OPPOSITE_UV));
		assertEquals(1, unit(vertex, OPPOSITE_UV + 2));
	}
}
