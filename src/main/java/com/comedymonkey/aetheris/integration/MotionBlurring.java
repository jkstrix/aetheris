package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.blur.MotionBlur;
import com.comedymonkey.aetheris.blur.ShutterClock;
import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;

/**
 * Where motion blur meets the game's frame (docs/phases/13-motion-blur.md); blur.MotionBlur does the drawing and
 * blur.ShutterClock decides what each frame is measured against.
 * <ul>
 * <li>At the end of the world pass of the frame's main view ({@link #levelDrawn}): the game's clock and the engine's view
 * go to the clock, and the streaks are made at the render size from the world's depth, before the game clears it for
 * the hand.</li>
 * <li>Once the hands are drawn, before the screen's overlays ({@link #handsDrawn}): the hand is marked, from the depth it
 * was drawn into.</li>
 * <li>Once the world has been brought up to the window's size, before frame generation is given the frame and before the
 * interface ({@link #worldFinished}): the blur itself, at the window's size.</li>
 * </ul>
 * While the setting is off, or its shutter is 0, none of this runs a pass or touches the graphics state, and whatever the
 * blur held on the device is let go of. Render thread only.
 */
final class MotionBlurring {
	private static final ShutterClock CLOCK = new ShutterClock();
	private static final Matrix4f steady = new Matrix4f();
	/** This frame's shutter as given to the blur, and whether it was halved for frame generation, for the report. */
	private static float halfShutter;
	private static boolean halvedForGeneration;

	private MotionBlurring() {}

	/** Whether motion blur is asked for: switched on, with a shutter open for more than none of each step. */
	static boolean wanted() {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.MOTION_BLUR.get() && AetherisConfig.MOTION_BLUR_SHUTTER.get() > 0;
	}

	/**
	 * The world pass has ended. When it was the frame's main view (the one the engine took its view from, drawn into the
	 * depth handed in), the clock is told the moment and the view, and the streaks are made.
	 *
	 * @param depthHandle the depth the world was drawn into, as the main target names it now
	 */
	static void levelDrawn(Engine engine, long depthHandle) {
		MotionBlur blur = engine.motionBlur();
		Minecraft mc = Minecraft.getInstance();
		if (!wanted() || mc.level == null) {
			if (blur.made())
				blur.release();
			CLOCK.forget();
			return;
		}
		// a panoramic screenshot draws the world six times over in other directions: none of it is blurred, and the frame
		// after starts afresh (what the blur holds is kept, so the next frame does not make it all again)
		if (mc.gameRenderer.isPanoramicMode()) {
			CLOCK.forget();
			return;
		}
		TerrainRenderer renderer = engine.terrainRenderer();
		TerrainRenderer.View view = renderer.mainView();
		// (another view of the world drawn in the frame, Veil's perspective renderer, draws into a depth of its own)
		if (view == null || view.depthHandle() != depthHandle)
			return;
		// the view without its jitter: the jitter is a translation in clip space in front of the whole projection
		steady.set(view.viewProjection());
		if (view.jittered())
			steady.translateLocal(-view.jitterX(), -view.jitterY(), 0);
		// the game's own clock, as the camera was placed with it this frame (GameRenderer.renderLevel asks the partial tick
		// with true); a video export sets it, not the wall clock
		ShutterClock.Reference why = CLOCK.frame(engine.frames(), mc.level, mc.level.getGameTime(), mc.getTimer().getGameTimeDeltaPartialTick(true), steady,
			view.cameraX(), view.cameraY(), view.cameraZ());
		// While frame generation shows a frame between each two drawn, each is shown for half the step (NVIDIA's guide asks
		// for half the blur). It shows the drawn frame alone while a screen is open (FrameGenerating.worldFinished).
		halvedForGeneration = FrameGenerating.active() && mc.screen == null;
		halfShutter = MotionBlur.halfShutter(AetherisConfig.MOTION_BLUR_SHUTTER.get(), halvedForGeneration);
		boolean known = why != ShutterClock.Reference.NONE;
		blur.setTimed(AetherisConfig.showOverlay() || FrameMarks.DEV_REPORTS);
		blur.velocity(new MotionBlur.Frame(depthHandle, RenderSize.renderWidth(), RenderSize.renderHeight(), RenderSize.outputWidth(), RenderSize.outputHeight(),
			view.viewProjection(), view.jitterX(), view.jitterY(), known ? CLOCK.referenceView() : null,
			known ? (float) (view.cameraX() - CLOCK.referenceX()) : 0, known ? (float) (view.cameraY() - CLOCK.referenceY()) : 0,
			known ? (float) (view.cameraZ() - CLOCK.referenceZ()) : 0, halfShutter, engine.frames()));
	}

	/**
	 * The game has drawn the hands and is about to draw the screen's overlays: the hand is marked in this frame's streaks.
	 * The main target names, as its depth now, the depth the hands were drawn into: its own, or with Veil installed, Veil's
	 * first-person framebuffer's, while that is bound.
	 */
	static void handsDrawn(Engine engine) {
		MotionBlur blur = engine.motionBlur();
		if (!wanted() || !blur.made())
			return;
		// (imported afresh each frame: Veil makes its framebuffer again, at another size, when the main target's size changes,
		// and an identifier can come back naming another texture; closing the import only forgets it)
		GpuTexture depth = engine.device().importTexture("blur/the hand's depth", Minecraft.getInstance().getMainRenderTarget().getDepthTextureId());
		try {
			blur.hand(depth, engine.frames());
		} finally {
			depth.close();
		}
	}

	/**
	 * The world is drawn and brought up to the window's size, and the interface is next: the blur, into the main target's
	 * own colour, or into the picture in floats the float scene was brought up into (review SH15; Upscaling.bringUp),
	 * which is cut to the main target's colour after it. Where that picture is the temporal upscaler's history, which must
	 * not be drawn into, the blur gathers from it into the upscaler's finished picture, writing every pixel, and that is
	 * the picture to cut. It stands aside while a debug layer is shown.
	 *
	 * @param finished the world brought up in floats at the window's size, or null for the main target's colour
	 * @return the picture in floats to cut to the main target's colour: {@code finished}, or the picture the blur gathered
	 *         the history into
	 */
	static GpuTexture worldFinished(Engine engine, long colourHandle, int width, int height, GpuTexture finished) {
		MotionBlur blur = engine.motionBlur();
		if (!wanted() || !blur.made())
			return finished;
		if (engine.terrainRenderer().debugLayer() != TerrainRenderer.DebugLayer.NONE)
			return finished;
		if (finished == null) {
			blur.gather(colourHandle, width, height, engine.frames());
			return null;
		}
		if (!engine.upscaler().isHistory(finished)) {
			blur.gather(finished, engine.frames());
			return finished;
		}
		// (a frame the blur leaves as it is cuts the history itself, as it cut the copy of it there was before)
		if (!blur.willGather(finished.width(), finished.height(), engine.frames()))
			return finished;
		return blur.gather(finished, engine.upscaler().finishedTarget(finished.width(), finished.height()), engine.frames()) ? engine.upscaler().finished() : finished;
	}

	/** The state of motion blur in words, for the overlay's full report and the dev report. */
	static String describe(Engine engine) {
		if (!AetherisConfig.SPEC.isLoaded() || !AetherisConfig.MOTION_BLUR.get())
			return "Motion blur: off";
		if (AetherisConfig.MOTION_BLUR_SHUTTER.get() <= 0)
			return "Motion blur: on with the shutter at 0%, so off";
		if (engine == null)
			return "Motion blur: on, waiting for Aetheris to draw";
		MotionBlur blur = engine.motionBlur();
		if (!blur.made())
			return "Motion blur: on, not drawn yet";
		return String.format(Locale.ROOT,
			"Motion blur: shutter %d%% of each step of game time%s; this frame %s; %s; %s; tiles of %d px, %dx%d, streaks at most %d px each way; GPU streaks %.3f ms, hand %.3f ms, tiles and gather %.3f ms",
			AetherisConfig.MOTION_BLUR_SHUTTER.get(), halvedForGeneration ? " (halved: frame generation shows each frame for half a step)" : "",
			blur.gathered() ? "blurred" : blur.wasStill() ? "still, no pass run" : "not blurred", CLOCK.reference().description(), blur.handMarked() ? "hand kept sharp" : "no hand drawn",
			blur.tileSide(), blur.tilesAcross(), blur.tilesUp(), blur.tileSide(), blur.streaksGpuMillis(), blur.handGpuMillis(), blur.gatherGpuMillis());
	}
}
