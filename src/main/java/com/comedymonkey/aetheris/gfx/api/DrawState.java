package com.comedymonkey.aetheris.gfx.api;

/**
 * The fixed settings of a draw. Depth is always tested (nearer or equal passes) and back faces are always dropped.
 *
 * @param depthWrite  the draw records its depth
 * @param blend       the draw is mixed over what is there by its alpha; otherwise it replaces it
 * @param offsetSlope the rasteriser's depth offset: how many times the triangle's steepest slope in depth across the
 *                    screen is added to each fragment's depth (glPolygonOffset's factor). With this and offsetUnits
 *                    both nought there is no offset
 * @param offsetUnits and how many of the depth buffer's smallest steps are added as well (glPolygonOffset's units)
 */
public record DrawState(boolean depthWrite, boolean blend, float offsetSlope, float offsetUnits) {
	public static final DrawState OPAQUE = new DrawState(true, false), TRANSLUCENT = new DrawState(true, true);

	public DrawState(boolean depthWrite, boolean blend) {
		this(depthWrite, blend, 0, 0);
	}

	/** Whether the rasteriser offsets the draw's depth. */
	public boolean offset() {
		return offsetSlope != 0 || offsetUnits != 0;
	}
}
