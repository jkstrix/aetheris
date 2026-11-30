package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import com.comedymonkey.aetheris.scene.SectionKey;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * The list of sections with solid geometry, in the form the GPU reads it: one fixed-size entry ("slot") per section,
 * saying where the section is and where its mesh is. The culling shader goes through this list each frame and decides
 * what to draw, so the CPU does not (docs/architecture/09-performance-strategy.md, section 3).
 * <p>
 * Slots are laid out by region, so that the culling shader can test a region once and pass over all of its sections
 * when the region is out of view or hidden (cull/sections.comp). A region is four by four by four sections. Each region
 * that holds at least one section has a page of 64 slots, one for each place in it, and one 16-byte entry in a second
 * list saying where the region is and which part of it its sections fill. A section's slot is therefore fixed by its
 * place: its region's page, and its place in that region. A page is freed when its region's last section goes, and
 * given to the next region that needs one. Slots of a page whose place holds no section are marked free, as before.
 * <p>
 * This class keeps the CPU's copy of both lists and remembers which part of each has changed since it was last sent.
 *
 * <pre>
 * slot (32 bytes; lib/section_table.glsl):
 *  0  i32 x, y, z   section coordinates
 * 12  i32 valid     1 if the slot holds a section, 0 if it is free
 * 16  u32 block     which mesh buffer the section's mesh is in
 * 20  u32 base      its first vertex in that buffer
 * 24  u32 indices   how many indices it draws
 * 28  u32 unused
 *
 * region (16 bytes, one for each page; cull/sections.comp):
 *  0  i32 x, y, z   the section coordinates of the region's corner (its lowest section's)
 * 12  u32 fill      bits 0 to 5: the lowest place along x, y and z any of its sections has, two bits each; bits 6 to 11:
 *                   the highest likewise; from bit 12: how many sections it holds. 0 for a page no region has
 * </pre>
 */
final class SectionTable {
	static final int SLOT_BYTES = 32, REGION_BYTES = 16;
	/** How many sections a region holds along each axis, as a power of two, and how many in all: one page of slots. */
	static final int REGION_SHIFT = 2, REGION_SECTIONS = 1 << 3 * REGION_SHIFT;

	private final Long2IntOpenHashMap slotOf = new Long2IntOpenHashMap();
	/** Each region that has a page, by its key (a {@link SectionKey} of the region's own coordinates). */
	private final Long2IntOpenHashMap pageOf = new Long2IntOpenHashMap();
	private final IntArrayList freePages = new IntArrayList();
	/** For each page: one bit for each place in its region that holds a section, and the region's key. */
	private long[] occupied, regionOfPage;
	/** How many sections' meshes are in each mesh buffer, by block number. */
	private int[] sectionsInBlock = new int[8];
	private ByteBuffer slots, regions;
	/** How many slots there is room for: always a whole number of pages. */
	private int capacity;
	/** One more than the highest page ever used: the culling shader goes through the pages below this. */
	private int pageCount;
	/** The slots changed since the last upload: first, and one past the last. Empty when first is not below last. */
	private int dirtyFrom = Integer.MAX_VALUE, dirtyTo;
	/** The region entries changed since the last upload, likewise, by page. */
	private int regionsDirtyFrom = Integer.MAX_VALUE, regionsDirtyTo;

	SectionTable(int initialCapacity) {
		capacity = Math.max(REGION_SECTIONS, (initialCapacity + REGION_SECTIONS - 1) / REGION_SECTIONS * REGION_SECTIONS);
		slots = ByteBuffer.allocateDirect(capacity * SLOT_BYTES).order(ByteOrder.nativeOrder());
		regions = ByteBuffer.allocateDirect(capacity / REGION_SECTIONS * REGION_BYTES).order(ByteOrder.nativeOrder());
		occupied = new long[capacity / REGION_SECTIONS];
		regionOfPage = new long[capacity / REGION_SECTIONS];
		slotOf.defaultReturnValue(-1);
		pageOf.defaultReturnValue(-1);
	}

	/** The key of the region a section is in. (A shift rounds towards minus infinity, so section -1 is in region -1, as it must be.) */
	static long regionOf(long section) {
		return SectionKey.pack(SectionKey.x(section) >> REGION_SHIFT, SectionKey.y(section) >> REGION_SHIFT, SectionKey.z(section) >> REGION_SHIFT);
	}

	/** A section's place within its region, 0 to 63: x counts by ones, z by fours and y by sixteens. */
	static int placeInRegion(long section) {
		int mask = (1 << REGION_SHIFT) - 1;
		return SectionKey.x(section) & mask | (SectionKey.z(section) & mask) << REGION_SHIFT | (SectionKey.y(section) & mask) << 2 * REGION_SHIFT;
	}

	/** A section has a mesh, new or replaced. */
	void put(long section, int block, int baseVertex, int indexCount) {
		int slot = slotOf.get(section);
		if (slot < 0) {
			long region = regionOf(section);
			int page = pageOf.get(region);
			if (page < 0) {
				page = freePages.isEmpty() ? pageCount++ : freePages.popInt();
				if ((page + 1) * REGION_SECTIONS > capacity)
					grow();
				pageOf.put(region, page);
				regionOfPage[page] = region;
			}
			int place = placeInRegion(section);
			slot = page * REGION_SECTIONS + place;
			slotOf.put(section, slot);
			occupied[page] |= 1L << place;
			writeRegion(page);
		} else {
			sectionsInBlock[slots.getInt(slot * SLOT_BYTES + 16)]--;
		}
		if (block >= sectionsInBlock.length)
			sectionsInBlock = Arrays.copyOf(sectionsInBlock, Math.max(block + 1, sectionsInBlock.length * 2));
		sectionsInBlock[block]++;
		int at = slot * SLOT_BYTES;
		slots.putInt(at, SectionKey.x(section)).putInt(at + 4, SectionKey.y(section)).putInt(at + 8, SectionKey.z(section)).putInt(at + 12, 1);
		slots.putInt(at + 16, block).putInt(at + 20, baseVertex).putInt(at + 24, indexCount).putInt(at + 28, 0);
		touch(slot);
	}

	/** A section no longer has a mesh. */
	void remove(long section) {
		int slot = slotOf.remove(section);
		if (slot < 0)
			return;
		sectionsInBlock[slots.getInt(slot * SLOT_BYTES + 16)]--;
		slots.putInt(slot * SLOT_BYTES + 12, 0);
		touch(slot);
		int page = slot / REGION_SECTIONS;
		occupied[page] &= ~(1L << slot % REGION_SECTIONS);
		if (occupied[page] == 0) {
			pageOf.remove(regionOfPage[page]);
			freePages.add(page);
		}
		writeRegion(page);
	}

	/** Writes a page's region entry from the sections its region holds now: all noughts when it holds none. */
	private void writeRegion(int page) {
		int at = page * REGION_BYTES;
		long bits = occupied[page];
		if (bits == 0) {
			regions.putInt(at, 0).putInt(at + 4, 0).putInt(at + 8, 0).putInt(at + 12, 0);
		} else {
			int mask = (1 << REGION_SHIFT) - 1, side = 1 << REGION_SHIFT;
			int lowX = side, lowY = side, lowZ = side, highX = -1, highY = -1, highZ = -1;
			for (long rest = bits; rest != 0; rest &= rest - 1) {
				int place = Long.numberOfTrailingZeros(rest);
				int x = place & mask, z = place >> REGION_SHIFT & mask, y = place >> 2 * REGION_SHIFT;
				lowX = Math.min(lowX, x);
				lowY = Math.min(lowY, y);
				lowZ = Math.min(lowZ, z);
				highX = Math.max(highX, x);
				highY = Math.max(highY, y);
				highZ = Math.max(highZ, z);
			}
			long region = regionOfPage[page];
			int fill = lowX | lowY << 2 | lowZ << 4 | highX << 6 | highY << 8 | highZ << 10 | Long.bitCount(bits) << 12;
			regions.putInt(at, SectionKey.x(region) << REGION_SHIFT).putInt(at + 4, SectionKey.y(region) << REGION_SHIFT)
				.putInt(at + 8, SectionKey.z(region) << REGION_SHIFT).putInt(at + 12, fill);
		}
		regionsDirtyFrom = Math.min(regionsDirtyFrom, page);
		regionsDirtyTo = Math.max(regionsDirtyTo, page + 1);
	}

	private void touch(int slot) {
		dirtyFrom = Math.min(dirtyFrom, slot);
		dirtyTo = Math.max(dirtyTo, slot + 1);
	}

	private void grow() {
		capacity *= 2;
		ByteBuffer larger = ByteBuffer.allocateDirect(capacity * SLOT_BYTES).order(ByteOrder.nativeOrder());
		larger.put(0, slots, 0, slots.capacity());
		slots = larger;
		ByteBuffer moreRegions = ByteBuffer.allocateDirect(capacity / REGION_SECTIONS * REGION_BYTES).order(ByteOrder.nativeOrder());
		moreRegions.put(0, regions, 0, regions.capacity());
		regions = moreRegions;
		occupied = Arrays.copyOf(occupied, capacity / REGION_SECTIONS);
		regionOfPage = Arrays.copyOf(regionOfPage, capacity / REGION_SECTIONS);
	}

	/** How many slots there is room for; the GPU's copy must be at least this large. A whole number of pages. */
	int capacity() {
		return capacity;
	}

	/** One more than the highest slot of any page ever used: a whole number of pages, which the culling shader goes through. */
	int slotCount() {
		return pageCount * REGION_SECTIONS;
	}

	/** How many sections have a slot. */
	int sectionCount() {
		return slotOf.size();
	}

	/** How many regions hold at least one section, each with a page. */
	int regionCount() {
		return pageOf.size();
	}

	/** One more than the highest mesh buffer number any section uses. */
	int blockCount() {
		for (int block = sectionsInBlock.length - 1; block >= 0; block--)
			if (sectionsInBlock[block] > 0)
				return block + 1;
		return 0;
	}

	int sectionsInBlock(int block) {
		return block < sectionsInBlock.length ? sectionsInBlock[block] : 0;
	}

	/** Whether any slot or region entry has changed since the last upload. */
	boolean isDirty() {
		return slotsDirty() || regionsDirty();
	}

	boolean slotsDirty() {
		return dirtyFrom < dirtyTo;
	}

	boolean regionsDirty() {
		return regionsDirtyFrom < regionsDirtyTo;
	}

	/** Bytes into the table of the first changed slot. */
	long dirtyOffset() {
		return (long) dirtyFrom * SLOT_BYTES;
	}

	/** The changed slots' bytes, to send to the GPU at {@link #dirtyOffset}. */
	ByteBuffer dirtyBytes() {
		return slots.slice(dirtyFrom * SLOT_BYTES, (dirtyTo - dirtyFrom) * SLOT_BYTES);
	}

	/** Bytes into the list of regions of the first changed entry. */
	long regionDirtyOffset() {
		return (long) regionsDirtyFrom * REGION_BYTES;
	}

	/** The changed region entries' bytes, to send to the GPU at {@link #regionDirtyOffset}. */
	ByteBuffer regionDirtyBytes() {
		return regions.slice(regionsDirtyFrom * REGION_BYTES, (regionsDirtyTo - regionsDirtyFrom) * REGION_BYTES);
	}

	/** The changes have been sent. */
	void clearDirty() {
		dirtyFrom = Integer.MAX_VALUE;
		dirtyTo = 0;
		regionsDirtyFrom = Integer.MAX_VALUE;
		regionsDirtyTo = 0;
	}

	/** Everything must be sent again (the GPU's copy was remade). */
	void markAllDirty() {
		if (pageCount > 0) {
			dirtyFrom = 0;
			dirtyTo = slotCount();
			regionsDirtyFrom = 0;
			regionsDirtyTo = pageCount;
		}
	}

	/** The slot a section has, or -1. For tests. */
	int slotOf(long section) {
		return slotOf.get(section);
	}
}
