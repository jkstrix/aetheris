package com.comedymonkey.aetheris.trace;

import java.util.Arrays;

import org.lwjgl.system.MemoryUtil;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * A set of shapes' quads put in order by the cell of the world each is in (RayScene.Shapes, shapeCells; the plan of
 * 2026-12-09 in docs/analysis, section 4 item 3), so that each cell's quads lie together and can be a structure of their
 * own: told by the first corner of each quad, cells of 16 blocks, larger only where there would be more than
 * {@link #MOST_CELLS} of them. The quads of a cell keep the order they were given in, and the cells are in the order of
 * their keys, so the same quads given give the same order. Every quad is in one cell. Kept apart from RayScene so that it
 * can be tested without a graphics card.
 */
final class ShapeCells {
	/** The bytes of a quad's corners as the shapes are given: four corners of three floats. */
	static final int QUAD_BYTES = 48;
	/** A cell's side, as a power of two of blocks: 16. */
	static final int CELL_SHIFT = 4;
	/** The most cells a set is put in: past it the cells are made twice as large, and again, until they are no more. */
	static final int MOST_CELLS = 2048;
	/** The largest cells, as a power of two of blocks. */
	static final int LARGEST_SHIFT = 15;
	/**
	 * The key of the one cell that holds every quad, where no size of cell gives few enough (shift 0, which no size of
	 * cell has).
	 */
	static final long ONE_CELL = 0;

	/** This bucketing's cells, in the order of their keys: each one's key, its first quad and how many it has. */
	long[] keys = new long[64];
	int[] firsts = new int[64], quads = new int[64];
	int cells;
	/** How large the cells are, as a power of two of blocks; 0 for one cell that holds every quad. */
	int shift = CELL_SHIFT;
	/** Runs of quads as given that go together to one place in the cells' order, three numbers each: from, to and how many. */
	int[] moves = new int[96];
	int moveCount;
	/** How many quads there are. */
	int quadCount;

	private long[] quadKeys = new long[256];
	private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
	private int[] fill = new int[64];

	/**
	 * Puts these quads in order by their cells: {@code quadCount} of them at {@code corners}, as the shapes are given
	 * (relative to the place they are anchored at, which a cell's place is counted from).
	 */
	void bucket(long corners, int quadCount) {
		bucket(corners, quadCount, MOST_CELLS);
	}

	/**
	 * As bucket, in no more than {@code mostCells} cells: where no size of cell up to the largest gives so few, or where
	 * there is to be one, every quad is in one cell (ONE_CELL), in the order given.
	 */
	void bucket(long corners, int quadCount, int mostCells) {
		this.quadCount = quadCount;
		if (quadKeys.length < quadCount)
			quadKeys = new long[Math.max(quadCount, quadKeys.length * 2)];
		boolean fit = false;
		if (mostCells > 1)
			for (shift = CELL_SHIFT; shift <= LARGEST_SHIFT && !fit; shift++)
				fit = keysFit(corners, quadCount, mostCells);
		if (fit)
			shift--;
		else {
			shift = 0;
			index.clear();
			if (quadCount > 0)
				index.put(ONE_CELL, 0);
			Arrays.fill(quadKeys, 0, quadCount, ONE_CELL);
		}
		// the cells in the order of their keys, each one's first quad, and where each quad goes
		cells = index.size();
		if (keys.length < cells) {
			keys = new long[Math.max(cells, keys.length * 2)];
			firsts = new int[keys.length];
			quads = new int[keys.length];
			fill = new int[keys.length];
		}
		int at = 0;
		for (long key : index.keySet())
			keys[at++] = key;
		Arrays.sort(keys, 0, cells);
		for (int cell = 0; cell < cells; cell++) {
			index.put(keys[cell], cell);
			quads[cell] = 0;
		}
		for (int q = 0; q < quadCount; q++)
			quads[index.get(quadKeys[q])]++;
		for (int cell = 0, first = 0; cell < cells; cell++) {
			firsts[cell] = first;
			fill[cell] = first;
			first += quads[cell];
		}
		moveCount = 0;
		int runFrom = 0, runCell = -1;
		for (int q = 0; q <= quadCount; q++) {
			int cell = q < quadCount ? (q > 0 && quadKeys[q] == quadKeys[q - 1] ? runCell : index.get(quadKeys[q])) : -1;
			if (cell == runCell)
				continue;
			if (runCell >= 0) {
				move(runFrom, fill[runCell], q - runFrom);
				fill[runCell] += q - runFrom;
			}
			runFrom = q;
			runCell = cell;
		}
	}

	/** Works out each quad's key at this size of cell: whether there are no more cells than {@code mostCells} (index then holds them). */
	private boolean keysFit(long corners, int quadCount, int mostCells) {
		index.clear();
		long before = 0;
		for (int q = 0; q < quadCount; q++) {
			long at = corners + (long) q * QUAD_BYTES;
			long key = key(MemoryUtil.memGetFloat(at), MemoryUtil.memGetFloat(at + 4), MemoryUtil.memGetFloat(at + 8), shift);
			quadKeys[q] = key;
			if (q > 0 && key == before)
				continue;
			before = key;
			if (!index.containsKey(key)) {
				index.put(key, 0);
				if (index.size() > mostCells)
					return false;
			}
		}
		return true;
	}

	/** The key of the cell a place is in, at cells of {@code 1 << shift} blocks: the size, then the cell's place, 20 bits each. */
	static long key(float x, float y, float z, int shift) {
		long cx = (int) Math.floor(x) >> shift, cy = (int) Math.floor(y) >> shift, cz = (int) Math.floor(z) >> shift;
		return (long) shift << 60 | (cx & 0xFFFFF) << 40 | (cy & 0xFFFFF) << 20 | cz & 0xFFFFF;
	}

	private void move(int from, int to, int count) {
		if (moveCount * 3 == moves.length)
			moves = Arrays.copyOf(moves, moves.length * 2);
		moves[moveCount * 3] = from;
		moves[moveCount * 3 + 1] = to;
		moves[moveCount * 3 + 2] = count;
		moveCount++;
	}

	/** Copies the quads, {@code quadBytes} each, from the order they were given in at {@code from} to the cells' order at {@code to}. */
	void gather(long from, long to, int quadBytes) {
		for (int i = 0; i < moveCount; i++)
			MemoryUtil.memCopy(from + (long) moves[i * 3] * quadBytes, to + (long) moves[i * 3 + 1] * quadBytes, (long) moves[i * 3 + 2] * quadBytes);
	}
}
