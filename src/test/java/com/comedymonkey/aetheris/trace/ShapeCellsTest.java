package com.comedymonkey.aetheris.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

/**
 * A set of shapes put in order by cells for structures of their own (ShapeCells; the plan of 2026-12-09, section 4 item 3):
 * every quad is in exactly one cell, the one its first corner is in; each cell's quads lie together in the order they were
 * given; the cells are in the order of their keys, so the same quads give the same order; and past the most cells the
 * cells are made larger, never a quad left out.
 */
class ShapeCellsTest {
	private static final int QUAD = ShapeCells.QUAD_BYTES;

	/** Writes quad {@code q}: its first corner at the place given, the rest a little off it, and its number in the last float. */
	private static void quad(long corners, int q, float x, float y, float z) {
		long at = corners + (long) q * QUAD;
		for (int corner = 0; corner < 4; corner++) {
			MemoryUtil.memPutFloat(at + corner * 12L, x + corner * 0.25f);
			MemoryUtil.memPutFloat(at + corner * 12L + 4, y + (corner == 2 ? 0.5f : 0));
			MemoryUtil.memPutFloat(at + corner * 12L + 8, z - corner * 0.25f);
		}
		MemoryUtil.memPutFloat(at + 44, q);
	}

	private static int number(long corners, int q) {
		return (int) MemoryUtil.memGetFloat(corners + (long) q * QUAD + 44);
	}

	@Test
	void everyQuadIsInTheCellItsFirstCornerIsInAndCellsKeepTheOrderGiven() {
		Random random = new Random(3);
		int count = 3000;
		long given = MemoryUtil.nmemAlloc((long) count * QUAD), ordered = MemoryUtil.nmemAlloc((long) count * QUAD);
		try {
			// creatures of a few quads each, scattered over the ball and some across the cells' edges (at -0.1, 15.9, 16)
			int q = 0;
			while (q < count) {
				float x = random.nextInt(8) == 0 ? 16 * random.nextInt(-6, 6) - 0.1f : random.nextFloat() * 400 - 200;
				float y = random.nextFloat() * 100 - 50, z = random.nextFloat() * 400 - 200;
				for (int part = 0; part < 6 && q < count; part++)
					quad(given, q++, x, y + part * 0.1f, z);
			}
			ShapeCells cells = new ShapeCells();
			cells.bucket(given, count);
			cells.gather(given, ordered, QUAD);
			assertEquals(ShapeCells.CELL_SHIFT, cells.shift, "cells of 16 blocks");
			boolean[] seen = new boolean[count];
			int total = 0;
			for (int cell = 0; cell < cells.cells; cell++) {
				assertTrue(cell == 0 || cells.keys[cell - 1] < cells.keys[cell], "the cells in the order of their keys");
				assertEquals(total, cells.firsts[cell], "the cells one after another");
				int previous = -1;
				for (int i = cells.firsts[cell]; i < cells.firsts[cell] + cells.quads[cell]; i++) {
					int number = number(ordered, i);
					assertTrue(number > previous, "in the order given within a cell");
					previous = number;
					assertTrue(!seen[number], "no quad twice");
					seen[number] = true;
					long at = given + (long) number * QUAD;
					assertEquals(cells.keys[cell], ShapeCells.key(MemoryUtil.memGetFloat(at), MemoryUtil.memGetFloat(at + 4), MemoryUtil.memGetFloat(at + 8), cells.shift),
						"in its first corner's cell");
					// (the very bytes)
					assertTrue(ShapeRuns.same(at, ordered + (long) i * QUAD, QUAD));
				}
				total += cells.quads[cell];
			}
			assertEquals(count, total, "every quad in a cell");
			// the same quads again: the same order
			ShapeCells again = new ShapeCells();
			again.bucket(given, count);
			assertEquals(cells.cells, again.cells);
			for (int cell = 0; cell < cells.cells; cell++) {
				assertEquals(cells.keys[cell], again.keys[cell]);
				assertEquals(cells.quads[cell], again.quads[cell]);
			}
		} finally {
			MemoryUtil.nmemFree(given);
			MemoryUtil.nmemFree(ordered);
		}
	}

	@Test
	void pastTheMostCellsTheyAreMadeLargerAndNoQuadIsLeftOut() {
		int count = ShapeCells.MOST_CELLS * 3;
		long given = MemoryUtil.nmemAlloc((long) count * QUAD), ordered = MemoryUtil.nmemAlloc((long) count * QUAD);
		try {
			// a quad in every other cell of 16 blocks, more of them than the most cells
			for (int q = 0; q < count; q++)
				quad(given, q, (q % 80) * 32 - 1280, (q / 80 % 8) * 32, (q / 640) * 32);
			ShapeCells cells = new ShapeCells();
			cells.bucket(given, count);
			cells.gather(given, ordered, QUAD);
			assertTrue(cells.shift > ShapeCells.CELL_SHIFT && cells.cells <= ShapeCells.MOST_CELLS, cells.cells + " cells at " + cells.shift);
			int total = 0;
			for (int cell = 0; cell < cells.cells; cell++)
				total += cells.quads[cell];
			assertEquals(count, total);
			// (and the bucketing of none is none)
			cells.bucket(given, 0);
			assertEquals(0, cells.cells);
			assertEquals(0, cells.moveCount);
		} finally {
			MemoryUtil.nmemFree(given);
			MemoryUtil.nmemFree(ordered);
		}
	}

	@Test
	void aCellsStructureHasRoomForItsQuadsAndIsMadeAgainOnlyWhenTheyOutgrowItOrShrinkFarBelow() {
		int most = 60_000;
		for (int quads = 1; quads <= most; quads += 37) {
			int room = RayScene.pieceRoom(quads, most);
			assertTrue(room >= quads && room <= most, quads + " quads in room for " + room);
			assertTrue(room == most || Integer.bitCount(room) == 1, "a power of two or the most: " + room);
			assertTrue(!RayScene.pieceRemade(room, quads, most), "the room made for them fits them");
		}
		assertEquals(64, RayScene.pieceRoom(1, most));
		assertEquals(64, RayScene.pieceRoom(64, most));
		assertEquals(128, RayScene.pieceRoom(65, most));
		assertEquals(most, RayScene.pieceRoom(40_000, most));
		assertEquals(16_384, RayScene.pieceRoom(16_384, 16_384));
		// (a cell that grows past its room is made again; one that shrinks to a quarter is not, below that it is)
		assertTrue(RayScene.pieceRemade(128, 129, most));
		assertTrue(!RayScene.pieceRemade(512, 100, most));
		assertTrue(RayScene.pieceRemade(1024, 100, most));
		assertTrue(!RayScene.pieceRemade(256, 1, most));
	}

	@Test
	void theSetsShareTheRoomTheTopLevelHasSpareAndAreNeverLessThanOneCellEach() {
		assertEquals(ShapeCells.MOST_CELLS, RayScene.cellRoom(60_000, 4));
		assertEquals(250, RayScene.cellRoom(1_000, 4));
		assertEquals(1, RayScene.cellRoom(5, 4));
		assertEquals(1, RayScene.cellRoom(0, 3));
		assertEquals(1, RayScene.cellRoom(-500, 3));
		// (the sets' cells never take more than what is spare, where that is one each or more)
		for (int spare = 3; spare < 20_000; spare += 13)
			assertTrue(3 * RayScene.cellRoom(spare, 3) <= spare, "within " + spare);
	}

	@Test
	void withRoomForOneCellEveryQuadIsInItInTheOrderGiven() {
		int count = 500;
		long given = MemoryUtil.nmemAlloc((long) count * QUAD), ordered = MemoryUtil.nmemAlloc((long) count * QUAD);
		try {
			// quads on both sides of every axis, so that even the largest cells are several
			Random random = new Random(5);
			for (int q = 0; q < count; q++)
				quad(given, q, random.nextFloat() * 400 - 200, random.nextFloat() * 400 - 200, random.nextFloat() * 400 - 200);
			ShapeCells cells = new ShapeCells();
			for (int most : new int[] {1, 4}) {
				cells.bucket(given, count, most);
				cells.gather(given, ordered, QUAD);
				assertEquals(1, cells.cells, "one cell with room for " + most);
				assertEquals(0, cells.shift);
				assertEquals(ShapeCells.ONE_CELL, cells.keys[0]);
				assertEquals(count, cells.quads[0]);
				assertTrue(ShapeRuns.same(given, ordered, (long) count * QUAD), "the very bytes in the very order");
			}
			// with room for a few hundred: no more than that, at cells larger than 16 blocks
			cells.bucket(given, count, 300);
			assertTrue(cells.cells <= 300 && cells.shift > ShapeCells.CELL_SHIFT, cells.cells + " cells at " + cells.shift);
			// and none in one cell is none
			cells.bucket(given, 0, 1);
			assertEquals(0, cells.cells);
		} finally {
			MemoryUtil.nmemFree(given);
			MemoryUtil.nmemFree(ordered);
		}
	}
}
