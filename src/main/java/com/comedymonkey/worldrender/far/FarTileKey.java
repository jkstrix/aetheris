package com.comedymonkey.worldrender.far;

/**
 * Which far terrain tile: a square of {@link FarTile#SIZE} by SIZE columns at one level of detail.
 * <p>
 * At level 0 a column is one block square and a tile is exactly one chunk, with the chunk's coordinates. Each level up
 * doubles the column's width: at level n a column is 2^n blocks square, a tile covers 2^n chunks each way, and tile
 * (x, z) covers the four tiles (2x, 2z) to (2x + 1, 2z + 1) of the level below.
 *
 * @param level 0 to {@link #MAX_LEVEL}
 */
public record FarTileKey(int level, int x, int z) {
	public static final int MAX_LEVEL = 8;

	public FarTileKey {
		if (level < 0 || level > MAX_LEVEL)
			throw new IllegalArgumentException("level " + level);
	}

	/** How many blocks wide one column of this tile is. */
	public int columnBlocks() {
		return 1 << level;
	}

	/** How many blocks wide the tile is. */
	public int blocks() {
		return FarTile.SIZE << level;
	}

	/** The block x of the tile's least corner; likewise {@link #blockZ()}. */
	public int blockX() {
		return x * blocks();
	}

	public int blockZ() {
		return z * blocks();
	}

	/** The tile one level up that covers this one. */
	public FarTileKey parent() {
		return new FarTileKey(level + 1, x >> 1, z >> 1);
	}

	/** One of the four tiles one level down that this one covers; which is 0 to 3 (bit 0 east, bit 1 south). */
	public FarTileKey child(int which) {
		return new FarTileKey(level - 1, x * 2 + (which & 1), z * 2 + (which >> 1));
	}

	/** The tile at this level that holds a block. */
	public static FarTileKey containing(int level, int blockX, int blockZ) {
		int shift = level + 4;
		return new FarTileKey(level, blockX >> shift, blockZ >> shift);
	}
}
