package com.comedymonkey.aetheris.terrain;

/**
 * Whether DLSS Ray Reconstruction denoises the traced light in the engine's place (its plan's step 4,
 * docs/analysis/2026-12-03-dlss-ray-reconstruction.md): told by the upscaling each frame it ran, and read by the rays at
 * the start of the next. While it is on, the engine's own steadying keeps nothing from frame to frame: the sun's shadow
 * is each pixel's own answer (trace/denoise.frag), the bounced light only this frame's gathered answers (trace/bounce.frag:
 * its rays go to one pixel in a few, so it is still gathered over the surface round about), and the lamps' share only this
 * frame's (trace/lamps.comp), all on the separate steadying whatever the setting Denoiser says (the settings screen greys
 * it). Ray reconstruction sees the grain and averages it away itself, with what it knows of the surfaces. Off again, the
 * steadying starts from this frame's answers, as it does for a place newly in view. Render thread.
 */
public final class RawRays {
	private static volatile boolean on;

	private RawRays() {}

	/** Whether ray reconstruction ran last frame and is given this frame's raw answers. */
	public static boolean on() {
		return on;
	}

	/** Told by the upscaling once a frame: whether ray reconstruction ran. */
	public static void set(boolean ran) {
		on = ran;
	}
}
