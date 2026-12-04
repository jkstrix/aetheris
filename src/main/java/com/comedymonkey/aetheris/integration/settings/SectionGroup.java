package com.comedymonkey.aetheris.integration.settings;

/**
 * The headings down the settings screen's left side, each over its sections (the plan's Settings wireframe): the video
 * settings, then the game's own options, which before were the Options screen and its sub-screens.
 */
public enum SectionGroup {
	VIDEO("video"),
	SOUND("sound"),
	CONTROLS("controls"),
	INTERFACE("interface"),
	ACCOUNT("account"),
	PACKS("packs"),
	ABOUT("about"),
	/** Buttons other mods add to the game's Options screen. */
	MODS("mods");

	/** The heading in the language file, aetheris.settings.sectionGroup.<key>. */
	public final String key;

	SectionGroup(String key) {
		this.key = key;
	}
}
