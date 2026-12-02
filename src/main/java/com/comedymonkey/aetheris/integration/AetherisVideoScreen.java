package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import com.mojang.serialization.Codec;

import net.minecraft.ChatFormatting;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.UnsupportedGraphicsWarningScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * Aetheris's video settings, opened in place of the game's own Video Settings screen. It holds the engine's
 * settings in groups, then those of the game's video settings that still mean something while the engine draws the
 * world. The game's own screen stays one button away, and is the only place for the settings left out here.
 * <p>
 * The engine's settings are kept in the mod's config file ({@link AetherisConfig}) and take effect as they are
 * changed, except where a setting's tooltip says otherwise.
 */
public final class AetherisVideoScreen extends OptionsSubScreen {
	private static final Component TITLE = Component.translatable("aetheris.options.title");
	/** The video memory budget is chosen in steps of this many megabytes. */
	private static final int BUDGET_STEP_MB = 512, BUDGET_STEPS = 64;

	private final int oldMipmaps;

	/**
	 * Swaps the game's video settings screen for this one as it opens. It is left alone when it is opened from this
	 * screen (the button that asks for it) or comes back from its own warning about graphics modes.
	 */
	static void onOpening(ScreenEvent.Opening event) {
		Screen opening = event.getNewScreen();
		if (opening == null || opening.getClass() != VideoSettingsScreen.class || !AetherisConfig.SPEC.isLoaded())
			return;
		Screen from = event.getCurrentScreen();
		if (from instanceof AetherisVideoScreen || from instanceof UnsupportedGraphicsWarningScreen)
			return;
		event.setNewScreen(new AetherisVideoScreen(from, net.minecraft.client.Minecraft.getInstance().options));
	}

	private AetherisVideoScreen(Screen lastScreen, Options options) {
		super(lastScreen, options, TITLE);
		this.oldMipmaps = options.mipmapLevels().get();
	}

	@Override
	protected void addOptions() {
		header("engine");
		list.addSmall(toggle("enabled", AetherisConfig.ENABLED.get(), AetherisConfig.ENABLED::set),
			new OptionInstance<>("aetheris.options.overlay", tip("overlay"),
				// a button that steps through values writes the caption itself
				(caption, value) -> Component.translatable("aetheris.options.overlay." + value),
				new OptionInstance.Enum<>(List.of(0, 1, 2), Codec.INT), DebugOverlay.mode(), DebugOverlay::setMode));

		header("lighting");
		list.addSmall(toggle("engineLighting", AetherisConfig.ENGINE_LIGHTING.get(), AetherisConfig.ENGINE_LIGHTING::set),
			toggle("shadows", AetherisConfig.SHADOWS.get(), AetherisConfig.SHADOWS::set),
			toggle("entityShadows", AetherisConfig.ENTITY_SHADOWS.get(), AetherisConfig.ENTITY_SHADOWS::set),
			new OptionInstance<>("aetheris.options.shadowDistance", tip("shadowDistance"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("aetheris.options.blocks", value)),
				new OptionInstance.IntRange(32, 256), AetherisConfig.SHADOW_DISTANCE.get(), AetherisConfig.SHADOW_DISTANCE::set),
			new OptionInstance<>("aetheris.options.shadowResolution", tip("shadowResolution"),
				(caption, value) -> Component.literal(Integer.toString(value)),
				new OptionInstance.Enum<>(List.of(2048, 4096, 8192), Codec.INT), AetherisConfig.shadowResolution(), AetherisConfig.SHADOW_RESOLUTION::set));
		list.addSmall(toggle("lightSources", AetherisConfig.LIGHT_SOURCES.get(), AetherisConfig.LIGHT_SOURCES::set),
			toggle("heldLights", AetherisConfig.HELD_LIGHTS.get(), AetherisConfig.HELD_LIGHTS::set),
			new OptionInstance<>("aetheris.options.lightShadows", tip("lightShadows"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.literal(Integer.toString(value))),
				new OptionInstance.IntRange(0, 8), AetherisConfig.LIGHT_SHADOWS.get(), AetherisConfig.LIGHT_SHADOWS::set),
			// how far lamps are lit in their own colour (docs/phases/16-far-lamps.md)
			new OptionInstance<>("aetheris.options.lampDistance", tip("lampDistance"),
				(caption, value) -> Options.genericValueLabel(caption, value <= 48 ? Component.translatable("aetheris.options.lampDistance.near")
					: Component.translatable("aetheris.options.blocks", value)),
				new OptionInstance.Enum<>(AetherisConfig.LAMP_DISTANCES, Codec.INT), AetherisConfig.lampDistance(), AetherisConfig.LAMP_DISTANCE::set));
		list.addSmall(toggle("relightEntities", AetherisConfig.RELIGHT_ENTITIES.get(), AetherisConfig.RELIGHT_ENTITIES::set));
		// Create, Sable and Flywheel (docs/phases/13-create-and-sub-levels.md)
		list.addSmall(toggle("movingStructures", AetherisConfig.MOVING_STRUCTURES.get(), AetherisConfig.MOVING_STRUCTURES::set),
			toggle("flywheelBackend", AetherisConfig.FLYWHEEL_BACKEND.get(), AetherisConfig.FLYWHEEL_BACKEND::set));
		list.addSmall(toggle("veilLights", AetherisConfig.VEIL_LIGHTS.get(), AetherisConfig.VEIL_LIGHTS::set),
			new OptionInstance<>("aetheris.options.veilLightStrength", tip("veilLightStrength"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("aetheris.options.percent", value)),
				new OptionInstance.IntRange(10, 300), AetherisConfig.VEIL_LIGHT_STRENGTH.get(), AetherisConfig.VEIL_LIGHT_STRENGTH::set));
		list.addSmall(toggle("reflections", AetherisConfig.REFLECTIONS.get(), AetherisConfig.REFLECTIONS::set));
		list.addSmall(toggle("sky", AetherisConfig.SKY.get(), AetherisConfig.SKY::set), clouds(),
			new OptionInstance<>("aetheris.options.volumetric", tip("volumetric"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("aetheris.options.percent", value)),
				new OptionInstance.IntRange(0, 200), AetherisConfig.VOLUMETRIC.get(), AetherisConfig.VOLUMETRIC::set));
		list.addSmall(new OptionInstance<>("aetheris.options.bloom", tip("bloom"),
			(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("aetheris.options.percent", value)),
			new OptionInstance.IntRange(0, 200), AetherisConfig.BLOOM.get(), AetherisConfig.BLOOM::set));
		list.addSmall(new OptionInstance<>("aetheris.options.look", tip("look"),
			(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("aetheris.options.percent", value)),
			new OptionInstance.IntRange(0, 100), AetherisConfig.LOOK.get(), AetherisConfig.LOOK::set),
			// the Nether portal's crossing (docs/phases/16-the-portal-crossing.md), which is drawn with the look
			toggle("portalCrossing", AetherisConfig.PORTAL_CROSSING.get(), AetherisConfig.PORTAL_CROSSING::set));
		// automatic exposure (docs/phases/13-automatic-exposure.md): on or off, and the player's compensation in tenths of a stop
		list.addSmall(toggle("autoExposure", AetherisConfig.AUTO_EXPOSURE.get(), AetherisConfig.AUTO_EXPOSURE::set),
			new OptionInstance<>("aetheris.options.exposureCompensation", tip("exposureCompensation"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("aetheris.options.stops", String.format(java.util.Locale.ROOT, "%+.1f", value / 10.0))),
				new OptionInstance.IntRange(-20, 20), AetherisConfig.EXPOSURE_COMPENSATION.get(), AetherisConfig.EXPOSURE_COMPENSATION::set));
		list.addSmall(new OptionInstance<>("aetheris.options.farTerrain", tip("farTerrain"),
			(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("options.chunks", value)),
			new OptionInstance.IntRange(0, 128), AetherisConfig.FAR_TERRAIN.get(), AetherisConfig.FAR_TERRAIN::set));

		header("materials");
		list.addSmall(toggle("waterRipples", AetherisConfig.WATER_RIPPLES.get(), AetherisConfig.WATER_RIPPLES::set),
			toggle("builtInPbr", AetherisConfig.BUILT_IN_PBR.get(), AetherisConfig.BUILT_IN_PBR::set));
		list.addSmall(toggle("parallax", AetherisConfig.PARALLAX.get(), AetherisConfig.PARALLAX::set),
			toggle("parallaxShadows", AetherisConfig.PARALLAX_SHADOWS.get(), AetherisConfig.PARALLAX_SHADOWS::set),
			new OptionInstance<>("aetheris.options.parallaxDepth", tip("parallaxDepth"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("aetheris.options.percent", value)),
				new OptionInstance.IntRange(10, 200), AetherisConfig.PARALLAX_DEPTH.get(), AetherisConfig.PARALLAX_DEPTH::set));

		header("raytracing");
		list.addSmall(toggle("tracedShadows", AetherisConfig.TRACED_SHADOWS.get(), AetherisConfig.TRACED_SHADOWS::set),
			toggle("tracedReflections", AetherisConfig.TRACED_REFLECTIONS.get(), AetherisConfig.TRACED_REFLECTIONS::set),
			toggle("flywheelShadows", AetherisConfig.FLYWHEEL_SHADOWS.get(), AetherisConfig.FLYWHEEL_SHADOWS::set),
			new OptionInstance<>("aetheris.options.tracedBounce", tip("tracedBounce"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("aetheris.options.percent", value)),
				new OptionInstance.IntRange(0, 300), AetherisConfig.TRACED_BOUNCE.get(), AetherisConfig.TRACED_BOUNCE::set));
		// light bent by glass (docs/phases/14-light-through-glass.md)
		list.addSmall(toggle("tracedRefraction", AetherisConfig.TRACED_REFRACTION.get(), AetherisConfig.TRACED_REFRACTION::set));
		// how many of the frame's rays are sent, traded for the picture (docs/phases/15-cost-of-the-frames-rays.md)
		list.addSmall(new OptionInstance<>("aetheris.options.tracedLampRays", tip("tracedLampRays"),
			(caption, value) -> Options.genericValueLabel(caption, Component.translatable(value == 1 ? "aetheris.options.tracedLampRays.all" : "aetheris.options.tracedLampRays.half")),
			new OptionInstance.IntRange(1, 2), AetherisConfig.TRACED_LAMP_RAYS.get(), AetherisConfig.TRACED_LAMP_RAYS::set),
			new OptionInstance<>("aetheris.options.tracedBounceRays", tip("tracedBounceRays"),
				(caption, value) -> Options.genericValueLabel(caption, value == 1 ? Component.translatable("aetheris.options.tracedBounceRays.all")
					: Component.translatable("aetheris.options.tracedBounceRays.oneIn", value)),
				new OptionInstance.IntRange(1, 4), AetherisConfig.TRACED_BOUNCE_RAYS.get(), AetherisConfig.TRACED_BOUNCE_RAYS::set));
		// lamps too faint at a pixel to matter (docs/phases/15-culling-the-lights.md)
		list.addSmall(new OptionInstance<>("aetheris.options.tracedFaintLamps", tip("tracedFaintLamps"),
			(caption, value) -> Options.genericValueLabel(caption, Component.translatable(value == 1 ? "aetheris.options.tracedFaintLamps.all" : "aetheris.options.tracedFaintLamps.notFaint")),
			new OptionInstance.IntRange(1, 2), AetherisConfig.TRACED_FAINT_LAMPS.get(), AetherisConfig.TRACED_FAINT_LAMPS::set));
		// far terrain in the rays' world (docs/phases/14-far-terrain-in-the-ray-scene.md)
		list.addSmall(toggle("tracedFarTerrain", AetherisConfig.TRACED_FAR_TERRAIN.get(), AetherisConfig.TRACED_FAR_TERRAIN::set));
		// the engine's own upscaling (docs/architecture/13-upscaling-and-frame-generation.md, stages U1 to U4)
		list.addSmall(renderScale(), toggle("temporalUpscaler", AetherisConfig.TEMPORAL_UPSCALER.get(), AetherisConfig.TEMPORAL_UPSCALER::set));
		// NVIDIA's DLSS (stage N2) and frame generation (stage F1, docs/phases/12-frame-generation.md)
		list.addSmall(toggle("dlss", AetherisConfig.DLSS.get(), this::dlssSwitched),
			toggle("frameGeneration", AetherisConfig.FRAME_GENERATION.get(), this::frameGenerationSwitched));
		list.addSmall(toggle("jitter", AetherisConfig.JITTER.get(), AetherisConfig.JITTER::set),
			toggle("motionVectors", AetherisConfig.MOTION_VECTORS.get(), AetherisConfig.MOTION_VECTORS::set));
		// motion blur and its shutter (docs/phases/13-motion-blur.md)
		list.addSmall(toggle("motionBlur", AetherisConfig.MOTION_BLUR.get(), AetherisConfig.MOTION_BLUR::set),
			new OptionInstance<>("aetheris.options.motionBlurShutter", tip("motionBlurShutter"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("aetheris.options.percent", value)),
				new OptionInstance.IntRange(0, 100), AetherisConfig.MOTION_BLUR_SHUTTER.get(), AetherisConfig.MOTION_BLUR_SHUTTER::set));

		header("system");
		list.addSmall(new OptionInstance<>("aetheris.options.vramBudget", tip("vramBudget"),
			(caption, value) -> Options.genericValueLabel(caption,
				value == 0 ? Component.translatable("aetheris.options.vramBudget.auto") : Component.translatable("aetheris.options.megabytes", value * BUDGET_STEP_MB)),
			new OptionInstance.IntRange(0, BUDGET_STEPS), Math.min(BUDGET_STEPS, AetherisConfig.VRAM_BUDGET_MB.get() / BUDGET_STEP_MB),
			value -> AetherisConfig.VRAM_BUDGET_MB.set(value * BUDGET_STEP_MB)),
			toggle("gpuDebug", AetherisConfig.GPU_DEBUG.get(), AetherisConfig.GPU_DEBUG::set));

		header("game");
		list.addBig(resolution());
		list.addSmall(new GuiScaleSlider(), options.framerateLimit().createButton(options));
		list.addSmall(options.fullscreen(), options.enableVsync(), options.renderDistance(),
			options.simulationDistance(), options.gamma(), options.ambientOcclusion(), options.biomeBlendRadius(), options.mipmapLevels(),
			options.particles(), options.entityShadows(), options.entityDistanceScaling(), options.bobView(),
			options.fovEffectScale(), options.screenEffectScale(), options.attackIndicator(), options.showAutosaveIndicator(), options.glintSpeed(),
			options.glintStrength(), options.menuBackgroundBlurriness());
	}

	/**
	 * The interface's size as a slider that changes nothing until it is let go: the game's own control resizes the
	 * whole screen at every step, moving the control out from under the pointer. Moved with the keyboard, where there
	 * is no letting go, each step applies at once.
	 */
	private final class GuiScaleSlider extends AbstractSliderButton {
		/** The largest size that fits the window; 0 on the slider is the game choosing for itself. */
		private final int largest = Math.max(1, minecraft.getWindow().calculateScale(0, minecraft.isEnforceUnicode()));
		private boolean held;

		GuiScaleSlider() {
			super(0, 0, 150, 20, Component.empty(), 0);
			value = Math.min(options.guiScale().get(), largest) / (double) largest;
			updateMessage();
		}

		private int chosen() {
			return (int) Math.round(value * largest);
		}

		@Override
		protected void updateMessage() {
			int scale = chosen();
			setMessage(Options.genericValueLabel(Component.translatable("options.guiScale"),
				scale == 0 ? Component.translatable("options.guiScale.auto") : Component.literal(Integer.toString(scale))));
		}

		@Override
		public void onClick(double mouseX, double mouseY) {
			held = true;
			super.onClick(mouseX, mouseY);
		}

		@Override
		protected void applyValue() {
			if (!held)
				commit();
		}

		@Override
		public void onRelease(double mouseX, double mouseY) {
			held = false;
			super.onRelease(mouseX, mouseY);
			commit();
		}

		/** Applies the size chosen. Resizing rebuilds the screen, so this slider is not used again afterwards. */
		private void commit() {
			int scale = chosen();
			if (scale == options.guiScale().get())
				return;
			options.guiScale().set(scale);
			options.save();
			minecraft.resizeDisplay();
		}
	}

	/** A group's title, across the row. */
	private void header(String group) {
		Component text = Component.translatable("aetheris.options.group." + group).withStyle(ChatFormatting.YELLOW);
		list.addSmall(new StringWidget(0, 0, 310, 20, text, font), null);
	}

	private static OptionInstance.TooltipSupplier<Object> rawTip(String name) {
		return OptionInstance.cachedConstantTooltip(Component.translatable("aetheris.options." + name + ".tooltip"));
	}

	@SuppressWarnings("unchecked")
	private static <T> OptionInstance.TooltipSupplier<T> tip(String name) {
		// a tooltip that is the same for every value does not care what type the value is
		return (OptionInstance.TooltipSupplier<T>) (OptionInstance.TooltipSupplier<?>) rawTip(name);
	}

	/**
	 * The one setting for clouds: off, the game's own (fast or fancy), or Aetheris's. It stands for two settings, the
	 * game's Clouds and the engine's, which were first shown as two buttons; the owner's verdict: "there are now two
	 * cloud settings". The engine's clouds are drawn only while the game's are not off, so choosing them switches the
	 * game's on as well.
	 */
	private OptionInstance<Integer> clouds() {
		CloudStatus game = options.cloudStatus().get();
		int now = game == CloudStatus.OFF ? 0 : AetherisConfig.CLOUDS.get() ? 3 : game == CloudStatus.FAST ? 1 : 2;
		return new OptionInstance<>("aetheris.options.clouds", tip("clouds"),
			(caption, value) -> Component.translatable(switch (value) {
				case 0 -> "options.off";
				case 1 -> "options.clouds.fast";
				case 2 -> "options.clouds.fancy";
				default -> "aetheris.options.clouds.engine";
			}),
			new OptionInstance.Enum<>(List.of(0, 1, 2, 3), Codec.INT), now, value -> {
				options.cloudStatus().set(value == 0 ? CloudStatus.OFF : value == 1 ? CloudStatus.FAST : CloudStatus.FANCY);
				if (value != 0)
					AetherisConfig.CLOUDS.set(value == 3);
			});
	}

	/**
	 * The render scale, stepping through DLSS's named steps. A percentage between them, set in the config file, is kept
	 * among the steps so the button can show it and step on from it.
	 */
	private static OptionInstance<Integer> renderScale() {
		int now = AetherisConfig.RENDER_SCALE.get();
		List<Integer> steps = new ArrayList<>(List.of(com.comedymonkey.aetheris.upscale.RenderScale.NATIVE, com.comedymonkey.aetheris.upscale.RenderScale.QUALITY,
			com.comedymonkey.aetheris.upscale.RenderScale.BALANCED, com.comedymonkey.aetheris.upscale.RenderScale.PERFORMANCE));
		if (!steps.contains(now))
			steps.add(now);
		return new OptionInstance<>("aetheris.options.renderScale", tip("renderScale"),
			(caption, value) -> Options.genericValueLabel(caption,
				Component.translatable("aetheris.options.renderScale." + com.comedymonkey.aetheris.upscale.RenderScale.stepName(value), value)),
			new OptionInstance.Enum<>(steps, Codec.INT), now, AetherisConfig.RENDER_SCALE::set);
	}

	/**
	 * DLSS switched on or off. Switched on without NVIDIA's file in the game's folder, it first offers to download it
	 * (DlssDownloadScreen): DLSS is on only if that ends with the file there.
	 */
	private void dlssSwitched(boolean on) {
		if (!on) {
			AetherisConfig.DLSS.set(false);
			return;
		}
		java.nio.file.Path game = minecraft.gameDirectory.toPath();
		java.nio.file.Path file = game.resolve("aetheris").resolve("nvidia").resolve(com.comedymonkey.aetheris.gfx.vk.DlssFiles.NVIDIA_NAME);
		if (java.nio.file.Files.isRegularFile(file)) {
			AetherisConfig.DLSS.set(true);
			return;
		}
		AetherisConfig.DLSS.set(false);
		DlssDownloadScreen.open(this, game, ready -> AetherisConfig.DLSS.set(ready));
	}

	/**
	 * Frame generation switched on or off. It needs the picture presented through Vulkan, so switching it on switches
	 * that on too (switching it off leaves presenting as it is). Switched on without NVIDIA's frame generation file in the
	 * game's folder (and DLSS's too, when DLSS is on and its file has gone), it first offers to download what is missing
	 * (DlssDownloadScreen, which says plainly when there are two files): frame generation is on only if that ends with
	 * every file there.
	 */
	private void frameGenerationSwitched(boolean on) {
		if (!on) {
			AetherisConfig.FRAME_GENERATION.set(false);
			return;
		}
		List<com.comedymonkey.aetheris.gfx.vk.DlssFiles.Nvidia> needed = new ArrayList<>(List.of(com.comedymonkey.aetheris.gfx.vk.DlssFiles.Nvidia.FRAME_GENERATION));
		if (AetherisConfig.DLSS.get())
			needed.add(0, com.comedymonkey.aetheris.gfx.vk.DlssFiles.Nvidia.SUPER_RESOLUTION);
		AetherisConfig.FRAME_GENERATION.set(false);
		DlssDownloadScreen.open(this, minecraft.gameDirectory.toPath(), needed, "DLSS Frame Generation", ready -> {
			if (!ready)
				return;
			AetherisConfig.PRESENT_THROUGH_VULKAN.set(true);
			AetherisConfig.FRAME_GENERATION.set(true);
		});
	}

	private static OptionInstance<Boolean> toggle(String name, boolean now, Consumer<Boolean> set) {
		return OptionInstance.createBoolean("aetheris.options." + name, tip(name), now, set);
	}

	/** The fullscreen resolution, as the game's own video settings screen offers it (VideoSettingsScreen.addOptions). */
	private OptionInstance<Integer> resolution() {
		Window window = minecraft.getWindow();
		Monitor monitor = window.findBestMonitor();
		int current = monitor == null ? -1 : window.getPreferredFullscreenVideoMode().map(monitor::getVideoModeIndex).orElse(-1);
		return new OptionInstance<>("options.fullscreen.resolution", OptionInstance.noTooltip(), (caption, index) -> {
			if (monitor == null)
				return Component.translatable("options.fullscreen.unavailable");
			if (index == -1)
				return Options.genericValueLabel(caption, Component.translatable("options.fullscreen.current"));
			VideoMode mode = monitor.getMode(index);
			return Options.genericValueLabel(caption, Component.translatable("options.fullscreen.entry", mode.getWidth(), mode.getHeight(),
				mode.getRefreshRate(), mode.getRedBits() + mode.getGreenBits() + mode.getBlueBits()));
		}, new OptionInstance.IntRange(-1, monitor != null ? monitor.getModeCount() - 1 : -1), current, index -> {
			if (monitor != null)
				window.setPreferredFullscreenVideoMode(index == -1 ? Optional.empty() : Optional.of(monitor.getMode(index)));
		});
	}

	@Override
	protected void addFooter() {
		LinearLayout row = layout.addToFooter(LinearLayout.horizontal().spacing(8));
		row.addChild(Button.builder(Component.translatable("aetheris.options.vanillaScreen"),
			pressed -> {
				list.applyUnsavedChanges();
				minecraft.setScreen(new VideoSettingsScreen(this, minecraft, options));
			}).width(150).tooltip(Tooltip.create(Component.translatable("aetheris.options.vanillaScreen.tooltip"))).build());
		row.addChild(Button.builder(CommonComponents.GUI_DONE, pressed -> onClose()).width(150).build());
	}

	@Override
	public void onClose() {
		minecraft.getWindow().changeFullscreenVideoMode();
		super.onClose();
	}

	@Override
	public void removed() {
		// as the game's own screen does when the mipmap setting has changed
		if (options.mipmapLevels().get() != oldMipmaps) {
			minecraft.updateMaxMipLevel(options.mipmapLevels().get());
			minecraft.delayTextureReload();
		}
		AetherisConfig.SPEC.save();
		super.removed();
	}
}
