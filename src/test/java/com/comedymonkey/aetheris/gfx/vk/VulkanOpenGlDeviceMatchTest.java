package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.gl46.Gl46DeviceIdentity;

/** The OpenGL-to-Vulkan adapter match used when choosing a physical device. */
class VulkanOpenGlDeviceMatchTest {
	@Test
	void deviceUuidMustMatch() {
		byte[] uuid = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
		byte[] other = Arrays.copyOf(uuid, 16);
		other[15] ^= 1;
		Gl46DeviceIdentity openGl = Gl46DeviceIdentity.forTest(uuid, uuid, null, 0);
		assertTrue(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(uuid), buffer(uuid), buffer(new byte[8]), 0, false));
		assertFalse(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(other), buffer(uuid), buffer(new byte[8]), 0, false));
	}

	@Test
	void luidCheckedWhenBothSidesOfferIt() {
		byte[] uuid = new byte[Gl46DeviceIdentity.UUID_BYTES];
		byte[] luid = {9, 8, 7, 6, 5, 4, 3, 2};
		Gl46DeviceIdentity openGl = Gl46DeviceIdentity.forTest(uuid, uuid, luid, 3);
		assertTrue(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(uuid), buffer(uuid), buffer(luid), 3, true));
		assertFalse(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(uuid), buffer(uuid), buffer(luid), 1, true));
	}

	@Test
	void driverUuidMustMatch() {
		byte[] device = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
		byte[] driver = {16, 15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1};
		byte[] otherDriver = Arrays.copyOf(driver, 16);
		otherDriver[0] ^= 1;
		Gl46DeviceIdentity openGl = Gl46DeviceIdentity.forTest(device, driver, null, 0);
		assertTrue(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(device), buffer(driver), buffer(new byte[8]), 0, false));
		assertFalse(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(device), buffer(otherDriver), buffer(new byte[8]), 0, false));
	}

	@Test
	void luidIgnoredWhenOnlyOneSideOffersIt() {
		byte[] uuid = new byte[Gl46DeviceIdentity.UUID_BYTES];
		byte[] luid = {9, 8, 7, 6, 5, 4, 3, 2};
		// OpenGL gives none: Vulkan's is not compared
		assertTrue(VulkanOpenGlDeviceMatch.matchesIdentity(Gl46DeviceIdentity.forTest(uuid, uuid, null, 0), buffer(uuid), buffer(uuid), buffer(luid), 1, true));
		// Vulkan's is not valid: OpenGL's is not compared
		assertTrue(VulkanOpenGlDeviceMatch.matchesIdentity(Gl46DeviceIdentity.forTest(uuid, uuid, luid, 1), buffer(uuid), buffer(uuid), buffer(new byte[8]), 0, false));
	}

	@Test
	void differentLuidRefused() {
		byte[] uuid = new byte[Gl46DeviceIdentity.UUID_BYTES];
		Gl46DeviceIdentity openGl = Gl46DeviceIdentity.forTest(uuid, uuid, new byte[] {1, 0, 0, 0, 0, 0, 0, 0}, 1);
		assertFalse(VulkanOpenGlDeviceMatch.matchesIdentity(openGl, buffer(uuid), buffer(uuid), buffer(new byte[] {2, 0, 0, 0, 0, 0, 0, 0}), 1, true));
	}

	private static ByteBuffer buffer(byte[] bytes) {
		return ByteBuffer.wrap(bytes);
	}
}