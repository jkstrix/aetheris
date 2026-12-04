package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.exposure.ExposureMeter;
import com.comedymonkey.aetheris.exposure.EyeAdaptation;
import com.comedymonkey.aetheris.terrain.EndAtmosphere;
import com.comedymonkey.aetheris.terrain.NetherAtmosphere;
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

	/**
	 * The eye as it stands for one engine, since it last started again: where it is adapted to, where and in which world
	 * the picture was last measured, and the game's time it was last moved by and the glare ease last moved at. Made anew
	 * when the engine is (a new one has a new meter), which {@link #frameStarted} notices by identity (as SignTexts
	 * notices a new renderer), and when automatic exposure stops: one object replaced, in place of fields reset one by one
	 * (review TD18).
	 */
	private static final class Eye {
		/** The engine it was made for. */
		final Engine engine;
		final EyeAdaptation adaptation = new EyeAdaptation(TerrainRenderer.exposure(1), TerrainRenderer.exposure(0));
		/** Where the camera was, and in which world, when the picture was last measured. */
		ClientLevel meteredLevel;
		double cameraX = Double.NaN, cameraY, cameraZ;
		/**
		 * The game's time of this frame in seconds, never less than the last frame's (a server's correction of the client's
		 * clock does not take the meter back); NaN before the first frame since the eye started again.
		 */
		double instant = Double.NaN;
		/** The game's time the glare ease last moved at; NaN until it first does. */
		double glareSeconds = Double.NaN;

		Eye(Engine engine) {
			this.engine = engine;
		}
	}

	private static Eye eye = new Eye(null);
	/** Whether automatic exposure is at work this frame. */
	private static boolean active;
	/** The game's time of this frame in seconds, as the game has it. */
	private static double now;
	/** This frame's change from the rule's exposure, as a multiple, and the rule's exposure itself. */
	private static float gain = 1, rule = 1;
	/** The exposure kept while held (0: not held), for the six faces of a panorama to share one (DevPanorama). */
	private static float heldGain;
	/** Why automatic exposure stopped, in words; null while it has not. Kept until the setting is switched off. */
	private static String failed;

	private AutoExposure() {}

	/** Before anything of the frame is drawn: reads the measurement due this frame and sets the frame's exposure. */
	static void frameStarted(Minecraft mc) {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		if (engine != eye.engine) {
			eye = new Eye(engine);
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
		eye.instant = Double.isNaN(eye.instant) ? now : Math.max(eye.instant, now);
		ExposureMeter.Reading reading;
		try {
			reading = meter.take(eye.instant);
		} catch (RuntimeException | Error e) {
			fail(engine, e);
			return;
		}
		rule = TerrainRenderer.exposure(AetherisClient.daylight(mc, partial));
		double stops = eye.adaptation.update(eye.instant, reading == null ? Double.NaN : reading.sceneLog2(), rule, AetherisConfig.EXPOSURE_COMPENSATION.get() / 10.0);
		gain = (float) Math.pow(2, stops);
		// In the Nether with its atmosphere (terrain.NetherAtmosphere, N1) the range is narrowed at its dark end alone: the eye
		// does not open past the night's exposure, which would lift the dark back to grey with no lava in view. With lava in
		// view it closes as it always did, so lava is as bright on the screen as before.
		if (NetherAtmosphere.DARK && NetherLook.on(mc))
			gain = Math.min(gain, 1);
		// So too in the End with its atmosphere (terrain.EndAtmosphere, E1): the eye opening up would lift its dim light and
		// black shadows back to the grey the game's floor gave, and undo the dark the storm's flashes light the island out of.
		if (EndAtmosphere.LIGHT && EndLook.on(mc))
			gain = Math.min(gain, 1);
		if (heldGain > 0)
			gain = heldGain;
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
		boolean elsewhere = mc.level != eye.meteredLevel || Double.isNaN(eye.cameraX)
			|| Math.abs(camera.x - eye.cameraX) + Math.abs(camera.y - eye.cameraY) + Math.abs(camera.z - eye.cameraZ) > TELEPORT_BLOCKS;
		eye.meteredLevel = mc.level;
		eye.cameraX = camera.x;
		eye.cameraY = camera.y;
		eye.cameraZ = camera.z;
		float exposure = renderer.frameExposure();
		// a layer of the G-buffer shown in place of the picture, or no pass of the engine's this frame: nothing to measure,
		// and what was measured before is of another picture
		if (elsewhere || Float.isNaN(exposure) || renderer.debugLayer() != TerrainRenderer.DebugLayer.NONE) {
			meter.forget();
			eye.adaptation.reset();
			// (and the meter's clock is the game's again: another world's may stand behind this one's, and measurements
			// kept back to wait for it to catch up would never be read)
			eye.instant = now;
		}
		if (Float.isNaN(exposure) || renderer.debugLayer() != TerrainRenderer.DebugLayer.NONE)
			return;
		RenderTarget main = mc.getMainRenderTarget();
		try {
			meter.measure(main.getColorTextureId(), main.width, main.height, exposure, eye.instant);
		} catch (RuntimeException | Error e) {
			fail(engine, e);
		}
	}

	/**
	 * Moves the glare ease on by the game time since it last moved, as AetherisClient.settings moves it by the clock while
	 * automatic exposure is off: the same rate, and no more than a quarter of a second at a step.
	 */
	static float easeGlare(Minecraft mc, float glare, float wanted) {
		double seconds = mc.level == null ? eye.glareSeconds : (mc.level.getGameTime() + (double) mc.getTimer().getGameTimeDeltaPartialTick(false)) / 20.0;
		double step = Double.isNaN(eye.glareSeconds) || Double.isNaN(seconds) ? 0 : Math.max(0, Math.min(seconds - eye.glareSeconds, GLARE_STEP_SECONDS));
		eye.glareSeconds = seconds;
		return glare + (wanted - glare) * (float) -Math.expm1(-step * GLARE_RATE);
	}

	/** Whether automatic exposure is at work this frame. */
	/** Keeps the exposure as it is now, the meter still measuring meanwhile; or lets it follow the meter again. */
	static void hold(boolean held) {
		heldGain = held ? gain : 0;
	}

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
		Engine engine = eye.engine;
		if (!active || engine == null)
			return "automatic exposure: not at work (it needs Terrain Lighting and the engine drawing the world)";
		TerrainRenderer renderer = engine.terrainRenderer();
		double scene = eye.adaptation.sceneLog2();
		String seen = Double.isNaN(scene) ? "not read yet" : String.format(Locale.ROOT, "2^%.2f (wants x%.2f of the rule)", scene,
			Math.pow(2, eye.adaptation.wantedLog2(scene)) / rule);
		return String.format(Locale.ROOT, "automatic exposure: scene %s; exposure %.3f = rule %.3f x gain %.3f (%+.2f stops) x glare; meter %.3f ms GPU, %s",
			seen, renderer.frameExposure(), rule, gain, eye.adaptation.stops(), engine.exposureMeter().gpuMillis(), engine.exposureMeter().describe());
	}

	/** Stops: the renderer's exposure is the rule's again, and nothing of the meter is kept. */
	private static void stop(Engine engine) {
		active = false;
		// (the eye starts again, for the same engine)
		eye = new Eye(eye.engine);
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
		eye.meteredLevel = null;
	}

	private static void fail(Engine engine, Throwable e) {
		failed = e.toString();
		LOGGER.warn("Automatic exposure stopped; the rule's exposure is used until the setting is switched off and on", e);
		stop(engine);
	}
}
