package com.comedymonkey.aetheris.blur;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Which camera motion blur measures each frame's streaks against, so that the blur follows game time and not the frames
 * drawn (docs/phases/13-motion-blur.md).
 * <p>
 * A camera's shutter is open for a share of each frame's time. Here a frame's time is the step of game time from the last
 * moment the world was drawn at to this one, and the streak is how far each surface moved over that step, times the
 * share. So the reference is the camera at the <em>last moment of game time before this frame's</em>, which is not
 * always the last frame drawn:
 * <ul>
 * <li>Game time moved on since the last frame: the reference is the last frame. At a steady frame rate, the faster the
 * frames come, the shorter the step and the shorter the streak, as with a real camera at that frame rate.</li>
 * <li>The same moment drawn again, from the same place (a paused game; a video export, which draws a moment again and
 * again while terrain loads before it takes the picture, and runs a whole step of game time between two pictures however
 * long it takes): the reference is kept, so the picture keeps the blur of the step that led to it.</li>
 * <li>The same moment, but the camera moved (looking round in a game whose ticks are frozen): the camera is plainly not
 * following game time, and the reference is the last frame, so turning blurs as it would with time running. Once it
 * stands still again there is no blur.</li>
 * </ul>
 * The chain is broken, and the frame has no reference and no blur, at the first frame, after a frame in which this was not
 * asked (the world not drawn, the blur off), in another world, and when the camera has moved more than
 * {@link #TELEPORT_BLOCKS} from the reference (a teleport would otherwise smear the whole picture).
 * <p>
 * Pure arithmetic: what it is given is the game's own clock and the engine's view, so it needs no graphics card. For one
 * thread.
 */
public final class ShutterClock {
	/** How far the camera may move from the reference in one step before the step is taken to be a jump to another place. */
	public static final double TELEPORT_BLOCKS = 8;
	/** How near two views must be, in each number of their matrices, and two camera places, in blocks, to count as the same. */
	private static final float SAME_VIEW = 1.0e-5f;
	private static final double SAME_PLACE = 1.0e-6;

	/** Why this frame has the reference it has, for the report. */
	public enum Reference {
		/** No reference: nothing to measure against, so no blur. */
		NONE("nothing to measure against (the first frame, another world, a teleport or a gap), so no blur"),
		/** Game time moved on: measured against the last frame. */
		STEP("blurred over the step of game time since the last frame"),
		/** The same moment drawn again: the reference of the frame that first showed it is kept. */
		HELD("the same moment of game time drawn again, blurred as when it was first drawn"),
		/** Game time stood still and the camera moved: measured against the last frame. */
		LOOKED("game time standing still and the camera moving, blurred over the camera's own step");

		private final String description;

		Reference(String description) {
			this.description = description;
		}

		public String description() {
			return description;
		}
	}

	private boolean hasLast;
	private Object lastWorld;
	private long lastFrame, lastTicks;
	private float lastPartial;
	private final Matrix4f last = new Matrix4f();
	private double lastX, lastY, lastZ;

	private Reference reference = Reference.NONE;
	private final Matrix4f referenceView = new Matrix4f();
	private double referenceX, referenceY, referenceZ;

	/**
	 * This frame's main view, once a frame: decides the reference it is measured against, and keeps the view for the next
	 * frame.
	 *
	 * @param frame        the engine's frame number (a frame missed between two calls breaks the chain)
	 * @param world        the world drawn; another one breaks the chain
	 * @param ticks        the game's tick count (the level's game time)
	 * @param partialTick  how far between that tick and the next the frame is drawn, as the camera was placed with it
	 * @param steady       this frame's view-projection without its jitter, from camera-relative positions to clip space
	 * @param x            the camera's place
	 * @return why the frame has the reference it has
	 */
	public Reference frame(long frame, Object world, long ticks, float partialTick, Matrix4fc steady, double x, double y, double z) {
		if (!hasLast || frame != lastFrame + 1 || world != lastWorld) {
			reference = Reference.NONE;
		} else if (ticks != lastTicks || partialTick != lastPartial) {
			takeLast(Reference.STEP);
		} else if (!steady.equals(last, SAME_VIEW) || Math.abs(x - lastX) > SAME_PLACE || Math.abs(y - lastY) > SAME_PLACE || Math.abs(z - lastZ) > SAME_PLACE) {
			takeLast(Reference.LOOKED);
		} else if (reference == Reference.LOOKED) {
			// standing still again after looking round with time stopped: nothing has moved since the last frame
			takeLast(Reference.LOOKED);
		} else if (reference == Reference.STEP) {
			reference = Reference.HELD;
		}
		// (a moment held from the start, with no step before it, stays without a reference: it has nothing to show)
		if (reference != Reference.NONE && Math.abs(x - referenceX) + Math.abs(y - referenceY) + Math.abs(z - referenceZ) > TELEPORT_BLOCKS)
			reference = Reference.NONE;
		hasLast = true;
		lastFrame = frame;
		lastWorld = world;
		lastTicks = ticks;
		lastPartial = partialTick;
		last.set(steady);
		lastX = x;
		lastY = y;
		lastZ = z;
		return reference;
	}

	private void takeLast(Reference why) {
		reference = why;
		referenceView.set(last);
		referenceX = lastX;
		referenceY = lastY;
		referenceZ = lastZ;
	}

	/** Forgets everything: the next frame has no reference. While the blur is off, so that switching it on starts afresh. */
	public void forget() {
		hasLast = false;
		lastWorld = null;
		reference = Reference.NONE;
	}

	/** Why the last frame has the reference it has. */
	public Reference reference() {
		return reference;
	}

	/** Whether the last frame has a reference to be measured against (and so a blur). */
	public boolean hasReference() {
		return reference != Reference.NONE;
	}

	/** The reference's view-projection without its jitter; meaningful only while {@link #hasReference}. */
	public Matrix4fc referenceView() {
		return referenceView;
	}

	/** Where the camera was at the reference, along each axis; meaningful only while {@link #hasReference}. */
	public double referenceX() {
		return referenceX;
	}

	public double referenceY() {
		return referenceY;
	}

	public double referenceZ() {
		return referenceZ;
	}
}
