package com.comedymonkey.aetheris.integration.hud;

import net.minecraft.world.BossEvent;

/**
 * The reckoning behind a boss bar's row ({@link BossBars}), kept apart from the drawing so it can be tested: its sizes, its
 * colour, its notches, its share as words, and the trail of health just lost. Lengths are GUI pixels.
 * <p>
 * A row, left to right: its edge, a stripe in the boss's colour, a tag with the name (as wide as the widest name showing,
 * so the bars line up), the bar, the share, its edge.
 */
final class BossRow {
	static final int HEIGHT = 13, GAP = 3, STRIPE = 2, BAR = 125, BAR_HEIGHT = 4, PAD = 5, TOP = 8, MARGIN = 8;
	static final int LEAST_TAG = 60;
	/** How long the trail of health just lost holds before it falls, and how fast it falls (a share a second). */
	static final long TRAIL_HOLD_MILLIS = 450;
	static final float TRAIL_FALL = 0.6f;

	private BossRow() {}

	/** The boss bar colours, tuned to sit beside the menus' amber, in the order of BossEvent.BossBarColor. */
	private static final int[] COLOURS = { 0xFFE85FC4, 0xFF4F8FE8, 0xFFE0483E, 0xFF5BBF5A, 0xFFE8C84A, 0xFF9B5BE0, 0xFFE6E6E6 };

	static int colour(BossEvent.BossBarColor colour) {
		return COLOURS[colour.ordinal() % COLOURS.length];
	}

	/** The notches a bar is cut into: none for a plain bar. */
	static int notches(BossEvent.BossBarOverlay overlay) {
		return switch (overlay) {
			case PROGRESS -> 0;
			case NOTCHED_6 -> 6;
			case NOTCHED_10 -> 10;
			case NOTCHED_12 -> 12;
			case NOTCHED_20 -> 20;
		};
	}

	/** Where the notches fall from the bar's left, each a gap one pixel wide. */
	static int[] notchPlaces(int count, int width) {
		if (count <= 1)
			return new int[0];
		int[] places = new int[count - 1];
		for (int i = 1; i < count; i++)
			places[i - 1] = Math.round((float) width * i / count);
		return places;
	}

	/** How far a bar is filled, in pixels: some of it shows for any health left. */
	static int filled(float share, int width) {
		float clamped = Math.max(0, Math.min(1, share));
		int pixels = Math.round(width * clamped);
		return clamped > 0 && pixels == 0 ? 1 : pixels;
	}

	static String percent(float share) {
		return Math.round(Math.max(0, Math.min(1, share)) * 100) + "%";
	}

	/** Everything but the tag: edges, stripe, the gaps, the bar, the share. */
	static int fixedWidth(int percentWidth) {
		return 2 + STRIPE + PAD + BAR + PAD + percentWidth + PAD;
	}

	/** The tag's width: the widest name and its insets, at least LEAST_TAG, and never so wide that the row leaves the screen. */
	static int tagWidth(int widestName, int guiWidth, int percentWidth) {
		int most = Math.max(LEAST_TAG, guiWidth - 2 * MARGIN - fixedWidth(percentWidth));
		return Math.max(LEAST_TAG, Math.min(most, widestName + 8));
	}

	/**
	 * The trail of health just lost, drawn faint after the bar: it holds a moment at the health there was before the hit,
	 * then falls to meet the bar. Healing has no trail.
	 */
	static final class Trail {
		float shown = -1, last = -1;
		long holdUntil;
		long updated;

		/** The trail's end now, for a bar at {@code share}. */
		float update(float share, long millis) {
			if (shown < 0) {
				shown = last = share;
				updated = millis;
				return share;
			}
			if (share < last - 0.0005f)
				holdUntil = millis + TRAIL_HOLD_MILLIS;
			if (share >= shown)
				shown = share;
			else if (millis > holdUntil)
				shown = Math.max(share, shown - TRAIL_FALL * (millis - Math.max(updated, holdUntil)) / 1000f);
			last = share;
			updated = millis;
			return shown;
		}
	}
}
