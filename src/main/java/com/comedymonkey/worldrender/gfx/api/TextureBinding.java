package com.comedymonkey.worldrender.gfx.api;

/** A texture made visible to a shader at texture unit {@code unit}, sampled as {@code sampler} says. */
public record TextureBinding(int unit, GpuTexture texture, GpuSampler sampler) {
}
