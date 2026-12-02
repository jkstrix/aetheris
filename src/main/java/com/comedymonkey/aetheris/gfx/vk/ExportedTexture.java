package com.comedymonkey.aetheris.gfx.vk;

import com.comedymonkey.aetheris.gfx.api.TextureDesc;

/** A texture whose memory OpenGL can import. Closing it waits until the GPU is idle. */
public final class ExportedTexture extends Texture {
	ExportedTexture(VulkanDevice owner, VulkanResources.Entry entry, TextureDesc desc, VulkanDevice.SharedImage image, ImageView view) {
		super(owner, entry, desc, image, view);
	}

	/** The Windows handle OpenGL imports the memory by. */
	public long memoryHandle() {
		return ((VulkanDevice.SharedImage) image).memoryHandle();
	}

	public long memoryBytes() {
		return ((VulkanDevice.SharedImage) image).memoryBytes();
	}

	/** Whether the memory is dedicated to the image, for OpenGL to be told the same ({@link VulkanDevice.SharedImage#dedicated}). */
	public boolean dedicated() {
		return ((VulkanDevice.SharedImage) image).dedicated();
	}
}
