package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME;
import static org.lwjgl.vulkan.EXTDebugUtils.vkCreateDebugUtilsMessengerEXT;
import static org.lwjgl.vulkan.EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT;
import static org.lwjgl.vulkan.VK10.VK_FALSE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkEnumerateInstanceLayerProperties;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkLayerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Khronos's validation layer on the engine's Vulkan devices, for development: {@code -Daetheris.vkValidation=true}.
 * Its warnings and errors go to the game's log. Off by default, and nothing here runs when it is off. The layer comes
 * with the Vulkan SDK; where it is not installed the switch says so once and the devices are made without it.
 *
 * <p>In a dev run: {@code gradlew runClientWorld -PvkValidation}. The game must run on a JDK whose own
 * {@code msvcp140.dll} is 14.40 or newer: Java loads the copy in its {@code bin} before Windows's, and the SDK's layer
 * (1.4.363) crashes inside an older one when the instance is made (Temurin 21.0.4 carries 14.36; 21.0.13 carries 14.40,
 * and is this machine's JDK since 2026-12-01). The dev run takes the JDK Gradle itself runs on, which is
 * {@code JAVA_HOME}'s.
 * <p>
 * With the layer on, the instance has VK_EXT_debug_utils, and the device names its buffers, images and views by their
 * labels ({@link VulkanDevice}), so that a finding says which of the mod's objects it is about.
 */
final class VulkanValidation {
	static final String LAYER = "VK_LAYER_KHRONOS_validation";
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** Each instance's messenger, to be destroyed before the instance. */
	private static final Map<Long, Long> MESSENGERS = new ConcurrentHashMap<>();
	/** Made once and kept for the session: the layer calls it from any thread, for as long as an instance lives. */
	private static VkDebugUtilsMessengerCallbackEXT callback;
	private static volatile boolean missingLogged;

	private VulkanValidation() {}

	static boolean wanted() {
		return Boolean.getBoolean("aetheris.vkValidation");
	}

	/** The layers to enable on an instance: the validation layer when wanted and installed, else none. */
	static List<String> layers() {
		if (!wanted())
			return List.of();
		if (installed())
			return List.of(LAYER);
		if (!missingLogged) {
			missingLogged = true;
			LOGGER.warn("aetheris.vkValidation is set, but {} is not installed (it comes with the Vulkan SDK); Vulkan runs without it", LAYER);
		}
		return List.of();
	}

	/** The instance extensions given, with the debug messenger's added when the layer is to be enabled. */
	static List<String> instanceExtensions(List<String> extensions, List<String> layers) {
		if (layers.isEmpty() || extensions.contains(VK_EXT_DEBUG_UTILS_EXTENSION_NAME))
			return extensions;
		List<String> with = new ArrayList<>(extensions);
		with.add(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
		return with;
	}

	private static boolean installed() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer count = stack.mallocInt(1);
			if (vkEnumerateInstanceLayerProperties(count, null) != VK_SUCCESS || count.get(0) == 0)
				return false;
			// (too large for the stack: 520 bytes a layer)
			VkLayerProperties.Buffer layers = VkLayerProperties.malloc(count.get(0));
			try {
				vkEnumerateInstanceLayerProperties(count, layers);
				for (int i = 0; i < count.get(0); i++)
					if (LAYER.equals(layers.get(i).layerNameString()))
						return true;
				return false;
			} finally {
				layers.free();
			}
		}
	}

	/** Sends the layer's warnings and errors about this instance to the log; nothing when the layer is not enabled. */
	static void attach(VkInstance instance, List<String> layers) {
		if (layers.isEmpty())
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer messenger = stack.mallocLong(1);
			int result = vkCreateDebugUtilsMessengerEXT(instance, VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
				.sType$Default()
				.messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
				.messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT
					| VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT)
				.pfnUserCallback(callback()), null, messenger);
			if (result != VK_SUCCESS) {
				LOGGER.warn("{} is enabled, but its messenger could not be made (error {}); its findings will not reach the log", LAYER, result);
				return;
			}
			MESSENGERS.put(instance.address(), messenger.get(0));
			LOGGER.info("{} is enabled on a Vulkan instance; its warnings and errors go to this log", LAYER);
		}
	}

	/** Before the instance is destroyed. */
	static void detach(VkInstance instance) {
		Long messenger = MESSENGERS.remove(instance.address());
		if (messenger != null)
			vkDestroyDebugUtilsMessengerEXT(instance, messenger, null);
	}

	/**
	 * A finding that an image NGX made and named itself ("nv.ngx.dlssg.resource", say) was first used in the general layout
	 * while still in the undefined one. NVIDIA's frame generation does that with the images of its own it makes for a
	 * feature, once each, at the feature's first evaluation (seen 2026-12-01, review INT-15). The mod has no handle on
	 * those images and cannot move them, so the finding is logged as information about NVIDIA's library rather than as
	 * an error of the mod's.
	 */
	private static final Pattern NGX_OWN_IMAGE_LAYOUT = Pattern.compile("expects VkImage 0x[0-9a-fA-F]+\\[nv\\.ngx\\.[^\\]]*\\][^\\n]*to be in layout");

	/** Whether a finding is about the layout of an image NGX made and named itself, not one of the mod's. */
	static boolean aboutNgxOwnImage(String message) {
		return message != null && NGX_OWN_IMAGE_LAYOUT.matcher(message).find();
	}

	private static synchronized VkDebugUtilsMessengerCallbackEXT callback() {
		if (callback == null)
			callback = VkDebugUtilsMessengerCallbackEXT.create((severity, types, data, user) -> {
				String message = VkDebugUtilsMessengerCallbackDataEXT.create(data).pMessageString();
				if (aboutNgxOwnImage(message))
					LOGGER.info("Vulkan validation, about an image of NVIDIA's NGX that the mod does not make or hold: {}", message);
				else if ((severity & VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0)
					LOGGER.error("Vulkan validation: {}", message);
				else
					LOGGER.warn("Vulkan validation: {}", message);
				return VK_FALSE;
			});
		return callback;
	}
}
