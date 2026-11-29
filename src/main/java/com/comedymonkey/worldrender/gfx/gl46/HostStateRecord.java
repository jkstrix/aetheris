package com.comedymonkey.worldrender.gfx.gl46;

/**
 * The host's own record of the graphics state it has set: the game keeps one, and changes state only through it, so
 * that it need never ask the driver. Asking the driver is slow (each question makes it catch up with its own work),
 * and the device asks a great many when it saves state before a pass.
 * <p>
 * Whether such a record can stand in for asking depends on everything else that draws keeping it true, which other
 * mods need not do; so the device checks it against the driver before relying on it (Gl46Device, state scopes).
 */
public interface HostStateRecord {
	/** Where each value is in the numbers read. Switches are 1 for on and 0 for off; the rest are OpenGL's own numbers. */
	int BLEND = 0, BLEND_SOURCE_COLOR = 1, BLEND_TARGET_COLOR = 2, BLEND_SOURCE_ALPHA = 3, BLEND_TARGET_ALPHA = 4, DEPTH_TEST = 5, DEPTH_MASK = 6,
		DEPTH_FUNC = 7, CULL = 8, CULL_MODE = 9, SCISSOR = 10, POLYGON_OFFSET = 11, COLOR_MASK = 12, ACTIVE_UNIT = 13, FIRST_TEXTURE = 14;
	/** How many texture units the record covers, from unit 0; each one's two-dimensional texture follows FIRST_TEXTURE. */
	int TEXTURES = 12;
	int SIZE = FIRST_TEXTURE + TEXTURES;

	/**
	 * Reads the record. COLOR_MASK is four bits: 1 red, 2 green, 4 blue, 8 alpha. ACTIVE_UNIT counts from 0.
	 *
	 * @param into SIZE numbers
	 * @return false when the record cannot be read; the numbers are then meaningless
	 */
	boolean read(int[] into);
}
