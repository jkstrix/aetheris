package com.comedymonkey.worldrender.gfx.api;

import com.comedymonkey.worldrender.memory.MemoryCategory;

/** What a buffer is: its size, how it is filled, and which memory budget pays for it. */
public record BufferDesc(String label, long sizeBytes, BufferUsage usage, MemoryCategory category) {
	public BufferDesc {
		if (sizeBytes <= 0)
			throw new IllegalArgumentException("buffer size must be positive: " + sizeBytes);
	}
}
