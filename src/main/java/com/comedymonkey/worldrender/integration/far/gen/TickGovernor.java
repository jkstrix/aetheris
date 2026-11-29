package com.comedymonkey.worldrender.integration.far.gen;

/**
 * Decides how many chunks far terrain may have the server generating at once, from how long the server's ticks are
 * taking. Knows nothing of the game; told the length of each tick as it ends.
 * <p>
 * The server must keep twenty ticks a second, which is fifty milliseconds a tick, and the players' own chunks come
 * first. Generating a chunk costs the server's main thread a little at each of its steps and its worker threads a
 * lot, and how much depends on the machine and the mods, so the number is found by trying: while ticks are short and
 * every slot allowed is in use, one more is allowed, every {@link #STEP_TICKS} ticks; when ticks grow long the number
 * is halved and nothing new is started until they are short again. One slow tick (an autosave) only holds things for
 * that tick: it is the running average that halves.
 */
public final class TickGovernor {
	/** Ticks between changes to the number allowed. */
	public static final int STEP_TICKS = 20;
	/** The running average tick, as a share of the tick's full length, under which more is allowed and over which less is. */
	public static final double GROW_BELOW = 0.4, SHRINK_ABOVE = 0.85;

	private final int most;
	private final double fullTickMillis;
	private int limit;
	private double average;
	private double last;
	private int sinceStep;
	/** Ticks still to pass, after one that overran, before anything new may be started. */
	private int holdOff;
	public static final int HOLD_OFF_TICKS = 40;

	/**
	 * @param most           the most chunks ever generating at once
	 * @param fullTickMillis how long a tick may take: 50 at twenty ticks a second
	 */
	public TickGovernor(int most, double fullTickMillis) {
		this.most = Math.max(1, most);
		this.fullTickMillis = fullTickMillis;
		this.limit = Math.min(2, this.most);
	}

	/**
	 * A tick has ended.
	 *
	 * @param tookMillis how long the tick's work took
	 * @param inWork     how many chunks far terrain has generating now
	 */
	public void tick(double tookMillis, int inWork) {
		last = tookMillis;
		// A tick that overran is followed by a pause in which nothing new is started. Without it the limit hovered at
		// whatever kept the server just behind: each overrun stopped new work for one tick only, and the next tick, short
		// again, started more. (Measured in a real world: the server sat two to three seconds behind for as long as
		// generation ran.)
		if (tookMillis > fullTickMillis)
			holdOff = HOLD_OFF_TICKS;
		else if (holdOff > 0)
			holdOff--;
		// one very long tick counts as no more than two full ones, so that it cannot stand for a second of slow ticks
		average += (Math.min(tookMillis, 2 * fullTickMillis) - average) * 0.1;
		sinceStep++;
		if (sinceStep < STEP_TICKS)
			return;
		if (average > SHRINK_ABOVE * fullTickMillis) {
			limit = Math.max(1, limit / 2);
			sinceStep = 0;
		} else if (average < GROW_BELOW * fullTickMillis && inWork >= limit && limit < most) {
			limit++;
			sinceStep = 0;
		}
	}

	/** Whether the server is too busy for anything new to be started this tick. */
	public boolean behind() {
		return average > SHRINK_ABOVE * fullTickMillis || last > fullTickMillis || holdOff > 0;
	}

	/** How many chunks may be generating at once now; 0 while the server is behind. */
	public int allowed() {
		return behind() ? 0 : limit;
	}

	/** The number that would be allowed if the server were not behind. */
	public int limit() {
		return limit;
	}

	public double averageMillis() {
		return average;
	}
}
