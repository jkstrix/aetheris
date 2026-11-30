package com.comedymonkey.aetheris.compat.flywheel;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.AetherisConfig;

import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.api.backend.BackendManager;
import dev.engine_room.flywheel.backend.compile.InstancingPrograms;
import dev.engine_room.flywheel.backend.gl.GlCompat;
import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import dev.engine_room.flywheel.lib.util.ShadersModHelper;
import net.minecraft.resources.ResourceLocation;

/**
 * The engine's Flywheel backend, {@code aetheris:gbuffer} (docs/architecture/08-create-and-aeronautics.md, section 3,
 * stage 2): what Flywheel draws (Create's machines and contraptions, other mods' block entity visuals) is drawn into the
 * engine's G-buffer and lit there as the terrain is.
 * <p>
 * Registered as Flywheel's own backends are (SimpleBackend), as the mod is constructed, with a priority above Flywheel's
 * own, so that it is the one Flywheel chooses when its backend setting is DEFAULT, whenever it says it can be used: while
 * the engine draws the terrain, the setting is on, Flywheel's instancing works here and the engine's programs could be
 * made. Flywheel asks that whenever it chooses, which is at every resource reload and every rebuild of the game's
 * chunks; the engine rebuilds them when it switches on or off and when the setting is switched
 * (integration.MovingStructureFeed), so Flywheel goes back to its own backend whenever this one cannot be used. Flywheel
 * has no way to be told which backend to use, so a player who has chosen one in Flywheel's own setting keeps it.
 * <p>
 * Written against Flywheel 1.0.6. Reached only when Flywheel is installed, from integration.FlywheelFeed.
 */
public final class AetherisBackend {
	public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("aetheris", "gbuffer");
	/** Above Flywheel's own (instancing 500, indirect 1000). */
	private static final int PRIORITY = 1500;
	private static Backend backend;

	private AetherisBackend() {}

	/** Registers the backend with Flywheel. Once, as the mod is constructed. */
	public static void register() {
		backend = SimpleBackend.builder()
			.engineFactory(level -> new GbufferEngine(level, new GbufferDrawManager(InstancingPrograms.get())))
			.priority(PRIORITY)
			.supported(AetherisBackend::supported)
			.register(ID);
	}

	private static boolean supported() {
		return AetherisClient.drawsTerrain() && AetherisConfig.SPEC.isLoaded() && AetherisConfig.FLYWHEEL_BACKEND.get() && GlCompat.SUPPORTS_INSTANCING
			&& InstancingPrograms.allLoaded() && !ShadersModHelper.isShaderPackInUse() && GbufferPrograms.available();
	}

	/**
	 * Whether Flywheel, drawing with this backend, draws a block entity in place of its block entity renderer (its
	 * visualiser says the game's own drawing is to be skipped): its shape then reaches the ray tracer from what this
	 * backend reads back of its drawing.
	 */
	public static boolean drawsInPlaceOf(net.minecraft.world.level.block.entity.BlockEntity entity) {
		return active() && dev.engine_room.flywheel.lib.visualization.VisualizationHelper.skipVanillaRender(entity);
	}

	/** What Flywheel has to draw and what the tracer is given of it, in words, for the report. */
	public static String describe() {
		GbufferEngine engine = GbufferEngine.current();
		if (!active() || engine == null)
			return "Flywheel draws with a backend of its own";
		return "Flywheel in the G-buffer: " + engine.describe() + "; " + FlywheelGuest.INSTANCE.describeParts();
	}

	/** Whether it is the backend Flywheel is drawing with now. */
	public static boolean active() {
		return backend != null && BackendManager.currentBackend() == backend && GbufferEngine.current() != null;
	}
}
