package com.comedymonkey.aetheris.far;

/**
 * One tile of far terrain: for each of its SIZE by SIZE columns, the runs of solid stuff in that column from the top
 * down, with the gaps between them kept. Keeping the gaps is the point: a tree is a run of leaves, a gap, then the
 * ground, not a pillar from crown to floor; an overhang, a floating island and the roof of a cave mouth all survive.
 * <p>
 * Immutable once built, and safe to hand between threads. Nothing in it refers to the game: materials are colours and
 * flags (see {@link #palette}), so a tile can be stored, sent over a network and drawn without the game's registries.
 * docs/architecture/14-own-far-terrain.md is the contract; this class, FarTileKey, FarTileSource and FarTileSink are
 * its code, and are changed only by agreement between everything that uses them.
 *
 * <h2>Runs</h2>
 * A run is one {@code long}:
 * <pre>
 * bits  0-12  the run's bottom: its lowest block's y, plus {@link #Y_BIAS}
 * bits 13-25  the run's top: one above its highest block's y, plus Y_BIAS (so top - bottom is its height in blocks)
 * bits 26-41  which material: an index into {@link #palette}
 * bits 42-45  sky light on top of the run, 0 to 15
 * bits 46-49  block light on top of the run, 0 to 15
 * bits 50-63  spare, zero
 * </pre>
 * A column's runs are stored highest first and never overlap. Touching runs of different materials are separate runs
 * (grass on earth on stone). A column may have no runs (nothing there, or not known).
 *
 * <h2>Materials</h2>
 * A palette entry is one {@code long}:
 * <pre>
 * bits  0-23  the colour of the material seen from above, 0xRRGGBB, as the texture's average under any biome tint
 * bits 24-47  its colour seen from the side, likewise
 * bits 48-55  flags, MATERIAL_*
 * bits 56-59  how much light it gives off, 0 to 15
 * bits 60-63  spare, zero
 * </pre>
 */
public final class FarTile {
	/** Columns along each side of a tile. */
	public static final int SIZE = 16;
	public static final int COLUMNS = SIZE * SIZE;
	/** Added to a y to store it; y from -4096 to 4095 can be held. */
	public static final int Y_BIAS = 4096;

	/** Water: drawn as water (smooth, reflecting), and what is under it shows through near the shore. */
	public static final int MATERIAL_WATER = 1;
	/** Leaves and the like: full of holes, lets light through, and may sway. */
	public static final int MATERIAL_FOLIAGE = 2;
	/** Snow and ice: bright and smooth. */
	public static final int MATERIAL_SNOW = 4;
	/** Any other liquid (lava). */
	public static final int MATERIAL_LIQUID = 8;
	/** Something people built, where that can be told (planks, bricks, glass): kept in preference when detail is reduced. */
	public static final int MATERIAL_BUILT = 16;

	/** Where the tile's content came from; a higher kind replaces a lower one at the same place, never the reverse. */
	public static final byte KIND_ROUGH = 0, KIND_GENERATED = 1, KIND_SEEN = 2;

	private final FarTileKey key;
	private final int[] columnStarts;
	private final long[] runs;
	private final long[] palette;
	private final long stamp;
	private final byte kind;

	/**
	 * @param columnStarts COLUMNS + 1 numbers: column {@code z * SIZE + x} has the runs from columnStarts[i] up to
	 *                     columnStarts[i + 1]. Kept, not copied
	 * @param runs         every column's runs, one column after another. Kept, not copied
	 * @param palette      the tile's materials. Kept, not copied
	 * @param stamp        when the content was true, in the world's game time (ticks); of two tiles of the same kind for
	 *                     the same place the one with the later stamp wins
	 * @param kind         KIND_*
	 */
	public FarTile(FarTileKey key, int[] columnStarts, long[] runs, long[] palette, long stamp, byte kind) {
		if (columnStarts.length != COLUMNS + 1 || columnStarts[0] != 0 || columnStarts[COLUMNS] != runs.length)
			throw new IllegalArgumentException("column starts do not fit the runs");
		this.key = key;
		this.columnStarts = columnStarts;
		this.runs = runs;
		this.palette = palette;
		this.stamp = stamp;
		this.kind = kind;
	}

	public FarTileKey key() {
		return key;
	}

	/** The index of a column's first run; its last is one before {@link #end}. */
	public int start(int x, int z) {
		return columnStarts[z * SIZE + x];
	}

	public int end(int x, int z) {
		return columnStarts[z * SIZE + x + 1];
	}

	public long run(int index) {
		return runs[index];
	}

	public int runCount() {
		return runs.length;
	}

	public long material(int index) {
		return palette[index];
	}

	public int materialCount() {
		return palette.length;
	}

	public long stamp() {
		return stamp;
	}

	public byte kind() {
		return kind;
	}

	/** The arrays themselves, for writing a tile out. Not to be changed. */
	public int[] columnStarts() {
		return columnStarts;
	}

	public long[] runs() {
		return runs;
	}

	public long[] palette() {
		return palette;
	}

	/**
	 * Whether this tile says exactly what another says: same kind, same columns, runs and palette (the stamp may differ).
	 * A chunk captured again with nothing seen from far changed comes out so (review FAR13).
	 */
	public boolean sameContentAs(FarTile other) {
		return other != null && kind == other.kind && java.util.Arrays.equals(runs, other.runs) && java.util.Arrays.equals(palette, other.palette)
			&& java.util.Arrays.equals(columnStarts, other.columnStarts);
	}

	/** Whether this tile should take the place of another for the same key. */
	public boolean replaces(FarTile other) {
		return other == null || kind > other.kind || kind == other.kind && stamp >= other.stamp;
	}

	// ---- runs

	public static long run(int bottomY, int topY, int material, int skyLight, int blockLight) {
		if (topY <= bottomY || bottomY < -Y_BIAS || topY > Y_BIAS - 1 || material < 0 || material > 0xFFFF)
			throw new IllegalArgumentException("run " + bottomY + " to " + topY + ", material " + material);
		return (long) (bottomY + Y_BIAS) | (long) (topY + Y_BIAS) << 13 | (long) material << 26 | (long) (skyLight & 15) << 42
			| (long) (blockLight & 15) << 46;
	}

	/** The y of the run's lowest block. */
	public static int bottom(long run) {
		return (int) (run & 0x1FFF) - Y_BIAS;
	}

	/** One above the y of the run's highest block. */
	public static int top(long run) {
		return (int) (run >> 13 & 0x1FFF) - Y_BIAS;
	}

	public static int materialOf(long run) {
		return (int) (run >> 26 & 0xFFFF);
	}

	public static int skyLight(long run) {
		return (int) (run >> 42 & 15);
	}

	public static int blockLight(long run) {
		return (int) (run >> 46 & 15);
	}

	// ---- materials

	public static long material(int topColour, int sideColour, int flags, int emission) {
		return (long) (topColour & 0xFFFFFF) | (long) (sideColour & 0xFFFFFF) << 24 | (long) (flags & 0xFF) << 48 | (long) (emission & 15) << 56;
	}

	public static int topColour(long material) {
		return (int) (material & 0xFFFFFF);
	}

	public static int sideColour(long material) {
		return (int) (material >> 24 & 0xFFFFFF);
	}

	public static int flags(long material) {
		return (int) (material >> 48 & 0xFF);
	}

	public static int emission(long material) {
		return (int) (material >> 56 & 15);
	}
}
