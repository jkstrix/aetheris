package com.comedymonkey.aetheris.compat.flywheel;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.integration.AetherisConfig;
import com.comedymonkey.aetheris.terrain.GbufferGuest;
import com.comedymonkey.aetheris.terrain.ShapeCapture;
import com.comedymonkey.aetheris.terrain.SunTracer;

import net.minecraft.client.Minecraft;

/**
 * Flywheel, as the engine's renderer sees it: the guest that draws Flywheel's solid instances into the G-buffer through
 * the engine's Flywheel backend (GbufferEngine), and gives the ray tracer the shapes they make (terrain.ShapeCapture,
 * when Flywheel shadows are on), so that what Flywheel turns and moves casts traced shadows too.
 * <p>
 * Once a frame: the renderer may ask in a second solid pass (another mod drawing the world again from a view of its own),
 * and that one is left to Flywheel's own drawing, as everything is in a frame the G-buffer is not drawn into.
 */
public final class FlywheelGuest implements GbufferGuest {
	public static final FlywheelGuest INSTANCE = new FlywheelGuest();
	private FrameContext context;
	private long contextFrame = -1, drawnFrame = -1;
	private ShapeCapture capture;
	private GfxDevice captureDevice;
	/** The tracer last given parts, which are taken out of it when they are no longer wanted. */
	private SunTracer partsGiven;

	private FlywheelGuest() {}

	/** The frame about to be drawn: its matrices, as the game draws the world with them, and the engine's number for it. */
	public void frame(Minecraft mc, Matrix4f modelView, Matrix4f projection, float partialTick, long frameNumber) {
		context = FrameContext.of(mc.levelRenderer, mc.level, mc.renderBuffers(), modelView, projection, mc.gameRenderer.getMainCamera(), partialTick);
		contextFrame = frameNumber;
	}

	/**
	 * Forgets the frame last given (a record of the world, its renderer and the camera), when the world is replaced or
	 * closed, so that it does not keep the world left reachable (review INT-10). The next frame gives another.
	 */
	public void forgetFrame() {
		context = null;
		contextFrame = drawnFrame = -1;
	}

	@Override
	public void drawIntoGbuffer(Frame frame) {
		if (context == null || contextFrame == drawnFrame)
			return;
		drawnFrame = contextFrame;
		GbufferEngine engine = GbufferEngine.current();
		if (engine == null || !AetherisBackend.active())
			return;
		SunTracer tracer = frame.tracer();
		boolean parts = tracer != null && AetherisConfig.FLYWHEEL_SHADOWS.get();
		if (parts) {
			if (capture != null && captureDevice != frame.device()) {
				// (another renderer: what this tracer was given came from the capture let go of here)
				if (partsGiven == tracer)
					tracer.setParts(null, 0, 0, 0, 0);
				partsGiven = null;
				closeCapture();
			}
			// what came back of an earlier frame's shapes goes to the tracer, once its fence has passed (never waited for); a
			// tracer made since is given what is held, there being no new result while nothing changes
			if (capture != null) {
				capture.poll(tracer);
				capture.offer(tracer);
				partsGiven = tracer;
			}
		} else {
			if (tracer != null && partsGiven == tracer)
				tracer.setParts(null, 0, 0, 0, 0);
			partsGiven = null;
			closeCapture();
		}
		if (!engine.wantsGbuffer()) {
			// Nothing of Flywheel's can go into the G-buffer this frame: nothing is done here at all, not even waiting for
			// Flywheel's work for the frame (docs/phases/15-flywheel-parts-out-of-sight.md, E14); the tracer is told once that
			// its parts are gone, if it has any.
			if (capture != null) {
				net.minecraft.core.Vec3i origin = engine.renderOrigin();
				capture.idle(origin.getX(), origin.getY(), origin.getZ());
			}
			return;
		}
		if (parts && capture == null) {
			// (made when first there is something to write down, so a world with nothing of Flywheel's holds none of it)
			capture = new ShapeCapture(frame.device(), GbufferPrograms.CAPTURE_BINDING);
			captureDevice = frame.device();
			partsGiven = tracer;
		}
		engine.drawGbuffer(context, frame, parts ? capture : null, REACH);
	}

	/**
	 * How far from the camera Flywheel's parts are written down for the tracer, in blocks: the reach within which the
	 * entities and the other block entities are given to it (AetherisClient's entity ray reach, sixteen chunks), every way
	 * alike, the part's own size added; in sight or not. Flywheel's parts are block entities' visuals, and are treated as
	 * the block entities drawn by the game's renderers are. Beyond it a part casts no traced shadow and is not seen in
	 * traced reflections; it is still drawn, and lit, where it is in view (docs/phases/15-flywheel-parts-out-of-sight.md).
	 */
	static final float REACH = com.comedymonkey.aetheris.integration.AetherisClient.ENTITY_RAY_REACH;

	/** What the tracer is given of Flywheel's drawing, in words, for the report. */
	String describeParts() {
		return capture == null ? "no parts written down for the tracer (Flywheel Shadows off, no tracer, or nothing of Flywheel's drawn since)" : "parts for the tracer: " + capture.describe();
	}

	private void closeCapture() {
		if (capture != null)
			capture.close();
		capture = null;
		captureDevice = null;
	}

	@Override
	public void close() {
		closeCapture();
		partsGiven = null;
		context = null;
		contextFrame = drawnFrame = -1;
	}
}
