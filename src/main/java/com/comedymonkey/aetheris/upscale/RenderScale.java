package com.comedymonkey.aetheris.upscale;

/**
 * The size the world is drawn at, apart from the size it is shown at (stage U3 of
 * docs/architecture/13-upscaling-and-frame-generation.md). The setting is a percentage of the window's width and height;
 * the named steps are DLSS's modes, whose factors are exact (NVIDIA's DLSS programming guide, the table in section
 * 3.7.1.1: 1.5 for quality, 1.724 for balanced, 2 for performance), so 67 and 58 stand for those factors and not for
 * the rounded percentages.
 */
public final class RenderScale {
	/** The steps offered in the settings screen, as percentages: native, quality, balanced, performance. */
	public static final int NATIVE = 100, QUALITY = 67, BALANCED = 58, PERFORMANCE = 50;
	/** The smallest percentage taken. */
	public static final int LEAST = 50;

	private RenderScale() {}

	/** The factor between the size shown and the size drawn for a percentage: 1 at 100, 2 at 50. */
	public static double factor(int percent) {
		if (percent == QUALITY)
			return 1.5;
		if (percent == BALANCED)
			return 1.724;
		return 100.0 / Math.max(LEAST, Math.min(NATIVE, percent));
	}

	/** Whether a percentage draws the world smaller than it is shown. */
	public static boolean scaled(int percent) {
		return percent < NATIVE;
	}

	/** One side of the size the world is drawn at, for that side of the size it is shown at: at least one pixel. */
	public static int renderSide(int outputSide, int percent) {
		if (!scaled(percent))
			return outputSide;
		return Math.max(1, (int) Math.round(outputSide / factor(percent)));
	}

	/** The name of a step in the settings screen's texts (aetheris.options.renderScale.*), or "other" for a percentage in between. */
	public static String stepName(int percent) {
		return switch (percent) {
			case NATIVE -> "native";
			case QUALITY -> "quality";
			case BALANCED -> "balanced";
			case PERFORMANCE -> "performance";
			default -> "other";
		};
	}
}
