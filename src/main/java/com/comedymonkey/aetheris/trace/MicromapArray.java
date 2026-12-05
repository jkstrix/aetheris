package com.comedymonkey.aetheris.trace;

import static org.lwjgl.vulkan.EXTOpacityMicromap.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR;
import static org.lwjgl.vulkan.KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR;
import static org.lwjgl.vulkan.KHRSynchronization2.vkCmdPipelineBarrier2KHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.LongBuffer;
import java.util.function.Consumer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkMicromapBuildInfoEXT;
import org.lwjgl.vulkan.VkMicromapBuildSizesInfoEXT;
import org.lwjgl.vulkan.VkMicromapCreateInfoEXT;
import org.lwjgl.vulkan.VkMicromapUsageEXT;

import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanResources;

/**
 * One atlas's opacity micromaps on the card (OpacityMicromaps.Plan, built once when the ray shader's atlas is given:
 * RayScene.setAtlas), and the table vk/micromap_indices.comp looks each triangle's region up in. A bottom-level
 * structure built with them refers to them for as long as it lives, so they are kept until the last such structure has
 * gone ({@link #users}), even after the atlas has been given again. Windows only, as the tracer is.
 */
final class MicromapArray {
	private final Consumer<Buffer> giveBack;
	private final VulkanResources.Entry entry;
	private final Buffer storage, table;
	/** The micromap's handle, as a structure's geometry refers to it. */
	final long handle;
	/** The table's address, and what the indices' shader is told of it and of the atlas (OpacityMicromaps.Plan). */
	final long tableAddress;
	final int shift, probes, atlasWidth, atlasHeight, level;
	final float tolerance;
	/** What {@code vkGetMicromapBuildSizesEXT} asked for, after the usage count was set. */
	final long deviceBytes;
	/** How many bottom-level structures built with these are alive; and whether these are still the atlas's. */
	int users;
	boolean current = true;

	private MicromapArray(VulkanDevice vulkan, Consumer<Buffer> giveBack, long handle, Buffer storage, Buffer table,
		OpacityMicromaps.Plan plan, long deviceBytes) {
		this.giveBack = giveBack;
		this.handle = handle;
		this.storage = storage;
		this.table = table;
		this.deviceBytes = deviceBytes;
		this.tableAddress = table.deviceAddress();
		this.shift = plan.shift();
		this.probes = plan.probes();
		this.atlasWidth = plan.atlasWidth();
		this.atlasHeight = plan.atlasHeight();
		this.level = plan.level();
		this.tolerance = plan.tolerance();
		VkDevice device = vulkan.device();
		this.entry = vulkan.track("opacity micromap", "traced light: the atlas's opacity micromaps", () -> vkDestroyMicromapEXT(device, handle, null));
	}

	/**
	 * Builds a plan's micromaps on the card, and waits for them: their data and the table of regions go up, the micromap is
	 * built, and what only the build read is let go of.
	 */
	static MicromapArray build(VulkanDevice vulkan, LampKeeping.BufferMaker buffers, Consumer<Buffer> giveBack, OpacityMicromaps.Plan plan) {
		VkDevice device = vulkan.device();
		int input = VK_BUFFER_USAGE_MICROMAP_BUILD_INPUT_READ_ONLY_BIT_EXT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
		long dataBytes = plan.data().capacity(), triangleBytes = (long) plan.micromaps() * 8;
		Buffer data = buffers.make("traced light: opacity micromaps' data", dataBytes, input, true);
		Buffer triangles = buffers.make("traced light: opacity micromaps' triangles", triangleBytes, input, true);
		Buffer table = buffers.make("traced light: opacity micromaps' regions", (long) plan.table().length * Integer.BYTES,
			VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
		Buffer storage = null, scratch = null;
		long handle = VK_NULL_HANDLE;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			MemoryUtil.memCopy(MemoryUtil.memAddress(plan.data()), data.mappedAddress(), dataBytes);
			// (each micromap's place in the data, its subdivision level and its format: VkMicromapTriangleEXT, 8 bytes)
			int bytes = OpacityMicromaps.bytesOf(plan.level());
			long at = triangles.mappedAddress();
			for (int i = 0; i < plan.micromaps(); i++) {
				MemoryUtil.memPutInt(at + i * 8L, i * bytes);
				MemoryUtil.memPutShort(at + i * 8L + 4, (short) plan.level());
				MemoryUtil.memPutShort(at + i * 8L + 6, (short) VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
			}
			long tableAt = table.mappedAddress();
			for (int i = 0; i < plan.table().length; i++)
				MemoryUtil.memPutInt(tableAt + i * 4L, plan.table()[i]);

			VkMicromapUsageEXT.Buffer usage = VkMicromapUsageEXT.calloc(1, stack);
			usage.get(0).count(plan.micromaps()).subdivisionLevel(plan.level()).format(VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
			VkMicromapBuildInfoEXT.Buffer info = VkMicromapBuildInfoEXT.calloc(1, stack);
			info.get(0).sType$Default()
				.type(VK_MICROMAP_TYPE_OPACITY_MICROMAP_EXT)
				// (-Daetheris.omm.debug=fastbuild: built for a fast build, which the driver lays out otherwise)
				.flags(RayScene.DBG.contains("fastbuild") ? VK_BUILD_MICROMAP_PREFER_FAST_BUILD_BIT_EXT : VK_BUILD_MICROMAP_PREFER_FAST_TRACE_BIT_EXT)
				.mode(VK_BUILD_MICROMAP_MODE_BUILD_EXT)
				// (LWJGL's pUsageCounts stores the pointer and leaves usageCountsCount at 0, which tells the build there
				// are no micromaps. The count has to be set on its own.)
				.usageCountsCount(usage.remaining())
				.pUsageCounts(usage)
				.triangleArrayStride(8);
			info.get(0).data().deviceAddress(data.deviceAddress());
			info.get(0).triangleArray().deviceAddress(triangles.deviceAddress());
			VkMicromapBuildSizesInfoEXT sizes = VkMicromapBuildSizesInfoEXT.calloc(stack).sType$Default();
			vkGetMicromapBuildSizesEXT(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info.get(0), sizes);
			// (-Daetheris.omm.debug=guard: the storage 64 MB larger and the micromap placed after that, to tell whether something
			// outside the micromaps writes over the start of their memory)
			long guard = RayScene.DBG.contains("guard") ? 64L << 20 : 0;
			// (-Daetheris.omm.debug=tail: the micromap made twice its size and 64 MB more, in storage as large, to tell
			// whether the card reads past the size it asked for)
			long size = RayScene.DBG.contains("tail") ? sizes.micromapSize() * 2 + (64L << 20) : sizes.micromapSize();
			storage = buffers.make("traced light: opacity micromaps", size + guard, VK_BUFFER_USAGE_MICROMAP_STORAGE_BIT_EXT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
				false);
			scratch = buffers.make("traced light: opacity micromaps' build scratch", sizes.buildScratchSize() + 256,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			LongBuffer made = stack.mallocLong(1);
			int result = vkCreateMicromapEXT(device, VkMicromapCreateInfoEXT.calloc(stack).sType$Default().buffer(storage.handle()).offset(guard).size(size)
				.type(VK_MICROMAP_TYPE_OPACITY_MICROMAP_EXT), null, made);
			if (result != VK_SUCCESS)
				throw new IllegalStateException("Vulkan error " + result + " while making the opacity micromaps");
			handle = made.get(0);
			info.get(0).dstMicromap(handle);
			info.get(0).scratchData().deviceAddress(scratch.deviceAddress() + 255 & ~255L);
			vulkan.runAndWait(commandBuffer -> {
				vkCmdBuildMicromapsEXT(commandBuffer, info);
				// (the micromaps written before any structure's build reads them, in any later commands on the queue: the
				// micromap build's stage and accesses are named only in synchronization2, which the device is made with
				// wherever it is made with micromaps, VulkanDevice.createDevice)
				try (MemoryStack inner = MemoryStack.stackPush()) {
					vkCmdPipelineBarrier2KHR(commandBuffer, VkDependencyInfo.calloc(inner).sType$Default().pMemoryBarriers(VkMemoryBarrier2.calloc(1, inner).sType$Default()
						.srcStageMask(VK_PIPELINE_STAGE_2_MICROMAP_BUILD_BIT_EXT).srcAccessMask(VK_ACCESS_2_MICROMAP_WRITE_BIT_EXT)
						.dstStageMask(VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR).dstAccessMask(VK_ACCESS_2_MICROMAP_READ_BIT_EXT)));
				}
			});
			MicromapArray array = new MicromapArray(vulkan, giveBack, handle, storage, table, plan, sizes.micromapSize());
			handle = VK_NULL_HANDLE;
			storage = null;
			table = null;
			return array;
		} finally {
			if (handle != VK_NULL_HANDLE)
				vkDestroyMicromapEXT(device, handle, null);
			if (storage != null)
				giveBack.accept(storage);
			if (table != null)
				giveBack.accept(table);
			if (scratch != null)
				giveBack.accept(scratch);
			giveBack.accept(data);
			giveBack.accept(triangles);
		}
	}

	/** Whether these may be let go of: no longer the atlas's, and no structure alive built with them. */
	boolean unused() {
		return !current && users == 0;
	}

	/** Lets the micromaps and the table go: only once nothing the GPU still has refers to them. */
	void close() {
		entry.release();
		giveBack.accept(storage);
		giveBack.accept(table);
	}
}
