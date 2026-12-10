package com.comedymonkey.aetheris.integration.settings;

import java.util.List;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Where the settings screen's values live: the mod's config, the game's own options, and what the screen is told about
 * the machine and the game. In the game it is ConfigStore; in the tests, a table.
 */
public interface SettingStore {
	<T> T get(ModConfigSpec.ConfigValue<T> value);

	<T> void set(ModConfigSpec.ConfigValue<T> value, T to);

	int get(GameOption option);

	void set(GameOption option, int to);

	/**
	 * The graphics card, as the settings see it in the mode chosen. In Aetheris - OpenGL and on the device for OpenGL 4.1
	 * it is as OpenGL names it, and has nothing that needs Vulkan.
	 */
	Card card();

	/**
	 * The card as Aetheris - Vulkan would see it, for whether that mode is offered: what the Vulkan probe found, null when
	 * it has not run (Aetheris - OpenGL does not run it), and a card with nothing on the device for OpenGL 4.1.
	 */
	Card vulkanCard();

	/** The player has chosen Aetheris - Vulkan: Vulkan may now be asked what the card offers, if it has not been. */
	default void vulkanChosen() {}

	boolean modLoaded(String id);

	/**
	 * Why Aetheris cannot draw on this machine or beside the mods installed (the graphics device lacks something, another
	 * renderer is installed), in words a player can read, or null when nothing stops it. The Rendering mode row greys its
	 * Aetheris choices with it.
	 */
	default Text engineBlocker() {
		return null;
	}

	/** The fullscreen modes the monitor offers, as shown, in the monitor's order; empty with no monitor found. */
	List<Text> resolutions();

	/** The largest interface size that fits the window. */
	int largestGuiScale();

	/**
	 * Makes sure NVIDIA's files are in the game's folder (DLSS's, and frame generation's too when asked), offering to
	 * download what is missing, and runs {@code ready} once they are all there; not at all if the player says no or the
	 * download fails.
	 */
	default void withNvidiaFiles(boolean frameGeneration, Runnable ready) {
		withNvidiaFiles(frameGeneration ? NvidiaFiles.FRAME_GENERATION : NvidiaFiles.DLSS, ready);
	}

	/** Which of NVIDIA's files a feature needs: DLSS's alone, or with frame generation's or ray reconstruction's. */
	enum NvidiaFiles {
		DLSS, FRAME_GENERATION, RAY_RECONSTRUCTION
	}

	/** As {@link #withNvidiaFiles(boolean, Runnable)}, for the files a feature needs. */
	void withNvidiaFiles(NvidiaFiles feature, Runnable ready);

	/** The performance overlay's mode: 0 hidden, 1 a summary, 2 the full report (DebugOverlay). */
	int overlay();

	void setOverlay(int mode);

	// ---- the game's other options (modern menus, batch 3)

	/** The sound devices to choose from, the system's default first. */
	List<Text> soundDevices();

	/** The sound device chosen, its place in {@link #soundDevices()}. */
	int soundDevice();

	void setSoundDevice(int index);

	/** A language the game offers: its code (en_us), its name and its region, in the language's own words. */
	record Language(String code, String name, String region) {}

	/** The languages, by name. */
	List<Language> languages();

	/** The language chosen (taking effect as the screen closes, as on the game's own screen). */
	String language();

	void setLanguage(String code);

	boolean rawMouseInputSupported();

	/** Whether the system has a narrator for the game to use. */
	boolean narratorAvailable();

	/** Whether the game's high contrast resource pack is there. */
	boolean highContrastAvailable();

	/** Whether the account and game allow any data collection, and the optional kind. */
	boolean telemetryAllowed();

	boolean extraTelemetryAvailable();

	/** Places an action row's button opens. */
	enum Place {
		CREDITS, ATTRIBUTION, LICENSES, PRIVACY_STATEMENT, FEEDBACK, TELEMETRY_DATA, ACCESSIBILITY_GUIDE
	}

	void open(Place place);
}
