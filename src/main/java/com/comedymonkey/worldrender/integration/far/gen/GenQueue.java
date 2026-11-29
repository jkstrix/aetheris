package com.comedymonkey.worldrender.integration.far.gen;

import java.util.ArrayList;
import java.util.List;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The chunks far terrain has been asked to make and has not started on: a set with a fixed capacity, handed out
 * nearest to a player first. Knows nothing of the game: a dimension is a small number, a chunk is two coordinates.
 * Safe from any thread.
 * <p>
 * Nearest means nearest to any of the dimension's centres (its players), measured in chunks along the longer axis,
 * and is worked out when chunks are handed out, so the order follows the players as they move. A chunk that is being
 * worked on is remembered until {@link #done}, so asking for it again in the meantime does nothing.
 * <p>
 * When the queue is full a request is refused. Requests that have fallen far behind every player are cleared out by
 * {@link #prune}, so a player who has flown on does not leave the queue full of places nobody is near.
 */
public final class GenQueue {
	private final int capacity;
	private final List<LongOpenHashSet> waiting = new ArrayList<>(), working = new ArrayList<>();
	private final List<long[]> centres = new ArrayList<>();
	private int size;

	public GenQueue(int capacity) {
		this.capacity = capacity;
	}

	/** A chunk's two coordinates as one number: x in the low half. */
	public static long pack(int x, int z) {
		return x & 0xFFFFFFFFL | (long) z << 32;
	}

	public static int x(long packed) {
		return (int) packed;
	}

	public static int z(long packed) {
		return (int) (packed >> 32);
	}

	private void room(int dimension) {
		while (waiting.size() <= dimension) {
			waiting.add(new LongOpenHashSet());
			working.add(new LongOpenHashSet());
			centres.add(new long[0]);
		}
	}

	/**
	 * Asks for a chunk.
	 *
	 * @return false if it was not added: the queue is full, or the chunk is already waiting or being worked on
	 */
	public synchronized boolean add(int dimension, int x, int z) {
		room(dimension);
		long chunk = pack(x, z);
		if (size >= capacity || working.get(dimension).contains(chunk) || !waiting.get(dimension).add(chunk))
			return false;
		size++;
		return true;
	}

	/** Where a dimension's players are, as packed chunks. Kept, not copied. */
	public synchronized void setCentres(int dimension, long[] chunks) {
		room(dimension);
		centres.set(dimension, chunks);
	}

	/** How many chunks are waiting. */
	public synchronized int size() {
		return size;
	}

	/** How many chunks have been handed out and are not {@link #done}. */
	public synchronized int working() {
		int count = 0;
		for (LongOpenHashSet set : working)
			count += set.size();
		return count;
	}

	/**
	 * Hands out the waiting chunks nearest to a player, nearest first, and marks them as being worked on.
	 *
	 * @param chunks     filled with the chunks, packed
	 * @param dimensions filled with each chunk's dimension
	 * @param most       how many to hand out at most; no more than the arrays hold
	 * @return how many were handed out
	 */
	public synchronized int poll(long[] chunks, int[] dimensions, int most) {
		int max = Math.min(most, Math.min(chunks.length, dimensions.length));
		if (max <= 0)
			return 0;
		int[] distances = new int[max];
		int count = 0;
		for (int dimension = 0; dimension < waiting.size(); dimension++) {
			long[] around = centres.get(dimension);
			for (LongIterator all = waiting.get(dimension).iterator(); all.hasNext();) {
				long chunk = all.nextLong();
				int distance = distance(chunk, around);
				if (count == max && distance >= distances[max - 1])
					continue;
				// kept in order as they are found: the arrays are short
				int at = count < max ? count++ : max - 1;
				while (at > 0 && distances[at - 1] > distance) {
					distances[at] = distances[at - 1];
					chunks[at] = chunks[at - 1];
					dimensions[at] = dimensions[at - 1];
					at--;
				}
				distances[at] = distance;
				chunks[at] = chunk;
				dimensions[at] = dimension;
			}
		}
		for (int i = 0; i < count; i++) {
			waiting.get(dimensions[i]).remove(chunks[i]);
			working.get(dimensions[i]).add(chunks[i]);
		}
		size -= count;
		return count;
	}

	/** A chunk that was handed out is finished with, made or not: it may be asked for again. */
	public synchronized void done(int dimension, long chunk) {
		if (dimension < working.size())
			working.get(dimension).remove(chunk);
	}

	/**
	 * Drops the waiting chunks that are further than this many chunks from every player of their dimension. A dimension
	 * with no players in it keeps its requests: they are handed out after everything that is near someone.
	 *
	 * @return how many were dropped
	 */
	public synchronized int prune(int furthest) {
		int dropped = 0;
		for (int dimension = 0; dimension < waiting.size(); dimension++) {
			long[] around = centres.get(dimension);
			if (around.length == 0)
				continue;
			for (LongIterator all = waiting.get(dimension).iterator(); all.hasNext();)
				if (distance(all.nextLong(), around) > furthest) {
					all.remove();
					dropped++;
				}
		}
		size -= dropped;
		return dropped;
	}

	/** Forgets every waiting chunk. */
	public synchronized void clear() {
		for (LongOpenHashSet set : waiting)
			set.clear();
		size = 0;
	}

	/** Chunks from the nearest centre along the longer axis; as far as can be if there are no centres. */
	static int distance(long chunk, long[] centres) {
		int x = x(chunk), z = z(chunk);
		long nearest = Integer.MAX_VALUE;
		for (long centre : centres)
			nearest = Math.min(nearest, Math.max(Math.abs((long) x - x(centre)), Math.abs((long) z - z(centre))));
		return (int) nearest;
	}
}
