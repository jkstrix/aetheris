package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Far terrain as the ray tracer holds it (FarRayMesh; docs/phases/14-far-terrain-in-the-ray-scene.md): which of a patch's
 * quads are kept, that each is wound outwards as the game's are (the tracer passes back faces by, so the winding is what
 * decides which side of a face stops a ray), that its corners and what it says of itself come back as the ray shader takes
 * them apart, and that merging the sides again covers exactly what they covered, no more and no less.
 */
class FarRayMeshTest {
	private static final int GRASS = 0, STONE = 1, LEAVES = 2, WATER = 3, DIRT = 4;
	private static final long[] PALETTE = {FarTile.material(0x60A040, 0x806040, 0, 0), FarTile.material(0x808080, 0x707070, 0, 0),
		FarTile.material(0x308020, 0x287018, FarTile.MATERIAL_FOLIAGE, 0), FarTile.material(0x3050E0, 0x3050E0, FarTile.MATERIAL_WATER, 0),
		FarTile.material(0x866043, 0x866043, 0, 3)};

	private interface Columns {
		long[] at(int x, int z);
	}

	/** A patch of one level from columns, with the ring of tiles round it. */
	private static FarMesher.Mesh mesh(int level, Columns columns) {
		FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
		for (int tileZ = -1; tileZ <= FarMesher.TILES; tileZ++)
			for (int tileX = -1; tileX <= FarMesher.TILES; tileX++) {
				int[] starts = new int[FarTile.COLUMNS + 1];
				List<Long> runs = new ArrayList<>();
				for (int z = 0; z < FarTile.SIZE; z++)
					for (int x = 0; x < FarTile.SIZE; x++) {
						starts[z * FarTile.SIZE + x] = runs.size();
						for (long run : columns.at(tileX * FarTile.SIZE + x, tileZ * FarTile.SIZE + z))
							runs.add(run);
					}
				starts[FarTile.COLUMNS] = runs.size();
				tiles[(tileZ + 1) * FarMesher.INPUT_TILES + tileX + 1] = new FarTile(new FarTileKey(level, tileX, tileZ), starts,
					runs.stream().mapToLong(Long::longValue).toArray(), PALETTE, 0, FarTile.KIND_SEEN);
			}
		return FarMesher.mesh(tiles);
	}

	/**
	 * Ground at 64 (grass on stone), a tower of stone three columns square to 90, a tree's crown of leaves standing clear of
	 * the ground at 72 to 76 on a trunk, and a pool of water.
	 */
	private static final Columns SCENE = (x, z) -> {
		if (x >= 10 && x < 13 && z >= 10 && z < 13)
			return new long[] {FarTile.run(64, 90, STONE, 15, 0)};
		if (x >= 30 && x < 35 && z >= 30 && z < 35)
			return x == 32 && z == 32 ? new long[] {FarTile.run(64, 76, LEAVES, 15, 0)}
				: new long[] {FarTile.run(72, 76, LEAVES, 15, 0), FarTile.run(63, 64, GRASS, 12, 0), FarTile.run(40, 63, DIRT, 0, 0)};
		if (x >= 45 && x < 50 && z >= 5 && z < 9)
			return new long[] {FarTile.run(62, 64, WATER, 15, 0), FarTile.run(40, 62, STONE, 0, 0)};
		return new long[] {FarTile.run(63, 64, GRASS, 15, 0), FarTile.run(40, 63, STONE, 0, 0)};
	};

	/** One quad of a ray mesh, taken apart as the ray shader takes it apart (far/quad.glsl's corners, farMeet's words). */
	private record RayQuad(int[][] corners, int colour, int flags, int sky, int block, int emission, int face) {}

	private static List<RayQuad> quads(FarRayMesh.Mesh mesh) {
		List<RayQuad> out = new ArrayList<>();
		ByteBuffer v = mesh.vertices();
		for (int quad = 0; quad < mesh.quads(); quad++) {
			int[][] corners = new int[4][3];
			int[] data = new int[4];
			for (int corner = 0; corner < 4; corner++) {
				int at = quad * FarRayMesh.QUAD_BYTES + corner * FarRayMesh.VERTEX_BYTES;
				int x = v.getShort(at) & 0xFFFF, y = v.getShort(at + 2) & 0xFFFF, z = v.getShort(at + 4) & 0xFFFF;
				assertEquals(0, x % FarRayMesh.COLUMN_STEP, "a corner is on a whole column");
				assertEquals(0, y % FarRayMesh.Y_STEP, "and on a whole block");
				corners[corner] = new int[] {x / FarRayMesh.COLUMN_STEP, y / FarRayMesh.Y_STEP - FarTile.Y_BIAS, z / FarRayMesh.COLUMN_STEP};
				// (the shader reads the fourth number as the high half of the vertex's second word)
				int word1 = v.getInt(at + 4);
				data[corner] = word1 >>> 16;
			}
			int low = data[0], high = data[1], said = data[2];
			out.add(new RayQuad(corners, (high & 255) << 16 | low, high >>> 8, said & 15, said >> 4 & 15, said >> 8 & 15, said >> 12 & 7));
		}
		return out;
	}

	private static final int[][] OUTWARD = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

	@Test
	void undersidesAndSidesAreKeptAndTopsCurtainsAndWaterLeftOut() {
		FarMesher.Mesh mesh = mesh(0, SCENE);
		FarRayMesh.Mesh rays = FarRayMesh.of(mesh);
		assertNotNull(rays);
		int[] byFace = new int[6];
		for (RayQuad quad : quads(rays)) {
			byFace[quad.face]++;
			assertEquals(0, quad.flags & FarTile.MATERIAL_WATER, "no water");
		}
		assertEquals(0, byFace[FarMesher.FACE_UP], "no tops");
		assertTrue(byFace[FarMesher.FACE_DOWN] > 0, "the crown's underside");
		for (int face = FarMesher.FACE_EAST; face <= FarMesher.FACE_NORTH; face++)
			assertTrue(byFace[face] > 0, "the tower's and the crown's sides facing " + face);
		// what was drawn: tops, curtains and water among it
		boolean curtains = false, water = false, tops = false;
		for (int quad = 0; quad < mesh.count(); quad++) {
			int at = quad * FarMesher.QUAD_BYTES;
			int word0 = mesh.quads().getInt(at), word1 = mesh.quads().getInt(at + 4), word2 = mesh.quads().getInt(at + 8);
			curtains |= FarQuads.curtain(word1);
			water |= (FarQuads.materialFlags(word2) & FarTile.MATERIAL_WATER) != 0;
			tops |= FarQuads.face(word0) == FarMesher.FACE_UP;
			if (FarQuads.curtain(word1) || FarQuads.face(word0) == FarMesher.FACE_UP || (FarQuads.materialFlags(word2) & FarTile.MATERIAL_WATER) != 0)
				assertFalse(FarRayMesh.kept(word0, word1, word2));
		}
		assertTrue(curtains && water && tops, "the scene has each of what is left out");
		// flat ground alone has only tops (and curtains): nothing for the tracer
		assertNull(FarRayMesh.of(mesh(0, (x, z) -> new long[] {FarTile.run(63, 64, GRASS, 15, 0), FarTile.run(40, 63, STONE, 0, 0)})));
	}

	@Test
	void everyQuadIsWoundOutwardsAsTheGamesFacesAre() {
		for (int level : new int[] {0, 2}) {
			for (RayQuad quad : quads(FarRayMesh.of(mesh(level, SCENE)))) {
				int[] a = quad.corners[0], b = quad.corners[1], c = quad.corners[2];
				long ax = b[0] - a[0], ay = b[1] - a[1], az = b[2] - a[2], bx = c[0] - a[0], by = c[1] - a[1], bz = c[2] - a[2];
				long nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
				int[] out = OUTWARD[quad.face];
				assertTrue(nx * out[0] + ny * out[1] + nz * out[2] > 0, "(v1 - v0) x (v2 - v0) points out of the box, face " + quad.face);
				// and the second triangle, 0 2 3, the same way
				int[] d = quad.corners[3];
				long cx = c[0] - a[0], cy = c[1] - a[1], cz = c[2] - a[2], dx = d[0] - a[0], dy = d[1] - a[1], dz = d[2] - a[2];
				long mx = cy * dz - cz * dy, my = cz * dx - cx * dz, mz = cx * dy - cy * dx;
				assertTrue(mx * out[0] + my * out[1] + mz * out[2] > 0, "and so does (v2 - v0) x (v3 - v0)");
				// a quad lies in the plane of its face
				int axis = quad.face < 2 ? 1 : quad.face < 4 ? 0 : 2;
				for (int[] corner : quad.corners)
					assertEquals(a[axis], corner[axis], "flat on its face's plane");
			}
		}
	}

	@Test
	void whatAQuadSaysOfItselfComesBackAsTheShaderReadsIt() {
		// the trunk of the crown (leaves to the ground at 32, 32) is a side of leaves, lit by the ground's 12 under the crown
		boolean leaves = false, stone = false;
		for (RayQuad quad : quads(FarRayMesh.of(mesh(0, SCENE)))) {
			if ((quad.flags & FarTile.MATERIAL_FOLIAGE) != 0) {
				leaves = true;
				assertEquals(0x287018, quad.colour, "the leaves' side colour");
			}
			if (quad.colour == 0x707070) {
				stone = true;
				assertEquals(15, quad.sky, "the tower's sides stand in open air");
				assertEquals(0, quad.block);
				assertEquals(0, quad.emission);
			}
		}
		assertTrue(leaves && stone);
	}

	/** The unit squares (cells) each side face covers, by its face and plane: what a ray can be stopped by on that plane. */
	private static Set<List<Integer>> cells(List<int[][]> sides) {
		Set<List<Integer>> cells = new HashSet<>();
		long area = 0;
		for (int[][] side : sides) {
			int face = side[4][0];
			int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y0 = Integer.MAX_VALUE, y1 = Integer.MIN_VALUE, z0 = Integer.MAX_VALUE, z1 = Integer.MIN_VALUE;
			for (int corner = 0; corner < 4; corner++) {
				x0 = Math.min(x0, side[corner][0]);
				x1 = Math.max(x1, side[corner][0]);
				y0 = Math.min(y0, side[corner][1]);
				y1 = Math.max(y1, side[corner][1]);
				z0 = Math.min(z0, side[corner][2]);
				z1 = Math.max(z1, side[corner][2]);
			}
			boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
			int plane = alongZ ? x0 : z0, from = alongZ ? z0 : x0, to = alongZ ? z1 : x1;
			for (int along = from; along < to; along++)
				for (int y = y0; y < y1; y++) {
					cells.add(List.of(face, plane, along, y));
					area++;
				}
		}
		assertEquals(area, cells.size(), "no two pieces of side cover the same cell");
		return cells;
	}

	@Test
	void aQuadsRecordHoldsWhatItsCornersSayAsTheShaderReadsItThere() {
		// (review RT-A7: the tracer keeps the records and lets the vertices go once a patch is built; the shader reads the
		// colour from the record's first word, corners 0 and 1, and the light and face from its second, corner 2)
		for (int level : new int[] {0, 2}) {
			FarRayMesh.Mesh rays = FarRayMesh.of(mesh(level, SCENE));
			assertNotNull(rays);
			ByteBuffer records = ByteBuffer.allocateDirect(rays.quads() * FarRayMesh.RECORD_BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			FarRayMesh.records(rays.vertices(), rays.quads(), records);
			List<RayQuad> quads = quads(rays);
			for (int quad = 0; quad < rays.quads(); quad++) {
				int first = records.getInt(quad * FarRayMesh.RECORD_BYTES), second = records.getInt(quad * FarRayMesh.RECORD_BYTES + 4);
				int low = first & 0xFFFF, high = first >>> 16, said = second & 0xFFFF;
				RayQuad was = quads.get(quad);
				assertEquals(was.colour, (high & 255) << 16 | low, "the colour, quad " + quad);
				assertEquals(was.flags, high >>> 8, "the material's flags");
				assertEquals(was.sky, said & 15, "sky light");
				assertEquals(was.block, said >> 4 & 15, "block light");
				assertEquals(was.emission, said >> 8 & 15, "light given off");
				assertEquals(was.face, said >> 12 & 7, "the face");
				// every corner's number as it was, corner 3's (which says nothing) among them
				for (int corner = 0; corner < 4; corner++)
					assertEquals(rays.vertices().getShort(quad * FarRayMesh.QUAD_BYTES + corner * FarRayMesh.VERTEX_BYTES + 6),
						records.getShort(quad * FarRayMesh.RECORD_BYTES + corner * 2), "corner " + corner + "'s number");
			}
		}
	}

	@Test
	void mergingTheSidesAgainCoversExactlyWhatTheyCoveredBefore() {
		for (int level = 0; level <= 3; level++)
			for (int patch = 0; patch < 3; patch++) {
				int px = patch * 7 - 5, pz = patch * 3 + 2;
				FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
				for (int tz = 0; tz < FarMesher.INPUT_TILES; tz++)
					for (int tx = 0; tx < FarMesher.INPUT_TILES; tx++)
						tiles[tz * FarMesher.INPUT_TILES + tx] = DevFarSource.tile(new FarTileKey(level, px * FarMesher.TILES + tx - 1, pz * FarMesher.TILES + tz - 1));
				FarMesher.Mesh mesh = FarMesher.mesh(tiles);
				List<int[][]> before = new ArrayList<>(), after = new ArrayList<>();
				int[] corners = new int[12];
				int keptUndersides = 0;
				for (int quad = 0; quad < mesh.count(); quad++) {
					int at = quad * FarMesher.QUAD_BYTES;
					int word0 = mesh.quads().getInt(at), word1 = mesh.quads().getInt(at + 4), word2 = mesh.quads().getInt(at + 8);
					if (FarRayMesh.kept(word0, word1, word2) && FarQuads.face(word0) == FarMesher.FACE_DOWN)
						keptUndersides++;
					if (!FarRayMesh.kept(word0, word1, word2) || FarQuads.face(word0) < FarMesher.FACE_EAST)
						continue;
					FarQuads.corners(word0, word1, corners);
					before.add(new int[][] {{corners[0], corners[1], corners[2]}, {corners[3], corners[4], corners[5]}, {corners[6], corners[7], corners[8]},
						{corners[9], corners[10], corners[11]}, {FarQuads.face(word0)}});
				}
				FarRayMesh.Mesh rays = FarRayMesh.of(mesh);
				int undersides = 0;
				if (rays != null)
					for (RayQuad quad : quads(rays)) {
						if (quad.face < FarMesher.FACE_EAST) {
							undersides++;
							continue;
						}
						after.add(new int[][] {quad.corners[0], quad.corners[1], quad.corners[2], quad.corners[3], {quad.face}});
					}
				String which = "level " + level + ", patch " + px + " " + pz;
				assertEquals(cells(before), cells(after), which + ": the same cells, before and after");
				assertTrue(after.size() <= before.size(), which + ": no more pieces than there were");
				assertEquals(keptUndersides, undersides, which + ": the undersides as they are");
			}
	}
}
