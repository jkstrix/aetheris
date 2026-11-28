package com.comedymonkey.worldrender.gfx.api;

/** A buffer made visible to a shader as the storage block at {@code index}. */
public record BufferBinding(int index, GpuBuffer buffer) {
}
