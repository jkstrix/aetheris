package com.comedymonkey.aetheris.terrain;

import org.joml.Matrix4fc;

/**
 * Where on the screen the lamps the rays are asked about can light anything this frame, worked out on the CPU so that
 * the pass that steadies their shadows and keeps their answers aside for the light in the air (shaders/trace/lamps.comp,
 * docs/phases/15-cost-of-the-lamps-passes.md) runs only there.
 * <p>
 * That pass finds something at a pixel only where the pixel's surface is nearer some lamp than the lamp's reach: within
 * the sphere of its reach, and so within the box round that sphere. Each lamp's box is projected with the very matrix the
 * G-buffer was drawn with, as {@link Bending} projects its boxes (a pixel wider all round, and the whole screen for a box
 * partly behind the camera), and the rectangles of all the lamps are joined. Outside the rectangle the pass would have
 * found no lamp at any pixel and kept nothing; inside it, it runs as it did over the whole screen. The rectangle is then
 * widened to whole groups of the pass's pixels ({@link #TILE} by {@link #TILE}, counted from the screen's corner).
 * <p>
 * Rectangles are x0, y0, x1, y1 in the G-buffer's pixels from its bottom left, inclusive, and empty when x0 > x1.
 */
public final class LampReach {
	/** The pass's groups of pixels each way (local_size in shaders/trace/lamps.comp). */
	public static final int TILE = 16;

	/** (Bending's projection of a box onto the screen, used as it is.) */
	private final Bending projector = new Bending();
	private final int[] rect = none(), covers = new int[4];
	private int width, height;

	/**
	 * A new frame: nothing covered.
	 *
	 * @param width the G-buffer's size, in pixels
	 */
	public void begin(int width, int height) {
		this.width = width;
		this.height = height;
		projector.begin(width, height);
		rect[0] = rect[1] = 1;
		rect[2] = rect[3] = 0;
	}

	/**
	 * A lamp the rays are asked about.
	 *
	 * @param viewProjection the matrix the G-buffer was drawn with this frame (its jitter and all), from camera-relative
	 *                       position to clip space
	 * @param x              where it is, relative to the camera, as the shaders are given it
	 * @param reach          how far its light goes, in blocks, as the shaders are given it
	 */
	public void add(Matrix4fc viewProjection, float x, float y, float z, float reach) {
		if (!(reach > 0))
			return;
		if (!projector.covers(viewProjection, x - reach, y - reach, z - reach, x + reach, y + reach, z + reach, covers))
			return;
		if (isEmpty(rect)) {
			System.arraycopy(covers, 0, rect, 0, 4);
			return;
		}
		rect[0] = Math.min(rect[0], covers[0]);
		rect[1] = Math.min(rect[1], covers[1]);
		rect[2] = Math.max(rect[2], covers[2]);
		rect[3] = Math.max(rect[3], covers[3]);
	}

	/** What the lamps added so far cover, in whole groups of pixels from the screen's corner, within the screen; empty for none. */
	public int[] region() {
		if (isEmpty(rect))
			return none();
		return new int[] {rect[0] - rect[0] % TILE, rect[1] - rect[1] % TILE, Math.min((rect[2] / TILE + 1) * TILE - 1, width - 1),
			Math.min((rect[3] / TILE + 1) * TILE - 1, height - 1)};
	}

	/** A rectangle with nothing in it. */
	public static int[] none() {
		return new int[] {1, 1, 0, 0};
	}

	public static boolean isEmpty(int[] rect) {
		return rect[0] > rect[2] || rect[1] > rect[3];
	}

	/** The smallest rectangle holding both. */
	public static int[] join(int[] one, int[] other) {
		if (isEmpty(one))
			return other.clone();
		if (isEmpty(other))
			return one.clone();
		return new int[] {Math.min(one[0], other[0]), Math.min(one[1], other[1]), Math.max(one[2], other[2]), Math.max(one[3], other[3])};
	}

	/** How many groups of pixels it takes to cover from one pixel to another, inclusive (the first at a group's start). */
	public static int groups(int from, int to) {
		return (to - from) / TILE + 1;
	}
}
