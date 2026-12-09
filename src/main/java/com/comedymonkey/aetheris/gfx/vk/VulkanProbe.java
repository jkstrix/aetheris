package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_VERSION_MAJOR;
import static org.lwjgl.vulkan.VK10.VK_VERSION_MINOR;
import static org.lwjgl.vulkan.VK10.VK_VERSION_PATCH;
import static org.lwjgl.vulkan.VK10.vkCreateInstance;
import static org.lwjgl.vulkan.VK10.vkDestroyInstance;
import static org.lwjgl.vulkan.VK10.vkEnumerateDeviceExtensionProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceMemoryProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

/**
 * Asks the system's Vulkan what the graphics card offers, without keeping anything open: whether there is a Vulkan
 * device at all, whether it can trace rays, and whether it can share memory with the OpenGL context the game draws in
 * (docs/architecture/00-rendering-architecture.md, section 9.1). The engine's hardware ray tracing and upscaling depend
 * on all three.
 * <p>
 * Safe to call when Vulkan, or this mod's Vulkan binding, is missing: the answer then says so.
 */
public final class VulkanProbe {
	/** What ray-traced lighting needs: acceleration structures, and a way to trace against them from any shader. */
	static final List<String> RAY_TRACING = List.of(
		"VK_KHR_acceleration_structure", "VK_KHR_ray_query", "VK_KHR_deferred_host_operations");
	/** What sharing images and buffers with OpenGL needs on Windows. */
	static final List<String> SHARING_WINDOWS = List.of("VK_KHR_external_memory_win32", "VK_KHR_external_semaphore_win32");
	/** The same on Linux. */
	static final List<String> SHARING_LINUX = List.of("VK_KHR_external_memory_fd", "VK_KHR_external_semaphore_fd");

	private VulkanProbe() {}

	/**
	 * What the probe found.
	 *
	 * @param available     a Vulkan device exists and could be asked
	 * @param problem       why not, when it is not available
	 * @param device        the card's name
	 * @param apiVersion    the Vulkan version the card's driver supports, such as "1.4.303"
	 * @param rayTracing    acceleration structures and ray queries are offered
	 * @param rayPipelines  ray tracing pipelines are offered too
	 * @param memorySharing memory and semaphores can be exported to another graphics API
	 * @param meshShaders   mesh shaders are offered
	 * @param extensions    how many device extensions the driver lists
	 * @param checkKey      the card and driver build, as the start-up check's pass is remembered by (CheckPass)
	 * @param vendor        the card maker's PCI number (0x10DE NVIDIA, 0x1002 AMD, 0x8086 Intel)
	 * @param integrated    the graphics are part of the processor, sharing the system's memory
	 * @param memoryMb      the card's largest heap of its own memory, in megabytes (for an integrated chip, what the
	 *                      driver sets aside of the system's)
	 */
	public record Report(boolean available, String problem, String device, String apiVersion, boolean rayTracing, boolean rayPipelines,
		boolean memorySharing, boolean meshShaders, int extensions, String checkKey, int vendor, boolean integrated, long memoryMb) {

		static Report unavailable(String problem) {
			return new Report(false, problem, "", "", false, false, false, false, 0, "", 0, false, 0);
		}

		/** The findings as lines of text, for the log and the overlay. */
		public List<String> lines() {
			if (!available)
				return List.of("Vulkan: not available (" + problem + ")");
			List<String> lines = new ArrayList<>();
			lines.add("Vulkan " + apiVersion + " on " + device);
			lines.add("  ray tracing: " + yesNo(rayTracing) + ", ray pipelines: " + yesNo(rayPipelines) + ", mesh shaders: " + yesNo(meshShaders)
				+ ", sharing memory with other APIs: " + yesNo(memorySharing));
			return lines;
		}

		private static String yesNo(boolean value) {
			return value ? "yes" : "no";
		}
	}

	/** The last answer, kept for the settings screen, which asks what the card can do without probing again. */
	private static volatile Report last;

	/**
	 * The last probe's answer, or null when there has been none. Nothing is probed here: the engine probes as it starts
	 * in Aetheris - Vulkan, and Aetheris - OpenGL does not ask Vulkan at all.
	 */
	public static Report stored() {
		return last;
	}

	public static Report run() {
		Report report = probeSafely();
		last = report;
		return report;
	}

	private static Report probeSafely() {
		try {
			// on a thread with a large scratch stack: see LargeStackThread for why constructing a VkInstance needs one
			return LargeStackThread.call(VulkanProbe::probe);
		} catch (LinkageError e) {
			// the binding isn't on the classpath, or the system has no Vulkan loader
			return Report.unavailable(e.getClass().getSimpleName() + ": " + e.getMessage());
		} catch (OutOfMemoryError e) {
			// LWJGL's "Out of stack space": the larger scratch stack could not be installed
			return Report.unavailable("the Vulkan binding ran out of scratch space listing the card's extensions");
		} catch (RuntimeException e) {
			return Report.unavailable(String.valueOf(e.getMessage()));
		}
	}

	private static Report probe() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkApplicationInfo application = VkApplicationInfo.calloc(stack)
				.sType$Default()
				.pApplicationName(stack.UTF8("Aetheris"))
				.apiVersion(VK12.VK_API_VERSION_1_2);
			VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack)
				.sType$Default()
				.pApplicationInfo(application);
			PointerBuffer instancePointer = stack.mallocPointer(1);
			int result = vkCreateInstance(createInfo, null, instancePointer);
			if (result != VK_SUCCESS)
				return Report.unavailable("no Vulkan instance, error " + result);
			VkInstance instance = new VkInstance(instancePointer.get(0), createInfo);
			try {
				return describe(instance, stack);
			} finally {
				vkDestroyInstance(instance, null);
			}
		}
	}

	private static Report describe(VkInstance instance, MemoryStack stack) {
		// the card the engine's Vulkan devices will be made on: the one OpenGL draws on (a refusal is reported as the
		// problem, by the caller's catch)
		VkPhysicalDeviceProperties chosenProperties = VkPhysicalDeviceProperties.malloc(stack);
		VkPhysicalDevice chosen = VulkanDevice.openGlPhysicalDevice(instance, chosenProperties, stack);

		Set<String> extensions = extensions(chosen, stack);
		int version = chosenProperties.apiVersion();
		boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
		byte[] cacheUuid = new byte[16];
		chosenProperties.pipelineCacheUUID().get(0, cacheUuid);
		VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
		vkGetPhysicalDeviceMemoryProperties(chosen, memory);
		long largestHeap = 0;
		for (int i = 0; i < memory.memoryHeapCount(); i++)
			if ((memory.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0)
				largestHeap = Math.max(largestHeap, memory.memoryHeaps(i).size());
		return new Report(true, "", chosenProperties.deviceNameString(),
			VK_VERSION_MAJOR(version) + "." + VK_VERSION_MINOR(version) + "." + VK_VERSION_PATCH(version),
			extensions.containsAll(RAY_TRACING),
			extensions.contains("VK_KHR_ray_tracing_pipeline"),
			extensions.containsAll(windows ? SHARING_WINDOWS : SHARING_LINUX),
			extensions.contains("VK_EXT_mesh_shader"),
			extensions.size(),
			CheckPass.key(chosenProperties.vendorID(), chosenProperties.deviceID(), chosenProperties.driverVersion(), cacheUuid),
			chosenProperties.vendorID(), chosenProperties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, largestHeap >> 20);
	}

	private static Set<String> extensions(VkPhysicalDevice device, MemoryStack stack) {
		IntBuffer count = stack.mallocInt(1);
		vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, null);
		Set<String> names = new HashSet<>();
		// too large for the stack: a few hundred entries of 260 bytes
		VkExtensionProperties.Buffer properties = VkExtensionProperties.malloc(count.get(0));
		try {
			vkEnumerateDeviceExtensionProperties(device, (ByteBuffer) null, count, properties);
			for (int i = 0; i < count.get(0); i++)
				names.add(properties.get(i).extensionNameString());
		} finally {
			properties.free();
		}
		return names;
	}
}
