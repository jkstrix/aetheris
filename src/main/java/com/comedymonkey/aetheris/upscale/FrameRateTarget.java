package com.comedymonkey.aetheris.upscale;

/**
 * The target frame rate (work list O8): the player names a frame rate, and the render scale is moved down a step when the
 * frames shown fall short of it, and back up a step when there is room for the step up to hold it. Only between the
 * render scales the upscaler in use offers, and never above the one the player chose: what the player set is the best
 * picture this gives, and nothing else of the picture is touched (the owner: no look changes for performance). The config's
 * render scale is not written; the scale chosen holds only while the target is set.
 * <p>
 * Each change of scale makes DLSS's feature again and starts the temporal upscaler's history afresh, so a change is made
 * only on a second's measure, and not again for a while after it: {@link #SETTLE_NANOS} before stepping down again,
 * {@link #RISE_NANOS} before stepping up. Stepping up waits until the rate measured, scaled by how many more pixels the step
 * up draws, would still reach the target with {@link #RISE_MARGIN} to spare; most of a frame's cost does not grow with the
 * pixels, so that guess falls short of what the step up really gives, and it does not swing back and forth.
 * <p>
 * Render thread only.
 */
public final class FrameRateTarget {
	/** How long the frame rate is measured over before a change is made. */
	static final long MEASURE_NANOS = 1_000_000_000L;
	/** How long after a change before the scale is stepped down again: DLSS's new feature and the history settle first. */
	static final long SETTLE_NANOS = 2_000_000_000L;
	/** How long after a change before the scale is stepped up. */
	static final long RISE_NANOS = 5_000_000_000L;
	/** How far below the target the rate may be before the scale is stepped down: 3%. */
	static final double FALL_MARGIN = 0.97;
	/** How far above the target the step up is guessed to land before it is taken: 5%. */
	static final double RISE_MARGIN = 1.05;
	/** A frame longer than this is a pause (a menu, a load), not a frame: the measure starts again after it. */
	static final long GAP_NANOS = 250_000_000L;

	/** The step chosen among the scales offered (0 the best, the player's own), and when it last changed. */
	private int step;
	private long changedAt = Long.MIN_VALUE;
	/** The measure under way: when it began, how many frames shown since, and when the last frame was. */
	private long measureFrom = Long.MIN_VALUE, lastFrame = Long.MIN_VALUE;
	private int frames;
	/** The rate the last whole measure came to, frames a second; 0 before the first. */
	private double measured;

	/**
	 * The render scale for this frame, called once a frame as the world's size is set.
	 *
	 * @param target       the frame rate wanted, frames a second; 0 for none, when the player's scale is given back
	 * @param scales       the render scales the upscaler in use offers, best first, in percent
	 * @param playerScale  the render scale the player chose, the best this gives
	 * @param shownPerReal how many frames are shown for each the game draws: 2 with frame generation in effect, 1 otherwise
	 * @param now          System.nanoTime
	 * @return the render scale, in percent
	 */
	public int scale(int target, int[] scales, int playerScale, int shownPerReal, long now) {
		int first = firstStep(scales, playerScale);
		if (target <= 0 || first < 0) {
			forget();
			return playerScale;
		}
		step = Math.max(step, first);
		step = Math.min(step, scales.length - 1);
		if (lastFrame != Long.MIN_VALUE && now - lastFrame > GAP_NANOS)
			measureFrom = Long.MIN_VALUE;
		lastFrame = now;
		if (measureFrom == Long.MIN_VALUE) {
			measureFrom = now;
			frames = 0;
			return scales[step];
		}
		frames += shownPerReal;
		if (now - measureFrom < MEASURE_NANOS)
			return scales[step];
		measured = frames * 1.0e9 / (now - measureFrom);
		measureFrom = now;
		frames = 0;
		long since = changedAt == Long.MIN_VALUE ? Long.MAX_VALUE : now - changedAt;
		if (measured < target * FALL_MARGIN && step < scales.length - 1 && since >= SETTLE_NANOS)
			change(step + 1, now);
		else if (step > first && since >= RISE_NANOS) {
			// (the rate guessed at the step up, as if every frame's cost went with the pixels drawn)
			double ratio = (double) scales[step] / scales[step - 1];
			if (measured * ratio * ratio >= target * RISE_MARGIN)
				change(step - 1, now);
		}
		return scales[step];
	}

	/** The rate the last whole measure came to, frames a second shown; 0 before the first, or with no target. */
	public double measured() {
		return measured;
	}

	private void change(int to, long now) {
		step = to;
		changedAt = now;
		measureFrom = Long.MIN_VALUE;
	}

	private void forget() {
		step = 0;
		changedAt = Long.MIN_VALUE;
		measureFrom = Long.MIN_VALUE;
		lastFrame = Long.MIN_VALUE;
		measured = 0;
	}

	/** The first step at or below the player's scale, or -1 when there are none. */
	static int firstStep(int[] scales, int playerScale) {
		for (int i = 0; i < scales.length; i++)
			if (scales[i] <= playerScale)
				return i;
		return -1;
	}
}
