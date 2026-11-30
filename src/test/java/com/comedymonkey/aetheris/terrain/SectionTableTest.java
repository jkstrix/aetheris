package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

class SectionTableTest {
	private static final int PAGE = SectionTable.REGION_SECTIONS;

	@Test
	void sectionKeysRoundTripIncludingNegativeCoordinates() {
		for (int[] c : new int[][] {{0, 0, 0}, {1, 2, 3}, {-1, -4, -7}, {1_875_000, 19, -1_875_000}, {-2_000_000, -64, 2_000_000}}) {
			long key = SectionKey.pack(c[0], c[1], c[2]);
			assertEquals(c[0], SectionKey.x(key));
			assertEquals(c[1], SectionKey.y(key));
			assertEquals(c[2], SectionKey.z(key));
		}
	}

	/** A region is four sections each way, counted from multiples of four, below nought as above it. */
	@Test
	void sectionsFallIntoRegionsOfFourEachWay() {
		assertEquals(SectionKey.pack(0, 0, 0), SectionTable.regionOf(SectionKey.pack(3, 3, 3)));
		assertEquals(SectionKey.pack(1, 0, 0), SectionTable.regionOf(SectionKey.pack(4, 0, 0)));
		assertEquals(SectionKey.pack(-1, -1, -1), SectionTable.regionOf(SectionKey.pack(-1, -4, -3)));
		assertEquals(SectionKey.pack(-2, 0, 0), SectionTable.regionOf(SectionKey.pack(-5, 0, 0)));
		assertEquals(0, SectionTable.placeInRegion(SectionKey.pack(4, 8, -4)));
		assertEquals(1 + 2 * 4 + 3 * 16, SectionTable.placeInRegion(SectionKey.pack(1, 3, 2)));
		assertEquals(63, SectionTable.placeInRegion(SectionKey.pack(-1, -1, -1)), "the highest place of region -1");
	}

	@Test
	void aSectionsSlotIsItsPlaceInItsRegionsPage() {
		SectionTable table = new SectionTable(4);
		assertEquals(PAGE, table.capacity(), "room for one page at the least");
		long a = SectionKey.pack(1, 2, 3), b = SectionKey.pack(2, 2, 3), c = SectionKey.pack(-5, 0, 9);
		table.put(a, 0, 100, 600);
		table.put(b, 1, 0, 60);
		assertEquals(SectionTable.placeInRegion(a), table.slotOf(a), "the first region has the first page");
		assertEquals(SectionTable.placeInRegion(b), table.slotOf(b), "and its neighbour is in the same page");
		table.put(c, 0, 0, 6);
		assertEquals(PAGE + SectionTable.placeInRegion(c), table.slotOf(c), "another region has the next page");
		assertEquals(2 * PAGE, table.slotCount(), "the culling shader goes through whole pages");
		assertEquals(2, table.regionCount());
		assertEquals(3, table.sectionCount());
		assertEquals(2, table.blockCount());

		// a new mesh for the same section stays in its slot, and moves between mesh buffers in the counts
		table.put(a, 1, 40, 12);
		assertEquals(SectionTable.placeInRegion(a), table.slotOf(a));
		assertEquals(1, table.sectionsInBlock(0));
		assertEquals(2, table.sectionsInBlock(1));
		table.remove(SectionKey.pack(99, 99, 99));
	}

	/** A region's page is freed with its last section, and goes to the next region that needs one. */
	@Test
	void anEmptiedRegionsPageIsReused() {
		SectionTable table = new SectionTable(PAGE * 4);
		long a = SectionKey.pack(0, 0, 0), b = SectionKey.pack(1, 0, 0), elsewhere = SectionKey.pack(40, 4, 40), later = SectionKey.pack(-40, 4, -40);
		table.put(a, 0, 0, 6);
		table.put(b, 0, 0, 6);
		table.put(elsewhere, 0, 0, 6);
		table.remove(a);
		assertEquals(2, table.regionCount(), "the first region still holds a section");
		table.remove(b);
		assertEquals(1, table.regionCount());
		assertEquals(2 * PAGE, table.slotCount(), "the freed page is still gone through, to see that it is empty");
		table.put(later, 0, 0, 6);
		assertEquals(SectionTable.placeInRegion(later), table.slotOf(later), "a new region takes the freed page before a new one");
		assertEquals(2 * PAGE, table.slotCount());
		table.put(a, 0, 0, 6);
		assertEquals(2 * PAGE + SectionTable.placeInRegion(a), table.slotOf(a), "and the first region, back again, a new one");
	}

	@Test
	void slotsHoldWhatTheShaderReads() {
		SectionTable table = new SectionTable(4);
		long section = SectionKey.pack(-3, 5, 12);
		table.put(section, 2, 1234, 606);
		ByteBuffer bytes = table.dirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(table.slotOf(section) * (long) SectionTable.SLOT_BYTES, table.dirtyOffset());
		assertEquals(SectionTable.SLOT_BYTES, bytes.remaining());
		assertEquals(-3, bytes.getInt(0));
		assertEquals(5, bytes.getInt(4));
		assertEquals(12, bytes.getInt(8));
		assertEquals(1, bytes.getInt(12), "valid");
		assertEquals(2, bytes.getInt(16));
		assertEquals(1234, bytes.getInt(20));
		assertEquals(606, bytes.getInt(24));
		table.clearDirty();
		table.remove(section);
		assertEquals(0, table.dirtyBytes().order(ByteOrder.nativeOrder()).getInt(12), "a freed slot is marked so");
	}

	/** A region's entry: its corner, the part of it its sections fill, and how many there are; noughts once it is empty. */
	@Test
	void regionEntriesHoldWhatTheShaderReads() {
		SectionTable table = new SectionTable(4);
		// region (-1, 1, 2): sections -4 to -1 along x, 4 to 7 along y, 8 to 11 along z
		table.put(SectionKey.pack(-3, 5, 11), 0, 0, 6);
		ByteBuffer entry = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(0, table.regionDirtyOffset());
		assertEquals(SectionTable.REGION_BYTES, entry.remaining());
		assertEquals(-4, entry.getInt(0));
		assertEquals(4, entry.getInt(4));
		assertEquals(8, entry.getInt(8));
		assertEquals(fill(1, 1, 3, 1, 1, 3, 1), entry.getInt(12), "one section, at place 1, 1, 3");

		table.put(SectionKey.pack(-2, 4, 9), 0, 0, 6);
		table.put(SectionKey.pack(-4, 6, 10), 0, 0, 6);
		entry = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(fill(0, 0, 1, 2, 2, 3, 3), entry.getInt(12), "three sections, from 0, 0, 1 to 2, 2, 3");

		table.clearDirty();
		table.remove(SectionKey.pack(-3, 5, 11));
		entry = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(fill(0, 0, 1, 2, 2, 2, 2), entry.getInt(12), "the bounds close in when a section goes");
		table.remove(SectionKey.pack(-2, 4, 9));
		table.remove(SectionKey.pack(-4, 6, 10));
		entry = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
		for (int at = 0; at < SectionTable.REGION_BYTES; at += 4)
			assertEquals(0, entry.getInt(at), "an empty page's entry is all noughts, which the shader passes over");
	}

	private static int fill(int lowX, int lowY, int lowZ, int highX, int highY, int highZ, int count) {
		return lowX | lowY << 2 | lowZ << 4 | highX << 6 | highY << 8 | highZ << 10 | count << 12;
	}

	@Test
	void onlyTheChangedSlotsAreSentAndGrowingKeepsEverything() {
		SectionTable table = new SectionTable(2);
		// ten sections in a row along x: three regions, three pages
		for (int i = 0; i < 10; i++)
			table.put(SectionKey.pack(i, 0, 0), 0, i * 4, 6);
		assertTrue(table.capacity() >= 3 * PAGE, "it grew");
		assertEquals(3, table.regionCount());
		assertEquals(0, table.dirtyOffset());
		assertEquals(table.slotOf(SectionKey.pack(9, 0, 0)) + 1, table.dirtyBytes().remaining() / SectionTable.SLOT_BYTES);
		assertEquals(3 * SectionTable.REGION_BYTES, table.regionDirtyBytes().remaining());
		table.clearDirty();
		assertFalse(table.isDirty());

		// a new mesh changes a slot but not its region's entry
		table.put(SectionKey.pack(4, 0, 0), 0, 999, 6);
		assertTrue(table.slotsDirty());
		assertFalse(table.regionsDirty());
		table.remove(SectionKey.pack(6, 0, 0));
		assertTrue(table.regionsDirty(), "a section leaving changes its region's entry");
		assertEquals(SectionTable.REGION_BYTES, table.regionDirtyOffset());
		assertEquals(SectionTable.REGION_BYTES, table.regionDirtyBytes().remaining(), "and only that one");
		assertEquals((long) table.slotOf(SectionKey.pack(4, 0, 0)) * SectionTable.SLOT_BYTES, table.dirtyOffset());
		ByteBuffer sent = table.dirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(3 * SectionTable.SLOT_BYTES, sent.remaining(), "slots 4 to 6 of the second page");
		assertEquals(999, sent.getInt(20));
		assertEquals(5, sent.getInt(SectionTable.SLOT_BYTES), "the slot between, unchanged, travels with its neighbours");

		table.clearDirty();
		table.markAllDirty();
		assertEquals(3 * PAGE * SectionTable.SLOT_BYTES, table.dirtyBytes().remaining());
		assertEquals(3 * SectionTable.REGION_BYTES, table.regionDirtyBytes().remaining());
	}

	/**
	 * Sections coming and going at random, as they do while the player moves: every section keeps a slot of its own in its
	 * region's page, the table's bytes always say what is there, and every region entry's bounds and count are those of
	 * the sections it holds.
	 */
	@Test
	void theTableStaysTrueWhileSectionsComeAndGo() {
		SectionTable table = new SectionTable(64);
		Random random = new Random(12);
		Map<Long, Integer> held = new HashMap<>();
		for (int step = 0; step < 20_000; step++) {
			long section = SectionKey.pack(random.nextInt(24) - 12, random.nextInt(12) - 4, random.nextInt(24) - 12);
			if (random.nextInt(3) == 0) {
				table.remove(section);
				held.remove(section);
			} else {
				int block = random.nextInt(3);
				table.put(section, block, step, 6);
				held.put(section, block);
			}
		}
		assertEquals(held.size(), table.sectionCount());
		table.markAllDirty();
		ByteBuffer slots = table.dirtyBytes().order(ByteOrder.nativeOrder()), regions = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
		Set<Integer> taken = new HashSet<>();
		Map<Long, int[]> bounds = new HashMap<>();
		for (Map.Entry<Long, Integer> entry : held.entrySet()) {
			long section = entry.getKey();
			int slot = table.slotOf(section);
			assertTrue(taken.add(slot), "two sections share a slot");
			assertEquals(SectionTable.placeInRegion(section), slot % PAGE);
			int at = slot * SectionTable.SLOT_BYTES;
			assertEquals(SectionKey.x(section), slots.getInt(at));
			assertEquals(SectionKey.y(section), slots.getInt(at + 4));
			assertEquals(SectionKey.z(section), slots.getInt(at + 8));
			assertEquals(1, slots.getInt(at + 12));
			assertEquals(entry.getValue(), slots.getInt(at + 16));
			int page = slot / PAGE, place = slot % PAGE;
			int[] b = bounds.computeIfAbsent((long) page, p -> new int[] {3, 3, 3, 0, 0, 0, 0});
			int x = place & 3, z = place >> 2 & 3, y = place >> 4;
			b[0] = Math.min(b[0], x);
			b[1] = Math.min(b[1], y);
			b[2] = Math.min(b[2], z);
			b[3] = Math.max(b[3], x);
			b[4] = Math.max(b[4], y);
			b[5] = Math.max(b[5], z);
			b[6]++;
			int corner = page * SectionTable.REGION_BYTES;
			assertEquals(SectionKey.x(section) - x, regions.getInt(corner), "the region's corner");
			assertEquals(SectionKey.y(section) - y, regions.getInt(corner + 4));
			assertEquals(SectionKey.z(section) - z, regions.getInt(corner + 8));
		}
		for (int slot = 0; slot < table.slotCount(); slot++)
			if (!taken.contains(slot))
				assertEquals(0, slots.getInt(slot * SectionTable.SLOT_BYTES + 12), "a slot no section has is marked free");
		int inUse = 0;
		for (int page = 0; page < table.slotCount() / PAGE; page++) {
			int[] b = bounds.get((long) page);
			int fill = regions.getInt(page * SectionTable.REGION_BYTES + 12);
			if (b == null) {
				assertEquals(0, fill, "a page no region has");
			} else {
				inUse++;
				assertEquals(fill(b[0], b[1], b[2], b[3], b[4], b[5], b[6]), fill, "page " + page);
			}
		}
		assertEquals(inUse, table.regionCount());
	}
}
