package com.comedymonkey.aetheris.integration.far.capture;

import java.util.Arrays;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

/**
 * Turns one chunk's blocks into a level-0 far terrain tile: for each of the 256 columns, the runs of material from
 * the top down, with the gaps between them kept. Knows nothing of the game: blocks arrive as tokens (numbers made by
 * {@link #token}), light, biomes and colours are asked for through the three small interfaces here.
 * <p>
 * One builder is used by one thread, again and again; it keeps its working arrays between chunks.
 *
 * <h2>What becomes a run</h2>
 * <ul>
 * <li>A block is nothing (token 0: air, and whatever the caller leaves out such as flowers, torches and fences), a
 * full block, or a cover (a thin layer lying on the block below: a snow layer, a carpet, a rail).</li>
 * <li>A run is a stretch of full blocks of one material with the same material above and below it ending the run. A
 * run ends where the material changes and where nothing follows, so touching runs of different materials stay
 * separate and the air between a tree's leaves and the ground is a gap.</li>
 * <li>A cover does not add height. It takes the place of the top block of what it lies on, as a run one block high
 * of the cover's material, so a snowfield is white and the ground stays where it is. A cover on nothing is dropped.</li>
 * <li>Light is read in the space just above a run's top, where that space lets light in (air, water, leaves, a cover).
 * A run with something solid on top of it has no light.</li>
 * </ul>
 *
 * <h2>What is taken out afterwards</h2>
 * Two things that cannot be seen from far away, and that would otherwise be most of the data:
 * <ul>
 * <li><b>Sealed caves.</b> A gap is filled in when no light from the sky reaches its floor and it is no taller than
 * {@link #SEALED_GAP_MAX} blocks. Light from the sky spreads fifteen blocks sideways, so such a gap is a cave or a
 * closed room. The height limit is what keeps the space under a wide floating island or a great bridge open: those
 * are dark in the middle too, and filling them in would stand a pillar under the island. Only done where the
 * dimension has a sky.</li>
 * <li><b>Buried layers.</b> Below the lowest place where a column or any of its four neighbours is open, nothing of
 * the column can be seen. From {@link #KEEP_BELOW} blocks under that level down, the column becomes one run of
 * whatever is there at that level, so the ores and the stone, deepslate and bedrock under a hillside are one run and
 * not twenty. Water, glass and leaves count as open for this, so a sea bed stays. A neighbour in the next chunk is
 * not known here; the lowest open place of the whole chunk stands in for it.</li>
 * </ul>
 */
public final class TileBuilder {
	/** What a token says about its block, besides which material it is (see {@link #token}). */
	public static final int FULL = 1, COVER = 2, KIND_MASK = 3;
	/** The token's material is coloured by the biome it is in. */
	public static final int TINTED = 4;
	/** The token's block lets no light through: nothing under it is lit from above. */
	public static final int OPAQUE = 8;
	private static final int ID_SHIFT = 4;

	/** A dark gap taller than this is kept whatever the light says. */
	public static final int SEALED_GAP_MAX = 10;
	/** How many blocks of true layers are kept under the lowest place a column can be seen. */
	public static final int KEEP_BELOW = 4;

	private static final int COLUMNS = FarTile.COLUMNS;

	/** The light in the chunk; x and z are 0 to 15 within it, y is the world's. */
	public interface Light {
		int sky(int x, int y, int z);

		int block(int x, int y, int z);
	}

	/**
	 * Which biome a block of the chunk is in, as a number the {@link Palette} understands. While tints are blended
	 * ({@link #blendTints}) x and z may be up to {@link #BLEND_RADIUS} outside the chunk: a source that knows the
	 * neighbouring chunks answers for them, and one that does not answers for the nearest column inside.
	 */
	public interface Biomes {
		int biome(int x, int y, int z);
	}

	/**
	 * Whether a tinted material's colour is blended over the biomes of the columns round it (open item FG2), as the game
	 * blends the colours of grass, leaves and water near by, where it was the colour of the one 4 by 4 by 4 cell of biome
	 * it stands in: far off, a border between biomes was a line stepping along those cells, sharp where the game's
	 * terrain beside it is soft. Off by default, being a change of far terrain's look: {@code -Daetheris.farTintBlend=true}
	 * turns it on. Read once; a builder takes it when made.
	 */
	public static final boolean BLEND_TINTS = Boolean.parseBoolean(System.getProperty("aetheris.farTintBlend", "false"));
	/** How many columns either way a tint is blended over: the game's own default (Biome Blend 5 by 5). */
	public static final int BLEND_RADIUS = 2;
	/** In a run's meta, above its light: set when what follows is a blend's number, not a biome's. */
	private static final int BLENDED = 1 << 23;

	/** Gives the tile's palette entry (FarTile.material) for a material; biome is -1 for a material no biome colours. */
	public interface Palette {
		long material(int material, int biome);
	}

	/**
	 * Makes a block's token.
	 *
	 * @param material which material, 0 or more; blocks with the same number run together
	 * @param kind     FULL or COVER
	 */
	public static int token(int material, int kind, boolean tinted, boolean opaque) {
		return material << ID_SHIFT | kind | (tinted ? TINTED : 0) | (opaque ? OPAQUE : 0);
	}

	public static int materialOf(int token) {
		return token >>> ID_SHIFT;
	}

	// ---- the chunk being read

	private Light light;
	private Biomes biomes;
	private int minY;
	/** The y of the bottom of what has been read so far: the next section given lies just under it. */
	private int y;
	/** Whether any column may have a block above the next one to be read. */
	private boolean anyAbove;
	/** Per column: the token of the block above the one being read, the open run's top, and its light and biome. */
	private final int[] above = new int[COLUMNS], openTop = new int[COLUMNS], openMeta = new int[COLUMNS];

	// runs as they are found, in the order found (so within a column highest first)
	private int rawCount;
	private int[] rawColumn = new int[1024], rawToken = new int[1024], rawBottom = new int[1024], rawTop = new int[1024], rawMeta = new int[1024];

	// ---- working space for finishing a tile
	private final int[] columnFirst = new int[COLUMNS + 1], next = new int[COLUMNS], floor = new int[COLUMNS];
	private int[] order = new int[1024];
	private long[] runs = new long[1024];
	private long[] paletteKeys = new long[64];
	private int[] paletteSlots = new int[128];
	private long[] slotKeys = new long[128];
	private long[] paletteValues = new long[64];
	private int paletteCount;
	private int lastRunCount;
	/** For each palette entry, the material and biome reported for it (lastPaletteKeys): a blend reports its own cell's biome. */
	private long[] paletteReported = new long[64];

	// ---- tints blended over neighbouring biomes (blendTints)
	private boolean blendTints = BLEND_TINTS;
	/**
	 * The chunk's blends, each the biomes of the (at most) four cells a column's neighbourhood spans, how many of its
	 * columns each way fall in the first of them and the block's own biome: by number, and by a packed form to find one
	 * again.
	 */
	private int blendCount;
	private int[] blendBiomes = new int[64], blendSplits = new int[16];
	private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap blendNumbers = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

	{
		blendNumbers.defaultReturnValue(-1);
	}

	/** Sets whether tints are blended (for tests; otherwise {@link #BLEND_TINTS}). */
	public void blendTints(boolean blend) {
		blendTints = blend;
	}

	/**
	 * Starts a chunk. Sections are then given from the highest down, each with {@link #section} or {@link #emptySection}.
	 *
	 * @param minY the y of the world's lowest block
	 * @param maxY one above the y of the world's highest block; a multiple of 16 above minY
	 */
	public void begin(int minY, int maxY, Light light, Biomes biomes) {
		this.minY = minY;
		this.y = maxY;
		this.light = light;
		this.biomes = biomes;
		rawCount = 0;
		blendCount = 0;
		blendNumbers.clear();
		if (anyAbove)
			Arrays.fill(above, 0);
		anyAbove = false;
	}

	/** The next section down, as 4096 tokens in the game's order: index {@code y << 8 | z << 4 | x}. */
	public void section(int[] tokens) {
		int base = y - 16;
		int[] above = this.above;
		for (int ly = 15; ly >= 0; ly--) {
			int offset = ly << 8;
			int worldY = base + ly;
			for (int column = 0; column < COLUMNS; column++) {
				int token = tokens[offset + column];
				// the usual case by far: more of the same, stone under stone or air under air
				if (token != above[column])
					change(column, worldY, above[column], token);
			}
		}
		y = base;
		anyAbove = true;
	}

	/** The next section down holds nothing. */
	public void emptySection() {
		if (anyAbove) {
			for (int column = 0; column < COLUMNS; column++) {
				int token = above[column];
				if ((token & KIND_MASK) == FULL)
					emit(column, y, openTop[column], token, openMeta[column]);
				above[column] = 0;
			}
			anyAbove = false;
		}
		y -= 16;
	}

	/** The block at y in this column differs from the one above it. */
	private void change(int column, int y, int was, int now) {
		if ((was & KIND_MASK) == FULL)
			emit(column, y + 1, openTop[column], was, openMeta[column]);
		if ((now & KIND_MASK) == FULL) {
			int x = column & 15, z = column >> 4;
			if ((was & KIND_MASK) == COVER) {
				// the cover takes this block's place as a run of its own; the block's own run starts under it, unlit
				emit(column, y, y + 1, was, meta(was, x, y + 1, z, true));
				openTop[column] = y;
				openMeta[column] = meta(now, x, y, z, false);
			} else {
				openTop[column] = y + 1;
				openMeta[column] = meta(now, x, y + 1, z, (was & OPAQUE) == 0);
			}
		}
		above[column] = now;
	}

	/** A run's light and biome: the light in the space at {@code above}, the biome of the block under that. */
	private int meta(int token, int x, int above, int z, boolean lit) {
		int meta = 0;
		if (lit)
			meta = light.sky(x, above, z) & 15 | (light.block(x, above, z) & 15) << 4;
		if ((token & TINTED) != 0)
			meta |= (blendTints ? tint(x, above - 1, z) : biomes.biome(x, above - 1, z) + 1) << 8;
		return meta;
	}

	/**
	 * A tinted block's colouring, as it goes in its run's meta: its biome plus one where every column within
	 * BLEND_RADIUS is in its biome, as without blending; otherwise BLENDED and the number of a blend. The columns round a
	 * block, five by five, fall in at most two cells of biome each way (a cell is four columns wide), so the blend is the
	 * biomes of those four cells, weighted by how many of the 25 columns are in each.
	 */
	private int tint(int x, int y, int z) {
		int own = biomes.biome(x, y, z);
		int left = x - BLEND_RADIUS, right = x + BLEND_RADIUS, near = z - BLEND_RADIUS, far = z + BLEND_RADIUS;
		// columns each way in the first cell: all five when the neighbourhood is within one cell that way
		int splitX = (left >> 2) == (right >> 2) ? 5 : ((left >> 2) + 1) * 4 - left;
		int splitZ = (near >> 2) == (far >> 2) ? 5 : ((near >> 2) + 1) * 4 - near;
		int b00 = biomes.biome(left, y, near), b10 = splitX < 5 ? biomes.biome(right, y, near) : b00;
		int b01 = splitZ < 5 ? biomes.biome(left, y, far) : b00;
		int b11 = splitX < 5 ? (splitZ < 5 ? biomes.biome(right, y, far) : b10) : b01;
		if (b00 == own && b10 == own && b01 == own && b11 == own)
			return own + 1;
		// a border along one axis does not care where the cells split along the other: one blend for the whole border
		if (b00 == b01 && b10 == b11)
			splitZ = 5;
		if (b00 == b10 && b01 == b11)
			splitX = 5;
		// (biome numbers are small, a few hundred, so the packed form is the blend; it is checked all the same)
		long packed = (long) (b00 & 0x3FFF) | (long) (b10 & 0x3FFF) << 14 | (long) (b01 & 0x3FFF) << 28 | (long) (b11 & 0x3FFF) << 42
			| (long) splitX << 56 | (long) splitZ << 59 | (long) (own & 3) << 62;
		int splits = splitX | splitZ << 4 | own << 8;
		int number = blendNumbers.get(packed);
		if (number < 0 || blendBiomes[number * 4] != b00 || blendBiomes[number * 4 + 1] != b10 || blendBiomes[number * 4 + 2] != b01
			|| blendBiomes[number * 4 + 3] != b11 || blendSplits[number] != splits) {
			number = blendCount++;
			if (number == blendSplits.length) {
				blendBiomes = Arrays.copyOf(blendBiomes, blendBiomes.length * 2);
				blendSplits = Arrays.copyOf(blendSplits, blendSplits.length * 2);
			}
			blendBiomes[number * 4] = b00;
			blendBiomes[number * 4 + 1] = b10;
			blendBiomes[number * 4 + 2] = b01;
			blendBiomes[number * 4 + 3] = b11;
			blendSplits[number] = splits;
			blendNumbers.put(packed, number);
		}
		return BLENDED | number;
	}

	/**
	 * The palette entry of a material blended over a blend's biomes: each biome's entry from the palette, their top and
	 * side colours averaged channel by channel, weighted by the columns in each (as the game averages its biome colours),
	 * with the flags and light of the block's own biome's entry.
	 */
	private long blended(int material, int number, Palette palette) {
		int splits = blendSplits[number], splitX = splits & 15, splitZ = splits >> 4 & 15, own = splits >> 8;
		long ownEntry = palette.material(material, own);
		int[] top = new int[3], side = new int[3];
		for (int corner = 0; corner < 4; corner++) {
			int acrossX = (corner & 1) == 0 ? splitX : 5 - splitX, acrossZ = (corner & 2) == 0 ? splitZ : 5 - splitZ;
			int weight = acrossX * acrossZ;
			if (weight == 0)
				continue;
			int biome = blendBiomes[number * 4 + corner];
			long entry = biome == own ? ownEntry : palette.material(material, biome);
			int topColour = FarTile.topColour(entry), sideColour = FarTile.sideColour(entry);
			for (int channel = 0; channel < 3; channel++) {
				top[channel] += (topColour >> channel * 8 & 0xFF) * weight;
				side[channel] += (sideColour >> channel * 8 & 0xFF) * weight;
			}
		}
		int topColour = 0, sideColour = 0;
		for (int channel = 0; channel < 3; channel++) {
			topColour |= (top[channel] + 12) / 25 << channel * 8;
			sideColour |= (side[channel] + 12) / 25 << channel * 8;
		}
		return FarTile.material(topColour, sideColour, FarTile.flags(ownEntry), FarTile.emission(ownEntry));
	}

	private void emit(int column, int bottom, int top, int token, int meta) {
		if (top <= bottom)
			return;
		if (rawCount == rawColumn.length) {
			int size = rawCount * 2;
			rawColumn = Arrays.copyOf(rawColumn, size);
			rawToken = Arrays.copyOf(rawToken, size);
			rawBottom = Arrays.copyOf(rawBottom, size);
			rawTop = Arrays.copyOf(rawTop, size);
			rawMeta = Arrays.copyOf(rawMeta, size);
		}
		int at = rawCount++;
		rawColumn[at] = column;
		rawToken[at] = token;
		rawBottom[at] = bottom;
		rawTop[at] = top;
		rawMeta[at] = meta;
	}

	/**
	 * Ends the chunk and makes its tile.
	 *
	 * @param hasSky whether the dimension has light from a sky; without one no gap is taken for a sealed cave
	 */
	public FarTile finish(FarTileKey key, long stamp, byte kind, boolean hasSky, Palette palette) {
		// whatever is still open ends at the bottom of what was read
		if (anyAbove)
			for (int column = 0; column < COLUMNS; column++)
				if ((above[column] & KIND_MASK) == FULL)
					emit(column, y, openTop[column], above[column], openMeta[column]);
		light = null;
		biomes = null;

		// gather each column's runs together, keeping their order
		Arrays.fill(columnFirst, 0);
		for (int i = 0; i < rawCount; i++)
			columnFirst[rawColumn[i] + 1]++;
		for (int column = 0; column < COLUMNS; column++)
			columnFirst[column + 1] += columnFirst[column];
		if (order.length < rawCount)
			order = new int[rawTop.length];
		System.arraycopy(columnFirst, 0, next, 0, COLUMNS);
		for (int i = 0; i < rawCount; i++)
			order[next[rawColumn[i]]++] = i;

		// sealed caves are filled in, and each column's lowest open place is found
		int lowest = Integer.MAX_VALUE;
		for (int column = 0; column < COLUMNS; column++) {
			int first = columnFirst[column], end = columnFirst[column + 1];
			int open = first == end ? minY : Integer.MAX_VALUE;
			for (int at = first; at < end; at++) {
				int run = order[at];
				boolean exposed = true;
				if (at > first) {
					int over = order[at - 1];
					int gap = rawBottom[over] - rawTop[run];
					if (gap > 0 && hasSky && gap <= SEALED_GAP_MAX && (rawMeta[run] & 15) == 0) {
						rawTop[run] = rawBottom[over];
						rawMeta[run] &= ~0xFF;
						gap = 0;
					}
					exposed = gap > 0 || (rawToken[over] & OPAQUE) == 0;
				}
				// what can be seen through is open all the way down itself
				if ((rawToken[run] & OPAQUE) == 0)
					open = Math.min(open, rawBottom[run]);
				else if (exposed)
					open = Math.min(open, rawTop[run]);
			}
			floor[column] = open;
			lowest = Math.min(lowest, open);
		}

		// buried layers become one run, and the runs that are left are written out
		if (runs.length < rawCount)
			runs = new long[rawTop.length];
		Arrays.fill(paletteSlots, 0);
		paletteCount = 0;
		int[] starts = new int[COLUMNS + 1];
		int count = 0;
		for (int column = 0; column < COLUMNS; column++) {
			starts[column] = count;
			int first = columnFirst[column], end = columnFirst[column + 1];
			if (first == end)
				continue;
			int x = column & 15, z = column >> 4;
			int seen = floor[column] - 1;
			seen = Math.min(seen, x > 0 ? floor[column - 1] : lowest);
			seen = Math.min(seen, x < 15 ? floor[column + 1] : lowest);
			seen = Math.min(seen, z > 0 ? floor[column - 16] : lowest);
			seen = Math.min(seen, z < 15 ? floor[column + 16] : lowest);
			int cut = seen - KEEP_BELOW;
			int columnBottom = rawBottom[order[end - 1]];
			int previousEntry = -1;
			for (int at = first; at < end; at++) {
				int run = order[at];
				int bottom = rawBottom[run], top = rawTop[run];
				boolean last = bottom < cut;
				// under the cut the column has no gaps, so this run can stand for all of it
				if (last)
					bottom = columnBottom;
				int meta = rawMeta[run];
				int tint = meta >>> 8;
				int entry = (tint & BLENDED) != 0 ? entry(materialOf(rawToken[run]), -1, tint & BLENDED - 1, palette)
					: entry(materialOf(rawToken[run]), tint - 1, -1, palette);
				if (count > starts[column] && entry == previousEntry && FarTile.bottom(runs[count - 1]) == top) {
					// more of the run above: one run
					long over = runs[count - 1];
					runs[count - 1] = FarTile.run(bottom, FarTile.top(over), entry, FarTile.skyLight(over), FarTile.blockLight(over));
				} else {
					runs[count++] = FarTile.run(bottom, top, entry, meta & 15, meta >> 4 & 15);
				}
				previousEntry = entry;
				if (last)
					break;
			}
		}
		starts[COLUMNS] = count;
		lastRunCount = count;
		return new FarTile(key, starts, Arrays.copyOf(runs, count), Arrays.copyOf(paletteValues, paletteCount), stamp, kind);
	}

	/** How many runs the tile just finished has, and how many were found before anything was taken out. */
	public int lastRunCount() {
		return lastRunCount;
	}

	public int lastRawRunCount() {
		return rawCount;
	}

	/**
	 * What each palette entry of the tile just finished stands for: the material's number in the low 32 bits, and in the
	 * high 32 the biome's number plus one (0 for a material no biome colours). In the palette's order.
	 */
	public long[] lastPaletteKeys() {
		return Arrays.copyOf(paletteReported, paletteCount);
	}

	// ---- the tile's palette: (material, biome or blend) to an index, by open addressing

	/** @param blend the number of a blend (tint), or -1 for a material in one biome (biome) or in none (biome -1) */
	private int entry(int material, int biome, int blend, Palette palette) {
		// (a blend's key has its top bit set, which a biome's number plus one never reaches)
		long key = blend >= 0 ? (0x80000000L | blend) << 32 | material : (long) (biome + 1) << 32 | material;
		int mask = paletteSlots.length - 1;
		int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 40) & mask;
		while (paletteSlots[slot] != 0) {
			if (slotKeys[slot] == key)
				return paletteSlots[slot] - 1;
			slot = slot + 1 & mask;
		}
		if (paletteCount == 0xFFFF)
			throw new IllegalStateException("more than 65535 materials in one chunk");
		if (paletteCount == paletteKeys.length) {
			paletteKeys = Arrays.copyOf(paletteKeys, paletteCount * 2);
			paletteValues = Arrays.copyOf(paletteValues, paletteCount * 2);
			paletteReported = Arrays.copyOf(paletteReported, paletteCount * 2);
		}
		int index = paletteCount++;
		paletteKeys[index] = key;
		if (blend >= 0) {
			paletteValues[index] = blended(material, blend, palette);
			paletteReported[index] = (long) ((blendSplits[blend] >> 8) + 1) << 32 | material;
		} else {
			paletteValues[index] = palette.material(material, biome);
			paletteReported[index] = key;
		}
		paletteSlots[slot] = index + 1;
		slotKeys[slot] = key;
		if (paletteCount * 2 > paletteSlots.length)
			growSlots();
		return index;
	}

	private void growSlots() {
		int size = paletteSlots.length * 2;
		paletteSlots = new int[size];
		slotKeys = new long[size];
		for (int index = 0; index < paletteCount; index++) {
			long key = paletteKeys[index];
			int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 40) & size - 1;
			while (paletteSlots[slot] != 0)
				slot = slot + 1 & size - 1;
			paletteSlots[slot] = index + 1;
			slotKeys[slot] = key;
		}
	}
}
