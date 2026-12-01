package com.comedymonkey.aetheris.diag;

import java.util.Arrays;
import java.util.Locale;

/**
 * One measured run of a fixed number of frames, for comparing the engine before and after a change: every frame's time
 * kept whole (not a window), the render thread's own CPU time, and the whole frame's GPU time as the ledger gives it.
 * <p>
 * "1% low" is the frame rate of the slowest one frame in a hundred taken together (1000 over their mean time), not the
 * 99th percentile, which is given beside it as a time.
 */
public final class BenchRun {
	private final String name;
	private final long[] frameNanos, cpuNanos;
	private final boolean farSettled;
	private final double farSettleSeconds;
	private int count;
	private double gpuSum;
	private int gpuSamples;

	public BenchRun(String name, int frames) {
		this(name, frames, true, 0);
	}

	public BenchRun(String name, int frames, boolean farSettled, double farSettleSeconds) {
		if (frames <= 0)
			throw new IllegalArgumentException("frames must be positive: " + frames);
		this.name = name;
		this.farSettled = farSettled;
		this.farSettleSeconds = farSettleSeconds;
		frameNanos = new long[frames];
		cpuNanos = new long[frames];
	}

	public String name() {
		return name;
	}

	/**
	 * @param frame the frame's time, from one frame's end to the next's
	 * @param cpu   the render thread's CPU time over the same span; negative when the JVM cannot measure it
	 */
	public void frame(long frame, long cpu) {
		if (count == frameNanos.length)
			return;
		frameNanos[count] = frame;
		cpuNanos[count] = cpu;
		count++;
	}

	/** A reading of the GPU's time a frame, in milliseconds, over some frames of the run; NaN or 0 for none. */
	public void gpuMillis(double millis) {
		if (Double.isNaN(millis) || millis <= 0)
			return;
		gpuSum += millis;
		gpuSamples++;
	}

	public boolean done() {
		return count == frameNanos.length;
	}

	public int frames() {
		return count;
	}

	public double averageFps() {
		long total = 0;
		for (int i = 0; i < count; i++)
			total += frameNanos[i];
		return total == 0 ? 0 : count * 1.0e9 / total;
	}

	/** 1000 over the mean time of the slowest hundredth of the frames (at least one frame). */
	public double onePercentLowFps() {
		if (count == 0)
			return 0;
		long[] sorted = Arrays.copyOf(frameNanos, count);
		Arrays.sort(sorted);
		int slowest = Math.max(1, count / 100);
		long total = 0;
		for (int i = count - slowest; i < count; i++)
			total += sorted[i];
		return total == 0 ? 0 : slowest * 1.0e9 / total;
	}

	/** The frame time that {@code fraction} of the frames were at or under, in milliseconds. */
	public double percentileMillis(double fraction) {
		if (count == 0)
			return 0;
		long[] sorted = Arrays.copyOf(frameNanos, count);
		Arrays.sort(sorted);
		int index = (int) Math.ceil(fraction * count) - 1;
		return sorted[Math.max(0, Math.min(count - 1, index))] / 1.0e6;
	}

	/** The render thread's mean CPU time a frame, in milliseconds; NaN when it could not be measured. */
	public double cpuMillis() {
		long total = 0;
		for (int i = 0; i < count; i++) {
			if (cpuNanos[i] < 0)
				return Double.NaN;
			total += cpuNanos[i];
		}
		return count == 0 ? Double.NaN : total / 1.0e6 / count;
	}

	/** The mean of the GPU readings given; NaN for none. */
	public double gpuMillis() {
		return gpuSamples == 0 ? Double.NaN : gpuSum / gpuSamples;
	}

	/** The results in one line of name=value pairs, for a script to read out of the log. */
	public String line(long heapBytes) {
		return String.format(Locale.ROOT, "bench=%s frames=%d avgFps=%.2f low1Fps=%.2f p99Ms=%.3f medianMs=%.3f cpuMs=%.3f gpuMs=%.3f heapMb=%d settled=%s farSettleSec=%.2f worstMs=%.3f", name,
			count, averageFps(), onePercentLowFps(), percentileMillis(0.99), percentileMillis(0.5), cpuMillis(), gpuMillis(), heapBytes >> 20,
			farSettled ? 1 : 0, farSettleSeconds, percentileMillis(1.0));
	}
}
