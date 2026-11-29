package com.comedymonkey.worldrender.integration;

import com.comedymonkey.worldrender.core.EngineSettings;

import net.neoforged.neoforge.common.ModConfigSpec;

/** The player's settings (client config file, and the mod's settings screen). */
public final class WorldRenderConfig {
	public static final ModConfigSpec SPEC;

	public static final ModConfigSpec.BooleanValue ENABLED;
	public static final ModConfigSpec.BooleanValue SHOW_OVERLAY;
	public static final ModConfigSpec.IntValue VRAM_BUDGET_MB;
	public static final ModConfigSpec.BooleanValue GPU_DEBUG;
	public static final ModConfigSpec.BooleanValue ENGINE_LIGHTING;
	public static final ModConfigSpec.BooleanValue PARALLAX;
	public static final ModConfigSpec.BooleanValue PARALLAX_SHADOWS;
	public static final ModConfigSpec.IntValue PARALLAX_DEPTH;
	public static final ModConfigSpec.BooleanValue SHADOWS;
	public static final ModConfigSpec.BooleanValue WATER_RIPPLES;
	public static final ModConfigSpec.BooleanValue RELIGHT_ENTITIES;
	public static final ModConfigSpec.IntValue SHADOW_DISTANCE;
	public static final ModConfigSpec.IntValue SHADOW_RESOLUTION;

	static {
		ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
		ENABLED = builder
			.comment("Use WorldRender. Off renders the game exactly as vanilla does.")
			.translation("worldrender.configuration.enabled")
			.define("enabled", true);
		SHOW_OVERLAY = builder
			.comment("Show engine state, frame timings and memory use in the top-left corner.")
			.translation("worldrender.configuration.showOverlay")
			.define("showOverlay", false);
		VRAM_BUDGET_MB = builder
			.comment("How much video memory WorldRender may use, in megabytes. 0 chooses half of the graphics card's memory.")
			.translation("worldrender.configuration.vramBudgetMb")
			.defineInRange("vramBudgetMb", 0, 0, 65536);
		GPU_DEBUG = builder
			.comment("Name WorldRender's passes and objects for graphics debuggers. Costs a little time. Applies the next time WorldRender is switched on.")
			.translation("worldrender.configuration.gpuDebug")
			.define("gpuDebug", false);
		ENGINE_LIGHTING = builder
			.comment("Light solid terrain with WorldRender's sun, materials and relief. Off shades it exactly as vanilla does.")
			.translation("worldrender.options.engineLighting")
			.define("engineLighting", true);
		PARALLAX = builder
			.comment("Give textures that have a height map real-looking depth. Needs engineLighting.")
			.translation("worldrender.options.parallax")
			.define("parallax", true);
		PARALLAX_SHADOWS = builder
			.comment("Let a texture's relief shade itself from the sun.")
			.translation("worldrender.options.parallaxShadows")
			.define("parallaxShadows", true);
		PARALLAX_DEPTH = builder
			.comment("How deep relief looks, as a percentage of the standard quarter of a block.")
			.translation("worldrender.options.parallaxDepth")
			.defineInRange("parallaxDepth", 100, 10, 200);
		RELIGHT_ENTITIES = builder
			.comment("Relight entities, block entities and whatever other mods draw so they match the terrain: sun, shadows, the same exposure. Needs engineLighting.")
			.translation("worldrender.options.relightEntities")
			.define("relightEntities", true);
		WATER_RIPPLES = builder
			.comment("Water's surface ripples, which moves its highlights and reflections. Needs engineLighting.")
			.translation("worldrender.options.waterRipples")
			.define("waterRipples", true);
		SHADOWS = builder
			.comment("Blocks cast shadows from the sun and moon. Needs engineLighting.")
			.translation("worldrender.options.shadows")
			.define("shadows", true);
		SHADOW_DISTANCE = builder
			.comment("How far from the camera shadows reach, in blocks. Farther spreads the shadow map thinner, so shadows are less sharp.")
			.translation("worldrender.options.shadowDistance")
			.defineInRange("shadowDistance", 96, 32, 256);
		SHADOW_RESOLUTION = builder
			.comment("The shadow map's width and height in texels: 2048, 4096 or 8192. Other values are rounded to the nearest of these.")
			.translation("worldrender.options.shadowResolution")
			.defineInRange("shadowResolution", 4096, 2048, 8192);
		SPEC = builder.build();
	}

	private WorldRenderConfig() {}

	/** The settings as they are now; vanilla rendering until the config file has been read. */
	public static EngineSettings settings() {
		if (!SPEC.isLoaded())
			return EngineSettings.OFF;
		return new EngineSettings(ENABLED.get(), VRAM_BUDGET_MB.get(), GPU_DEBUG.get());
	}

	/** The shadow map's size: the setting, held to one of the three sizes offered. */
	public static int shadowResolution() {
		int asked = SHADOW_RESOLUTION.get();
		return asked < 3072 ? 2048 : asked < 6144 ? 4096 : 8192;
	}

	public static boolean showOverlay() {
		return SPEC.isLoaded() && SHOW_OVERLAY.get();
	}
}
