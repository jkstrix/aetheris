package com.comedymonkey.aetheris.integration.settings;

/**
 * The game's own options the settings screen shows, each held as a whole number (ConfigStore turns them into the
 * game's values): on and off as 1 and 0, a list's choice as its place in the game's list, a fraction as a percentage.
 * Each has the game's own default, for Reset section.
 */
public enum GameOption {
	/** The fullscreen resolution: -1 for the monitor's current mode, else the mode's place in the monitor's list. */
	RESOLUTION(-1),
	FULLSCREEN(0),
	VSYNC(1),
	/** Frames a second, 260 for no limit. */
	FRAME_RATE_LIMIT(120),
	/** 0 for the game choosing. */
	GUI_SCALE(0),
	/** Brightness, 0 to 100. */
	GAMMA(50),
	/** The menu's blur, 0 to 10. */
	MENU_BLUR(5),
	RENDER_DISTANCE(12),
	SIMULATION_DISTANCE(12),
	/** Entity distance as a percentage, 50 to 500. */
	ENTITY_DISTANCE(100),
	/** All, decreased, minimal. */
	PARTICLES(0),
	/** 0 to 7: off, then 3x3 to 15x15. */
	BIOME_BLEND(2),
	/** 0 to 4. */
	MIPMAPS(4),
	/** The game's round shadows under creatures. */
	ENTITY_SHADOWS(1),
	/** Smooth lighting. */
	AMBIENT_OCCLUSION(1),
	/** Off, fast, fancy (the game's own clouds; Aetheris's are the config's). */
	CLOUDS(2),
	VIEW_BOBBING(1),
	/** 0 to 100. */
	FOV_EFFECTS(100),
	/** Distortion effects, 0 to 100. */
	SCREEN_EFFECTS(100),
	/** The game's Hide Lightning Flashes. */
	HIDE_LIGHTNING_FLASHES(0),
	/** Off, crosshair, hotbar. */
	ATTACK_INDICATOR(1),
	/** 0 to 100. */
	GLINT_SPEED(50),
	/** 0 to 100. */
	GLINT_STRENGTH(75),
	AUTOSAVE_INDICATOR(1),
	/** Fast, fancy, fabulous. */
	GRAPHICS(1),
	/** Threaded, semi-blocking, fully blocking. */
	CHUNK_UPDATES(0),

	// ---- the rest of the game's options (modern menus, batch 3: the Options screen and its sub-screens folded in)

	/** Field of view in degrees, 30 to 110. */
	FOV(70),
	/** Volumes, each 0 to 100. Music starts at 0 (the owner; mixin.OptionsMixin). */
	VOLUME_MASTER(100),
	VOLUME_MUSIC(0),
	VOLUME_RECORDS(100),
	VOLUME_WEATHER(100),
	VOLUME_BLOCKS(100),
	VOLUME_HOSTILE(100),
	VOLUME_NEUTRAL(100),
	VOLUME_PLAYERS(100),
	VOLUME_AMBIENT(100),
	VOLUME_VOICE(100),
	SUBTITLES(0),
	DIRECTIONAL_AUDIO(0),
	/** Sneak and sprint: 0 held, 1 toggled. */
	TOGGLE_CROUCH(0),
	TOGGLE_SPRINT(0),
	AUTO_JUMP(0),
	OPERATOR_ITEMS_TAB(0),
	/** 0 to 100, the game's 0 to 1 (shown doubled, as the game shows it: 100 is 200%). */
	SENSITIVITY(50),
	INVERT_MOUSE(0),
	/** The game's slider position, -200 to 100: the sensitivity is 10 to the power of a hundredth of it. */
	SCROLL_SENSITIVITY(0),
	DISCRETE_SCROLLING(0),
	TOUCHSCREEN(0),
	RAW_MOUSE_INPUT(1),
	/** Shown, commands only, hidden. */
	CHAT_VISIBILITY(0),
	CHAT_COLOURS(1),
	CHAT_LINKS(1),
	CHAT_LINKS_PROMPT(1),
	/** Percentages, 0 to 100. */
	CHAT_OPACITY(100),
	TEXT_BACKGROUND_OPACITY(50),
	CHAT_SCALE(100),
	CHAT_LINE_SPACING(0),
	/** Tenths of a second, 0 to 60. */
	CHAT_DELAY(0),
	CHAT_WIDTH(100),
	CHAT_HEIGHT_FOCUSED(100),
	/** The game's default is 0.4375, 90 pixels; 44 is 90 pixels too. */
	CHAT_HEIGHT_UNFOCUSED(44),
	COMMAND_SUGGESTIONS(1),
	HIDE_MATCHED_NAMES(1),
	REDUCED_DEBUG_INFO(0),
	FORCE_UNICODE_FONT(0),
	JAPANESE_GLYPHS(0),
	/** Off, all, chat, system. */
	NARRATOR(0),
	NARRATOR_HOTKEY(1),
	HIGH_CONTRAST(0),
	/** 1 for text backgrounds on chat only, 0 everywhere. */
	TEXT_BACKGROUND_CHAT_ONLY(1),
	/** Tenths, 5 to 100 (a multiplier of 0.5 to 10). */
	NOTIFICATION_TIME(10),
	DARKNESS_PULSING(100),
	DAMAGE_TILT(100),
	MONOCHROME_LOGO(0),
	PANORAMA_SPEED(100),
	HIDE_SPLASH_TEXTS(0),
	SKIN_CAPE(1),
	SKIN_JACKET(1),
	SKIN_LEFT_SLEEVE(1),
	SKIN_RIGHT_SLEEVE(1),
	SKIN_LEFT_PANTS(1),
	SKIN_RIGHT_PANTS(1),
	SKIN_HAT(1),
	/** Left, right. */
	MAIN_HAND(1),
	REALMS_NOTIFICATIONS(1),
	ALLOW_SERVER_LISTING(1),
	/** Optional data collection, as well as the required. */
	TELEMETRY_EXTRA(0);

	public final int defaultValue;

	GameOption(int defaultValue) {
		this.defaultValue = defaultValue;
	}
}
