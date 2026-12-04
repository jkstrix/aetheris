package com.comedymonkey.aetheris.present;

/**
 * When to show the real frame after the generated one, and what the frames shown come to, on plain values
 * (docs/phases/12-frame-generation.md, "The pacing"). The frame generation guide's section 7: "Present the generated
 * frame as soon as EvaluateFeature completes. Present the retained rendered frame at the correct time to achieve equal
 * time intervals between frames." With one frame made between each two drawn, equal intervals means the real frame half
 * the time between drawn frames after the generated one: the drawn frames come every T, so the generated one is shown
 * at a + T/2 before the next arrives at a + T.
 * <p>
 * T is the time between frames handed over, smoothed over the last few dozen. A gap of more than {@link #GAP_NANOS} (a
 * pause, a load, the window minimised) is not taken into it. The real frame is never held back more than
 * {@link #MOST_HELD_NANOS} after the generated one, however slowly frames are drawn: past that the smoothness is not
 * worth the delay.
 * <p>
 * It also counts, per second, the frames handed over (drawn), the frames shown (presented: generated and real), the
 * generated frames among them, and how long real frames were held back between being handed over and being presented,
 * which is the delay frame generation adds as far as the CPU can tell (the time the presentation engine then takes to
 * show a frame is not in it, and was there without frame generation too).
 * <p>
 * Thread-safe: the render thread hands frames over, the presenting thread shows them.
 */
final class FramePacing {
	/** How long a pause between two frames handed over is taken as a gap, not as the pace. */
	static final long GAP_NANOS = 250_000_000L;
	/** The longest a real frame is held back after the generated one. */
	static final long MOST_HELD_NANOS = 50_000_000L;
	/** How quickly the smoothed interval follows a change: about the last 20 frames. */
	private static final double SMOOTHING = 0.05;
	private static final long SECOND = 1_000_000_000L;

	private double interval;
	private long lastHandOver = Long.MIN_VALUE;
	private long windowStart = Long.MIN_VALUE;
	private int drawn, shown, generated;
	private double drawnRate, shownRate, generatedRate;
	private double heldBack = Double.NaN;

	/** A drawn frame was handed over to be shown, at {@code now} (nanoseconds, System.nanoTime). */
	synchronized void handedOver(long now) {
		if (lastHandOver != Long.MIN_VALUE) {
			long since = now - lastHandOver;
			if (since > 0 && since < GAP_NANOS)
				interval = interval == 0 ? since : interval + (since - interval) * SMOOTHING;
		}
		lastHandOver = now;
		roll(now);
		drawn++;
	}

	/**
	 * When the real frame is to be shown, given when the generated frame before it was: half the interval after it, never
	 * more than {@link #MOST_HELD_NANOS}; at once while the pace is not known yet.
	 */
	synchronized long realAt(long generatedShownAt) {
		return generatedShownAt + Math.min(Math.round(interval / 2), MOST_HELD_NANOS);
	}

	/** A frame was presented at {@code now}. */
	synchronized void shown(long now, boolean wasGenerated) {
		// (and for the frame time graph, every frame shown: generated ones count in its frame rate)
		com.comedymonkey.aetheris.diag.FrameTimeGraph.SHOWN.presented(now, wasGenerated);
		roll(now);
		shown++;
		if (wasGenerated)
			generated++;
	}

	/** A real frame handed over at {@code handedOver} was presented at {@code now}. */
	synchronized void realShown(long now, long handedOver) {
		double held = now - handedOver;
		heldBack = Double.isNaN(heldBack) ? held : heldBack + (held - heldBack) * SMOOTHING;
	}

	/** Each whole second the counts become the rates and start again. */
	private void roll(long now) {
		if (windowStart == Long.MIN_VALUE) {
			windowStart = now;
			return;
		}
		long elapsed = now - windowStart;
		if (elapsed < SECOND)
			return;
		double seconds = elapsed / (double) SECOND;
		drawnRate = drawn / seconds;
		shownRate = shown / seconds;
		generatedRate = generated / seconds;
		drawn = shown = generated = 0;
		windowStart = now;
	}

	/** The smoothed time between frames handed over, in milliseconds; 0 before two have been. */
	synchronized double intervalMillis() {
		return interval / 1.0e6;
	}

	/** Frames handed over in the last whole second, per second. */
	synchronized double drawnPerSecond() {
		return drawnRate;
	}

	/** Frames presented, generated and real, per second. */
	synchronized double shownPerSecond() {
		return shownRate;
	}

	/** Generated frames presented per second. */
	synchronized double generatedPerSecond() {
		return generatedRate;
	}

	/** How long real frames were held back between being handed over and presented, smoothed, in milliseconds; NaN before one was. */
	synchronized double heldBackMillis() {
		return heldBack / 1.0e6;
	}
}
