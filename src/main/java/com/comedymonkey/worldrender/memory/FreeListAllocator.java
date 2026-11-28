package com.comedymonkey.worldrender.memory;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Hands out ranges of a fixed-size space (a GPU buffer) and takes them back, merging neighbouring free ranges. Best
 * fit: the smallest free range that holds the request is used, which keeps large ranges whole for large requests.
 * <p>
 * Knows nothing about what the space is. Not thread-safe; its owner calls it from one thread.
 */
public final class FreeListAllocator {
	/** Returned by {@link #allocate} when no free range is large enough. */
	public static final long NO_SPACE = -1;

	private record Range(long offset, long size) {}

	private static final Comparator<Range> BY_SIZE_THEN_OFFSET =
		Comparator.comparingLong(Range::size).thenComparingLong(Range::offset);

	private final long capacity;
	/** Free ranges by offset, to find a freed range's neighbours. */
	private final TreeMap<Long, Range> freeByOffset = new TreeMap<>();
	/** The same free ranges by size, to find the best fit. */
	private final TreeSet<Range> freeBySize = new TreeSet<>(BY_SIZE_THEN_OFFSET);
	/** Size of each live allocation, by the offset handed out. */
	private final Map<Long, Long> allocated = new HashMap<>();
	private long usedBytes;

	public FreeListAllocator(long capacity) {
		if (capacity <= 0)
			throw new IllegalArgumentException("capacity must be positive: " + capacity);
		this.capacity = capacity;
		addFree(new Range(0, capacity));
	}

	/**
	 * A range of {@code size} bytes starting at a multiple of {@code alignment}.
	 *
	 * @return its offset, or {@link #NO_SPACE}
	 */
	public long allocate(long size, long alignment) {
		if (size <= 0)
			throw new IllegalArgumentException("size must be positive: " + size);
		if (alignment <= 0)
			throw new IllegalArgumentException("alignment must be positive: " + alignment);
		// the smallest free range that could hold it; larger ones are tried when alignment padding doesn't fit
		for (Range range : freeBySize.tailSet(new Range(Long.MIN_VALUE, size), true)) {
			long start = alignUp(range.offset, alignment);
			long end = start + size;
			if (end > range.offset + range.size)
				continue;
			removeFree(range);
			if (start > range.offset)
				addFree(new Range(range.offset, start - range.offset));
			if (end < range.offset + range.size)
				addFree(new Range(end, range.offset + range.size - end));
			allocated.put(start, size);
			usedBytes += size;
			return start;
		}
		return NO_SPACE;
	}

	/** Gives back the range that {@link #allocate} returned {@code offset} for. */
	public void free(long offset) {
		Long size = allocated.remove(offset);
		if (size == null)
			throw new IllegalArgumentException("nothing is allocated at offset " + offset);
		usedBytes -= size;
		long start = offset, end = offset + size;
		Map.Entry<Long, Range> before = freeByOffset.lowerEntry(start);
		if (before != null && before.getValue().offset + before.getValue().size == start) {
			start = before.getValue().offset;
			removeFree(before.getValue());
		}
		Range after = freeByOffset.get(end);
		if (after != null) {
			end = after.offset + after.size;
			removeFree(after);
		}
		addFree(new Range(start, end - start));
	}

	public long capacity() {
		return capacity;
	}

	public long usedBytes() {
		return usedBytes;
	}

	public long freeBytes() {
		return capacity - usedBytes;
	}

	public int allocationCount() {
		return allocated.size();
	}

	/** The largest single request that would succeed now (ignoring alignment). */
	public long largestFreeRange() {
		return freeBySize.isEmpty() ? 0 : freeBySize.last().size;
	}

	/**
	 * How broken up the free space is: 0 when it is one range (or there is none), approaching 1 as it splits into many
	 * small ranges.
	 */
	public double fragmentation() {
		long free = freeBytes();
		return free == 0 ? 0 : 1.0 - (double) largestFreeRange() / free;
	}

	public boolean isEmpty() {
		return allocated.isEmpty();
	}

	private void addFree(Range range) {
		freeByOffset.put(range.offset, range);
		freeBySize.add(range);
	}

	private void removeFree(Range range) {
		freeByOffset.remove(range.offset);
		freeBySize.remove(range);
	}

	private static long alignUp(long value, long alignment) {
		long remainder = value % alignment;
		return remainder == 0 ? value : value + alignment - remainder;
	}
}
