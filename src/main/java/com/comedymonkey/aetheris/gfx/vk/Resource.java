package com.comedymonkey.aetheris.gfx.vk;

import com.comedymonkey.aetheris.gfx.api.GpuResource;

/**
 * What every object the device hands out to be closed has: a name, and a close that lets it go, once. The user
 * makes sure the GPU has finished with an object before closing it, except where a kind says otherwise.
 */
public abstract class Resource implements GpuResource {
	private final VulkanDevice owner;
	private final VulkanResources.Entry entry;

	Resource(VulkanDevice owner, VulkanResources.Entry entry) {
		this.owner = owner;
		this.entry = entry;
	}

	@Override
	public String label() {
		return entry.label();
	}

	@Override
	public void close() {
		// (descriptor sets kept for dispatches that bound it are of no more use, and would name a thing that is gone)
		owner.forgetBound(this);
		entry.release();
	}

	final VulkanDevice device() {
		return owner;
	}

	/** @throws IllegalStateException once it is closed, so a closed object's handle is never handed to Vulkan */
	final void ensureOpen() {
		if (!entry.isOpen())
			throw new IllegalStateException(label() + " was closed");
	}
}
