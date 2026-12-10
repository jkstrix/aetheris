package com.comedymonkey.aetheris.trace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/**
 * The block entities parted in two for the tracer's two structures of them (ShapeRuns; work list INT-4): every quad given
 * goes to exactly one of the two, each in the order given, so that the two together hold the very quads one held; the
 * runs kept apart are held to the quads there are and to the room of the structure that takes them, whole runs only.
 */
class ShapeRunsTest {
	private static final int QUAD = 48;

	@Test
	void runsAreHeldToTheQuadsThereAreAndToTheRoomWholeRunsOnly() {
		int[] out = new int[16];
		// (one past the end cut to it, one wholly past it left out)
		int kept = ShapeRuns.apart(new int[] {2, 3, 8, 5, 20, 4}, 3, 10, 100, out);
		assertEquals(2, kept);
		assertArrayEquals(new int[] {2, 3, 8, 2}, Arrays.copyOf(out, kept * 2));
		// (the room: the second run does not fit and stays still; the third does)
		kept = ShapeRuns.apart(new int[] {0, 4, 10, 8, 30, 2}, 3, 100, 7, out);
		assertArrayEquals(new int[] {0, 4, 30, 2}, Arrays.copyOf(out, kept * 2));
		assertEquals(6, ShapeRuns.quadsIn(out, kept));
		// (none given, empty runs, and none at all)
		assertEquals(0, ShapeRuns.apart(null, 4, 10, 100, out));
		assertEquals(0, ShapeRuns.apart(new int[] {3, 0, 5, 0}, 2, 10, 100, out));
		assertEquals(0, ShapeRuns.apart(new int[] {3, 2}, 1, 0, 100, out));
	}

	@Test
	void everyQuadGoesToOneOfTheTwoInTheOrderGiven() {
		Random random = new Random(7);
		long from = MemoryUtil.nmemAlloc(200L * QUAD), inside = MemoryUtil.nmemAlloc(200L * QUAD), outside = MemoryUtil.nmemAlloc(200L * QUAD);
		try {
			for (int i = 0; i < 200 * QUAD / 4; i++)
				MemoryUtil.memPutInt(from + i * 4L, i);
			for (int trial = 0; trial < 200; trial++) {
				int quads = random.nextInt(200);
				int[] runs = new int[40];
				int count = 0, at = 0;
				while (count < 20 && at < quads + 5) {
					at += random.nextInt(6);
					int many = random.nextInt(8);
					runs[count * 2] = at;
					runs[count * 2 + 1] = many;
					count++;
					at += many;
				}
				int[] apart = new int[40];
				int kept = ShapeRuns.apart(runs, count, quads, 1 + random.nextInt(60), apart);
				int in = ShapeRuns.gather(from, quads, QUAD, apart, kept, true, inside);
				int out = ShapeRuns.gather(from, quads, QUAD, apart, kept, false, outside);
				assertEquals(quads, in + out, "every quad in one of the two");
				assertEquals(ShapeRuns.quadsIn(apart, kept), in);
				// (every word given is its own number, so a quad is told by its bytes: walk the quads in order and find each in
				// the one it belongs to, next in that one's order)
				boolean[] isInside = new boolean[quads];
				for (int r = 0; r < kept; r++)
					for (int q = apart[r * 2]; q < apart[r * 2] + apart[r * 2 + 1]; q++)
						isInside[q] = true;
				int nextIn = 0, nextOut = 0;
				for (int q = 0; q < quads; q++) {
					long to = isInside[q] ? inside + (long) nextIn++ * QUAD : outside + (long) nextOut++ * QUAD;
					assertTrue(ShapeRuns.same(from + (long) q * QUAD, to, QUAD), "quad " + q + " where it belongs, in order");
				}
			}
		} finally {
			MemoryUtil.nmemFree(from);
			MemoryUtil.nmemFree(inside);
			MemoryUtil.nmemFree(outside);
		}
	}

	@Test
	void sameComparesBytes() {
		long one = MemoryUtil.nmemCalloc(1, 96), other = MemoryUtil.nmemCalloc(1, 96);
		try {
			assertTrue(ShapeRuns.same(one, other, 96));
			assertTrue(ShapeRuns.same(one, other, 0));
			MemoryUtil.memPutByte(other + 95, (byte) 1);
			assertFalse(ShapeRuns.same(one, other, 96));
			assertTrue(ShapeRuns.same(one, other, 95));
		} finally {
			MemoryUtil.nmemFree(one);
			MemoryUtil.nmemFree(other);
		}
	}
}
