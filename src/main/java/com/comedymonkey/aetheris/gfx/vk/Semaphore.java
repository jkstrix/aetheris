package com.comedymonkey.aetheris.gfx.vk;

/** A semaphore of Vulkan's alone, for ordering work within Vulkan (and with the presentation engine). */
public final class Semaphore extends Resource {
	private final long handle;

	Semaphore(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
