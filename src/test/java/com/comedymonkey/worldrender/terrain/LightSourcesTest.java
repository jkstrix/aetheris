package com.comedymonkey.worldrender.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.memory.MemoryBudget;
import com.comedymonkey.worldrender.mesh.QuadWriter;
import com.comedymonkey.worldrender.mesh.SectionMesh;
import com.comedymonkey.worldrender.scene.SectionKey;
import com.comedymonkey.worldrender.testing.FakeDevice;

/** The streamer's record of each section's light-giving blocks. */
class LightSourcesTest {
	/** A world whose sections have the meshes the test gives them; a section given none has nothing to draw. */
	private static final class World implements TerrainStreamer.Source {
		final Map<Long, SectionMesh> meshes = new HashMap<>();

		@Override
		public Snapshot snapshot(long section) {
			SectionMesh mesh = meshes.get(section);
			return mesh == null ? Snapshot.EMPTY : new Snapshot(State.READY, () -> mesh);
		}
	}

	private record Light(double x, double y, double z, float reach, float red, float green, float blue) {}

	/** A mesh of one solid quad, with these light sources (seven numbers each), or none. */
	private static SectionMesh mesh(float... lights) {
		QuadWriter writer = new QuadWriter(4);
		for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
			writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
		ByteBuffer quad = writer.take();
		return new SectionMesh(quad, null, 1_000_000, lights.length == 0 ? null : lights);
	}

	private static void runUntilIdle(TerrainStreamer streamer) throws InterruptedException {
		for (int i = 0; i < 2000; i++) {
			streamer.frame();
			TerrainStreamer.Stats stats = streamer.stats();
			if (stats.building() == 0 && stats.waiting() == 0 && i > 2)
				return;
			Thread.sleep(1);
		}
		throw new AssertionError("the streamer never went idle: " + streamer.stats());
	}

	/** Every light the streamer reports near a place, in a fixed order. */
	private static List<Light> lightsNear(TerrainStreamer streamer, double x, double y, double z, double radius) {
		List<Light> found = new ArrayList<>();
		streamer.forEachLightNear(x, y, z, radius, (lx, ly, lz, reach, red, green, blue) -> found.add(new Light(lx, ly, lz, reach, red, green, blue)));
		found.sort(Comparator.comparingDouble(Light::x).thenComparingDouble(Light::y).thenComparingDouble(Light::z));
		return found;
	}

	private static TerrainStreamer streamer(World world) {
		return new TerrainStreamer(new FakeDevice(new MemoryBudget(1 << 30)), world);
	}

	@Test
	void aStreamerWithNoSectionsHasNoLights() {
		try (TerrainStreamer streamer = streamer(new World())) {
			assertEquals(List.of(), lightsNear(streamer, 0, 0, 0, 1000));
		}
	}

	@Test
	void lightsAreReportedWhereTheyAreInTheWorld() throws InterruptedException {
		World world = new World();
		long section = SectionKey.pack(2, -1, -3), origin = SectionKey.pack(0, 0, 0);
		world.meshes.put(section, mesh(1.5f, 2.5f, 3.5f, 14, 1, 0.5f, 0.25f, 15.5f, 0.5f, 8.5f, 7, 0.2f, 0.4f, 0.6f));
		world.meshes.put(origin, mesh(4.5f, 5.5f, 6.5f, 15, 1, 1, 1));
		try (TerrainStreamer streamer = streamer(world)) {
			streamer.markDirty(section);
			streamer.markDirty(origin);
			runUntilIdle(streamer);
			// a section's corner is sixteen times its coordinates: (32, -16, -48) here
			assertEquals(List.of(new Light(4.5, 5.5, 6.5, 15, 1, 1, 1), new Light(33.5, -13.5, -44.5, 14, 1, 0.5f, 0.25f),
				new Light(47.5, -15.5, -39.5, 7, 0.2f, 0.4f, 0.6f)), lightsNear(streamer, 20, -8, -20, 64));
		}
	}

	/**
	 * Asked for the lights within 10 blocks of a place, the streamer must give every light whose own reach (15 blocks at
	 * most) comes within that, on every side; and must not go through sections too far away for that.
	 */
	@Test
	void aSectionFarAwayIsSkippedButOneWhoseLightsCouldReachIsNot() throws InterruptedException {
		World world = new World();
		int[][] ways = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
		List<Light> near = new ArrayList<>();
		try (TerrainStreamer streamer = streamer(world)) {
			for (int[] way : ways) {
				// 24.5 blocks from the place in a section two away: outside the 10 blocks, but its 15 blocks of light reach in
				double x = 8 + way[0] * 24.5, y = 8 + way[1] * 24.5, z = 8 + way[2] * 24.5;
				int sx = Math.floorDiv((int) Math.floor(x), 16), sy = Math.floorDiv((int) Math.floor(y), 16), sz = Math.floorDiv((int) Math.floor(z), 16);
				world.meshes.put(SectionKey.pack(sx, sy, sz), mesh((float) (x - sx * 16), (float) (y - sy * 16), (float) (z - sz * 16), 15, 1, 1, 1));
				near.add(new Light(x, y, z, 15, 1, 1, 1));
				// and four sections away, where no light could
				world.meshes.put(SectionKey.pack(way[0] * 4, way[1] * 4, way[2] * 4), mesh(8, 8, 8, 15, 0, 0, 1));
			}
			for (long section : world.meshes.keySet())
				streamer.markDirty(section);
			runUntilIdle(streamer);
			near.sort(Comparator.comparingDouble(Light::x).thenComparingDouble(Light::y).thenComparingDouble(Light::z));
			assertEquals(near, lightsNear(streamer, 8, 8, 8, 10));
			assertEquals(12, lightsNear(streamer, 8, 8, 8, 100).size(), "the far sections' lights are there for a wider search");
		}
	}

	@Test
	void theVersionGoesUpWhenLightsAreStoredReplacedAndRemoved() throws InterruptedException {
		World world = new World();
		long lit = SectionKey.pack(1, 2, 3), dark = SectionKey.pack(1, 2, 4);
		try (TerrainStreamer streamer = streamer(world)) {
			int start = streamer.lightsVersion();

			world.meshes.put(dark, mesh());
			streamer.markDirty(dark);
			runUntilIdle(streamer);
			assertEquals(start, streamer.lightsVersion(), "a section with no lights changes nothing");

			world.meshes.put(lit, mesh(1, 2, 3, 14, 1, 1, 1));
			streamer.markDirty(lit);
			runUntilIdle(streamer);
			int stored = streamer.lightsVersion();
			assertTrue(stored > start, "stored: " + start + " then " + stored);
			assertEquals(List.of(new Light(17, 34, 51, 14, 1, 1, 1)), lightsNear(streamer, 16, 32, 48, 8));

			for (int i = 0; i < 5; i++)
				streamer.frame();
			assertEquals(stored, streamer.lightsVersion(), "frames in which nothing changes leave it alone");

			world.meshes.put(lit, mesh(9, 9, 9, 7, 0.5f, 0.5f, 1));
			streamer.markDirty(lit);
			runUntilIdle(streamer);
			int replaced = streamer.lightsVersion();
			assertTrue(replaced > stored, "replaced: " + stored + " then " + replaced);
			assertEquals(List.of(new Light(25, 41, 57, 7, 0.5f, 0.5f, 1)), lightsNear(streamer, 16, 32, 48, 8), "only the new mesh's lights are left");

			streamer.remove(lit);
			int removed = streamer.lightsVersion();
			assertTrue(removed > replaced, "removed: " + replaced + " then " + removed);
			assertEquals(List.of(), lightsNear(streamer, 16, 32, 48, 8));

			streamer.remove(dark);
			assertEquals(removed, streamer.lightsVersion(), "a section with no lights going away changes nothing");
		}
	}

	@Test
	void aSectionMeshedAgainWithNoLightsDropsItsOldOnes() throws InterruptedException {
		World world = new World();
		long section = SectionKey.pack(-4, 0, 5);
		world.meshes.put(section, mesh(1, 2, 3, 14, 1, 1, 1, 4, 5, 6, 10, 1, 0, 0));
		try (TerrainStreamer streamer = streamer(world)) {
			streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(2, lightsNear(streamer, -60, 4, 84, 16).size());
			int before = streamer.lightsVersion();

			// the torches were broken; the section still has its ground
			world.meshes.put(section, mesh());
			streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(List.of(), lightsNear(streamer, -60, 4, 84, 16));
			assertTrue(streamer.lightsVersion() > before, "whoever chose among the lights must be told to choose again");
			assertEquals(java.util.Optional.of(true), streamer.hasMesh(section));
		}
	}

	@Test
	void aSectionLeftWithNothingToDrawDropsItsLights() throws InterruptedException {
		World world = new World();
		long section = SectionKey.pack(0, 4, 0);
		world.meshes.put(section, mesh(8, 8, 8, 15, 1, 1, 1));
		try (TerrainStreamer streamer = streamer(world)) {
			streamer.markDirty(section);
			runUntilIdle(streamer);
			int before = streamer.lightsVersion();
			world.meshes.remove(section);
			streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(List.of(), lightsNear(streamer, 8, 72, 8, 16));
			assertTrue(streamer.lightsVersion() > before);
		}
	}

	/** A light-giving block need not have anything to draw: its section's mesh is then lights and nothing else. */
	@Test
	void aSectionOfLightsAndNoGeometryKeepsItsLightsUntilItIsRemoved() throws InterruptedException {
		World world = new World();
		long section = SectionKey.pack(3, 3, 3);
		world.meshes.put(section, new SectionMesh(null, null, 0, new float[] {8, 8, 8, 15, 1, 1, 1}));
		try (TerrainStreamer streamer = streamer(world)) {
			int start = streamer.lightsVersion();
			streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(List.of(new Light(56, 56, 56, 15, 1, 1, 1)), lightsNear(streamer, 56, 56, 56, 4));
			assertTrue(streamer.lightsVersion() > start);
			int before = streamer.lightsVersion();
			streamer.remove(section);
			assertEquals(List.of(), lightsNear(streamer, 56, 56, 56, 4));
			assertTrue(streamer.lightsVersion() > before);
		}
	}

	@Test
	void clearingTheWorldDropsTheLightsOfEverySectionWithAMesh() throws InterruptedException {
		World world = new World();
		for (int x = 0; x < 4; x++)
			world.meshes.put(SectionKey.pack(x, 0, 0), mesh(8, 8, 8, 15, 1, 1, 1));
		try (TerrainStreamer streamer = streamer(world)) {
			for (long section : world.meshes.keySet())
				streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(4, lightsNear(streamer, 32, 8, 8, 64).size());
			int before = streamer.lightsVersion();
			streamer.clear();
			assertEquals(List.of(), lightsNear(streamer, 32, 8, 8, 64));
			assertTrue(streamer.lightsVersion() > before);
			assertFalse(streamer.hasMesh(SectionKey.pack(0, 0, 0)).isPresent());
		}
	}

	/**
	 * Disabled: TerrainStreamer.clear() releases only the sections that have a mesh on the GPU, so the lights of a section
	 * that has lights and no geometry outlive the world they were in.
	 */
	@Test
	void clearingTheWorldDropsTheLightsOfASectionWithNoGeometry() throws InterruptedException {
		World world = new World();
		long section = SectionKey.pack(3, 3, 3);
		world.meshes.put(section, new SectionMesh(null, null, 0, new float[] {8, 8, 8, 15, 1, 1, 1}));
		try (TerrainStreamer streamer = streamer(world)) {
			streamer.markDirty(section);
			runUntilIdle(streamer);
			assertEquals(1, lightsNear(streamer, 56, 56, 56, 4).size());
			int before = streamer.lightsVersion();
			streamer.clear();
			assertEquals(List.of(), lightsNear(streamer, 56, 56, 56, 4), "the world is gone, and its lights with it");
			assertTrue(streamer.lightsVersion() > before);
		}
	}
}
