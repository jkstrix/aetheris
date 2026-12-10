package com.comedymonkey.aetheris.trace;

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
 * A structure may also be kept as it is, not built at all (docs/analysis/2026-12-09-extra-fps-same-picture.md, section 4
 * item 1), on a frame it would be refitted and everything it is built from is what its last build or refit was given:
 * the caller says that by its inputs (numbers that change whenever anything the build reads changes). A refit of the
 * same inputs would work out the same boxes round the same tree; keeping it leaves that very structure. A kept frame
 * counts as a refit towards the next full build, so the full builds come on the frames they came on before.
 * <p>
 * Called on one thread only, the tracer's.
 */
final class Refits {
	/** What this frame's build is to be: in full, a refit of the last, or none (the structure kept as it is). */
	static final int FULL = 0, REFIT = 1, KEEP = 2;

	private final boolean on, keeps;
	private final int fullEvery;
	/** The layout at the last full build, and whether there has been one since the last {@link #forget}. */
	private long[] built = new long[0];
	private boolean known;
	/** The inputs the last full build or refit was given (the first inputsLength), and whether they are known. */
	private long[] inputs = new long[0];
	private int inputsLength;
	private boolean inputsKnown;
	/** How many refits (and frames kept) since the last full build. */
	private int since;
	/** How many full builds, refits and frames kept there have been since they were last asked for. */
	private int builds, refits, kept;

	/**
	 * @param on        whether refitting is allowed at all (off: every build is in full, as before RT-A2)
	 * @param fullEvery how many frames in a row may be refits before a full build, at the most
	 */
	Refits(boolean on, int fullEvery) {
		this(on, fullEvery, false);
	}

	/**
	 * @param keeps whether a frame that would be a refit of the same inputs may keep the structure as it is (see
	 *              {@link #decide}); only where refitting is on
	 */
	Refits(boolean on, int fullEvery, boolean keeps) {
		this.on = on;
		this.fullEvery = fullEvery;
		this.keeps = keeps;
	}

	boolean on() {
		return on;
	}

	/** Whether a frame may keep the structure as it is (see {@link #decide}). */
	boolean keeps() {
		return on && keeps;
	}

	/**
	 * Whether this frame's build may be a refit of the last, given what is where now; and counted as one or as a full
	 * build. A structure with nothing in it is always built in full.
	 *
	 * @param layout numbers that say what is in which slot, as {@link Refits} says; the first {@code length} are read
	 */
	boolean mayRefit(long[] layout, int length) {
		return decide(layout, length, null, 0) == REFIT;
	}

	/**
	 * What this frame's build is to be, given what is where now and what the build would read; and counted as such. In
	 * full when a refit may not be (see {@link #mayRefit}). Otherwise kept when keeping is allowed and the inputs are
	 * those the last full build or refit was given, and a refit when they are not.
	 *
	 * @param layout       numbers that say what is in which slot; the first {@code length} are read
	 * @param given        numbers that change whenever anything the build reads changes (null for not known: never kept);
	 *                     the first {@code givenLength} are read
	 * @return {@link #FULL}, {@link #REFIT} or {@link #KEEP}
	 */
	int decide(long[] layout, int length, long[] given, int givenLength) {
		boolean same = on && known && length > 0 && since + 1 < fullEvery && Arrays.equals(built, 0, built.length, layout, 0, length);
		if (!same) {
			built = Arrays.copyOf(layout, length);
			known = true;
			since = 0;
			builds++;
			remember(given, givenLength);
			return FULL;
		}
		since++;
		if (keeps && given != null && inputsKnown && Arrays.equals(inputs, 0, inputsLength, given, 0, givenLength)) {
			kept++;
			return KEEP;
		}
		refits++;
		remember(given, givenLength);
		return REFIT;
	}

	/** The inputs this frame's build is given, as the next frame's are compared with. */
	private void remember(long[] given, int length) {
		inputsKnown = given != null;
		if (given == null)
			return;
		if (inputs.length < length)
			inputs = new long[Math.max(length, inputs.length * 2)];
		System.arraycopy(given, 0, inputs, 0, length);
		inputsLength = length;
	}

	/** The structure no longer holds what the last build put in it: the next build is in full. */
	void forget() {
		known = false;
		inputsKnown = false;
	}

	/** {full builds, refits} since this was last asked, and from now on counted again from nothing. */
	int[] takeCounts() {
		int[] counts = {builds, refits};
		builds = refits = 0;
		return counts;
	}

	/** How many frames kept the structure as it was since this was last asked, and from now on counted again from nothing. */
	int takeKept() {
		int counted = kept;
		kept = 0;
		return counted;
	}
}
