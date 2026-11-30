package com.comedymonkey.aetheris.gfx.vk;

/**
 * The sub-pixel jitter DLSS asks for (DLSS programming guide, section 3.7): a Halton sequence in bases 2 and 3, cycled
 * through a number of phases that grows with the square of the upscaling ratio, so that each output pixel is still
 * covered by about eight samples.
 * <p>
 * Offsets are in render pixels, between -0.5 and +0.5, x to the right and y down, which is the system DLSS's motion
 * vectors use and the one its jitter offsets are given in (section 3.7.3). Whether a renderer's projection moves the
 * picture by +offset or -offset is the renderer's to match; the guide's debug configurations (section 3.18.1.1) exist
 * for finding out.
 */
public final class DlssJitter {
	/** The phases plain temporal anti-aliasing uses at the same size, which DLSS's count is scaled from (section 3.7.1.1). */
	static final int BASE_PHASES = 8;

	private DlssJitter() {}

	/**
	 * How many phases the jitter sequence should have before it repeats: eight times the ratio of output pixels to
	 * render pixels, rounded up. 32 for a 2x upscale along each side, 8 when render and output are the same size.
	 */
	public static int phaseCount(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		if (renderWidth <= 0 || renderHeight <= 0 || outputWidth <= 0 || outputHeight <= 0)
			throw new IllegalArgumentException("sizes must be positive: render " + renderWidth + "x" + renderHeight + ", output " + outputWidth + "x" + outputHeight);
		double area = (double) outputWidth * outputHeight / ((double) renderWidth * renderHeight);
		return Math.max(1, (int) Math.ceil(BASE_PHASES * area - 1e-9));
	}

	/** The jitter of a frame, in render pixels: x then y. Frame 0 is the sequence's first phase. */
	public static float[] offset(long frame, int phases) {
		if (phases <= 0)
			throw new IllegalArgumentException("phases must be positive: " + phases);
		// (the sequence starts at index 1: index 0 is (0, 0) in every base, and would sit every phase-th sample on the corner)
		int index = (int) Math.floorMod(frame, (long) phases) + 1;
		return new float[] {(float) (halton(index, 2) - 0.5), (float) (halton(index, 3) - 0.5)};
	}

	/** The Halton sequence's value at an index in a base: the index's digits in that base, mirrored about the point. */
	static double halton(int index, int base) {
		if (index < 0 || base < 2)
			throw new IllegalArgumentException("index " + index + ", base " + base);
		double result = 0, fraction = 1;
		for (int i = index; i > 0; i /= base) {
			fraction /= base;
			result += fraction * (i % base);
		}
		return result;
	}
}
