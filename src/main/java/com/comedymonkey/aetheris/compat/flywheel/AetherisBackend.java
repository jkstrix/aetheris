package com.comedymonkey.aetheris.compat.flywheel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.AetherisConfig;

import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.api.backend.BackendManager;
import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.backend.Backends;
import dev.engine_room.flywheel.backend.compile.InstancingPrograms;
import dev.engine_room.flywheel.backend.gl.GlCompat;
import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import dev.engine_room.flywheel.lib.util.ShadersModHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelAccessor;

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
 * Written against Flywheel 1.0.6, and registered only with a Flywheel that integration.TestedVersions says was tested.
 * Flywheel itself calls into it (the engine factory, the draw manager's and instancers' overridden methods), outside any
 * catch of the engine's: each of those calls catches a failure to link against the Flywheel installed ({@link #linkFailed})
 * and stands the backend down, so that Flywheel draws with its own (review INT-1). Reached only when Flywheel is
 * installed, from integration.FlywheelFeed.
 */
public final class AetherisBackend {
	public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("aetheris", "gbuffer");
	/** Above Flywheel's own (instancing 500, indirect 1000). */
	private static final int PRIORITY = 1500;
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static Backend backend;
	/** Whether a call from Flywheel failed to link against the Flywheel installed: the backend is then never supported again. */
	private static boolean linkBroken;

	private AetherisBackend() {}

	/** Registers the backend with Flywheel. Once, as the mod is constructed. */
	public static void register() {
		backend = SimpleBackend.builder()
			.engineFactory(AetherisBackend::createEngine)
			.priority(PRIORITY)
			.supported(AetherisBackend::supported)
			.register(ID);
	}

	/**
	 * The engine's engine for a world; Flywheel's own instancing one when the engine's cannot be made against the Flywheel
	 * installed, since Flywheel has already chosen this backend and asks for an engine of it.
	 */
	private static Engine createEngine(LevelAccessor level) {
		if (!linkBroken)
			try {
				return new GbufferEngine(level, new GbufferDrawManager(InstancingPrograms.get()));
			} catch (LinkageError | RuntimeException e) {
				linkFailed("making its engine", e);
			}
		return Backends.INSTANCING.createEngine(level);
	}

	/**
	 * Something Flywheel called failed to link against the Flywheel installed (a class, method or field of Flywheel's
	 * implementation is not what it was in 1.0.6): the backend is said to be unsupported from now on, and the game's
	 * chunks are rebuilt, at which Flywheel chooses its backend again and takes one of its own. Logged once.
	 */
	static void linkFailed(String doing, Throwable thrown) {
		GbufferPrograms.broken();
		if (linkBroken)
			return;
		linkBroken = true;
		LOGGER.error("Aetheris's Flywheel backend does not fit the Flywheel installed (it failed while {}); Flywheel draws with its own backend from now on", doing,
			thrown);
		Minecraft.getInstance().levelRenderer.allChanged();
	}

	private static boolean supported() {
		return !linkBroken && AetherisClient.drawsTerrain() && AetherisConfig.SPEC.isLoaded() && AetherisConfig.FLYWHEEL_BACKEND.get() && GlCompat.SUPPORTS_INSTANCING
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
