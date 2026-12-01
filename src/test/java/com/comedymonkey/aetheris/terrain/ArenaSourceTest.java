package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The geometry arena's buffers can come from elsewhere (a ray tracer's memory, shared with Vulkan), and the meshes
 * already held move there and back with every range where it was (GeometryArena.setSource).
 */
class ArenaSourceTest {
	private final FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
	/** The buffers the other source made, in order. */
	private final List<GpuBuffer> made = new ArrayList<>();
	private final GeometryArena.BufferSource shared = (label, bytes) -> {
		GpuBuffer buffer = device.createBuffer(new BufferDesc("shared " + label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
		made.add(buffer);
		return buffer;
	};

	private void fill(GeometryArena arena, GeometryArena.Range range, int value) {
		GpuBuffer scratch = device.createBuffer(new BufferDesc("scratch", range.bytes(), BufferUsage.DYNAMIC, MemoryCategory.MESH));
		ByteBuffer bytes = ByteBuffer.allocateDirect((int) range.bytes()).order(ByteOrder.nativeOrder());
		for (int i = 0; i < range.bytes(); i += 4)
			bytes.putInt(i, value + i);
		device.writeBuffer(scratch, 0, bytes);
		device.copyBuffer(scratch, 0, arena.buffer(range), range.offset(), range.bytes());
		scratch.close();
	}

	private void assertHolds(GeometryArena arena, GeometryArena.Range range, int value) {
		ByteBuffer read = ByteBuffer.allocateDirect((int) range.bytes()).order(ByteOrder.nativeOrder());
		device.readBuffer(arena.buffer(range), range.offset(), read);
		for (int i = 0; i < range.bytes(); i += 4)
			assertEquals(value + i, read.getInt(i), "byte " + i + " of a range in buffer " + range.block());
	}

	@Test
	void meshesMoveIntoBuffersFromTheNewSourceAndBackWithEveryRangeWhereItWas() {
		try (GeometryArena arena = new GeometryArena(device, 1024, 28)) {
			GeometryArena.Range first = arena.allocate(280), second = arena.allocate(560), large = arena.allocate(2048);
			fill(arena, first, 100);
			fill(arena, second, 2000);
			fill(arena, large, 70000);
			GpuBuffer ownFirst = arena.buffer(first), ownLarge = arena.buffer(large);

			arena.setSource(shared);
			assertEquals(2, made.size(), "one for each buffer held");
			assertSame(made.get(0), arena.buffer(first));
			assertSame(made.get(0), arena.buffer(second), "two ranges in one buffer stay in one");
			assertSame(made.get(1), arena.buffer(large));
			assertEquals(2048, made.get(1).sizeBytes(), "a buffer made for one large mesh is moved at its own size");
			assertHolds(arena, first, 100);
			assertHolds(arena, second, 2000);
			assertHolds(arena, large, 70000);
			assertTrue(device.leaked().stream().noneMatch(label -> label.equals("buffer terrain/arena 0")), "the old buffers are closed");

			GeometryArena.Range later = arena.allocate(1000);
			assertEquals(3, made.size(), "new buffers come from the new source");
			fill(arena, later, 5);

			arena.setSource(null);
			assertNotSame(ownFirst, arena.buffer(first));
			assertTrue(made.stream().noneMatch(buffer -> device.leaked().contains("buffer " + buffer.label())), "and back: the shared buffers are closed");
			assertHolds(arena, first, 100);
			assertHolds(arena, second, 2000);
			assertHolds(arena, large, 70000);
			assertHolds(arena, later, 5);
			assertNotSame(ownLarge, arena.buffer(large));
		}
		assertEquals(List.of(), device.leaked(), "nothing is left behind");
	}

	@Test
	void settingTheSameSourceAgainMovesNothing() {
		try (GeometryArena arena = new GeometryArena(device, 1024, 28)) {
			GeometryArena.Range range = arena.allocate(28);
			GpuBuffer own = arena.buffer(range);
			arena.setSource(null);
			assertSame(own, arena.buffer(range));
			arena.setSource(shared);
			arena.setSource(shared);
			assertEquals(1, made.size());
		}
	}

	@Test
	void theStreamerToldOfASectionsSolidQuadsAndThoseWithHoles() throws InterruptedException {
		TerrainStreamer.Source source = section -> new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
			QuadWriter writer = new QuadWriter(16);
			int[] flags = {TerrainVertex.FLAG_CUTOUT, 0, TerrainVertex.FLAG_CUTOUT, 0, 0};
			for (int flag : flags)
				for (float[] corner : new float[][] {{0, 0}, {0, 1}, {1, 1}, {1, 0}})
					writer.vertex(corner[0], 1, corner[1], 0, corner[0], corner[1], 255, 255, 255, 255, 0, 0, 1, flag, 0, 1, 0);
			return new SectionMesh(writer.takeCutoutLast(), null, 0);
		});
		List<GeometryArena.Range> stored = new ArrayList<>();
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			streamer.setOpaqueListener(new TerrainStreamer.OpaqueListener() {
				@Override
				public void stored(long section, GeometryArena.Range range, int vertices, long shape) {
					stored.add(range);
				}

				@Override
				public void released(long section) {}
			});
			streamer.setMeshBufferSource(shared);
			streamer.markDirty(3);
			for (int i = 0; i < 2000 && stored.isEmpty(); i++) {
				streamer.frame();
				Thread.sleep(1);
			}
			assertEquals(1, stored.size());
			assertEquals(3 * 4, streamer.opaqueSolidVertices(3), "three quads with no holes come first");
			assertEquals(0, streamer.opaqueSolidVertices(4), "a section with no mesh has none");
			assertSame(made.get(0), streamer.meshBuffer(stored.get(0).block()), "the mesh is in a buffer from the source set");
			ByteBuffer read = ByteBuffer.allocateDirect(5 * 4 * TerrainVertex.BYTES).order(ByteOrder.nativeOrder());
			device.readBuffer(streamer.meshBuffer(stored.get(0).block()), stored.get(0).offset(), read);
			for (int quad = 0; quad < 5; quad++)
				assertEquals(quad >= 3, (read.get(quad * 4 * TerrainVertex.BYTES + 19) & TerrainVertex.FLAG_CUTOUT) != 0, "quad " + quad + " as it lies in the buffer");
		}
	}
}
