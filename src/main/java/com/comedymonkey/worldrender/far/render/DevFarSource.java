package com.comedymonkey.worldrender.far.render;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.far.FarTileKey;
import com.comedymonkey.worldrender.far.FarTileSource;

/**
 * A made-up world for developing far terrain against, used only when the game is started with
 * {@code -Dworldrender.devFar=true} and never in normal play. It has in it what far terrain finds hard: rolling hills,
 * terraced cliffs whose faces show their layers, forests of trees whose crowns stand clear of the ground, ledges that
 * hang over lower ground, lakes with shallows and beaches, mountains with snow on them, and towers with a walkway that
 * juts out round the top.
 * <p>
 * Every level is made from level 0 honestly: a coarse column is one of the level-0 columns it covers, whole, with its
 * gaps (the tallest of them; or water, where at least half of them are water). So what the renderer is given at a
 * coarse level is what a real store could give it, not a smooth function sampled coarsely.
 * <p>
 * Levels above {@link #MOST_LEVEL} are not made (a tile there covers millions of blocks to work through): asked for one,
 * it answers that there is none.
 */
public final class DevFarSource implements FarTileSource, AutoCloseable {
	public static final boolean ENABLED = Boolean.getBoolean("worldrender.devFar");
	public static final int MOST_LEVEL = 5;
	public static final int SEA = 62;

	static final int GRASS = 0, DIRT = 1, STONE = 2, PALE = 3, RUST = 4, SAND = 5, WATER = 6, LOG = 7, LEAVES = 8, DARK_LEAVES = 9, SNOW = 10, BRICK = 11,
		GRAVEL = 12;
	private static final long[] PALETTE = {
		FarTile.material(0x79C05A, 0x6B8F45, 0, 0), FarTile.material(0x866043, 0x866043, 0, 0), FarTile.material(0x7D7D7D, 0x7D7D7D, 0, 0),
		FarTile.material(0xA9A294, 0xA9A294, 0, 0), FarTile.material(0x9A5A3C, 0x9A5A3C, 0, 0), FarTile.material(0xDBCFA3, 0xDBCFA3, 0, 0),
		FarTile.material(0x3F76E4, 0x3F76E4, FarTile.MATERIAL_WATER, 0), FarTile.material(0x9A7D4D, 0x6B5130, 0, 0),
		FarTile.material(0x4E9A2E, 0x4E9A2E, FarTile.MATERIAL_FOLIAGE, 0), FarTile.material(0x2F6B3A, 0x2F6B3A, FarTile.MATERIAL_FOLIAGE, 0),
		FarTile.material(0xF4FAFA, 0xF4FAFA, FarTile.MATERIAL_SNOW, 0), FarTile.material(0x8A8A80, 0x7A7A72, FarTile.MATERIAL_BUILT, 0),
		FarTile.material(0x837F7E, 0x837F7E, 0, 0)};

	/** Trees stand one to a cell of this many blocks, where there is forest; towers one to a much larger cell. */
	private static final int TREE_CELL = 7, TOWER_CELL = 384;
	/** How far outside a tile's own ground its heights are worked out, for the trees and ledges that reach into it. */
	private static final int MARGIN = 8;
	private static final int HELD = 6000;

	private final ExecutorService pool;
	private final Map<FarTileKey, CompletableFuture<FarTile>> held = new LinkedHashMap<>(256, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<FarTileKey, CompletableFuture<FarTile>> eldest) {
			return size() > HELD;
		}
	};

	public DevFarSource() {
		AtomicInteger named = new AtomicInteger();
		pool = Executors.newFixedThreadPool(Math.max(2, Runtime.getRuntime().availableProcessors() / 2), task -> {
			Thread thread = new Thread(task, "WorldRender made-up far terrain " + named.incrementAndGet());
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
	}

	@Override
	public CompletableFuture<FarTile> request(FarTileKey key) {
		if (key.level() > MOST_LEVEL)
			return CompletableFuture.completedFuture(null);
		synchronized (held) {
			return held.computeIfAbsent(key, wanted -> CompletableFuture.supplyAsync(() -> tile(wanted), pool));
		}
	}

	/** Nothing here ever changes. */
	@Override
	public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
		return () -> {};
	}

	@Override
	public void close() {
		pool.shutdownNow();
	}

	// ---- the shape of the land

	private static int hash(int x, int z, int salt) {
		int h = x * 0x27D4EB2D ^ z * 0x165667B1 ^ salt * 0x9E3779B9;
		h ^= h >>> 15;
		h *= 0x2C1B3C6D;
		h ^= h >>> 12;
		h *= 0x297A2D39;
		return h ^ h >>> 15;
	}

	private static double unit(int x, int z, int salt) {
		return (hash(x, z, salt) >>> 8) / 16777216.0;
	}

	private static double noise(double x, double z, int salt) {
		int cellX = (int) Math.floor(x), cellZ = (int) Math.floor(z);
		double inX = x - cellX, inZ = z - cellZ;
		inX = inX * inX * (3 - 2 * inX);
		inZ = inZ * inZ * (3 - 2 * inZ);
		double north = unit(cellX, cellZ, salt) + (unit(cellX + 1, cellZ, salt) - unit(cellX, cellZ, salt)) * inX;
		double south = unit(cellX, cellZ + 1, salt) + (unit(cellX + 1, cellZ + 1, salt) - unit(cellX, cellZ + 1, salt)) * inX;
		return north + (south - north) * inZ;
	}

	private static double rough(double x, double z, int salt) {
		return noise(x, z, salt) * 0.5 + noise(x * 2.1, z * 2.1, salt + 1) * 0.27 + noise(x * 4.3, z * 4.3, salt + 2) * 0.15 + noise(x * 8.7, z * 8.7, salt + 3) * 0.08;
	}

	private static double ease(double from, double to, double value) {
		double t = Math.min(1, Math.max(0, (value - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	/** How high the ground is at a block (one above its top block's y). */
	static int ground(int x, int z) {
		double hills = rough(x / 170.0, z / 170.0, 11);
		double height = 54 + hills * 44 + noise(x / 23.0, z / 23.0, 17) * 5;
		// basins that fill with water
		double basin = rough(x / 310.0 + 50, z / 310.0, 23);
		height -= ease(0.44, 0.24, basin) * 34;
		// mountains, sharp along their ridges
		double range = ease(0.50, 0.72, rough(x / 900.0, z / 900.0 + 9, 31));
		double ridge = 1 - Math.abs(rough(x / 260.0, z / 260.0, 37) * 2 - 1);
		height += range * (40 + 170 * ridge * ridge);
		// country cut into terraces: flat steps with steep faces between them
		double terraced = ease(0.50, 0.58, rough(x / 520.0 + 200, z / 520.0 - 70, 41));
		if (terraced > 0) {
			double lifted = height + terraced * hills * 40;
			double step = Math.floor(lifted / 16), within = lifted / 16 - step;
			height += (step * 16 + 16 * ease(0.78, 0.97, within) - height) * terraced;
		}
		return (int) Math.round(height);
	}

	/** Where trees grow thickly, 0 to 1. */
	private static double forest(int x, int z) {
		return ease(0.42, 0.6, rough(x / 240.0 - 30, z / 240.0 + 80, 53));
	}

	/** The level-0 columns of a square of ground, with what stands on them. */
	private static final class Land {
		final int fromX, fromZ, size;
		final short[] ground;
		// leaves over a column: from leafBottom up to leafTop, 0 for none; a trunk up to trunkTop
		final short[] leafBottom, leafTop, trunkTop, leafKind;
		// a tower's wall up to towerTop; its walkway from walkBottom to walkTop
		final short[] towerTop, walkBottom, walkTop;
		// a ledge hanging over the column: from ledgeBottom to ledgeTop
		final short[] ledgeBottom, ledgeTop;

		Land(int fromX, int fromZ, int size) {
			this.fromX = fromX;
			this.fromZ = fromZ;
			this.size = size;
			int cells = size * size;
			ground = new short[cells];
			leafBottom = new short[cells];
			leafTop = new short[cells];
			trunkTop = new short[cells];
			leafKind = new short[cells];
			towerTop = new short[cells];
			walkBottom = new short[cells];
			walkTop = new short[cells];
			ledgeBottom = new short[cells];
			ledgeTop = new short[cells];
			for (int z = 0; z < size; z++)
				for (int x = 0; x < size; x++)
					ground[z * size + x] = (short) DevFarSource.ground(fromX + x, fromZ + z);
			ledges();
			trees();
			towers();
		}

		boolean inside(int x, int z) {
			return x >= fromX && z >= fromZ && x < fromX + size && z < fromZ + size;
		}

		int at(int x, int z) {
			return (z - fromZ) * size + x - fromX;
		}

		/** Where a terrace's face is high, its top juts out three blocks over the ground below. */
		private void ledges() {
			for (int z = 3; z < size - 3; z++)
				for (int x = 3; x < size - 3; x++) {
					int cell = z * size + x, here = ground[cell];
					if (noise((fromX + x) / 90.0, (fromZ + z) / 90.0, 61) < 0.45)
						continue;
					int highest = here;
					for (int reach = 1; reach <= 3; reach++)
						highest = Math.max(highest, Math.max(Math.max(ground[cell - reach], ground[cell + reach]), Math.max(ground[cell - reach * size], ground[cell + reach * size])));
					if (highest - here >= 9) {
						ledgeTop[cell] = (short) highest;
						ledgeBottom[cell] = (short) (highest - 3);
					}
				}
		}

		private void trees() {
			for (int cellZ = Math.floorDiv(fromZ, TREE_CELL); cellZ <= Math.floorDiv(fromZ + size - 1, TREE_CELL); cellZ++)
				for (int cellX = Math.floorDiv(fromX, TREE_CELL); cellX <= Math.floorDiv(fromX + size - 1, TREE_CELL); cellX++) {
					int x = cellX * TREE_CELL + 1 + Math.floorMod(hash(cellX, cellZ, 71), TREE_CELL - 2), z = cellZ * TREE_CELL + 1 + Math.floorMod(hash(cellX, cellZ, 73), TREE_CELL - 2);
					// only trees whose whole crown is inside what was worked out, so that a tile and its neighbour agree
					if (!inside(x - 3, z - 3) || !inside(x + 3, z + 3))
						continue;
					double thick = forest(x, z);
					if (unit(cellX, cellZ, 79) > 0.08 + thick * 0.8)
						continue;
					int base = ground[at(x, z)];
					if (base <= SEA + 1 || base > 150 || ledgeTop[at(x, z)] != 0)
						continue;
					// not on a face
					if (Math.abs(ground[at(x + 1, z)] - base) > 2 || Math.abs(ground[at(x, z + 1)] - base) > 2)
						continue;
					boolean dark = unit(cellX, cellZ, 83) < 0.3;
					int trunk = (dark ? 6 : 4) + Math.floorMod(hash(cellX, cellZ, 89), 3);
					trunkTop[at(x, z)] = (short) (base + trunk);
					for (int dz = -2; dz <= 2; dz++)
						for (int dx = -2; dx <= 2; dx++) {
							int wide = Math.max(Math.abs(dx), Math.abs(dz));
							// the crown's corners are missing, some of them
							if (wide == 2 && Math.abs(dx) == Math.abs(dz) && (hash(x + dx, z + dz, 97) & 1) == 0)
								continue;
							int cell = at(x + dx, z + dz);
							int bottom = base + trunk - (dark ? 3 : 2), top = base + trunk + (wide <= 1 ? 2 : 0);
							if (dx == 0 && dz == 0)
								bottom = base + trunk;
							if (leafTop[cell] == 0 || top > leafTop[cell]) {
								leafBottom[cell] = (short) (leafTop[cell] == 0 ? bottom : Math.min(bottom, leafBottom[cell]));
								leafTop[cell] = (short) top;
								leafKind[cell] = (short) (dark ? DARK_LEAVES : LEAVES);
							}
						}
				}
		}

		private void towers() {
			for (int cellZ = Math.floorDiv(fromZ, TOWER_CELL); cellZ <= Math.floorDiv(fromZ + size - 1, TOWER_CELL); cellZ++)
				for (int cellX = Math.floorDiv(fromX, TOWER_CELL); cellX <= Math.floorDiv(fromX + size - 1, TOWER_CELL); cellX++) {
					int x = cellX * TOWER_CELL + 40 + Math.floorMod(hash(cellX, cellZ, 101), TOWER_CELL - 80), z = cellZ * TOWER_CELL + 40 + Math.floorMod(hash(cellX, cellZ, 103), TOWER_CELL - 80);
					int base = DevFarSource.ground(x, z);
					if (base <= SEA)
						continue;
					for (int dz = -5; dz <= 5; dz++)
						for (int dx = -5; dx <= 5; dx++) {
							if (!inside(x + dx, z + dz))
								continue;
							int cell = at(x + dx, z + dz), wide = Math.max(Math.abs(dx), Math.abs(dz));
							leafTop[cell] = trunkTop[cell] = 0;
							if (wide <= 3) {
								towerTop[cell] = (short) (base + 46 + (wide == 3 && (dx + dz & 1) == 0 ? 2 : 0));
							} else {
								walkBottom[cell] = (short) (base + 38);
								walkTop[cell] = (short) (base + (wide == 5 ? 41 : 39));
							}
						}
				}
		}

		/** One above the highest thing in a column. */
		int top(int cell) {
			int top = Math.max(ground[cell], SEA);
			top = Math.max(top, Math.max(leafTop[cell], trunkTop[cell]));
			top = Math.max(top, Math.max(towerTop[cell], walkTop[cell]));
			return Math.max(top, ledgeTop[cell]);
		}

		boolean water(int cell) {
			return ground[cell] < SEA && top(cell) == SEA;
		}

		/**
		 * Writes a column's runs, highest first.
		 *
		 * @param reach how far the column's neighbours are, in blocks: the ground is recorded as deep as the lowest of them
		 * @return how many
		 */
		int column(int cell, int reach, long[] into) {
			int count = 0, height = ground[cell];
			int x = cell % size, z = cell / size;
			int lowest = height;
			for (int side = 0; side < 4; side++) {
				int nx = Math.min(size - 1, Math.max(0, x + (side == 0 ? reach : side == 1 ? -reach : 0))), nz = Math.min(size - 1, Math.max(0, z + (side == 2 ? reach : side == 3 ? -reach : 0)));
				lowest = Math.min(lowest, ground[nz * size + nx]);
			}
			int floor = Math.min(height - 6, lowest - 2);
			// how much of the sky's light reaches the ground: less under leaves, little under stone
			int sky = 15;
			// (one thing to a column, so that its runs cannot run into one another)
			if (walkTop[cell] != 0 && walkBottom[cell] > height) {
				into[count++] = FarTile.run(walkBottom[cell], walkTop[cell], BRICK, 15, 0);
				sky = 7;
			} else if (towerTop[cell] > Math.max(height, SEA)) {
				// (a wall that stands in water stands on the water's run)
				into[count++] = FarTile.run(Math.max(height, SEA), towerTop[cell], BRICK, 15, 0);
				sky = 0;
			} else if (ledgeTop[cell] != 0 && ledgeBottom[cell] > SEA) {
				count = strata(ledgeBottom[cell], ledgeTop[cell], true, 15, into, count);
				sky = 8;
			} else if (height >= SEA) {
				int leavesFrom = Math.max(leafBottom[cell], trunkTop[cell] != 0 ? trunkTop[cell] : height + 1);
				if (leafTop[cell] > leavesFrom) {
					into[count++] = FarTile.run(leavesFrom, leafTop[cell], leafKind[cell], 15, 0);
					sky = 12;
				}
				if (trunkTop[cell] > height)
					into[count++] = FarTile.run(height, trunkTop[cell], LOG, sky, 0);
			}
			if (height < SEA) {
				into[count++] = FarTile.run(height, SEA, WATER, 15, 0);
				into[count++] = FarTile.run(height - 3, height, height < SEA - 5 ? GRAVEL : SAND, Math.max(0, 15 - (SEA - height) * 2), 0);
				into[count++] = FarTile.run(floor - 3, height - 3, STONE, 0, 0);
				return count;
			}
			return strata(floor, height, false, sky, into, count);
		}

		/** The ground from a floor up to a top: its covering, earth under that, and then layers of rock by height. */
		private int strata(int floor, int top, boolean bare, int sky, long[] into, int count) {
			int at = top;
			if (!bare) {
				if (top <= SEA + 2) {
					into[count++] = FarTile.run(top - 3, top, SAND, sky, 0);
					at = top - 3;
				} else if (top > 168) {
					into[count++] = FarTile.run(top - 2, top, SNOW, sky, 0);
					at = top - 2;
				} else if (top > 132) {
					// bare rock between the grass and the snow
					at = top;
				} else {
					into[count++] = FarTile.run(top - 1, top, GRASS, sky, 0);
					into[count++] = FarTile.run(top - 4, top - 1, DIRT, 0, 0);
					at = top - 4;
				}
			}
			// rock in layers five blocks thick, the same at one height everywhere, as rock is
			while (at > floor) {
				int layer = Math.floorDiv(at - 1, 5), bottom = Math.max(floor, layer * 5);
				int kind = Math.floorMod(hash(layer, 0, 107), 5);
				into[count++] = FarTile.run(bottom, at, kind == 0 ? PALE : kind == 1 ? RUST : STONE, at == top ? sky : 0, 0);
				at = bottom;
			}
			return count;
		}
	}

	/** Makes a tile: every column of it one of the level-0 columns it covers. */
	static FarTile tile(FarTileKey key) {
		int span = key.columnBlocks();
		Land land = new Land(key.blockX() - MARGIN, key.blockZ() - MARGIN, key.blocks() + 2 * MARGIN);
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * 8], column = new long[96];
		int count = 0;
		for (int z = 0; z < FarTile.SIZE; z++)
			for (int x = 0; x < FarTile.SIZE; x++) {
				int chosen = -1, chosenTop = Integer.MIN_VALUE, wet = 0, wetCell = -1;
				for (int dz = 0; dz < span; dz++)
					for (int dx = 0; dx < span; dx++) {
						int cell = (MARGIN + z * span + dz) * land.size + MARGIN + x * span + dx, top = land.top(cell);
						if (land.water(cell)) {
							wet++;
							if (wetCell < 0)
								wetCell = cell;
						}
						if (top > chosenTop) {
							chosenTop = top;
							chosen = cell;
						}
					}
				if (wet * 2 >= span * span)
					chosen = wetCell;
				int length = land.column(chosen, span, column);
				if (count + length > runs.length)
					runs = java.util.Arrays.copyOf(runs, Math.max(runs.length * 2, count + length));
				System.arraycopy(column, 0, runs, count, length);
				starts[z * FarTile.SIZE + x] = count;
				count += length;
			}
		starts[FarTile.COLUMNS] = count;
		return new FarTile(key, starts, java.util.Arrays.copyOf(runs, count), PALETTE, 0, FarTile.KIND_GENERATED);
	}
}
