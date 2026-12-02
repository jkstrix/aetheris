package com.comedymonkey.aetheris.gfx.vk;

import java.util.Arrays;

/**
 * Whether an acceleration structure may be refitted this frame (built in update mode from itself, review RT-A2) or must
 * be built in full: kept apart from the building so that the rule can be tested without a graphics card.
 * <p>
 * A refit keeps the tree of the last full build and only works its boxes out again round where everything is now. That
 * is always correct, whatever has moved: the boxes are worked out anew from what each slot holds, so a ray meets exactly
 * what a full build would have it meet. What a refit cannot follow is a change of what is where: an instance or a
 * triangle given to another thing keeps its place in a tree built round the first, and the boxes round it grow. So a
 * structure may be refitted only while each of its slots holds what it held at the last full build, which the caller
 * says by a layout (numbers that change whenever any slot is given to something else: how many there are, and counts of
 * changes to what is where), and Vulkan allows an update only over the same number of instances or triangles, which the
 * layout holds too. Even then the tree grows slowly worse as things move apart from where it was built round, so it is
 * built in full every {@link #fullEvery} frames whatever happens.
 * <p>
 * Called on one thread only, the tracer's.
 */
final class Refits {
	private final boolean on;
	private final int fullEvery;
	/** The layout at the last full build, and whether there has been one since the last {@link #forget}. */
	private long[] built = new long[0];
	private boolean known;
	/** How many refits since the last full build. */
	private int since;
	/** How many full builds and refits there have been since {@link #takeCounts} was last asked. */
	private int builds, refits;

	/**
	 * @param on        whether refitting is allowed at all (off: every build is in full, as before RT-A2)
	 * @param fullEvery how many frames in a row may be refits before a full build, at the most
	 */
	Refits(boolean on, int fullEvery) {
		this.on = on;
		this.fullEvery = fullEvery;
	}

	boolean on() {
		return on;
	}

	/**
	 * Whether this frame's build may be a refit of the last, given what is where now; and counted as one or as a full
	 * build. A structure with nothing in it is always built in full.
	 *
	 * @param layout numbers that say what is in which slot, as {@link Refits} says; the first {@code length} are read
	 */
	boolean mayRefit(long[] layout, int length) {
		boolean same = on && known && length > 0 && since + 1 < fullEvery && Arrays.equals(built, 0, built.length, layout, 0, length);
		if (same) {
			since++;
			refits++;
			return true;
		}
		built = Arrays.copyOf(layout, length);
		known = true;
		since = 0;
		builds++;
		return false;
	}

	/** The structure no longer holds what the last build put in it: the next build is in full. */
	void forget() {
		known = false;
	}

	/** {full builds, refits} since this was last asked, and from now on counted again from nothing. */
	int[] takeCounts() {
		int[] counts = {builds, refits};
		builds = refits = 0;
		return counts;
	}
}
