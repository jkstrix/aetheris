package com.comedymonkey.aetheris.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/**
 * The opaque mesh's quads with no holes come before those with holes (QuadWriter.takeCutoutLast), and how many of the
 * first kind there are is told truly (SectionMesh.opaqueSolidVertices): the ray tracer builds one geometry of each kind
 * from the mesh where it lies on the GPU, and a quad with holes among the solid ones would cast a whole block's shadow.
 */
class CutoutOrderTest {
	private static final int MATERIAL = 6, FLAGS = 19;

	/** A floor quad at a height, whose material number says which quad it was in the order written. */
	private static void quad(QuadWriter writer, int number, int flags) {
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (float[] corner : corners)
			writer.vertex(corner[0], corner[1], corner[2], number, corner[0], corner[2], 255, 255, 255, 255, 240, 240, 1, flags, 0, 1, 0);
	}

	private static int number(ByteBuffer mesh, int quad) {
		return mesh.getShort(quad * 4 * TerrainVertex.BYTES + MATERIAL) & 0xFFFF;
	}

	private static int flags(ByteBuffer mesh, int quad, int corner) {
		return mesh.get((quad * 4 + corner) * TerrainVertex.BYTES + FLAGS) & 0xFF;
	}

	@Test
	void quadsWithHolesGoLastEachKindInTheOrderWritten() {
		QuadWriter writer = new QuadWriter(4);
		int[] holes = {0, 1, 0, 1, 1, 0, 0};
		for (int number = 0; number < holes.length; number++)
			quad(writer, number, holes[number] == 1 ? TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_NO_MIPS : TerrainVertex.FLAG_EMITS);
		ByteBuffer mesh = writer.takeCutoutLast();
		assertEquals(holes.length * TerrainVertex.MESH_QUAD_BYTES, mesh.capacity(), "every quad is kept");
		int[] expected = {0, 2, 5, 6, 1, 3, 4};
		for (int quad = 0; quad < expected.length; quad++) {
			assertEquals(expected[quad], number(mesh, quad), "quad " + quad);
			for (int corner = 0; corner < 4; corner++)
				assertEquals(holes[expected[quad]] == 1, (flags(mesh, quad, corner) & TerrainVertex.FLAG_CUTOUT) != 0, "a quad's four corners move together");
		}
		assertEquals(4 * 4, new SectionMesh(mesh, null, 0).opaqueSolidVertices(), "four quads with no holes, then the rest");
		assertEquals(0, writer.vertexCount(), "the writer is left empty");
	}

	@Test
	void quadsAreUnchangedByTheirMove() {
		QuadWriter plain = new QuadWriter(4), ordered = new QuadWriter(4);
		for (QuadWriter writer : new QuadWriter[] {plain, ordered}) {
			quad(writer, 7, TerrainVertex.FLAG_CUTOUT);
			quad(writer, 8, 0);
		}
		ByteBuffer before = plain.take(), after = ordered.takeCutoutLast();
		int quadBytes = TerrainVertex.QUAD_VERTEX_BYTES, record = TerrainVertex.RECORD_BYTES;
		assertEquals(before.slice(quadBytes, quadBytes), after.slice(0, quadBytes), "the quad with no holes, byte for byte");
		assertEquals(before.slice(0, quadBytes), after.slice(quadBytes, quadBytes), "the quad with holes, byte for byte");
		assertEquals(before.slice(TerrainVertex.recordAt(2, 1), record), after.slice(TerrainVertex.recordAt(2, 0), record), "and their records with them");
		assertEquals(before.slice(TerrainVertex.recordAt(2, 0), record), after.slice(TerrainVertex.recordAt(2, 1), record));
	}

	/** A floor quad as {@link #quad}, with a material of its own. */
	private static void quad(QuadWriter writer, int number, int material, int flags) {
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (float[] corner : corners)
			writer.vertex(corner[0] + number, corner[1], corner[2], material, corner[0], corner[2], 255, 255, 255, 255, 240, 240, 1, flags, 0, 1, 0);
	}

	/**
	 * The End portal's surface has no holes, but the G-buffer's shader throws all of it away with the look off: it goes
	 * after the other quads with no holes and before those with holes, so that the quads before it can be drawn with the
	 * shader built without discard (SectionMesh.opaquePlainVertices) and the tracer still finds the quads with no holes in
	 * one run (opaqueSolidVertices). A fluid of that material is not the portal's surface.
	 */
	@Test
	void theEndPortalsSurfaceGoesBetweenThePlainQuadsAndThoseWithHoles() {
		QuadWriter writer = new QuadWriter(4);
		int ocean = TerrainVertex.MATERIAL_END_OCEAN;
		quad(writer, 0, ocean, 0);
		quad(writer, 1, 5, TerrainVertex.FLAG_CUTOUT);
		quad(writer, 2, 5, 0);
		quad(writer, 3, ocean, TerrainVertex.FLAG_FLUID);
		quad(writer, 4, ocean, TerrainVertex.FLAG_CUTOUT);
		quad(writer, 5, 6, 0);
		ByteBuffer mesh = writer.takeCutoutLast();
		// (each quad's place across the floor says which it was)
		int[] expected = {2, 3, 5, 0, 1, 4};
		for (int quad = 0; quad < expected.length; quad++)
			assertEquals(expected[quad], Math.round(TerrainVertex.unpackPosition(mesh.getShort(quad * 4 * TerrainVertex.BYTES))), "quad " + quad);
		SectionMesh section = new SectionMesh(mesh, null, 0);
		assertEquals(3 * 4, section.opaquePlainVertices(), "three quads no fragment of which can be thrown away");
		assertEquals(4 * 4, section.opaqueSolidVertices(), "and the portal's surface with them, with no holes");
	}

	@Test
	void aMeshNotInThatOrderCountsItsPlainQuadsFromItsFirstThatMayLoseAFragment() {
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, 0);
		quad(writer, 1, TerrainVertex.MATERIAL_END_OCEAN, 0);
		quad(writer, 2, 0);
		SectionMesh mesh = new SectionMesh(writer.take(), null, 0);
		assertEquals(4, mesh.opaquePlainVertices(), "a plain quad after one that may lose a fragment is drawn with it, never the other way about");
		assertEquals(0, new SectionMesh(null, null, 0).opaquePlainVertices());
	}

	@Test
	void anEmptyWriterGivesNothing() {
		assertNull(new QuadWriter(4).takeCutoutLast());
	}

	@Test
	void aMeshNotInThatOrderCountsFromItsFirstQuadWithHolesOn() {
		QuadWriter writer = new QuadWriter(4);
		quad(writer, 0, 0);
		quad(writer, 1, TerrainVertex.FLAG_CUTOUT);
		quad(writer, 2, 0);
		SectionMesh mesh = new SectionMesh(writer.take(), null, 0);
		assertEquals(4, mesh.opaqueSolidVertices(), "a solid quad after one with holes is asked about with them, never the other way about");
		assertEquals(0, new SectionMesh(null, null, 0).opaqueSolidVertices(), "no opaque mesh, no solid quads");
		ByteBuffer allSolid = ByteBuffer.allocateDirect(2 * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
		assertEquals(8, new SectionMesh(allSolid, null, 0).opaqueSolidVertices(), "all of a mesh with no holes");
	}
}
