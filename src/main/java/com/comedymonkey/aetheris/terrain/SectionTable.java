package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.comedymonkey.aetheris.mesh.QuadGroups;
import com.comedymonkey.aetheris.scene.SectionKey;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * The list of sections with solid geometry, in the form the GPU reads it: one fixed-size entry ("slot") per section,
 * saying where the section is and where its mesh is. The culling shader goes through this list each frame and decides
 * what to draw, so the CPU does not (docs/architecture/09-performance-strategy.md, section 3).
 * <p>
 * This class keeps the CPU's copy and remembers which part of it has changed since it was last sent. A section keeps
 * its slot for as long as it has a mesh; a freed slot is reused.
 *
 * <pre>
 * slot (96 bytes; lib/section_table.glsl):
 *  0  i32 x, y, z   section coordinates
 * 12  i32 valid     1 if the slot holds a section, 0 if it is free
 * 16  u32 block     which mesh buffer the section's mesh is in
 * 20  u32 base      its first vertex in that buffer
 * 24  u32 indices   how many indices it draws
 * 28  u32 plain     how many of its quads, from the first, no fragment of which the G-buffer's shader may throw away
 *                   (mesh.SectionMesh.opaquePlainVertices): drawn by a command of their own, with that shader built
 *                   without discard, and the rest by another with the shader as it is
 * 32  u32 ends[6]   where the first six groups of those quads by the way they face end, in quads from the first (the
 *                   seventh ends where they do): mesh.QuadGroups
 * 56  u32 grouped   where the rest begin to be grouped, after the End portal's surface (which is drawn always)
 * 60  u32 ends[6]   where the first six groups of the rest end (the seventh ends at the mesh's end)
 * 84  u32 unused[3]
 * </pre>
 * A section given no groups has all its quads in the group drawn always.
 */
final class SectionTable {
	static final int SLOT_BYTES = 96;

	private final Long2IntOpenHashMap slotOf = new Long2IntOpenHashMap();
	private final IntArrayList freeSlots = new IntArrayList();
	/** How many sections' meshes are in each mesh buffer, by block number. */
	private int[] sectionsInBlock = new int[8];
	private ByteBuffer slots;
	private int capacity;
	/** One more than the highest slot ever used: the culling shader looks at slots below this. */
	private int slotCount;
	/** The slots changed since the last upload: first, and one past the last. Empty when first is not below last. */
	private int dirtyFrom = Integer.MAX_VALUE, dirtyTo;

	SectionTable(int initialCapacity) {
		capacity = initialCapacity;
		slots = ByteBuffer.allocateDirect(capacity * SLOT_BYTES).order(ByteOrder.nativeOrder());
		slotOf.defaultReturnValue(-1);
	}

	/**
	 * A section has a mesh, new or replaced; {@code plainQuads} and {@code groupEnds} ({@link QuadGroups#ends}, or null
	 * for none) as the slot's words of those names.
	 */
	void put(long section, int block, int baseVertex, int indexCount, int plainQuads, int[] groupEnds) {
		int slot = slotOf.get(section);
		if (slot < 0) {
			slot = freeSlots.isEmpty() ? slotCount++ : freeSlots.popInt();
			if (slot >= capacity)
				grow();
			slotOf.put(section, slot);
		} else {
			sectionsInBlock[slots.getInt(slot * SLOT_BYTES + 16)]--;
		}
		if (block >= sectionsInBlock.length)
			sectionsInBlock = java.util.Arrays.copyOf(sectionsInBlock, Math.max(block + 1, sectionsInBlock.length * 2));
		sectionsInBlock[block]++;
		int at = slot * SLOT_BYTES;
		slots.putInt(at, SectionKey.x(section)).putInt(at + 4, SectionKey.y(section)).putInt(at + 8, SectionKey.z(section)).putInt(at + 12, 1);
		slots.putInt(at + 16, block).putInt(at + 20, baseVertex).putInt(at + 24, indexCount).putInt(at + 28, plainQuads);
		for (int i = 0; i < QuadGroups.ENDS; i++)
			slots.putInt(at + 32 + i * 4, groupEnds != null ? groupEnds[i] : noGroups(i, plainQuads, indexCount / 6));
		for (int i = QuadGroups.ENDS; i < 16; i++)
			slots.putInt(at + 32 + i * 4, 0);
		touch(slot);
	}

	/**
	 * The ends of a section given no groups: every quad of each run in the group drawn always ({@link QuadGroups#OTHER}),
	 * and nothing before the rest's groups.
	 */
	private static int noGroups(int i, int plainQuads, int quads) {
		if (i == QuadGroups.COUNT - 1)
			return plainQuads;
		boolean rest = i >= QuadGroups.COUNT;
		int group = rest ? i - QuadGroups.COUNT : i;
		return group < QuadGroups.OTHER ? (rest ? plainQuads : 0) : (rest ? quads : plainQuads);
	}

	/** A section no longer has a mesh. */
	void remove(long section) {
		int slot = slotOf.remove(section);
		if (slot < 0)
			return;
		sectionsInBlock[slots.getInt(slot * SLOT_BYTES + 16)]--;
		slots.putInt(slot * SLOT_BYTES + 12, 0);
		freeSlots.add(slot);
		touch(slot);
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
	}

	/** How many slots there is room for; the GPU's copy must be at least this large. */
	int capacity() {
		return capacity;
	}

	/** One more than the highest slot in use. */
	int slotCount() {
		return slotCount;
	}

	/** How many sections have a slot. */
	int sectionCount() {
		return slotOf.size();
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

	/** The most sections any one mesh buffer holds: what one of the culling shader's lists must have room for. */
	int mostSectionsInBlock() {
		int most = 0;
		for (int count : sectionsInBlock)
			most = Math.max(most, count);
		return most;
	}

	boolean isDirty() {
		return dirtyFrom < dirtyTo;
	}

	/** Bytes into the table of the first changed slot. */
	long dirtyOffset() {
		return (long) dirtyFrom * SLOT_BYTES;
	}

	/** The changed slots' bytes, to send to the GPU at {@link #dirtyOffset}. */
	ByteBuffer dirtyBytes() {
		return slots.slice(dirtyFrom * SLOT_BYTES, (dirtyTo - dirtyFrom) * SLOT_BYTES);
	}

	/** The changes have been sent. */
	void clearDirty() {
		dirtyFrom = Integer.MAX_VALUE;
		dirtyTo = 0;
	}

	/** Everything must be sent again (the GPU's copy was remade). */
	void markAllDirty() {
		if (slotCount > 0) {
			dirtyFrom = 0;
			dirtyTo = slotCount;
		}
	}

	/** The slot a section has, or -1. For tests. */
	int slotOf(long section) {
		return slotOf.get(section);
	}
}
