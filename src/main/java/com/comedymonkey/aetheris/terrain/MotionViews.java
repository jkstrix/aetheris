package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * What the motion vectors (stage U2 of docs/architecture/13-upscaling-and-frame-generation.md) are measured between, and
 * how far this frame has gone with them: the main view of last frame and of this one, each without its jitter and with
 * the camera's place; whether last frame had a main view at all; and whether this frame's has been taken, its vectors
 * made, and made whole. These were fourteen fields of TerrainRenderer's among the frame's others, five of them flags set
 * back by hand at the start of the frame (review TR13); here the start of the frame is one call, and each step's
 * once-a-frame test is said by this class. The vectors' texture and their pass stay with the renderer. Nothing of the
 * GPU here: held by MotionViewsTest.
 * <p>
 * The first solid pass of a frame is its main view ({@link #take}); a frame in which the world is not drawn at all (a
 * menu over a loading screen) breaks the chain, so the next main view has no last frame to be measured against.
 */
final class MotionViews {
	/** The main view of last frame and of this one, without the jitter, and the camera's place in each. */
	private final Matrix4f previous = new Matrix4f(), last = new Matrix4f();
	private double previousX, previousY, previousZ, lastX, lastY, lastZ;
	/** Whether this frame's main view has one of last frame's to be measured against; and whether the next frame's will. */
	private boolean known, lastKnown;
	/** Whether this frame's main view has been taken; whether its vectors were made (or tried); whether they are there to be read. */
	private boolean taken, made, valid;
	/** This frame's main view, once taken; null before. */
	private TerrainRenderer.View view;

	/** A frame of the game starts (once for each frame, however many times the world is drawn in it). */
	void frameStarted() {
		if (!taken)
			lastKnown = false;
		taken = false;
		made = false;
		valid = false;
		view = null;
	}

	/** Whether this frame's main view has been taken already. */
	boolean taken() {
		return taken;
	}

	/**
	 * Takes this frame's main view, at its first solid pass: last frame's becomes the one measured against, and this one is
	 * kept for the next. Nothing once one has been taken this frame.
	 *
	 * @param steady the view's projection without its jitter (TerrainRenderer.steady)
	 */
	void take(TerrainRenderer.View view, Matrix4fc steady) {
		if (taken)
			return;
		taken = true;
		known = lastKnown;
		previous.set(last);
		previousX = lastX;
		previousY = lastY;
		previousZ = lastZ;
		last.set(steady);
		lastX = view.cameraX();
		lastY = view.cameraY();
		lastZ = view.cameraZ();
		lastKnown = true;
		this.view = view;
	}

	/** This frame's main view; null before it is drawn in this frame. */
	TerrainRenderer.View mainView() {
		return taken ? view : null;
	}

	/**
	 * This frame's main view without its jitter, the last frame's, and how far the camera moved from the one to the other.
	 *
	 * @param moved filled with this frame's camera place less the last frame's
	 * @return false, filling nothing, when this frame's main view has not been taken yet or the last frame had none
	 */
	boolean frameViews(Matrix4f current, Matrix4f previous, double[] moved) {
		if (!taken || !known)
			return false;
		current.set(last);
		previous.set(this.previous);
		moved[0] = lastX - previousX;
		moved[1] = lastY - previousY;
		moved[2] = lastZ - previousZ;
		return true;
	}

	/**
	 * Puts what the frame's shaders measure against in the frame's block: last frame's main view without its jitter at
	 * {@code matrixAt}, and at {@code movedAt} how far the camera is from where it was then (worked out in doubles, so a
	 * camera far from the world's origin loses nothing) and 1 where this frame's main view has a last frame's to be
	 * measured against, 0 where not.
	 */
	void putPrevious(ByteBuffer into, int matrixAt, int movedAt, double cameraX, double cameraY, double cameraZ) {
		previous.get(matrixAt, into);
		into.putFloat(movedAt, (float) (cameraX - previousX)).putFloat(movedAt + 4, (float) (cameraY - previousY)).putFloat(movedAt + 8, (float) (cameraZ - previousZ))
			.putFloat(movedAt + 12, known ? 1 : 0);
	}

	/** Whether this frame's vectors have been made, or their making begun, already. */
	boolean made() {
		return made;
	}

	/** This frame's vectors are being made: they are not made again in it. */
	void making() {
		made = true;
	}

	/** This frame's vectors are made, and may be read. */
	void madeWhole() {
		valid = true;
	}

	/** The vectors' texture has been let go of: there are none to read until they are made again. */
	void lost() {
		valid = false;
	}

	/** Whether this frame's vectors are there to be read. */
	boolean valid() {
		return valid;
	}
}
