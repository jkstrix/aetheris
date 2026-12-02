package com.comedymonkey.aetheris.gfx.vk;

/** A 2D image with memory of its own, one mip level, one layer. */
public class Image extends Resource {
	private final long handle;
	private final int width, height, format;
	private final boolean depth;

	Image(VulkanDevice owner, VulkanResources.Entry entry, long handle, int width, int height, int format, boolean depth) {
		super(owner, entry);
		this.handle = handle;
		this.width = width;
		this.height = height;
		this.format = format;
		this.depth = depth;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Its Vulkan format. */
	public int format() {
		return format;
	}

	/** Whether it holds depth, not colour. */
	public boolean depth() {
		return depth;
	}
}
