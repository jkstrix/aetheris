package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRExternalMemoryWin32.vkGetMemoryWin32HandleKHR;
import static org.lwjgl.vulkan.KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkExportMemoryAllocateInfo;
import org.lwjgl.vulkan.VkExportSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkExternalBufferProperties;
import org.lwjgl.vulkan.VkExternalMemoryBufferCreateInfo;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalBufferInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * A Vulkan device on the same graphics card the game draws with, for the parts of the engine that OpenGL cannot do:
 * hardware ray tracing first (docs/architecture/00-rendering-architecture.md, section 9.1).
 * <p>
 * What it creates can be shared with the game's OpenGL context without copying: images and buffers are allocated here
 * and exported as Windows handles for OpenGL to import, and work is handed from one API to the other through exported
 * semaphores, so neither waits for the other to finish. An image changes hands in the "general" layout.
 * <p>
 * Ray tracing is switched on when the card offers it, and the device is created without it when it doesn't.
 * <p>
 * Windows only so far. Not thread-safe: use it from one thread.
 */
public final class VulkanDevice implements AutoCloseable {
	/** How much the CPU can read back in one go. */
	private static final long READBACK_BYTES = 64 << 10;

	/** An image shared with OpenGL. */
	public record SharedImage(long image, long memory, long memoryHandle, long memoryBytes, int width, int height, boolean depth) {}

	/** A buffer shared with OpenGL. */
	public record SharedBuffer(long buffer, long memory, long memoryHandle, long memoryBytes, long sizeBytes) {}

	/** A semaphore both APIs can wait on and signal. */
	public record SharedSemaphore(long semaphore, long handle) {}

	private final VkInstance instance;
	private final VkPhysicalDevice physical;
	private final VkDevice device;
	private final VkQueue queue;
	private final long commandPool;
	private final long readBuffer, readMemory, readAddress;
	private final boolean rayTracing;
	private final String name;
	/** Command buffers submitted without waiting, freed when the device is next idle. */
	private final List<VkCommandBuffer> submitted = new ArrayList<>();
	private final List<Long> windowsHandles = new ArrayList<>();
	private boolean closed;

	private VulkanDevice(VkInstance instance, VkPhysicalDevice physical, VkDevice device, VkQueue queue, long commandPool, long readBuffer,
		long readMemory, long readAddress, boolean rayTracing, String name) {
		this.instance = instance;
		this.physical = physical;
		this.device = device;
		this.queue = queue;
		this.commandPool = commandPool;
		this.readBuffer = readBuffer;
		this.readMemory = readMemory;
		this.readAddress = readAddress;
		this.rayTracing = rayTracing;
		this.name = name;
	}

	/** Whether acceleration structures and ray queries are switched on. */
	public boolean rayTracing() {
		return rayTracing;
	}

	/** The card's name. */
	public String name() {
		return name;
	}

	/**
	 * @throws IllegalStateException saying which Vulkan call failed
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	public static VulkanDevice create() {
		// only constructing the instance needs the large scratch stack (see LargeStackThread)
		VkInstance instance = LargeStackThread.call(VulkanDevice::createInstance);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
			VkPhysicalDevice physical = discreteDevice(instance, properties, stack);
			String name = properties.deviceNameString();
			int family = graphicsQueueFamily(physical, stack);
			Set<String> offered = extensions(physical, stack);
			boolean traceable = offered.containsAll(VulkanProbe.RAY_TRACING);

			VkDevice device = traceable ? createDevice(physical, family, true, stack) : null;
			boolean rayTracing = device != null;
			if (device == null)
				device = createDevice(physical, family, false, stack);
			if (device == null)
				throw new IllegalStateException("Vulkan would not create a device on " + name);

			PointerBuffer pointer = stack.mallocPointer(1);
			vkGetDeviceQueue(device, family, 0, pointer);
			VkQueue queue = new VkQueue(pointer.get(0), device);

			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack)
				.sType$Default()
				.flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
				.queueFamilyIndex(family), null, handle), "creating the command pool");
			long commandPool = handle.get(0);

			// a buffer the CPU can read, to copy results into
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.size(READBACK_BYTES)
				.usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle), "creating the read-back buffer");
			long readBuffer = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetBufferMemoryRequirements(device, readBuffer, requirements);
			check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack)
				.sType$Default()
				.allocationSize(requirements.size())
				.memoryTypeIndex(memoryType(physical, requirements.memoryTypeBits(),
					VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, stack)), null, handle),
				"allocating the read-back buffer");
			long readMemory = handle.get(0);
			check(vkBindBufferMemory(device, readBuffer, readMemory, 0), "binding the read-back buffer");
			check(vkMapMemory(device, readMemory, 0, READBACK_BYTES, 0, pointer), "mapping the read-back buffer");

			return new VulkanDevice(instance, physical, device, queue, commandPool, readBuffer, readMemory, pointer.get(0), rayTracing, name);
		} catch (RuntimeException | Error e) {
			// a failed set-up leaves what it made to the instance's destruction
			vkDestroyInstance(instance, null);
			throw e;
		}
	}

	/** A device with the sharing extensions, and the ray tracing ones if asked; null if Vulkan refuses. */
	private static VkDevice createDevice(VkPhysicalDevice physical, int family, boolean rayTracing, MemoryStack outer) {
		try (MemoryStack stack = outer.push()) {
			List<String> names = new ArrayList<>(VulkanProbe.SHARING_WINDOWS);
			if (rayTracing)
				names.addAll(VulkanProbe.RAY_TRACING);
			PointerBuffer extensions = stack.mallocPointer(names.size());
			for (String extension : names)
				extensions.put(stack.UTF8(extension));
			extensions.flip();

			VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack)
				.sType$Default()
				.pQueueCreateInfos(VkDeviceQueueCreateInfo.calloc(1, stack)
					.sType$Default()
					.queueFamilyIndex(family)
					.pQueuePriorities(stack.floats(1.0f)))
				.ppEnabledExtensionNames(extensions);
			if (rayTracing) {
				// acceleration structures are addressed by buffer device address, a Vulkan 1.2 feature
				VkPhysicalDeviceRayQueryFeaturesKHR rayQuery = VkPhysicalDeviceRayQueryFeaturesKHR.calloc(stack)
					.sType$Default()
					.rayQuery(true);
				VkPhysicalDeviceAccelerationStructureFeaturesKHR structures = VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
					.sType$Default()
					.pNext(rayQuery.address())
					.accelerationStructure(true);
				VkPhysicalDeviceVulkan12Features vulkan12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
					.sType$Default()
					.pNext(structures.address())
					.bufferDeviceAddress(true);
				info.pNext(VkPhysicalDeviceFeatures2.calloc(stack)
					.sType$Default()
					.pNext(vulkan12.address()));
			}
			PointerBuffer pointer = stack.mallocPointer(1);
			if (vkCreateDevice(physical, info, null, pointer) != VK_SUCCESS)
				return null;
			return new VkDevice(pointer.get(0), physical, info);
		}
	}

	/** An image whose memory OpenGL can import: RGBA8 colour, or 32-bit floating-point depth. */
	public SharedImage createSharedImage(int width, int height, boolean depth) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
				| (depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_STORAGE_BIT);
			check(vkCreateImage(device, VkImageCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryImageCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				.imageType(VK_IMAGE_TYPE_2D)
				.format(depth ? VK_FORMAT_D32_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM)
				.extent(extent -> extent.set(width, height, 1))
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle), "creating a shared image");
			long image = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetImageMemoryRequirements(device, image, requirements);
			long memory = allocateExported(requirements, VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(image), stack);
			check(vkBindImageMemory(device, image, memory, 0), "binding a shared image's memory");
			return new SharedImage(image, memory, exportMemory(memory, stack), requirements.size(), width, height, depth);
		}
	}

	/** A buffer whose memory OpenGL can import, usable as shader storage on both sides. */
	public SharedBuffer createSharedBuffer(long sizeBytes) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryBufferCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				.size(sizeBytes)
				.usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle), "creating a shared buffer");
			long buffer = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetBufferMemoryRequirements(device, buffer, requirements);
			long memory = allocateExported(requirements, VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().buffer(buffer), stack);
			check(vkBindBufferMemory(device, buffer, memory, 0), "binding a shared buffer's memory");
			return new SharedBuffer(buffer, memory, exportMemory(memory, stack), requirements.size(), sizeBytes);
		}
	}

	/**
	 * A buffer whose memory OpenGL can import, made for the uses given (which may include being read by the GPU by its
	 * address, for building acceleration structures from: its memory is then allocated so that it can be).
	 *
	 * @param usage Vulkan buffer usage bits; see {@link #canShareBuffers}
	 */
	public SharedBuffer createSharedBuffer(long sizeBytes, int usage) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryBufferCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				.size(sizeBytes)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle), "creating a shared buffer");
			long buffer = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetBufferMemoryRequirements(device, buffer, requirements);
			VkMemoryDedicatedAllocateInfo dedicated = VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().buffer(buffer);
			if ((usage & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0)
				dedicated.pNext(VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default().flags(VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT).address());
			long memory = allocateExported(requirements, dedicated, stack);
			check(vkBindBufferMemory(device, buffer, memory, 0), "binding a shared buffer's memory");
			return new SharedBuffer(buffer, memory, exportMemory(memory, stack), requirements.size(), sizeBytes);
		}
	}

	/** Whether the card can make buffers for these uses whose memory OpenGL can import ({@link #createSharedBuffer(long, int)}). */
	public boolean canShareBuffers(int usage) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkExternalBufferProperties properties = VkExternalBufferProperties.calloc(stack).sType$Default();
			VK11.vkGetPhysicalDeviceExternalBufferProperties(physical, VkPhysicalDeviceExternalBufferInfo.calloc(stack)
				.sType$Default()
				.usage(usage)
				.handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), properties);
			return (properties.externalMemoryProperties().externalMemoryFeatures() & VK11.VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) != 0;
		}
	}

	/**
	 * Closes the Windows handle of shared memory that has been freed, here and on the OpenGL side, before the device is
	 * closed: a handle keeps the memory it was made for alive. For what is made and freed while the device runs.
	 */
	public void closeHandle(long handle) {
		if (windowsHandles.remove(Long.valueOf(handle)))
			closeWindowsHandle(handle);
	}

	/** Memory of its own for one image or buffer, exportable. Drivers commonly require the dedicated allocation. */
	private long allocateExported(VkMemoryRequirements requirements, VkMemoryDedicatedAllocateInfo dedicated, MemoryStack stack) {
		LongBuffer handle = stack.mallocLong(1);
		check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack)
			.sType$Default()
			.pNext(VkExportMemoryAllocateInfo.calloc(stack)
				.sType$Default()
				.pNext(dedicated.address())
				.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
			.allocationSize(requirements.size())
			.memoryTypeIndex(memoryType(physical, requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack)), null, handle),
			"allocating shared memory");
		return handle.get(0);
	}

	private long exportMemory(long memory, MemoryStack stack) {
		PointerBuffer pointer = stack.mallocPointer(1);
		check(vkGetMemoryWin32HandleKHR(device, VkMemoryGetWin32HandleInfoKHR.calloc(stack)
			.sType$Default()
			.memory(memory)
			.handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), pointer), "exporting shared memory");
		windowsHandles.add(pointer.get(0));
		return pointer.get(0);
	}

	/** A semaphore OpenGL can import, to hand work between the two APIs. */
	public SharedSemaphore createSharedSemaphore() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExportSemaphoreCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT)
					.address()), null, handle), "creating a shared semaphore");
			PointerBuffer pointer = stack.mallocPointer(1);
			check(vkGetSemaphoreWin32HandleKHR(device, VkSemaphoreGetWin32HandleInfoKHR.calloc(stack)
				.sType$Default()
				.semaphore(handle.get(0))
				.handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), pointer), "exporting a shared semaphore");
			windowsHandles.add(pointer.get(0));
			return new SharedSemaphore(handle.get(0), pointer.get(0));
		}
	}

	/**
	 * Fills a shared image (a colour image with the colour, a depth image with {@code red} as its depth) and leaves it
	 * ready to hand over.
	 *
	 * @param after  a semaphore OpenGL signals when it has finished with the image, or null to start straight away
	 * @param signal a semaphore to signal when the fill is done, for OpenGL to wait on; null to wait here instead until
	 *               the GPU has done it
	 */
	public void fill(SharedImage target, float red, float green, float blue, float alpha, SharedSemaphore after, SharedSemaphore signal) {
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				// the whole image is overwritten, so what was in it (and the layout it was in) doesn't matter
				transition(commands, target, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, stack);
				VkImageSubresourceRange whole = VkImageSubresourceRange.calloc(stack).aspectMask(aspect(target)).levelCount(1).layerCount(1);
				if (target.depth()) {
					vkCmdClearDepthStencilImage(commands, target.image(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
						VkClearDepthStencilValue.calloc(stack).depth(red), whole);
				} else {
					VkClearColorValue colour = VkClearColorValue.calloc(stack);
					colour.float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
					vkCmdClearColorImage(commands, target.image(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, colour, whole);
				}
				transition(commands, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
		}, after, signal);
	}

	/**
	 * The top-left pixel of a shared image as it is now, whoever wrote it: for a colour image red, green, blue and alpha
	 * as bytes with red lowest; for a depth image the bits of its floating-point depth. Waits for the GPU.
	 *
	 * @param after a semaphore OpenGL signals when it has finished writing the image, or null if it already has
	 */
	public int readPixel(SharedImage source, SharedSemaphore after) {
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				transition(commands, source, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stack);
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
				region.imageSubresource().aspectMask(aspect(source)).layerCount(1);
				region.imageExtent().set(1, 1, 1);
				vkCmdCopyImageToBuffer(commands, source.image(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readBuffer, region);
				transition(commands, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
		}, after, null);
		return MemoryUtil.memGetInt(readAddress);
	}

	/** The first {@code count} 32-bit values of a shared buffer as they are now. Waits for the GPU. */
	public int[] readInts(SharedBuffer source, int count) {
		long bytes = (long) count * Integer.BYTES;
		if (bytes > READBACK_BYTES || bytes > source.sizeBytes())
			throw new IllegalArgumentException("can't read " + count + " values back in one go");
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, source.buffer(), readBuffer, VkBufferCopy.calloc(1, stack).size(bytes));
			}
		}, null, null);
		int[] values = new int[count];
		for (int i = 0; i < count; i++)
			values[i] = MemoryUtil.memGetInt(readAddress + (long) i * Integer.BYTES);
		return values;
	}

	/**
	 * Runs a compute shader once with a shared buffer as its storage block at binding 0, and waits until it is done.
	 *
	 * @param spirv  the compiled shader ({@link VulkanShaderCompiler})
	 * @param groups work groups along x
	 */
	public void runCompute(ByteBuffer spirv, SharedBuffer storage, int groups) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, handle),
				"creating the shader module");
			long module = handle.get(0);

			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(1, stack)
				.binding(0)
				.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
				.descriptorCount(1)
				.stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, handle),
				"creating the descriptor layout");
			long setLayout = handle.get(0);
			check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout)), null, handle),
				"creating the pipeline layout");
			long pipelineLayout = handle.get(0);

			VkComputePipelineCreateInfo.Buffer pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack)
				.sType$Default()
				.stage(stage -> stage.sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")))
				.layout(pipelineLayout);
			check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipelineInfo, null, handle), "creating the compute pipeline");
			long pipeline = handle.get(0);

			check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack)
				.sType$Default()
				.maxSets(1)
				.pPoolSizes(VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)), null, handle),
				"creating the descriptor pool");
			long pool = handle.get(0);
			check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack)
				.sType$Default()
				.descriptorPool(pool)
				.pSetLayouts(stack.longs(setLayout)), handle), "allocating the descriptor set");
			long set = handle.get(0);
			vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack)
				.sType$Default()
				.dstSet(set)
				.dstBinding(0)
				.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
				.descriptorCount(1)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(storage.buffer()).offset(0).range(VK_WHOLE_SIZE)), null);

			try {
				submit(commands -> {
					vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
					vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
					vkCmdDispatch(commands, groups, 1, 1);
				}, null, null);
			} finally {
				vkDestroyDescriptorPool(device, pool, null);
				vkDestroyPipeline(device, pipeline, null);
				vkDestroyPipelineLayout(device, pipelineLayout, null);
				vkDestroyDescriptorSetLayout(device, setLayout, null);
				vkDestroyShaderModule(device, module, null);
			}
		}
	}

	/** The device itself, for the rest of this package. */
	VkDevice device() {
		return device;
	}

	VkPhysicalDevice physical() {
		return physical;
	}

	VkQueue queue() {
		return queue;
	}

	long commandPool() {
		return commandPool;
	}

	/**
	 * An image whose memory OpenGL can import, of any colour format, for shaders of both APIs to read and write.
	 *
	 * @param format a Vulkan colour format (VK_FORMAT_R32_SFLOAT, say)
	 */
	public SharedImage createSharedColourImage(int width, int height, int format) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImage(device, VkImageCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryImageCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				.imageType(VK_IMAGE_TYPE_2D)
				.format(format)
				.extent(extent -> extent.set(width, height, 1))
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
					| VK_IMAGE_USAGE_STORAGE_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle), "creating a shared image");
			long image = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetImageMemoryRequirements(device, image, requirements);
			long memory = allocateExported(requirements, VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(image), stack);
			check(vkBindImageMemory(device, image, memory, 0), "binding a shared image's memory");
			return new SharedImage(image, memory, exportMemory(memory, stack), requirements.size(), width, height, false);
		}
	}

	/** Records one batch of commands, submits it, and waits until the GPU has done it. For the rest of this package. */
	void runAndWait(Consumer<VkCommandBuffer> record) {
		submit(record, null, null);
	}

	/** Waits until the GPU has finished everything submitted here, and frees what those submissions used. */
	public void waitIdle() {
		check(vkQueueWaitIdle(queue), "waiting for the GPU");
		for (VkCommandBuffer commands : submitted)
			vkFreeCommandBuffers(device, commandPool, commands);
		submitted.clear();
	}

	/**
	 * Records and submits one batch of commands.
	 *
	 * @param after  a semaphore that must be signalled before the GPU starts on them, or null
	 * @param signal a semaphore to signal when they are done; null waits here until they are
	 */
	private void submit(Consumer<VkCommandBuffer> record, SharedSemaphore after, SharedSemaphore signal) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pointer = stack.mallocPointer(1);
			check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
				.sType$Default()
				.commandPool(commandPool)
				.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
				.commandBufferCount(1), pointer), "allocating a command buffer");
			VkCommandBuffer commands = new VkCommandBuffer(pointer.get(0), device);
			submitted.add(commands);
			check(vkBeginCommandBuffer(commands, VkCommandBufferBeginInfo.calloc(stack)
				.sType$Default()
				.flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "beginning a command buffer");
			record.accept(commands);
			check(vkEndCommandBuffer(commands), "ending a command buffer");

			VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commands));
			if (after != null)
				info.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(after.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT));
			if (signal != null)
				info.pSignalSemaphores(stack.longs(signal.semaphore()));
			check(vkQueueSubmit(queue, info, VK_NULL_HANDLE), "submitting");
		}
		if (signal == null)
			waitIdle();
	}

	private void transition(VkCommandBuffer commands, SharedImage target, int from, int to, MemoryStack stack) {
		VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
			.oldLayout(from)
			.newLayout(to)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.image(target.image());
		barrier.subresourceRange().aspectMask(aspect(target)).levelCount(1).layerCount(1);
		vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
	}

	private static int aspect(SharedImage target) {
		return target.depth() ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
	}

	public void destroy(SharedImage shared) {
		waitIdle();
		vkDestroyImage(device, shared.image(), null);
		vkFreeMemory(device, shared.memory(), null);
	}

	public void destroy(SharedBuffer shared) {
		waitIdle();
		vkDestroyBuffer(device, shared.buffer(), null);
		vkFreeMemory(device, shared.memory(), null);
	}

	public void destroy(SharedSemaphore shared) {
		waitIdle();
		vkDestroySemaphore(device, shared.semaphore(), null);
	}

	/** Releases the device. What it shared must already have been destroyed here and closed on the OpenGL side. */
	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		vkDeviceWaitIdle(device);
		vkUnmapMemory(device, readMemory);
		vkDestroyBuffer(device, readBuffer, null);
		vkFreeMemory(device, readMemory, null);
		vkDestroyCommandPool(device, commandPool, null);
		vkDestroyDevice(device, null);
		vkDestroyInstance(instance, null);
		windowsHandles.forEach(VulkanDevice::closeWindowsHandle);
	}

	private static VkInstance createInstance() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
				.sType$Default()
				.pApplicationInfo(VkApplicationInfo.calloc(stack)
					.sType$Default()
					.pApplicationName(stack.UTF8("Aetheris"))
					.apiVersion(VK12.VK_API_VERSION_1_2));
			PointerBuffer pointer = stack.mallocPointer(1);
			check(vkCreateInstance(info, null, pointer), "creating the instance");
			return new VkInstance(pointer.get(0), info);
		}
	}

	/** The discrete card if there is one (it is the one the game draws on), with its properties filled in. */
	private static VkPhysicalDevice discreteDevice(VkInstance instance, VkPhysicalDeviceProperties properties, MemoryStack stack) {
		IntBuffer count = stack.mallocInt(1);
		check(vkEnumeratePhysicalDevices(instance, count, null), "listing devices");
		if (count.get(0) == 0)
			throw new IllegalStateException("no Vulkan device");
		PointerBuffer devices = stack.mallocPointer(count.get(0));
		check(vkEnumeratePhysicalDevices(instance, count, devices), "listing devices");
		VkPhysicalDevice chosen = null;
		for (int i = 0; i < devices.capacity(); i++) {
			VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), instance);
			vkGetPhysicalDeviceProperties(candidate, properties);
			if (properties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU)
				return candidate;
			if (chosen == null)
				chosen = candidate;
		}
		vkGetPhysicalDeviceProperties(chosen, properties);
		return chosen;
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

	private static int graphicsQueueFamily(VkPhysicalDevice device, MemoryStack stack) {
		IntBuffer count = stack.mallocInt(1);
		vkGetPhysicalDeviceQueueFamilyProperties(device, count, null);
		VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(count.get(0), stack);
		vkGetPhysicalDeviceQueueFamilyProperties(device, count, families);
		for (int i = 0; i < families.capacity(); i++)
			if ((families.get(i).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0)
				return i;
		throw new IllegalStateException("the device has no graphics queue");
	}

	static int memoryType(VkPhysicalDevice device, int allowedTypes, int properties, MemoryStack stack) {
		VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
		vkGetPhysicalDeviceMemoryProperties(device, memory);
		for (int i = 0; i < memory.memoryTypeCount(); i++)
			if ((allowedTypes & (1 << i)) != 0 && (memory.memoryTypes(i).propertyFlags() & properties) == properties)
				return i;
		throw new IllegalStateException("the device has no memory of the kind needed (flags " + properties + ")");
	}

	/** Closes a Windows handle. LWJGL's Windows binding has no CloseHandle, so it is looked up in kernel32. */
	private static void closeWindowsHandle(long handle) {
		long kernel32 = WinBase.GetModuleHandle("kernel32.dll");
		long closeHandle = kernel32 == 0 ? 0 : WinBase.GetProcAddress(kernel32, "CloseHandle");
		if (closeHandle != 0)
			JNI.callPI(handle, closeHandle);
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}
}
