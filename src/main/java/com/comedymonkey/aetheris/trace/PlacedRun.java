package com.comedymonkey.aetheris.trace;

import java.util.Arrays;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.StructureBook;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * A run of a top-level structure's instances kept from frame to frame, each with its entry in the table beside it (RT25;
 * docs/phases/15-placing-the-top-level.md): the sections', or far terrain's patches'. Before, every instance was written
 * anew every frame, field by field, four thousand sections and four hundred patches that had not moved; 0.52 to 0.56 ms of
 * the CPU a frame on the card.
 * <p>
 * What is kept here, in ordinary memory, is each instance as it is to be (its structure, its mask, its turn or scale and
 * its place relative to the camera) and its table entry, one after another with no gaps: an instance let go of has the
 * last one moved into its place. A structure's place relative to the camera is worked out again for all of them when the
 * camera has moved, in one tight pass over numbers kept for it, by the same sums as {@link RayScene#placeSection} and
 * {@link RayScene#placeScaled}, so to the bit the same places as those give.
 * <p>
 * Each frame in flight has its own region of the instance and table buffers, which the GPU reads while that frame is in
 * its hands; the tracer writes a frame's region only once it has waited for the frame that last used it. So a region still
 * holds what was last written there, three frames before, and only what has changed since needs writing again. For each
 * frame slot this keeps which entries have changed since its region was last written (a bit each), and whether it must be
 * written whole: never written, the run moved to another first instance number, or the camera moved since (every place
 * is then new). A still camera and nothing changed write nothing; a moving camera writes the run's instances in one
 * copy, the table entries not at all.
 * <p>
 * Called on one thread only, the tracer's.
 */
final class PlacedRun {
	/**
	 * An instance as Vulkan lays it out (VkAccelerationStructureInstanceKHR): its transform, three rows of four floats; a
	 * word of its number (the low 24 bits) and its mask (the high 8); a word of its shader binding table offset (never used
	 * here) and its flags (the high 8); and its structure's address. Written here by those offsets rather than through
	 * LWJGL's struct class, which cannot be loaded in the unit tests; TracedSun checks at start-up that LWJGL lays it out
	 * the same (instanceLayoutAgrees), and LWJGL 3.3.3 packs the two words' bits this way (its ninstanceCustomIndex, nmask
	 * and nflags).
	 */
	static final int INSTANCE_BYTES = 64, NUMBER_AND_MASK = 48, FLAGS = 52, STRUCTURE = 56;
	/** Where in an instance's transform each row's place is. */
	private static final int PLACE_X = 3 * 4, PLACE_Y = 7 * 4, PLACE_Z = 11 * 4;
	private static final int FIRST_CAPACITY = 1024;

	private final boolean sections;
	private final int most, tableBytes, frames;
	private int capacity;
	/** The instances and table entries as they are to be, in ordinary memory: {@link #count} of them, from the first. */
	private long instances, table;
	private long[] keys;
	private final Long2IntOpenHashMap at = new Long2IntOpenHashMap();
	/** A section's: the block its corner is at, in the world (its key's section times sixteen). */
	private int[] blockX, blockY, blockZ;
	/** A structure placed by a placement's: where it was placed, in the world. */
	private double[] worldX, worldY, worldZ;
	private int count, base;
	/**
	 * A number that goes up whenever an entry's place in the run is given to another key, or the run moves to another
	 * first instance number: an entry made, let go of (the last moved into its place), the run emptied or put in another
	 * order. Not when an entry is put again for the key it holds (a section built anew or compacted): its slot is the same
	 * thing's still. The top-level structure is refitted only while it is the same as at its last full build (Refits).
	 */
	private int layout;
	/**
	 * As {@link #layout}, but not when the run only moves to another first instance number: a number that goes up whenever
	 * an entry's place in the run is given to another key. A structure built from the run's instances alone, from its
	 * first (far terrain's top level of its own: writeApart), holds the same thing in each slot while it stays the same;
	 * another first number changes only the instances' numbers, which a refit takes as it takes their places.
	 */
	private int entries;
	/**
	 * A number that goes up whenever any instance in the run may be written otherwise in ordinary memory: an entry put
	 * (even as it was), let go of, the run emptied, put in another order or moved to another first instance number, or
	 * every place worked out again for a camera that moved. While it and {@link #count} stay the same, the run's
	 * instances are byte for byte what they were (the main top level is kept as it is by it: RayScene.worldInputs).
	 */
	private long edits;
	/** The camera the places were last worked out for, and a number that goes up each time they are. */
	private int cameraBlockX, cameraBlockY, cameraBlockZ;
	private float fractionX, fractionY, fractionZ;
	private double cameraX, cameraY, cameraZ;
	private boolean cameraKnown;
	private int placesVersion;
	/**
	 * For each frame slot: a bit for each entry changed since the slot's region was last written, below dirtyEnd; whether
	 * the region must be written whole; and the places' number it was last written with.
	 */
	private final long[][] dirty;
	private final int[] dirtyEnd, slotPlaces;
	private final boolean[] whole;
	/** How many entries were copied one by one, and how many runs were copied whole, since asked (for the tests). */
	long copiedOne, copiedWhole;

	/**
	 * @param sections   whether this is the sections' run (each placed by its key: putSection) or a run of structures
	 *                   placed by a placement of their own (putPlaced)
	 * @param most       the most instances it may hold
	 * @param tableBytes how many bytes a table entry is
	 * @param frames     how many frames may be in flight, each with its own region
	 */
	PlacedRun(boolean sections, int most, int tableBytes, int frames) {
		this.sections = sections;
		this.most = most;
		this.tableBytes = tableBytes;
		this.frames = frames;
		at.defaultReturnValue(-1);
		capacity = Math.min(FIRST_CAPACITY, most);
		instances = MemoryUtil.nmemCalloc(capacity, INSTANCE_BYTES);
		table = MemoryUtil.nmemCalloc(capacity, tableBytes);
		keys = new long[capacity];
		if (sections) {
			blockX = new int[capacity];
			blockY = new int[capacity];
			blockZ = new int[capacity];
		} else {
			worldX = new double[capacity];
			worldY = new double[capacity];
			worldZ = new double[capacity];
		}
		dirty = new long[frames][capacity + 63 >> 6];
		dirtyEnd = new int[frames];
		slotPlaces = new int[frames];
		whole = new boolean[frames];
		Arrays.fill(whole, true);
	}

	int count() {
		return count;
	}

	/** The run's layout number (see {@link #layout}). */
	int layout() {
		return layout;
	}

	/** The run's entries number (see {@link #entries}). */
	int entries() {
		return entries;
	}

	/** The run's edits number (see {@link #edits}). */
	long edits() {
		return edits;
	}

	boolean contains(long key) {
		return at.containsKey(key);
	}

	/** The key of entry {@code index}. */
	long key(int index) {
		return keys[index];
	}

	/** Entry {@code index}'s instance, in ordinary memory (for the tests). */
	long instance(int index) {
		return instances + (long) index * INSTANCE_BYTES;
	}

	/** Entry {@code index}'s table entry, in ordinary memory (for the tests). */
	long tableEntry(int index) {
		return table + (long) index * tableBytes;
	}

	/**
	 * The instance number of the run's first entry in the top-level structure: its entries' instance numbers, by which the
	 * ray shader finds their table entries, follow on from it, and they go in each frame's region from there. A new one
	 * has every frame's region written whole.
	 */
	void moveTo(int first) {
		if (first == base)
			return;
		base = first;
		layout++;
		edits++;
		for (int i = 0; i < count; i++)
			number(instance(i), base + i);
		Arrays.fill(whole, true);
	}

	/**
	 * A section's structure, new or in place of the one it had: placed by its key, as RayScene.placeSection places it, in
	 * {@code mask}, with its table entry (RayScene.tableEntry).
	 *
	 * @return whether it is in the run; not if the run is full
	 */
	boolean putSection(long key, int mask, long structureAddress, long meshAddress, int holedFirst, int kinds, long tintAddress) {
		if (!sections)
			throw new IllegalStateException("a run of structures placed by placements of their own");
		int index = entryFor(key);
		if (index < 0)
			return false;
		long instance = instance(index);
		MemoryUtil.memSet(instance, 0, INSTANCE_BYTES);
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		MemoryUtil.memPutFloat(instance, scale);
		MemoryUtil.memPutFloat(instance + 5 * 4, scale);
		MemoryUtil.memPutFloat(instance + 10 * 4, scale);
		blockX[index] = SectionKey.x(key) * 16;
		blockY[index] = SectionKey.y(key) * 16;
		blockZ[index] = SectionKey.z(key) * 16;
		placeSection(index);
		finish(index, mask, 0, structureAddress, meshAddress, holedFirst, kinds, tintAddress);
		return true;
	}

	/**
	 * A structure placed by a placement of its own (a patch of far terrain), new or in place of the one it had: its
	 * vertex goes to the placement's rows times it, plus where it was placed relative to the camera, as
	 * RayScene.placeScaled places it; in {@code mask}, with these instance flags and its table entry.
	 *
	 * @return whether it is in the run; not if the run is full
	 */
	boolean putPlaced(long key, StructureBook.Placement where, int mask, int flags, long structureAddress, long meshAddress, int holedFirst, int kinds,
		long tintAddress) {
		if (sections)
			throw new IllegalStateException("the sections' run places each by its key");
		int index = entryFor(key);
		if (index < 0)
			return false;
		long instance = instance(index);
		MemoryUtil.memSet(instance, 0, INSTANCE_BYTES);
		float[] rows = where.rotation();
		for (int row = 0; row < 3; row++)
			for (int column = 0; column < 3; column++)
				MemoryUtil.memPutFloat(instance + (row * 4 + column) * 4L, rows[row * 3 + column]);
		worldX[index] = where.x();
		worldY[index] = where.y();
		worldZ[index] = where.z();
		placePlaced(index);
		finish(index, mask, flags, structureAddress, meshAddress, holedFirst, kinds, tintAddress);
		return true;
	}

	/** The entry of a key, made at the end if it has none; -1 if there is no room for it. */
	private int entryFor(long key) {
		int index = at.get(key);
		if (index >= 0)
			return index;
		if (count == capacity && !grow())
			return -1;
		index = count++;
		keys[index] = key;
		at.put(key, index);
		layout++;
		entries++;
		return index;
	}

	private void finish(int index, int mask, int flags, long structureAddress, long meshAddress, int holedFirst, int kinds, long tintAddress) {
		long instance = instance(index);
		MemoryUtil.memPutInt(instance + NUMBER_AND_MASK, base + index & 0xFFFFFF | mask << 24);
		MemoryUtil.memPutInt(instance + FLAGS, flags << 24);
		MemoryUtil.memPutLong(instance + STRUCTURE, structureAddress);
		RayScene.tableEntry(tableEntry(index), meshAddress, holedFirst, kinds, tintAddress);
		changed(index);
		edits++;
	}

	/** A structure is no longer in the run; the last entry takes its place. */
	void remove(long key) {
		int index = at.remove(key);
		if (index < 0)
			return;
		layout++;
		entries++;
		edits++;
		int last = --count;
		if (index == last)
			return;
		MemoryUtil.memCopy(instance(last), instance(index), INSTANCE_BYTES);
		MemoryUtil.memCopy(tableEntry(last), tableEntry(index), tableBytes);
		keys[index] = keys[last];
		at.put(keys[index], index);
		if (sections) {
			blockX[index] = blockX[last];
			blockY[index] = blockY[last];
			blockZ[index] = blockZ[last];
		} else {
			worldX[index] = worldX[last];
			worldY[index] = worldY[last];
			worldZ[index] = worldZ[last];
		}
		number(instance(index), base + index);
		changed(index);
	}

	/** Nothing is in the run; every frame's region is written whole next time. */
	void clear() {
		count = 0;
		at.clear();
		layout++;
		entries++;
		edits++;
		Arrays.fill(whole, true);
	}

	/**
	 * Puts the entries in this order (a permutation of 0 to count - 1: the entry first that was {@code order[0]}), as far
	 * terrain's patches are put nearest first when there is not room for all of them. Every frame's region is written
	 * whole next time.
	 */
	void reorder(int[] order) {
		layout++;
		entries++;
		edits++;
		long newInstances = MemoryUtil.nmemAlloc((long) capacity * INSTANCE_BYTES), newTable = MemoryUtil.nmemAlloc((long) capacity * tableBytes);
		long[] newKeys = new long[capacity];
		int[] bx = sections ? new int[capacity] : null, by = sections ? new int[capacity] : null, bz = sections ? new int[capacity] : null;
		double[] wx = sections ? null : new double[capacity], wy = sections ? null : new double[capacity], wz = sections ? null : new double[capacity];
		for (int i = 0; i < count; i++) {
			int from = order[i];
			MemoryUtil.memCopy(instance(from), newInstances + (long) i * INSTANCE_BYTES, INSTANCE_BYTES);
			MemoryUtil.memCopy(tableEntry(from), newTable + (long) i * tableBytes, tableBytes);
			number(newInstances + (long) i * INSTANCE_BYTES, base + i);
			newKeys[i] = keys[from];
			at.put(newKeys[i], i);
			if (sections) {
				bx[i] = blockX[from];
				by[i] = blockY[from];
				bz[i] = blockZ[from];
			} else {
				wx[i] = worldX[from];
				wy[i] = worldY[from];
				wz[i] = worldZ[from];
			}
		}
		MemoryUtil.nmemFree(instances);
		MemoryUtil.nmemFree(table);
		instances = newInstances;
		table = newTable;
		keys = newKeys;
		if (sections) {
			blockX = bx;
			blockY = by;
			blockZ = bz;
		} else {
			worldX = wx;
			worldY = wy;
			worldZ = wz;
		}
		Arrays.fill(whole, true);
	}

	/**
	 * Where the camera is this frame: the block it is in and where in that block (what the sections are placed by), and
	 * where it is (what a structure placed by a placement is placed by). If what this run's places are worked out from
	 * has changed, every place is worked out again.
	 */
	void camera(int blockX, int blockY, int blockZ, float inX, float inY, float inZ, double x, double y, double z) {
		if (sections) {
			if (cameraKnown && blockX == cameraBlockX && blockY == cameraBlockY && blockZ == cameraBlockZ && Float.floatToRawIntBits(inX) == Float.floatToRawIntBits(fractionX)
				&& Float.floatToRawIntBits(inY) == Float.floatToRawIntBits(fractionY) && Float.floatToRawIntBits(inZ) == Float.floatToRawIntBits(fractionZ))
				return;
			cameraBlockX = blockX;
			cameraBlockY = blockY;
			cameraBlockZ = blockZ;
			fractionX = inX;
			fractionY = inY;
			fractionZ = inZ;
			cameraKnown = true;
			for (int i = 0; i < count; i++)
				placeSection(i);
		} else {
			if (cameraKnown && Double.doubleToRawLongBits(x) == Double.doubleToRawLongBits(cameraX) && Double.doubleToRawLongBits(y) == Double.doubleToRawLongBits(cameraY)
				&& Double.doubleToRawLongBits(z) == Double.doubleToRawLongBits(cameraZ))
				return;
			cameraX = x;
			cameraY = y;
			cameraZ = z;
			cameraKnown = true;
			for (int i = 0; i < count; i++)
				placePlaced(i);
		}
		placesVersion++;
		edits++;
	}

	/** A section's place relative to the camera: the sums of RayScene.placeSection, which the tests hold this to. */
	private void placeSection(int index) {
		long instance = instance(index);
		MemoryUtil.memPutFloat(instance + PLACE_X, blockX[index] - cameraBlockX + TerrainVertex.POSITION_MIN - fractionX);
		MemoryUtil.memPutFloat(instance + PLACE_Y, blockY[index] - cameraBlockY + TerrainVertex.POSITION_MIN - fractionY);
		MemoryUtil.memPutFloat(instance + PLACE_Z, blockZ[index] - cameraBlockZ + TerrainVertex.POSITION_MIN - fractionZ);
	}

	/** A placed structure's place relative to the camera: the sums of RayScene.placeScaled. */
	private void placePlaced(int index) {
		long instance = instance(index);
		MemoryUtil.memPutFloat(instance + PLACE_X, (float) (worldX[index] - cameraX));
		MemoryUtil.memPutFloat(instance + PLACE_Y, (float) (worldY[index] - cameraY));
		MemoryUtil.memPutFloat(instance + PLACE_Z, (float) (worldZ[index] - cameraZ));
	}

	/**
	 * Writes into frame slot {@code slot}'s regions what has changed there of the run's first {@code placed} entries since
	 * that region was last written: all of them when the region is to be written whole or the camera has moved since (the
	 * instances in one copy, the table entries only when whole), else each entry changed. Those after the first
	 * {@code placed} are not written, and are counted as changed for this slot, as whatever is written after the run in
	 * this frame's region may be where they would go.
	 *
	 * @param instancesRegion where the slot's region of the instance buffer starts (instance 0, not the run's first)
	 * @param tableRegion     and its region of the table
	 */
	void writeTo(int slot, int placed, long instancesRegion, long tableRegion) {
		writeApart(slot, placed, instancesRegion + (long) base * INSTANCE_BYTES, tableRegion);
	}

	/**
	 * As {@link #writeTo}, but with the run's instances in a buffer of their own, the first at {@code firstInstanceTo},
	 * while their table entries stay where their instance numbers say, from the run's first instance number on (far
	 * terrain's top level of its own, RT-A4: its instances are built into a structure apart, and the shader still finds
	 * their entries in the one table by their numbers). The region at {@code firstInstanceTo} must be this slot's alone
	 * and written by nothing else, as the run keeps account of what it holds.
	 *
	 * @param firstInstanceTo where the run's first instance goes in the slot's region of its own buffer
	 * @param tableRegion     where the slot's region of the table starts (entry 0, not the run's first)
	 */
	void writeApart(int slot, int placed, long firstInstanceTo, long tableRegion) {
		int n = Math.min(Math.max(placed, 0), count);
		boolean wholeInstances = whole[slot] || slotPlaces[slot] != placesVersion, wholeTable = whole[slot];
		long instancesTo = firstInstanceTo, tableTo = tableRegion + (long) base * tableBytes;
		if (wholeInstances && n > 0)
			MemoryUtil.memCopy(instances, instancesTo, (long) n * INSTANCE_BYTES);
		if (wholeTable && n > 0)
			MemoryUtil.memCopy(table, tableTo, (long) n * tableBytes);
		if (wholeInstances || wholeTable)
			copiedWhole++;
		long[] bits = dirty[slot];
		int end = Math.min(dirtyEnd[slot], n);
		for (int word = 0; word << 6 < end; word++) {
			long changed = bits[word];
			if (changed == 0)
				continue;
			int from = word << 6;
			long inRange = from + 64 <= end ? -1L : (1L << end - from) - 1;
			bits[word] = changed & ~inRange;
			changed &= inRange;
			if (wholeInstances && wholeTable)
				continue;
			while (changed != 0) {
				int index = from + Long.numberOfTrailingZeros(changed);
				changed &= changed - 1;
				if (!wholeInstances)
					MemoryUtil.memCopy(instance(index), instancesTo + (long) index * INSTANCE_BYTES, INSTANCE_BYTES);
				if (!wholeTable)
					MemoryUtil.memCopy(tableEntry(index), tableTo + (long) index * tableBytes, tableBytes);
				copiedOne++;
			}
		}
		if (dirtyEnd[slot] <= n)
			dirtyEnd[slot] = 0;
		// (those not written: what this frame writes after the run may be where they go)
		for (int index = n; index < count; index++)
			mark(slot, index);
		whole[slot] = false;
		slotPlaces[slot] = placesVersion;
	}

	/** Gives an instance its number, keeping its mask. */
	private static void number(long instance, int number) {
		MemoryUtil.memPutInt(instance + NUMBER_AND_MASK, MemoryUtil.memGetInt(instance + NUMBER_AND_MASK) & 0xFF000000 | number & 0xFFFFFF);
	}

	/** An entry has changed: no frame's region has it as it is now. */
	private void changed(int index) {
		for (int slot = 0; slot < frames; slot++)
			mark(slot, index);
	}

	private void mark(int slot, int index) {
		dirty[slot][index >> 6] |= 1L << index;
		dirtyEnd[slot] = Math.max(dirtyEnd[slot], index + 1);
	}

	/** Twice the room, up to the most it may hold; false when it holds that many already. */
	private boolean grow() {
		if (capacity >= most)
			return false;
		int larger = Math.min(capacity * 2, most);
		instances = MemoryUtil.nmemRealloc(instances, (long) larger * INSTANCE_BYTES);
		table = MemoryUtil.nmemRealloc(table, (long) larger * tableBytes);
		keys = Arrays.copyOf(keys, larger);
		if (sections) {
			blockX = Arrays.copyOf(blockX, larger);
			blockY = Arrays.copyOf(blockY, larger);
			blockZ = Arrays.copyOf(blockZ, larger);
		} else {
			worldX = Arrays.copyOf(worldX, larger);
			worldY = Arrays.copyOf(worldY, larger);
			worldZ = Arrays.copyOf(worldZ, larger);
		}
		for (int slot = 0; slot < frames; slot++)
			dirty[slot] = Arrays.copyOf(dirty[slot], larger + 63 >> 6);
		capacity = larger;
		return true;
	}

	/** Lets go of its memory; it is not used after. */
	void close() {
		MemoryUtil.nmemFree(instances);
		MemoryUtil.nmemFree(table);
		instances = table = 0;
	}
}
