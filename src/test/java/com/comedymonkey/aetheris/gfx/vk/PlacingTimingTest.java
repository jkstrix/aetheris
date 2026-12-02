package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.StructureBook;
import com.comedymonkey.aetheris.terrain.SunTracer;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * What placing the structures in the top level costs on the CPU (RT25, docs/phases/15-placing-the-top-level.md), before
 * and after, for the world the card measured: about 4,000 sections and 420 patches of far terrain, with the entities and
 * the block entities (one instance each); a still camera, one moving within its block, one crossing a block's edge every
 * frame, and a still camera with thirty sections built anew every frame.
 * <p>
 * "Before" is the tracer's placing as it was, copied here step for step (TracedSun.trace's placing, place, placeFar and
 * Shapes.place as they stood at 0c12fb5), with LWJGL's struct wrappers stood in for by objects of the same kind, as the
 * Vulkan binding's classes cannot be loaded in the unit tests. "After" is the placing as it now is, through the tracer's
 * own PlacedRun, bringUpToDate and bringFarUpToDate. Both write into three frames' regions of ordinary memory: on the card
 * these are mapped memory the GPU reads, which may be slower to write (see the note). The figures are printed (in the test
 * report's output) and kept in build/minecraft-junit/build/placing-timing.txt (the tests run in build/minecraft-junit);
 * the test holds only that after is well under before, and that both put the same instances in the top level. The
 * timing is asserted only in a run of measuring ({@code AETHERIS_MEASURE=1}, as the other measurements are; review
 * TD13): on a machine also running the game or other builds a median of wall-clock times can miss with nothing wrong.
 * That both place the same instances is held in every run.
 */
class PlacingTimingTest {
	private static final int MOST = 65536, FRAMES = 3, INSTANCE = PlacedRun.INSTANCE_BYTES, ENTRY = 32, MASK_TERRAIN = 0x01, MASK_FAR = 0x20;
	private static final int SECTIONS = 4000, PATCHES = 420, CHANGED = 30;
	private final List<Long> allocated = new ArrayList<>();

	private long allocate(long bytes) {
		long at = MemoryUtil.nmemCalloc(1, bytes);
		allocated.add(at);
		return at;
	}

	@AfterEach
	void free() {
		allocated.forEach(MemoryUtil::nmemFree);
	}

	/** The world: the tracer's books of sections and far terrain, as they stand once built, and the frames' regions. */
	private final class World {
		final StructureBook<Object, TracedSun.Held> sections = StructureBook.inPlace(FRAMES, payload -> {}, built -> {});
		final StructureBook<Object, TracedSun.Held> moving = StructureBook.moving(FRAMES, payload -> {}, built -> {});
		final StructureBook<Object, TracedSun.Held> far = StructureBook.moving(FRAMES, payload -> {}, built -> {});
		final Long2IntOpenHashMap farHow = new Long2IntOpenHashMap(), farSize = new Long2IntOpenHashMap();
		final long[] sectionKeys = new long[SECTIONS];
		final long instances = allocate((long) MOST * INSTANCE * FRAMES), table = allocate((long) MOST * ENTRY * FRAMES);
		final long farFrames = allocate((long) TracedSun.FAR_FRAME_BYTES * FRAMES), farCover = allocate(2048);
		/** What the tracer marks as touched as sections and patches are stored and built (for after). */
		final LongOpenHashSet sectionsTouched = new LongOpenHashSet(), farTouched = new LongOpenHashSet();
		final Random random = new Random(42);
		long nextStructure = 0x1000;

		World() {
			LongOpenHashSet taken = new LongOpenHashSet();
			for (int i = 0; i < SECTIONS;) {
				long key = SectionKey.pack(62 + random.nextInt(49) - 24, random.nextInt(10) - 2, -125 + random.nextInt(49) - 24);
				if (taken.add(key))
					sectionKeys[i++] = key;
			}
			for (long key : sectionKeys)
				build(key);
			for (int i = 0; i < PATCHES; i++) {
				int level = i % 4, blocks = com.comedymonkey.aetheris.far.render.FarMesher.COLUMNS << level;
				long patch = 1_000_000L + i;
				far.store(patch, "mesh");
				far.built(far.nextPending(), held(patch));
				far.place(patch, TracedSun.farPlacement(level, 1000 + (long) (random.nextInt(40) - 20) * blocks, -2000 + (long) (random.nextInt(40) - 20) * blocks));
				farHow.put(patch, i % 5 == 0 ? SunTracer.FAR_PARTLY_COVERED : SunTracer.FAR_WHOLE);
				farSize.put(patch, blocks);
				farTouched.add(patch);
			}
		}

		TracedSun.Held held(long key) {
			TracedSun.Held one = new TracedSun.Held();
			one.key = key;
			one.structureAddress = nextStructure += 0x100;
			one.meshAddress = one.structureAddress * 7;
			one.holedFirst = 24;
			one.kinds = 0b0100;
			one.tintAddress = key % 3 == 0 ? one.structureAddress * 5 : 0;
			return one;
		}

		/** A section stored and built anew, as sectionStored and build do it, with what they mark as touched. */
		void build(long key) {
			sections.store(key, "mesh");
			sectionsTouched.add(key);
			sections.built(sections.nextPending(), held(key));
			sectionsTouched.add(key);
		}

		long instances(int slot) {
			return instances + (long) slot * MOST * INSTANCE;
		}

		long table(int slot) {
			return table + (long) slot * MOST * ENTRY;
		}
	}

	/** The camera this frame, as the tracer is given it. */
	private record Camera(double x, double y, double z) {
		int blockX() {
			return (int) Math.floor(x);
		}

		int blockY() {
			return (int) Math.floor(y);
		}

		int blockZ() {
			return (int) Math.floor(z);
		}

		float inX() {
			return (float) (x - blockX());
		}

		float inY() {
			return (float) (y - blockY());
		}

		float inZ() {
			return (float) (z - blockZ());
		}
	}

	/** One way of placing: a frame's placing, into the frame slot's regions; how many instances there are. */
	private interface Placing {
		int place(int slot, Camera camera);
	}

	// ---- the shapes and far terrain's frame, the same before and after

	/** LWJGL's struct wrapper, as VkAccelerationStructureInstanceKHR.Buffer.get and transform() make one each time. */
	private static final class Wrapper {
		final long address;

		Wrapper(long address) {
			this.address = address;
		}
	}

	/** Shapes.place as it stands, for a set of shapes taken at {@code anchor}, with this structure. */
	private static boolean placeShapes(long instancesScratch, long tableScratch, int count, long structure, double[] anchor, Camera camera) {
		TracedSun.shapeEntry(tableScratch + (long) count * ENTRY, structure * 3);
		Wrapper instance = new Wrapper(instancesScratch + (long) count * INSTANCE);
		MemoryUtil.memSet(instance.address, 0, INSTANCE);
		Wrapper transform = new Wrapper(instance.address);
		MemoryUtil.memPutFloat(transform.address, 1);
		MemoryUtil.memPutFloat(transform.address + 3 * 4, (float) (anchor[0] - camera.x()));
		MemoryUtil.memPutFloat(transform.address + 5 * 4, 1);
		MemoryUtil.memPutFloat(transform.address + 7 * 4, (float) (anchor[1] - camera.y()));
		MemoryUtil.memPutFloat(transform.address + 10 * 4, 1);
		MemoryUtil.memPutFloat(transform.address + 11 * 4, (float) (anchor[2] - camera.z()));
		PlacedRunTest.lwjglNumber(instance.address, count);
		PlacedRunTest.lwjglMask(instance.address, 0x02);
		PlacedRunTest.lwjglFlags(instance.address, 0x01);
		MemoryUtil.memPutLong(instance.address + 56, structure);
		return true;
	}

	/** TracedSun.writeFarFrame as it stands. */
	private static void writeFarFrame(World world, int slot, Camera camera, int farPlaced) {
		long at = world.farFrames + (long) slot * TracedSun.FAR_FRAME_BYTES;
		MemoryUtil.memPutInt(at, camera.blockX());
		MemoryUtil.memPutInt(at + 4, camera.blockY());
		MemoryUtil.memPutInt(at + 8, camera.blockZ());
		MemoryUtil.memPutInt(at + 12, farPlaced > 0 ? 1 : 0);
		MemoryUtil.memPutFloat(at + 16, camera.inX());
		MemoryUtil.memPutFloat(at + 20, camera.inY());
		MemoryUtil.memPutFloat(at + 24, camera.inZ());
		MemoryUtil.memPutFloat(at + 28, 96);
		MemoryUtil.memPutFloat(at + 32, 128);
		MemoryUtil.memPutFloat(at + 36, (float) (180 - camera.y()));
		MemoryUtil.memPutFloat(at + 40, 4096);
		MemoryUtil.memPutFloat(at + 44, 0);
		MemoryUtil.memCopy(world.farCover, at + 48, 2048);
	}

	private static final double[] ENTITIES = {1000.5, 71, -1999.5}, BLOCK_ENTITIES = {998, 64, -2003};

	// ---- before (0c12fb5)

	/** The placing as it was: every instance written anew every frame. */
	private final class Before implements Placing {
		private record FarShown(TracedSun.Held one, StructureBook.Placement where, int how, double distance) {}

		final World world;
		final long instancesScratch = allocate((long) MOST * INSTANCE), tableScratch = allocate((long) MOST * ENTRY);
		final List<FarShown> farShownNow = new ArrayList<>();
		int placedCount, placeRoom, farPlaced;

		Before(World world) {
			this.world = world;
		}

		private Wrapper place(TracedSun.Held one) {
			if (placedCount >= placeRoom)
				return null;
			TracedSun.tableEntry(tableScratch + (long) placedCount * ENTRY, one.meshAddress, one.holedFirst, one.kinds, one.tintAddress);
			Wrapper instance = new Wrapper(instancesScratch + (long) placedCount * INSTANCE);
			MemoryUtil.memSet(instance.address, 0, INSTANCE);
			PlacedRunTest.lwjglNumber(instance.address, placedCount);
			PlacedRunTest.lwjglMask(instance.address, MASK_TERRAIN);
			PlacedRunTest.lwjglFlags(instance.address, 0);
			MemoryUtil.memPutLong(instance.address + 56, one.structureAddress);
			placedCount++;
			return instance;
		}

		@Override
		public int place(int slot, Camera camera) {
			placedCount = 0;
			int shapes = 2;
			placeRoom = TracedSun.roomForSections(shapes, 0);
			world.moving.forEachShown((structure, one, where) -> {
				Wrapper instance = place(one);
				if (instance != null)
					TracedSun.placeMoving(new Wrapper(instance.address).address, where, camera.x(), camera.y(), camera.z());
			});
			// (sectionsLeftOut: all fit, as here)
			LongOpenHashSet out = world.sections.builtCount() <= TracedSun.roomForSections(shapes, placedCount) ? null : new LongOpenHashSet();
			int blockX = camera.blockX(), blockY = camera.blockY(), blockZ = camera.blockZ();
			float inX = camera.inX(), inY = camera.inY(), inZ = camera.inZ();
			world.sections.forEachShown((section, one, unplaced) -> {
				if (out != null && out.contains(section))
					return;
				Wrapper instance = place(one);
				if (instance != null)
					TracedSun.placeSection(new Wrapper(instance.address).address, section, blockX, blockY, blockZ, inX, inY, inZ);
			});
			int count = placedCount;
			if (placeShapes(instancesScratch, tableScratch, count, 0xE0, ENTITIES, camera))
				count++;
			if (placeShapes(instancesScratch, tableScratch, count, 0xF0, BLOCK_ENTITIES, camera))
				count++;
			count = placeFar(count, camera);
			writeFarFrame(world, slot, camera, farPlaced);
			MemoryUtil.memCopy(instancesScratch, world.instances(slot), (long) count * INSTANCE);
			MemoryUtil.memCopy(tableScratch, world.table(slot), (long) count * ENTRY);
			return count;
		}

		private int placeFar(int count, Camera camera) {
			farPlaced = 0;
			farShownNow.clear();
			double cameraX = camera.x(), cameraY = camera.y(), cameraZ = camera.z();
			world.far.forEachShown((patch, one, where) -> {
				int how = world.farHow.get(patch);
				if (how == SunTracer.FAR_HIDDEN)
					return;
				double size = world.farSize.get(patch), dx = Math.max(Math.max(where.x() - cameraX, cameraX - where.x() - size), 0),
					dz = Math.max(Math.max(where.z() - cameraZ, cameraZ - where.z() - size), 0);
				farShownNow.add(new FarShown(one, where, how, dx * dx + dz * dz));
			});
			farShownNow.sort(java.util.Comparator.comparingDouble(FarShown::distance));
			for (FarShown shown : farShownNow) {
				if (count >= MOST)
					break;
				TracedSun.tableEntry(tableScratch + (long) count * ENTRY, shown.one().meshAddress, 0, shown.one().kinds, 0);
				Wrapper instance = new Wrapper(instancesScratch + (long) count * INSTANCE);
				MemoryUtil.memSet(instance.address, 0, INSTANCE);
				TracedSun.placeScaled(new Wrapper(instance.address).address, shown.where(), cameraX, cameraY, cameraZ);
				PlacedRunTest.lwjglNumber(instance.address, count);
				PlacedRunTest.lwjglMask(instance.address, MASK_FAR);
				PlacedRunTest.lwjglFlags(instance.address, shown.how() == SunTracer.FAR_PARTLY_COVERED ? 0x08 : 0x04);
				MemoryUtil.memPutLong(instance.address + 56, shown.one().structureAddress);
				count++;
				farPlaced++;
			}
			return count;
		}
	}

	// ---- after

	/** The placing as it is now (TracedSun.trace's placing and placeFar), through the tracer's own parts. */
	private final class After implements Placing {
		final World world;
		final long instancesScratch = allocate((long) MOST * INSTANCE), tableScratch = allocate((long) MOST * ENTRY);
		final PlacedRun sectionRun = new PlacedRun(true, MOST, ENTRY, FRAMES), farRun = new PlacedRun(false, MOST, ENTRY, FRAMES);
		LongOpenHashSet leftOutApplied;
		int placedCount, placeRoom, farPlaced;

		After(World world) {
			this.world = world;
		}

		@Override
		public int place(int slot, Camera camera) {
			long instancesRegion = world.instances(slot), tableRegion = world.table(slot);
			int shapes = 2;
			placeRoom = TracedSun.roomForSections(shapes, 0);
			int[] shown = {0};
			world.moving.forEachShown((structure, one, where) -> shown[0]++);
			int movingPlaced = Math.min(shown[0], placeRoom);
			LongOpenHashSet out = world.sections.builtCount() <= TracedSun.roomForSections(shapes, movingPlaced) ? null : new LongOpenHashSet();
			sectionRun.camera(camera.blockX(), camera.blockY(), camera.blockZ(), camera.inX(), camera.inY(), camera.inZ(), camera.x(), camera.y(), camera.z());
			leftOutApplied = TracedSun.bringUpToDate(sectionRun, world.sections, world.sectionsTouched, out, leftOutApplied, MASK_TERRAIN);
			int count = sectionRun.count();
			sectionRun.writeTo(slot, count, instancesRegion, tableRegion);
			// placeFar
			int room = TracedSun.roomForSections(shapes, movingPlaced);
			farRun.camera(0, 0, 0, 0, 0, 0, camera.x(), camera.y(), camera.z());
			farRun.moveTo(count);
			TracedSun.bringFarUpToDate(farRun, world.far, world.farHow, world.farTouched);
			int fits = Math.max(Math.min(farRun.count(), room - count), 0);
			if (fits < farRun.count()) {
				int[] order = TracedSun.nearestFirst(farRun, world.far, world.farSize, camera.x(), camera.z());
				if (order != null)
					farRun.reorder(order);
			}
			farRun.writeTo(slot, fits, instancesRegion, tableRegion);
			farPlaced = fits;
			count += fits;
			// the moving structures and the shapes after them
			int movingFrom = count;
			placedCount = count;
			world.moving.forEachShown((structure, one, where) -> {
				throw new AssertionError("no moving structures here");
			});
			count = placedCount;
			if (placeShapes(instancesScratch, tableScratch, count, 0xE0, ENTITIES, camera))
				count++;
			if (placeShapes(instancesScratch, tableScratch, count, 0xF0, BLOCK_ENTITIES, camera))
				count++;
			writeFarFrame(world, slot, camera, farPlaced);
			MemoryUtil.memCopy(instancesScratch + (long) movingFrom * INSTANCE, instancesRegion + (long) movingFrom * INSTANCE, (long) (count - movingFrom) * INSTANCE);
			MemoryUtil.memCopy(tableScratch + (long) movingFrom * ENTRY, tableRegion + (long) movingFrom * ENTRY, (long) (count - movingFrom) * ENTRY);
			return count;
		}

		void close() {
			sectionRun.close();
			farRun.close();
		}
	}

	// ---- the cases

	private enum Case {
		STILL("a still camera"), WITHIN_A_BLOCK("a camera moving within its block"), ACROSS_BLOCKS("a camera crossing a block's edge every frame"),
		THIRTY_CHANGED("a still camera, 30 sections built anew every frame");

		final String said;

		Case(String said) {
			this.said = said;
		}

		Camera camera(int frame) {
			return switch (this) {
				case STILL, THIRTY_CHANGED -> new Camera(1000.3, 70.6, -2000.2);
				// (a thousandth of a block a frame, never leaving the block)
				case WITHIN_A_BLOCK -> new Camera(1000.1 + (frame % 800) * 0.001, 70.6, -2000.2 + (frame % 700) * 0.001);
				// (a block and a quarter a frame, back and forth over 64 blocks)
				case ACROSS_BLOCKS -> new Camera(968 + Math.abs((frame * 1.25) % 128 - 64), 70.6, -2000.2);
			};
		}
	}

	/** Runs {@code frames} frames of a case; the placing's time each frame, in nanoseconds. */
	private static long[] run(World world, Placing placing, Case what, int firstFrame, int frames) {
		long[] spent = new long[frames];
		for (int i = 0; i < frames; i++) {
			int frame = firstFrame + i;
			if (what == Case.THIRTY_CHANGED)
				for (int c = 0; c < CHANGED; c++)
					world.build(world.sectionKeys[world.random.nextInt(SECTIONS)]);
			Camera camera = what.camera(frame);
			long started = System.nanoTime();
			placing.place(frame % FRAMES, camera);
			spent[i] = System.nanoTime() - started;
		}
		return spent;
	}

	private static double median(long[] spent) {
		long[] sorted = spent.clone();
		Arrays.sort(sorted);
		return sorted[sorted.length / 2] / 1000.0;
	}

	private static double mean(long[] spent) {
		return Arrays.stream(spent).average().orElse(0) / 1000.0;
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
	void placingCostsAFractionOfWhatItDidInEveryCase() throws IOException {
		int warm = 4000, measured = 4000;
		StringBuilder said = new StringBuilder(String.format(Locale.ROOT, "Placing the top level: %d sections, %d far patches, 2 shapes; microseconds a frame%n", SECTIONS,
			PATCHES));
		Map<Case, double[]> results = new HashMap<>();
		for (Case what : Case.values()) {
			World beforeWorld = new World();
			Before before = new Before(beforeWorld);
			run(beforeWorld, before, what, 0, warm);
			long[] beforeSpent = run(beforeWorld, before, what, warm, measured);
			World afterWorld = new World();
			After after = new After(afterWorld);
			run(afterWorld, after, what, 0, warm);
			long[] afterSpent = run(afterWorld, after, what, warm, measured);
			after.close();
			results.put(what, new double[] {median(beforeSpent), median(afterSpent)});
			said.append(String.format(Locale.ROOT, "  %-55s before: median %7.1f, mean %7.1f   after: median %6.1f, mean %6.1f%n", what.said, median(beforeSpent), mean(beforeSpent),
				median(afterSpent), mean(afterSpent)));
		}
		System.out.print(said);
		Path to = Path.of("build", "placing-timing.txt");
		Files.createDirectories(to.getParent());
		Files.writeString(to, said);
		for (Case what : Case.values())
			assertTrue(results.get(what)[1] * 2 < results.get(what)[0], what.said + ": after should be well under before: " + Arrays.toString(results.get(what)));
	}

	/**
	 * Every instance in a frame's region, by its structure: its bytes with its number left out (the order differs between
	 * before and after, and so the numbers), and its table entry. Each instance's number must be where it is.
	 */
	private static Map<Long, String> placedBy(World world, int slot, int count) {
		Map<Long, String> placed = new HashMap<>();
		for (int i = 0; i < count; i++) {
			long instance = world.instances(slot) + (long) i * INSTANCE, entry = world.table(slot) + (long) i * ENTRY;
			assertEquals(i, PlacedRunTest.number(instance), "instance " + i + "'s number, by which the shader finds its entry");
			StringBuilder bytes = new StringBuilder();
			for (int b = 0; b < INSTANCE; b++)
				if (b < 48 || b > 50)
					bytes.append(String.format("%02x", MemoryUtil.memGetByte(instance + b)));
			bytes.append('|');
			for (int b = 0; b < ENTRY; b++)
				bytes.append(String.format("%02x", MemoryUtil.memGetByte(entry + b)));
			placed.put(MemoryUtil.memGetLong(instance + 56), bytes.toString());
		}
		assertEquals(count, placed.size(), "every instance a structure of its own");
		return placed;
	}

	@Test
	void afterPutsTheSameInstancesInTheTopLevelAsBeforeFrameByFrame() {
		World beforeWorld = new World(), afterWorld = new World();
		Before before = new Before(beforeWorld);
		After after = new After(afterWorld);
		int frame = 0;
		try {
			for (Case what : Case.values())
				for (int i = 0; i < 40; i++, frame++) {
					// the same changes in both worlds: the same random numbers
					if (what == Case.THIRTY_CHANGED || i % 7 == 3)
						for (int c = 0; c < CHANGED; c++) {
							int which = beforeWorld.random.nextInt(SECTIONS);
							afterWorld.random.nextInt(SECTIONS);
							beforeWorld.build(beforeWorld.sectionKeys[which]);
							afterWorld.build(afterWorld.sectionKeys[which]);
						}
					// and now and then a section let go of, and far terrain shown otherwise
					if (i % 11 == 5) {
						long key = beforeWorld.sectionKeys[i * 37 % SECTIONS];
						beforeWorld.sections.release(key);
						afterWorld.sections.release(key);
						afterWorld.sectionsTouched.add(key);
						long patch = 1_000_000L + i * 13 % PATCHES;
						int how = beforeWorld.farHow.get(patch) == SunTracer.FAR_WHOLE ? SunTracer.FAR_HIDDEN : SunTracer.FAR_WHOLE;
						beforeWorld.farHow.put(patch, how);
						afterWorld.farHow.put(patch, how);
						afterWorld.farTouched.add(patch);
					}
					Camera camera = what.camera(frame);
					int slot = frame % FRAMES;
					int beforeCount = before.place(slot, camera), afterCount = after.place(slot, camera);
					assertEquals(beforeCount, afterCount, what.said + ", frame " + frame + ": how many instances");
					assertEquals(placedBy(beforeWorld, slot, beforeCount), placedBy(afterWorld, slot, afterCount), what.said + ", frame " + frame + ": the same instances");
				}
		} finally {
			after.close();
		}
	}
}
