package com.comedymonkey.aetheris.integration.settings;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * For the tests: the settings screen's store as a table, every config value and game option at its default until set,
 * on an RTX 50-series card unless told otherwise, with NVIDIA's files there (or refused, when {@link #filesRefused}).
 */
final class TableStore implements SettingStore {
	static final Card RTX_5090 = new Card("NVIDIA GeForce RTX 5090", true, true, true, 32607, false);
	static final Card RADEON = new Card("AMD Radeon RX 6600", false, false, false, 8176, false);

	final Map<ModConfigSpec.ConfigValue<?>, Object> config = new HashMap<>();
	final Map<GameOption, Integer> game = new EnumMap<>(GameOption.class);
	final Set<String> mods = new HashSet<>();
	Card card = RTX_5090;
	boolean filesRefused;
	int overlay;

	@Override
	@SuppressWarnings("unchecked")
	public <T> T get(ModConfigSpec.ConfigValue<T> value) {
		return config.containsKey(value) ? (T) config.get(value) : value.getDefault();
	}

	@Override
	public <T> void set(ModConfigSpec.ConfigValue<T> value, T to) {
		config.put(value, to);
	}

	@Override
	public int get(GameOption option) {
		return game.getOrDefault(option, option.defaultValue);
	}

	@Override
	public void set(GameOption option, int to) {
		game.put(option, to);
	}

	@Override
	public Card card() {
		return card;
	}

	@Override
	public boolean modLoaded(String id) {
		return mods.contains(id);
	}

	@Override
	public List<Text> resolutions() {
		return List.of(Text.literal("2560x1440@144"), Text.literal("3840x2160@120"));
	}

	@Override
	public int largestGuiScale() {
		return 4;
	}

	@Override
	public void withNvidiaFiles(boolean frameGeneration, Runnable ready) {
		if (!filesRefused)
			ready.run();
	}

	@Override
	public int overlay() {
		return overlay;
	}

	@Override
	public void setOverlay(int mode) {
		overlay = mode;
	}
}
