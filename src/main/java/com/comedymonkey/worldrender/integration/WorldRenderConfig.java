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
		SPEC = builder.build();
	}

	private WorldRenderConfig() {}

	/** The settings as they are now; vanilla rendering until the config file has been read. */
	public static EngineSettings settings() {
		if (!SPEC.isLoaded())
			return EngineSettings.OFF;
		return new EngineSettings(ENABLED.get(), VRAM_BUDGET_MB.get(), GPU_DEBUG.get());
	}

	public static boolean showOverlay() {
		return SPEC.isLoaded() && SHOW_OVERLAY.get();
	}
}
