package com.comedymonkey.aetheris.terrain;

import java.util.function.LongConsumer;

import com.comedymonkey.aetheris.scene.SectionKey;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Sections waiting for a neighbouring chunk, kept by column so that a section arriving finds those beside it by nine
 * look-ups. (They were one set, walked whole at every arrival: some 6,000 at a 32-chunk view, the whole edge of the
 * loaded world, and a chunk announces 24 sections, so a chunk cost 144,000 visits on the render thread: review TR3.)
 */
final class WaitingSections {
	/** By column (the section key with y = 0), the waiting sections of that column. */
	private final Long2ObjectOpenHashMap<LongOpenHashSet> byColumn = new Long2ObjectOpenHashMap<>();
	private int size;

	void add(long section) {
		LongOpenHashSet column = byColumn.get(column(section));
		if (column == null)
			byColumn.put(column(section), column = new LongOpenHashSet(4));
		if (column.add(section))
			size++;
	}

	void remove(long section) {
		long key = column(section);
		LongOpenHashSet column = byColumn.get(key);
		if (column != null && column.remove(section)) {
			size--;
			if (column.isEmpty())
				byColumn.remove(key);
		}
	}

	/** Takes out every section waiting in the nine columns round (x, z), its own included, giving each to {@code to}. */
	void takeAround(int x, int z, LongConsumer to) {
		if (size == 0)
			return;
		for (int dx = -1; dx <= 1; dx++)
			for (int dz = -1; dz <= 1; dz++) {
				LongOpenHashSet column = byColumn.remove(SectionKey.pack(x + dx, 0, z + dz));
				if (column == null)
					continue;
				size -= column.size();
				for (LongIterator each = column.iterator(); each.hasNext();)
					to.accept(each.nextLong());
			}
	}

	boolean isEmpty() {
		return size == 0;
	}

	int size() {
		return size;
	}

	void clear() {
		byColumn.clear();
		size = 0;
	}

	private static long column(long section) {
		return SectionKey.pack(SectionKey.x(section), 0, SectionKey.z(section));
	}
}
