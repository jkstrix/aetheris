package com.comedymonkey.worldrender.terrain;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.worldrender.gfx.api.BufferDesc;
import com.comedymonkey.worldrender.gfx.api.BufferUsage;
import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.api.GpuBuffer;
import com.comedymonkey.worldrender.memory.FreeListAllocator;
import com.comedymonkey.worldrender.memory.MemoryCategory;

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

	private static final class Block {
		final GpuBuffer buffer;
		final FreeListAllocator space;

		Block(GpuBuffer buffer) {
			this.buffer = buffer;
			this.space = new FreeListAllocator(buffer.sizeBytes());
		}
	}

	private final GfxDevice device;
	private final long blockBytes;
	private final int alignment;
	/** Indexed by {@link Range#block}; an entry is null once its buffer has been released. */
	private final List<Block> blocks = new ArrayList<>();
	private long usedBytes;

	/**
	 * @param blockBytes the size of each buffer; a mesh larger than this gets a buffer of its own
	 * @param alignment  ranges start at multiples of this (the vertex size, so a range's offset is a whole vertex index)
	 */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment) {
		this.device = device;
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
		Block block = new Block(device.createBuffer(new BufferDesc("terrain/arena " + blocks.size(), Math.max(blockBytes, bytes),
			BufferUsage.GPU_ONLY, MemoryCategory.MESH)));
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
