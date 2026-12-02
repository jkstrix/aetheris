package com.comedymonkey.aetheris.integration.far.server;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The tiles of one dimension as the bytes last sent, kept so that the second player to ask for a tile costs neither a
 * read of the store nor an encoding: players stand near each other and ask for the same far terrain. Bounded by bytes;
 * the tile least recently sent goes first.
 * <p>
 * A cached tile is dropped the moment the store says it changed. An encoding that was under way when the change came
 * must not then put the old bytes back, so every change moves a counter on, and bytes are only taken in from a reader
 * that saw the counter where it still is.
 */
public final class EncodedTileCache {
	/**
	 * One tile's bytes with the kind and stamp they were made from, for answering "unchanged" without decoding, and its
	 * palette, for telling a client what the entries stand for (review FS1).
	 */
	public record Entry(byte[] bytes, byte kind, long stamp, long[] palette) {}

	private final long capacity;
	private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>(256, 0.75f, true);
	private long held;
	private long changes;
	private long hits, misses;

	public EncodedTileCache(long capacityBytes) {
		this.capacity = capacityBytes;
	}

	public synchronized Entry get(long key) {
		Entry entry = capacity > 0 ? entries.get(key) : null;
		if (entry != null)
			hits++;
		else
			misses++;
		return entry;
	}

	/** To be read before the store is asked; given back to {@link #put}. */
	public synchronized long changes() {
		return changes;
	}

	/** Keeps bytes made from a tile read when {@link #changes} gave {@code seenChanges}, unless anything changed since. */
	public synchronized void put(long key, Entry entry, long seenChanges) {
		if (seenChanges != changes || entry.bytes().length > capacity)
			return;
		Entry before = entries.put(key, entry);
		held += entry.bytes().length - (before != null ? before.bytes().length : 0);
		Iterator<Map.Entry<Long, Entry>> oldest = entries.entrySet().iterator();
		while (held > capacity && oldest.hasNext()) {
			held -= oldest.next().getValue().bytes().length;
			oldest.remove();
		}
	}

	/** The store has new content for a tile. */
	public synchronized void changed(long key) {
		changes++;
		Entry before = entries.remove(key);
		if (before != null)
			held -= before.bytes().length;
	}

	public synchronized long heldBytes() {
		return held;
	}

	public synchronized String stats() {
		return entries.size() + " tiles, " + held / 1024 + " KiB, " + hits + " hits, " + misses + " misses";
	}
}
