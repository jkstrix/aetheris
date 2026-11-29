package com.comedymonkey.worldrender.integration.far.capture;

import com.comedymonkey.worldrender.far.FarTile;

/**
 * The rules that decide what a block is to far terrain, written against plain numbers and names so that they can be
 * tested without the game: whether a block's shape makes it a full block, a cover or nothing, and which of the
 * tile's material flags it gets.
 */
public final class MaterialRules {
	/** What the game knows about a block that the flags are decided from, for {@link #flags}. */
	public static final int IS_WATER = 1, IS_OTHER_LIQUID = 2, IS_LEAVES = 4, IS_SNOW_OR_ICE = 8, IS_BUILT = 16;

	private MaterialRules() {}

	/**
	 * What a block of this shape is: {@link TileBuilder#FULL}, {@link TileBuilder#COVER} or 0 for nothing.
	 * <p>
	 * The aim is how the block reads from hundreds of blocks away, where a column of far terrain is a whole block wide.
	 * Something that fills at least half the block and most of its footprint is a block: slabs, stairs, chests, cactus,
	 * beds. Something that lies on the floor across the whole footprint is a cover: snow layers, carpets, rails, crops.
	 * Everything else is left out, because drawn a block wide it would be wrong: flowers and grass, torches, fences,
	 * panes, doors, ladders, sugar cane.
	 *
	 * @param volume    how much of the block's cube the shape fills, 0 to 1
	 * @param footprint how much of the block's floor the shape's bounds cover, 0 to 1
	 * @param minY      the height of the shape's lowest point above the block's floor, 0 to 1
	 */
	public static int kind(double volume, double footprint, double minY) {
		if (volume <= 0)
			return 0;
		if (volume >= 0.5 && footprint >= 0.75)
			return TileBuilder.FULL;
		if (minY <= 0.001 && footprint >= 0.99)
			return TileBuilder.COVER;
		return 0;
	}

	/**
	 * A block's material flags (FarTile.MATERIAL_*).
	 *
	 * @param path   the block's name without its mod, such as {@code oak_planks}
	 * @param traits IS_* for what the game's own tags and classes say of it
	 */
	public static int flags(String path, int traits) {
		int flags = 0;
		if ((traits & IS_WATER) != 0)
			flags |= FarTile.MATERIAL_WATER;
		else if ((traits & IS_OTHER_LIQUID) != 0)
			flags |= FarTile.MATERIAL_LIQUID;
		boolean liquid = flags != 0;
		if (!liquid && ((traits & IS_LEAVES) != 0 || hasWord(path, "leaves")))
			flags |= FarTile.MATERIAL_FOLIAGE;
		if (!liquid && ((traits & IS_SNOW_OR_ICE) != 0 || hasWord(path, "snow") || hasWord(path, "ice")))
			flags |= FarTile.MATERIAL_SNOW;
		if (!liquid && (flags & FarTile.MATERIAL_FOLIAGE) == 0 && ((traits & IS_BUILT) != 0 || looksBuilt(path)))
			flags |= FarTile.MATERIAL_BUILT;
		return flags;
	}

	/** Words that mark a block as something made, in names from the game and from mods that follow its naming. */
	private static final String[] BUILT_WORDS = {"planks", "bricks", "brick", "glass", "concrete", "wool", "carpet", "polished", "cut", "chiseled",
		"smooth", "stairs", "slab", "tiles", "tile", "lamp", "lantern", "rail", "glazed", "stained", "door", "trapdoor", "bookshelf", "furnace", "chest",
		"bed", "casing", "shingles", "pillar", "wall", "fence", "scaffolding", "beacon", "hay", "bars", "stripped"};

	private static boolean looksBuilt(String path) {
		for (String word : BUILT_WORDS)
			if (hasWord(path, word))
				return true;
		return false;
	}

	/** Whether a name made of words joined by underscores (or slashes) has this word; "ice" is in "blue_ice" and not in "lattice". */
	static boolean hasWord(String path, String word) {
		int from = 0;
		while (true) {
			int at = path.indexOf(word, from);
			if (at < 0)
				return false;
			int end = at + word.length();
			boolean startsWord = at == 0 || !Character.isLetterOrDigit(path.charAt(at - 1));
			boolean endsWord = end == path.length() || !Character.isLetterOrDigit(path.charAt(end));
			if (startsWord && endsWord)
				return true;
			from = at + 1;
		}
	}
}
