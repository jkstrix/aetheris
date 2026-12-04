package com.comedymonkey.aetheris.integration.settings;

import java.util.List;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Where the settings screen's values live: the mod's config, the game's own options, and what the screen is told about
 * the machine. In the game it is ConfigStore; in the tests, a table.
 */
public interface SettingStore {
	<T> T get(ModConfigSpec.ConfigValue<T> value);

	<T> void set(ModConfigSpec.ConfigValue<T> value, T to);

	int get(GameOption option);

	void set(GameOption option, int to);

	/** The graphics card, as the settings see it. */
	Card card();

	boolean modLoaded(String id);

	/** The fullscreen modes the monitor offers, as shown, in the monitor's order; empty with no monitor found. */
	List<Text> resolutions();

	/** The largest interface size that fits the window. */
	int largestGuiScale();

	/**
	 * Makes sure NVIDIA's files are in the game's folder (DLSS's, and frame generation's too when asked), offering to
	 * download what is missing, and runs {@code ready} once they are all there; not at all if the player says no or the
	 * download fails.
	 */
	void withNvidiaFiles(boolean frameGeneration, Runnable ready);

	/** The performance overlay's mode: 0 hidden, 1 a summary, 2 the full report (DebugOverlay). */
	int overlay();

	void setOverlay(int mode);
}
