package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

class SectionTableTest {
	@Test
	void changedSlotsAreSentInRunsNotOneRangeFromTheLowestToTheHighest() {
		SectionTable table = new SectionTable(16);
		for (int i = 0; i < 2000; i++)
			table.put(SectionKey.pack(i, 0, 0), 0, 0, 6, 1, null);
		table.clearDirty();
		assertFalse(table.isDirty());
		// two slots far apart: two runs of one slot each, not the 1,496 slots between
		table.put(SectionKey.pack(5, 0, 0), 0, 0, 12, 2, null);
		table.put(SectionKey.pack(1500, 0, 0), 0, 0, 12, 2, null);
		assertArrayEquals(new int[] {5, 6, 1500, 1501}, table.dirtyRuns());
		table.clearDirty();
		// slots within the gap of each other join one run, in order whatever order they changed in
		table.put(SectionKey.pack(5 + SectionTable.RUN_GAP + 1, 0, 0), 0, 0, 12, 2, null);
		table.put(SectionKey.pack(5, 0, 0), 0, 0, 12, 2, null);
		table.remove(SectionKey.pack(5, 0, 0));
		assertArrayEquals(new int[] {5, 5 + SectionTable.RUN_GAP + 2}, table.dirtyRuns());
		table.clearDirty();
		// everything to be sent again: the one range
		table.markAllDirty();
		assertArrayEquals(new int[] {0, 2000}, table.dirtyRuns());
		table.clearDirty();
		assertArrayEquals(new int[0], table.dirtyRuns());
	}

	@Test
	void sectionKeysRoundTripIncludingNegativeCoordinates() {
		for (int[] c : new int[][] {{0, 0, 0}, {1, 2, 3}, {-1, -4, -7}, {1_875_000, 19, -1_875_000}, {-2_000_000, -64, 2_000_000}}) {
			long key = SectionKey.pack(c[0], c[1], c[2]);
			assertEquals(c[0], SectionKey.x(key));
			assertEquals(c[1], SectionKey.y(key));
			assertEquals(c[2], SectionKey.z(key));
		}
	}

	@Test
	void aSectionKeepsItsSlotAndFreedSlotsAreReused() {
		SectionTable table = new SectionTable(4);
		long a = SectionKey.pack(1, 2, 3), b = SectionKey.pack(-5, 0, 9), c = SectionKey.pack(7, 7, 7);
		table.put(a, 0, 100, 600, 100, null);
		table.put(b, 1, 0, 60, 10, null);
		assertEquals(0, table.slotOf(a));
		assertEquals(1, table.slotOf(b));
		assertEquals(2, table.slotCount());
		assertEquals(2, table.blockCount());

		// a new mesh for the same section stays in its slot, and moves between mesh buffers in the counts
		table.put(a, 1, 40, 12, 2, null);
		assertEquals(0, table.slotOf(a));
		assertEquals(0, table.sectionsInBlock(0));
		assertEquals(2, table.sectionsInBlock(1));
		assertEquals(2, table.mostSectionsInBlock(), "what one list of commands must have room for");

		table.remove(a);
		assertEquals(-1, table.slotOf(a));
		assertEquals(1, table.sectionCount());
		assertEquals(2, table.slotCount(), "the culling shader still has to look at the freed slot, to see that it is free");
		table.put(c, 0, 0, 6, 1, null);
		assertEquals(0, table.slotOf(c), "the freed slot is taken before a new one");
		assertEquals(2, table.slotCount());
		table.remove(SectionKey.pack(99, 99, 99));
	}

	@Test
	void slotsHoldWhatTheShaderReads() {
		SectionTable table = new SectionTable(4);
		table.put(SectionKey.pack(-3, 5, 12), 2, 1234, 606, 77, new int[] {1, 2, 3, 4, 5, 6, 80, 81, 82, 83, 84, 85, 86});
		ByteBuffer bytes = table.dirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(SectionTable.SLOT_BYTES, bytes.remaining());
		assertEquals(-3, bytes.getInt(0));
		assertEquals(5, bytes.getInt(4));
		assertEquals(12, bytes.getInt(8));
		assertEquals(1, bytes.getInt(12), "valid");
		assertEquals(2, bytes.getInt(16));
		assertEquals(1234, bytes.getInt(20));
		assertEquals(606, bytes.getInt(24));
		assertEquals(77, bytes.getInt(28), "the quads drawn without discard");
		for (int i = 0; i < 6; i++)
			assertEquals(1 + i, bytes.getInt(32 + i * 4), "the ends of their groups");
		assertEquals(80, bytes.getInt(56), "where the rest begin to be grouped");
		for (int i = 0; i < 6; i++)
			assertEquals(81 + i, bytes.getInt(60 + i * 4), "the ends of the rest's groups");
		for (int at = 84; at < SectionTable.SLOT_BYTES; at += 4)
			assertEquals(0, bytes.getInt(at), "unused");
		table.clearDirty();
		table.remove(SectionKey.pack(-3, 5, 12));
		assertEquals(0, table.dirtyBytes().order(ByteOrder.nativeOrder()).getInt(12), "a freed slot is marked so");
	}

	/** A section given no groups has every quad of each kind in the group drawn always (mesh.QuadGroups.OTHER). */
	@Test
	void aSectionWithNoGroupsHasEveryQuadInTheGroupDrawnAlways() {
		SectionTable table = new SectionTable(4);
		table.put(SectionKey.pack(0, 0, 0), 0, 0, 100 * 6, 30, null);
		ByteBuffer bytes = table.dirtyBytes().order(ByteOrder.nativeOrder());
		int[] ends = new int[com.comedymonkey.aetheris.mesh.QuadGroups.ENDS];
		for (int i = 0; i < ends.length; i++)
			ends[i] = bytes.getInt(32 + i * 4);
		// (with only the group drawn always wanted, as when the camera can see no face along an axis)
		int other = 1 << com.comedymonkey.aetheris.mesh.QuadGroups.OTHER;
		java.util.List<int[]> plain = CulledLists.commands(ends, 0, 0, 0, 30, other);
		assertEquals(1, plain.size(), "the quads drawn without discard, by one command");
		assertEquals(0, plain.get(0)[0]);
		assertEquals(30, plain.get(0)[1], "all of them");
		java.util.List<int[]> rest = CulledLists.commands(ends, 7, 30, ends[6], 100, other);
		assertEquals(1, rest.size(), "and the rest likewise");
		assertEquals(30, rest.get(0)[0]);
		assertEquals(70, rest.get(0)[1]);
	}

	@Test
	void onlyTheChangedSlotsAreSentAndGrowingKeepsEverything() {
		SectionTable table = new SectionTable(2);
		for (int i = 0; i < 10; i++)
			table.put(SectionKey.pack(i, 0, 0), 0, i * 4, 6, 1, null);
		assertTrue(table.capacity() >= 10, "it grew");
		assertEquals(0, table.dirtyOffset());
		assertEquals(10 * SectionTable.SLOT_BYTES, table.dirtyBytes().remaining());
		table.clearDirty();
		assertFalse(table.isDirty());

		table.put(SectionKey.pack(4, 0, 0), 0, 999, 6, 0, null);
		table.remove(SectionKey.pack(6, 0, 0));
		assertEquals(4L * SectionTable.SLOT_BYTES, table.dirtyOffset());
		ByteBuffer sent = table.dirtyBytes().order(ByteOrder.nativeOrder());
		assertEquals(3 * SectionTable.SLOT_BYTES, sent.remaining(), "slots 4 to 6");
		assertEquals(999, sent.getInt(20));
		assertEquals(5, sent.getInt(SectionTable.SLOT_BYTES), "slot 5, unchanged, travels with its neighbours");

		table.clearDirty();
		table.markAllDirty();
		assertEquals(10 * SectionTable.SLOT_BYTES, table.dirtyBytes().remaining());
	}
}
