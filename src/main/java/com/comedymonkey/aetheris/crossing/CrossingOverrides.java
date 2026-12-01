package com.comedymonkey.aetheris.crossing;

import java.util.function.UnaryOperator;

/**
 * What the owner can set while the game runs to hold or tune the crossing (docs/phases/16-the-portal-crossing.md), read
 * from system properties each frame (the dev remote's {@code prop name value} sets one):
 * <ul>
 * <li>{@code aetheris.crossing}: a number from 0 to 1 that the crossing is held at, whatever the player is doing, so
 * that any moment of it can be held still and looked at without standing in a portal;</li>
 * <li>{@code aetheris.crossingArriving}: {@code true} to show that held moment as arriving rather than going in;</li>
 * <li>{@code aetheris.crossingBolts}, {@code aetheris.crossingFlash}, {@code aetheris.crossingTurn},
 * {@code aetheris.crossingPull}: multipliers of how many bolts come, how strong the flashes are, how fast the tear turns
 * and how far the world falls inward and is twisted.</li>
 * </ul>
 * A property not set, empty, or not a number is as if not set: no held moment, multipliers of 1.
 *
 * @param strength the held strength, 0 to 1; null when not held
 * @param arriving whether the held moment is shown as arriving
 */
public record CrossingOverrides(Float strength, boolean arriving, float bolts, float flash, float turn, float pull) {
	public static final String STRENGTH = "aetheris.crossing", ARRIVING = "aetheris.crossingArriving", BOLTS = "aetheris.crossingBolts",
		FLASH = "aetheris.crossingFlash", TURN = "aetheris.crossingTurn", PULL = "aetheris.crossingPull";
	/** The largest any multiplier may be made: far past anything that looks right, short of what would be unsafe to draw. */
	public static final float MOST = 10;

	/** None set. */
	public static final CrossingOverrides NONE = new CrossingOverrides(null, false, 1, 1, 1, 1);

	/** The overrides as the properties stand now. */
	public static CrossingOverrides read(UnaryOperator<String> properties) {
		Float held = number(properties.apply(STRENGTH));
		return new CrossingOverrides(held == null ? null : Math.max(0, Math.min(1, held)), Boolean.parseBoolean(trimmed(properties.apply(ARRIVING))),
			multiplier(properties.apply(BOLTS)), multiplier(properties.apply(FLASH)), multiplier(properties.apply(TURN)), multiplier(properties.apply(PULL)));
	}

	private static float multiplier(String text) {
		Float value = number(text);
		return value == null ? 1 : Math.max(0, Math.min(MOST, value));
	}

	private static Float number(String text) {
		String value = trimmed(text);
		if (value == null || value.isEmpty())
			return null;
		try {
			float parsed = Float.parseFloat(value);
			return Float.isFinite(parsed) ? parsed : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String trimmed(String text) {
		return text == null ? null : text.strip();
	}
}
