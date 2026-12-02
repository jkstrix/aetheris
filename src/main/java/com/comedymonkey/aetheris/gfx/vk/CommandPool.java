package com.comedymonkey.aetheris.gfx.vk;

import org.lwjgl.vulkan.VkCommandBuffer;

/** A command pool of its own and the command buffers allocated from it, which go with it. */
public final class CommandPool extends Resource {
	private final VkCommandBuffer[] buffers;

	CommandPool(VulkanDevice owner, VulkanResources.Entry entry, VkCommandBuffer[] buffers) {
		super(owner, entry);
		this.buffers = buffers;
	}

	/** Its command buffer of this index. */
	public VkCommandBuffer buffer(int index) {
		ensureOpen();
		return buffers[index];
	}
}
