package com.comedymonkey.worldrender.diag;

import java.util.Locale;

/**
 * Splits each frame's wall-clock time into the stretches between four points the game passes every frame, so that when
 * a frame is slow it is known which part of it is: before the world is drawn, drawing the world, after it (the hand and
 * the interface), and between one frame and the next (presenting the frame, the game's own tick). It measures whoever is
 * rendering, the engine or the game, so the two can be compared like for like.
 * <p>
 * Time waiting for the GPU shows up wherever the wait happens, which is usually between frames.
 */
public final class FrameSegments {
	/** The frame starts. */
	public static final int FRAME_START = 0;
	/** The game starts drawing the world. */
	public static final int WORLD_START = 1;
	/** The game has drawn the world. */
	public static final int WORLD_END = 2;
	/** The frame's drawing is done. */
	public static final int FRAME_END = 3;

	private static final String[] NAMES = {"before world", "world", "after world", "between frames"};
	private static final double SMOOTHING = 0.05;

	private final long[] at = new long[4];
	private final double[] millis = new double[4];
	private boolean worldSeen;

	/** The game has reached one of the four points. */
	public void mark(int point, long nanos) {
		if (point == FRAME_START) {
			// closes the stretch between the last frame's end and this frame's start
			if (at[FRAME_END] != 0)
				smooth(3, nanos - at[FRAME_END]);
			worldSeen = false;
		} else if (point == WORLD_START) {
			smooth(0, nanos - at[FRAME_START]);
			worldSeen = true;
		} else if (point == WORLD_END) {
			if (worldSeen)
				smooth(1, nanos - at[WORLD_START]);
		} else if (worldSeen) {
			smooth(2, nanos - at[WORLD_END]);
		}
		at[point] = nanos;
	}

	private void smooth(int segment, long nanos) {
		millis[segment] += (nanos / 1.0e6 - millis[segment]) * SMOOTHING;
	}

	public double millis(int segment) {
		return millis[segment];
	}

	/** The four stretches and their sum, in milliseconds. */
	public String line() {
		StringBuilder line = new StringBuilder("frame segments, ms:");
		double total = 0;
		for (int i = 0; i < 4; i++) {
			line.append(String.format(Locale.ROOT, " %s %.3f,", NAMES[i], millis[i]));
			total += millis[i];
		}
		return line.append(String.format(Locale.ROOT, " total %.3f", total)).toString();
	}
}
