package com.comedymonkey.worldrender.gfx.api;

/**
 * The fixed settings of a draw. Depth is always tested (nearer or equal passes) and back faces are always dropped.
 *
 * @param depthWrite the draw records its depth
 * @param blend      the draw is mixed over what is there by its alpha; otherwise it replaces it
 */
public record DrawState(boolean depthWrite, boolean blend) {
	public static final DrawState OPAQUE = new DrawState(true, false), TRANSLUCENT = new DrawState(true, true);
}
