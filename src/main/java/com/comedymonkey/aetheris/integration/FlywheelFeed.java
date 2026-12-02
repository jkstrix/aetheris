package com.comedymonkey.aetheris.integration;

import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;

/**
 * Where Flywheel reaches the engine (docs/phases/13-create-and-sub-levels.md): the engine's own Flywheel backend is
 * registered as the mod is constructed, and while Flywheel draws with it the renderer is given Flywheel as the guest that
 * draws into its G-buffer (compat.flywheel). The classes that name Flywheel's are reached only from here and only when
 * Flywheel is installed; should one fail to link against the Flywheel installed, Flywheel is left to itself.
 */
final class FlywheelFeed {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final boolean FLYWHEEL = ModList.get() != null && ModList.get().isLoaded("flywheel");
	private static boolean registered, broken;
	/** The Flywheel installed, when it is not a version the engine's backend was tested with (and so not registered); else null. */
	private static String untested;

	private FlywheelFeed() {}

	/**
	 * Registers the engine's backend with Flywheel, if Flywheel is there and is a version it was tested with (review INT-1:
	 * it is built on Flywheel's implementation classes, which change between versions, and with priority over Flywheel's
	 * own it would be the backend chosen). As the mod is constructed.
	 */
	static void register() {
		if (!FLYWHEEL)
			return;
		String version = TestedVersions.installed(TestedVersions.FLYWHEEL.modId());
		if (!TestedVersions.FLYWHEEL.tested(version)) {
			untested = String.valueOf(version);
			LOGGER.warn("{}; Aetheris's Flywheel backend is not registered, and Flywheel draws with its own", TestedVersions.FLYWHEEL.untested(untested));
			return;
		}
		try {
			com.comedymonkey.aetheris.compat.flywheel.AetherisBackend.register();
			registered = true;
		} catch (LinkageError | RuntimeException e) {
			broken = true;
			LOGGER.warn("Aetheris's Flywheel backend could not be registered ({}); Flywheel draws with its own", e.toString());
		}
	}

	/**
	 * Whether a block entity's shape reaches the ray tracer from Flywheel's own drawing (the engine's backend reads back
	 * what it draws, Flywheel Shadows being on), so that it is not taken from its block entity renderer as well: Flywheel
	 * draws it in place of that renderer (its visualiser says the game's own drawing is to be skipped).
	 */
	static boolean shapeFromFlywheel(net.minecraft.world.level.block.entity.BlockEntity entity) {
		if (!registered || broken || !AetherisConfig.FLYWHEEL_SHADOWS.get())
			return false;
		try {
			return com.comedymonkey.aetheris.compat.flywheel.AetherisBackend.drawsInPlaceOf(entity);
		} catch (LinkageError e) {
			broken = true;
			return false;
		}
	}

	/** What Flywheel has to draw through the engine, and what the tracer is given of it, in words, for the report. */
	static String describe() {
		if (!FLYWHEEL)
			return "Flywheel absent";
		if (untested != null)
			return "Flywheel " + untested + " left to itself (the engine's backend was tested with " + TestedVersions.FLYWHEEL.compiledAgainst() + ")";
		if (!registered || broken)
			return "Flywheel left to itself (the engine's backend could not be reached)";
		try {
			return com.comedymonkey.aetheris.compat.flywheel.AetherisBackend.describe();
		} catch (LinkageError e) {
			broken = true;
			return "Flywheel left to itself (the engine's backend could not be reached)";
		}
	}

	/** The client's world was replaced or closed: Flywheel's guest forgets the frame it was given, which holds the world. */
	static void levelChanged() {
		if (!registered || broken)
			return;
		try {
			com.comedymonkey.aetheris.compat.flywheel.FlywheelGuest.INSTANCE.forgetFrame();
		} catch (LinkageError e) {
			broken = true;
		}
	}

	/**
	 * The solid pass of a frame is about to be drawn: while Flywheel draws with the engine's backend, the renderer is given
	 * Flywheel as its guest, with this frame's matrices; otherwise it has none.
	 */
	static void frame(Minecraft mc, TerrainRenderer renderer, Matrix4f modelView, Matrix4f projection, float partialTick, long frameNumber) {
		if (!registered || broken) {
			renderer.setGbufferGuest(null);
			return;
		}
		try {
			if (com.comedymonkey.aetheris.compat.flywheel.AetherisBackend.active()) {
				com.comedymonkey.aetheris.compat.flywheel.FlywheelGuest.INSTANCE.frame(mc, modelView, projection, partialTick, frameNumber);
				renderer.setGbufferGuest(com.comedymonkey.aetheris.compat.flywheel.FlywheelGuest.INSTANCE);
			} else {
				renderer.setGbufferGuest(null);
			}
		} catch (LinkageError e) {
			broken = true;
			renderer.setGbufferGuest(null);
			LOGGER.warn("Flywheel could not be reached ({}); it draws with its own backend", e.toString());
		}
	}
}
