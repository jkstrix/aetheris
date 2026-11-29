package com.comedymonkey.worldrender.integration.far.capture;

import java.util.function.LongPredicate;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

/**
 * The chunks that have changed and are waiting to be captured again. Used from one thread (the one that owns the
 * chunks). Knows nothing of the game: a chunk is a number, time is a count of ticks.
 * <p>
 * A chunk is captured once it has been left alone for a little while, not on every change: someone building, a field
 * of crops growing or water flowing changes a chunk many times a second, and its light settles a moment after its
 * blocks. A chunk that never stops changing is captured anyway after a longer wait, so it cannot be put off for ever.
 */
public final class DirtyChunks {
	private final int quietTicks, longestTicks;
	/** Chunk to the ticks it was first and last changed at since it was last captured: first in the high half. */
	private final Long2LongOpenHashMap changed = new Long2LongOpenHashMap();

	/**
	 * @param quietTicks   how long a chunk must go unchanged before it is captured
	 * @param longestTicks how long a chunk that keeps changing waits at most
	 */
	public DirtyChunks(int quietTicks, int longestTicks) {
		this.quietTicks = quietTicks;
		this.longestTicks = longestTicks;
	}

	/** A chunk changed at this tick. Ticks are taken modulo 2^32, which is years. */
	public void mark(long chunk, long tick) {
		long now = tick & 0xFFFFFFFFL;
		long held = changed.getOrDefault(chunk, -1);
		changed.put(chunk, held == -1 ? now << 32 | now : held & 0xFFFFFFFF00000000L | now);
	}

	/** Forgets a chunk. */
	public boolean remove(long chunk) {
		if (!changed.containsKey(chunk))
			return false;
		changed.remove(chunk);
		return true;
	}

	public boolean contains(long chunk) {
		return changed.containsKey(chunk);
	}

	public int size() {
		return changed.size();
	}

	public void clear() {
		changed.clear();
	}

	/**
	 * Offers each chunk that is due at this tick to the taker, at most {@code max} of them. A chunk the taker accepts
	 * (returns true for) is forgotten. The first chunk it refuses ends the round with that chunk and the rest kept: the
	 * taker is full.
	 *
	 * @return how many were taken
	 */
	public int drain(long tick, int max, LongPredicate taker) {
		if (changed.isEmpty())
			return 0;
		long now = tick & 0xFFFFFFFFL;
		int taken = 0;
		ObjectIterator<Long2LongMap.Entry> all = changed.long2LongEntrySet().fastIterator();
		while (taken < max && all.hasNext()) {
			Long2LongMap.Entry entry = all.next();
			long first = entry.getLongValue() >>> 32, last = entry.getLongValue() & 0xFFFFFFFFL;
			// time that went backwards (another world's clock) makes a chunk due at once
			boolean due = now < last || now - last >= quietTicks || now - first >= longestTicks;
			if (!due)
				continue;
			if (!taker.test(entry.getLongKey()))
				break;
			all.remove();
			taken++;
		}
		return taken;
	}
}
