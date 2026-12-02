package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK10.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

/**
 * A descriptor set with a pool of its own. What is written to a binding must be of the kind the layout gives that
 * binding; a write is checked against it.
 */
public final class DescriptorSet extends Resource {
	private final long handle;
	private final DescriptorLayout layout;

	DescriptorSet(VulkanDevice owner, VulkanResources.Entry entry, long handle, DescriptorLayout layout) {
		super(owner, entry);
		this.handle = handle;
		this.layout = layout;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}

	/** A whole buffer, at a storage or uniform buffer binding. */
	public void writeBuffer(int binding, Buffer buffer) {
		int type = typeAt(binding, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkUpdateDescriptorSets(device().device(), VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding).descriptorType(type).descriptorCount(1)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.handle()).offset(0).range(VK_WHOLE_SIZE)), null);
		}
	}

	/** An image a shader reads and writes, in the general layout. */
	public void writeStorageImage(int binding, ImageView view) {
		typeAt(binding, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkUpdateDescriptorSets(device().device(), VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
				.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
				.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view.handle()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)), null);
		}
	}

	/** An image a shader samples, in the layout for being read by shaders. */
	public void writeSampledImage(int binding, ImageView view, Sampler sampler) {
		writeSampledImage(binding, view, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
	}

	/**
	 * An image a shader samples.
	 *
	 * @param imageLayout the Vulkan layout the image will be in when the shader runs
	 */
	public void writeSampledImage(int binding, ImageView view, Sampler sampler, int imageLayout) {
		typeAt(binding, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkUpdateDescriptorSets(device().device(), VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
				.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
				.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler.handle()).imageView(view.handle()).imageLayout(imageLayout)),
				null);
		}
	}

	public void writeAccelerationStructure(int binding, AccelerationStructure structure) {
		typeAt(binding, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			vkUpdateDescriptorSets(device().device(), VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
				.descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1)
				.pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default().pAccelerationStructures(stack.longs(structure.handle())).address()),
				null);
		}
	}

	private int typeAt(int binding, int... allowed) {
		int type = DescriptorBinding.find(layout.bindings(), binding).type();
		for (int kind : allowed)
			if (kind == type)
				return type;
		throw new IllegalArgumentException(label() + ": binding " + binding + " is of descriptor type " + type + ", not the kind being written to it");
	}
}
