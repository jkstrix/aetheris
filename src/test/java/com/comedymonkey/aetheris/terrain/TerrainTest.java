package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.gfx.buffers.UploadRing;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.testing.FakeDevice;

class TerrainTest {
	@Test
	void positionsSurviveToWithinAThousandthOfABlock() {
		for (float value : new float[] {-2, -0.5f, 0, 0.0625f, 7.3f, 16, 17.99f, 18}) {
			float back = TerrainVertex.unpackPosition(TerrainVertex.packPosition(value));
			assertEquals(value, back, 0.0004f, "position " + value);
		}
		assertEquals(18, TerrainVertex.unpackPosition(TerrainVertex.packPosition(40)), 0.0004f, "out of range clamps");
	}

	@Test
	void normalsSurvivePackingInEveryDirection() {
		Random random = new Random(7);
		float[] back = new float[3];
		float[][] axes = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
		for (float[] axis : axes) {
			TerrainVertex.unpackNormal(TerrainVertex.packNormal(axis[0], axis[1], axis[2]), back);
			assertEquals(1, axis[0] * back[0] + axis[1] * back[1] + axis[2] * back[2], 1e-4, "the six block faces are exact");
		}
		for (int i = 0; i < 2000; i++) {
			float x = (float) random.nextGaussian(), y = (float) random.nextGaussian(), z = (float) random.nextGaussian();
			float length = (float) Math.sqrt(x * x + y * y + z * z);
			x /= length;
			y /= length;
			z /= length;
			TerrainVertex.unpackNormal(TerrainVertex.packNormal(x, y, z), back);
			assertTrue(x * back[0] + y * back[1] + z * back[2] > 0.999, "within about 2.5 degrees");
		}
	}

	@Test
	void tangentsSurvivePackingAndStaySquareToTheNormal() {
		Random random = new Random(11);
		float[] frame = new float[6], back = new float[3];
		for (int i = 0; i < 500; i++) {
			float nx = (float) random.nextGaussian(), ny = (float) random.nextGaussian(), nz = (float) random.nextGaussian();
			float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
			nx /= length;
			ny /= length;
			nz /= length;
			TerrainVertex.tangentFrame(nx, ny, nz, frame);
			double angle = random.nextDouble() * Math.PI * 2;
			float tx = (float) (frame[0] * Math.cos(angle) + frame[3] * Math.sin(angle));
			float ty = (float) (frame[1] * Math.cos(angle) + frame[4] * Math.sin(angle));
			float tz = (float) (frame[2] * Math.cos(angle) + frame[5] * Math.sin(angle));
			TerrainVertex.unpackTangent(TerrainVertex.packTangent(nx, ny, nz, tx, ty, tz), nx, ny, nz, back);
			assertTrue(tx * back[0] + ty * back[1] + tz * back[2] > 0.999, "within one step of 256 to the turn");
			assertEquals(0, nx * back[0] + ny * back[1] + nz * back[2], 1e-4);
		}
	}

	/** A floor quad whose texture u runs along +x: its tangent is +x, and flipping u makes it -x. */
	@Test
	void aQuadsTangentFollowsItsTexture() {
		QuadWriter writer = new QuadWriter(4);
		float[][] corners = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
		for (float[] c : corners)
			writer.vertex(c[0], c[1], c[2], 0, c[0], c[2], 255, 255, 255, 255, 240, 240, 1, TerrainVertex.FLAG_CUTOUT, 0, 1, 0);
		for (float[] c : corners)
			writer.vertex(c[0], c[1], c[2], 0, 1 - c[0], c[2], 255, 255, 255, 255, 240, 240, 1, 0, 0, 1, 0);
		assertEquals(8, writer.vertexCount());
		ByteBuffer mesh = writer.take();
		assertEquals(2 * TerrainVertex.MESH_QUAD_BYTES, mesh.capacity());
		float[] tangent = new float[3];
		TerrainVertex.unpackTangent(TerrainVertex.recordTangent(mesh, TerrainVertex.recordAt(2, 0)), 0, 1, 0, tangent);
		assertEquals(1, tangent[0], 0.03);
		TerrainVertex.unpackTangent(TerrainVertex.recordTangent(mesh, TerrainVertex.recordAt(2, 1)), 0, 1, 0, tangent);
		assertEquals(-1, tangent[0], 0.03);
		assertEquals(TerrainVertex.FLAG_CUTOUT, mesh.get(19) & TerrainVertex.FLAG_CUTOUT, "the quad's own flags are kept");
		assertNotEquals(mesh.get(19) & TerrainVertex.FLAG_MIRRORED, mesh.get(4 * TerrainVertex.BYTES + 19) & TerrainVertex.FLAG_MIRRORED,
			"flipping u mirrors the texture");
		assertEquals(0, writer.vertexCount(), "taking the mesh empties the writer");
		assertNull(writer.take());
	}

	@Test
	void aWriterGrowsAndDropsATrailingPartQuad() {
		QuadWriter writer = new QuadWriter(4);
		for (int i = 0; i < 4 * 100 + 3; i++)
			writer.vertex(i % 16, 0, i / 16 % 16, 0, (i & 1), (i >> 1 & 1), 1, 2, 3, 4, 0, 0, 1, 0, 0, 1, 0);
		ByteBuffer mesh = writer.take();
		assertEquals(100 * TerrainVertex.MESH_QUAD_BYTES, mesh.capacity());
		assertEquals(TerrainVertex.packPosition(399 % 16), mesh.getShort(399 * TerrainVertex.BYTES));
	}

	@Test
	void theArenaSharesBuffersAndReleasesEmptyOnes() {
		MemoryBudget budget = new MemoryBudget(1 << 30);
		FakeDevice device = new FakeDevice(budget);
		try (GeometryArena arena = new GeometryArena(device, 1000, 24)) {
			GeometryArena.Range a = arena.allocate(480), b = arena.allocate(480), c = arena.allocate(480);
			assertEquals(a.block(), b.block());
			assertNotEquals(a.block(), c.block(), "the first buffer is full");
			assertEquals(0, b.offset() % 24);
			assertEquals(2, arena.blockCount());
			assertEquals(1440, arena.usedBytes());
			assertEquals(2000, budget.used(MemoryCategory.MESH));
			arena.free(c);
			assertEquals(1, arena.blockCount(), "an empty buffer is given back");
			assertEquals(1000, budget.used(MemoryCategory.MESH));
			GeometryArena.Range big = arena.allocate(5000);
			assertEquals(5000, arena.buffer(big).sizeBytes(), "a mesh larger than a buffer gets one of its own");
			arena.free(a);
			arena.free(b);
			arena.free(big);
			assertEquals(0, arena.blockCount());
		}
		assertTrue(budget.isEmpty());
	}

	@Test
	void theUploadRingCopiesBytesAndWaitsForRoom() {
		MemoryBudget budget = new MemoryBudget(1 << 30);
		FakeDevice device = new FakeDevice(budget);
		GpuBuffer target = device.createBuffer(new BufferDesc("target", 256, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
		try (UploadRing ring = new UploadRing(device, 100)) {
			ByteBuffer data = ByteBuffer.allocateDirect(60).order(ByteOrder.nativeOrder());
			for (int i = 0; i < 60; i++)
				data.put(i, (byte) (i + 1));
			ring.beginFrame();
			assertTrue(ring.upload(data, target, 10));
			assertFalse(ring.upload(data, target, 100), "60 more bytes don't fit in a ring of 100");
			ring.endFrame();
			assertEquals(60, ring.bytesLastFrame());
			ByteBuffer read = ByteBuffer.allocateDirect(60);
			device.readBuffer(target, 10, read);
			assertEquals(1, read.get(0));
			assertEquals(60, read.get(59));
			// the fake GPU has always finished, so the next frame gets the space back
			ring.beginFrame();
			assertTrue(ring.upload(data, target, 100));
			ring.endFrame();
		}
		target.close();
		assertTrue(budget.isEmpty());
	}

	/** A world of sections that are ready, waiting or empty as the test says, whose meshes are a quad each. */
	private static final class World implements TerrainStreamer.Source {
		final Map<Long, State> states = new HashMap<>();
		final Set<Long> snapshotted = new HashSet<>();

		@Override
		public Snapshot snapshot(long section) {
			State state = states.getOrDefault(section, State.EMPTY);
			if (state != State.READY)
				return state == State.WAITING ? Snapshot.WAITING : Snapshot.EMPTY;
			snapshotted.add(section);
			return new Snapshot(State.READY, () -> {
				ByteBuffer quad = ByteBuffer.allocateDirect(TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
				quad.putLong(0, section);
				return new SectionMesh(quad, section % 2 == 0 ? ByteBuffer.allocateDirect(2 * TerrainVertex.MESH_QUAD_BYTES) : null, 1_000_000);
			});
		}

	}

	private static void runUntilIdle(TerrainStreamer streamer) throws InterruptedException {
		for (int i = 0; i < 2000; i++) {
			streamer.frame();
			TerrainStreamer.Stats stats = streamer.stats();
			if (stats.building() == 0 && i > 2)
				return;
			Thread.sleep(1);
		}
		throw new AssertionError("the streamer never went idle: " + streamer.stats());
	}

	@Test
	void theStreamerMeshesWhatIsReadyAndKeepsCountOfTheRest() throws InterruptedException {
		MemoryBudget budget = new MemoryBudget(1 << 30);
		FakeDevice device = new FakeDevice(budget);
		World world = new World();
		try (TerrainStreamer streamer = new TerrainStreamer(device, world)) {
			for (long section = 0; section < 40; section++) {
				world.states.put(section, section < 30 ? TerrainStreamer.Source.State.READY
					: section < 35 ? TerrainStreamer.Source.State.WAITING : TerrainStreamer.Source.State.EMPTY);
				streamer.markDirty(section);
			}
			runUntilIdle(streamer);
			TerrainStreamer.Stats stats = streamer.stats();
			assertEquals(40, stats.known());
			assertEquals(30, stats.meshed());
			assertEquals(5, stats.waiting(), "sections whose neighbours aren't loaded stay queued");
			assertEquals(30 * 4 + 15 * 8, stats.vertices());
			assertEquals(stats.vertices() * TerrainVertex.BYTES, stats.meshBytes());
			assertEquals(2, stats.arenaBlocks(), "one buffer of solid meshes and one of blended");
			assertEquals(Optional.of(true), streamer.hasMesh(3));
			assertEquals(Optional.of(false), streamer.hasMesh(37), "an empty section is known but has no mesh");
			assertEquals(Optional.empty(), streamer.hasMesh(99));

			// a waiting section becomes ready as a new (empty) section arrives; a meshed one changes; one goes away; an
			// unknown one is ignored
			world.states.put(32L, TerrainStreamer.Source.State.READY);
			streamer.markDirty(100);
			world.snapshotted.clear();
			streamer.markDirtyIfKnown(7);
			streamer.markDirtyIfKnown(99);
			streamer.remove(8);
			runUntilIdle(streamer);
			assertEquals(Set.of(7L, 32L), world.snapshotted);
			stats = streamer.stats();
			assertEquals(40, stats.known());
			assertEquals(30, stats.meshed(), "32 arrived and 8 left");
			assertEquals(4, stats.waiting());

			// a section that becomes empty loses its mesh
			world.states.put(7L, TerrainStreamer.Source.State.EMPTY);
			streamer.markDirty(7);
			runUntilIdle(streamer);
			assertEquals(Optional.of(false), streamer.hasMesh(7));

			streamer.markAllDirty();
			world.snapshotted.clear();
			runUntilIdle(streamer);
			assertEquals(29, world.snapshotted.size(), "every ready section is rebuilt");

			streamer.clear();
			stats = streamer.stats();
			assertEquals(0, stats.known());
			assertEquals(0, stats.meshed());
			assertEquals(0, stats.meshBytes());
			assertEquals(0, stats.arenaBlocks());
		}
		assertTrue(budget.isEmpty(), "closing the streamer frees the upload ring and every mesh");
	}

	@Test
	void allIsDrawnWhenNothingDrawableIsWaitingOrBeingBuiltWhateverWaitsForItsNeighbours() throws InterruptedException {
		// (review TR14, for E7: what another mod asks before it takes a picture)
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		World world = new World();
		try (TerrainStreamer streamer = new TerrainStreamer(device, world)) {
			assertTrue(streamer.allDrawn(), "nothing known, nothing to draw");
			for (long section = 0; section < 12; section++) {
				world.states.put(section, section < 10 ? TerrainStreamer.Source.State.READY : TerrainStreamer.Source.State.WAITING);
				streamer.markDirty(section);
			}
			assertFalse(streamer.allDrawn(), "sections out of date and not yet built");
			runUntilIdle(streamer);
			assertTrue(streamer.allDrawn(), "the two waiting for neighbours that do not come do not hold it");
			assertEquals(2, streamer.stats().waiting(), "where the streamer's own figure would have held it for ever");
			assertEquals(10, streamer.drawnSections());
			assertEquals(streamer.stats().meshed(), streamer.drawnSections());
			// a newly loaded area: not drawn again until it is meshed (where the engine's latch would have said it was)
			for (long section = 20; section < 25; section++) {
				world.states.put(section, TerrainStreamer.Source.State.READY);
				streamer.markDirty(section);
			}
			assertFalse(streamer.allDrawn());
			runUntilIdle(streamer);
			assertTrue(streamer.allDrawn());
			assertEquals(15, streamer.drawnSections());
		}
	}

	/**
	 * A section copied twice while its first mesh is still being built: whichever job finishes last, the mesh kept is the
	 * one from the later copy.
	 */
	@Test
	void anOlderMeshNeverLandsOnTopOfANewerOne() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		int[] copies = new int[1];
		TerrainStreamer.Source source = section -> {
			int copy = ++copies[0];
			return new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
				// the first copy's job is held back until the second's mesh has been stored
				if (copy == 1)
					try {
						release.await();
					} catch (InterruptedException e) {
						throw new IllegalStateException(e);
					}
				return new SectionMesh(ByteBuffer.allocateDirect(copy * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder()), null, 1_000);
			});
		};
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			streamer.markDirty(5);
			streamer.frame();
			streamer.markDirty(5);
			for (int i = 0; i < 2000 && streamer.stats().vertices() != 8; i++) {
				streamer.frame();
				Thread.sleep(1);
			}
			assertEquals(8, streamer.stats().vertices(), "the later copy's mesh is stored");
			release.countDown();
			runUntilIdle(streamer);
			assertEquals(8, streamer.stats().vertices(), "and the earlier copy's mesh, arriving after it, is thrown away");
		}
	}

	/** A mesh still being built when its section goes all air must not be stored (TR1). */
	@Test
	void aMeshStartedBeforeASectionEmptiedNeverLands() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		int[] snapshots = new int[1];
		TerrainStreamer.Source source = section -> {
			if (snapshots[0]++ == 0)
				return new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
					try {
						release.await();
					} catch (InterruptedException e) {
						throw new IllegalStateException(e);
					}
					return new SectionMesh(ByteBuffer.allocateDirect(TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder()), null, 0);
				});
			return TerrainStreamer.Source.Snapshot.EMPTY;
		};
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			streamer.markDirty(5);
			for (int i = 0; i < 200 && streamer.stats().building() == 0; i++) {
				streamer.frame();
				Thread.sleep(1);
			}
			assertEquals(1, streamer.stats().building(), "the first mesh job is in flight");
			streamer.markDirty(5);
			release.countDown();
			runUntilIdle(streamer);
			assertEquals(Optional.of(false), streamer.hasMesh(5));
			assertEquals(0, streamer.stats().vertices());
		}
	}

	/** Two translucent quads, one above the other: whichever is farther from the camera is stored, and so drawn, first. */
	@Test
	void translucentQuadsAreKeptFarthestFirstAsTheCameraMoves() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		TerrainStreamer.Source source = section -> new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
			QuadWriter writer = new QuadWriter(8);
			for (float height : new float[] {2, 10})
				for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
					writer.vertex(corner[0], height, corner[1], 0, corner[0], corner[1], 255, 255, 255, 128, 0, 0, 1, 0, 0, 1, 0);
			return new SectionMesh(null, writer.take(), 0);
		});
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			streamer.setCamera(0.5, 14, 0.5);
			streamer.markDirty(0);
			runUntilIdle(streamer);
			assertEquals(2f, firstTranslucentHeight(device, streamer), 0.01f, "from above, the lower quad is the farther");

			streamer.setCamera(0.5, 13.5, 0.5);
			streamer.frame();
			assertEquals(0, streamer.translucentResorts(), "a move of under a block changes nothing");

			streamer.setCamera(0.5, -3, 0.5);
			streamer.frame();
			assertEquals(1, streamer.translucentResorts());
			assertEquals(10f, firstTranslucentHeight(device, streamer), 0.01f, "from below, the upper quad is the farther");
		}
	}

	/** One level top a block square at a height, facing up (or, turned over, down: its back face, as vanilla gives it). */
	private static void top(QuadWriter writer, float x, float z, float height, boolean down) {
		float[][] corners = down ? new float[][] {{0, 0}, {1, 0}, {1, 1}, {0, 1}} : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
		for (float[] corner : corners)
			writer.vertex(x + corner[0], height, z + corner[1], 0, corner[0], corner[1], 255, 255, 255, 128, 0, 0, 1, 0, 0, down ? -1 : 1, 0);
	}

	/** Review TR4: which blended meshes are level tops only, whose order no move of the camera can change. */
	@Test
	void levelTopsAreFoundAndNothingElse() {
		QuadWriter lake = new QuadWriter(8);
		for (int x = 0; x < 16; x++)
			for (int z = 0; z < 16; z++) {
				top(lake, x, z, 14 + 8 / 9f - 0.001f, false);
				top(lake, x, z, 14 + 8 / 9f - 0.001f, true);
			}
		assertTrue(TerrainStreamer.levelTopsOnly(lake.take()), "a lake's still surface, each top with its back face");

		QuadWriter two = new QuadWriter(8);
		top(two, 3, 4, 10, false);
		top(two, 5, 4, 11, false);
		assertFalse(TerrainStreamer.levelTopsOnly(two.take()), "two heights");

		QuadWriter twice = new QuadWriter(8);
		top(twice, 3, 4, 10, false);
		top(twice, 3, 4, 10, false);
		assertFalse(TerrainStreamer.levelTopsOnly(twice.take()), "the same square twice facing the same way covers its pixels twice");

		QuadWriter off = new QuadWriter(8);
		top(off, 3.5f, 4, 10, false);
		assertFalse(TerrainStreamer.levelTopsOnly(off.take()), "a square off the grid of blocks may overlap another");

		QuadWriter slope = new QuadWriter(8);
		for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
			slope.vertex(corner[0], 10 + corner[0] * 0.25f, corner[1], 0, corner[0], corner[1], 255, 255, 255, 128, 0, 0, 1, 0, 0, 1, 0);
		assertFalse(TerrainStreamer.levelTopsOnly(slope.take()), "flowing water's sloped top");

		QuadWriter pane = new QuadWriter(8);
		for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
			pane.vertex(2, corner[0], corner[1], 0, corner[0], corner[1], 255, 255, 255, 128, 0, 0, 1, 1, 0, 0, 0);
		assertFalse(TerrainStreamer.levelTopsOnly(pane.take()), "an upright face");
	}

	/** Review TR4: a section of level tops is not sorted again, however far the camera goes; it keeps the order it was stored in. */
	@Test
	void levelTopsAreNeverSortedAgain() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		TerrainStreamer.Source source = section -> new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
			QuadWriter writer = new QuadWriter(8);
			for (int x = 0; x < 4; x++) {
				top(writer, x, 0, 12, false);
				top(writer, x, 0, 12, true);
			}
			return new SectionMesh(null, writer.take(), 0);
		});
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			streamer.setCamera(0.5, 14, 0.5);
			streamer.markDirty(0);
			runUntilIdle(streamer);
			streamer.setCamera(40, -30, 9);
			streamer.frame();
			streamer.setCamera(-20, 50, -30);
			streamer.frame();
			assertEquals(0, streamer.translucentResorts());
		}
	}

	/** Review TR4: the blended pass's order, made without moving the items, is the order sorting the list itself gave. */
	@Test
	void farthestFirstIsTheListsOwnSort() {
		Random random = new Random(7);
		for (int round = 0; round < 50; round++) {
			int count = random.nextInt(200);
			java.util.List<TerrainRenderer.Item> items = new java.util.ArrayList<>();
			for (int i = 0; i < count; i++) {
				TerrainRenderer.Item item = new TerrainRenderer.Item();
				// (few distances, so that many are as far as another, and zero among them)
				item.distanceSquared = random.nextInt(12) * random.nextInt(3) * 1000.5f;
				item.block = i;
				items.add(item);
			}
			java.util.List<TerrainRenderer.Item> sorted = new java.util.ArrayList<>(items);
			sorted.sort(TerrainRenderer.FARTHEST_FIRST);
			int[] order = new int[count];
			TerrainRenderer.farthestOrder(items, count, new long[count], order);
			for (int i = 0; i < count; i++)
				assertEquals(sorted.get(i).block, items.get(order[i]).block);
		}
	}

	private static float firstTranslucentHeight(FakeDevice device, TerrainStreamer streamer) {
		// (the regions the blended meshes are also kept in hold the same, each section once: SectionRegions)
		java.util.Map<Long, GeometryArena.Range> all = new java.util.HashMap<>(), byRegion = new java.util.HashMap<>();
		streamer.forEachTranslucent((section, range, vertices) -> all.put(section, range));
		streamer.forEachTranslucentIn((x, y, z) -> true, (section, range, vertices) -> assertEquals(null, byRegion.put(section, range)));
		assertEquals(all, byRegion);
		float[] height = new float[1];
		streamer.forEachTranslucent((section, range, vertices) -> {
			ByteBuffer read = ByteBuffer.allocateDirect(TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
			device.readBuffer(streamer.blendedMeshBuffer(range.block()), range.offset(), read);
			height[0] = TerrainVertex.unpackPosition(read.getShort(2));
		});
		return height[0];
	}

	@Test
	void theStreamerStartsWithTheSectionsNearestTheCamera() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		World world = new World();
		try (TerrainStreamer streamer = new TerrainStreamer(device, world)) {
			// sections 0 to 999 are a column: a small number is a section's height alone
			streamer.setCamera(0, 500 * 16, 0);
			for (long section = 0; section < 1000; section++) {
				world.states.put(section, TerrainStreamer.Source.State.READY);
				streamer.markDirty(section);
			}
			streamer.frame();
			assertFalse(world.snapshotted.isEmpty());
			for (long section : world.snapshotted)
				assertTrue(Math.abs(section - 500) <= 64, "section " + section + " was started before nearer ones");
			runUntilIdle(streamer);
			assertEquals(1000, streamer.stats().meshed());
		}
	}
}
