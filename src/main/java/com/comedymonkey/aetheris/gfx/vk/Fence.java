package com.comedymonkey.aetheris.gfx.vk;

/** A fence, made unsignalled. */
public final class Fence extends Resource {
	private final long handle;

	Fence(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
