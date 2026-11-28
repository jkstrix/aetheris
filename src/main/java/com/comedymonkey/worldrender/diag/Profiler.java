package com.comedymonkey.worldrender.diag;

import java.util.ArrayList;
import java.util.List;

/**
 * Times named stretches of work on the CPU, frame by frame. A stretch is registered once ({@link #scope}) and then
 * timed with {@link #begin} and {@link #end}, which allocate nothing. A scope entered several times in a frame is
 * added up.
 * <p>
 * For one thread: the render thread's work is timed with one of these.
 */
public final class Profiler {
	/** How much of each new frame's time goes into the smoothed figure. */
	private static final double SMOOTHING = 0.1;

	private final List<String> names = new ArrayList<>();
	private long[] started = new long[8];
	private long[] thisFrame = new long[8];
	private long[] lastFrame = new long[8];
	private double[] smoothed = new double[8];

	/** Registers a scope, or finds it if it is already registered. */
	public int scope(String name) {
		int existing = names.indexOf(name);
		if (existing >= 0)
			return existing;
		names.add(name);
		if (names.size() > started.length) {
			int size = started.length * 2;
			started = java.util.Arrays.copyOf(started, size);
			thisFrame = java.util.Arrays.copyOf(thisFrame, size);
			lastFrame = java.util.Arrays.copyOf(lastFrame, size);
			smoothed = java.util.Arrays.copyOf(smoothed, size);
		}
		return names.size() - 1;
	}

	public void begin(int scope) {
		started[scope] = System.nanoTime();
	}

	public void end(int scope) {
		thisFrame[scope] += System.nanoTime() - started[scope];
	}

	/** Adds time measured elsewhere to a scope for this frame. */
	public void add(int scope, long nanos) {
		thisFrame[scope] += nanos;
	}

	/** Closes the frame: its totals become the "last frame" figures and feed the smoothed ones. */
	public void endFrame() {
		for (int i = 0; i < names.size(); i++) {
			lastFrame[i] = thisFrame[i];
			smoothed[i] += (thisFrame[i] - smoothed[i]) * SMOOTHING;
			thisFrame[i] = 0;
		}
	}

	public List<String> scopeNames() {
		return List.copyOf(names);
	}

	public double lastMillis(int scope) {
		return lastFrame[scope] / 1.0e6;
	}

	public double smoothedMillis(int scope) {
		return smoothed[scope] / 1.0e6;
	}
}
