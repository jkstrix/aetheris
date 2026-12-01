package com.comedymonkey.aetheris.integration;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.DeviceShare;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.Ngx;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;

import net.minecraft.client.Minecraft;

/**
 * The one Vulkan device DLSS, presenting through Vulkan and frame generation share (docs/phases/12-frame-generation.md,
 * step 1; the device work is {@link DeviceShare}'s). Each takes it with the extensions it needs, and the device is made
 * with all of them together; one that needs more than the device has makes it be made again, the others being told to
 * let go first and taking it up again on their next frame. It is closed when the last lets go.
 * <p>
 * Whichever user makes the device first, it is made with what is asked ahead as well ({@link #ahead}): the presenting
 * extensions, and NGX's for DLSS and for frame generation when NVIDIA's library of each is already in its folder. So
 * the device is made once with the union of what its users can ask for, in whatever order DLSS, presenting and frame
 * generation are switched on, and neither it nor NGX is started a second time (reviews VK7 and VK14). Making it again,
 * with every user letting go, is left for what cannot be known up front: a library of NVIDIA's downloaded while the game
 * runs, or a card that cannot have the union. Each user still works alone. The ray tracer's device (gfx.vk.TracedSun) is not this one: it lives and dies with traced shadows.
 * <p>
 * Render thread only.
 */
final class VulkanDevices {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The users, by the names the share knows them by. */
	static final String UPSCALING = "DLSS", PRESENTING = "presenting";
	private static final DeviceShare<VulkanDevice> SHARE = new DeviceShare<>(wanted -> VulkanDevice.create(null, wanted), VulkanDevice::close, VulkanDevices::ahead);
	/** The libraries of NVIDIA whose extensions are asked ahead, when their file is in its folder and is the pinned one. */
	static final Set<DlssFiles.Nvidia> AHEAD = EnumSet.allOf(DlssFiles.Nvidia.class);
	/**
	 * NGX's extensions for each of NVIDIA's libraries, asked once a session: each asking makes a Vulkan instance to ask
	 * on, and the answer does not change while the game runs.
	 */
	private static final Map<DlssFiles.Nvidia, VulkanDevice.Extensions> NGX_ASKED = new EnumMap<>(DlssFiles.Nvidia.class);
	/** The libraries of NVIDIA whose asking ahead failed this session, not asked ahead again. */
	private static final Set<DlssFiles.Nvidia> NOT_AHEAD = EnumSet.noneOf(DlssFiles.Nvidia.class);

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

	/**
	 * The Vulkan extensions NGX needs for one of NVIDIA's libraries on this card (Dlss.Libraries#extensions), asked once a
	 * session and remembered.
	 *
	 * @throws Dlss.Unavailable when NGX cannot say, or says the card cannot run the feature
	 */
	static VulkanDevice.Extensions ngxExtensions(Dlss.Libraries libraries, DlssFiles.Nvidia library) throws Dlss.Unavailable {
		VulkanDevice.Extensions known = NGX_ASKED.get(library);
		if (known != null)
			return known;
		Dlss.Extensions asked = libraries.extensions(library);
		known = new VulkanDevice.Extensions(asked.instance(), asked.device());
		NGX_ASKED.put(library, known);
		return known;
	}

	/**
	 * What every shared device is made with besides what its users ask for, if it can be: the presenting extensions, and
	 * NGX's for each library of {@link #AHEAD} whose file is in its folder and is the pinned one (checked as before
	 * loading it). Nothing elsewhere than on Windows, where neither presenting nor DLSS runs. Asked by the share each time
	 * it makes a device, on the render thread.
	 */
	private static VulkanDevice.Extensions ahead() {
		if (!DlssFiles.platformSupported())
			return VulkanDevice.Extensions.NONE;
		VulkanDevice.Extensions ahead = VulkanDevice.Extensions.PRESENTATION;
		Minecraft mc = Minecraft.getInstance();
		DlssFiles files = new DlssFiles(mc.gameDirectory.toPath());
		Dlss.Libraries libraries = null;
		for (DlssFiles.Nvidia library : AHEAD) {
			if (NOT_AHEAD.contains(library))
				continue;
			VulkanDevice.Extensions known = NGX_ASKED.get(library);
			if (known == null) {
				// (a file missing now may be downloaded later and asked for then)
				if (files.state(library) != DlssFiles.NvidiaState.READY)
					continue;
				try {
					if (libraries == null)
						libraries = Dlss.Libraries.load(mc.gameDirectory.toPath(), modVersion(), Set.of());
					known = ngxExtensions(libraries, library);
				} catch (Dlss.Unavailable | LinkageError | RuntimeException e) {
					NOT_AHEAD.add(library);
					LOGGER.info("What {} needs of Vulkan is not asked ahead: {}", library.feature(), e.getMessage());
					continue;
				}
			}
			ahead = ahead.with(known);
		}
		return ahead;
	}

	private static String modVersion() {
		return net.neoforged.fml.ModList.get().getModContainerById(AetherisClient.MOD_ID).map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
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

	/**
	 * Has NGX started again when it was started before this library of NVIDIA was in its folder (downloaded since, while
	 * the game runs): NGX finds its libraries once, as it starts, and a feature whose library came later is refused when
	 * run ({@link Ngx#knows}). The device is closed with NGX, every user letting go and keeping its place, and each takes
	 * up the new device, and NGX started anew on it, when next it needs them. Call it holding nothing made on the device.
	 *
	 * @return whether it was: the device is then gone, to be taken again
	 */
	static boolean startNgxAgainFor(com.comedymonkey.aetheris.gfx.vk.DlssFiles.Nvidia library) {
		Ngx kept = SHARE.kept("NGX", Ngx.class);
		if (kept == null || kept.knows(library))
			return false;
		LOGGER.info("The {} library of NVIDIA came after NVIDIA's NGX was started, which then cannot run it: NGX is started again, on a Vulkan device made anew",
			library.feature());
		SHARE.makeAnew();
		return true;
	}

	/** Who uses the device, for the report: "DLSS and presenting", or "nobody". */
	static String users() {
		return SHARE.users().isEmpty() ? "nobody" : String.join(" and ", SHARE.users());
	}
}
