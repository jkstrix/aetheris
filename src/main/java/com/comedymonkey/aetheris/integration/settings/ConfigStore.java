package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.comedymonkey.aetheris.dlss.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.VulkanProbe;
import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.integration.DebugOverlay;
import com.comedymonkey.aetheris.integration.DlssDownloadScreen;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.ParticleStatus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The settings screen's values in the game: the mod's config (each change taking effect at once, as the engine reads
 * the config every frame, and saved as the screen closes), the game's own options, and the card from the Vulkan probe.
 */
public final class ConfigStore implements SettingStore {
	private final Minecraft minecraft;
	private final Options options;
	private final Screen screen;
	private Card card;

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
		}
	}

	private static int flag(boolean on) {
		return on ? 1 : 0;
	}

	private static int percent(double fraction) {
		return (int) Math.round(fraction * 100);
	}

	@Override
	public Card card() {
		if (card == null)
			card = card(VulkanProbe.last());
		return card;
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
	public void withNvidiaFiles(boolean frameGeneration, Runnable ready) {
		List<DlssFiles.Nvidia> needed = new ArrayList<>();
		if (!frameGeneration || AetherisConfig.DLSS.get())
			needed.add(DlssFiles.Nvidia.SUPER_RESOLUTION);
		if (frameGeneration)
			needed.add(DlssFiles.Nvidia.FRAME_GENERATION);
		DlssDownloadScreen.open(screen, minecraft.gameDirectory.toPath(), needed, frameGeneration ? "DLSS Frame Generation" : "DLSS", done -> {
			if (done)
				ready.run();
		});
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
