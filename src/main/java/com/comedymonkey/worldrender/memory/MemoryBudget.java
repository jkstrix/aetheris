package com.comedymonkey.worldrender.memory;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Counts GPU memory in use per {@link MemoryCategory} against a limit for each. The device reports every allocation and
 * release here; owners of a category ask {@link #isOver} and shed load when it is.
 * <p>
 * Safe to call from any thread. The counts are what the engine asked the driver for, not what the driver really uses.
 */
public final class MemoryBudget {
	private static final MemoryCategory[] CATEGORIES = MemoryCategory.values();

	private final long[] limits = new long[CATEGORIES.length];
	private long totalLimit;
	private final AtomicLongArray used = new AtomicLongArray(CATEGORIES.length);
	private final AtomicLongArray peak = new AtomicLongArray(CATEGORIES.length);
	private final AtomicLongArray count = new AtomicLongArray(CATEGORIES.length);

	/** A budget of {@code totalBytes}, split between the categories by their default shares. */
	public MemoryBudget(long totalBytes) {
		resize(totalBytes);
	}

	/** Changes the total, split by the default shares. What is already allocated stays counted. */
	public void resize(long totalBytes) {
		if (totalBytes <= 0)
			throw new IllegalArgumentException("total budget must be positive: " + totalBytes);
		totalLimit = totalBytes;
		for (MemoryCategory category : CATEGORIES)
			limits[category.ordinal()] = (long) (totalBytes * category.defaultShare());
	}

	public void onAllocate(MemoryCategory category, long bytes) {
		if (bytes < 0)
			throw new IllegalArgumentException("negative allocation: " + bytes);
		int i = category.ordinal();
		long now = used.addAndGet(i, bytes);
		count.incrementAndGet(i);
		peak.accumulateAndGet(i, now, Math::max);
	}

	public void onFree(MemoryCategory category, long bytes) {
		int i = category.ordinal();
		long now = used.addAndGet(i, -bytes);
		count.decrementAndGet(i);
		if (now < 0)
			throw new IllegalStateException(category + " freed more than it allocated (" + now + " bytes)");
	}

	public long used(MemoryCategory category) {
		return used.get(category.ordinal());
	}

	public long limit(MemoryCategory category) {
		return limits[category.ordinal()];
	}

	public boolean isOver(MemoryCategory category) {
		return used(category) > limit(category);
	}

	public long totalUsed() {
		long total = 0;
		for (int i = 0; i < CATEGORIES.length; i++)
			total += used.get(i);
		return total;
	}

	public long totalLimit() {
		return totalLimit;
	}

	/** True when nothing is allocated in any category: what a shut-down engine must leave behind. */
	public boolean isEmpty() {
		for (int i = 0; i < CATEGORIES.length; i++)
			if (used.get(i) != 0 || count.get(i) != 0)
				return false;
		return true;
	}

	public Map<MemoryCategory, Usage> snapshot() {
		Map<MemoryCategory, Usage> out = new EnumMap<>(MemoryCategory.class);
		for (MemoryCategory category : CATEGORIES) {
			int i = category.ordinal();
			out.put(category, new Usage(used.get(i), limits[i], peak.get(i), count.get(i)));
		}
		return out;
	}

	/** One category's figures at a moment: bytes in use, its limit, the most it has used, and live allocations. */
	public record Usage(long usedBytes, long limitBytes, long peakBytes, long allocations) {}
}
