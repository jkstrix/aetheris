package com.comedymonkey.aetheris.diag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTimer;

/**
 * Times the stages of a pass, each on the CPU and on the GPU, so that a slow frame can be traced to the stage that is
 * slow (docs/architecture/09-performance-strategy.md, section 11). CPU time is how long the calls took to issue; GPU
 * time is how long the GPU took to get from the stage's start to its end, which arrives a few frames later.
 * <p>
 * Figures are smoothed over recent frames. For one thread.
 */
public final class StageTimings implements AutoCloseable {
	private static final double SMOOTHING = 0.05;
	private boolean wanted = true, wantedNext = true;

	private final String[] names;
	private final GpuTimer[] timers;
	private final long[] started, cpuThisFrame;
	private final double[] cpuMillis, gpuMillis;
	/** Each stage as a part of the whole frame (WholeFrame), which it is entered as while it is timed. */
	private final int[] parts;

	public StageTimings(GfxDevice device, String... names) {
		this.names = names;
		timers = new GpuTimer[names.length];
		for (int i = 0; i < names.length; i++)
			timers[i] = device.createTimer(names[i]);
		started = new long[names.length];
		cpuThisFrame = new long[names.length];
		cpuMillis = new double[names.length];
		gpuMillis = new double[names.length];
		parts = new int[names.length];
		for (int i = 0; i < names.length; i++)
			parts[i] = WholeFrame.PARTS.define("engine stage: " + names[i], FrameLedger.Kind.ENGINE);
	}

	/**
	 * Whether anyone is looking at the figures. Timing is not free (each stage is two queries of the GPU, and each frame
	 * polls every one for an answer), so with the overlay hidden and no report being written nothing is timed. Takes
	 * effect at the next frame's start, so that a stage begun is always ended.
	 */
	public void setWanted(boolean wanted) {
		wantedNext = wanted;
	}

	public void begin(int stage) {
		if (!wanted)
			return;
		WholeFrame.enter(parts[stage]);
		timers[stage].begin();
		started[stage] = System.nanoTime();
	}

	public void end(int stage) {
		if (!wanted)
			return;
		cpuThisFrame[stage] += System.nanoTime() - started[stage];
		timers[stage].end();
		WholeFrame.leave(parts[stage]);
	}

	/** A frame is over: its CPU times are taken into the smoothed figures, with whatever GPU times have come back. */
	public void endFrame() {
		if (!wanted) {
			wanted = wantedNext;
			return;
		}
		for (int i = 0; i < names.length; i++) {
			cpuMillis[i] += (cpuThisFrame[i] / 1.0e6 - cpuMillis[i]) * SMOOTHING;
			cpuThisFrame[i] = 0;
			OptionalLong gpu;
			while ((gpu = timers[i].poll()).isPresent())
				gpuMillis[i] += (gpu.getAsLong() / 1.0e6 - gpuMillis[i]) * SMOOTHING;
		}
		wanted = wantedNext;
	}

	public double cpuMillis(int stage) {
		return cpuMillis[stage];
	}

	public double gpuMillis(int stage) {
		return gpuMillis[stage];
	}

	/** Each stage as "name CPU / GPU" in milliseconds, and their totals. */
	public List<String> lines() {
		List<String> lines = new ArrayList<>();
		double cpuTotal = 0, gpuTotal = 0;
		StringBuilder line = new StringBuilder();
		for (int i = 0; i < names.length; i++) {
			cpuTotal += cpuMillis[i];
			gpuTotal += gpuMillis[i];
			if (line.length() > 0)
				line.append(", ");
			line.append(String.format(Locale.ROOT, "%s %.3f / %.3f", names[i], cpuMillis[i], gpuMillis[i]));
			if (line.length() > 90) {
				lines.add(line.toString());
				line.setLength(0);
			}
		}
		if (line.length() > 0)
			lines.add(line.toString());
		lines.add(0, String.format(Locale.ROOT, "terrain stages, ms CPU / GPU: total %.3f / %.3f", cpuTotal, gpuTotal));
		return lines;
	}

	@Override
	public void close() {
		for (GpuTimer timer : timers)
			timer.close();
	}
}
