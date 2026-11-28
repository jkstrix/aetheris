package com.comedymonkey.worldrender.gfx.api;

import java.nio.ByteBuffer;

/** A block of memory on the GPU. */
public interface GpuBuffer extends GpuResource {
	long sizeBytes();

	BufferUsage usage();

	/**
	 * The buffer's memory, for a {@link BufferUsage#CPU_WRITE_PERSISTENT} buffer. Writes are seen by the GPU after
	 * {@link GfxDevice#flushMapped}.
	 *
	 * @throws IllegalStateException for any other usage
	 */
	ByteBuffer mapped();
}
