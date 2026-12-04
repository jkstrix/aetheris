package com.comedymonkey.aetheris.integration.settings;

/**
 * The game's own video options the settings screen shows, each held as a whole number (ConfigStore turns them into the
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
	CHUNK_UPDATES(0);

	public final int defaultValue;

	GameOption(int defaultValue) {
		this.defaultValue = defaultValue;
	}
}
