package com.comedymonkey.aetheris.terrain;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.FreeListAllocator;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Where every section's mesh lives on the GPU: a few large buffers, each shared out among many sections, in place of
 * one small buffer per section (docs/architecture/02-resource-management.md, section 3). A new buffer is added when the
 * existing ones are full, and released when its last mesh goes.
 * <p>
 * Called from the render thread only.
 */
public final class GeometryArena implements AutoCloseable {
	/** Where one mesh is: which buffer, and the range in it. */
	public record Range(int block, long offset, long bytes) {}

	/**
	 * Where the arena's buffers come from, when not from the device in the ordinary way: memory another graphics API can
	 * read as well (a ray tracer's, which builds its structures from the meshes where they lie: SunTracer.meshBuffers).
	 * What it gives must be usable as any buffer of the device's own: drawn from, and copied into and out of.
	 */
	@FunctionalInterface
	public interface BufferSource {
		GpuBuffer create(String label, long bytes);
	}

	private static final class Block {
		GpuBuffer buffer;
		final FreeListAllocator space;

		Block(GpuBuffer buffer) {
			this.buffer = buffer;
			this.space = new FreeListAllocator(buffer.sizeBytes());
		}
	}

	private final GfxDevice device;
	/** What its buffers are called, for graphics debuggers and the memory report: this and the buffer's number. */
	private final String label;
	private final long blockBytes;
	private final int alignment;
	/** Indexed by {@link Range#block}; an entry is null once its buffer has been released. */
	private final List<Block> blocks = new ArrayList<>();
	private long usedBytes;
	/** Null for the device's own buffers. */
	private BufferSource source;

	/**
	 * @param blockBytes the size of each buffer; a mesh larger than this gets a buffer of its own
	 * @param alignment  ranges start at multiples of this (the vertex size, so a range's offset is a whole vertex index)
	 */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment) {
		this(device, blockBytes, alignment, "terrain/arena ");
	}

	/** @param label what its buffers are called, followed by each one's number */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment, String label) {
		this.device = device;
		this.label = label;
		this.blockBytes = blockBytes;
		this.alignment = alignment;
	}

	public Range allocate(long bytes) {
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			if (block == null)
				continue;
			long offset = block.space.allocate(bytes, alignment);
			if (offset != FreeListAllocator.NO_SPACE) {
				usedBytes += bytes;
				return new Range(i, offset, bytes);
			}
		}
		Block block = new Block(make(label + blocks.size(), Math.max(blockBytes, bytes)));
		int index = blocks.indexOf(null);
		if (index < 0) {
			index = blocks.size();
			blocks.add(block);
		} else {
			blocks.set(index, block);
		}
		usedBytes += bytes;
		return new Range(index, block.space.allocate(bytes, alignment), bytes);
	}

	private GpuBuffer make(String label, long bytes) {
		return source != null ? source.create(label, bytes) : device.createBuffer(new BufferDesc(label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
	}

	/**
	 * Sets where buffers come from from now on, null for the device's own, and moves every buffer held to one from there:
	 * each is copied on the GPU into a new one of the same size, which takes its place, and is then closed. Every range
	 * stays where it was, in the buffer of the same number. Whoever made the old buffers must keep their memory until
	 * the GPU has done the copies.
	 */
	public void setSource(BufferSource source) {
		if (source == this.source)
			return;
		this.source = source;
		for (int i = 0; i < blocks.size(); i++) {
			Block block = blocks.get(i);
			if (block == null)
				continue;
			GpuBuffer moved = make(label + i, block.buffer.sizeBytes());
			device.copyBuffer(block.buffer, 0, moved, 0, block.buffer.sizeBytes());
			block.buffer.close();
			block.buffer = moved;
		}
	}

	public void free(Range range) {
		Block block = blocks.get(range.block());
		block.space.free(range.offset());
		usedBytes -= range.bytes();
		if (block.space.isEmpty()) {
			block.buffer.close();
			blocks.set(range.block(), null);
		}
	}

	/** The buffer a range is in. */
	public GpuBuffer buffer(Range range) {
		return blocks.get(range.block()).buffer;
	}

	/** The buffer of a number, or null when there is none of that number (never made, or let go of). */
	public GpuBuffer bufferOrNull(int block) {
		Block held = block >= 0 && block < blocks.size() ? blocks.get(block) : null;
		return held == null ? null : held.buffer;
	}

	/** One more than the highest number a buffer has had: the numbers of all those held are below it. */
	public int numberLimit() {
		return blocks.size();
	}

	/** Bytes of mesh stored. */
	public long usedBytes() {
		return usedBytes;
	}

	/** Bytes of buffer held, used or not. */
	public long capacityBytes() {
		long total = 0;
		for (Block block : blocks)
			if (block != null)
				total += block.buffer.sizeBytes();
		return total;
	}

	public int blockCount() {
		int count = 0;
		for (Block block : blocks)
			if (block != null)
				count++;
		return count;
	}

	@Override
	public void close() {
		for (Block block : blocks)
			if (block != null)
				block.buffer.close();
		blocks.clear();
		usedBytes = 0;
	}
}
