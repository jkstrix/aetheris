package com.comedymonkey.aetheris.gfx.buffers;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.memory.FreeListAllocator;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Where every section's mesh lives on the GPU: a few large buffers, each shared out among many sections, in place of
 * one small buffer per section (docs/architecture/02-resource-management.md, section 3). A new buffer is added when the
 * existing ones are full, and released when its last mesh goes.
 * <p>
 * An arena may keep a second buffer beside each, its records: so many bytes for each whole unit of its alignment (the
 * terrain's: a quad's record, mesh.TerrainVertex, for each quad's four vertices), at the same place in the records as the
 * unit is in its buffer ({@link #recordOffset}). The records are always the device's own buffers, whatever
 * {@link #setSource} says: only the vertices are read by anything else.
 * <p>
 * It may also keep a third, its tags: one 32-bit number for each whole unit, which whoever stores a mesh writes for
 * the mesh's units ({@link #tags}). The terrain's on OpenGL 4.1, where each quad's tag is its section's slot.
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
		/** The block's records; null for an arena that keeps none. */
		final GpuBuffer records;
		/** The block's tags; null for an arena that keeps none. */
		final GpuBuffer tags;
		final FreeListAllocator space;

		Block(GpuBuffer buffer, GpuBuffer records, GpuBuffer tags) {
			this.buffer = buffer;
			this.records = records;
			this.tags = tags;
			this.space = new FreeListAllocator(buffer.sizeBytes());
		}

		void close() {
			buffer.close();
			if (records != null)
				records.close();
			if (tags != null)
				tags.close();
		}
	}

	/** The longest {@link #setSource} waits for the GPU to copy one buffer. */
	private static final long COPY_WAIT_NANOS = 5_000_000_000L;

	private final GfxDevice device;
	/** What its buffers are called, for graphics debuggers and the memory report: this and the buffer's number. */
	private final String label;
	private final long blockBytes;
	private final int alignment;
	/** The bytes of records for each {@link #alignment} bytes of a buffer; 0 for none. */
	private final int recordBytes;
	/** Whether each buffer has its tags beside it. */
	private final boolean tagged;
	/** Indexed by {@link Range#block}; an entry is null once its buffer has been released. */
	private final List<Block> blocks = new ArrayList<>();
	private long usedBytes;
	/** Null for the device's own buffers. */
	private BufferSource source;

	/**
	 * @param blockBytes the size of each buffer; a mesh larger than this gets a buffer of its own
	 * @param alignment  ranges start at multiples of this (a whole number of vertices, so a range's offset is a whole vertex index)
	 */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment) {
		this(device, blockBytes, alignment, "terrain/arena ");
	}

	/** @param label what its buffers are called, followed by each one's number */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment, String label) {
		this(device, blockBytes, alignment, label, 0);
	}

	/**
	 * @param alignment   ranges start at multiples of this, and are to be whole numbers of them
	 * @param recordBytes the bytes of records each {@code alignment} bytes of a buffer has beside it ({@link #records}); 0
	 *                    for none
	 */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment, String label, int recordBytes) {
		this(device, blockBytes, alignment, label, recordBytes, false);
	}

	/** @param tagged whether each buffer has its tags beside it ({@link #tags}) */
	public GeometryArena(GfxDevice device, long blockBytes, int alignment, String label, int recordBytes, boolean tagged) {
		this.device = device;
		this.label = label;
		this.blockBytes = blockBytes;
		this.alignment = alignment;
		this.recordBytes = recordBytes;
		this.tagged = tagged;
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
		long size = Math.max(blockBytes, bytes);
		long units = (size + alignment - 1) / alignment;
		// (the tags in whole groups of four, sixteen bytes, which a buffer texture reads as one texel)
		Block block = new Block(make(label + blocks.size(), size), recordBytes == 0 ? null
			: device.createBuffer(new BufferDesc(label + blocks.size() + " records", units * recordBytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH)),
			tagged ? device.createBuffer(new BufferDesc(label + blocks.size() + " tags", (units + 3) / 4 * 16, BufferUsage.DYNAMIC, MemoryCategory.MESH)) : null);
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
	 * each is copied on the GPU into a new one of the same size, which takes its place, and is closed once the GPU has
	 * done the copy. Every range stays where it was, in the buffer of the same number. The records stay where they are,
	 * in the device's own buffers.
	 * <p>
	 * The wait is there because a maker may free an old buffer's memory as soon as it is closed (a ray tracer's, shared
	 * with Vulkan, which knows nothing of OpenGL's copy). This runs when the source is changed, never in a steady frame.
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
			// (one buffer at a time, so no more than one extra is held while they move)
			try (GpuFence copied = device.createFence()) {
				// (a GPU that has not done one copy in this long is lost, and the buffer is closed anyway)
				copied.await(COPY_WAIT_NANOS);
			}
			block.buffer.close();
			block.buffer = moved;
		}
	}

	public void free(Range range) {
		Block block = blocks.get(range.block());
		block.space.free(range.offset());
		usedBytes -= range.bytes();
		if (block.space.isEmpty()) {
			block.close();
			blocks.set(range.block(), null);
		}
	}

	/** The buffer a range is in. */
	public GpuBuffer buffer(Range range) {
		return blocks.get(range.block()).buffer;
	}

	/** The records beside the buffer a range is in; null for an arena that keeps none. */
	public GpuBuffer records(Range range) {
		return blocks.get(range.block()).records;
	}

	/**
	 * The tags beside the buffer a range is in, a dynamic buffer of one 32-bit number for each whole unit of alignment, the
	 * range's starting at four bytes for each unit before it; null for an arena that keeps none. Nothing is in them but
	 * what was written there.
	 */
	public GpuBuffer tags(Range range) {
		return blocks.get(range.block()).tags;
	}

	/** Where a range's records begin in {@link #records}: so many records for each whole unit of alignment before it. */
	public long recordOffset(Range range) {
		return range.offset() / alignment * recordBytes;
	}

	/** The bytes of records a range has. */
	public long recordBytes(Range range) {
		return range.bytes() / alignment * recordBytes;
	}

	/** Bytes of mesh stored. */
	public long usedBytes() {
		return usedBytes;
	}

	/** Bytes of buffer held, used or not, records with them. */
	public long capacityBytes() {
		long total = 0;
		for (Block block : blocks)
			if (block != null)
				total += block.buffer.sizeBytes() + (block.records == null ? 0 : block.records.sizeBytes()) + (block.tags == null ? 0 : block.tags.sizeBytes());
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
				block.close();
		blocks.clear();
		usedBytes = 0;
	}
}
