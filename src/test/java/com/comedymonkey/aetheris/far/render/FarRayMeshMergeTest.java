package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.render.FarRayMesh.Mesh;

/**
 * FarRayMesh.of as it is now, allocating nothing but its result (review FAR7), against the way it was before, kept here
 * as it was ({@link Before}): over made-up patches of every kind, flat, hilly, with overhangs, water, leaves, shade and
 * light, at several levels, the two give the same quads in the same order, byte for byte.
 */
class FarRayMeshMergeTest {
	private static final long[] PALETTE = {FarTile.material(0x60A040, 0x806040, 0, 0), FarTile.material(0x808080, 0x707070, 0, 0),
		FarTile.material(0x308020, 0x287018, FarTile.MATERIAL_FOLIAGE, 0), FarTile.material(0x3050E0, 0x3050E0, FarTile.MATERIAL_WATER, 0),
		FarTile.material(0x866043, 0x866043, 0, 3), FarTile.material(0xFF6010, 0xFF6010, FarTile.MATERIAL_LIQUID, 15)};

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

	/** A made-up world: ground of a few heights, often the same over several columns, with now and then a ledge, a pool or a lamp. */
	private static Columns world(long seed, int steps, double overhangs) {
		return (x, z) -> {
			Random random = new Random(seed * 1_000_003L + (x + 1000) * 4099L + z + 1000);
			// heights in steps that hold over runs of columns, so that pieces of side line up and are merged
			int ground = 60 + (Math.floorDiv(x, 3) * 7 + Math.floorDiv(z, 5) * 3 & 7) * steps + (random.nextInt(9) == 0 ? random.nextInt(4) : 0);
			int surface = Math.floorMod(x * 31 + z * 17, 5) == 0 ? 2 : random.nextInt(6) == 0 ? 4 : 0;
			int sky = Math.floorMod(x + z, 3) == 0 ? 15 : 12 + random.nextInt(4), block = random.nextInt(8) == 0 ? 9 : 0;
			List<Long> runs = new ArrayList<>();
			if (random.nextDouble() < overhangs) {
				// a ledge standing clear of the ground
				int under = ground + 3 + random.nextInt(4);
				runs.add(FarTile.run(under, under + 1 + random.nextInt(5), random.nextBoolean() ? 1 : 2, sky, block));
			}
			if (Math.floorMod(x * 7 + z * 13, 41) < 3) {
				runs.add(FarTile.run(ground - 1, ground + 1, 3, 15, 0));
				runs.add(FarTile.run(ground - 30, ground - 1, 1, 0, 0));
			} else {
				runs.add(FarTile.run(ground - 1, ground, Math.floorMod(x - z, 53) == 0 ? 5 : surface, sky, block));
				runs.add(FarTile.run(ground - 4, ground - 1, 4, sky / 2, 0));
				runs.add(FarTile.run(ground - 40, ground - 4, 1, 0, 0));
			}
			return runs.stream().mapToLong(Long::longValue).toArray();
		};
	}

	private static void same(FarMesher.Mesh mesh, String what) {
		Mesh before = Before.of(mesh), now = FarRayMesh.of(mesh);
		if (before == null) {
			assertNull(now, what + ": nothing kept");
			return;
		}
		assertEquals(before.quads(), now.quads(), what + ": as many quads");
		ByteBuffer a = before.vertices(), b = now.vertices();
		assertEquals(ByteOrder.LITTLE_ENDIAN, b.order());
		assertEquals(a.capacity(), b.capacity());
		for (int i = 0; i < a.capacity(); i++)
			assertEquals(a.get(i), b.get(i), what + ": byte " + i + " (quad " + i / FarRayMesh.QUAD_BYTES + ")");
	}

	@Test
	void theQuadsAreThoseOfBeforeQuadForQuad() {
		int compared = 0, merged = 0;
		for (int level = 0; level <= 3; level++)
			for (long seed = 1; seed <= 6; seed++) {
				FarMesher.Mesh mesh = mesh(level, world(seed, (int) seed, seed % 3 == 0 ? 0 : 0.03 * seed));
				same(mesh, "level " + level + ", world " + seed);
				Mesh rays = FarRayMesh.of(mesh);
				compared++;
				if (rays != null) {
					int sides = 0;
					for (int quad = 0; quad < mesh.count(); quad++) {
						int at = quad * FarMesher.QUAD_BYTES;
						int word0 = mesh.quads().getInt(at), word1 = mesh.quads().getInt(at + 4), word2 = mesh.quads().getInt(at + 8);
						sides += FarRayMesh.kept(word0, word1, word2) ? 1 : 0;
					}
					merged += sides - rays.quads();
				}
			}
		assertTrue(compared == 24 && merged > 1000, "the patches had pieces of side to merge: " + merged);
		// and flat ground, which keeps nothing; a patch the same thread meshes again after a larger one, with less in it
		same(mesh(0, (x, z) -> new long[] {FarTile.run(63, 64, 0, 15, 0), FarTile.run(40, 63, 1, 0, 0)}), "flat");
		same(mesh(1, world(9, 1, 0.5)), "overhangs everywhere");
		same(mesh(0, world(2, 2, 0)), "smaller again");
	}

	/** FarRayMesh.of as it was before review FAR7, for the comparison. */
	private static final class Before {
		private static final int VERTEX_BYTES = FarRayMesh.VERTEX_BYTES, QUAD_BYTES = FarRayMesh.QUAD_BYTES, COLUMN_STEP = FarRayMesh.COLUMN_STEP,
			Y_STEP = FarRayMesh.Y_STEP;
		private static final int[][] OUTWARD = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

		private static boolean kept(int word0, int word1, int word2) {
			return FarRayMesh.kept(word0, word1, word2);
		}

		public static Mesh of(FarMesher.Mesh mesh) {
			ByteBuffer from = mesh.quads();
			// each kept quad as five words: the four of the quad and its area, sides merged, the rest as they are
			java.util.List<long[]> sides = new java.util.ArrayList<>();
			java.util.List<int[]> others = new java.util.ArrayList<>();
			for (int quad = 0; quad < mesh.count(); quad++) {
				int at = quad * FarMesher.QUAD_BYTES;
				int word0 = from.getInt(at), word1 = from.getInt(at + 4), word2 = from.getInt(at + 8), word3 = from.getInt(at + 12);
				if (!kept(word0, word1, word2))
					continue;
				if (FarQuads.face(word0) >= FarMesher.FACE_EAST)
					sides.add(piece(word0, word1, word2, word3));
				else
					others.add(new int[] {word0, word1, word2, word3});
			}
			merge(sides);
			int count = sides.size() + others.size();
			if (count == 0)
				return null;
			ByteBuffer out = ByteBuffer.allocateDirect(count * QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
			int[] corners = new int[12];
			int written = 0;
			for (int[] quad : others)
				write(out, written++, quad[0], quad[1], quad[2], quad[3], corners);
			for (long[] side : sides) {
				boolean alongZ = side[5] == FarMesher.FACE_EAST || side[5] == FarMesher.FACE_WEST;
				long x = alongZ ? side[0] : side[1], z = alongZ ? side[1] : side[0];
				write(out, written++, (int) (x | z << 6 | side[2] + FarTile.Y_BIAS << 12 | side[5] << 25), (int) (side[4] - side[2] << 6 | side[3] - 1), (int) side[6],
					(int) side[7], corners);
			}
			return new Mesh(out, count);
		}

		/**
		 * A piece of side as numbers merging works on: its line (columns, across the face), where it starts along the line and
		 * how far it goes (columns), its bottom and top (blocks), its face, and words 2 and 3 of the quad it came from, and its
		 * area. For a side facing east or west the line is x and it runs along z; facing south or north, the line is z and it
		 * runs along x.
		 */
		private static long[] piece(int word0, int word1, int word2, int word3) {
			int face = FarQuads.face(word0), x = word0 & 63, z = word0 >>> 6 & 63, y = (word0 >>> 12 & 8191) - FarTile.Y_BIAS;
			int along = (word1 & 63) + 1, across = word1 >>> 6 & 8191;
			boolean alongZ = face == FarMesher.FACE_EAST || face == FarMesher.FACE_WEST;
			return new long[] {alongZ ? x : z, alongZ ? z : x, y, along, y + across, face, word2 & 0xFFFFFFFFL, word3 & 0xFFFFFFFFL, (long) along * across};
		}

		/** Merges pieces of side: those stacked with the same extent along their line, then those side by side with the same heights. */
		private static void merge(java.util.List<long[]> pieces) {
			// [0] line, [1] start along it, [2] bottom, [3] length along it, [4] top, [5] face; [8] the largest piece's area
			for (int pass = 0; pass < 2; pass++) {
				pieces.sort(java.util.Comparator.<long[]>comparingLong(p -> p[5]).thenComparingLong(p -> p[0]).thenComparingLong(p -> p[1]).thenComparingLong(p -> p[3])
					.thenComparingLong(p -> p[2]));
				join(pieces, true);
				pieces.sort(java.util.Comparator.<long[]>comparingLong(p -> p[5]).thenComparingLong(p -> p[0]).thenComparingLong(p -> p[2]).thenComparingLong(p -> p[4])
					.thenComparingLong(p -> p[1]));
				join(pieces, false);
			}
		}

		/** Joins neighbours in the list's order: one on top of the other ({@code upwards}), or one after the other along the line. */
		private static void join(java.util.List<long[]> pieces, boolean upwards) {
			java.util.List<long[]> joined = new java.util.ArrayList<>(pieces.size());
			long[] open = null;
			for (long[] next : pieces) {
				boolean same = open != null && open[5] == next[5] && open[0] == next[0];
				boolean fits = same && (upwards ? open[1] == next[1] && open[3] == next[3] && open[4] == next[2]
					: open[2] == next[2] && open[4] == next[4] && open[1] + open[3] == next[1] && open[3] + next[3] <= FarMesher.COLUMNS);
				if (fits && (upwards ? next[4] - open[2] <= 8191 : true)) {
					if (next[8] > open[8]) {
						open[6] = next[6];
						open[7] = next[7];
						open[8] = next[8];
					}
					if (upwards)
						open[4] = next[4];
					else
						open[3] += next[3];
					continue;
				}
				if (open != null)
					joined.add(open);
				open = next.clone();
			}
			if (open != null)
				joined.add(open);
			pieces.clear();
			pieces.addAll(joined);
		}

		/** Writes one quad's four corners, wound outwards, with what it says of itself spread over them. */
		private static void write(ByteBuffer out, int written, int word0, int word1, int word2, int word3, int[] corners) {
			int face = FarQuads.face(word0);
			FarQuads.corners(word0, word1, corners);
			// wound outwards: if the corners go round the other way, the second and fourth change places
			if (outward(corners, face) < 0)
				for (int axis = 0; axis < 3; axis++) {
					int kept = corners[3 + axis];
					corners[3 + axis] = corners[9 + axis];
					corners[9 + axis] = kept;
				}
			int colour = word2 & 0xFFFFFF;
			int[] data = {colour & 0xFFFF, colour >>> 16 | FarQuads.materialFlags(word2) << 8, (word3 & 15) | (word3 >>> 4 & 15) << 4 | FarQuads.emission(word3) << 8 | face << 12,
				0};
			for (int corner = 0; corner < 4; corner++) {
				int to = written * QUAD_BYTES + corner * VERTEX_BYTES;
				out.putShort(to, (short) (corners[corner * 3] * COLUMN_STEP));
				out.putShort(to + 2, (short) ((Math.min(Math.max(corners[corner * 3 + 1], -FarTile.Y_BIAS), FarTile.Y_BIAS - 1) + FarTile.Y_BIAS) * Y_STEP));
				out.putShort(to + 4, (short) (corners[corner * 3 + 2] * COLUMN_STEP));
				out.putShort(to + 6, (short) data[corner]);
			}
		}

		/** Which way the corners go round, against the face's outward normal: above 0 outwards. */
		static long outward(int[] c, int face) {
			long ax = c[3] - c[0], ay = c[4] - c[1], az = c[5] - c[2], bx = c[6] - c[0], by = c[7] - c[1], bz = c[8] - c[2];
			long nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
			int[] out = OUTWARD[face];
			return nx * out[0] + ny * out[1] + nz * out[2];
		}
	}
}
