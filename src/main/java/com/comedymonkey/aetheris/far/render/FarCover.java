package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * The cover's bits: which chunks the game's own terrain is drawn for, a bit a chunk over 128 chunks by 128, wrapping
 * round (FarTerrainRenderer.cover). The renderer asks them many times a frame (whether a patch is wholly under the game's
 * terrain, partly under it, along which lines its curtains are cut), and a profile of fast flight found those questions,
 * asked a bit at a time of a direct buffer, the largest part of far terrain's time on the render thread. So the bits are
 * kept here in plain arrays, row by row and, the same bits again, column by column, and a run of chunks along a row or a
 * column is asked a word (32 chunks) at a time. The answers are those the bits give one at a time.
 */
final class FarCover {
	/** Chunks across and down. */
	static final int CHUNKS = 128;
	private static final int WORDS = CHUNKS / 32;

	/** Row by row: chunk (x, z) is bit x & 31 of word (z & 127) * 4 + (x & 127) / 32. The layout the shaders read. */
	private final int[] rows = new int[CHUNKS * WORDS];
	/** Column by column: the same bits, chunk (x, z) as bit z & 31 of word (x & 127) * 4 + (z & 127) / 32. */
	private final int[] columns = new int[CHUNKS * WORDS];

	boolean covered(int chunkX, int chunkZ) {
		return (rows[word(chunkZ, chunkX)] >>> (chunkX & 31) & 1) != 0;
	}

	private static int word(int line, int at) {
		return (line & CHUNKS - 1) * WORDS + ((at & CHUNKS - 1) >> 5);
	}

	/** Sets a chunk's bit (on or off); whether that changed it. */
	boolean set(int chunkX, int chunkZ, boolean on) {
		if (covered(chunkX, chunkZ) == on)
			return false;
		rows[word(chunkZ, chunkX)] ^= 1 << (chunkX & 31);
		columns[word(chunkX, chunkZ)] ^= 1 << (chunkZ & 31);
		return true;
	}

	void clear() {
		Arrays.fill(rows, 0);
		Arrays.fill(columns, 0);
	}

	/** Whether these bits are the same as another's. */
	boolean same(FarCover other) {
		return Arrays.equals(rows, other.rows);
	}

	void copyFrom(FarCover other) {
		System.arraycopy(other.rows, 0, rows, 0, rows.length);
		System.arraycopy(other.columns, 0, columns, 0, columns.length);
	}

	/** Writes the bits as the shaders read them (native order, row by row) at the start of a buffer of 2,048 bytes. */
	void write(ByteBuffer into) {
		into.asIntBuffer().put(0, rows);
	}

	/** Whether every chunk of a row from x {@code from} to {@code to} is covered (true for none). */
	boolean allInRow(long chunkZ, long from, long to) {
		return test(rows, chunkZ, from, to, true);
	}

	/** Whether any chunk of a row from x {@code from} to {@code to} is covered. */
	boolean anyInRow(long chunkZ, long from, long to) {
		return test(rows, chunkZ, from, to, false);
	}

	private static boolean test(int[] bits, long line, long from, long to, boolean all) {
		int base = (int) (line & CHUNKS - 1) * WORDS;
		for (long at = from; at <= to;) {
			int bit = (int) (at & CHUNKS - 1), shift = bit & 31, n = (int) Math.min(32 - shift, to - at + 1);
			int mask = (n == 32 ? -1 : (1 << n) - 1) << shift, word = bits[base + (bit >> 5)] & mask;
			if (all ? word != mask : word != 0)
				return !all;
			at += n;
		}
		return all;
	}

	/**
	 * Whether, somewhere from {@code from} to {@code to} along a line, a chunk on one line is not covered and the chunk
	 * beside it on another is: along x in the rows {@code mine} and {@code theirs} (z), or with {@code alongZ} along z in
	 * those columns (x).
	 */
	boolean cut(boolean alongZ, long mine, long theirs, long from, long to) {
		int[] bits = alongZ ? columns : rows;
		int mineBase = (int) (mine & CHUNKS - 1) * WORDS, theirBase = (int) (theirs & CHUNKS - 1) * WORDS;
		for (long at = from; at <= to;) {
			int bit = (int) (at & CHUNKS - 1), shift = bit & 31, n = (int) Math.min(32 - shift, to - at + 1);
			int mask = (n == 32 ? -1 : (1 << n) - 1) << shift;
			if ((~bits[mineBase + (bit >> 5)] & bits[theirBase + (bit >> 5)] & mask) != 0)
				return true;
			at += n;
		}
		return false;
	}
}
