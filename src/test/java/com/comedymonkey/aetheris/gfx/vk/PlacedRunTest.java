package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.StructureBook;
import com.comedymonkey.aetheris.terrain.SunTracer;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The top-level structure's instances kept from frame to frame (PlacedRun; RT25, docs/phases/15-placing-the-top-level.md),
 * checked without a graphics card: that each instance is to the bit what was written for it before, when every instance
 * was written anew every frame; that each frame's region of the instance and table buffers holds exactly what that frame
 * is to trace, whatever happened in the frames between (sections stored, let go of, built, compacted, left out at the
 * limit, the camera still, moving within a block or across blocks, far terrain shown otherwise); and that a frame writes
 * nothing where nothing has changed.
 */
class PlacedRunTest {
	private static final int INSTANCE = PlacedRun.INSTANCE_BYTES, ENTRY = 32, FRAMES = 3, MASK_TERRAIN = 0x01, MASK_FAR = 0x20;
	private final List<Long> allocated = new ArrayList<>();
	private final List<PlacedRun> runs = new ArrayList<>();

	private long allocate(long bytes) {
		long at = MemoryUtil.nmemCalloc(1, bytes);
		allocated.add(at);
		return at;
	}

	private PlacedRun run(boolean sections, int most) {
		PlacedRun run = new PlacedRun(sections, most, ENTRY, FRAMES);
		runs.add(run);
		return run;
	}

	@AfterEach
	void free() {
		allocated.forEach(MemoryUtil::nmemFree);
		runs.forEach(PlacedRun::close);
	}

	/** A section's instance and entry as the tracer wrote them before RT25, every frame (RayScene.place, placeSection). */
	private static void sectionAsBefore(long instance, long entry, int number, long key, long structure, long mesh, int holedFirst, int kinds, long tints,
		int blockX, int blockY, int blockZ, float inX, float inY, float inZ) {
		RayScene.tableEntry(entry, mesh, holedFirst, kinds, tints);
		MemoryUtil.memSet(instance, 0, INSTANCE);
		lwjglNumber(instance, number);
		lwjglMask(instance, MASK_TERRAIN);
		lwjglFlags(instance, 0);
		MemoryUtil.memPutLong(instance + 56, structure);
		// (the transform is the instance's first field)
		RayScene.placeSection(instance, key, blockX, blockY, blockZ, inX, inY, inZ);
	}

	/** A far patch's as the tracer wrote them before RT25, every frame (RayScene.placeFar, placeScaled). */
	private static void farAsBefore(long instance, long entry, int number, StructureBook.Placement where, int flags, long structure, long mesh, int kinds,
		double cameraX, double cameraY, double cameraZ) {
		RayScene.tableEntry(entry, mesh, 0, kinds, 0);
		MemoryUtil.memSet(instance, 0, INSTANCE);
		RayScene.placeScaled(instance, where, cameraX, cameraY, cameraZ);
		lwjglNumber(instance, number);
		lwjglMask(instance, MASK_FAR);
		lwjglFlags(instance, flags);
		MemoryUtil.memPutLong(instance + 56, structure);
	}

	// LWJGL 3.3.3's setters for an instance's two packed words, as its VkAccelerationStructureInstanceKHR has them (read
	// with javap: ninstanceCustomIndex, nmask, nflags). The struct class cannot be loaded in the unit tests (the Vulkan
	// binding is in another class loader than LWJGL's own library); TracedSun checks on the card, at start-up, that it
	// packs them as PlacedRun does.

	static void lwjglNumber(long instance, int value) {
		MemoryUtil.memPutInt(instance + 48, MemoryUtil.memGetInt(instance + 48) & 0xFF000000 | value & 0xFFFFFF);
	}

	static void lwjglMask(long instance, int value) {
		MemoryUtil.memPutInt(instance + 48, value << 24 | MemoryUtil.memGetInt(instance + 48) & 0xFFFFFF);
	}

	static void lwjglFlags(long instance, int value) {
		MemoryUtil.memPutInt(instance + 52, value << 24 | MemoryUtil.memGetInt(instance + 52) & 0xFFFFFF);
	}

	static int number(long instance) {
		return MemoryUtil.memGetInt(instance + 48) & 0xFFFFFF;
	}

	static int mask(long instance) {
		return MemoryUtil.memGetInt(instance + 48) >>> 24;
	}

	static int flags(long instance) {
		return MemoryUtil.memGetInt(instance + 52) >>> 24;
	}

	private static void assertSameBytes(long expected, long actual, int bytes, String what) {
		for (int i = 0; i < bytes; i++)
			if (MemoryUtil.memGetByte(expected + i) != MemoryUtil.memGetByte(actual + i))
				throw new AssertionError(what + ": byte " + i + " differs (" + MemoryUtil.memGetByte(expected + i) + " expected, " + MemoryUtil.memGetByte(actual + i) + ")");
	}

	// ---- to the bit what was written before

	@Test
	void aSectionsInstanceIsToTheBitWhatWasWrittenForItBeforeWhereverTheCameraIs() {
		Random random = new Random(11);
		PlacedRun run = run(true, 1 << 16);
		long instance = allocate(INSTANCE), entry = allocate(ENTRY);
		// near the world's middle, and out by its edge, where a float holds a block to only two places
		int[] outs = {0, 1_000, 30_000_000 - 64, -30_000_000 + 64};
		List<Long> keys = new ArrayList<>();
		for (int out : outs)
			for (int i = 0; i < 50; i++) {
				long key = SectionKey.pack((out >> 4) + random.nextInt(65) - 32, random.nextInt(24) - 4, (-out >> 4) + random.nextInt(65) - 32);
				if (!keys.contains(key))
					keys.add(key);
			}
		for (int round = 0; round < 40; round++) {
			int out = outs[round % outs.length];
			int blockX = out + random.nextInt(200) - 100, blockY = random.nextInt(300) - 64, blockZ = -out + random.nextInt(200) - 100;
			float inX = random.nextFloat(), inY = round % 7 == 0 ? 0 : random.nextFloat(), inZ = round % 5 == 0 ? Math.nextDown(1f) : random.nextFloat();
			run.camera(blockX, blockY, blockZ, inX, inY, inZ, blockX + inX, blockY + inY, blockZ + inZ);
			// (put some in again, as built anew, after the camera has moved: placed for this frame too)
			for (int i = 0; i < 20; i++) {
				long key = keys.get(random.nextInt(keys.size()));
				run.putSection(key, MASK_TERRAIN, key * 31 + 7, key * 17, 12, 0b100100, round % 2 == 0 ? 0 : key * 5);
			}
			for (int i = 0; i < run.count(); i++) {
				long key = run.key(i);
				long[] fields = {MemoryUtil.memGetLong(run.instance(i) + 56), MemoryUtil.memGetLong(run.tableEntry(i)), MemoryUtil.memGetLong(run.tableEntry(i) + 16)};
				sectionAsBefore(instance, entry, i, key, fields[0], fields[1], 12, 0b100100, fields[2], blockX, blockY, blockZ, inX, inY, inZ);
				assertSameBytes(instance, run.instance(i), INSTANCE, "round " + round + ", section " + i);
				assertSameBytes(entry, run.tableEntry(i), ENTRY, "round " + round + ", section " + i + "'s entry");
			}
		}
	}

	@Test
	void aFarPatchsInstanceIsToTheBitWhatWasWrittenForItBefore() {
		Random random = new Random(5);
		PlacedRun run = run(false, 1 << 16);
		long instance = allocate(INSTANCE), entry = allocate(ENTRY);
		List<StructureBook.Placement> places = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			int level = i % 4, blocks = com.comedymonkey.aetheris.far.render.FarMesher.COLUMNS << level;
			long base = i % 2 == 0 ? 0 : 29_999_000;
			places.add(RayScene.farPlacement(level, base + (long) (random.nextInt(40) - 20) * blocks, -base + (long) (random.nextInt(40) - 20) * blocks));
		}
		for (int round = 0; round < 20; round++) {
			double x = (round % 2 == 0 ? 0 : 29_999_000) + random.nextDouble() * 500, y = 70 + random.nextDouble() * 50, z = -(round % 2 == 0 ? 0 : 29_999_000) + random.nextDouble() * 500;
			run.camera(0, 0, 0, 0, 0, 0, x, y, z);
			for (int i = 0; i < 10; i++) {
				int which = random.nextInt(places.size());
				int flags = which % 3 == 0 ? 0x20 : 0x10;
				run.putPlaced(which, places.get(which), MASK_FAR, flags, 1000L + which, 2000L * which, 0, 3, 0);
			}
			for (int i = 0; i < run.count(); i++) {
				int which = (int) run.key(i);
				farAsBefore(instance, entry, i, places.get(which), which % 3 == 0 ? 0x20 : 0x10, 1000L + which, 2000L * which, 3, x, y, z);
				assertSameBytes(instance, run.instance(i), INSTANCE, "round " + round + ", patch " + i);
				assertSameBytes(entry, run.tableEntry(i), ENTRY, "round " + round + ", patch " + i + "'s entry");
			}
		}
	}

	@Test
	void theCameraCrossingABlocksEdgeMovesEverySectionByWhatItMovedWithNoSlip() {
		// (the places are relative to the camera as they always were: a frame either side of a block's edge must agree on
		// where a section is in the world to within a float's step there, as with a camera moving within a block)
		PlacedRun run = run(true, 64);
		long key = SectionKey.pack(1_874_999, 5, -1_874_999);
		run.putSection(key, MASK_TERRAIN, 1, 2, 0, 0, 0);
		int edge = 29_999_983;
		double[] cameras = {edge - 0.25, edge - 1e-3, edge - 1e-6, edge, edge + 1e-6, edge + 1e-3, edge + 0.25};
		for (double cameraX : cameras) {
			int block = (int) Math.floor(cameraX);
			float in = (float) (cameraX - block);
			run.camera(block, 70, -edge, in, 0.5f, 0, cameraX, 70.5, -edge);
			double placed = MemoryUtil.memGetFloat(run.instance(0) + 12), world = placed + cameraX;
			double wanted = SectionKey.x(key) * 16.0 + com.comedymonkey.aetheris.mesh.TerrainVertex.POSITION_MIN;
			assertEquals(wanted, world, Math.ulp((float) placed) + Math.ulp(in), "the section's corner, in the world, with the camera at " + cameraX);
		}
	}

	// ---- each frame's region

	/** Three frames' regions as the GPU reads them, and what is written after the runs in each (the moving structures, the shapes). */
	private final class Regions {
		final int most;
		final long instances, table;

		Regions(int most) {
			this.most = most;
			instances = allocate((long) most * INSTANCE * FRAMES);
			table = allocate((long) most * ENTRY * FRAMES);
		}

		long instances(int slot) {
			return instances + (long) slot * most * INSTANCE;
		}

		long table(int slot) {
			return table + (long) slot * most * ENTRY;
		}

		/** Writes rubbish over a slot's region from instance {@code from} on, as the moving structures and shapes are. */
		void scribble(int slot, int from, int count) {
			MemoryUtil.memSet(instances(slot) + (long) from * INSTANCE, 0x5A, (long) count * INSTANCE);
			MemoryUtil.memSet(table(slot) + (long) from * ENTRY, 0x5A, (long) count * ENTRY);
		}

		/** That slot {@code slot}'s region holds the run's first {@code placed} entries from instance {@code base} on, as they are now. */
		void assertHolds(int slot, PlacedRun run, int base, int placed, String when) {
			for (int i = 0; i < placed; i++) {
				assertSameBytes(run.instance(i), instances(slot) + (long) (base + i) * INSTANCE, INSTANCE, when + ": slot " + slot + "'s instance " + (base + i));
				assertSameBytes(run.tableEntry(i), table(slot) + (long) (base + i) * ENTRY, ENTRY, when + ": slot " + slot + "'s entry " + (base + i));
				assertEquals(base + i, number(instances(slot) + (long) (base + i) * INSTANCE),
					when + ": the instance's number, by which the shader finds its entry");
			}
		}
	}

	@Test
	void eachFramesRegionHoldsWhatThatFrameTracesWhateverHappenedInTheFramesBetween() {
		Random random = new Random(3);
		int most = 2048;
		Regions regions = new Regions(most);
		PlacedRun sections = run(true, most), far = run(false, most);
		List<Long> known = new ArrayList<>();
		for (int i = 0; i < 1500; i++)
			known.add(SectionKey.pack(random.nextInt(40) - 20, random.nextInt(8), random.nextInt(40) - 20));
		List<StructureBook.Placement> patches = new ArrayList<>();
		for (int i = 0; i < 300; i++)
			patches.add(RayScene.farPlacement(i % 3, (long) (random.nextInt(60) - 30) * 64, (long) (random.nextInt(60) - 30) * 64));
		int blockX = 3, blockY = 70, blockZ = -9;
		float inX = 0.5f, inY = 0.25f, inZ = 0.75f;
		for (int frame = 1; frame <= 600; frame++) {
			int slot = frame % FRAMES;
			// what happens between frames: the camera still, moving within its block, or across blocks; sections stored,
			// built, compacted (a new structure for the same key) or let go of; far terrain shown otherwise
			switch (random.nextInt(4)) {
				case 0 -> {}
				case 1 -> inX = Math.min(Math.nextDown(1f), inX + 0.01f);
				case 2 -> {
					blockX += random.nextInt(3) - 1;
					blockZ += 1;
					inZ = random.nextFloat();
				}
				default -> {
					blockY += random.nextInt(3) - 1;
					inY = random.nextFloat();
				}
			}
			sections.camera(blockX, blockY, blockZ, inX, inY, inZ, blockX + inX, blockY + inY, blockZ + inZ);
			far.camera(0, 0, 0, 0, 0, 0, blockX + (double) inX, blockY + (double) inY, blockZ + (double) inZ);
			int changes = frame < 5 ? 1200 : random.nextInt(5) == 0 ? random.nextInt(60) : 0;
			for (int i = 0; i < changes; i++) {
				long key = known.get(random.nextInt(known.size()));
				if (random.nextInt(3) == 0)
					sections.remove(key);
				else
					sections.putSection(key, MASK_TERRAIN, random.nextLong(), random.nextLong(), random.nextInt(100), random.nextInt(64), random.nextLong());
			}
			int farChanges = frame < 5 ? 250 : random.nextInt(8) == 0 ? random.nextInt(30) : 0;
			for (int i = 0; i < farChanges; i++) {
				int which = random.nextInt(patches.size());
				if (random.nextInt(4) == 0)
					far.remove(which);
				else
					far.putPlaced(which, patches.get(which), MASK_FAR, random.nextBoolean() ? 0x10 : 0x20, random.nextLong(), random.nextLong(), 0, 3, 0);
			}
			// now and then not room for all of far terrain: the nearest first (any order will do for the test)
			int farRoom = random.nextInt(10) == 0 ? random.nextInt(far.count() + 1) : far.count();
			if (farRoom < far.count() && random.nextBoolean()) {
				int[] order = new int[far.count()];
				for (int i = 0; i < order.length; i++)
					order[i] = order.length - 1 - i;
				far.reorder(order);
			}
			// (the other frames' regions are still the GPU's: nothing of theirs may change)
			long othersBefore = MemoryUtil.nmemAlloc((long) most * (INSTANCE + ENTRY) * FRAMES);
			MemoryUtil.memCopy(regions.instances, othersBefore, (long) most * INSTANCE * FRAMES);
			MemoryUtil.memCopy(regions.table, othersBefore + (long) most * INSTANCE * FRAMES, (long) most * ENTRY * FRAMES);
			sections.writeTo(slot, sections.count(), regions.instances(slot), regions.table(slot));
			far.moveTo(sections.count());
			far.writeTo(slot, farRoom, regions.instances(slot), regions.table(slot));
			int tail = sections.count() + farRoom;
			regions.scribble(slot, tail, Math.min(3 + random.nextInt(20), most - tail));
			String when = "frame " + frame;
			regions.assertHolds(slot, sections, 0, sections.count(), when);
			regions.assertHolds(slot, far, sections.count(), farRoom, when);
			for (int other = 0; other < FRAMES; other++)
				if (other != slot) {
					assertSameBytes(othersBefore + (long) other * most * INSTANCE, regions.instances(other), most * INSTANCE, when + ": slot " + other + "'s instances, in flight");
					assertSameBytes(othersBefore + (long) most * INSTANCE * FRAMES + (long) other * most * ENTRY, regions.table(other), most * ENTRY,
						when + ": slot " + other + "'s table, in flight");
				}
			MemoryUtil.nmemFree(othersBefore);
		}
	}

	/**
	 * Far terrain in a top-level structure of its own (RT-A4): its instances go to a region of their own from its first,
	 * each with the instance number of its table entry, which goes in the one table after the sections' as before; and
	 * each frame's regions hold, to the bit, what writeTo would have put in the main one, whatever happened between.
	 */
	@Test
	void farTerrainWrittenApartHoldsTheSameInstancesInItsOwnRegionAndItsEntriesInTheTable() {
		Random random = new Random(5);
		int most = 2048;
		Regions regions = new Regions(most), apart = new Regions(most);
		PlacedRun sections = run(true, most), far = run(false, most);
		List<StructureBook.Placement> patches = new ArrayList<>();
		for (int i = 0; i < 300; i++)
			patches.add(RayScene.farPlacement(i % 3, (long) (random.nextInt(60) - 30) * 64, (long) (random.nextInt(60) - 30) * 64));
		for (int frame = 1; frame <= 300; frame++) {
			int slot = frame % FRAMES;
			double cameraX = random.nextInt(4) == 0 ? random.nextDouble() * 100 : 5.5, cameraZ = -7.25;
			sections.camera(5, 70, -8, 0.5f, 0.25f, 0.75f, cameraX, 70.25, cameraZ);
			far.camera(0, 0, 0, 0, 0, 0, cameraX, 70.25, cameraZ);
			int changes = frame < 3 ? 400 : random.nextInt(5) == 0 ? random.nextInt(40) : 0;
			for (int i = 0; i < changes; i++) {
				long key = SectionKey.pack(random.nextInt(20) - 10, random.nextInt(8), random.nextInt(20) - 10);
				if (random.nextInt(3) == 0)
					sections.remove(key);
				else
					sections.putSection(key, MASK_TERRAIN, random.nextLong(), random.nextLong(), random.nextInt(100), random.nextInt(64), random.nextLong());
			}
			int farChanges = frame < 3 ? 250 : random.nextInt(6) == 0 ? random.nextInt(30) : 0;
			for (int i = 0; i < farChanges; i++) {
				int which = random.nextInt(patches.size());
				if (random.nextInt(4) == 0)
					far.remove(which);
				else
					far.putPlaced(which, patches.get(which), MASK_FAR, random.nextBoolean() ? 0x10 : 0x20, random.nextLong(), random.nextLong(), 0, 3, 0);
			}
			int farRoom = random.nextInt(10) == 0 ? random.nextInt(far.count() + 1) : far.count();
			sections.writeTo(slot, sections.count(), regions.instances(slot), regions.table(slot));
			far.moveTo(sections.count());
			far.writeApart(slot, farRoom, apart.instances(slot), regions.table(slot));
			String when = "frame " + frame;
			regions.assertHolds(slot, sections, 0, sections.count(), when);
			for (int i = 0; i < farRoom; i++) {
				// (what writeTo would have written where the main structure had them: the run as it is now, numbered from its first)
				assertSameBytes(far.instance(i), apart.instances(slot) + (long) i * INSTANCE, INSTANCE, when + ": far instance " + i + " in its own region");
				assertEquals(sections.count() + i, number(apart.instances(slot) + (long) i * INSTANCE), when + ": numbered by its table entry");
				assertSameBytes(far.tableEntry(i), regions.table(slot) + (long) (sections.count() + i) * ENTRY, ENTRY, when + ": far entry " + i + " in the table");
			}
		}
	}

	@Test
	void aStillCameraAndNothingChangedWriteNothingAfterEachFrameHasCaughtUp() {
		int most = 8192;
		Regions regions = new Regions(most);
		PlacedRun run = run(true, most);
		run.camera(0, 70, 0, 0.5f, 0.5f, 0.5f, 0.5, 70.5, 0.5);
		for (int x = 0; x < 40; x++)
			for (int z = 0; z < 50; z++)
				run.putSection(SectionKey.pack(x, 4, z), MASK_TERRAIN, 1, 2, 0, 0, 0);
		for (int frame = 0; frame < FRAMES; frame++)
			run.writeTo(frame % FRAMES, run.count(), regions.instances(frame % FRAMES), regions.table(frame % FRAMES));
		long whole = run.copiedWhole, one = run.copiedOne;
		assertEquals(FRAMES, whole, "each frame's region written whole once");
		for (int frame = FRAMES; frame < 100; frame++)
			run.writeTo(frame % FRAMES, run.count(), regions.instances(frame % FRAMES), regions.table(frame % FRAMES));
		assertEquals(whole, run.copiedWhole, "nothing written whole");
		assertEquals(one, run.copiedOne, "nothing written one by one");
		// thirty built anew: each frame's region has those thirty written, once
		for (int i = 0; i < 30; i++)
			run.putSection(SectionKey.pack(i, 4, 7), MASK_TERRAIN, 99, 2, 0, 0, 0);
		for (int frame = 100; frame < 110; frame++)
			run.writeTo(frame % FRAMES, run.count(), regions.instances(frame % FRAMES), regions.table(frame % FRAMES));
		assertEquals(one + 30 * FRAMES, run.copiedOne);
		assertEquals(whole, run.copiedWhole);
		for (int slot = 0; slot < FRAMES; slot++)
			regions.assertHolds(slot, run, 0, run.count(), "after the thirty");
		// the camera moves: the instances written whole, the table not at all
		run.camera(0, 70, 0, 0.6f, 0.5f, 0.5f, 0.6, 70.5, 0.5);
		run.writeTo(0, run.count(), regions.instances(0), regions.table(0));
		assertEquals(whole + 1, run.copiedWhole);
		regions.assertHolds(0, run, 0, run.count(), "after the camera moved");
	}

	@Test
	void aRunHoldsNoMoreThanItsMostAndGrowsToIt() {
		PlacedRun run = run(true, 3000);
		run.camera(0, 0, 0, 0, 0, 0, 0, 0, 0);
		for (int i = 0; i < 3000; i++)
			assertTrue(run.putSection(SectionKey.pack(i, 0, 0), MASK_TERRAIN, i, 0, 0, 0, 0), "room for " + i);
		assertTrue(!run.putSection(SectionKey.pack(5000, 0, 0), MASK_TERRAIN, 1, 0, 0, 0, 0), "no room past the most");
		assertTrue(run.putSection(SectionKey.pack(7, 0, 0), MASK_TERRAIN, 1, 0, 0, 0, 0), "one already in may be put in again");
		assertEquals(3000, run.count());
		for (int i = 0; i < 3000; i++)
			assertEquals(i == 7 ? 1 : i, MemoryUtil.memGetLong(run.instance(indexOf(run, SectionKey.pack(i, 0, 0))) + 56), "kept across growing: " + i);
	}

	private static int indexOf(PlacedRun run, long key) {
		for (int i = 0; i < run.count(); i++)
			if (run.key(i) == key)
				return i;
		throw new AssertionError("not in the run: " + key);
	}

	// ---- the tracer's books and the runs (RayScene.bringUpToDate, bringFarUpToDate, nearestFirst)

	private static RayScene.Held held(StructureBook<Object, RayScene.Held> book, long key, long structure) {
		RayScene.Held one = new RayScene.Held();
		one.key = key;
		one.structureAddress = structure;
		one.meshAddress = structure * 3;
		one.kinds = 1;
		one.holedFirst = 4;
		return one;
	}

	private static void build(StructureBook<Object, RayScene.Held> book, long key, long structure) {
		book.store(key, "mesh");
		book.built(book.nextPending(), held(book, key, structure));
	}

	@Test
	void theSectionsRunIsTheSectionsBuiltLessThoseLeftOutEachAsItIsNow() {
		StructureBook<Object, RayScene.Held> book = StructureBook.inPlace(FRAMES, payload -> {}, built -> {});
		PlacedRun run = run(true, 1 << 16);
		LongOpenHashSet touched = new LongOpenHashSet();
		run.camera(0, 64, 0, 0, 0, 0, 0, 64, 0);
		long a = SectionKey.pack(0, 4, 0), b = SectionKey.pack(1, 4, 0), c = SectionKey.pack(2, 4, 0), d = SectionKey.pack(9, 4, 0);
		for (long key : new long[] {a, b, c, d}) {
			build(book, key, key + 100);
			touched.add(key);
		}
		LongOpenHashSet applied = RayScene.bringUpToDate(run, book, touched, null, null, MASK_TERRAIN);
		assertNull(applied);
		assertEquals(4, run.count());
		assertTrue(touched.isEmpty(), "what was touched is dealt with");
		// stored again: shown no more until built (StructureBook.inPlace)
		book.store(b, "mesh");
		touched.add(b);
		applied = RayScene.bringUpToDate(run, book, touched, null, applied, MASK_TERRAIN);
		assertTrue(!run.contains(b));
		book.built(book.nextPending(), held(book, b, 555));
		touched.add(b);
		RayScene.bringUpToDate(run, book, touched, null, applied, MASK_TERRAIN);
		assertEquals(555, MemoryUtil.memGetLong(run.instance(indexOf(run, b)) + 56), "the new build's structure");
		// compacted: the same Held, a new structure (RayScene.compact)
		book.builtFor(c).structureAddress = 777;
		touched.add(c);
		RayScene.bringUpToDate(run, book, touched, null, applied, MASK_TERRAIN);
		assertEquals(777, MemoryUtil.memGetLong(run.instance(indexOf(run, c)) + 56), "the compacted copy, from the frame it is made");
		// at the limit d is left out, then a too; then none
		LongOpenHashSet out = new LongOpenHashSet(new long[] {d});
		applied = RayScene.bringUpToDate(run, book, touched, out, applied, MASK_TERRAIN);
		assertTrue(!run.contains(d) && run.contains(a) && run.count() == 3);
		LongOpenHashSet out2 = new LongOpenHashSet(new long[] {a});
		applied = RayScene.bringUpToDate(run, book, touched, out2, applied, MASK_TERRAIN);
		assertTrue(run.contains(d) && !run.contains(a) && run.count() == 3, "d back, a out");
		assertEquals(d + 100, MemoryUtil.memGetLong(run.instance(indexOf(run, d)) + 56));
		applied = RayScene.bringUpToDate(run, book, touched, null, applied, MASK_TERRAIN);
		assertEquals(4, run.count());
		// let go of
		book.release(a);
		touched.add(a);
		RayScene.bringUpToDate(run, book, touched, null, applied, MASK_TERRAIN);
		assertTrue(!run.contains(a) && run.count() == 3);
	}

	@Test
	void farTerrainsRunIsThePatchesBuiltPlacedAndNotHiddenEachAsItIsShown() {
		StructureBook<Object, RayScene.Held> book = StructureBook.moving(FRAMES, payload -> {}, built -> {});
		PlacedRun run = run(false, 1 << 16);
		LongOpenHashSet touched = new LongOpenHashSet();
		Long2IntOpenHashMap how = new Long2IntOpenHashMap();
		run.camera(0, 0, 0, 0, 0, 0, 10, 70, 10);
		for (long patch = 1; patch <= 3; patch++) {
			build(book, patch, patch * 10);
			touched.add(patch);
		}
		book.place(1, RayScene.farPlacement(0, 0, 0));
		book.place(2, RayScene.farPlacement(0, 64, 0));
		how.put(1, SunTracer.FAR_WHOLE);
		how.put(2, SunTracer.FAR_PARTLY_COVERED);
		how.put(3, SunTracer.FAR_WHOLE);
		assertTrue(RayScene.bringFarUpToDate(run, book, how, touched));
		assertEquals(2, run.count(), "3 is not placed");
		int whole = flags(run.instance(indexOf(run, 1))), partly = flags(run.instance(indexOf(run, 2)));
		assertEquals(org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_FORCE_OPAQUE_BIT_KHR, whole);
		assertEquals(org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_FORCE_NO_OPAQUE_BIT_KHR, partly);
		assertEquals(MASK_FAR, mask(run.instance(0)));
		how.put(1, SunTracer.FAR_HIDDEN);
		touched.add(1);
		RayScene.bringFarUpToDate(run, book, how, touched);
		assertTrue(!run.contains(1) && run.contains(2));
		// nearest first, over the ground to the nearest edge of each
		Long2IntOpenHashMap size = new Long2IntOpenHashMap();
		size.put(2, 64);
		size.put(4, 64);
		build(book, 4, 40);
		book.place(4, RayScene.farPlacement(0, -64, 0));
		how.put(4, SunTracer.FAR_WHOLE);
		touched.add(4);
		RayScene.bringFarUpToDate(run, book, how, touched);
		// the camera at x 10: patch 4 (-64 to 0) is 10 away, patch 2 (64 to 128) 54
		int[] order = RayScene.nearestFirst(run, book, size, 10, 10);
		long first = order == null ? run.key(0) : run.key(order[0]);
		assertEquals(4, first);
		if (order != null)
			run.reorder(order);
		assertNull(RayScene.nearestFirst(run, book, size, 10, 10), "in that order now");
	}
}
