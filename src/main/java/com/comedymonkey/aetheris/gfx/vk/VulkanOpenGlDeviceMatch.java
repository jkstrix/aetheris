package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import com.comedymonkey.aetheris.gfx.gl46.Gl46DeviceIdentity;

/**
 * Whether a Vulkan physical device is the adapter OpenGL is drawing on. Memory and semaphores pass between the two only
 * when both the device UUID and the driver UUID agree (Vulkan's external memory rules; {@code GL_EXT_memory_object}
 * gives OpenGL's side of both); where both sides give a Windows LUID it must agree too, with its node mask.
 */
final class VulkanOpenGlDeviceMatch {
	private VulkanOpenGlDeviceMatch() {}

	static boolean matches(Gl46DeviceIdentity openGl, VkPhysicalDevice device, MemoryStack stack) {
		VkPhysicalDeviceIDProperties ids = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
		VkPhysicalDeviceProperties2 properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(ids);
		vkGetPhysicalDeviceProperties2(device, properties);
		return matches(openGl, ids);
	}

	/** Vulkan's identifiers of a device, as text in the form {@link Gl46DeviceIdentity#toString} gives OpenGL's, for messages. */
	static String describe(VkPhysicalDevice device, MemoryStack stack) {
		VkPhysicalDeviceIDProperties ids = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
		vkGetPhysicalDeviceProperties2(device, VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(ids));
		return "device " + hex(ids.deviceUUID()) + ", driver " + hex(ids.driverUUID())
			+ (ids.deviceLUIDValid() ? ", LUID " + hex(ids.deviceLUID()) + " node mask " + ids.deviceNodeMask() : "");
	}

	private static String hex(ByteBuffer bytes) {
		StringBuilder text = new StringBuilder(bytes.capacity() * 2);
		for (int i = 0; i < bytes.capacity(); i++)
			text.append(Character.forDigit((bytes.get(i) >> 4) & 15, 16)).append(Character.forDigit(bytes.get(i) & 15, 16));
		return text.toString();
	}

	static boolean matches(Gl46DeviceIdentity openGl, VkPhysicalDeviceIDProperties ids) {
		return matchesIdentity(openGl, ids.deviceUUID(), ids.driverUUID(), ids.deviceLUID(), ids.deviceNodeMask(), ids.deviceLUIDValid());
	}

	static boolean matchesIdentity(Gl46DeviceIdentity openGl, ByteBuffer vkDeviceUuid, ByteBuffer vkDriverUuid, ByteBuffer vkLuid, int vkNodeMask,
		boolean vkLuidValid) {
		if (!bytesEqual(openGl.deviceUuid(), vkDeviceUuid) || !bytesEqual(openGl.driverUuid(), vkDriverUuid))
			return false;
		byte[] luid = openGl.deviceLuid();
		if (luid != null && vkLuidValid)
			return luidAndMaskEqual(luid, openGl.deviceNodeMask(), vkLuid, vkNodeMask);
		return true;
	}

	private static boolean luidAndMaskEqual(byte[] openGlLuid, int openGlMask, ByteBuffer vulkanLuid, int vulkanMask) {
		for (int i = 0; i < Gl46DeviceIdentity.LUID_BYTES; i++)
			if (vulkanLuid.get(i) != openGlLuid[i])
				return false;
		return vulkanMask == openGlMask;
	}

	static boolean bytesEqual(byte[] left, ByteBuffer right) {
		if (left.length != right.capacity())
			return false;
		for (int i = 0; i < left.length; i++)
			if (left[i] != right.get(i))
				return false;
		return true;
	}
}