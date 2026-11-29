package com.comedymonkey.worldrender.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class DirtyChunksTest {
	private static List<Long> drain(DirtyChunks dirty, long tick, int max) {
		List<Long> taken = new ArrayList<>();
		dirty.drain(tick, max, chunk -> taken.add(chunk));
		return taken;
	}

	@Test
	void aChunkIsDueOnceItHasBeenQuiet() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		dirty.mark(7, 100);
		assertEquals(List.of(), drain(dirty, 119, 10));
		assertEquals(List.of(7L), drain(dirty, 120, 10));
		assertEquals(0, dirty.size());
	}

	@Test
	void aChangeStartsTheWaitAgain() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		dirty.mark(7, 100);
		dirty.mark(7, 115);
		assertEquals(List.of(), drain(dirty, 130, 10));
		assertEquals(List.of(7L), drain(dirty, 135, 10));
	}

	@Test
	void aChunkThatKeepsChangingIsTakenAnyway() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		for (int tick = 100; tick < 400; tick += 5) {
			dirty.mark(7, tick);
			List<Long> taken = drain(dirty, tick, 10);
			if (tick < 300) {
				assertEquals(List.of(), taken, "at " + tick);
			} else {
				assertEquals(List.of(7L), taken, "at " + tick);
				return;
			}
		}
	}

	@Test
	void noMoreThanTheMostAskedForInOneRound() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		for (long chunk = 0; chunk < 10; chunk++)
			dirty.mark(chunk, 0);
		assertEquals(4, drain(dirty, 50, 4).size());
		assertEquals(6, dirty.size());
		assertEquals(6, drain(dirty, 50, 100).size());
	}

	@Test
	void aRefusalEndsTheRoundAndKeepsTheChunk() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		for (long chunk = 0; chunk < 10; chunk++)
			dirty.mark(chunk, 0);
		int[] offered = new int[1];
		int taken = dirty.drain(50, 100, chunk -> ++offered[0] <= 3);
		assertEquals(3, taken);
		assertEquals(4, offered[0]);
		assertEquals(7, dirty.size());
	}

	@Test
	void removedChunksAreForgotten() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		dirty.mark(7, 0);
		assertTrue(dirty.contains(7));
		assertTrue(dirty.remove(7));
		assertFalse(dirty.remove(7));
		assertEquals(List.of(), drain(dirty, 500, 10));
	}

	@Test
	void aClockThatWentBackwardsMakesEverythingDue() {
		DirtyChunks dirty = new DirtyChunks(20, 200);
		dirty.mark(7, 1000);
		assertEquals(List.of(7L), drain(dirty, 5, 10));
	}
}
