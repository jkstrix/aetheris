package com.comedymonkey.aetheris.integration.settings;

/**
 * The settings screen's sections, down its left side under their groups, in this order. The video sections are the video
 * settings screen as it was; the rest are the game's Options screen and its sub-screens, folded in (modern menus, batch 3).
 */
public enum Section {
	RENDERING("rendering", SectionGroup.VIDEO, false),
	DISPLAY("display", SectionGroup.VIDEO, false),
	WORLD("world", SectionGroup.VIDEO, false),
	UPSCALING("upscaling", SectionGroup.VIDEO, true),
	LIGHTING("lighting", SectionGroup.VIDEO, true),
	RAY_TRACING("rayTracing", SectionGroup.VIDEO, true),
	ATMOSPHERE("atmosphere", SectionGroup.VIDEO, true),
	MATERIALS("materials", SectionGroup.VIDEO, true),
	WATER("water", SectionGroup.VIDEO, true),
	CAMERA("camera", SectionGroup.VIDEO, false),
	ADVANCED("advanced", SectionGroup.VIDEO, false),
	SOUND("sound", SectionGroup.SOUND, false),
	MOVEMENT("movement", SectionGroup.CONTROLS, false),
	MOUSE("mouse", SectionGroup.CONTROLS, false),
	KEY_BINDS("keyBinds", SectionGroup.CONTROLS, false),
	CHAT("chat", SectionGroup.INTERFACE, false),
	LANGUAGE("language", SectionGroup.INTERFACE, false),
	TEXT("text", SectionGroup.INTERFACE, false),
	ACCESSIBILITY("accessibility", SectionGroup.INTERFACE, false),
	MENUS("menus", SectionGroup.INTERFACE, false),
	SKIN("skin", SectionGroup.ACCOUNT, false),
	ONLINE("online", SectionGroup.ACCOUNT, false),
	TELEMETRY("telemetry", SectionGroup.ACCOUNT, false),
	RESOURCE_PACKS("resourcePacks", SectionGroup.PACKS, false),
	CREDITS("credits", SectionGroup.ABOUT, false),
	MOD_BUTTONS("modButtons", SectionGroup.MODS, false);

	/** The section's name in the language file, aetheris.settings.section.<key>. */
	public final String key;
	public final SectionGroup group;
	/** All of it is the engine's, and so dimmed while Rendering mode is Vanilla. */
	public final boolean engine;

	Section(String key, SectionGroup group, boolean engine) {
		this.key = key;
		this.group = group;
		this.engine = engine;
	}

	/**
	 * Shown while the menus are the game's own too: the screen is then only the video settings (opened from the game's
	 * Video Settings button), with the Menus switch so the menus can be put back.
	 */
	public boolean shownWithTheGamesMenus() {
		return group == SectionGroup.VIDEO || this == MENUS;
	}
}
