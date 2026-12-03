package com.comedymonkey.aetheris.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/**
 * Finished meshes' memory on the CPU (review TR11): given back at once by free, at most once however often it is asked,
 * and never for a buffer it did not make.
 */
class MeshMemoryTest {
	@Test
	void aBufferIsCountedUntilFreedAndFreeingTwiceChangesNothing() {
		long before = MeshMemory.liveBytes();
		ByteBuffer buffer = MeshMemory.allocate(4096);
		assertEquals(4096, buffer.capacity());
		assertEquals(ByteOrder.nativeOrder(), buffer.order());
		assertEquals(before + 4096, MeshMemory.liveBytes());
		buffer.putInt(4092, 12345);
		assertEquals(12345, buffer.getInt(4092));
		MeshMemory.free(buffer);
		assertEquals(before, MeshMemory.liveBytes());
		MeshMemory.free(buffer);
		assertEquals(before, MeshMemory.liveBytes());
	}

	@Test
	void buffersNotMadeHereAndNullAreIgnored() {
		long before = MeshMemory.liveBytes();
		MeshMemory.free(null);
		MeshMemory.free(ByteBuffer.allocateDirect(64));
		MeshMemory.free(ByteBuffer.allocate(64));
		assertEquals(before, MeshMemory.liveBytes());
	}

	@Test
	void theWritersMeshesComeFromHereAndAreFreedWithIt() {
		long before = MeshMemory.liveBytes();
		QuadWriter writer = new QuadWriter(16);
		for (int corner = 0; corner < 4; corner++)
			writer.vertex(corner & 1, 0, corner >> 1, 0, corner & 1, corner >> 1, 255, 255, 255, 255, 0, 240, 1, 0, 0, 1, 0);
		ByteBuffer mesh = writer.takeCutoutLast();
		assertNotNull(mesh);
		assertEquals(before + (long) TerrainVertex.MESH_QUAD_BYTES, MeshMemory.liveBytes());
		MeshMemory.free(mesh);
		assertEquals(before, MeshMemory.liveBytes());
	}
}
