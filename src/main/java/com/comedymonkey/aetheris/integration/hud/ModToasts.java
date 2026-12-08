package com.comedymonkey.aetheris.integration.hud;

/**
 * Another mod's toast in Aetheris's look, without knowing how it draws: the card's panel is drawn first, then the toast
 * draws itself over it as ever, but any texture it draws over the whole of its own area (its background: the game's toast
 * sprites, or its own picture) is left out, so the panel shows; and its dark words, written for the game's light toast,
 * are lightened to read on the dark panel. What it draws in the middle (its item, its words, its marks) is its own.
 * <p>
 * Asked by mixin.GuiGraphicsToastMixin for every blit and every string while a mod's toast is drawing, and never
 * otherwise: outside a toast both answers are "leave it be" after one test of a flag.
 */
public final class ModToasts {
	/** A texture within this many pixels of the toast's edges counts as covering it. */
	static final int SLACK = 2;
	private static boolean drawing;
	private static int width, height;

	private ModToasts() {}

	static void begin(int toastWidth, int toastHeight) {
		width = toastWidth;
		height = toastHeight;
		drawing = true;
	}

	static void end() {
		drawing = false;
	}

	/** Whether a blit from x1, y1 to x2, y2 (the toast's own coordinates) is the toast's background, to be left out. */
	public static boolean leaveOut(int x1, int y1, int x2, int y2) {
		return drawing && covers(x1, y1, x2, y2, width, height);
	}

	static boolean covers(int x1, int y1, int x2, int y2, int width, int height) {
		return Math.min(x1, x2) <= SLACK && Math.min(y1, y2) <= SLACK && Math.max(x1, x2) >= width - SLACK && Math.max(y1, y2) >= height - SLACK;
	}

	/** The colour a string is written in: while a mod's toast draws, a dark one lightened to read on the panel. */
	public static int text(int colour) {
		return drawing ? lighten(colour) : colour;
	}

	/**
	 * A colour too dark to read on the panel moved towards white, keeping its hue and alpha, until it is about as light as
	 * the menus' quieter text; a light enough one as it is.
	 */
	static int lighten(int argb) {
		int r = argb >> 16 & 0xFF, g = argb >> 8 & 0xFF, b = argb & 0xFF;
		double light = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
		if (light >= 0.45)
			return argb;
		double t = (0.8 - light) / (1 - light);
		r = (int) Math.round(r + (255 - r) * t);
		g = (int) Math.round(g + (255 - g) * t);
		b = (int) Math.round(b + (255 - b) * t);
		return argb & 0xFF000000 | r << 16 | g << 8 | b;
	}
}
