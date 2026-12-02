package com.comedymonkey.aetheris.gfx.vk;

/** A view of a whole image, for binding it to a shader. */
public final class ImageView extends Resource {
	private final long handle;

	ImageView(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
