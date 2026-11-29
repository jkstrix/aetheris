package com.comedymonkey.worldrender.far.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.far.FarTileKey;

/**
 * Made-up terrain for the store's tests and measurements: rolling hills with grass over earth over stone, water in the
 * hollows over sand, bare stone and snow on the heights, and trees whose crowns stand clear of the ground. It is the
 * same wherever it is asked for, so neighbouring chunks join up, and it is meant to be about as hard to store as a
 * real overworld surface: about four runs a column.
 */
final class Terrains {
	static final long GRASS = FarTile.material(0x6DA83C, 0x7A5A3C, 0, 0);
	static final long DIRT = FarTile.material(0x7A5A3C, 0x7A5A3C, 0, 0);
	static final long STONE = FarTile.material(0x7D7D7D, 0x7D7D7D, 0, 0);
	static final long DEEPSLATE = FarTile.material(0x4A4A4E, 0x4A4A4E, 0, 0);
	static final long SAND = FarTile.material(0xDBD3A0, 0xD6CD96, 0, 0);
	static final long WATER = FarTile.material(0x3F76E4, 0x3F76E4, FarTile.MATERIAL_WATER, 0);
	static final long LEAVES = FarTile.material(0x4B8A2A, 0x47832A, FarTile.MATERIAL_FOLIAGE, 0);
	static final long LOG = FarTile.material(0x9A7D4D, 0x6B5331, 0, 0);
	static final long SNOW = FarTile.material(0xF9FEFE, 0xF4FAFA, FarTile.MATERIAL_SNOW, 0);
	static final long PLANKS = FarTile.material(0xA2834F, 0xA2834F, FarTile.MATERIAL_BUILT, 0);
	static final int SEA = 62;

	/** What a column is made of: its runs, highest first, as {bottom, top, material} with the material one of the constants here. */
	interface Columns {
		long[][] at(int x, int z);
	}

	private Terrains() {}

	/** One run of a {@link Columns} column: bottom, top (one above its highest block) and material. */
	static long[] run(int bottom, int top, long material) {
		return new long[] {bottom, top, material};
	}

	/** Ground as the hills have it: a block of the top material, three of earth, then stone, down to y 0. */
	static long[][] ground(int height, long top) {
		return new long[][] {run(height - 1, height, top), run(height - 4, height - 1, DIRT), run(0, height - 4, STONE)};
	}

	/** Builds a tile from columns, with a palette of just the materials used, in the order they are first met. */
	static FarTile tile(FarTileKey key, long stamp, byte kind, Columns columns) {
		List<Long> palette = new ArrayList<>();
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[1024];
		int count = 0;
		for (int z = 0; z < FarTile.SIZE; z++)
			for (int x = 0; x < FarTile.SIZE; x++) {
				starts[z * FarTile.SIZE + x] = count;
				long[][] column = columns.at(x, z);
				for (int i = 0; i < column.length; i++) {
					int material = palette.indexOf(column[i][2]);
					if (material < 0) {
						material = palette.size();
						palette.add(column[i][2]);
					}
					if (count == runs.length)
						runs = Arrays.copyOf(runs, count * 2);
					// full sky light on what is open to the sky, a little under anything else
					runs[count++] = FarTile.run((int) column[i][0], (int) column[i][1], material, i == 0 ? 15 : 4, 0);
				}
			}
		starts[FarTile.COLUMNS] = count;
		return new FarTile(key, starts, Arrays.copyOf(runs, count), palette.stream().mapToLong(Long::longValue).toArray(), stamp, kind);
	}

	/** The level-0 tile of a chunk of the made-up world. */
	static FarTile chunk(int chunkX, int chunkZ, long stamp, byte kind) {
		return tile(new FarTileKey(0, chunkX, chunkZ), stamp, kind, (x, z) -> column(chunkX * 16 + x, chunkZ * 16 + z));
	}

	static FarTile chunk(int chunkX, int chunkZ) {
		return chunk(chunkX, chunkZ, 1000, FarTile.KIND_SEEN);
	}

	static int height(int x, int z) {
		return (int) Math.floor(66 + 34 * noise(x / 160.0, z / 160.0, 1) + 12 * noise(x / 40.0, z / 40.0, 2) + 3 * noise(x / 9.0, z / 9.0, 3));
	}

	private static long[][] column(int x, int z) {
		int height = height(x, z);
		List<long[]> runs = new ArrayList<>();
		if (height < SEA) {
			runs.add(run(height, SEA, WATER));
			runs.add(run(height - 3, height, SAND));
		} else if (height > 98) {
			if (height > 104)
				runs.add(run(height, height + 1, SNOW));
			runs.add(run(0, height, STONE));
			runs.add(run(-64, 0, DEEPSLATE));
			return runs.toArray(long[][]::new);
		} else {
			// a tree in some of the 7 by 7 squares of the world, where the ground suits one
			for (int cellX = Math.floorDiv(x - 2, 7); cellX <= Math.floorDiv(x + 2, 7); cellX++)
				for (int cellZ = Math.floorDiv(z - 2, 7); cellZ <= Math.floorDiv(z + 2, 7); cellZ++) {
					long hash = hash(cellX, cellZ, 4);
					if ((hash & 7) > 2)
						continue;
					int treeX = cellX * 7 + 2 + (int) (hash >>> 8 & 1), treeZ = cellZ * 7 + 2 + (int) (hash >>> 9 & 1);
					int base = height(treeX, treeZ);
					if (base < SEA + 1 || base > 98 || Math.abs(treeX - x) > 2 || Math.abs(treeZ - z) > 2)
						continue;
					int crown = base + 4 + (int) (hash >>> 12 & 1);
					boolean corner = Math.abs(treeX - x) == 2 && Math.abs(treeZ - z) == 2;
					if (crown > height && !corner && runs.isEmpty()) {
						runs.add(run(crown, crown + 3, LEAVES));
						if (treeX == x && treeZ == z)
							runs.add(run(height, crown, LOG));
					}
				}
			runs.add(run(height - 1, height, height <= SEA + 1 ? SAND : GRASS));
			runs.add(run(height - 4, height - 1, DIRT));
		}
		int rock = height < SEA ? height - 3 : height - 4;
		runs.add(run(0, rock, STONE));
		runs.add(run(-64, 0, DEEPSLATE));
		return runs.toArray(long[][]::new);
	}

	/** Smooth noise from -1 to 1. */
	private static double noise(double x, double z, int salt) {
		int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
		double fx = x - x0, fz = z - z0;
		fx = fx * fx * (3 - 2 * fx);
		fz = fz * fz * (3 - 2 * fz);
		double a = unit(x0, z0, salt), b = unit(x0 + 1, z0, salt), c = unit(x0, z0 + 1, salt), d = unit(x0 + 1, z0 + 1, salt);
		return (a + (b - a) * fx) * (1 - fz) + (c + (d - c) * fx) * fz;
	}

	private static double unit(int x, int z, int salt) {
		return (hash(x, z, salt) >>> 11) * (2.0 / (1L << 53)) - 1;
	}

	static long hash(long x, long z, long salt) {
		long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ salt * 0x165667B19E3779F9L;
		h ^= h >>> 29;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 32;
		h *= 0x94D049BB133111EBL;
		return h ^ h >>> 29;
	}

	/** Fails unless the two tiles are the same in everything the contract says a tile has. */
	static void assertSameTile(FarTile expected, FarTile actual) {
		assertEquals(expected.key(), actual.key());
		assertEquals(expected.stamp(), actual.stamp());
		assertEquals(expected.kind(), actual.kind());
		assertArrayEquals(expected.columnStarts(), actual.columnStarts());
		assertArrayEquals(expected.runs(), actual.runs());
		assertArrayEquals(expected.palette(), actual.palette());
	}

	// ---- reading a tile's columns back, for the reduction's tests

	/** The y of the top of a column's highest run, or Integer.MIN_VALUE when it has none. */
	static int top(FarTile tile, int x, int z) {
		return tile.start(x, z) == tile.end(x, z) ? Integer.MIN_VALUE : FarTile.top(tile.run(tile.start(x, z)));
	}

	/** The material of a column's run, counting from the top. */
	static long material(FarTile tile, int x, int z, int run) {
		return tile.material(FarTile.materialOf(tile.run(tile.start(x, z) + run)));
	}

	static int runs(FarTile tile, int x, int z) {
		return tile.end(x, z) - tile.start(x, z);
	}

	/** A column as text, highest run first, for a failed test to show. */
	static String describe(FarTile tile, int x, int z) {
		StringBuilder text = new StringBuilder();
		for (int i = tile.start(x, z); i < tile.end(x, z); i++)
			text.append('[').append(FarTile.bottom(tile.run(i))).append("..").append(FarTile.top(tile.run(i))).append(' ')
				.append(Long.toHexString(tile.material(FarTile.materialOf(tile.run(i))))).append(']');
		return text.toString();
	}
}
