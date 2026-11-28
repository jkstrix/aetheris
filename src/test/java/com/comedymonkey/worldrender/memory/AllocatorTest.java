package com.comedymonkey.worldrender.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class AllocatorTest {
	@Test
	void freeListHandsOutDisjointAlignedRanges() {
		FreeListAllocator a = new FreeListAllocator(1024);
		long first = a.allocate(100, 1), second = a.allocate(100, 64), third = a.allocate(10, 1);
		assertEquals(0, first);
		assertEquals(128, second, "the next multiple of 64 after the first range");
		// best fit: the 28-byte gap the alignment left is the smallest range that holds 10 bytes
		assertEquals(100, third);
		assertEquals(210, a.usedBytes());
		assertEquals(3, a.allocationCount());
	}

	@Test
	void freeListMergesNeighboursBackIntoOneRange() {
		FreeListAllocator a = new FreeListAllocator(300);
		long x = a.allocate(100, 1), y = a.allocate(100, 1), z = a.allocate(100, 1);
		assertEquals(FreeListAllocator.NO_SPACE, a.allocate(1, 1));
		a.free(x);
		a.free(z);
		assertEquals(100, a.largestFreeRange(), "two separate holes");
		assertEquals(0.5, a.fragmentation(), 1e-9);
		a.free(y);
		assertEquals(300, a.largestFreeRange(), "the middle joined both sides");
		assertEquals(0, a.fragmentation(), 1e-9);
		assertTrue(a.isEmpty());
		assertEquals(0, a.allocate(300, 1), "the whole space is one range again");
	}

	@Test
	void freeListRejectsFreeingWhatItNeverGave() {
		FreeListAllocator a = new FreeListAllocator(64);
		long x = a.allocate(16, 1);
		a.free(x);
		assertThrows(IllegalArgumentException.class, () -> a.free(x));
		assertThrows(IllegalArgumentException.class, () -> a.free(8));
	}

	/** Many random allocations and frees: live ranges never overlap, and freeing everything restores the whole space. */
	@Test
	void freeListSurvivesRandomUse() {
		FreeListAllocator a = new FreeListAllocator(1 << 20);
		Random random = new Random(42);
		List<long[]> live = new ArrayList<>();
		for (int step = 0; step < 20_000; step++) {
			if (live.isEmpty() || random.nextInt(100) < 55) {
				long size = 1 + random.nextInt(4096), alignment = 1L << random.nextInt(7);
				long offset = a.allocate(size, alignment);
				if (offset == FreeListAllocator.NO_SPACE)
					continue;
				assertEquals(0, offset % alignment);
				assertTrue(offset + size <= a.capacity());
				for (long[] other : live)
					assertTrue(offset + size <= other[0] || other[0] + other[1] <= offset, "ranges overlap");
				live.add(new long[] {offset, size});
			} else {
				a.free(live.remove(random.nextInt(live.size()))[0]);
			}
		}
		long used = live.stream().mapToLong(range -> range[1]).sum();
		assertEquals(used, a.usedBytes());
		live.forEach(range -> a.free(range[0]));
		assertTrue(a.isEmpty());
		assertEquals(a.capacity(), a.largestFreeRange());
	}

	@Test
	void ringReusesSpaceOnlyAfterItsFrameIsReleased() {
		RingAllocator ring = new RingAllocator(100);
		assertEquals(0, ring.allocate(60, 1));
		ring.sealFrame();
		// 40 bytes are left before the end, so 50 would have to go to the start, where frame 1 still is
		assertEquals(RingAllocator.NO_SPACE, ring.allocate(50, 1));
		assertEquals(60, ring.allocate(40, 1));
		ring.sealFrame();
		assertEquals(RingAllocator.NO_SPACE, ring.allocate(1, 1), "full");
		ring.releaseOldestFrame();
		assertEquals(0, ring.allocate(50, 1), "frame 1's space, now free");
		assertEquals(RingAllocator.NO_SPACE, ring.allocate(20, 1), "only 10 bytes are free until frame 2 is released");
		ring.releaseOldestFrame();
		assertEquals(50, ring.allocate(20, 1));
	}

	@Test
	void ringNeverSplitsAnAllocationAcrossTheEnd() {
		RingAllocator ring = new RingAllocator(100);
		assertEquals(0, ring.allocate(70, 1));
		ring.sealFrame();
		ring.releaseOldestFrame();
		// 30 bytes remain before the end: a 40-byte request skips them and starts again at 0
		assertEquals(0, ring.allocate(40, 1));
		assertEquals(70, ring.inUseBytes(), "the skipped 30 bytes count as used until this frame is released");
		ring.sealFrame();
		ring.releaseOldestFrame();
		assertEquals(0, ring.inUseBytes());
	}

	@Test
	void ringAlignsAndCountsFrames() {
		RingAllocator ring = new RingAllocator(256);
		assertEquals(0, ring.allocate(3, 16));
		assertEquals(16, ring.allocate(3, 16));
		ring.sealFrame();
		ring.sealFrame();
		assertEquals(2, ring.sealedFrameCount());
		ring.releaseOldestFrame();
		ring.releaseOldestFrame();
		assertThrows(IllegalStateException.class, ring::releaseOldestFrame);
		assertThrows(IllegalArgumentException.class, () -> ring.allocate(257, 1));
	}

	@Test
	void budgetCountsPerCategoryAndRemembersThePeak() {
		MemoryBudget budget = new MemoryBudget(1000);
		assertEquals(1000, budget.totalLimit());
		budget.onAllocate(MemoryCategory.MESH, 200);
		budget.onAllocate(MemoryCategory.MESH, 150);
		budget.onAllocate(MemoryCategory.SHADOW, 10);
		assertEquals(350, budget.used(MemoryCategory.MESH));
		assertTrue(budget.isOver(MemoryCategory.MESH), "mesh gets 300 of 1000");
		assertFalse(budget.isOver(MemoryCategory.SHADOW));
		budget.onFree(MemoryCategory.MESH, 200);
		assertFalse(budget.isOver(MemoryCategory.MESH));
		MemoryBudget.Usage mesh = budget.snapshot().get(MemoryCategory.MESH);
		assertEquals(150, mesh.usedBytes());
		assertEquals(350, mesh.peakBytes());
		assertEquals(1, mesh.allocations());
		assertEquals(160, budget.totalUsed());
		assertFalse(budget.isEmpty());
		budget.onFree(MemoryCategory.MESH, 150);
		budget.onFree(MemoryCategory.SHADOW, 10);
		assertTrue(budget.isEmpty());
		assertThrows(IllegalStateException.class, () -> budget.onFree(MemoryCategory.SHADOW, 1));
	}

	@Test
	void budgetSharesAddUpToOne() {
		double total = 0;
		for (MemoryCategory category : MemoryCategory.values())
			total += category.defaultShare();
		assertEquals(1.0, total, 1e-9);
	}
}
