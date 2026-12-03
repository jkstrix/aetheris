package com.comedymonkey.aetheris.terrain;

/**
 * Where the textures lie in the block atlas: the game's sprites, as the game last stitched the atlas
 * (integration.AtlasRegionCapture), x, y, width and height of each, in texels. Given to the ray tracer with the atlas
 * (FrameRays, SunTracer.setAtlas), which builds its opacity micromaps over them where they are in use (review LMP7 and
 * RT-A6: gfx.vk.OpacityMicromaps). The regions only say where to look: what a micromap holds is read from the tracer's
 * own copy of the atlas, so regions that are out of date cost micromaps, never a different answer.
 */
public final class AtlasRegions {
	private record Regions(int width, int height, int[] rects) {}

	private static volatile Regions latest;

	private AtlasRegions() {}

	/** The atlas has been stitched: its size, and its sprites' rectangles (four ints each). */
	public static void set(int width, int height, int[] rects) {
		latest = new Regions(width, height, rects.clone());
	}

	/** The regions of the atlas last stitched, if it is of this size; null if not, or if none is known. */
	public static int[] forAtlas(int width, int height) {
		Regions regions = latest;
		return regions == null || regions.width() != width || regions.height() != height ? null : regions.rects().clone();
	}
}
