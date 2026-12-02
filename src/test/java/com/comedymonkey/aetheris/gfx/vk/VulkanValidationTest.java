package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * What the validation layer's findings are told apart by, and the names the device gives its objects so that a finding
 * names them (review INT-15). The findings quoted are those of batch 4's run with frame generation on.
 */
class VulkanValidationTest {
	@Test
	void aFindingOnAnImageNgxMadeAndNamedItselfIsToldApart() {
		assertTrue(VulkanValidation.aboutNgxOwnImage("[ Debug region: nv.ngx.dlssg.Evaluate ] vkQueueSubmit(): pSubmits[0] command buffer VkCommandBuffer 0x1fd295180d0 "
			+ "expects VkImage 0x4f1a0000004f1a[nv.ngx.dlssg.resource] (subresource: aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, mipLevel = 0, arrayLayer = 0) to be in "
			+ "layout VK_IMAGE_LAYOUT_GENERAL--instead, current layout is VK_IMAGE_LAYOUT_UNDEFINED."));
	}

	@Test
	void findingsOnTheModsOwnObjectsAreNot() {
		// an image of the mod's, named by the device, in the same finding
		assertFalse(VulkanValidation.aboutNgxOwnImage("[ Debug region: nv.ngx.dlssg.Evaluate ] vkQueueSubmit(): pSubmits[0] command buffer VkCommandBuffer 0x1 "
			+ "expects VkImage 0x4e540000004e54[aetheris: presenting: the finished frame] (subresource: aspectMask = VK_IMAGE_ASPECT_COLOR_BIT) to be in layout "
			+ "VK_IMAGE_LAYOUT_GENERAL--instead, current layout is VK_IMAGE_LAYOUT_UNDEFINED."));
		// one with no name at all
		assertFalse(VulkanValidation.aboutNgxOwnImage("vkQueueSubmit(): pSubmits[0] command buffer VkCommandBuffer 0x1 expects VkImage 0x4e54 (subresource: "
			+ "aspectMask = VK_IMAGE_ASPECT_COLOR_BIT) to be in layout VK_IMAGE_LAYOUT_GENERAL--instead, current layout is VK_IMAGE_LAYOUT_UNDEFINED."));
		// the other two findings of that run
		assertFalse(VulkanValidation.aboutNgxOwnImage("vkCmdPipelineBarrier(): pImageMemoryBarriers[0].image (VkImage 0x4e540000004e54) cannot transition the layout "
			+ "of aspect=VK_IMAGE_ASPECT_COLOR_BIT, level=0, layer=0 from VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL when the previous known layout is VK_IMAGE_LAYOUT_GENERAL."));
		assertFalse(VulkanValidation.aboutNgxOwnImage("vkGetBufferDeviceAddress(): pInfo->buffer (VkBuffer 0x4e6a0000004e6a) was created with "
			+ "VK_BUFFER_USAGE_2_TRANSFER_DST_BIT|VK_BUFFER_USAGE_2_STORAGE_BUFFER_BIT but requires VK_BUFFER_USAGE_2_SHADER_DEVICE_ADDRESS_BIT."));
		// a finding that is not about a layout, on an object of NGX's
		assertFalse(VulkanValidation.aboutNgxOwnImage("vkDestroyImage(): VkImage 0x4f1a0000004f1a[nv.ngx.dlssg.resource] is in use."));
		assertFalse(VulkanValidation.aboutNgxOwnImage(null));
	}

	@Test
	void objectsAreNamedByTheirLabelsMarkedAsTheMods() {
		assertEquals("aetheris: frame generation: set 0 interpolation left out", VulkanDevice.objectName("frame generation: set 0 interpolation left out"));
		assertEquals("aetheris", VulkanDevice.objectName(""));
		assertEquals("aetheris", VulkanDevice.objectName(null));
		String longName = VulkanDevice.objectName("x".repeat(500));
		assertEquals(VulkanDevice.OBJECT_NAME_LENGTH, longName.length());
		assertTrue(longName.endsWith("..."));
	}

	@Test
	void buffersAreAddressedWithRayTracingOrWhereALibraryAsksForTheExtension() {
		assertTrue(VulkanDevice.addressesBuffers(true, List.of()));
		assertTrue(VulkanDevice.addressesBuffers(false, List.of("VK_KHR_external_memory_win32", "VK_KHR_buffer_device_address")));
		assertFalse(VulkanDevice.addressesBuffers(false, List.of("VK_KHR_external_memory_win32")));
	}
}
