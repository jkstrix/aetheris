package com.comedymonkey.aetheris.integration.hud;

/**
 * How long a ribbon shows and how it fades ({@link Ribbons}), kept apart so it can be tested. A ribbon shows as long as
 * the game shows an advancement's toast (five seconds, times the player's notification time); when two or more wait
 * behind it, each is cut to half that, so a burst of advancements (a command, a data pack) does not keep the screen
 * covered for long. It fades in and out over a quarter of a second.
 */
final class RibbonClock {
	static final long FULL = 5000, SHORT = 2500, FADE = 250;
	/** Waiting behind the ribbon showing, from which each is cut short. */
	static final int MANY = 2;

	private RibbonClock() {}

	/** How long a ribbon starting now shows. */
	static long duration(double multiplier, int waiting) {
		return Math.round((waiting >= MANY ? SHORT : FULL) * multiplier);
	}

	/** A ribbon's time, cut short once enough wait behind it, but never so that it vanishes without its fade. */
	static long shortened(long duration, long elapsed, int waiting, double multiplier) {
		if (waiting < MANY)
			return duration;
		long cut = Math.round(SHORT * multiplier);
		return cut >= duration ? duration : Math.max(cut, Math.min(duration, elapsed + FADE));
	}

	/** How much of the ribbon shows, 0 to 1, {@code elapsed} into its time. */
	static float alpha(long elapsed, long duration) {
		if (elapsed < 0 || elapsed >= duration)
			return 0;
		float in = (float) elapsed / FADE, out = (float) (duration - elapsed) / FADE;
		return Math.max(0, Math.min(1, Math.min(in, out)));
	}
}
