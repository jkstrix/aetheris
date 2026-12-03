package com.comedymonkey.aetheris.terrain;

import com.comedymonkey.aetheris.scene.SectionKey;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Sections with a value each, kept in regions of {@link #SIDE} sections a side, so that what is wanted only in view can
 * be found by testing each region's box first and never touching the sections of a region out of view (review of the CPU
 * at 32 chunks, docs/reviews/2026-12-03-cpu-at-32-chunks.md, change C: the blended sections were gathered by testing
 * every one of them, every frame).
 * <p>
 * Each region holds its sections in plain arrays, taken out by moving the last into the gap, so walking one is a walk of
 * two arrays. One thread.
 */
final class SectionRegions<V> {
	/** Sections a side of a region, and its shift. */
	static final int SHIFT = 3, SIDE = 1 << SHIFT;

	/** Whether a region may hold what is wanted, given the section coordinates of its lowest corner. */
	@FunctionalInterface
	interface RegionTest {
		boolean mayHold(int sectionX, int sectionY, int sectionZ);
	}

	@FunctionalInterface
	interface Visitor<V> {
		void accept(long section, V value);
	}

	private static final class Region {
		final int x, y, z;
		long[] sections = new long[8];
		Object[] values = new Object[8];
		int size;

		Region(int x, int y, int z) {
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}

	private final Long2ObjectOpenHashMap<Region> regions = new Long2ObjectOpenHashMap<>();
	/** Where each section is in its region's arrays. */
	private final Long2IntOpenHashMap slots = new Long2IntOpenHashMap();
	{
		slots.defaultReturnValue(-1);
	}

	private static long regionOf(long section) {
		return SectionKey.pack(SectionKey.x(section) >> SHIFT, SectionKey.y(section) >> SHIFT, SectionKey.z(section) >> SHIFT);
	}

	/** Sets a section's value, adding the section if it is not held. */
	void put(long section, V value) {
		long key = regionOf(section);
		Region region = regions.get(key);
		int slot = slots.get(section);
		if (slot >= 0) {
			region.values[slot] = value;
			return;
		}
		if (region == null) {
			region = new Region(SectionKey.x(key) << SHIFT, SectionKey.y(key) << SHIFT, SectionKey.z(key) << SHIFT);
			regions.put(key, region);
		}
		if (region.size == region.sections.length) {
			region.sections = java.util.Arrays.copyOf(region.sections, region.size * 2);
			region.values = java.util.Arrays.copyOf(region.values, region.size * 2);
		}
		region.sections[region.size] = section;
		region.values[region.size] = value;
		slots.put(section, region.size++);
	}

	/** Takes a section out, if it is held. */
	void remove(long section) {
		int slot = slots.remove(section);
		if (slot < 0)
			return;
		long key = regionOf(section);
		Region region = regions.get(key);
		int last = --region.size;
		if (slot != last) {
			region.sections[slot] = region.sections[last];
			region.values[slot] = region.values[last];
			slots.put(region.sections[slot], slot);
		}
		region.values[last] = null;
		if (region.size == 0)
			regions.remove(key);
	}

	void clear() {
		regions.clear();
		slots.clear();
	}

	int size() {
		return slots.size();
	}

	/** Each section held in a region the test says may hold what is wanted, with its value. */
	@SuppressWarnings("unchecked")
	void forEachIn(RegionTest test, Visitor<V> visitor) {
		for (Region region : regions.values()) {
			if (!test.mayHold(region.x, region.y, region.z))
				continue;
			for (int i = 0; i < region.size; i++)
				visitor.accept(region.sections[i], (V) region.values[i]);
		}
	}
}
