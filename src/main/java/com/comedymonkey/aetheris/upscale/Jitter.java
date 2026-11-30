package com.comedymonkey.aetheris.upscale;

/**
 * The sub-pixel jitter a temporal upscaler needs (docs/architecture/13-upscaling-and-frame-generation.md, stage U1):
 * each frame the whole world is drawn shifted by a different fraction of a pixel, so that over a few frames every
 * output pixel has been sampled at several places inside it and the upscaler can put a sharper picture together from
 * them.
 * <p>
 * The shifts follow the Halton sequence in bases 2 and 3, the usual choice because its points fill the pixel evenly
 * however many of them are taken. The sequence starts again after {@link #phases} frames. NVIDIA's DLSS programming
 * guide asks for a number of phases that grows with the square of the upscaling factor, 8 of them at the native size
 * (section 8.3 as the plan cites it; not read in the guide itself for this work, so the factor is to be checked when
 * DLSS is plugged in).
 * <p>
 * One instance for the render thread; it holds which phase the current frame is in.
 */
public final class Jitter {
	/** The number of phases at the native size, multiplied by the square of the upscaling factor. */
	static final int BASE_PHASES = 8;

	private int phase = -1, phases = BASE_PHASES;
	private float pixelX, pixelY;

	/**
	 * The point of the Halton sequence of the given base at a place in it: the place's digits in that base, written
	 * after the point the other way round. Place 0 is 0; the shifts start at place 1.
	 */
	public static float halton(int place, int base) {
		float result = 0, fraction = 1;
		for (int left = place; left > 0; left /= base) {
			fraction /= base;
			result += fraction * (left % base);
		}
		return result;
	}

	/**
	 * How many phases the sequence has for a picture drawn at {@code renderWidth} pixels across and shown at
	 * {@code outputWidth}: 8 times the square of the factor between the two, rounded up, and never fewer than 8.
	 */
	public static int phases(int outputWidth, int renderWidth) {
		if (renderWidth <= 0 || outputWidth <= renderWidth)
			return BASE_PHASES;
		double factor = (double) outputWidth / renderWidth;
		return Math.max(BASE_PHASES, (int) Math.ceil(BASE_PHASES * factor * factor - 1.0e-9));
	}

	/**
	 * Moves on to the next frame's shift. The number of phases is worked out from the sizes each time, so a change of
	 * render scale takes effect at once; the sequence starts again from its first phase when the number changes.
	 */
	public void advance(int outputWidth, int renderWidth) {
		int wanted = phases(outputWidth, renderWidth);
		if (wanted != phases) {
			phases = wanted;
			phase = -1;
		}
		phase = (phase + 1) % phases;
		pixelX = halton(phase + 1, 2) - 0.5f;
		pixelY = halton(phase + 1, 3) - 0.5f;
	}

	/** Starts the sequence again: the next {@link #advance} gives its first phase. */
	public void reset() {
		phase = -1;
	}

	/** Which phase this frame's shift is, from 0; -1 before the first {@link #advance}. */
	public int phase() {
		return phase;
	}

	/** How many phases the sequence has at present. */
	public int phases() {
		return phases;
	}

	/** This frame's shift across, in pixels of the picture being drawn, from -0.5 to 0.5. */
	public float pixelX() {
		return pixelX;
	}

	/** This frame's shift up, in pixels, from -0.5 to 0.5. */
	public float pixelY() {
		return pixelY;
	}

	/**
	 * The shift across as a projection takes it: in clip space for each unit of w, which is two pixels' worth for every
	 * pixel, the screen being 2 across from -1 to 1.
	 */
	public float clipX(int width) {
		return 2 * pixelX / width;
	}

	/** The shift up as a projection takes it; see {@link #clipX}. */
	public float clipY(int height) {
		return 2 * pixelY / height;
	}
}
