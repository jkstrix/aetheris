package com.comedymonkey.worldrender.diag;

import java.util.Arrays;

/**
 * The last few hundred frame times, to answer what a typical frame takes and how bad the slow ones are. The frame-pacing
 * target is stated in these terms (docs/architecture/09-performance-strategy.md, section 1).
 */
public final class FrameTimeHistogram {
	private final long[] nanos;
	private int next, count;

	public FrameTimeHistogram(int window) {
		if (window <= 0)
			throw new IllegalArgumentException("window must be positive: " + window);
		nanos = new long[window];
	}

	public void record(long frameNanos) {
		nanos[next] = frameNanos;
		next = (next + 1) % nanos.length;
		count = Math.min(count + 1, nanos.length);
	}

	public int count() {
		return count;
	}

	/**
	 * The frame time that {@code fraction} of recorded frames were at or under, in milliseconds: 0.5 is the median, 0.99
	 * the 99th percentile. 0 when nothing is recorded.
	 */
	public double percentileMillis(double fraction) {
		if (fraction < 0 || fraction > 1)
			throw new IllegalArgumentException("fraction must be 0..1: " + fraction);
		if (count == 0)
			return 0;
		long[] sorted = Arrays.copyOf(nanos, count);
		Arrays.sort(sorted);
		int index = (int) Math.ceil(fraction * count) - 1;
		return sorted[Math.max(0, Math.min(count - 1, index))] / 1.0e6;
	}

	public double worstMillis() {
		long worst = 0;
		for (int i = 0; i < count; i++)
			worst = Math.max(worst, nanos[i]);
		return worst / 1.0e6;
	}

	/** Frames per second at the median frame time. 0 when nothing is recorded. */
	public double medianFps() {
		double median = percentileMillis(0.5);
		return median <= 0 ? 0 : 1000.0 / median;
	}
}
