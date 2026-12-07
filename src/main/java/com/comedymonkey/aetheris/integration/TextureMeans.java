package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;

/**
 * The mean colour of any rectangle of a texture, found at once: what the ray tracer is told a quad of an entity or a
 * block entity looks like (ShapeWriter), the texture's colour over the part of it the quad shows. The texture is read
 * once (TextureLooks), made no larger than {@link #MOST_SIDE} texels a side by averaging, and kept as running sums (a
 * summed-area table) of its colour weighted by its alpha, and of its alpha: the sum over any rectangle is four lookups.
 * <p>
 * What it gives for a rectangle: the colour of what is there, the transparent texels left out (so the mean of a cut-out
 * leaf is green, not green and black), and how much of the rectangle is covered (the mean alpha), by which a quad that is
 * mostly holes can be left out. Knows nothing of the game: the texture is bytes.
 */
final class TextureMeans {
	/** No side of the table is longer than this: a texture larger is averaged down first. */
	static final int MOST_SIDE = 256;
	/**
	 * No side of the mask (which texels are covered, at the size the texture was read) is longer than this: a texture read
	 * larger has none, and its quads are kept or left out whole, as they always were.
	 */
	static final int MASK_MOST_SIDE = 2048;
	/** For a texture that cannot be read: a mid grey, covered all over. */
	static final TextureMeans NONE = flat(Math.round(0.6f * 255));
	/** For what is drawn with no texture at all: white, covered all over, so that the colour is the vertices' own. */
	static final TextureMeans WHITE = flat(255);

	private final int width, height;
	/** Which texels are covered (alpha at least half), a bit each, row by row; null for none. */
	private final long[] mask;
	private final int maskWidth, maskHeight;
	/** For each corner of the table's grid, (width + 1) by (height + 1): the sums of red, green and blue times alpha, and of alpha, of every texel above and to the left. */
	private final int[] sums;

	/** One texel of this grey, opaque. */
	private static TextureMeans flat(int grey) {
		int[] sums = new int[2 * 2 * 4];
		int[] corner = {grey, grey, grey, 255};
		System.arraycopy(corner, 0, sums, (1 * 2 + 1) * 4, 4);
		return new TextureMeans(1, 1, sums, null, 0, 0);
	}

	private TextureMeans(int width, int height, int[] sums, long[] mask, int maskWidth, int maskHeight) {
		this.width = width;
		this.height = height;
		this.sums = sums;
		this.mask = mask;
		this.maskWidth = maskWidth;
		this.maskHeight = maskHeight;
	}

	/**
	 * Made from a texture's texels: red, green, blue and alpha bytes, row by row from the first row (the top, where the
	 * texture's v is 0), {@code width} by {@code height} of them from the buffer's start.
	 */
	static TextureMeans of(ByteBuffer rgba, int width, int height) {
		if (width <= 0 || height <= 0)
			return NONE;
		// averaged down by a whole number of texels each way, as few as brings the larger side within the most
		int step = Math.max(1, (Math.max(width, height) + MOST_SIDE - 1) / MOST_SIDE);
		int cellsAcross = (width + step - 1) / step, cellsDown = (height + step - 1) / step;
		int[] sums = new int[(cellsAcross + 1) * (cellsDown + 1) * 4];
		long[] cell = new long[4];
		for (int y = 0; y < cellsDown; y++)
			for (int x = 0; x < cellsAcross; x++) {
				java.util.Arrays.fill(cell, 0);
				int count = 0;
				for (int dy = 0; dy < step && y * step + dy < height; dy++)
					for (int dx = 0; dx < step && x * step + dx < width; dx++) {
						int at = ((y * step + dy) * width + x * step + dx) * 4;
						int alpha = rgba.get(at + 3) & 255;
						// (weighted by alpha: a transparent texel has no colour to give)
						cell[0] += (rgba.get(at) & 255) * alpha;
						cell[1] += (rgba.get(at + 1) & 255) * alpha;
						cell[2] += (rgba.get(at + 2) & 255) * alpha;
						cell[3] += alpha;
						count++;
					}
				// The table's numbers are each cell's means: of colour times alpha over 255, and of alpha, each 0 to 255.
				// Summed over the most cells there are (256 by 256) that is under seventeen million, well within an int; colour
				// times alpha not divided back would not be.
				int base = ((y + 1) * (cellsAcross + 1) + x + 1) * 4, left = base - 4, above = base - (cellsAcross + 1) * 4, both = above - 4;
				for (int c = 0; c < 4; c++) {
					int mean = (int) (c < 3 ? (cell[c] / 255 + count / 2) / count : (cell[c] + count / 2) / count);
					sums[base + c] = mean + sums[left + c] + sums[above + c] - sums[both + c];
				}
			}
		// which texels are covered, at the size read: so that a quad partly holes can be given as the parts of it that are
		// not (ShapeWriter), an item's outline rather than a square
		long[] mask = null;
		if (width <= MASK_MOST_SIDE && height <= MASK_MOST_SIDE) {
			mask = new long[(width * height + 63) / 64];
			for (int i = 0; i < width * height; i++)
				if ((rgba.get(i * 4 + 3) & 255) >= 128)
					mask[i >> 6] |= 1L << (i & 63);
		}
		return new TextureMeans(cellsAcross, cellsDown, sums, mask, width, height);
	}

	/** The same means, knowing nothing of which texels are covered: its quads are given whole (for the tests). */
	TextureMeans withoutMask() {
		return new TextureMeans(width, height, sums, null, 0, 0);
	}

	/** Whether it knows which of its texels are covered ({@link #covered}). */
	boolean masked() {
		return mask != null;
	}

	/** How many texels across and down the mask has: the texture's size as read. */
	int maskWidth() {
		return maskWidth;
	}

	int maskHeight() {
		return maskHeight;
	}

	/** Whether a texel is covered (its alpha at least half), by its place in the mask; not, outside it. */
	boolean covered(int x, int y) {
		if (x < 0 || y < 0 || x >= maskWidth || y >= maskHeight)
			return false;
		int i = y * maskWidth + x;
		return (mask[i >> 6] >>> (i & 63) & 1) != 0;
	}

	/**
	 * The mean over the rectangle between two places on the texture (u and v from 0 to 1, either way round; at least one
	 * texel of the table is taken): {@code out} is given the colour of what covers it (0 to 1 each, a mid grey where
	 * nothing does) and, fourth, how much of it is covered (0 to 1).
	 */
	void mean(float u0, float v0, float u1, float v1, float[] out) {
		// (asked once for every quad of every capture: nothing is made here)
		long across = span(u0, u1, width), down = span(v0, v1, height);
		int x0 = (int) (across >>> 32), x1 = (int) across, y0 = (int) (down >>> 32), y1 = (int) down;
		int row = width + 1, a = (y0 * row + x0) * 4, b = (y0 * row + x1) * 4, c = (y1 * row + x0) * 4, d = (y1 * row + x1) * 4;
		float alpha = sums[d + 3] - sums[b + 3] - sums[c + 3] + sums[a + 3];
		if (alpha <= 0) {
			out[0] = out[1] = out[2] = 0.6f;
			out[3] = 0;
			return;
		}
		// (colour times alpha over 255, summed, over alpha summed: the colour, 0 to 1)
		for (int i = 0; i < 3; i++)
			out[i] = Math.min((sums[d + i] - sums[b + i] - sums[c + i] + sums[a + i]) / alpha, 1f);
		out[3] = Math.min(alpha / ((x1 - x0) * (y1 - y0) * 255f), 1f);
	}

	/**
	 * The cells from one place to another along a side of {@code size} cells, at least one and none outside: the first in
	 * the high half of the number, one past the last in the low half.
	 */
	private static long span(float from, float to, int size) {
		float low = Math.min(from, to), high = Math.max(from, to);
		if (Float.isNaN(low) || Float.isNaN(high))
			return size & 0xFFFFFFFFL;
		int first = (int) Math.floor(Math.max(0f, Math.min(1f, low)) * size), last = (int) Math.ceil(Math.max(0f, Math.min(1f, high)) * size);
		first = Math.min(first, size - 1);
		last = Math.min(Math.max(last, first + 1), size);
		return (long) first << 32 | last & 0xFFFFFFFFL;
	}
}
