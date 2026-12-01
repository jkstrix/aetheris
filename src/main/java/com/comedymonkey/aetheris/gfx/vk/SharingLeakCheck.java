package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;

/**
 * For development (review VK8): makes an image Vulkan shares with OpenGL and lets go of it, many times over, on a device
 * of its own, so that what the process's video memory does can be read from outside while the device is still open. Each
 * way of letting go is one variant; the one that does not climb is the order the engine needs. Run on the render thread,
 * through the dev remote's "sharecheck".
 */
public final class SharingLeakCheck {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static VulkanDevice device;

	private SharingLeakCheck() {}

	/**
	 * @param variant "vulkan": made and let go of on Vulkan alone; "gl": imported into OpenGL, the OpenGL texture deleted,
	 *                then the image; "glfinish": as "gl" with OpenGL finished before the image goes; "early": as
	 *                "glfinish", with the image's Windows handle closed straight after the import; "memonly": the memory
	 *                imported as a memory object and deleted, with no texture made on it
	 */
	public static void run(String variant, int times, int width, int height) {
		if (device == null)
			device = VulkanDevice.create(null);
		long start = System.nanoTime();
		// "dedicated": as "gl", on memory dedicated to the image (the card prefers it for an image this size)
		VulkanDevice.devDedicated = variant.equals("dedicated");
		int dedicatedCount = 0;
		for (int i = 0; i < times; i++) {
			VulkanDevice.SharedImage image = device.createSharedColourImage("sharing check", width, height, VK_FORMAT_R32G32B32A32_SFLOAT);
			if (image.dedicated())
				dedicatedCount++;
			Gl46Sharing.Texture texture = null;
			if (variant.equals("memfirst") || variant.equals("tiling"))
				Gl46Sharing.importAndDeleteTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), width, height, 0x8814, variant);
			else if (variant.equals("memonly"))
				Gl46Sharing.importAndDeleteMemory(image.memoryHandle(), image.memoryBytes(), image.dedicated());
			else if (!variant.equals("vulkan")) {
				// 0x8814 is GL_RGBA32F
				texture = Gl46Sharing.importColourTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), width, height, 0x8814);
				if (variant.equals("early"))
					device.closeExportedHandle(image);
			}
			if (texture != null)
				texture.close();
			if (variant.equals("glfinish") || variant.equals("early"))
				Gl46Sharing.finish();
			image.close();
		}
		VulkanDevice.devDedicated = false;
		LOGGER.info(String.format(Locale.ROOT, "sharecheck: %s, %d images of %dx%d (%d on dedicated memory) made and let go of in %.1f ms; device holds %d objects", variant, times,
			width, height, dedicatedCount, (System.nanoTime() - start) / 1.0e6, device.openObjects()));
	}

	/** Closes the check's device, which gives back whatever it still held. */
	public static void close() {
		if (device != null) {
			device.close();
			device = null;
			LOGGER.info("sharecheck: device closed");
		}
	}
}
