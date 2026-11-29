package com.comedymonkey.worldrender.integration.far.capture;

/**
 * A copy of one chunk's light, taken on the thread that owns the chunk and read on another. Holds the game's light
 * sections (16 blocks high, half a byte a block) for the sky and for blocks, from the world's lowest section to one
 * above its highest, in one array that is reused from chunk to chunk. Knows nothing of the game.
 * <p>
 * A section of light is one of three things, as in the game: a full array, one value throughout, or absent. For light
 * from the sky an absent section means what it means to the game's light engine: the light is that of the bottom of
 * the nearest section above that has any, and full sky light if there is none above.
 */
public final class LightColumns implements TileBuilder.Light {
	public static final int SKY = 0, BLOCK = 1;
	/** Bytes in one section of light: 4096 blocks at half a byte each. */
	public static final int SECTION_BYTES = 2048;

	private static final byte ABSENT = -1, ARRAY = -2;

	private int minSection;
	private int sections;
	private boolean hasSky;
	private byte[] data = new byte[0];
	/** Per layer and section: ABSENT, ARRAY, or the one value (0 to 15) the whole section has. */
	private byte[] state = new byte[0];

	/**
	 * Empties the copy for a new chunk.
	 *
	 * @param minSection the world's lowest section's y (block y / 16)
	 * @param sections   how many sections of light are held: the world's own and one above
	 * @param hasSky     whether the dimension has light from a sky
	 */
	public void reset(int minSection, int sections, boolean hasSky) {
		this.minSection = minSection;
		this.sections = sections;
		this.hasSky = hasSky;
		if (state.length < sections * 2) {
			state = new byte[sections * 2];
			data = new byte[sections * 2 * SECTION_BYTES];
		}
		java.util.Arrays.fill(state, ABSENT);
	}

	public int sections() {
		return sections;
	}

	/** The array every section's light is copied into; a section's bytes start at {@link #offset}. */
	public byte[] data() {
		return data;
	}

	/** @param section counted from the lowest held, 0 or more */
	public int offset(int layer, int section) {
		return (layer * sections + section) * SECTION_BYTES;
	}

	/** Says a section's bytes have been copied in at {@link #offset}. */
	public void setArray(int layer, int section) {
		state[layer * sections + section] = ARRAY;
	}

	/** Says a section has one value throughout. */
	public void setUniform(int layer, int section, int value) {
		state[layer * sections + section] = (byte) (value & 15);
	}

	@Override
	public int sky(int x, int y, int z) {
		if (!hasSky)
			return 0;
		int section = (y >> 4) - minSection;
		if (section >= sections)
			return 15;
		if (section < 0)
			return 0;
		byte held = state[section];
		if (held == ARRAY)
			return nibble(offset(SKY, section), x, y & 15, z);
		if (held != ABSENT)
			return held;
		// as the game does: the bottom of the nearest section above that has light, and open sky if none has
		for (int over = section + 1; over < sections; over++) {
			held = state[over];
			if (held == ARRAY)
				return nibble(offset(SKY, over), x, 0, z);
			if (held != ABSENT)
				return held;
		}
		return 15;
	}

	@Override
	public int block(int x, int y, int z) {
		int section = (y >> 4) - minSection;
		if (section < 0 || section >= sections)
			return 0;
		byte held = state[sections + section];
		if (held == ARRAY)
			return nibble(offset(BLOCK, section), x, y & 15, z);
		return held == ABSENT ? 0 : held;
	}

	private int nibble(int offset, int x, int y, int z) {
		int index = y << 8 | z << 4 | x;
		return data[offset + (index >> 1)] >> ((index & 1) << 2) & 15;
	}
}
