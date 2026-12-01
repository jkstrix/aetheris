package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.exposure.ExposureMeter;
import com.comedymonkey.aetheris.exposure.EyeAdaptation;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Automatic exposure in the frame (docs/phases/13-automatic-exposure.md): the setting {@code autoExposure}. Each frame,
 * before anything is drawn, the measurement of a frame a few steps of game time back is read and the eye moved on by the
 * game time since the last frame (exposure.EyeAdaptation), and the change from the rule's exposure is given to the
 * renderer and to the fog's colour; once the world is drawn, and before the hand, the picture is measured
 * (exposure.ExposureMeter).
 * <p>
 * The rule's exposure stays the anchor (see EyeAdaptation), and the glare ease stays on top of it, moved on by the
 * game's time instead of the clock's while this is on, so that a recording made at a fixed step of game time comes out
 * the same however fast it is made. With the setting off nothing here does anything but read it: nothing is measured,
 * nothing of the meter exists, and the renderer's exposure is exactly the rule's and the glare's.
 * <p>
 * The eye starts again (the rule's exposure until the first measurement of the new place, which is then taken at once,
 * not eased towards): when the setting is switched on, when the engine starts, in another world or dimension, when the
 * camera jumps more than {@link #TELEPORT_BLOCKS} in a frame (a teleport, a respawn), and after a frame the meter could
 * not read (a debug layer shown in place of the picture, the engine's lighting switched off).
 * <p>
 * All on the render thread.
 */
final class AutoExposure {
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	/** How far the camera may move in one frame before it is taken to be somewhere else: the temporal upscaler's own rule. */
	private static final double TELEPORT_BLOCKS = 8;
	/** How fast the glare ease moves, as in AetherisClient.settings, and the most game time one step of it may take. */
	private static final double GLARE_RATE = 36, GLARE_STEP_SECONDS = 0.25;

	private static final EyeAdaptation EYE = new EyeAdaptation(TerrainRenderer.exposure(1), TerrainRenderer.exposure(0));
	/** Whether automatic exposure is at work this frame. */
	private static boolean active;
	/** The engine the eye's state was built for: a new one has a new meter, and the eye starts again with it. */
	private static Engine engineFor;
	/** Where the camera was, and in which world, when the picture was last measured. */
	private static ClientLevel meteredLevel;
	private static double cameraX = Double.NaN, cameraY, cameraZ;
	/**
	 * The game's time of this frame in seconds, never less than the last frame's (a server's correction of the client's
	 * clock does not take the meter back); NaN before the first frame since the eye started again.
	 */
	private static double instant = Double.NaN;
	/** The game's time of this frame in seconds, as the game has it. */
	private static double now;
	/** The game's time the glare ease last moved at; NaN until it first does. */
	private static double glareSeconds = Double.NaN;
	/** This frame's change from the rule's exposure, as a multiple, and the rule's exposure itself. */
	private static float gain = 1, rule = 1;
	/** Why automatic exposure stopped, in words; null while it has not. Kept until the setting is switched off. */
	private static String failed;

	private AutoExposure() {}

	/** Before anything of the frame is drawn: reads the measurement due this frame and sets the frame's exposure. */
	static void frameStarted(Minecraft mc) {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		if (engine != engineFor) {
			engineFor = engine;
			restart();
			failed = null;
		}
		// (frames are drawn before the config file is read, while the game loads, and a setting cannot be read before)
		boolean asked = AetherisConfig.SPEC.isLoaded() && AetherisConfig.AUTO_EXPOSURE.get();
		if (!asked)
			failed = null;
		boolean wanted = asked && engine != null && controller.drawsTerrain() && mc.level != null && AetherisConfig.ENGINE_LIGHTING.get();
		if (!wanted || failed != null) {
			if (active)
				stop(engine);
			return;
		}
		active = true;
		ExposureMeter meter = engine.exposureMeter();
		meter.setTimed(AetherisConfig.showOverlay() || FrameMarks.DEV_REPORTS);
		float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
		now = (mc.level.getGameTime() + (double) partial) / 20.0;
		instant = Double.isNaN(instant) ? now : Math.max(instant, now);
		ExposureMeter.Reading reading;
		try {
			reading = meter.take(instant);
		} catch (RuntimeException | Error e) {
			fail(engine, e);
			return;
		}
		rule = TerrainRenderer.exposure(AetherisClient.daylight(mc, partial));
		double stops = EYE.update(instant, reading == null ? Double.NaN : reading.sceneLog2(), rule, AetherisConfig.EXPOSURE_COMPENSATION.get() / 10.0);
		gain = (float) Math.pow(2, stops);
		engine.terrainRenderer().setExposureGain(gain);
	}

	/**
	 * The world is drawn and the hand is next: measures the picture, at the size the world was drawn at (the main target
	 * still has the render size's textures here), with the exposure it was drawn with. The hand and the interface are not
	 * in it, being drawn after.
	 */
	static void beforeHand(Minecraft mc) {
		if (!active)
			return;
		Engine engine = AetherisClient.controller().engine();
		if (engine == null || mc.level == null)
			return;
		TerrainRenderer renderer = engine.terrainRenderer();
		ExposureMeter meter = engine.exposureMeter();
		Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
		boolean elsewhere = mc.level != meteredLevel || Double.isNaN(cameraX)
			|| Math.abs(camera.x - cameraX) + Math.abs(camera.y - cameraY) + Math.abs(camera.z - cameraZ) > TELEPORT_BLOCKS;
		meteredLevel = mc.level;
		cameraX = camera.x;
		cameraY = camera.y;
		cameraZ = camera.z;
		float exposure = renderer.frameExposure();
		// a layer of the G-buffer shown in place of the picture, or no pass of the engine's this frame: nothing to measure,
		// and what was measured before is of another picture
		if (elsewhere || Float.isNaN(exposure) || renderer.debugLayer() != TerrainRenderer.DebugLayer.NONE) {
			meter.forget();
			EYE.reset();
			// (and the meter's clock is the game's again: another world's may stand behind this one's, and measurements
			// kept back to wait for it to catch up would never be read)
			instant = now;
		}
		if (Float.isNaN(exposure) || renderer.debugLayer() != TerrainRenderer.DebugLayer.NONE)
			return;
		RenderTarget main = mc.getMainRenderTarget();
		try {
			meter.measure(main.getColorTextureId(), main.width, main.height, exposure, instant);
		} catch (RuntimeException | Error e) {
			fail(engine, e);
		}
	}

	/**
	 * Moves the glare ease on by the game time since it last moved, as AetherisClient.settings moves it by the clock while
	 * automatic exposure is off: the same rate, and no more than a quarter of a second at a step.
	 */
	static float easeGlare(Minecraft mc, float glare, float wanted) {
		double seconds = mc.level == null ? glareSeconds : (mc.level.getGameTime() + (double) mc.getTimer().getGameTimeDeltaPartialTick(false)) / 20.0;
		double step = Double.isNaN(glareSeconds) || Double.isNaN(seconds) ? 0 : Math.max(0, Math.min(seconds - glareSeconds, GLARE_STEP_SECONDS));
		glareSeconds = seconds;
		return glare + (wanted - glare) * (float) -Math.expm1(-step * GLARE_RATE);
	}

	/** Whether automatic exposure is at work this frame. */
	static boolean active() {
		return active;
	}

	/** This frame's change from the rule's exposure, as a multiple: 1 while automatic exposure is not at work. */
	static float gain() {
		return active ? gain : 1;
	}

	/** Why automatic exposure is not at work though asked for, for the report; null when there is nothing to say. */
	static String failed() {
		return failed;
	}

	/**
	 * Automatic exposure in words, for the report: what the meter last read of the scene, what the eye wants and has,
	 * the exposure that makes, the meter's GPU time and its counts.
	 */
	static String describe() {
		if (failed != null)
			return "automatic exposure: stopped (" + failed + "); the rule's exposure is used";
		Engine engine = engineFor;
		if (!active || engine == null)
			return "automatic exposure: not at work (it needs Terrain Lighting and the engine drawing the world)";
		TerrainRenderer renderer = engine.terrainRenderer();
		double scene = EYE.sceneLog2();
		String seen = Double.isNaN(scene) ? "not read yet" : String.format(Locale.ROOT, "2^%.2f (wants x%.2f of the rule)", scene,
			Math.pow(2, EYE.wantedLog2(scene)) / rule);
		return String.format(Locale.ROOT, "automatic exposure: scene %s; exposure %.3f = rule %.3f x gain %.3f (%+.2f stops) x glare; meter %.3f ms GPU, %s",
			seen, renderer.frameExposure(), rule, gain, EYE.stops(), engine.exposureMeter().gpuMillis(), engine.exposureMeter().describe());
	}

	/** Stops: the renderer's exposure is the rule's again, and nothing of the meter is kept. */
	private static void stop(Engine engine) {
		active = false;
		restart();
		gain = 1;
		if (engine != null) {
			engine.terrainRenderer().setExposureGain(1);
			engine.exposureMeter().release();
		}
	}

	/**
	 * The client's world was replaced or closed: the world metered last is forgotten, so that it is not kept reachable
	 * (review INT-10). A new world is taken as elsewhere by being another world, which it is in any case.
	 */
	static void levelChanged() {
		meteredLevel = null;
	}

	private static void restart() {
		EYE.reset();
		meteredLevel = null;
		cameraX = Double.NaN;
		instant = Double.NaN;
		glareSeconds = Double.NaN;
	}

	private static void fail(Engine engine, Throwable e) {
		failed = e.toString();
		LOGGER.warn("Automatic exposure stopped; the rule's exposure is used until the setting is switched off and on", e);
		stop(engine);
	}
}
