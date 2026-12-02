package com.comedymonkey.aetheris.gfx.vk;

/** A surface on a window of Windows, for a swapchain to present to. Close its swapchains first. */
public final class Surface extends Resource {
	private final long handle;

	Surface(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
