package com.comedymonkey.worldrender.gfx.api;

/**
 * How a texture is read when a shader samples it, kept apart from the texture so the engine can sample someone else's
 * texture its own way without changing it.
 *
 * @param linear     blend neighbouring pixels; otherwise take the nearest
 * @param mips       how mip levels are used
 */
public record SamplerDesc(String label, boolean linear, Mips mips) {
	public enum Mips {
		/** Only the full-size image. */
		NONE,
		/** The nearest pixel of each of the two closest mip levels, blended: what Minecraft uses for terrain. */
		NEAREST_BLENDED
	}
}
