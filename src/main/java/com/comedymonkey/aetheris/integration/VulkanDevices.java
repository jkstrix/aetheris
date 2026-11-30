package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.DeviceShare;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.Ngx;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;

/**
 * The one Vulkan device DLSS, presenting through Vulkan and frame generation share (docs/phases/12-frame-generation.md,
 * step 1; the device work is {@link DeviceShare}'s). Each takes it with the extensions it needs, and the device is made
 * with all of them together; one that needs more than the device has makes it be made again, the others being told to
 * let go first and taking it up again on their next frame. It is closed when the last lets go.
 * <p>
 * Each user still works alone: DLSS with presenting off makes a device with NGX's extensions only, and presenting with
 * no file of NVIDIA's makes one with the presenting extensions only, as each did with a device of its own before. The ray
 * tracer's device (gfx.vk.TracedSun) is not this one: it lives and dies with traced shadows.
 * <p>
 * Render thread only.
 */
final class VulkanDevices {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The users, by the names the share knows them by. */
	static final String UPSCALING = "DLSS", PRESENTING = "presenting";
	private static final DeviceShare<VulkanDevice> SHARE = new DeviceShare<>(wanted -> VulkanDevice.create(null, wanted), VulkanDevice::close);

	private VulkanDevices() {}

	/**
	 * The device, made with at least these extensions, for {@code user}.
	 *
	 * @param letGo what the user does when the device is to be made again for another user: close everything it made on
	 *              it, at once, and take the device up again when next it needs it
	 * @throws IllegalStateException when the device cannot be made (an extension the card does not offer, say)
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	static VulkanDevice take(String user, VulkanDevice.Extensions wanted, DeviceShare.Holder letGo) {
		int before = SHARE.devicesMade();
		boolean had = SHARE.device() != null;
		VulkanDevice device = SHARE.take(user, wanted, letGo);
		if (SHARE.devicesMade() != before)
			LOGGER.info("{} the Vulkan device for {}, on {}, with the instance extensions {} and the device extensions {}", had ? "Made again" : "Made", String.join(" and ",
				SHARE.users()), device.name(), SHARE.made().instance(), SHARE.made().device());
		return device;
	}

	/** {@code user} has closed everything it made on the device and wants it no longer. The last to go closes it. */
	static void release(String user) {
		boolean had = SHARE.device() != null;
		SHARE.release(user);
		if (had && SHARE.device() == null)
			LOGGER.info("The Vulkan device for DLSS and presenting is closed: nothing uses it");
	}

	/** The share itself, for what users share on the device (NGX's instance). */
	static DeviceShare<VulkanDevice> share() {
		return SHARE;
	}

	/**
	 * NGX started on the device as it is now, for DLSS and frame generation to share: NVIDIA's library is started once for
	 * each device (gfx.vk.Ngx says where the guides say so). Started on the first asking, with the libraries of whichever
	 * asks first (both are the same bridge and the same folders), and shut down before the device is closed or made
	 * again. Ask only while holding the device.
	 *
	 * @throws Dlss.Unavailable when NGX will not start, in a player's words
	 */
	static Ngx ngx(Dlss.Libraries libraries) throws Dlss.Unavailable {
		return SHARE.shared("NGX", Ngx.class, device -> Ngx.open(device, libraries));
	}

	/** Who uses the device, for the report: "DLSS and presenting", or "nobody". */
	static String users() {
		return SHARE.users().isEmpty() ? "nobody" : String.join(" and ", SHARE.users());
	}
}
