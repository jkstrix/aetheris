package com.comedymonkey.worldrender.integration.far.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class GenQueueTest {
	private static List<String> poll(GenQueue queue, int most) {
		long[] chunks = new long[16];
		int[] dimensions = new int[16];
		int count = queue.poll(chunks, dimensions, most);
		List<String> out = new ArrayList<>();
		for (int i = 0; i < count; i++)
			out.add(dimensions[i] + ":" + GenQueue.x(chunks[i]) + "," + GenQueue.z(chunks[i]));
		return out;
	}

	@Test
	void packsNegativeCoordinates() {
		long packed = GenQueue.pack(-3, 70000);
		assertEquals(-3, GenQueue.x(packed));
		assertEquals(70000, GenQueue.z(packed));
		packed = GenQueue.pack(12, -1);
		assertEquals(12, GenQueue.x(packed));
		assertEquals(-1, GenQueue.z(packed));
	}

	@Test
	void handsOutNearestToAPlayerFirst() {
		GenQueue queue = new GenQueue(100);
		queue.setCentres(0, new long[] {GenQueue.pack(10, 10)});
		queue.add(0, 30, 10);
		queue.add(0, 11, 10);
		queue.add(0, 10, 14);
		queue.add(0, -50, 10);
		assertEquals(List.of("0:11,10", "0:10,14", "0:30,10"), poll(queue, 3));
		assertEquals(1, queue.size());
		assertEquals(List.of("0:-50,10"), poll(queue, 3));
		assertEquals(List.of(), poll(queue, 3));
	}

	@Test
	void nearestToAnyPlayerAndTheOrderFollowsThePlayers() {
		GenQueue queue = new GenQueue(100);
		queue.setCentres(0, new long[] {GenQueue.pack(0, 0), GenQueue.pack(100, 0)});
		queue.add(0, 50, 0);
		queue.add(0, 98, 0);
		queue.add(0, 5, 0);
		assertEquals(List.of("0:98,0"), poll(queue, 1));
		queue.setCentres(0, new long[] {GenQueue.pack(50, 0)});
		assertEquals(List.of("0:50,0", "0:5,0"), poll(queue, 5));
	}

	@Test
	void aDimensionWithNoPlayersComesLast() {
		GenQueue queue = new GenQueue(100);
		queue.setCentres(1, new long[] {GenQueue.pack(0, 0)});
		queue.add(0, 0, 0);
		queue.add(1, 500, 500);
		assertEquals(List.of("1:500,500", "0:0,0"), poll(queue, 5));
	}

	@Test
	void refusesWhenFullAndWhatIsAlreadyThere() {
		GenQueue queue = new GenQueue(2);
		assertTrue(queue.add(0, 1, 1));
		assertFalse(queue.add(0, 1, 1), "already waiting");
		assertTrue(queue.add(0, 2, 2));
		assertFalse(queue.add(0, 3, 3), "full");
		assertEquals(2, queue.size());
	}

	@Test
	void aChunkInWorkIsNotTakenAgainUntilItIsDone() {
		GenQueue queue = new GenQueue(10);
		queue.add(0, 1, 1);
		assertEquals(List.of("0:1,1"), poll(queue, 1));
		assertEquals(1, queue.working());
		assertFalse(queue.add(0, 1, 1));
		queue.done(0, GenQueue.pack(1, 1));
		assertEquals(0, queue.working());
		assertTrue(queue.add(0, 1, 1));
	}

	@Test
	void theSameChunkInTwoDimensionsIsTwoRequests() {
		GenQueue queue = new GenQueue(10);
		assertTrue(queue.add(0, 1, 1));
		assertTrue(queue.add(1, 1, 1));
		assertEquals(2, queue.size());
	}

	@Test
	void pruneDropsWhatIsFarFromEveryPlayer() {
		GenQueue queue = new GenQueue(100);
		queue.setCentres(0, new long[] {GenQueue.pack(0, 0), GenQueue.pack(1000, 0)});
		queue.add(0, 10, 0);
		queue.add(0, 990, 5);
		queue.add(0, 500, 0);
		// nobody is in dimension 1: its requests are kept
		queue.add(1, 500, 0);
		assertEquals(1, queue.prune(64));
		assertEquals(3, queue.size());
		assertEquals(List.of("0:10,0", "0:990,5", "1:500,0"), poll(queue, 5));
	}

	@Test
	void handsOutNoMoreThanAskedFor() {
		GenQueue queue = new GenQueue(100);
		for (int x = 0; x < 40; x++)
			queue.add(0, x, 0);
		queue.setCentres(0, new long[] {GenQueue.pack(0, 0)});
		assertEquals(List.of("0:0,0", "0:1,0", "0:2,0"), poll(queue, 3));
		assertEquals(List.of(), poll(queue, 0));
		assertEquals(16, poll(queue, 99).size());
		assertEquals(21, queue.size());
	}
}
