package com.comedymonkey.aetheris.integration.settings;

import java.util.Locale;

/**
 * The settings screen's search: a row is found when every word typed is somewhere in its name or its description (or, for
 * a key bind, its key; for a language, its region), whatever the case.
 */
public final class SettingsSearch {
	private SettingsSearch() {}

	public static boolean matches(String query, String... texts) {
		String all = String.join(" ", texts).toLowerCase(Locale.ROOT);
		for (String word : query.toLowerCase(Locale.ROOT).trim().split("\\s+"))
			if (!word.isEmpty() && !all.contains(word))
				return false;
		return true;
	}
}
