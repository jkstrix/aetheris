package com.comedymonkey.aetheris.gfx.api;

/**
 * A row of places for readings of the GPU's own clock. {@link #stamp} asks the GPU to write, into one place, the time at
 * which it reaches that point in the work it has been given; the reading arrives a few frames later, and asking whether
 * it has never waits. One reading is a point, not a stretch, so readings can be taken in any order and inside one
 * another's stretches without clashing with anything else that times the GPU (OpenGL allows one elapsed-time query at
 * a time; the game's own F3 profile uses it).
 * <p>
 * A place written again before its reading was taken loses the earlier one. The difference between two readings is in
 * nanoseconds.
 */
public interface GpuTimestamps extends GpuResource {
	/** How many places there are. */
	int size();

	/** Asks the GPU for the time at which it reaches this point, into place {@code index}. */
	void stamp(int index);

	/** Whether the reading asked for last in place {@code index} has arrived. Never waits. */
	boolean ready(int index);

	/** The reading in place {@code index}, in nanoseconds of the GPU's clock. Only once {@link #ready}; otherwise it may wait. */
	long read(int index);
}
