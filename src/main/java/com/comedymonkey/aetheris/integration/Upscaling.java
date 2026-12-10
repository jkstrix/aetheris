package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.upscale.FrameRateTarget;
import com.comedymonkey.aetheris.upscale.Jitter;
import com.comedymonkey.aetheris.upscale.RenderScale;
import com.comedymonkey.aetheris.upscale.Upscaler;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * The world's render size, its jitter and its bringing up to the window's size: by DLSS, by the engine's own temporal
 * upscaler, or by a smooth stretch (stages U1 to U4 and N2 of docs/architecture/13-upscaling-and-frame-generation.md).
 * Taken out of AetherisClient (review TD12), which keeps the game's calls into it and the order of what follows it in
 * the frame.
 * <p>
 * One instance, held by AetherisClient for the session, keeps all of upscaling's memory together (review TD18): the
 * jitter of this frame, DLSS and the engine it was started for, and where the camera was, in which world, when the
 * temporal upscaler last ran. Render thread only.
 */
final class Upscaling {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** How far the camera may move in one frame before the temporal upscaler's history is taken to show another place. */
	private static final double TELEPORT_BLOCKS = 8;

	/** The sub-pixel jitter's sequence (stage U1). */
	private final Jitter jitter = new Jitter();
	/**
	 * The world's projection as it was left after this frame's shift, and the shift, in clip space for each unit of w;
	 * the shift is 0 in a frame that was not shifted. A projection handed to the engine is known to carry the shift by
	 * being equal to this one: another mod that draws the world again from a view of its own (Veil's perspective
	 * renderer) hands the engine a projection that was never shifted.
	 */
	private final Matrix4f jitteredProjection = new Matrix4f();
	private boolean jitteredThisFrame;
	private float jitterClipX, jitterClipY;

	/**
	 * Whether DLSS is started on a thread of its own, the engine's own temporal upscaler bringing the world up meanwhile
	 * (review VK7: the start froze the render thread for about 1.8 s, most of it NGX's start). Only when nothing else uses
	 * the shared Vulkan device's NGX and the device need not be made again for it (VulkanDevices.mayStartAside); otherwise,
	 * and always with {@code -Daetheris.dlssStartAside=false}, on the render thread as before. On by default. Read once.
	 */
	static final boolean START_ASIDE = Boolean.parseBoolean(System.getProperty("aetheris.dlssStartAside", "true"));

	/** DLSS while it is in use (stage N2); null before it is first wanted, after it is switched off, and when it cannot be used. */
	private DlssUpscaling dlss;
	/** DLSS being started aside (START_ASIDE), until it is done and taken up at a frame; null when it is not. */
	private java.util.concurrent.CompletableFuture<DlssUpscaling> dlssStarting;
	/** Why DLSS is not in use though asked for, in a player's words; null when it is in use or not asked for. Kept until the setting is switched off. */
	private String dlssRefused;
	/** The engine DLSS was started for: a new engine has a new device, and what was made on the old one went with it. */
	private Engine dlssEngine;

	/** Where the camera was, and in which world, at the last frame the temporal upscaler ran: to know a teleport by. */
	private double upscaledX = Double.NaN, upscaledY, upscaledZ;
	private ClientLevel upscaledLevel;
	/** How this frame's world was brought up to the window's size, for the dev report. */
	private String upscaledHow = "none";

	/**
	 * Just before the game makes the world's projection the frame's. First, while the engine draws, the world is set to
	 * be drawn at its render size this frame (stage U3, {@link RenderSize}: at a render scale of 100 that does nothing).
	 * Then the projection is shifted by this frame's jitter while jitter is wanted, and otherwise left exactly as it is.
	 * The shift is a translation in clip space put in front of the whole projection, so it moves every point on the
	 * screen by the same fraction of a pixel of the render size whatever its depth, and leaves depth, the far and near
	 * planes and the view bobbing the game has folded in as they were.
	 *
	 * @param controller the engine's controller; null before the mod is constructed
	 */
	void sizeAndJitter(EngineController controller, Matrix4f projection) {
		jitteredThisFrame = false;
		jitterClipX = jitterClipY = 0;
		Minecraft mc = Minecraft.getInstance();
		boolean drawing = controller != null && controller.drawsTerrain() && mc.level != null;
		if (drawing) {
			try {
				RenderSize.begin(mc, renderScale());
			} catch (RuntimeException | Error e) {
				RenderSize.stop(mc);
				controller.fail("setting the world's render size", e);
				drawing = false;
			}
		} else if (RenderSize.scaled()) {
			RenderSize.stop(mc);
		}
		// (whether ray reconstruction is to bring this frame up, for the renderer to keep its light for it:
		// TerrainRenderer.keepsLight)
		Engine engine = drawing ? controller.engine() : null;
		if (engine != null)
			engine.terrainRenderer().expectReconstruction(reconstructionWanted() && dlss != null && dlssEngine == engine && dlss.mayReconstruct());
		if (!drawing || !jitterWanted()) {
			jitter.reset();
			return;
		}
		// (ray reconstruction asks for at least 32 phases: its guide's 3.6)
		jitter.advance(RenderSize.outputWidth(), RenderSize.renderWidth(), reconstructionWanted() ? Jitter.RAY_RECONSTRUCTION_PHASES : 0);
		jitterClipX = jitter.clipX(RenderSize.renderWidth());
		jitterClipY = jitter.clipY(RenderSize.renderHeight());
		projection.translateLocal(jitterClipX, jitterClipY, 0);
		jitteredProjection.set(projection);
		jitteredThisFrame = true;
	}

	/** Whether the world is to be drawn with jitter: asked for, or wanted by the temporal upscaler, which is built on it. */
	private static boolean jitterWanted() {
		return AetherisConfig.JITTER.get() || AetherisConfig.temporalUpscaler() || AetherisConfig.dlss();
	}

	/** Whether {@code projection} carries this frame's shift: it is the projection the shift was put into. */
	boolean shifted(Matrix4f projection) {
		return jitteredThisFrame && projection.equals(jitteredProjection);
	}

	/** This frame's shift in clip space for each unit of w, across; 0 in a frame that was not shifted. */
	float clipX() {
		return jitteredThisFrame ? jitterClipX : 0;
	}

	/** This frame's shift in clip space for each unit of w, up; 0 in a frame that was not shifted. */
	float clipY() {
		return jitteredThisFrame ? jitterClipY : 0;
	}

	/** The jitter's phase this frame, and how many phases its sequence has. */
	int phase() {
		return jitter.phase();
	}

	int phases() {
		return jitter.phases();
	}

	/**
	 * Whether this frame is to be brought up by DLSS: it is asked for and is, or can be, started. Starting it happens here
	 * the first time, and takes seconds while NVIDIA's library loads; a failure is remembered, logged once, and the engine's
	 * own temporal upscaler does the work instead until the setting is switched off and on.
	 */
	private boolean dlssWanted(EngineController controller, Engine engine) {
		if (!AetherisConfig.dlss()) {
			if (dlss != null && dlssEngine == engine)
				engine.upscaler().attach(null);
			dlss = null;
			dlssRefused = null;
			// (a start made aside is let go of once it is done)
			if (dlssStarting != null && dlssStarting.isDone()) {
				DlssUpscaling started = dlssStarting.isCompletedExceptionally() ? null : dlssStarting.getNow(null);
				dlssStarting = null;
				if (started != null)
					started.close();
			}
			return false;
		}
		if (dlssStarting != null)
			return dlssStarted(controller, engine);
		if (dlss != null && dlssEngine == engine)
			return true;
		if (dlssRefused != null && dlssEngine == engine)
			return false;
		dlss = null;
		dlssEngine = engine;
		Minecraft mc = Minecraft.getInstance();
		try {
			String version = net.neoforged.fml.ModList.get().getModContainerById(AetherisClient.MOD_ID).map(mod -> mod.getModInfo().getVersion().toString())
				.orElse("unknown");
			if (START_ASIDE && VulkanDevices.mayStartAside(VulkanPresenting.wanted())) {
				java.nio.file.Path folder = mc.gameDirectory.toPath();
				dlssStarting = VulkanDevices.aside("Aetheris DLSS start", () -> DlssUpscaling.startAside(folder, version));
				LOGGER.info("DLSS is starting on a thread of its own; Aetheris's own upscaler brings the world up meanwhile");
				return false;
			}
			DlssUpscaling started = DlssUpscaling.open(controller.engine().device(), mc.gameDirectory.toPath(), version);
			engine.upscaler().attach(started);
			dlss = started;
			dlssRefused = null;
			return true;
		} catch (com.comedymonkey.aetheris.dlss.Dlss.Unavailable | LinkageError | RuntimeException e) {
			dlssRefused = e.getMessage();
			LOGGER.warn("DLSS is not in use: {}. Aetheris's own upscaler is used instead", dlssRefused);
			return false;
		}
	}

	/**
	 * DLSS started aside (START_ASIDE): false while it is still starting; once done, tied to the engine's OpenGL and taken
	 * up, or its failure remembered and logged as a start on the render thread's is.
	 */
	private boolean dlssStarted(EngineController controller, Engine engine) {
		if (!dlssStarting.isDone())
			return false;
		java.util.concurrent.CompletableFuture<DlssUpscaling> done = dlssStarting;
		dlssStarting = null;
		dlss = null;
		dlssEngine = engine;
		try {
			DlssUpscaling started = done.join();
			started.link(controller.engine().device());
			engine.upscaler().attach(started);
			dlss = started;
			dlssRefused = null;
			return true;
		} catch (java.util.concurrent.CompletionException e) {
			Throwable cause = e.getCause() != null ? e.getCause() : e;
			dlssRefused = cause instanceof com.comedymonkey.aetheris.dlss.Dlss.Unavailable ? cause.getMessage() : cause.toString();
		} catch (com.comedymonkey.aetheris.dlss.Dlss.Unavailable | LinkageError | RuntimeException e) {
			dlssRefused = e.getMessage();
		}
		LOGGER.warn("DLSS is not in use: {}. Aetheris's own upscaler is used instead", dlssRefused);
		return false;
	}

	/** The render scale moved to hold the target frame rate (work list O8), between the upscaler's steps. */
	private final FrameRateTarget frameRate = new FrameRateTarget();
	private static final int[] DLSS_STEPS = {RenderScale.NATIVE, RenderScale.QUALITY, RenderScale.BALANCED, RenderScale.PERFORMANCE},
		AETHERIS_STEPS = {RenderScale.NATIVE, RenderScale.QUALITY, RenderScale.BALANCED, RenderScale.PERFORMANCE}, NO_STEPS = {};

	/**
	 * The render scale this frame: the player's, or a step below it while the target frame rate is not held (only with an
	 * upscaler, which the steps are its own; the config is not written).
	 */
	private int renderScale() {
		int[] steps = AetherisConfig.dlss() ? DLSS_STEPS : AetherisConfig.temporalUpscaler() ? AETHERIS_STEPS : NO_STEPS;
		return frameRate.scale(AetherisConfig.TARGET_FRAME_RATE.get(), steps, AetherisConfig.RENDER_SCALE.get(), FrameGenerating.active() ? 2 : 1, System.nanoTime());
	}

	/** Whether DLSS Ray Reconstruction is asked for in DLSS's place: its setting, with DLSS's (it runs only while rays are traced). */
	private static boolean reconstructionWanted() {
		return AetherisConfig.RAY_RECONSTRUCTION.get() && AetherisConfig.dlss();
	}

	/** Whether DLSS, asked for, is being started aside this frame: the engine's own temporal upscaler stands in for it. */
	private boolean dlssStarting() {
		return dlssStarting != null && AetherisConfig.dlss();
	}

	/**
	 * One frame by DLSS; false, with DLSS given up for this engine, when it fails.
	 *
	 * @param scene    the float scene to read in place of the frame's colour (review SH15), or null
	 * @param surfaces what ray reconstruction is told of the surfaces, for it in DLSS's place; null for DLSS
	 * @param made  where the finished picture in floats DLSS made from the float scene is put, at [0]
	 * @param own   whether that picture will be drawn into (Upscaler.dlssOutput): the light ray reconstruction made is finished in it
	 */
	private boolean dlssFrame(Engine engine, Upscaler.Frame frame, GpuTexture scene, Upscaler.Surfaces surfaces, GpuTexture[] made, boolean own) {
		try {
			made[0] = dlss.frame(engine.upscaler(), frame, scene, surfaces, own);
			return true;
		} catch (RuntimeException | Error e) {
			dlssRefused = "it failed while running: " + e;
			LOGGER.warn("DLSS is not in use: {}. Aetheris's own upscaler is used instead", dlssRefused, e);
			try {
				engine.upscaler().attach(null);
			} catch (RuntimeException closing) {
				LOGGER.warn("DLSS could not be closed cleanly", closing);
			}
			dlss = null;
			return false;
		}
	}

	/** Why DLSS is not in use though asked for, for the settings screen and the report; null when there is nothing to say. */
	String dlssRefused() {
		return AetherisConfig.dlss() ? dlssRefused : null;
	}

	/** The world has been drawn, and is not yet brought up to the window's size: so far it is not, for the dev report. */
	void notBroughtUp() {
		upscaledHow = "none";
		com.comedymonkey.aetheris.terrain.RawRays.set(false);
	}

	/**
	 * Brings the world up to the window's size into the main target's own colour: by the temporal upscaler while it is
	 * on (stage U4; at a render scale of 100 that is temporal anti-aliasing), otherwise, when the world was drawn smaller,
	 * by a smooth stretch. The temporal upscaler stands aside while a debug layer is shown, and in a frame without motion
	 * vectors. Only while the engine draws; a failure switches the engine off and goes no further.
	 * <p>
	 * With the float scene (review SH15; TerrainRenderer.sceneFloatOn), in a frame that took it and is brought up by the
	 * temporal upscaler or DLSS, or is to be blurred, the world is taken from the float scene, uncut, in place of the frame's
	 * colour (TerrainRenderer.finishedScene takes back into it first what was drawn into the frame alone since it was
	 * fitted), and brought up into a picture in floats at the window's size, which is returned: motion blur works on it, and
	 * upscale.Upscaler.quantise then cuts it to the window's colour (AetherisClient). Without, as before, and null.
	 *
	 * @param lent   whether the main target had lent itself the render-size textures this frame
	 * @param source the world's colour at the render size
	 * @param depth  the world's depth at the render size
	 * @return the picture brought up in floats, still to be cut to the window's colour; null when the window's colour was
	 *         written (or nothing was done)
	 */
	GpuTexture bringUp(EngineController controller, Engine engine, Minecraft mc, RenderTarget main, boolean lent, long source, long depth) {
		TerrainRenderer renderer = engine.terrainRenderer();
		// (whether ray reconstruction ran this frame, for the rays of the next: off unless it did)
		com.comedymonkey.aetheris.terrain.RawRays.set(false);
		boolean steady = renderer.debugLayer() == TerrainRenderer.DebugLayer.NONE && renderer.motionVectors() != null;
		boolean byDlss = steady && dlssWanted(controller, engine);
		// (what ray reconstruction is told of the surfaces, where it is to run in DLSS's place: only while rays are traced)
		Upscaler.Surfaces surfaces = byDlss && reconstructionWanted() && dlss.mayReconstruct() ? renderer.reconstructionSurfaces() : null;
		// (while DLSS starts aside, the engine's own temporal upscaler stands in for it: the world is drawn with jitter for it)
		boolean temporal = steady && (byDlss || dlssStarting() || AetherisConfig.temporalUpscaler());
		GpuTexture finished = null;
		try {
			// (the float scene, where this frame took it and something here works on it: TerrainRenderer.finishedScene)
			boolean blurred = MotionBlurring.wanted() && renderer.debugLayer() == TerrainRenderer.DebugLayer.NONE;
			GpuTexture scene = TerrainRenderer.sceneFloatOn() && (temporal || blurred) ? renderer.finishedScene(source) : null;
			// The float scene as light kept for ray reconstruction, bloom's glow aside (RR plan step 3; TerrainRenderer.keepsLight):
			// what ray reconstruction makes of it is finished at the window's size below. Where it is not to run after all, the
			// float scene is finished here first, at the render size, and brought up as ever. And where ray reconstruction, made
			// for light, would be given a finished picture (in a frame that started before it was in use), the engine's own
			// temporal upscaler brings that frame up in its place.
			boolean light = scene != null && renderer.keepsLight();
			if (TerrainRenderer.sceneLightOn() && surfaces != null && scene != null && !light) {
				byDlss = false;
				surfaces = null;
			}
			if (light && surfaces == null)
				renderer.finishLight(null, null);
			if (temporal) {
				Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
				boolean reset = mc.level != upscaledLevel || Double.isNaN(upscaledX)
					|| Math.abs(camera.x - upscaledX) + Math.abs(camera.y - upscaledY) + Math.abs(camera.z - upscaledZ) > TELEPORT_BLOCKS;
				upscaledX = camera.x;
				upscaledY = camera.y;
				upscaledZ = camera.z;
				upscaledLevel = mc.level;
				Upscaler.Frame frame = new Upscaler.Frame(source, depth, RenderSize.renderWidth(), RenderSize.renderHeight(), main.getColorTextureId(), main.width,
					main.height, renderer.motionVectors(), jitteredThisFrame ? jitter.pixelX() : 0, jitteredThisFrame ? jitter.pixelY() : 0, engine.frames(), reset);
				boolean dlssRan = false;
				if (byDlss) {
					WholeFrame.enter(WholeFrame.DLSS);
					GpuTexture[] made = new GpuTexture[1];
					dlssRan = dlssFrame(engine, frame, scene, surfaces, made, light);
					finished = made[0];
					// (the light it made finished at the window's size: bloom's glow, then the fit)
					if (dlssRan && light && finished != null)
						renderer.finishLight(finished, engine.upscaler().finishedTarget());
					WholeFrame.leave(WholeFrame.DLSS);
				}
				if (dlssRan) {
					upscaledHow = dlss.describe() + (light ? ", before bloom and the fit" : "");
					com.comedymonkey.aetheris.terrain.RawRays.set(dlss.reconstructed());
				} else {
					// (DLSS failed with the light kept for ray reconstruction: it is finished at the render size first)
					if (light && surfaces != null)
						renderer.finishLight(null, null);
					// (the history itself, which nothing draws into: where motion blur draws, it gathers from it into a picture of its
					// own, with no copy of it made first: MotionBlurring.worldFinished)
					finished = engine.upscaler().temporal(frame, scene, false);
					upscaledHow = (engine.upscaler().historyRead() ? "temporal" : "temporal (history started again)") + (dlssStarting() ? ", while DLSS starts" : "");
				}
			} else {
				if (!AetherisConfig.temporalUpscaler() && !AetherisConfig.dlss())
					engine.upscaler().releaseHistory();
				if (scene != null) {
					// (for motion blur alone: the float scene itself where the world was drawn at the window's size)
					finished = lent ? engine.upscaler().stretchFinished(scene, main.width, main.height) : scene;
					if (lent)
						upscaledHow = "stretched";
				} else if (lent && engine.upscaler().stretch(source, RenderSize.renderWidth(), RenderSize.renderHeight(), main.getColorTextureId(), main.width, main.height))
					upscaledHow = "stretched";
			}
			if (scene != null)
				upscaledHow += ", from the float scene";
			else if (TerrainRenderer.sceneFloatOn())
				engine.upscaler().releaseFinished();
		} catch (RuntimeException | Error e) {
			controller.fail("bringing the world up to the window's size", e);
			return null;
		}
		return finished;
	}

	/**
	 * The world was replaced or closed (review INT-10): the world remembered to know a teleport by is let go of. It is
	 * compared with the game's world by identity, which a new world fails as nothing does, so forgetting it changes no
	 * answer.
	 */
	void levelChanged() {
		upscaledLevel = null;
	}

	/**
	 * The state of upscaling in words, for the dev report: the size the world is drawn at and the size it is shown at,
	 * whether this frame's world is shifted, by which phase of how many, whether motion vectors were made, with the GPU
	 * time their pass takes, and how the world was brought up to the window's size, with the GPU time of the stretch and
	 * of the temporal upscaler (each smoothed over recent frames in which it ran).
	 *
	 * @param engine the running engine; null while it is off
	 */
	String state(Engine engine) {
		String shift = jitteredThisFrame
			? String.format(Locale.ROOT, "phase %d of %d (%+.3f, %+.3f px)", jitter.phase(), jitter.phases(), jitter.pixelX(), jitter.pixelY())
			: "off";
		String motion = engine == null || engine.terrainRenderer().motionVectors() == null ? "not made"
			: String.format(Locale.ROOT, "made, %.3f ms GPU", engine.terrainRenderer().motionGpuMillis());
		String upscale = engine == null ? "none" : String.format(Locale.ROOT, "%s (stretch %.3f ms GPU, temporal %.3f ms GPU)", upscaledHow,
			engine.upscaler().stretchGpuMillis(), engine.upscaler().temporalGpuMillis());
		return "render " + RenderSize.renderWidth() + "x" + RenderSize.renderHeight() + ", output " + RenderSize.outputWidth() + "x" + RenderSize.outputHeight()
			+ "; jitter " + shift + "; motion vectors " + motion + "; upscaler " + upscale
			+ (AetherisConfig.TARGET_FRAME_RATE.get() > 0 ? String.format(Locale.ROOT, "; target %d fps, %.0f shown", AetherisConfig.TARGET_FRAME_RATE.get(), frameRate.measured()) : "");
	}
}
