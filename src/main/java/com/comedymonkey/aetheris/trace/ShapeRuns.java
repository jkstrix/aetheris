package com.comedymonkey.aetheris.trace;

import org.lwjgl.system.MemoryUtil;

/**
 * The block entities' quads parted in two for the tracer's two structures of them (RayScene.setBlockEntities; work list
 * INT-4): those in the runs the capture says were drawn otherwise lately, and the still ones, each in the order given.
 * Every quad goes to one of the two and none to both, so the two structures together hold the very quads one held. Kept
 * apart from RayScene so that it can be tested without a graphics card.
 */
final class ShapeRuns {
	private ShapeRuns() {}

	/**
	 * The runs to be kept apart, of those given: each held to the {@code quadCount} quads there are, those empty after
	 * that left out, and whole runs only, in order, as long as they fit in {@code room} quads; a run that does not fit
	 * stays with the still ones (as does any after it that would not fit either).
	 *
	 * @param runs  two numbers each, the first quad and how many, in order and not overlapping; null for none
	 * @param out   where they are written, two numbers each: room for twice {@code runCount}
	 * @return how many runs were written
	 */
	static int apart(int[] runs, int runCount, int quadCount, int room, int[] out) {
		int kept = 0, quads = 0, end = 0;
		for (int i = 0; runs != null && i < runCount; i++) {
			int first = Math.max(runs[i * 2], end), last = Math.min(runs[i * 2] + runs[i * 2 + 1], quadCount);
			if (last <= first || quads + last - first > room)
				continue;
			out[kept * 2] = first;
			out[kept * 2 + 1] = last - first;
			kept++;
			quads += last - first;
			end = last;
		}
		return kept;
	}

	/** How many quads the runs hold (as {@link #apart} wrote them). */
	static int quadsIn(int[] runs, int runCount) {
		int quads = 0;
		for (int i = 0; i < runCount; i++)
			quads += runs[i * 2 + 1];
		return quads;
	}

	/**
	 * Copies the quads of {@code from} (of {@code quadBytes} each, {@code quadCount} of them) that are in the runs
	 * ({@code inside}) or not in them to {@code to}, one after another in the order they are in.
	 *
	 * @param runs as {@link #apart} wrote them: in order, within the quads there are, not overlapping
	 * @return how many quads were copied
	 */
	static int gather(long from, int quadCount, int quadBytes, int[] runs, int runCount, boolean inside, long to) {
		int copied = 0, at = 0;
		for (int i = 0; i <= runCount; i++) {
			int first = i < runCount ? runs[i * 2] : quadCount, count = i < runCount ? runs[i * 2 + 1] : 0;
			// (the still quads before this run, then the run's own)
			int start = inside ? first : at, many = inside ? count : first - at;
			if (many > 0) {
				MemoryUtil.memCopy(from + (long) start * quadBytes, to + (long) copied * quadBytes, (long) many * quadBytes);
				copied += many;
			}
			at = first + count;
		}
		return copied;
	}

	/** Whether {@code bytes} bytes at {@code one} and at {@code other} are the same. */
	static boolean same(long one, long other, long bytes) {
		if (bytes <= 0)
			return true;
		return MemoryUtil.memByteBuffer(one, (int) bytes).mismatch(MemoryUtil.memByteBuffer(other, (int) bytes)) == -1;
	}
}
