package com.comedymonkey.aetheris.gfx.vk;

import com.comedymonkey.aetheris.gfx.api.GpuSampler;

/** A way of sampling images. Edges clamp. */
public final class Sampler extends Resource implements GpuSampler {
	private final long handle;

	Sampler(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
