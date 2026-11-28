package com.comedymonkey.worldrender.gfx.api;

/** One mip level of a texture made writable from a compute shader, as the image at {@code unit}. */
public record ImageBinding(int unit, GpuTexture texture, int level) {
}
