package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkImageSubresourceRange;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * A device's conveniences for checking what is shared with OpenGL and for small jobs that wait for their answer: filling
 * a shared image, reading a pixel or a few numbers back, running a compute shader once (the cross-API check, the trace
 * spike, the presenter's probe; the tracer clears its shared images with fill). Each waits for the GPU, or hands over to
 * OpenGL by the semaphores given. VulkanDevice offers them under the same names, which hand on to these.
 */
final class VulkanChecks {
	/** How much the CPU can read back in one go. */
	static final long READBACK_BYTES = 64 << 10;

	private final VulkanDevice device;
	/** A buffer the CPU can read, to copy results into: the device's own, made with it and let go of with it. */
	private final Buffer readback;
	/** For {@link #runCompute}: one set for each layout it has used, written again on each run. */
	private final Map<DescriptorLayout, DescriptorSet> runSets = new HashMap<>();

	VulkanChecks(VulkanDevice device) {
		this.device = device;
		this.readback = device.createBuffer(new BufferDesc("read-back", READBACK_BYTES, BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.STAGING),
			VK_BUFFER_USAGE_TRANSFER_DST_BIT, VulkanResources.Owner.DEVICE, false);
	}

	/**
	 * Fills a shared image (a colour image with the colour, a depth image with {@code red} as its depth) and leaves it
	 * ready to hand over.
	 *
	 * @param after  a semaphore OpenGL signals when it has finished with the image, or null to start straight away
	 * @param signal a semaphore to signal when the fill is done, for OpenGL to wait on; null to wait here instead until
	 *               the GPU has done it
	 */
	void fill(VulkanDevice.SharedImage target, float red, float green, float blue, float alpha, VulkanDevice.SharedSemaphore after, VulkanDevice.SharedSemaphore signal) {
		device.submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				// the whole image is overwritten, so what was in it (and the layout it was in) doesn't matter
				device.transition(commands, target, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, stack);
				VkImageSubresourceRange whole = VkImageSubresourceRange.calloc(stack).aspectMask(VulkanDevice.aspect(target)).levelCount(1).layerCount(1);
				if (target.depth()) {
					vkCmdClearDepthStencilImage(commands, target.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
						VkClearDepthStencilValue.calloc(stack).depth(red), whole);
				} else {
					VkClearColorValue colour = VkClearColorValue.calloc(stack);
					colour.float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
					vkCmdClearColorImage(commands, target.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, colour, whole);
				}
				device.transition(commands, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
		}, after, signal);
	}

	/**
	 * The top-left pixel of a shared image as it is now, whoever wrote it: for a colour image red, green, blue and alpha
	 * as bytes with red lowest; for a depth image the bits of its floating-point depth. Waits for the GPU.
	 *
	 * @param after a semaphore OpenGL signals when it has finished writing the image, or null if it already has
	 */
	int readPixel(VulkanDevice.SharedImage source, VulkanDevice.SharedSemaphore after) {
		return readPixel(source, 0, 0, after);
	}

	/** As {@link #readPixel(VulkanDevice.SharedImage, VulkanDevice.SharedSemaphore)}, of the pixel at column x and row y (row 0 is Vulkan's first, the top of a picture). */
	int readPixel(VulkanDevice.SharedImage source, int x, int y, VulkanDevice.SharedSemaphore after) {
		device.submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				device.transition(commands, source, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stack);
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
				region.imageSubresource().aspectMask(VulkanDevice.aspect(source)).layerCount(1);
				region.imageOffset().set(x, y, 0);
				region.imageExtent().set(1, 1, 1);
				vkCmdCopyImageToBuffer(commands, source.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.handle(), region);
				device.transition(commands, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
		}, after, null);
		return readback.mapped().getInt(0);
	}

	/** The first {@code count} 32-bit values of a shared buffer as they are now. Waits for the GPU. */
	int[] readInts(VulkanDevice.SharedBuffer source, int count) {
		long bytes = (long) count * Integer.BYTES;
		if (bytes > READBACK_BYTES || bytes > source.sizeBytes())
			throw new IllegalArgumentException("can't read " + count + " values back in one go");
		device.submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, source.handle(), readback.handle(), VkBufferCopy.calloc(1, stack).size(bytes));
			}
		}, null, null);
		int[] values = new int[count];
		readback.mapped().asIntBuffer().get(values);
		return values;
	}

	/**
	 * Runs a compute shader once with a buffer as its storage block at binding 0, and waits until it is done. The
	 * pipeline is built on the first run of a shader and reused by every later run of the same one.
	 *
	 * @param spirv  the compiled shader ({@link VulkanShaderCompiler})
	 * @param groups work groups along x
	 */
	void runCompute(ByteBuffer spirv, Buffer storage, int groups) {
		DescriptorLayout layout = device.descriptorLayout(new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		ComputePipeline pipeline = device.computePipeline("a compute shader run once", spirv, layout, 0);
		// (a run waits for the GPU before it returns, so the one set can be written again for the next)
		DescriptorSet set = runSets.computeIfAbsent(layout, key -> device.createDescriptorSet("a compute shader run once", key, VulkanResources.Owner.DEVICE));
		set.writeBuffer(0, storage);
		device.submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
				vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
				vkCmdDispatch(commands, groups, 1, 1);
			}
		}, null, null);
	}
}
