package com.comedymonkey.aetheris.mesh;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

/**
 * Quads grouped by the way they face (QuadGroups), as the culling shader leaves out the groups turned from the camera:
 * a quad is given a direction only when it lies square to an axis and both its triangles, as wound, face that way; the
 * mesher puts the groups in order within each kind (QuadWriter.takeCutoutLast) and says truly where each ends.
 */
class QuadGroupsTest {
	/** The six faces of a block as the game winds them (its FaceInfo), from a corner at 0 to one at 1. */
	private static final float[][][] FACES = {
		{{1, 1, 1}, {1, 0, 1}, {1, 0, 0}, {1, 1, 0}}, // east, +x
		{{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}}, // up, +y
		{{0, 1, 1}, {0, 0, 1}, {1, 0, 1}, {1, 1, 1}}, // south, +z
		{{1, 1, 0}, {1, 0, 0}, {0, 0, 0}, {0, 1, 0}}, // north, -z
		{{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}}, // down, -y
		{{0, 1, 0}, {0, 0, 0}, {0, 0, 1}, {0, 1, 1}}, // west, -x
	};
	private static final int[] FACE_GROUPS = {QuadGroups.PLUS_X, QuadGroups.PLUS_Y, QuadGroups.PLUS_Z, QuadGroups.MINUS_Z, QuadGroups.MINUS_Y, QuadGroups.MINUS_X};

	/** Writes a quad with these corners, moved by {@code at}, marked by its material. */
	private static void quad(QuadWriter writer, float[][] corners, float at, int material, int flags) {
		for (float[] c : corners)
			writer.vertex(c[0] + at, c[1] + at, c[2] + at, material, 0, 0, 255, 255, 255, 255, 240, 240, 1, flags, 0, 1, 0);
	}

	private static float[][] reversed(float[][] corners) {
		return new float[][] {corners[3], corners[2], corners[1], corners[0]};
	}

	private static int groupOf(float[][] corners) {
		QuadWriter writer = new QuadWriter(4);
		quad(writer, corners, 3, 1, 0);
		return QuadGroups.of(writer.take(), 0);
	}

	@Test
	void aBlocksFacesAreInTheGroupsOfTheirDirectionsAndTurnedRoundInTheOpposite() {
		for (int face = 0; face < FACES.length; face++) {
			assertEquals(FACE_GROUPS[face], groupOf(FACES[face]), "face " + face);
			assertEquals(FACE_GROUPS[FACES.length - 1 - face], groupOf(reversed(FACES[face])), "face " + face + " wound the other way");
		}
	}

	@Test
	void quadsNotSquareToAnAxisOrOfNoClearFacingAreOthers() {
		// a plant's card, across the block's diagonal
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 1, 0}, {0, 0, 0}, {1, 0, 1}, {1, 1, 1}}));
		// a slope, and a quad not flat
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 1, 0}, {0, 0, 1}, {1, 0, 1}, {1, 1, 0}}));
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 0, 0}, {0, 0, 1}, {1, 0.5f, 1}, {1, 0, 0}}));
		// flat and square to y, but its two triangles face opposite ways
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 1, 0}, {0, 1, 1}, {1, 1, 0}, {1, 1, 1}}));
		// no area at all
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 1, 0}, {0, 1, 0}, {0, 1, 0}, {0, 1, 0}}));
		assertEquals(QuadGroups.OTHER, groupOf(new float[][] {{0, 1, 0}, {1, 1, 0}, {1, 1, 0}, {0, 1, 0}}));
		// a triangle made of a quad with two corners at one place still faces its way
		assertEquals(QuadGroups.PLUS_Y, groupOf(new float[][] {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 1}}));
	}

	@Test
	void theMesherPutsEachKindsQuadsInTheGroupsOrderAndSaysWhereEachEnds() {
		QuadWriter writer = new QuadWriter(4);
		// (material: the number written; kind by the flags and the End portal's material)
		int ocean = TerrainVertex.MATERIAL_END_OCEAN;
		int[][] written = {
			// face, flags, material
			{5, 0, 0}, {0, TerrainVertex.FLAG_CUTOUT, 1}, {1, 0, 2}, {-1, 0, 3}, {2, 0, ocean}, {5, 0, 5}, {3, TerrainVertex.FLAG_CUTOUT, 6},
			{0, 0, 7}, {-1, TerrainVertex.FLAG_CUTOUT, 8}, {4, 0, ocean}, {0, TerrainVertex.FLAG_CUTOUT, 10},
		};
		for (int[] q : written) {
			float[][] corners = q[0] < 0 ? new float[][] {{0, 1, 0}, {0, 0, 0}, {1, 0, 1}, {1, 1, 1}} : FACES[q[0]];
			quad(writer, corners, 2, q[2] == ocean ? ocean : q[2], q[1]);
		}
		ByteBuffer mesh = writer.takeCutoutLast();
		int quads = mesh.capacity() / (4 * TerrainVertex.BYTES);
		assertEquals(written.length, quads, "every quad is kept");
		int[] groups = new int[quads];
		int[] kinds = new int[quads];
		for (int quad = 0; quad < quads; quad++) {
			groups[quad] = QuadGroups.of(mesh, quad * 4 * TerrainVertex.BYTES);
			kinds[quad] = QuadWriter.kind(mesh, quad * 4 * TerrainVertex.BYTES);
		}
		// plain: east (7), up (2), other (3), west (0, 5: in the order written); the portal's surface (both, as written);
		// with holes: east (1, 10), other (8), north (6)
		int[] materials = new int[quads];
		for (int quad = 0; quad < quads; quad++)
			materials[quad] = mesh.getShort(quad * 4 * TerrainVertex.BYTES + 6) & 0xFFFF;
		assertArrayEquals(new int[] {7, 2, 3, 0, 5, ocean, ocean, 1, 10, 8, 6}, materials);
		for (int quad = 1; quad < quads; quad++) {
			assertTrue(kinds[quad] >= kinds[quad - 1], "kinds in order");
			if (kinds[quad] == kinds[quad - 1] && kinds[quad] != 1)
				assertTrue(groups[quad] >= groups[quad - 1], "groups in order within a kind");
		}
		SectionMesh section = new SectionMesh(mesh, null, 0);
		assertEquals(5 * 4, section.opaquePlainVertices());
		assertEquals(7 * 4, section.opaqueSolidVertices(), "the tracer's quads with no holes are still in one run");
		int[] ends = section.opaqueGroupEnds();
		// plain: +x [0,1), +y [1,2), +z empty, other [2,3), -z and -y empty, -x [3,5)
		assertArrayEquals(new int[] {1, 2, 2, 3, 3, 3, 7, 9, 9, 9, 10, 11, 11}, ends);
	}

	@Test
	void aRunOfQuadsNotInTheGroupsOrderIsAllInTheGroupDrawnAlways() {
		QuadWriter writer = new QuadWriter(4);
		quad(writer, FACES[5], 2, 1, 0);
		quad(writer, FACES[0], 2, 2, 0);
		quad(writer, FACES[0], 2, 3, TerrainVertex.FLAG_CUTOUT);
		int[] ends = QuadGroups.ends(writer.take(), 3);
		// plain: [0,2) all in the group of others; with holes [2,3) in order, all facing +x
		assertArrayEquals(new int[] {0, 0, 0, 2, 2, 2, 2, 3, 3, 3, 3, 3, 3}, ends);
	}
}
