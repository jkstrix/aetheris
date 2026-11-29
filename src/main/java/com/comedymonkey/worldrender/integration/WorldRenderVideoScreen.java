package com.comedymonkey.worldrender.integration;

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
import net.minecraft.client.gui.components.AbstractWidget;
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
 * The engine's settings are kept in the mod's config file ({@link WorldRenderConfig}) and take effect as they are
 * changed, except where a setting's tooltip says otherwise. Features the engine does not have yet are listed, greyed
 * out, so the screen shows where they will be; they do nothing and store nothing.
 */
public final class WorldRenderVideoScreen extends OptionsSubScreen {
	private static final Component TITLE = Component.translatable("worldrender.options.title");
	/** The video memory budget is chosen in steps of this many megabytes. */
	private static final int BUDGET_STEP_MB = 512, BUDGET_STEPS = 64;

	private final int oldMipmaps;

	/**
	 * Swaps the game's video settings screen for this one as it opens. It is left alone when it is opened from this
	 * screen (the button that asks for it) or comes back from its own warning about graphics modes.
	 */
	static void onOpening(ScreenEvent.Opening event) {
		Screen opening = event.getNewScreen();
		if (opening == null || opening.getClass() != VideoSettingsScreen.class || !WorldRenderConfig.SPEC.isLoaded())
			return;
		Screen from = event.getCurrentScreen();
		if (from instanceof WorldRenderVideoScreen || from instanceof UnsupportedGraphicsWarningScreen)
			return;
		event.setNewScreen(new WorldRenderVideoScreen(from, net.minecraft.client.Minecraft.getInstance().options));
	}

	private WorldRenderVideoScreen(Screen lastScreen, Options options) {
		super(lastScreen, options, TITLE);
		this.oldMipmaps = options.mipmapLevels().get();
	}

	@Override
	protected void addOptions() {
		header("engine");
		list.addSmall(toggle("enabled", WorldRenderConfig.ENABLED.get(), WorldRenderConfig.ENABLED::set),
			new OptionInstance<>("worldrender.options.overlay", tip("overlay"),
				// a button that steps through values writes the caption itself
				(caption, value) -> Component.translatable("worldrender.options.overlay." + value),
				new OptionInstance.Enum<>(List.of(0, 1, 2), Codec.INT), DebugOverlay.mode(), DebugOverlay::setMode));

		header("lighting");
		list.addSmall(toggle("engineLighting", WorldRenderConfig.ENGINE_LIGHTING.get(), WorldRenderConfig.ENGINE_LIGHTING::set),
			toggle("shadows", WorldRenderConfig.SHADOWS.get(), WorldRenderConfig.SHADOWS::set),
			toggle("entityShadows", WorldRenderConfig.ENTITY_SHADOWS.get(), WorldRenderConfig.ENTITY_SHADOWS::set),
			new OptionInstance<>("worldrender.options.shadowDistance", tip("shadowDistance"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("worldrender.options.blocks", value)),
				new OptionInstance.IntRange(32, 256), WorldRenderConfig.SHADOW_DISTANCE.get(), WorldRenderConfig.SHADOW_DISTANCE::set),
			new OptionInstance<>("worldrender.options.shadowResolution", tip("shadowResolution"),
				(caption, value) -> Component.literal(Integer.toString(value)),
				new OptionInstance.Enum<>(List.of(2048, 4096, 8192), Codec.INT), WorldRenderConfig.shadowResolution(), WorldRenderConfig.SHADOW_RESOLUTION::set));
		list.addSmall(toggle("lightSources", WorldRenderConfig.LIGHT_SOURCES.get(), WorldRenderConfig.LIGHT_SOURCES::set),
			toggle("heldLights", WorldRenderConfig.HELD_LIGHTS.get(), WorldRenderConfig.HELD_LIGHTS::set),
			new OptionInstance<>("worldrender.options.lightShadows", tip("lightShadows"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.literal(Integer.toString(value))),
				new OptionInstance.IntRange(0, 8), WorldRenderConfig.LIGHT_SHADOWS.get(), WorldRenderConfig.LIGHT_SHADOWS::set));
		list.addSmall(toggle("relightEntities", WorldRenderConfig.RELIGHT_ENTITIES.get(), WorldRenderConfig.RELIGHT_ENTITIES::set));
		list.addSmall(toggle("reflections", WorldRenderConfig.REFLECTIONS.get(), WorldRenderConfig.REFLECTIONS::set));
		list.addSmall(toggle("sky", WorldRenderConfig.SKY.get(), WorldRenderConfig.SKY::set), clouds(),
			new OptionInstance<>("worldrender.options.volumetric", tip("volumetric"),
				(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("worldrender.options.percent", value)),
				new OptionInstance.IntRange(0, 200), WorldRenderConfig.VOLUMETRIC.get(), WorldRenderConfig.VOLUMETRIC::set));
		list.addSmall(new OptionInstance<>("worldrender.options.look", tip("look"),
			(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("worldrender.options.percent", value)),
			new OptionInstance.IntRange(0, 100), WorldRenderConfig.LOOK.get(), WorldRenderConfig.LOOK::set));
		list.addSmall(new OptionInstance<>("worldrender.options.farTerrain", tip("farTerrain"),
			(caption, value) -> Options.genericValueLabel(caption, value == 0 ? Component.translatable("options.off") : Component.translatable("options.chunks", value)),
			new OptionInstance.IntRange(0, 128), WorldRenderConfig.FAR_TERRAIN.get(), WorldRenderConfig.FAR_TERRAIN::set));

		header("materials");
		list.addSmall(toggle("waterRipples", WorldRenderConfig.WATER_RIPPLES.get(), WorldRenderConfig.WATER_RIPPLES::set));
		list.addSmall(toggle("parallax", WorldRenderConfig.PARALLAX.get(), WorldRenderConfig.PARALLAX::set),
			toggle("parallaxShadows", WorldRenderConfig.PARALLAX_SHADOWS.get(), WorldRenderConfig.PARALLAX_SHADOWS::set),
			new OptionInstance<>("worldrender.options.parallaxDepth", tip("parallaxDepth"),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable("worldrender.options.percent", value)),
				new OptionInstance.IntRange(10, 200), WorldRenderConfig.PARALLAX_DEPTH.get(), WorldRenderConfig.PARALLAX_DEPTH::set));

		header("raytracing");
		list.addSmall(toggle("tracedShadows", WorldRenderConfig.TRACED_SHADOWS.get(), WorldRenderConfig.TRACED_SHADOWS::set));
		planned("rayTracing", "upscaling", "frameGeneration");

		header("system");
		list.addSmall(new OptionInstance<>("worldrender.options.vramBudget", tip("vramBudget"),
			(caption, value) -> Options.genericValueLabel(caption,
				value == 0 ? Component.translatable("worldrender.options.vramBudget.auto") : Component.translatable("worldrender.options.megabytes", value * BUDGET_STEP_MB)),
			new OptionInstance.IntRange(0, BUDGET_STEPS), Math.min(BUDGET_STEPS, WorldRenderConfig.VRAM_BUDGET_MB.get() / BUDGET_STEP_MB),
			value -> WorldRenderConfig.VRAM_BUDGET_MB.set(value * BUDGET_STEP_MB)),
			toggle("gpuDebug", WorldRenderConfig.GPU_DEBUG.get(), WorldRenderConfig.GPU_DEBUG::set));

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
		Component text = Component.translatable("worldrender.options.group." + group).withStyle(ChatFormatting.YELLOW);
		list.addSmall(new StringWidget(0, 0, 310, 20, text, font), null);
	}

	private static OptionInstance.TooltipSupplier<Object> rawTip(String name) {
		return OptionInstance.cachedConstantTooltip(Component.translatable("worldrender.options." + name + ".tooltip"));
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
		int now = game == CloudStatus.OFF ? 0 : WorldRenderConfig.CLOUDS.get() ? 3 : game == CloudStatus.FAST ? 1 : 2;
		return new OptionInstance<>("worldrender.options.clouds", tip("clouds"),
			(caption, value) -> Component.translatable(switch (value) {
				case 0 -> "options.off";
				case 1 -> "options.clouds.fast";
				case 2 -> "options.clouds.fancy";
				default -> "worldrender.options.clouds.engine";
			}),
			new OptionInstance.Enum<>(List.of(0, 1, 2, 3), Codec.INT), now, value -> {
				options.cloudStatus().set(value == 0 ? CloudStatus.OFF : value == 1 ? CloudStatus.FAST : CloudStatus.FANCY);
				if (value != 0)
					WorldRenderConfig.CLOUDS.set(value == 3);
			});
	}

	private static OptionInstance<Boolean> toggle(String name, boolean now, Consumer<Boolean> set) {
		return OptionInstance.createBoolean("worldrender.options." + name, tip(name), now, set);
	}

	/** Greyed-out buttons for features the engine does not have yet. */
	private void planned(String... names) {
		List<AbstractWidget> buttons = new ArrayList<>();
		for (String name : names) {
			Button button = Button.builder(Options.genericValueLabel(Component.translatable("worldrender.options." + name),
				Component.translatable("worldrender.options.planned")), pressed -> {}).width(150)
				.tooltip(Tooltip.create(Component.translatable("worldrender.options." + name + ".tooltip"))).build();
			button.active = false;
			buttons.add(button);
		}
		list.addSmall(buttons);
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
		row.addChild(Button.builder(Component.translatable("worldrender.options.vanillaScreen"),
			pressed -> {
				list.applyUnsavedChanges();
				minecraft.setScreen(new VideoSettingsScreen(this, minecraft, options));
			}).width(150).tooltip(Tooltip.create(Component.translatable("worldrender.options.vanillaScreen.tooltip"))).build());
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
		WorldRenderConfig.SPEC.save();
		super.removed();
	}
}
