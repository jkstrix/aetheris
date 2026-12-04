package com.comedymonkey.aetheris.integration.settings;

import java.util.Arrays;

/**
 * Words for the settings screen, kept apart from the game's text classes so the settings model can be tested without the
 * game: a language key with its arguments (each a number, a string or another Text), or literal words such as a card's
 * name. The screen turns them into the game's components (SettingsScreen.component).
 */
public record Text(String key, boolean literal, Object... args) {
	public static Text of(String key, Object... args) {
		return new Text(key, false, args);
	}

	public static Text literal(String words) {
		return new Text(words, true);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Text text && text.key.equals(key) && text.literal == literal && Arrays.deepEquals(text.args, args);
	}

	@Override
	public int hashCode() {
		return key.hashCode() * 31 + Arrays.deepHashCode(args);
	}

	@Override
	public String toString() {
		return literal ? key : key + (args.length == 0 ? "" : Arrays.deepToString(args));
	}
}
