package com.comedymonkey.aetheris.gfx.buffers;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.memory.RingAllocator;
import com.comedymonkey.aetheris.mesh.TerrainVertex;

/**
 * Gets bytes from the CPU into GPU buffers without making the driver wait: they are written into a buffer that stays
 * mapped, and the GPU copies them from there to where they belong. Each frame's part of the mapped buffer is reused
 * only after a fence shows the GPU has finished that frame's copies
 * (docs/architecture/02-resource-management.md, section 4).
 * <p>
 * Called from the render thread only.
 */
public final class UploadRing implements AutoCloseable {
	private final GfxDevice device;
	private final GpuBuffer staging;
	private final RingAllocator ring;
	/** One fence per sealed frame, oldest first. */
	private final ArrayDeque<GpuFence> fences = new ArrayDeque<>();
	private long bytesThisFrame, bytesLastFrame;

	public UploadRing(GfxDevice device, long bytes) {
		this.device = device;
		this.staging = device.createBuffer(new BufferDesc("terrain/upload ring", bytes, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING));
		this.ring = new RingAllocator(bytes);
	}

	/** The largest single upload it can take. */
	public long capacity() {
		return ring.capacity();
	}

	/**
	 * Copies all of {@code data} to {@code target} at {@code offset}.
	 *
	 * @return false, having done nothing, when the ring has no room until earlier frames finish: try again next frame
	 */
	public boolean upload(ByteBuffer data, GpuBuffer target, long offset) {
		return upload(data, data.capacity(), target, offset);
	}

	/** Copies the first {@code bytes} of {@code data} to {@code target} at {@code offset}; see {@link #upload(ByteBuffer, GpuBuffer, long)}. */
	public boolean upload(ByteBuffer data, int bytes, GpuBuffer target, long offset) {
		long at = ring.allocate(bytes, 4);
		if (at == RingAllocator.NO_SPACE)
			return false;
		staging.mapped().put((int) at, data, 0, bytes);
		device.flushMapped(staging, at, bytes);
		device.copyBuffer(staging, at, target, offset, bytes);
		bytesThisFrame += bytes;
		return true;
	}

	/**
	 * Copies the first {@code quads} quads of a mesh as mesh.TerrainVertex lays one out (their vertices, then their
	 * records, which are therefore {@code quads} quads' vertices from its start) to a range of an arena and that range's
	 * records (GeometryArena.records): both, from one part of the ring, or neither.
	 *
	 * @return false, having done nothing, when the ring has no room until earlier frames finish: try again next frame
	 */
	public boolean uploadMesh(ByteBuffer mesh, int quads, GeometryArena arena, GeometryArena.Range range) {
		int vertexBytes = quads * TerrainVertex.QUAD_VERTEX_BYTES, bytes = quads * TerrainVertex.MESH_QUAD_BYTES;
		long at = ring.allocate(bytes, 4);
		if (at == RingAllocator.NO_SPACE)
			return false;
		staging.mapped().put((int) at, mesh, 0, bytes);
		device.flushMapped(staging, at, bytes);
		device.copyBuffer(staging, at, arena.buffer(range), range.offset(), vertexBytes);
		device.copyBuffer(staging, at + vertexBytes, arena.records(range), arena.recordOffset(range), bytes - vertexBytes);
		bytesThisFrame += bytes;
		return true;
	}

	/** A frame starts: space used by frames the GPU has finished becomes free again. */
	public void beginFrame() {
		while (!fences.isEmpty() && fences.peekFirst().isSignaled()) {
			fences.pollFirst().close();
			ring.releaseOldestFrame();
		}
	}

	/** A frame ends: its uploads are fenced. */
	public void endFrame() {
		bytesLastFrame = bytesThisFrame;
		if (bytesThisFrame == 0)
			return;
		bytesThisFrame = 0;
		ring.sealFrame();
		fences.addLast(device.createFence());
	}

	/** Bytes uploaded in the last finished frame. */
	public long bytesLastFrame() {
		return bytesLastFrame;
	}

	@Override
	public void close() {
		fences.forEach(GpuFence::close);
		fences.clear();
		staging.close();
	}
}
