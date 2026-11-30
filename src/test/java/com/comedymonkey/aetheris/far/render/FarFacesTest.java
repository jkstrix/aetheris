package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Which of a patch's quads can face the camera (FarFaces; docs/phases/15-far-terrain-culling-and-shader.md): on real
 * made-up patches at levels 0 to 3, every face's quads come in the order of their planes, and from cameras anywhere round
 * and inside a patch every quad left out is turned away from the camera by more than the block to spare, while those
 * kept include every quad that faces it at all; and the curtains' top is where they reach.
 */
class FarFacesTest {
	private static FarMesher.Mesh patch(int level, int x, int z) {
		FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
		for (int tz = 0; tz < FarMesher.INPUT_TILES; tz++)
			for (int tx = 0; tx < FarMesher.INPUT_TILES; tx++)
				tiles[tz * FarMesher.INPUT_TILES + tx] = DevFarSource.tile(new FarTileKey(level, x * FarMesher.TILES + tx - 1, z * FarMesher.TILES + tz - 1));
		return FarMesher.mesh(tiles);
	}

	/**
	 * How far in front of a quad's plane a place is, along the face's normal, in blocks: above it is positive for a top, east
	 * of it for an east face, and so on. Water's top is drawn a ninth of a block lower, which is counted here.
	 */
	private static double inFront(int face, int word0, int word2, double originX, double originZ, int scale, double x, double y, double z) {
		int plane = FarFaces.plane(face, word0);
		boolean water = (word2 >>> 24 & FarTile.MATERIAL_WATER) != 0;
		return switch (face) {
			case FarMesher.FACE_UP -> y - (plane - (water ? 1.0 / 9 : 0));
			case FarMesher.FACE_DOWN -> plane - y;
			case FarMesher.FACE_EAST -> x - (originX + (double) (plane + 1) * scale);
			case FarMesher.FACE_WEST -> originX + (double) plane * scale - x;
			case FarMesher.FACE_SOUTH -> z - (originZ + (double) (plane + 1) * scale);
			default -> originZ + (double) plane * scale - z;
		};
	}

	@Test
	void everyQuadLeftOutIsTurnedAwayByMoreThanTheBlockToSpare() {
		Random random = new Random(15);
		long kept = 0, leftOut = 0, facing = 0;
		int[][] places = {{0, 0, 0}, {1, 3, -2}, {2, -1, 1}, {3, 0, 2}, {0, 7, 4}, {1, -5, -6}};
		for (int[] place : places) {
			int level = place[0], scale = 1 << level;
			FarMesher.Mesh mesh = patch(level, place[1], place[2]);
			int[] table = FarFaces.table(mesh);
			assertEquals(0x7F, table[8], "every face's quads are in the order of their planes, and the curtains in the order of their lines (level " + level + ")");
			// each curtain quad lies on the line its part of the table says
			int lines = FarFaces.curtainLines(table), curtainsFrom = mesh.faceStarts()[FarMesher.CURTAINS];
			assertTrue(level > 4 || lines > 0, "a patch of level 0 to 4 has lines of curtains");
			for (int line = 0; line < lines; line++) {
				int from = FarFaces.curtainLineStart(table, line), to = line + 1 < lines ? FarFaces.curtainLineStart(table, line + 1) : mesh.count() - curtainsFrom;
				int face = FarFaces.curtainLine(table, line) >>> 16, at = FarFaces.curtainLine(table, line) & 0xFFFF;
				for (int quad = from; quad < to; quad++) {
					int word0 = mesh.quads().getInt((curtainsFrom + quad) * FarMesher.QUAD_BYTES);
					assertEquals(face, FarQuads.face(word0), "the line's way");
					assertEquals(at, FarFaces.plane(face, word0), "the line's column or row");
				}
			}
			double originX = (double) place[1] * FarMesher.COLUMNS * scale, originZ = (double) place[2] * FarMesher.COLUMNS * scale, size = FarMesher.COLUMNS * scale;
			for (int trial = 0; trial < 60; trial++) {
				// round the patch and inside it, low and high; some exactly on a block's edge, and some a block off a plane
				double x = originX + (random.nextDouble() * 3 - 1) * size, z = originZ + (random.nextDouble() * 3 - 1) * size;
				double y = mesh.minY() - 20 + random.nextDouble() * (mesh.maxY() - mesh.minY() + 40);
				if (trial % 5 == 0) {
					x = Math.floor(x);
					y = Math.floor(y);
				}
				if (trial % 7 == 0)
					y = mesh.minY() + random.nextInt(Math.max(1, mesh.maxY() - mesh.minY())) + 1;
				for (int face = 0; face < 6; face++) {
					int first = mesh.faceStarts()[face], count = mesh.faceStarts()[face + 1] - first;
					long run = FarFaces.front(table, face, count, originX, originZ, scale, x, y, z);
					int from = (int) (run >>> 32), to = (int) run;
					assertTrue(0 <= from && from <= to && to <= count, "a run within the face: " + from + " to " + to + " of " + count);
					for (int quad = 0; quad < count; quad++) {
						int at = (first + quad) * FarMesher.QUAD_BYTES;
						double ahead = inFront(face, mesh.quads().getInt(at), mesh.quads().getInt(at + 8), originX, originZ, scale, x, y, z);
						if (quad >= from && quad < to) {
							kept++;
						} else {
							leftOut++;
							assertTrue(ahead < -FarFaces.SPARE + 1e-9, "a quad left out is turned away by more than the block to spare: face " + face + ", " + ahead);
						}
						facing += ahead > 0 ? 1 : 0;
					}
				}
			}
		}
		assertTrue(leftOut > kept / 4, "a good share is left out from these places: " + leftOut + " of " + (kept + leftOut));
		assertTrue(kept >= facing, "every quad facing the camera is among those kept");
	}

	@Test
	void aTableOfNothingOrNoneKeepsEveryFaceWhole() {
		assertEquals(17, FarFaces.front(null, FarMesher.FACE_UP, 17, 0, 0, 1, 0, -500, 0));
		int[] unordered = new int[9];
		unordered[7] = 9;
		assertEquals(9, FarFaces.front(unordered, FarMesher.FACE_EAST, 9, 0, 0, 1, -1000, 0, 0), "a face not known to be in order is kept whole");
	}

	@Test
	void theCurtainsTopIsWhereTheyReach() {
		FarMesher.Mesh mesh = patch(0, 2, -1);
		int top = -FarTile.Y_BIAS, curtains = 0;
		for (int quad = mesh.faceStarts()[FarMesher.CURTAINS]; quad < mesh.count(); quad++) {
			int[] corners = new int[12];
			FarQuads.corners(mesh.quads().getInt(quad * FarMesher.QUAD_BYTES), mesh.quads().getInt(quad * FarMesher.QUAD_BYTES + 4), corners);
			for (int c = 0; c < 4; c++)
				top = Math.max(top, corners[c * 3 + 1]);
			curtains++;
		}
		assertTrue(curtains > 0, "the patch has curtains");
		assertEquals(top, FarFaces.curtainTop(mesh));
	}
}
