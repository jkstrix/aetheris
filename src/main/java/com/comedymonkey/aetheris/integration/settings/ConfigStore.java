package com.comedymonkey.aetheris.integration.settings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import com.comedymonkey.aetheris.dlss.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.VulkanProbe;
import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.Backend;
import com.comedymonkey.aetheris.integration.DebugOverlay;
import com.comedymonkey.aetheris.integration.DlssDownloadScreen;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.Util;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.NarratorStatus;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.CommonLinks;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.client.ParticleStatus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The settings screen's values in the game: the mod's config (each change taking effect at once, as the engine reads
 * the config every frame, and saved as the screen closes), the game's own options (read and written through the game's
 * Options, each change taking effect as on the game's own screens), and the card from the Vulkan probe or from OpenGL.
 */
public final class ConfigStore implements SettingStore {
	private final Minecraft minecraft;
	private final Options options;
	private final Screen screen;
	private Card card;
	/** What the card was made for: the mode was Aetheris - Vulkan, and the probe's answer it was made from (null, none). */
	private boolean cardForVulkan;
	private VulkanProbe.Report cardFrom;
	/** The language chosen on the screen, until it closes; null while unchanged. */
	private String language;

	public ConfigStore(Minecraft minecraft, Screen screen) {
		this.minecraft = minecraft;
		this.options = minecraft.options;
		this.screen = screen;
	}

	@Override
	public <T> T get(ModConfigSpec.ConfigValue<T> value) {
		return value.get();
	}

	@Override
	public <T> void set(ModConfigSpec.ConfigValue<T> value, T to) {
		if (!value.get().equals(to))
			value.set(to);
	}

	@Override
	public int get(GameOption option) {
		return switch (option) {
			case RESOLUTION -> {
				Window window = minecraft.getWindow();
				Monitor monitor = window.findBestMonitor();
				yield monitor == null ? -1 : window.getPreferredFullscreenVideoMode().map(monitor::getVideoModeIndex).orElse(-1);
			}
			case FULLSCREEN -> flag(options.fullscreen().get());
			case VSYNC -> flag(options.enableVsync().get());
			case FRAME_RATE_LIMIT -> options.framerateLimit().get();
			case GUI_SCALE -> options.guiScale().get();
			case GAMMA -> percent(options.gamma().get());
			case MENU_BLUR -> options.menuBackgroundBlurriness().get();
			case RENDER_DISTANCE -> options.renderDistance().get();
			case SIMULATION_DISTANCE -> options.simulationDistance().get();
			case ENTITY_DISTANCE -> percent(options.entityDistanceScaling().get());
			case PARTICLES -> options.particles().get().ordinal();
			case BIOME_BLEND -> options.biomeBlendRadius().get();
			case MIPMAPS -> options.mipmapLevels().get();
			case ENTITY_SHADOWS -> flag(options.entityShadows().get());
			case AMBIENT_OCCLUSION -> flag(options.ambientOcclusion().get());
			case CLOUDS -> switch (options.cloudStatus().get()) {
				case OFF -> 0;
				case FAST -> 1;
				default -> 2;
			};
			case VIEW_BOBBING -> flag(options.bobView().get());
			case FOV_EFFECTS -> percent(options.fovEffectScale().get());
			case SCREEN_EFFECTS -> percent(options.screenEffectScale().get());
			case HIDE_LIGHTNING_FLASHES -> flag(options.hideLightningFlash().get());
			case ATTACK_INDICATOR -> options.attackIndicator().get().ordinal();
			case GLINT_SPEED -> percent(options.glintSpeed().get());
			case GLINT_STRENGTH -> percent(options.glintStrength().get());
			case AUTOSAVE_INDICATOR -> flag(options.showAutosaveIndicator().get());
			case GRAPHICS -> options.graphicsMode().get().ordinal();
			case CHUNK_UPDATES -> options.prioritizeChunkUpdates().get().ordinal();
			default -> MORE.get(option).get().applyAsInt(options);
		};
	}

	@Override
	public void set(GameOption option, int to) {
		switch (option) {
			case RESOLUTION -> {
				// (applied as the screen closes, as the game's own screen does: SettingsScreen.onClose)
				Window window = minecraft.getWindow();
				Monitor monitor = window.findBestMonitor();
				if (monitor != null)
					window.setPreferredFullscreenVideoMode(to < 0 ? Optional.empty() : Optional.of(monitor.getMode(to)));
			}
			case FULLSCREEN -> options.fullscreen().set(to != 0);
			case VSYNC -> options.enableVsync().set(to != 0);
			case FRAME_RATE_LIMIT -> options.framerateLimit().set(to);
			case GUI_SCALE -> {
				if (options.guiScale().get() != to) {
					options.guiScale().set(to);
					// (the game's own screen resizes when its slider is let go; this rebuilds the settings screen)
					minecraft.resizeDisplay();
				}
			}
			case GAMMA -> options.gamma().set(to / 100.0);
			case MENU_BLUR -> options.menuBackgroundBlurriness().set(to);
			case RENDER_DISTANCE -> options.renderDistance().set(to);
			case SIMULATION_DISTANCE -> options.simulationDistance().set(to);
			case ENTITY_DISTANCE -> options.entityDistanceScaling().set(to / 100.0);
			case PARTICLES -> options.particles().set(ParticleStatus.values()[to]);
			case BIOME_BLEND -> options.biomeBlendRadius().set(to);
			case MIPMAPS -> options.mipmapLevels().set(to);
			case ENTITY_SHADOWS -> options.entityShadows().set(to != 0);
			case AMBIENT_OCCLUSION -> options.ambientOcclusion().set(to != 0);
			case CLOUDS -> options.cloudStatus().set(to == 0 ? CloudStatus.OFF : to == 1 ? CloudStatus.FAST : CloudStatus.FANCY);
			case VIEW_BOBBING -> options.bobView().set(to != 0);
			case FOV_EFFECTS -> options.fovEffectScale().set(to / 100.0);
			case SCREEN_EFFECTS -> options.screenEffectScale().set(to / 100.0);
			case HIDE_LIGHTNING_FLASHES -> options.hideLightningFlash().set(to != 0);
			case ATTACK_INDICATOR -> options.attackIndicator().set(AttackIndicatorStatus.values()[to]);
			case GLINT_SPEED -> options.glintSpeed().set(to / 100.0);
			case GLINT_STRENGTH -> options.glintStrength().set(to / 100.0);
			case AUTOSAVE_INDICATOR -> options.showAutosaveIndicator().set(to != 0);
			case GRAPHICS -> options.graphicsMode().set(GraphicsStatus.values()[to]);
			case CHUNK_UPDATES -> options.prioritizeChunkUpdates().set(PrioritizeChunkUpdates.values()[to]);
			default -> MORE.get(option).set().accept(options, to);
		}
	}

	/** How one of the game's other options is read and written as a whole number. */
	private record Access(ToIntFunction<Options> get, ObjIntConsumer<Options> set) {}

	/** The game's options beyond the video ones, each read and written by its kind (GameOption says how it is held). */
	private static final Map<GameOption, Access> MORE = new EnumMap<>(GameOption.class);

	static {
		whole(GameOption.FOV, Options::fov);
		SoundSource[] volumes = {SoundSource.MASTER, SoundSource.MUSIC, SoundSource.RECORDS, SoundSource.WEATHER, SoundSource.BLOCKS,
			SoundSource.HOSTILE, SoundSource.NEUTRAL, SoundSource.PLAYERS, SoundSource.AMBIENT, SoundSource.VOICE};
		GameOption[] volumeOptions = {GameOption.VOLUME_MASTER, GameOption.VOLUME_MUSIC, GameOption.VOLUME_RECORDS, GameOption.VOLUME_WEATHER,
			GameOption.VOLUME_BLOCKS, GameOption.VOLUME_HOSTILE, GameOption.VOLUME_NEUTRAL, GameOption.VOLUME_PLAYERS, GameOption.VOLUME_AMBIENT,
			GameOption.VOLUME_VOICE};
		for (int i = 0; i < volumes.length; i++) {
			SoundSource source = volumes[i];
			percent(volumeOptions[i], options -> options.getSoundSourceOptionInstance(source));
		}
		flag(GameOption.SUBTITLES, Options::showSubtitles);
		flag(GameOption.DIRECTIONAL_AUDIO, Options::directionalAudio);
		flag(GameOption.TOGGLE_CROUCH, Options::toggleCrouch);
		flag(GameOption.TOGGLE_SPRINT, Options::toggleSprint);
		flag(GameOption.AUTO_JUMP, Options::autoJump);
		flag(GameOption.OPERATOR_ITEMS_TAB, Options::operatorItemsTab);
		percent(GameOption.SENSITIVITY, Options::sensitivity);
		flag(GameOption.INVERT_MOUSE, Options::invertYMouse);
		// (the game's slider steps through powers of ten; the half step keeps the game's rounding down on the step chosen)
		MORE.put(GameOption.SCROLL_SENSITIVITY, new Access(options -> (int) Math.round(Math.log10(options.mouseWheelSensitivity().get()) * 100),
			(options, to) -> options.mouseWheelSensitivity().set(Math.pow(10, (to + 0.5) / 100.0))));
		flag(GameOption.DISCRETE_SCROLLING, Options::discreteMouseScroll);
		flag(GameOption.TOUCHSCREEN, Options::touchscreen);
		flag(GameOption.RAW_MOUSE_INPUT, Options::rawMouseInput);
		ordinal(GameOption.CHAT_VISIBILITY, Options::chatVisibility, ChatVisiblity.values());
		flag(GameOption.CHAT_COLOURS, Options::chatColors);
		flag(GameOption.CHAT_LINKS, Options::chatLinks);
		flag(GameOption.CHAT_LINKS_PROMPT, Options::chatLinksPrompt);
		percent(GameOption.CHAT_OPACITY, Options::chatOpacity);
		percent(GameOption.TEXT_BACKGROUND_OPACITY, Options::textBackgroundOpacity);
		percent(GameOption.CHAT_SCALE, Options::chatScale);
		percent(GameOption.CHAT_LINE_SPACING, Options::chatLineSpacing);
		tenths(GameOption.CHAT_DELAY, Options::chatDelay);
		percent(GameOption.CHAT_WIDTH, Options::chatWidth);
		percent(GameOption.CHAT_HEIGHT_FOCUSED, Options::chatHeightFocused);
		percent(GameOption.CHAT_HEIGHT_UNFOCUSED, Options::chatHeightUnfocused);
		flag(GameOption.COMMAND_SUGGESTIONS, Options::autoSuggestions);
		flag(GameOption.HIDE_MATCHED_NAMES, Options::hideMatchedNames);
		flag(GameOption.REDUCED_DEBUG_INFO, Options::reducedDebugInfo);
		flag(GameOption.FORCE_UNICODE_FONT, Options::forceUnicodeFont);
		flag(GameOption.JAPANESE_GLYPHS, Options::japaneseGlyphVariants);
		ordinal(GameOption.NARRATOR, Options::narrator, NarratorStatus.values());
		flag(GameOption.NARRATOR_HOTKEY, Options::narratorHotkey);
		flag(GameOption.HIGH_CONTRAST, Options::highContrast);
		flag(GameOption.TEXT_BACKGROUND_CHAT_ONLY, Options::backgroundForChatOnly);
		tenths(GameOption.NOTIFICATION_TIME, Options::notificationDisplayTime);
		percent(GameOption.DARKNESS_PULSING, Options::darknessEffectScale);
		percent(GameOption.DAMAGE_TILT, Options::damageTiltStrength);
		flag(GameOption.MONOCHROME_LOGO, Options::darkMojangStudiosBackground);
		percent(GameOption.PANORAMA_SPEED, Options::panoramaSpeed);
		flag(GameOption.HIDE_SPLASH_TEXTS, Options::hideSplashTexts);
		part(GameOption.SKIN_CAPE, PlayerModelPart.CAPE);
		part(GameOption.SKIN_JACKET, PlayerModelPart.JACKET);
		part(GameOption.SKIN_LEFT_SLEEVE, PlayerModelPart.LEFT_SLEEVE);
		part(GameOption.SKIN_RIGHT_SLEEVE, PlayerModelPart.RIGHT_SLEEVE);
		part(GameOption.SKIN_LEFT_PANTS, PlayerModelPart.LEFT_PANTS_LEG);
		part(GameOption.SKIN_RIGHT_PANTS, PlayerModelPart.RIGHT_PANTS_LEG);
		part(GameOption.SKIN_HAT, PlayerModelPart.HAT);
		ordinal(GameOption.MAIN_HAND, Options::mainHand, HumanoidArm.values());
		flag(GameOption.REALMS_NOTIFICATIONS, Options::realmsNotifications);
		flag(GameOption.ALLOW_SERVER_LISTING, Options::allowServerListing);
		flag(GameOption.TELEMETRY_EXTRA, Options::telemetryOptInExtra);
	}

	private static void flag(GameOption option, Function<Options, OptionInstance<Boolean>> instance) {
		MORE.put(option, new Access(options -> flag(instance.apply(options).get()), (options, to) -> instance.apply(options).set(to != 0)));
	}

	private static void percent(GameOption option, Function<Options, OptionInstance<Double>> instance) {
		MORE.put(option, new Access(options -> percent(instance.apply(options).get()), (options, to) -> instance.apply(options).set(to / 100.0)));
	}

	/** A number the game steps in tenths (and rounds down to its step: the hundredth keeps it on the step chosen). */
	private static void tenths(GameOption option, Function<Options, OptionInstance<Double>> instance) {
		MORE.put(option, new Access(options -> (int) Math.round(instance.apply(options).get() * 10), (options, to) -> instance.apply(options).set((to + 0.01) / 10.0)));
	}

	private static void whole(GameOption option, Function<Options, OptionInstance<Integer>> instance) {
		MORE.put(option, new Access(options -> instance.apply(options).get(), (options, to) -> instance.apply(options).set(to)));
	}

	private static <E extends Enum<E>> void ordinal(GameOption option, Function<Options, OptionInstance<E>> instance, E[] values) {
		MORE.put(option, new Access(options -> instance.apply(options).get().ordinal(), (options, to) -> instance.apply(options).set(values[to])));
	}

	private static void part(GameOption option, PlayerModelPart part) {
		MORE.put(option, new Access(options -> flag(options.isModelPartEnabled(part)), (options, to) -> options.toggleModelPart(part, to != 0)));
	}

	/** Whether a game option is read and written here (the video options by name above, the rest from MORE), for the tests. */
	static boolean covers(GameOption option) {
		return MORE.containsKey(option) || option.ordinal() <= GameOption.CHUNK_UPDATES.ordinal();
	}

	private static int flag(boolean on) {
		return on ? 1 : 0;
	}

	private static int percent(double fraction) {
		return (int) Math.round(fraction * 100);
	}

	@Override
	public Card card() {
		// (made again when the mode changes or the engine probes as it starts, so that it is never the other mode's answer)
		boolean vulkan = AetherisConfig.vulkan();
		VulkanProbe.Report stored = vulkan ? VulkanProbe.stored() : null;
		if (card == null || vulkan != cardForVulkan || stored != cardFrom) {
			card = card(vulkan, stored, ConfigStore::openGlCard);
			cardForVulkan = vulkan;
			cardFrom = stored;
		}
		return card;
	}

	/**
	 * The card in the mode chosen: what the Vulkan probe found, in Aetheris - Vulkan once the engine has probed; otherwise
	 * as OpenGL names it, with nothing that needs Vulkan, so that it is still suggested settings for. That is Aetheris -
	 * OpenGL, the device for OpenGL 4.1 (where AetherisConfig.vulkan is false), and a machine without Vulkan. No probe is
	 * run for it.
	 */
	static Card card(boolean vulkan, VulkanProbe.Report stored, Supplier<Card> openGl) {
		return vulkan && stored != null && stored.available() ? card(stored) : openGl.get();
	}

	private static Card openGlCard() {
		return Card.fromOpenGl(com.comedymonkey.aetheris.gfx.gl46.OpenGlCard.name(), com.comedymonkey.aetheris.gfx.gl46.OpenGlCard.memoryMb());
	}

	@Override
	public Card vulkanCard() {
		if (Backend.GL41)
			return Card.NONE;
		VulkanProbe.Report stored = VulkanProbe.stored();
		return stored == null ? null : card(stored);
	}

	@Override
	public void vulkanChosen() {
		// (the player has chosen Aetheris - Vulkan, so Vulkan may be asked: this is the probe the engine would make had it
		// started in that mode)
		if (!Backend.GL41 && VulkanProbe.stored() == null)
			VulkanProbe.run();
	}

	/** The card as the settings see it, from what the Vulkan probe found. */
	public static Card card(VulkanProbe.Report report) {
		if (!report.available())
			return Card.NONE;
		boolean dlss = DlssFiles.platformSupported() && Card.dlssByName(report.vendor(), report.device());
		return new Card(report.device(), report.rayTracing() && report.memorySharing(), dlss, dlss && Card.frameGenerationByName(report.device()),
			report.memoryMb(), report.integrated());
	}

	@Override
	public boolean modLoaded(String id) {
		return ModList.get().isLoaded(id);
	}

	@Override
	public Text engineBlocker() {
		com.comedymonkey.aetheris.core.EngineController controller = com.comedymonkey.aetheris.integration.AetherisClient.controller();
		if (controller == null)
			return null;
		// (only what lasts for this run of the game: a failure of the engine is cleared by switching it off and on, which the
		// row must still allow)
		for (com.comedymonkey.aetheris.core.ActivationBlocker blocker : controller.blockers())
			if (blocker.kind() != com.comedymonkey.aetheris.core.ActivationBlocker.Kind.ENGINE_ERROR)
				return Text.of("aetheris.toast.blocked", blocker.message());
		return null;
	}

	@Override
	public List<Text> resolutions() {
		Monitor monitor = minecraft.getWindow().findBestMonitor();
		List<Text> modes = new ArrayList<>();
		if (monitor != null)
			for (int i = 0; i < monitor.getModeCount(); i++) {
				VideoMode mode = monitor.getMode(i);
				modes.add(Text.of("options.fullscreen.entry", mode.getWidth(), mode.getHeight(), mode.getRefreshRate(),
					mode.getRedBits() + mode.getGreenBits() + mode.getBlueBits()));
			}
		return modes;
	}

	@Override
	public int largestGuiScale() {
		return Math.max(1, minecraft.getWindow().calculateScale(0, minecraft.isEnforceUnicode()));
	}

	@Override
	public void withNvidiaFiles(NvidiaFiles feature, Runnable ready) {
		boolean frameGeneration = feature == NvidiaFiles.FRAME_GENERATION;
		List<DlssFiles.Nvidia> needed = new ArrayList<>();
		if (!frameGeneration || AetherisConfig.DLSS.get())
			needed.add(DlssFiles.Nvidia.SUPER_RESOLUTION);
		if (frameGeneration)
			needed.add(DlssFiles.Nvidia.FRAME_GENERATION);
		if (feature == NvidiaFiles.RAY_RECONSTRUCTION)
			needed.add(DlssFiles.Nvidia.RAY_RECONSTRUCTION);
		String name = frameGeneration ? "DLSS Frame Generation" : feature == NvidiaFiles.RAY_RECONSTRUCTION ? "DLSS Ray Reconstruction" : "DLSS";
		DlssDownloadScreen.open(screen, minecraft.gameDirectory.toPath(), needed, name, done -> {
			if (done)
				ready.run();
		});
	}

	@Override
	public List<Text> soundDevices() {
		List<Text> devices = new ArrayList<>();
		devices.add(Text.of("options.audioDevice.default"));
		for (String device : minecraft.getSoundManager().getAvailableSoundDevices())
			devices.add(Text.literal(device.startsWith("OpenAL Soft on ") ? device.substring("OpenAL Soft on ".length()) : device));
		return devices;
	}

	@Override
	public int soundDevice() {
		String chosen = options.soundDevice().get();
		return chosen.isEmpty() ? 0 : minecraft.getSoundManager().getAvailableSoundDevices().indexOf(chosen) + 1;
	}

	@Override
	public void setSoundDevice(int index) {
		List<String> devices = minecraft.getSoundManager().getAvailableSoundDevices();
		String device = index <= 0 || index > devices.size() ? "" : devices.get(index - 1);
		if (!device.equals(options.soundDevice().get()))
			options.soundDevice().set(device);
	}

	@Override
	public List<Language> languages() {
		List<Language> languages = new ArrayList<>();
		minecraft.getLanguageManager().getLanguages().forEach((code, info) -> languages.add(new Language(code, info.name(), info.region())));
		languages.sort(Comparator.comparing(language -> language.name().toLowerCase(Locale.ROOT)));
		return languages;
	}

	@Override
	public String language() {
		return language != null ? language : minecraft.getLanguageManager().getSelected();
	}

	@Override
	public void setLanguage(String code) {
		language = code;
	}

	/**
	 * Puts a changed language into effect, as the screen closes (as the game's own screen does when it is done); true when
	 * the game's resources need loading again for it.
	 */
	public boolean applyLanguage() {
		if (language == null || language.equals(minecraft.getLanguageManager().getSelected()))
			return false;
		minecraft.getLanguageManager().setSelected(language);
		options.languageCode = language;
		language = null;
		return true;
	}

	@Override
	public boolean rawMouseInputSupported() {
		return InputConstants.isRawMouseInputSupported();
	}

	@Override
	public boolean narratorAvailable() {
		return minecraft.getNarrator().isActive();
	}

	@Override
	public boolean highContrastAvailable() {
		return minecraft.getResourcePackRepository().getAvailableIds().contains("high_contrast");
	}

	@Override
	public boolean telemetryAllowed() {
		return minecraft.allowsTelemetry();
	}

	@Override
	public boolean extraTelemetryAvailable() {
		return minecraft.extraTelemetryAvailable();
	}

	@Override
	public void open(Place place) {
		switch (place) {
			case CREDITS -> minecraft.setScreen(new WinScreen(false, () -> minecraft.setScreen(screen)));
			case ATTRIBUTION -> ConfirmLinkScreen.confirmLinkNow(screen, CommonLinks.ATTRIBUTION);
			case LICENSES -> ConfirmLinkScreen.confirmLinkNow(screen, CommonLinks.LICENSES);
			case PRIVACY_STATEMENT -> ConfirmLinkScreen.confirmLinkNow(screen, CommonLinks.PRIVACY_STATEMENT);
			case FEEDBACK -> ConfirmLinkScreen.confirmLinkNow(screen, CommonLinks.RELEASE_FEEDBACK);
			case ACCESSIBILITY_GUIDE -> ConfirmLinkScreen.confirmLinkNow(screen, CommonLinks.ACCESSIBILITY_HELP);
			case TELEMETRY_DATA -> {
				Path folder = minecraft.getTelemetryManager().getLogDirectory();
				if (Files.exists(folder) || folder.toFile().mkdirs())
					Util.getPlatform().openPath(folder);
			}
		}
	}

	@Override
	public int overlay() {
		return DebugOverlay.mode();
	}

	@Override
	public void setOverlay(int mode) {
		DebugOverlay.setMode(mode);
	}
}
