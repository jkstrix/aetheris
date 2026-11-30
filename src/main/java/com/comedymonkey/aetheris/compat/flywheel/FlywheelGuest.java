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
			if (capture == null || captureDevice != frame.device()) {
				closeCapture();
				capture = new ShapeCapture(frame.device(), GbufferPrograms.CAPTURE_BINDING);
				captureDevice = frame.device();
			}
			// what came back of an earlier frame's shapes goes to the tracer (a tracer made since has none yet)
			if (capture.poll(tracer) || partsGiven != tracer)
				partsGiven = tracer;
		} else {
			if (tracer != null && partsGiven == tracer)
				tracer.setParts(null, 0, 0, 0, 0);
			partsGiven = null;
			closeCapture();
		}
		engine.drawGbuffer(context, frame, parts ? capture : null);
	}

	/** What the tracer is given of Flywheel's drawing, in words, for the report. */
	String describeParts() {
		return capture == null ? "no parts written down for the tracer (Flywheel Shadows off, or no tracer)" : "parts for the tracer: " + capture.describe();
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
