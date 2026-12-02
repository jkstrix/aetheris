package com.comedymonkey.aetheris.gfx.vk;

/**
 * A swapchain and its images, which belong to it (they are not objects of their own and go with it). Its user makes
 * sure the GPU and the presentation engine are done with it before closing it.
 */
public final class Swapchain extends Resource {
	private final long handle;
	private final long[] images;
	private final int format, width, height, presentMode;

	Swapchain(VulkanDevice owner, VulkanResources.Entry entry, long handle, long[] images, int format, int width, int height, int presentMode) {
		super(owner, entry);
		this.handle = handle;
		this.images = images;
		this.format = format;
		this.width = width;
		this.height = height;
		this.presentMode = presentMode;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}

	/** How many images it has. */
	public int imageCount() {
		return images.length;
	}

	/** Its image of this index, as acquiring one names it. */
	public long image(int index) {
		ensureOpen();
		return images[index];
	}

	/** The Vulkan format of its images. */
	public int format() {
		return format;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public int presentMode() {
		return presentMode;
	}
}
