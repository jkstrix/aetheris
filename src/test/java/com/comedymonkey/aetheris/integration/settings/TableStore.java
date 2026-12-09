package com.comedymonkey.aetheris.integration.settings;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.Backend;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * For the tests: the settings screen's store as a table, every config value and game option at its default until set,
 * on an RTX 50-series card unless told otherwise, with NVIDIA's files there (or refused, when {@link #filesRefused}).
 */
class TableStore implements SettingStore {
	static final Card RTX_5090 = new Card("NVIDIA GeForce RTX 5090", true, true, true, 32607, false);
	static final Card RADEON = new Card("AMD Radeon RX 6600", false, false, false, 8176, false);

	final Map<ModConfigSpec.ConfigValue<?>, Object> config = new HashMap<>();
	final Map<GameOption, Integer> game = new EnumMap<>(GameOption.class);
	final Set<String> mods = new HashSet<>();
	/** The card as Vulkan finds it. */
	Card card = RTX_5090;
	/** Whether Vulkan has been asked: false for a game started in Aetheris - OpenGL, until Aetheris - Vulkan is chosen. */
	boolean probed = true;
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

	/** As ConfigStore.card: Vulkan's answer in Aetheris - Vulkan once asked, else the card as OpenGL names it, with nothing of Vulkan's. */
	@Override
	public Card card() {
		return get(AetherisConfig.BACKEND) == Backend.VULKAN && probed ? card : new Card(card.name(), false, false, false, card.memoryMb(), card.integrated());
	}

	@Override
	public Card vulkanCard() {
		return probed ? card : null;
	}

	@Override
	public void vulkanChosen() {
		probed = true;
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
	public void withNvidiaFiles(NvidiaFiles feature, Runnable ready) {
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

	// ---- the game's other options

	int soundDevice;
	String language = "en_us";
	boolean narrator = true, highContrast = true, telemetry = true, extraTelemetry = true;
	final List<Place> opened = new java.util.ArrayList<>();

	@Override
	public List<Text> soundDevices() {
		return List.of(Text.of("options.audioDevice.default"), Text.literal("Speakers"), Text.literal("Headphones"));
	}

	@Override
	public int soundDevice() {
		return soundDevice;
	}

	@Override
	public void setSoundDevice(int index) {
		soundDevice = index;
	}

	@Override
	public List<Language> languages() {
		return List.of(new Language("de_de", "Deutsch", "Deutschland"), new Language("en_us", "English", "US"), new Language("fr_fr", "Français", "France"));
	}

	@Override
	public String language() {
		return language;
	}

	@Override
	public void setLanguage(String code) {
		language = code;
	}

	@Override
	public boolean rawMouseInputSupported() {
		return true;
	}

	@Override
	public boolean narratorAvailable() {
		return narrator;
	}

	@Override
	public boolean highContrastAvailable() {
		return highContrast;
	}

	@Override
	public boolean telemetryAllowed() {
		return telemetry;
	}

	@Override
	public boolean extraTelemetryAvailable() {
		return extraTelemetry;
	}

	@Override
	public void open(Place place) {
		opened.add(place);
	}
}
