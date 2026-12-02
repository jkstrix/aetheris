package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.vkCreateAccelerationStructureKHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.vkDestroyAccelerationStructureKHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.vkGetAccelerationStructureDeviceAddressKHR;
import static org.lwjgl.vulkan.KHRExternalMemoryWin32.vkGetMemoryWin32HandleKHR;
import static org.lwjgl.vulkan.KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR;
import static org.lwjgl.vulkan.KHRSurface.VK_KHR_SURFACE_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSwapchain.vkCreateSwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkDestroySwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkGetSwapchainImagesKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkQueuePresentKHR;
import static org.lwjgl.vulkan.KHRWin32Surface.VK_KHR_WIN32_SURFACE_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRWin32Surface.vkCreateWin32SurfaceKHR;
import static org.lwjgl.vulkan.KHRWin32Surface.vkGetPhysicalDeviceWin32PresentationSupportKHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
import static org.lwjgl.vulkan.VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
import static org.lwjgl.vulkan.VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT;
import static org.lwjgl.vulkan.VK12.vkGetBufferDeviceAddress;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.vulkan.EXTMemoryBudget;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryBudgetPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties2;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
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
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryRequirementsInfo2;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedRequirements;
import org.lwjgl.vulkan.VkMemoryGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkMemoryRequirements2;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalBufferInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.ComputeDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuResource;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.ShaderCompileException;
import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.gl46.Gl46DeviceIdentity;
import com.comedymonkey.aetheris.memory.DeviceHeaps;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * A Vulkan device on the same graphics card the game draws with, for the parts of the engine that OpenGL cannot do:
 * hardware ray tracing first (docs/architecture/00-rendering-architecture.md, section 9.1).
 * <p>
 * It owns everything made on it. Buffers, images, views, samplers, descriptor sets, acceleration structures, fences and
 * semaphores are handed out as objects with a name, which their user closes; whatever is still open when the device is
 * closed is let go of then, newest first, and named in the log as a leak ({@link VulkanResources}). Descriptor set
 * layouts, shader modules and compute pipelines are made once for each distinct description and handed out again
 * whenever the same is asked for; they belong to the device and go with it. Pipelines are built through a Vulkan
 * pipeline cache, which can be kept in a file between runs ({@link PipelineCacheFile}).
 * <p>
 * It is one of the engine's devices as far as computing goes ({@link ComputeDevice}): buffers, textures and compute
 * programs are made on it from the engine's own descriptions, and a compute shader written for the OpenGL device runs
 * on it unchanged, so the render graph can place a compute pass on either. It is not a {@code GfxDevice}: drawing into
 * the frame OpenGL shares with the game and every other mod stays OpenGL (docs/phases/09-vulkan-device.md says why).
 * Beside that it has what only Vulkan has, by its own names: acceleration structures, descriptor sets and pipelines for
 * shaders written for Vulkan, and command buffers.
 * <p>
 * What it creates can be shared with the game's OpenGL context without copying: images and buffers are allocated here
 * and exported as Windows handles for OpenGL to import, and work is handed from one API to the other through exported
 * semaphores, so neither waits for the other to finish. An image changes hands in the "general" layout.
 * <p>
 * Ray tracing is switched on when the card offers it, and the device is created without it when it doesn't.
 * <p>
 * A device can be asked for more extensions when it is made ({@link Extensions}); one made for presenting
 * ({@link Extensions#PRESENTATION}) also makes surfaces on windows and swapchains on them, for {@link VulkanPresenter}.
 * <p>
 * Windows only so far. Not thread-safe: use it from one thread.
 */
public final class VulkanDevice implements ComputeDevice {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** How much the CPU can read back in one go. */
	private static final long READBACK_BYTES = 64 << 10;
	/** How much can be on its way into {@link BufferUsage#DYNAMIC} buffers at once, before the GPU is waited for. */
	private static final long STAGING_BYTES = 256 << 10;

	/**
	 * What every object the device hands out to be closed has: a name, and a close that lets it go, once. The user
	 * makes sure the GPU has finished with an object before closing it, except where a kind says otherwise.
	 */
	public abstract class Resource implements GpuResource {
		private final VulkanResources.Entry entry;

		Resource(VulkanResources.Entry entry) {
			this.entry = entry;
		}

		@Override
		public String label() {
			return entry.label();
		}

		@Override
		public void close() {
			// (descriptor sets kept for dispatches that bound it are of no more use, and would name a thing that is gone)
			forgetBound(this);
			entry.release();
		}

		final VulkanDevice device() {
			return VulkanDevice.this;
		}

		/** @throws IllegalStateException once it is closed, so a closed object's handle is never handed to Vulkan */
		final void ensureOpen() {
			if (!entry.isOpen())
				throw new IllegalStateException(label() + " was closed");
		}
	}

	/**
	 * A buffer with memory of its own. One the CPU writes or reads ({@link BufferUsage#CPU_WRITE_PERSISTENT},
	 * {@link BufferUsage#CPU_READ_PERSISTENT}) is in memory both see, coherent, mapped for its whole life: nothing needs
	 * flushing. Any other is in the card's own memory.
	 */
	public class Buffer extends Resource implements GpuBuffer {
		private final BufferDesc desc;
		private final long handle, deviceAddress, mappedAddress;

		Buffer(VulkanResources.Entry entry, BufferDesc desc, long handle, long deviceAddress, long mappedAddress) {
			super(entry);
			this.desc = desc;
			this.handle = handle;
			this.deviceAddress = deviceAddress;
			this.mappedAddress = mappedAddress;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}

		/** Where it is for shaders and acceleration structure builds; only for a buffer made with that usage. */
		public long deviceAddress() {
			ensureOpen();
			if (deviceAddress == 0)
				throw new IllegalStateException(label() + " was not made to be addressed by the GPU");
			return deviceAddress;
		}

		/** Where the CPU writes or reads it; only for a buffer the CPU writes or reads. */
		public long mappedAddress() {
			ensureOpen();
			if (mappedAddress == 0)
				throw new IllegalStateException(label() + " is not a mapped buffer");
			return mappedAddress;
		}

		@Override
		public long sizeBytes() {
			return desc.sizeBytes();
		}

		@Override
		public BufferUsage usage() {
			return desc.usage();
		}

		@Override
		public ByteBuffer mapped() {
			if (desc.sizeBytes() > Integer.MAX_VALUE)
				throw new IllegalStateException(label() + " is too large to be seen as one ByteBuffer; use mappedAddress");
			return MemoryUtil.memByteBuffer(mappedAddress(), (int) desc.sizeBytes());
		}
	}

	/**
	 * A buffer shared with OpenGL. Closing one made by {@link #createSharedBuffer(BufferDesc)} waits until the GPU is idle;
	 * one made for uses of its caller's choosing ({@link #createSharedBuffer(BufferDesc, int)}) does not, its user waiting
	 * as for any other object, and lets go of its Windows handle at once.
	 */
	public final class SharedBuffer extends Buffer {
		private final long memoryHandle, memoryBytes;

		SharedBuffer(VulkanResources.Entry entry, BufferDesc desc, long handle, long deviceAddress, long memoryHandle, long memoryBytes) {
			super(entry, desc, handle, deviceAddress, 0);
			this.memoryHandle = memoryHandle;
			this.memoryBytes = memoryBytes;
		}

		/** The Windows handle OpenGL imports the memory by. */
		public long memoryHandle() {
			return memoryHandle;
		}

		/** How much memory there is to import (at least the buffer's size). */
		public long memoryBytes() {
			return memoryBytes;
		}
	}

	/** A 2D image with memory of its own, one mip level, one layer. */
	public class Image extends Resource {
		private final long handle;
		private final int width, height, format;
		private final boolean depth;

		Image(VulkanResources.Entry entry, long handle, int width, int height, int format, boolean depth) {
			super(entry);
			this.handle = handle;
			this.width = width;
			this.height = height;
			this.format = format;
			this.depth = depth;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		/** Its Vulkan format. */
		public int format() {
			return format;
		}

		/** Whether it holds depth, not colour. */
		public boolean depth() {
			return depth;
		}
	}

	/** An image shared with OpenGL. Closing it waits until the GPU is idle. */
	public final class SharedImage extends Image {
		private final long memoryHandle, memoryBytes;
		private final boolean dedicated;

		SharedImage(VulkanResources.Entry entry, long handle, int width, int height, int format, boolean depth, long memoryHandle, long memoryBytes, boolean dedicated) {
			super(entry, handle, width, height, format, depth);
			this.memoryHandle = memoryHandle;
			this.memoryBytes = memoryBytes;
			this.dedicated = dedicated;
		}

		/**
		 * Whether its memory was allocated as dedicated to it, which is done when the card asks for that and not
		 * otherwise. OpenGL must be told the same when it imports the memory, or it lays the pixels out differently.
		 */
		public boolean dedicated() {
			return dedicated;
		}

		/** The Windows handle OpenGL imports the memory by. */
		public long memoryHandle() {
			return memoryHandle;
		}

		public long memoryBytes() {
			return memoryBytes;
		}
	}

	/**
	 * A texture as the engine describes one: an image and a view of it, kept in the general layout from the moment it is
	 * made, in which it can be sampled, written as an image and handed to OpenGL alike.
	 */
	public class Texture extends Resource implements GpuTexture {
		private final TextureDesc desc;
		final Image image;
		final ImageView view;

		Texture(VulkanResources.Entry entry, TextureDesc desc, Image image, ImageView view) {
			super(entry);
			this.desc = desc;
			this.image = image;
			this.view = view;
		}

		@Override
		public int width() {
			return desc.width();
		}

		@Override
		public int height() {
			return desc.height();
		}

		@Override
		public TextureFormat format() {
			return desc.format();
		}

		@Override
		public boolean owned() {
			return true;
		}
	}

	/** A texture whose memory OpenGL can import. Closing it waits until the GPU is idle. */
	public final class ExportedTexture extends Texture {
		ExportedTexture(VulkanResources.Entry entry, TextureDesc desc, SharedImage image, ImageView view) {
			super(entry, desc, image, view);
		}

		/** The Windows handle OpenGL imports the memory by. */
		public long memoryHandle() {
			return ((SharedImage) image).memoryHandle();
		}

		public long memoryBytes() {
			return ((SharedImage) image).memoryBytes();
		}

		/** Whether the memory is dedicated to the image, for OpenGL to be told the same ({@link SharedImage#dedicated}). */
		public boolean dedicated() {
			return ((SharedImage) image).dedicated();
		}
	}

	/**
	 * A compute program made from the engine's GLSL: its pipeline, and the layout of the one descriptor set it binds,
	 * read from the compiled shader. Both belong to the device and are shared with any other program of the same shader.
	 */
	public final class Program extends Resource implements GpuProgram {
		final DescriptorLayout layout;
		final ComputePipeline pipeline;

		Program(VulkanResources.Entry entry, DescriptorLayout layout, ComputePipeline pipeline) {
			super(entry);
			this.layout = layout;
			this.pipeline = pipeline;
		}
	}

	/** What one dispatch bound: a descriptor set written for this is good for every later dispatch that binds the same. */
	private record Bound(Program program, List<BufferBinding> buffers, List<TextureBinding> textures, List<ImageBinding> images, GpuBuffer uniforms) {
		/** Every object the set names, any of which being closed makes the set useless. */
		List<Object> named() {
			List<Object> named = new ArrayList<>(2 + buffers.size() + 2 * textures.size() + images.size());
			named.add(program);
			if (uniforms != null)
				named.add(uniforms);
			for (BufferBinding binding : buffers)
				named.add(binding.buffer());
			for (TextureBinding binding : textures) {
				named.add(binding.texture());
				named.add(binding.sampler());
			}
			for (ImageBinding binding : images)
				named.add(binding.texture());
			return named;
		}
	}

	/** A view of a whole image, for binding it to a shader. */
	public final class ImageView extends Resource {
		private final long handle;

		ImageView(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/** A way of sampling images. Edges clamp. */
	public final class Sampler extends Resource implements GpuSampler {
		private final long handle;

		Sampler(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/** An acceleration structure, inside a buffer's memory (which is the buffer's, and counted there). */
	public final class AccelerationStructure extends Resource {
		private final long handle, address;

		AccelerationStructure(VulkanResources.Entry entry, long handle, long address) {
			super(entry);
			this.handle = handle;
			this.address = address;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}

		/** Where it is, for a top-level structure's instances to refer to it by. */
		public long address() {
			ensureOpen();
			return address;
		}
	}

	/** A pool of queries of one kind, which commands write their answers into and the CPU reads them back from. */
	public final class QueryPool extends Resource {
		private final long handle;

		QueryPool(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/** A fence, made unsignalled. */
	public final class Fence extends Resource {
		private final long handle;

		Fence(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/** A semaphore both APIs can wait on and signal. Closing it waits until the GPU is idle. */
	public final class SharedSemaphore extends Resource {
		private final long semaphore, windowsHandle;

		SharedSemaphore(VulkanResources.Entry entry, long semaphore, long windowsHandle) {
			super(entry);
			this.semaphore = semaphore;
			this.windowsHandle = windowsHandle;
		}

		/** The Vulkan semaphore. */
		public long semaphore() {
			ensureOpen();
			return semaphore;
		}

		/** The Windows handle OpenGL imports it by. */
		public long windowsHandle() {
			return windowsHandle;
		}
	}

	/** A semaphore of Vulkan's alone, for ordering work within Vulkan (and with the presentation engine). */
	public final class Semaphore extends Resource {
		private final long handle;

		Semaphore(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/** A command pool of its own and the command buffers allocated from it, which go with it. */
	public final class CommandPool extends Resource {
		private final VkCommandBuffer[] buffers;

		CommandPool(VulkanResources.Entry entry, VkCommandBuffer[] buffers) {
			super(entry);
			this.buffers = buffers;
		}

		/** Its command buffer of this index. */
		public VkCommandBuffer buffer(int index) {
			ensureOpen();
			return buffers[index];
		}
	}

	/** A surface on a window of Windows, for a swapchain to present to. Close its swapchains first. */
	public final class Surface extends Resource {
		private final long handle;

		Surface(VulkanResources.Entry entry, long handle) {
			super(entry);
			this.handle = handle;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}
	}

	/**
	 * A swapchain and its images, which belong to it (they are not objects of their own and go with it). Its user makes
	 * sure the GPU and the presentation engine are done with it before closing it.
	 */
	public final class Swapchain extends Resource {
		private final long handle;
		private final long[] images;
		private final int format, width, height, presentMode;

		Swapchain(VulkanResources.Entry entry, long handle, long[] images, int format, int width, int height, int presentMode) {
			super(entry);
			this.handle = handle;
			this.images = images;
			this.format = format;
			this.width = width;
			this.height = height;
			this.presentMode = presentMode;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}

		/** How many images it has. */
		public int imageCount() {
			return images.length;
		}

		/** Its image of this index, as acquiring one names it. */
		public long image(int index) {
			ensureOpen();
			return images[index];
		}

		/** The Vulkan format of its images. */
		public int format() {
			return format;
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		public int presentMode() {
			return presentMode;
		}
	}

	/**
	 * Instance and device extensions a device can be asked for beyond those it always has (sharing with OpenGL, and ray
	 * tracing where the card offers it). A device asked for none is made exactly as it always was.
	 */
	public record Extensions(List<String> instance, List<String> device) {
		/** Nothing beyond what every device has. */
		public static final Extensions NONE = new Extensions(List.of(), List.of());
		/** Presenting to a window of Windows: a surface on the window, and a swapchain. */
		public static final Extensions PRESENTATION = new Extensions(List.of(VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_WIN32_SURFACE_EXTENSION_NAME),
			List.of(VK_KHR_SWAPCHAIN_EXTENSION_NAME));

		public Extensions {
			instance = List.copyOf(instance);
			device = List.copyOf(device);
		}

		/** Whether these include everything presenting to a window of Windows needs. */
		boolean presentation() {
			return covers(PRESENTATION);
		}

		/** Whether these include every extension the others name. */
		public boolean covers(Extensions others) {
			return instance.containsAll(others.instance) && device.containsAll(others.device);
		}

		/** These and the others together, each named once, these first. */
		public Extensions with(Extensions others) {
			Set<String> instances = new java.util.LinkedHashSet<>(instance), devices = new java.util.LinkedHashSet<>(device);
			instances.addAll(others.instance);
			devices.addAll(others.device);
			return new Extensions(List.copyOf(instances), List.copyOf(devices));
		}
	}

	/**
	 * A descriptor set with a pool of its own. What is written to a binding must be of the kind the layout gives that
	 * binding; a write is checked against it.
	 */
	public final class DescriptorSet extends Resource {
		private final long handle;
		private final DescriptorLayout layout;

		DescriptorSet(VulkanResources.Entry entry, long handle, DescriptorLayout layout) {
			super(entry);
			this.handle = handle;
			this.layout = layout;
		}

		public long handle() {
			ensureOpen();
			return handle;
		}

		/** A whole buffer, at a storage or uniform buffer binding. */
		public void writeBuffer(int binding, Buffer buffer) {
			int type = typeAt(binding, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding).descriptorType(type).descriptorCount(1)
					.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.handle()).offset(0).range(VK_WHOLE_SIZE)), null);
			}
		}

		/** An image a shader reads and writes, in the general layout. */
		public void writeStorageImage(int binding, ImageView view) {
			typeAt(binding, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
					.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
					.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view.handle()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)), null);
			}
		}

		/** An image a shader samples, in the layout for being read by shaders. */
		public void writeSampledImage(int binding, ImageView view, Sampler sampler) {
			writeSampledImage(binding, view, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
		}

		/**
		 * An image a shader samples.
		 *
		 * @param imageLayout the Vulkan layout the image will be in when the shader runs
		 */
		public void writeSampledImage(int binding, ImageView view, Sampler sampler, int imageLayout) {
			typeAt(binding, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
					.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
					.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler.handle()).imageView(view.handle()).imageLayout(imageLayout)),
					null);
			}
		}

		public void writeAccelerationStructure(int binding, AccelerationStructure structure) {
			typeAt(binding, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(handle()).dstBinding(binding)
					.descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1)
					.pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default().pAccelerationStructures(stack.longs(structure.handle())).address()),
					null);
			}
		}

		private int typeAt(int binding, int... allowed) {
			int type = DescriptorBinding.find(layout.bindings(), binding).type();
			for (int kind : allowed)
				if (kind == type)
					return type;
			throw new IllegalArgumentException(label() + ": binding " + binding + " is of descriptor type " + type + ", not the kind being written to it");
		}
	}

	/** A descriptor set layout. Made once for each distinct list of bindings; it belongs to the device. */
	public static final class DescriptorLayout {
		private final long handle;
		private final List<DescriptorBinding> bindings;

		DescriptorLayout(long handle, List<DescriptorBinding> bindings) {
			this.handle = handle;
			this.bindings = bindings;
		}

		public long handle() {
			return handle;
		}

		public List<DescriptorBinding> bindings() {
			return bindings;
		}
	}

	/** A compute pipeline and its layout. Built once for each shader and layout; it belongs to the device. */
	public static final class ComputePipeline {
		private final long handle, layout;

		ComputePipeline(long handle, long layout) {
			this.handle = handle;
			this.layout = layout;
		}

		public long handle() {
			return handle;
		}

		/** The pipeline layout, for binding descriptor sets and pushing constants. */
		public long layout() {
			return layout;
		}
	}

	private final VkInstance instance;
	private final VkPhysicalDevice physical;
	private final VkDevice device;
	private final VkQueue queue;
	/** The queue family of {@link #queue}. */
	private final int family;
	private final long commandPool;
	private final boolean rayTracing;
	/**
	 * Whether buffers can be made to be addressed by the GPU (the buffer device address feature is on): with ray tracing,
	 * or for a library that asks for the extension (NGX's frame generation asks the address of the buffer it is given).
	 */
	private final boolean addressesBuffers;
	/**
	 * Whether objects are given their labels as names for the validation layer and for tools (VK_EXT_debug_utils, which
	 * the instance has only when the layer is wanted), so that a finding names the object and not only its handle.
	 */
	private final boolean namesObjects;
	/** Whether surfaces and swapchains can be made ({@link Extensions#PRESENTATION} was asked for). */
	private final boolean presentation;
	private final String name;
	private final int vendorId, deviceId;
	private final byte[] cacheUuid;
	/** Where the pipeline cache is kept between runs; null for not at all. */
	private final Path pipelineCacheFile;
	private final long pipelineCache;
	private final VulkanResources resources = new VulkanResources();
	/** This device's heaps in the report while it is open (DeviceHeaps), when the card offers their budgets; null if not. */
	private AutoCloseable heapsReported;
	/** Every device made and not yet closed, for the dev remote's "vkmem". */
	private static final java.util.Set<VulkanDevice> LIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/**
	 * For development: each live device's count of objects open and the memory they hold of their own, a line each, and
	 * the open objects themselves grouped by kind and name with how many of each. What a leak of objects would show; a
	 * device whose objects stay level while the process's video memory climbs is not where the memory is held.
	 */
	/** For development (SharingLeakCheck): shared images also take dedicated memory where the card merely prefers it. */
	static volatile boolean devDedicated;

	/** How many objects this device holds open (development: SharingLeakCheck). */
	int openObjects() {
		return resources.openCount();
	}

	/** Closes a shared image's Windows handle now, ahead of the image (development: SharingLeakCheck's "early"). */
	void closeExportedHandle(SharedImage image) {
		if (windowsHandles.remove(Long.valueOf(image.memoryHandle())))
			closeWindowsHandle(image.memoryHandle());
	}

	public static List<String> describeLive() {
		List<String> lines = new ArrayList<>();
		for (VulkanDevice device : LIVE) {
			lines.add(String.format(java.util.Locale.ROOT, "Vulkan device %s: %d objects open holding %,d bytes; %d Windows handles open", device.name,
				device.resources.openCount(), device.resources.openBytes(), device.windowsHandles.size()));
			Map<String, Integer> counts = new java.util.TreeMap<>();
			for (String each : device.resources.describeOpen())
				counts.merge(each.replaceAll(" \\([0-9,]+ bytes of [a-z]+\\)", ""), 1, Integer::sum);
			counts.forEach((what, many) -> lines.add("  " + many + " x " + what));
		}
		return lines;
	}
	private final Map<List<DescriptorBinding>, DescriptorLayout> layouts = new HashMap<>();
	private final Map<ShaderKey.Layout, Long> pipelineLayouts = new HashMap<>();
	private final Map<ShaderKey, Long> modules = new HashMap<>();
	private final Map<ShaderKey.Pipeline, ComputePipeline> pipelines = new HashMap<>();
	/** For {@link #runCompute}: one set for each layout it has used, written again on each run. */
	private final Map<DescriptorLayout, DescriptorSet> runSets = new HashMap<>();
	/** For {@link #dispatchCompute}: the set written for each distinct list of things bound, until one of them is closed. */
	private final DispatchSets<Bound, DescriptorSet> dispatchSets = new DispatchSets<>(Bound::named);
	private final Buffer readback;
	/**
	 * Where bytes for {@link #writeBuffer} wait for the GPU to copy them: each buffer filled from the start, begun again
	 * when the GPU is idle, and another taken when it is full and still read by work not yet done.
	 */
	private final StagingPool<Buffer> staging;
	/** The commands being gathered between {@link #beginBatch} and {@link #endBatch}; null outside one. */
	private VkCommandBuffer batch;
	/** What the batch's submission must wait for; null for nothing. */
	private SharedSemaphore batchAfter;
	/**
	 * Command buffers submitted, in the order they were, each with the fence that signals when the GPU has done it (none
	 * for one that was waited for): freed as their fences signal, or when the device is next idle. A batch handed over
	 * every frame (DLSS) is never waited for, and the device is not otherwise idle while the window keeps its size.
	 */
	private final ArrayDeque<Submitted> submitted = new ArrayDeque<>();
	/** Fences of submissions already freed, unsignalled again, for later submissions. */
	private final ArrayDeque<Long> spareFences = new ArrayDeque<>();
	private final List<Long> windowsHandles = new ArrayList<>();
	/** Held round every use of the queue ({@link #submit}). */
	private final Object queueLock = new Object();
	private boolean closed;

	private VulkanDevice(VkInstance instance, VkPhysicalDevice physical, VkDevice device, VkQueue queue, int family, long commandPool, boolean rayTracing,
		boolean addressesBuffers, boolean presentation, String name, int vendorId, int deviceId, byte[] cacheUuid, Path pipelineCacheFile) {
		this.instance = instance;
		this.physical = physical;
		this.device = device;
		this.queue = queue;
		this.family = family;
		this.commandPool = commandPool;
		this.rayTracing = rayTracing;
		this.addressesBuffers = addressesBuffers;
		this.namesObjects = instance.getCapabilities().VK_EXT_debug_utils;
		this.presentation = presentation;
		this.name = name;
		LIVE.add(this);
		this.vendorId = vendorId;
		this.deviceId = deviceId;
		this.cacheUuid = cacheUuid;
		this.pipelineCacheFile = pipelineCacheFile;
		this.pipelineCache = createPipelineCache();
		// a buffer the CPU can read, to copy results into
		this.readback = createBuffer(new BufferDesc("read-back", READBACK_BYTES, BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.STAGING), VK_BUFFER_USAGE_TRANSFER_DST_BIT,
			VulkanResources.Owner.DEVICE, false);
		this.staging = new StagingPool<>(STAGING_BYTES, () -> createBuffer(new BufferDesc("staging", STAGING_BYTES, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING),
			VK_BUFFER_USAGE_TRANSFER_SRC_BIT, VulkanResources.Owner.DEVICE, false));
	}

	/**
	 * Each memory heap's budget and this process's usage of it, as the driver says now (VK_EXT_memory_budget, enabled when
	 * offered): for the report beside the engine's own counts. Empty once closed.
	 */
	private List<DeviceHeaps.Heap> heaps() {
		if (closed)
			return List.of();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceMemoryBudgetPropertiesEXT budget = VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(stack).sType$Default();
			// (the budget's struct given by address: see createDevice on LWJGL's pNext taking a struct)
			VkPhysicalDeviceMemoryProperties2 properties = VkPhysicalDeviceMemoryProperties2.calloc(stack).sType$Default().pNext(budget.address());
			VK11.vkGetPhysicalDeviceMemoryProperties2(physical, properties);
			int count = properties.memoryProperties().memoryHeapCount();
			List<DeviceHeaps.Heap> heaps = new ArrayList<>(count);
			for (int i = 0; i < count; i++)
				heaps.add(new DeviceHeaps.Heap(budget.heapBudget(i), budget.heapUsage(i),
					(properties.memoryProperties().memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0));
			return heaps;
		}
	}

	/** Whether acceleration structures and ray queries are switched on. */
	public boolean rayTracing() {
		return rayTracing;
	}

	/** Whether a buffer can be made with VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, so that it has an address on the GPU. */
	public boolean addressesBuffers() {
		return addressesBuffers;
	}

	/**
	 * Whether a device made with these is made with the buffer device address feature on: acceleration structures are
	 * addressed by it, and a library that addresses buffers itself (DLSS) asks for its extension, which is what the
	 * feature exists for.
	 */
	static boolean addressesBuffers(boolean rayTracing, List<String> deviceExtensions) {
		return rayTracing || deviceExtensions.contains("VK_KHR_buffer_device_address");
	}

	/**
	 * Gives an object its label as its name, for the validation layer's findings and for tools such as Nsight; nothing
	 * when the instance has no VK_EXT_debug_utils (it has it only when the validation layer is wanted).
	 *
	 * @param type the object's VkObjectType
	 */
	private void name(int type, long handle, String label) {
		if (!namesObjects || handle == VK_NULL_HANDLE)
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			// (a name is only an aid: what the driver answers is not looked at)
			EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device, VkDebugUtilsObjectNameInfoEXT.calloc(stack)
				.sType$Default()
				.objectType(type)
				.objectHandle(handle)
				.pObjectName(stack.UTF8Safe(objectName(label))));
		}
	}

	/** The name an object is given: its label, marked as the mod's, and short enough for a finding to stay readable. */
	static String objectName(String label) {
		String named = label == null || label.isBlank() ? "aetheris" : "aetheris: " + label;
		return named.length() <= OBJECT_NAME_LENGTH ? named : named.substring(0, OBJECT_NAME_LENGTH - 3) + "...";
	}

	/** The longest name {@link #objectName} gives. */
	static final int OBJECT_NAME_LENGTH = 120;

	/** The card's name. */
	public String name() {
		return name;
	}

	/**
	 * @param pipelineCacheFile where to keep the driver's compiled pipelines between runs (read now, written when the
	 *                          device is closed), or null to keep them only while the device is open
	 * @throws IllegalStateException saying which Vulkan call failed
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	public static VulkanDevice create(Path pipelineCacheFile) {
		return create(pipelineCacheFile, Extensions.NONE);
	}

	/**
	 * A device made with extensions beyond its own, given by name, for a library that runs on it and says what it needs
	 * (NVIDIA's NGX does: {@link Dlss}). Given none, it is the device {@link #create(Path)} makes. With
	 * VK_KHR_buffer_device_address among the device's, the device's buffer device address feature is switched on too, as
	 * ray tracing switches it on, since the extension is there for it.
	 *
	 * @throws IllegalStateException saying which Vulkan call failed, or which asked-for extension the card does not offer
	 */
	public static VulkanDevice create(Path pipelineCacheFile, List<String> instanceExtensions, List<String> deviceExtensions) {
		return create(pipelineCacheFile, new Extensions(instanceExtensions, deviceExtensions));
	}

	/**
	 * A device with extensions beyond those it always has. With {@link Extensions#NONE} this is {@link #create(Path)}.
	 * With {@link Extensions#PRESENTATION} its queue must also be able to present to windows of Windows, and surfaces
	 * and swapchains can be made on it.
	 *
	 * @param pipelineCacheFile as for {@link #create(Path)}
	 * @throws IllegalStateException saying which Vulkan call failed, or which extension the system or card does not offer
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	public static VulkanDevice create(Path pipelineCacheFile, Extensions extra) {
		// only constructing the instance needs the large scratch stack (see LargeStackThread)
		VkInstance instance = LargeStackThread.call(() -> createInstance(extra.instance()));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
			VkPhysicalDevice physical = openGlPhysicalDevice(instance, properties, stack);
			String name = properties.deviceNameString();
			byte[] cacheUuid = new byte[16];
			properties.pipelineCacheUUID().get(0, cacheUuid);
			int family = graphicsQueueFamily(physical, stack);
			Set<String> offered = extensions(physical, stack);
			// (the frame's ray shader writes an rg32ui storage image, which needs shaderStorageImageExtendedFormats)
			boolean traceable = offered.containsAll(VulkanProbe.RAY_TRACING) && extendedStorageFormats(physical, stack);
			for (String extension : extra.device())
				if (!offered.contains(extension))
					throw new IllegalStateException(name + " does not offer the Vulkan device extension " + extension);
			boolean presentation = extra.presentation();
			// (asked of the queue family without a surface: a surface is made on the device later)
			if (presentation && !vkGetPhysicalDeviceWin32PresentationSupportKHR(physical, family))
				throw new IllegalStateException("the graphics queue of " + name + " cannot present to windows");

			// (and the driver's heap budgets, where offered, for the report: DeviceHeaps)
			boolean budget = offered.contains(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME);
			List<String> wanted = new ArrayList<>(extra.device());
			if (budget && !wanted.contains(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME))
				wanted.add(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME);
			VkDevice device = traceable ? createDevice(physical, family, true, wanted, stack) : null;
			boolean rayTracing = device != null;
			if (device == null)
				device = createDevice(physical, family, false, wanted, stack);
			boolean addressesBuffers = addressesBuffers(rayTracing, wanted);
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

			VulkanDevice made = new VulkanDevice(instance, physical, device, queue, family, commandPool, rayTracing, addressesBuffers, presentation, name, properties.vendorID(),
				properties.deviceID(), cacheUuid, pipelineCacheFile);
			if (budget)
				made.heapsReported = DeviceHeaps.register(name, made::heaps);
			return made;
		} catch (RuntimeException | Error e) {
			// a failed set-up leaves what it made to the instance's destruction
			VulkanValidation.detach(instance);
			vkDestroyInstance(instance, null);
			throw e;
		}
	}

	/** Whether the card can write storage images of the formats Vulkan calls extended (rg32ui among them). */
	private static boolean extendedStorageFormats(VkPhysicalDevice physical, MemoryStack outer) {
		try (MemoryStack stack = outer.push()) {
			VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack);
			vkGetPhysicalDeviceFeatures(physical, features);
			return features.shaderStorageImageExtendedFormats();
		}
	}

	/** A device with the sharing extensions, the ray tracing ones if asked, and the extra ones given; null if Vulkan refuses. */
	private static VkDevice createDevice(VkPhysicalDevice physical, int family, boolean rayTracing, List<String> extra, MemoryStack outer) {
		try (MemoryStack stack = outer.push()) {
			List<String> names = new ArrayList<>(VulkanProbe.SHARING_WINDOWS);
			if (rayTracing)
				names.addAll(VulkanProbe.RAY_TRACING);
			for (String extension : extra)
				if (!names.contains(extension))
					names.add(extension);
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
			// The features, in one chain given by address. (LWJGL's pNext taking a struct prepends it, setting the struct's own
			// pNext to what the create info had: given the head of a chain, that cuts the chain off. Every feature below was
			// left off that way until the validation layer showed it; NVIDIA's driver does not enforce them.)
			VkPhysicalDeviceFeatures2 features = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();
			// core features the engine's shaders use where the card has them: storage images of the extended formats (the
			// frame's rays write rg32ui) and written without a format (the compute programs the start-up check runs)
			VkPhysicalDeviceFeatures offered = VkPhysicalDeviceFeatures.calloc(stack);
			vkGetPhysicalDeviceFeatures(physical, offered);
			features.features()
				.shaderStorageImageExtendedFormats(offered.shaderStorageImageExtendedFormats())
				.shaderStorageImageWriteWithoutFormat(offered.shaderStorageImageWriteWithoutFormat());
			long chain = 0;
			if (rayTracing) {
				VkPhysicalDeviceRayQueryFeaturesKHR rayQuery = VkPhysicalDeviceRayQueryFeaturesKHR.calloc(stack)
					.sType$Default()
					.rayQuery(true);
				VkPhysicalDeviceAccelerationStructureFeaturesKHR structures = VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack)
					.sType$Default()
					.pNext(rayQuery.address())
					.accelerationStructure(true);
				chain = structures.address();
			}
			// acceleration structures are addressed by buffer device address, a Vulkan 1.2 feature; a library that addresses
			// buffers itself (DLSS) asks for its extension, and the feature is what that extension exists for
			if (addressesBuffers(rayTracing, extra))
				chain = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default().pNext(chain).bufferDeviceAddress(true).address();
			features.pNext(chain);
			info.pNext(features.address());
			PointerBuffer pointer = stack.mallocPointer(1);
			if (vkCreateDevice(physical, info, null, pointer) != VK_SUCCESS)
				return null;
			return new VkDevice(pointer.get(0), physical, info);
		}
	}

	/**
	 * The pipeline cache, filled from the file when there is one written for this card and driver. If the driver will
	 * not take the saved data after all, the cache starts empty: a cache is only ever a saving of time.
	 */
	private long createPipelineCache() {
		byte[] saved = null;
		if (pipelineCacheFile != null)
			try {
				saved = PipelineCacheFile.read(pipelineCacheFile, vendorId, deviceId, cacheUuid);
			} catch (IOException e) {
				LOGGER.warn("The Vulkan pipeline cache in {} could not be read; pipelines are compiled afresh. {}", pipelineCacheFile, e.toString());
			}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			if (saved != null) {
				ByteBuffer data = MemoryUtil.memAlloc(saved.length);
				try {
					data.put(0, saved);
					if (vkCreatePipelineCache(device, VkPipelineCacheCreateInfo.calloc(stack).sType$Default().pInitialData(data), null, handle) == VK_SUCCESS)
						return handle.get(0);
				} finally {
					MemoryUtil.memFree(data);
				}
				LOGGER.info("The driver did not take the Vulkan pipeline cache in {}; pipelines are compiled afresh", pipelineCacheFile);
			}
			check(vkCreatePipelineCache(device, VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, handle), "creating the pipeline cache");
			return handle.get(0);
		}
	}

	/**
	 * Writes the pipeline cache to its file now, if it has one, as closing the device does: for a user to call once the
	 * pipelines it needs are built, so that a game that ends without closing the device (a crash, the process killed)
	 * still finds them next time. A failure is logged and otherwise ignored.
	 */
	public void savePipelineCacheNow() {
		requireOpen();
		savePipelineCache();
	}

	/** Writes the pipeline cache to its file, if it has one. A failure is logged and otherwise ignored. */
	private void savePipelineCache() {
		if (pipelineCacheFile == null)
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer size = stack.mallocPointer(1);
			if (vkGetPipelineCacheData(device, pipelineCache, size, null) != VK_SUCCESS || size.get(0) <= 0 || size.get(0) > PipelineCacheFile.MOST_BYTES)
				return;
			ByteBuffer data = MemoryUtil.memAlloc((int) size.get(0));
			try {
				// (anything but complete success, the data having grown in between say, is not written)
				if (vkGetPipelineCacheData(device, pipelineCache, size, data) != VK_SUCCESS)
					return;
				byte[] bytes = new byte[(int) size.get(0)];
				data.get(0, bytes);
				PipelineCacheFile.write(pipelineCacheFile, bytes);
			} finally {
				MemoryUtil.memFree(data);
			}
		} catch (IOException | RuntimeException e) {
			LOGGER.warn("The Vulkan pipeline cache could not be saved to {}: {}", pipelineCacheFile, e.toString());
		}
	}

	/** @throws IllegalStateException once the device is closed */
	private void requireOpen() {
		if (closed)
			throw new IllegalStateException("the Vulkan device on " + name + " is closed");
	}

	/**
	 * A buffer with memory of its own, for its caller to close.
	 *
	 * @param usage Vulkan buffer usage flags; with VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT it has a
	 *              {@link Buffer#deviceAddress}, which needs ray tracing to be on. A {@link BufferUsage#DYNAMIC} buffer
	 *              must have VK_BUFFER_USAGE_TRANSFER_DST_BIT, since {@link #writeBuffer} fills it by a copy
	 */
	public Buffer createBuffer(BufferDesc desc, int usage) {
		return createBuffer(desc, usage, VulkanResources.Owner.CALLER, false);
	}

	/**
	 * As {@link #createBuffer(BufferDesc, int)}, for a {@link BufferUsage#CPU_WRITE_PERSISTENT} buffer the CPU only ever
	 * writes and the GPU reads often (the ray shader at every hit or every lamp): put in the card's own memory where the
	 * CPU can write that too (Resizable BAR, a heap of at least {@value #NEAR_HEAP_BYTES} bytes), else where any such
	 * buffer goes. Memory the card holds is very slow for the CPU to read, so not for a buffer the CPU reads back.
	 */
	public Buffer createNearBuffer(BufferDesc desc, int usage) {
		return createBuffer(desc, usage, VulkanResources.Owner.CALLER, true);
	}

	/** The smallest heap that is the card's own and the CPU can write that is taken for near buffers (review LMP13). */
	private static final long NEAR_HEAP_BYTES = 1L << 30;
	private boolean nearTold;

	/**
	 * A buffer for compute shaders to read and write as a storage block or a uniform block, and to copy into and out of.
	 * A {@link BufferUsage#DYNAMIC} one is in the card's own memory and written through {@link #writeBuffer}.
	 */
	@Override
	public Buffer createBuffer(BufferDesc desc) {
		return createBuffer(desc,
			VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
	}

	private Buffer createBuffer(BufferDesc desc, int usage, VulkanResources.Owner owner, boolean near) {
		requireOpen();
		boolean cpu = switch (desc.usage()) {
			case GPU_ONLY, DYNAMIC -> false;
			case CPU_WRITE_PERSISTENT, CPU_READ_PERSISTENT -> true;
		};
		if (desc.usage() == BufferUsage.DYNAMIC && (usage & VK_BUFFER_USAGE_TRANSFER_DST_BIT) == 0)
			throw new IllegalArgumentException(desc.label() + ": a dynamic buffer is filled by copies, and was not made to be copied into");
		boolean addressed = (usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0;
		if (addressed && !addressesBuffers)
			throw new IllegalStateException(desc.label() + ": buffers are addressed by the GPU only on a device with ray tracing or buffer device address");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(desc.sizeBytes()).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE), null,
				handle), "creating " + desc.label() + " (" + desc.sizeBytes() + " bytes)");
			long buffer = handle.get(0), memory = VK_NULL_HANDLE;
			try {
				VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
				vkGetBufferMemoryRequirements(device, buffer, requirements);
				int type = cpu && near ? nearMemoryType(requirements.memoryTypeBits(), stack) : -1;
				if (type < 0)
					type = memoryType(physical, requirements.memoryTypeBits(),
						cpu ? VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack);
				VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack).sType$Default()
					.allocationSize(requirements.size())
					.memoryTypeIndex(type);
				if (addressed)
					info.pNext(VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default().flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT).address());
				check(vkAllocateMemory(device, info, null, handle), "allocating " + requirements.size() + " bytes for " + desc.label());
				memory = handle.get(0);
				check(vkBindBufferMemory(device, buffer, memory, 0), "binding " + desc.label() + "'s memory");
				long mapped = 0;
				if (cpu) {
					PointerBuffer pointer = stack.mallocPointer(1);
					check(vkMapMemory(device, memory, 0, desc.sizeBytes(), 0, pointer), "mapping " + desc.label());
					mapped = pointer.get(0);
				}
				long address = addressed ? vkGetBufferDeviceAddress(device, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer)) : 0;
				name(VK_OBJECT_TYPE_BUFFER, buffer, desc.label());
				long own = memory;
				// (freeing mapped memory unmaps it)
				VulkanResources.Entry entry = resources.add("buffer", desc.label(), desc.sizeBytes(), desc.category(), owner, () -> {
					vkDestroyBuffer(device, buffer, null);
					vkFreeMemory(device, own, null);
				});
				return new Buffer(entry, desc, buffer, address, mapped);
			} catch (RuntimeException | Error e) {
				vkDestroyBuffer(device, buffer, null);
				if (memory != VK_NULL_HANDLE)
					vkFreeMemory(device, memory, null);
				throw e;
			}
		}
	}

	/**
	 * A buffer whose memory OpenGL can import, usable as shader storage on both sides.
	 *
	 * @param desc of a {@link BufferUsage#GPU_ONLY} buffer: both APIs see it in the card's own memory
	 */
	public SharedBuffer createSharedBuffer(BufferDesc desc) {
		return sharedBuffer(desc, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
	}

	/**
	 * A buffer whose memory OpenGL can import, made for the uses given: with VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT it
	 * has a {@link Buffer#deviceAddress} (its memory is allocated so that it can), for building acceleration structures
	 * from and reading by address, which needs ray tracing to be on. Its user closes it once no work of the GPU's still
	 * uses it; closing does not wait for the GPU, and lets go of the memory's Windows handle there and then, since a
	 * handle keeps the memory alive: it is for what is made and let go of while the device runs (the geometry arena's
	 * buffers, say). Ask {@link #canShareBuffers} first.
	 *
	 * @param desc of a {@link BufferUsage#GPU_ONLY} buffer
	 */
	public SharedBuffer createSharedBuffer(BufferDesc desc, int usage) {
		return sharedBuffer(desc, usage, false);
	}

	/** Whether the card can make buffers for these uses whose memory OpenGL can import ({@link #createSharedBuffer(BufferDesc, int)}). */
	public boolean canShareBuffers(int usage) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkExternalBufferProperties properties = VkExternalBufferProperties.calloc(stack).sType$Default();
			VK11.vkGetPhysicalDeviceExternalBufferProperties(physical, VkPhysicalDeviceExternalBufferInfo.calloc(stack)
				.sType$Default()
				.usage(usage)
				.handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), properties);
			return (properties.externalMemoryProperties().externalMemoryFeatures() & VK11.VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) != 0;
		}
	}

	/** @param waitOnClose whether closing it waits for the GPU to be idle and keeps its Windows handle until the device closes */
	private SharedBuffer sharedBuffer(BufferDesc desc, int usage, boolean waitOnClose) {
		requireOpen();
		boolean addressed = (usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0;
		if (addressed && !addressesBuffers)
			throw new IllegalStateException(desc.label() + ": buffers are addressed by the GPU only on a device with ray tracing or buffer device address");
		if (desc.usage() != BufferUsage.GPU_ONLY)
			throw new IllegalArgumentException(desc.label() + ": a shared buffer is in the card's own memory (GPU_ONLY)");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryBufferCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				.size(desc.sizeBytes())
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle), "creating a shared buffer, " + desc.label());
			long buffer = handle.get(0), memory = VK_NULL_HANDLE;
			try {
				VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
				vkGetBufferMemoryRequirements(device, buffer, requirements);
				VkMemoryDedicatedAllocateInfo dedicated = VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().buffer(buffer);
				if (addressed)
					dedicated.pNext(VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default().flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT).address());
				memory = allocateExported(requirements, dedicated, stack);
				check(vkBindBufferMemory(device, buffer, memory, 0), "binding a shared buffer's memory");
				long exported = exportMemory(memory, stack), own = memory;
				long address = addressed ? vkGetBufferDeviceAddress(device, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer)) : 0;
				name(VK_OBJECT_TYPE_BUFFER, buffer, desc.label());
				VulkanResources.Entry entry = resources.add("shared buffer", desc.label(), desc.sizeBytes(), desc.category(), VulkanResources.Owner.CALLER, () -> {
					if (waitOnClose)
						waitIdleUnlessClosing();
					vkDestroyBuffer(device, buffer, null);
					vkFreeMemory(device, own, null);
					if (!waitOnClose && windowsHandles.remove(Long.valueOf(exported)))
						closeWindowsHandle(exported);
				});
				return new SharedBuffer(entry, desc, buffer, address, exported, requirements.size());
			} catch (RuntimeException | Error e) {
				vkDestroyBuffer(device, buffer, null);
				if (memory != VK_NULL_HANDLE)
					vkFreeMemory(device, memory, null);
				throw e;
			}
		}
	}

	/** An image whose memory OpenGL can import: RGBA8 colour, or 32-bit floating-point depth. */
	public SharedImage createSharedImage(String label, int width, int height, boolean depth) {
		int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
			| (depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_STORAGE_BIT);
		return sharedImage(label, width, height, depth ? VK_FORMAT_D32_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM, usage, depth);
	}

	/**
	 * An image whose memory OpenGL can import, of any colour format, for shaders of both APIs to read and write.
	 *
	 * @param format a Vulkan colour format (VK_FORMAT_R32_SFLOAT, say)
	 */
	public SharedImage createSharedColourImage(String label, int width, int height, int format) {
		return sharedImage(label, width, height, format,
			VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_STORAGE_BIT,
			false);
	}

	private SharedImage sharedImage(String label, int width, int height, int format, int usage, boolean depth) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImage(device, VkImageCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExternalMemoryImageCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
				// (asked of an image that an OpenGL texture will be laid over, where OpenGL has texture views: EXT_external_objects, issue 17)
				.flags(VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT)
				.imageType(VK_IMAGE_TYPE_2D)
				.format(format)
				.extent(extent -> extent.set(width, height, 1))
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle), "creating a shared image, " + label);
			long image = handle.get(0), memory = VK_NULL_HANDLE;
			try {
				// Memory dedicated to the image only where the card asks for it. OpenGL is told which it was, and must be:
				// an image given dedicated memory it did not ask for, and OpenGL told so, was laid out by the two APIs in
				// different orders of the same blocks.
				VkMemoryDedicatedRequirements wants = VkMemoryDedicatedRequirements.calloc(stack).sType$Default();
				VkMemoryRequirements2 asked = VkMemoryRequirements2.calloc(stack).sType$Default().pNext(wants.address());
				VK11.vkGetImageMemoryRequirements2(device, VkImageMemoryRequirementsInfo2.calloc(stack).sType$Default().image(image), asked);
				VkMemoryRequirements requirements = asked.memoryRequirements();
				// (Only where the card requires it, not where it would merely prefer it: for a full-screen image this card
				// prefers dedicated memory, and an image given it, with OpenGL told so, is the very case the two APIs lay
				// out differently. Seen at 1920 by 1080 with the frame presented through Vulkan: the picture in blocks,
				// shuffled.)
				boolean dedicated = wants.requiresDedicatedAllocation() || devDedicated && wants.prefersDedicatedAllocation();
				memory = allocateExported(requirements, dedicated ? VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(image) : null, stack);
				check(vkBindImageMemory(device, image, memory, 0), "binding a shared image's memory");
				long exported = exportMemory(memory, stack), own = memory;
				name(VK_OBJECT_TYPE_IMAGE, image, label);
				VulkanResources.Entry entry = resources.add("shared image", label, requirements.size(), MemoryCategory.FRAME, VulkanResources.Owner.CALLER, () -> {
					waitIdleUnlessClosing();
					vkDestroyImage(device, image, null);
					vkFreeMemory(device, own, null);
					// The exported handle holds the memory too, until it is closed (as a shared buffer's does, above). Kept
					// open until the device closed, every resize or change of render scale left the old images' memory held:
					// about five handles and 110 MB a change at 1920x1080 with DLSS and rays (review VK8). OpenGL has let go
					// of its import by now: its users close their OpenGL texture before the image.
					if (windowsHandles.remove(Long.valueOf(exported)))
						closeWindowsHandle(exported);
				});
				return new SharedImage(entry, image, width, height, format, depth, exported, requirements.size(), dedicated);
			} catch (RuntimeException | Error e) {
				vkDestroyImage(device, image, null);
				if (memory != VK_NULL_HANDLE)
					vkFreeMemory(device, memory, null);
				throw e;
			}
		}
	}

	/**
	 * Memory for one image or buffer, exportable.
	 *
	 * @param dedicated what makes the allocation dedicated to that image or buffer, or null for an ordinary allocation
	 */
	private long allocateExported(VkMemoryRequirements requirements, VkMemoryDedicatedAllocateInfo dedicated, MemoryStack stack) {
		LongBuffer handle = stack.mallocLong(1);
		check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack)
			.sType$Default()
			// (by address: the struct form of pNext would set the export info's own pNext to null, dropping the dedicated
			// allocation, and OpenGL would be told dedicated memory that Vulkan had not made so)
			.pNext(VkExportMemoryAllocateInfo.calloc(stack)
				.sType$Default()
				.pNext(dedicated == null ? 0 : dedicated.address())
				.handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT)
				.address())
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

	/**
	 * A 2D colour image in the card's own memory, one mip level, in the undefined layout, for its caller to close.
	 *
	 * @param format a Vulkan colour format
	 * @param usage  Vulkan image usage flags
	 */
	public Image createImage(String label, int width, int height, int format, int usage, MemoryCategory category) {
		return createImage(label, width, height, format, usage, false, category);
	}

	private Image createImage(String label, int width, int height, int format, int usage, boolean depth, MemoryCategory category) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default()
				.imageType(VK_IMAGE_TYPE_2D)
				.format(format)
				.extent(extent -> extent.set(width, height, 1))
				.mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle), "creating " + label);
			long image = handle.get(0), memory = VK_NULL_HANDLE;
			try {
				VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
				vkGetImageMemoryRequirements(device, image, requirements);
				check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default()
					.allocationSize(requirements.size())
					.memoryTypeIndex(memoryType(physical, requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack)), null, handle),
					"allocating " + label);
				memory = handle.get(0);
				check(vkBindImageMemory(device, image, memory, 0), "binding " + label);
				name(VK_OBJECT_TYPE_IMAGE, image, label);
				long own = memory;
				VulkanResources.Entry entry = resources.add("image", label, requirements.size(), category, VulkanResources.Owner.CALLER, () -> {
					vkDestroyImage(device, image, null);
					vkFreeMemory(device, own, null);
				});
				return new Image(entry, image, width, height, format, depth);
			} catch (RuntimeException | Error e) {
				vkDestroyImage(device, image, null);
				if (memory != VK_NULL_HANDLE)
					vkFreeMemory(device, memory, null);
				throw e;
			}
		}
	}

	/** A view of the whole of an image, in its own format, for its caller to close before the image. */
	public ImageView createImageView(String label, Image image) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack).sType$Default().image(image.handle()).viewType(VK_IMAGE_VIEW_TYPE_2D).format(image.format());
			info.subresourceRange().aspectMask(image.depth() ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImageView(device, info, null, handle), "creating a view of " + label);
			long view = handle.get(0);
			name(VK_OBJECT_TYPE_IMAGE_VIEW, view, label);
			return new ImageView(resources.add("image view", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroyImageView(device, view, null)), view);
		}
	}

	/** A sampler, as the engine describes one (edges clamp), for its caller to close. */
	public Sampler createSampler(SamplerDesc desc) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int filter = desc.linear() ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
			VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType$Default()
				.magFilter(filter).minFilter(filter)
				.addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
			// with no mips, a level of detail held at 0 reads only the full-size image
			if (desc.mips() == SamplerDesc.Mips.NEAREST_BLENDED)
				info.mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR).maxLod(VK_LOD_CLAMP_NONE);
			else
				info.mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST).maxLod(0);
			// (a depth comparison passes where the given depth is at or nearer than the stored one, as the OpenGL device has it)
			if (desc.compare())
				info.compareEnable(true).compareOp(VK_COMPARE_OP_LESS_OR_EQUAL);
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateSampler(device, info, null, handle), "creating the sampler " + desc.label());
			long sampler = handle.get(0);
			return new Sampler(resources.add("sampler", desc.label(), 0, null, VulkanResources.Owner.CALLER, () -> vkDestroySampler(device, sampler, null)), sampler);
		}
	}

	/**
	 * A texture of one mip level, in the card's own memory, for compute shaders to sample and (a colour texture) to write
	 * as an image.
	 *
	 * @throws IllegalArgumentException for a texture with a mip chain, which this device does not make yet
	 */
	@Override
	public Texture createTexture(TextureDesc desc) {
		return texture(desc, false);
	}

	/** As {@link #createTexture}, on memory OpenGL can import: the same texture for both APIs. */
	public ExportedTexture createExportedTexture(TextureDesc desc) {
		return (ExportedTexture) texture(desc, true);
	}

	private Texture texture(TextureDesc desc, boolean exported) {
		requireOpen();
		if (desc.mipLevels() != 1)
			throw new IllegalArgumentException(desc.label() + ": the Vulkan device makes textures of one mip level, not " + desc.mipLevels());
		int format = VulkanFormats.of(desc.format());
		boolean depth = desc.format().kind() != TextureFormat.Kind.COLOR;
		int usage = textureUsage(format, depth);
		Image image = exported ? sharedImage(desc.label(), desc.width(), desc.height(), format, usage, depth)
			: createImage(desc.label(), desc.width(), desc.height(), format, usage, depth, desc.category());
		ImageView view = null;
		try {
			view = createImageView(desc.label(), image);
			// (what it holds is undefined until something writes it, as a new texture's is anywhere)
			submit(commands -> {
				try (MemoryStack stack = MemoryStack.stackPush()) {
					transition(commands, image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, stack);
				}
			}, null, null);
		} catch (RuntimeException | Error e) {
			if (view != null)
				view.close();
			image.close();
			throw e;
		}
		ImageView made = view;
		VulkanResources.Entry entry = resources.add("texture", desc.label(), 0, null, VulkanResources.Owner.CALLER, () -> {
			made.close();
			image.close();
		});
		return exported ? new ExportedTexture(entry, desc, (SharedImage) image, made) : new Texture(entry, desc, image, made);
	}

	/** Every use the card allows a texture of this format that the engine might make of it. */
	private int textureUsage(int format, boolean depth) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties properties = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(physical, format, properties);
			int can = properties.optimalTilingFeatures();
			int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
			if (depth)
				return usage | VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
			if ((can & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0)
				usage |= VK_IMAGE_USAGE_STORAGE_BIT;
			if ((can & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0)
				usage |= VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
			return usage;
		}
	}

	/**
	 * A compute program from the engine's GLSL, for Vulkan with each kind of binding moved to its own range: the SPIR-V
	 * built with the mod when there is some for this text, or else compiled here, which a dev run alone can do
	 * ({@link ShippedSpirv#engineCompute}). What it binds is read from the compiled shader.
	 *
	 * @throws IllegalArgumentException for a program with stages other than compute, or one that binds something a
	 *                                  dispatch cannot supply (an array of textures, an acceleration structure)
	 * @throws ShaderCompileException   with the compiler's message when it doesn't compile
	 */
	@Override
	public Program createProgram(ProgramDesc desc) {
		requireOpen();
		String source = desc.sources().get(ShaderStage.COMPUTE);
		if (source == null)
			throw new IllegalArgumentException(desc.label() + ": the Vulkan device runs compute programs only");
		ByteBuffer spirv;
		try {
			spirv = ShippedSpirv.engineCompute(desc.label(), source);
		} catch (IllegalStateException e) {
			throw new ShaderCompileException(desc.label(), "COMPUTE stage did not compile for Vulkan", e.getMessage());
		}
		try {
			List<DescriptorBinding> bindings = SpirvBindings.read(spirv);
			for (DescriptorBinding binding : bindings) {
				boolean bindable = binding.type() == VK_DESCRIPTOR_TYPE_STORAGE_BUFFER || binding.type() == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER
					|| binding.type() == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER || binding.type() == VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
				if (!bindable || binding.count() != 1)
					throw new IllegalArgumentException(desc.label() + ": binding " + binding.binding() + " (descriptor type " + binding.type() + ", " + binding.count()
						+ " of them) is not something a dispatch can bind");
			}
			DescriptorLayout layout = descriptorLayout(bindings.toArray(new DescriptorBinding[0]));
			ComputePipeline pipeline = computePipeline(desc.label(), spirv, layout, 0);
			return new Program(resources.add("program", desc.label(), 0, null, VulkanResources.Owner.CALLER, () -> {}), layout, pipeline);
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	/**
	 * Copies bytes into a {@link BufferUsage#DYNAMIC} buffer, in order with the dispatches around it: the bytes wait in
	 * the device's staging memory and the GPU copies them from there when it reaches this point of the work.
	 *
	 * @param data a direct buffer; its remaining bytes are written, and its position is not moved
	 */
	@Override
	public void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data) {
		requireOpen();
		Buffer target = own(buffer);
		if (target.usage() != BufferUsage.DYNAMIC)
			throw new IllegalArgumentException(buffer.label() + " is not a dynamic buffer");
		long bytes = data.remaining();
		if (offset < 0 || offset + bytes > target.sizeBytes())
			throw new IllegalArgumentException(buffer.label() + ": " + bytes + " bytes at " + offset + " do not fit in its " + target.sizeBytes());
		if (bytes > STAGING_BYTES)
			throw new IllegalArgumentException(buffer.label() + ": " + bytes + " bytes are more than can be written in one go (" + STAGING_BYTES + ")");
		if (bytes == 0)
			return;
		// (when the staging buffer is full and still read, the bytes go into another rather than waiting for the GPU)
		long from = staging.take(bytes, this::stagingInFlight), to = offset;
		Buffer source = staging.buffer();
		MemoryUtil.memCopy(MemoryUtil.memAddress(data), source.mappedAddress() + from, bytes);
		Consumer<VkCommandBuffer> record = commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, source.handle(), target.handle(), VkBufferCopy.calloc(1, stack).srcOffset(from).dstOffset(to).size(bytes));
				seenByWhatFollows(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT, stack);
			}
		};
		if (batch != null) {
			record.accept(batch);
			staging.readByBatch();
		} else {
			submit(record, null, null);
		}
	}

	/**
	 * Runs a compute program. Outside a batch it waits until the GPU has done it; between {@link #beginBatch} and
	 * {@link #endBatch} it is added to the batch, and done when the batch is.
	 * <p>
	 * Storage block N of the shader is the buffer bound with index N, texture N the one bound at unit N, image N likewise,
	 * and uniform block 0 is {@code uniforms}. Something the shader declares and the dispatch does not bind is left
	 * unbound, which is sound only if the shader never touches it. Images are bound at mip level 0.
	 *
	 * @throws IllegalArgumentException for anything bound that this device did not make
	 */
	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<TextureBinding> textures, List<ImageBinding> images, GpuBuffer uniforms,
		int groupsX, int groupsY, int groupsZ) {
		requireOpen();
		if (!(program instanceof Program compiled) || compiled.device() != this)
			throw new IllegalArgumentException(program.label() + " is not a program of this Vulkan device");
		compiled.ensureOpen();
		Bound bound = new Bound(compiled, List.copyOf(buffers), List.copyOf(textures), List.copyOf(images), uniforms);
		DescriptorSet set = dispatchSets.get(bound);
		if (set == null) {
			set = createDescriptorSet(compiled.label(), compiled.layout, VulkanResources.Owner.DEVICE);
			try {
				write(set, bound);
			} catch (RuntimeException e) {
				set.close();
				throw e;
			}
			dispatchSets.put(bound, set);
		}
		long descriptors = set.handle();
		Consumer<VkCommandBuffer> record = commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, compiled.pipeline.handle());
				vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, compiled.pipeline.layout(), 0, stack.longs(descriptors), null);
				vkCmdDispatch(commands, groupsX, groupsY, groupsZ);
				seenByWhatFollows(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT, stack);
			}
		};
		if (batch != null)
			record.accept(batch);
		else
			submit(record, null, null);
	}

	/** Writes into a new set everything a dispatch bound that the program's shader declares. */
	private void write(DescriptorSet set, Bound bound) {
		for (DescriptorBinding binding : bound.program().layout.bindings()) {
			int number = binding.binding();
			switch (binding.type()) {
				case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER -> {
					for (BufferBinding given : bound.buffers())
						if (given.index() == number - VulkanShaderCompiler.STORAGE_BASE)
							set.writeBuffer(number, own(given.buffer()));
				}
				case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER -> {
					if (number == VulkanShaderCompiler.UNIFORM_BASE && bound.uniforms() != null)
						set.writeBuffer(number, own(bound.uniforms()));
				}
				case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER -> {
					for (TextureBinding given : bound.textures())
						if (given.unit() == number - VulkanShaderCompiler.TEXTURE_BASE) {
							if (!(given.sampler() instanceof Sampler sampler) || sampler.device() != this)
								throw new IllegalArgumentException(given.sampler().label() + " is not a sampler of this Vulkan device");
							set.writeSampledImage(number, own(given.texture()).view, sampler, VK_IMAGE_LAYOUT_GENERAL);
						}
				}
				case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE -> {
					for (ImageBinding given : bound.images())
						if (given.unit() == number - VulkanShaderCompiler.IMAGE_BASE) {
							if (given.level() != 0)
								throw new IllegalArgumentException(given.texture().label() + ": the Vulkan device's textures have one mip level, and level " + given.level() + " was bound");
							set.writeStorageImage(number, own(given.texture()).view);
						}
				}
				default -> throw new IllegalStateException("a program was made with a binding of descriptor type " + binding.type());
			}
		}
	}

	private Buffer own(GpuBuffer buffer) {
		if (!(buffer instanceof Buffer own) || own.device() != this)
			throw new IllegalArgumentException(buffer.label() + " is not a buffer of this Vulkan device");
		return own;
	}

	private Texture own(GpuTexture texture) {
		if (!(texture instanceof Texture own) || own.device() != this)
			throw new IllegalArgumentException(texture.label() + " is not a texture of this Vulkan device");
		return own;
	}

	/** Lets go of the descriptor sets kept for dispatches that bound something now being closed (one look-up when none did). */
	private void forgetBound(Object resource) {
		if (!dispatchSets.names(resource))
			return;
		// (a dispatch already sent to the GPU may still be using them)
		waitIdleUnlessClosing();
		for (DescriptorSet set : dispatchSets.forget(resource))
			set.close();
	}

	/** Whether work sent to the GPU and not yet known to be done copies from a staging buffer. */
	private boolean stagingInFlight(Buffer buffer) {
		freeSubmitted(false);
		for (Submitted each : submitted)
			if (each.staging().contains(buffer))
				return true;
		return false;
	}

	/** What the commands so far wrote is seen by every command after them, of any kind. */
	private static void seenByWhatFollows(VkCommandBuffer commands, int writingStage, int writeAccess, MemoryStack stack) {
		vkCmdPipelineBarrier(commands, writingStage, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(writeAccess).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT), null, null);
	}

	/**
	 * Begins gathering dispatches and buffer writes to send to the GPU together, without waiting for them: for work
	 * handed over from OpenGL and handed back.
	 *
	 * @param after a semaphore OpenGL signals when its own work before this is done, which the GPU waits for before
	 *              starting on the batch; null to start straight away
	 * @throws IllegalStateException when a batch is already begun
	 */
	public void beginBatch(SharedSemaphore after) {
		requireOpen();
		if (batch != null)
			throw new IllegalStateException("a batch is already begun on the Vulkan device");
		batch = beginCommands();
		batchAfter = after;
	}

	/**
	 * Sends the batch to the GPU.
	 *
	 * @param signal a semaphore to signal when the GPU has done it, for OpenGL to wait on; null to wait here instead
	 * @throws IllegalStateException when no batch is begun
	 */
	public void endBatch(SharedSemaphore signal) {
		if (batch == null)
			throw new IllegalStateException("no batch is begun on the Vulkan device");
		VkCommandBuffer commands = batch;
		SharedSemaphore after = batchAfter;
		batch = null;
		batchAfter = null;
		submitCommands(commands, after, signal, signal == null, staging.batchSent());
	}

	/** The layout of a compute shader's descriptor set: made the first time these bindings are asked for, then found again. */
	public DescriptorLayout descriptorLayout(DescriptorBinding... bindings) {
		requireOpen();
		List<DescriptorBinding> key = DescriptorBinding.layout(bindings);
		DescriptorLayout found = layouts.get(key);
		if (found != null)
			return found;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkDescriptorSetLayoutBinding.Buffer described = VkDescriptorSetLayoutBinding.calloc(key.size(), stack);
			for (int i = 0; i < key.size(); i++)
				described.get(i).binding(key.get(i).binding()).descriptorType(key.get(i).type()).descriptorCount(key.get(i).count()).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(described), null, handle),
				"creating a descriptor set layout");
			long layout = handle.get(0);
			resources.add("descriptor set layout", key.toString(), 0, null, VulkanResources.Owner.DEVICE, () -> vkDestroyDescriptorSetLayout(device, layout, null));
			DescriptorLayout made = new DescriptorLayout(layout, key);
			layouts.put(key, made);
			return made;
		}
	}

	/** A descriptor set of a layout, with a pool of its own just large enough, for its caller to close. */
	public DescriptorSet createDescriptorSet(String label, DescriptorLayout layout) {
		return createDescriptorSet(label, layout, VulkanResources.Owner.CALLER);
	}

	private DescriptorSet createDescriptorSet(String label, DescriptorLayout layout, VulkanResources.Owner owner) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			Map<Integer, Integer> sizes = DescriptorBinding.poolSizes(layout.bindings());
			VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(sizes.size(), stack);
			int at = 0;
			for (Map.Entry<Integer, Integer> size : sizes.entrySet())
				poolSizes.get(at++).type(size.getKey()).descriptorCount(size.getValue());
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(poolSizes), null, handle),
				"creating the descriptor pool for " + label);
			long pool = handle.get(0);
			int allocated = vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool).pSetLayouts(stack.longs(layout.handle())),
				handle);
			if (allocated != VK_SUCCESS) {
				vkDestroyDescriptorPool(device, pool, null);
				check(allocated, "allocating the descriptor set " + label);
			}
			// (the set goes with its pool)
			return new DescriptorSet(resources.add("descriptor set", label, 0, null, owner, () -> vkDestroyDescriptorPool(device, pool, null)), handle.get(0), layout);
		}
	}

	/**
	 * A compute pipeline for a shader and a layout, built through the pipeline cache the first time this shader (by its
	 * bytes) is asked for with this layout, and found again every time after. Its shader module and pipeline layout are
	 * likewise made once.
	 *
	 * @param label     a name for messages; the first one asked for is kept
	 * @param spirv     the compiled shader ({@link VulkanShaderCompiler}); not kept, and its position is not moved
	 * @param pushBytes the size of the push constants, 0 for none
	 */
	public ComputePipeline computePipeline(String label, ByteBuffer spirv, DescriptorLayout descriptors, int pushBytes) {
		requireOpen();
		ShaderKey shader = ShaderKey.of(spirv);
		ShaderKey.Layout layoutKey = new ShaderKey.Layout(descriptors.bindings(), pushBytes);
		ShaderKey.Pipeline key = new ShaderKey.Pipeline(shader, layoutKey);
		ComputePipeline found = pipelines.get(key);
		if (found != null)
			return found;
		long module = modules.computeIfAbsent(shader, unused -> shaderModule(label, spirv));
		long layout = pipelineLayouts.computeIfAbsent(layoutKey, unused -> pipelineLayout(label, descriptors, pushBytes));
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack)
				.sType$Default()
				.stage(stage -> stage.sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")))
				.layout(layout);
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateComputePipelines(device, pipelineCache, info, null, handle), "building the compute pipeline " + label);
			long pipeline = handle.get(0);
			resources.add("compute pipeline", label, 0, null, VulkanResources.Owner.DEVICE, () -> vkDestroyPipeline(device, pipeline, null));
			ComputePipeline made = new ComputePipeline(pipeline, layout);
			pipelines.put(key, made);
			return made;
		}
	}

	private long shaderModule(String label, ByteBuffer spirv) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, handle), "creating the shader module of " + label);
			long module = handle.get(0);
			resources.add("shader module", label, 0, null, VulkanResources.Owner.DEVICE, () -> vkDestroyShaderModule(device, module, null));
			return module;
		}
	}

	private long pipelineLayout(String label, DescriptorLayout descriptors, int pushBytes) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(descriptors.handle()));
			if (pushBytes > 0)
				info.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(pushBytes));
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreatePipelineLayout(device, info, null, handle), "creating the pipeline layout of " + label);
			long layout = handle.get(0);
			resources.add("pipeline layout", label, 0, null, VulkanResources.Owner.DEVICE, () -> vkDestroyPipelineLayout(device, layout, null));
			return layout;
		}
	}

	/**
	 * An acceleration structure in part of a buffer made for structures, for its caller to close before the buffer.
	 *
	 * @param offset where in the buffer it begins, a multiple of 256
	 * @param size   as Vulkan's build sizes say it must be
	 */
	public AccelerationStructure createAccelerationStructure(String label, Buffer storage, long offset, long size, boolean topLevel) {
		requireOpen();
		if (!rayTracing)
			throw new IllegalStateException(label + ": acceleration structures need a device with ray tracing");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack)
				.sType$Default()
				.buffer(storage.handle())
				.offset(offset)
				.size(size)
				.type(topLevel ? VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR : VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, handle), "creating " + label);
			long structure = handle.get(0);
			long address = vkGetAccelerationStructureDeviceAddressKHR(device,
				VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default().accelerationStructure(structure));
			return new AccelerationStructure(
				resources.add("acceleration structure", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroyAccelerationStructureKHR(device, structure, null)),
				structure, address);
		}
	}

	/**
	 * A pool of {@code count} queries of one kind (Vulkan's VK_QUERY_TYPE_ numbers), for its caller to close once no work
	 * that writes into it is still on the GPU. Each query must be reset by a command before a command writes into it.
	 */
	public QueryPool createQueryPool(String label, int queryType, int count) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(queryType).queryCount(count), null, handle),
				"creating the query pool " + label);
			long pool = handle.get(0);
			return new QueryPool(resources.add("query pool", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroyQueryPool(device, pool, null)), pool);
		}
	}

	/** A fence, unsignalled, for its caller to close. */
	public Fence createFence(String label) {
		return createFence(label, false);
	}

	/** A fence, signalled already if asked (for work that waits on it before anything has been submitted), for its caller to close. */
	public Fence createFence(String label, boolean signalled) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default().flags(signalled ? VK_FENCE_CREATE_SIGNALED_BIT : 0), null, handle),
				"creating the fence " + label);
			long fence = handle.get(0);
			return new Fence(resources.add("fence", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroyFence(device, fence, null)), fence);
		}
	}

	/** A semaphore of Vulkan's alone, for its caller to close once no work waits on it or signals it. */
	public Semaphore createSemaphore(String label) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, handle), "creating the semaphore " + label);
			long semaphore = handle.get(0);
			return new Semaphore(resources.add("semaphore", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroySemaphore(device, semaphore, null)), semaphore);
		}
	}

	/** Whether surfaces and swapchains can be made on this device. */
	public boolean presentation() {
		return presentation;
	}

	private void requirePresentation() {
		requireOpen();
		if (!presentation)
			throw new IllegalStateException("the Vulkan device on " + name + " was not made for presenting");
	}

	/**
	 * A surface on a window of Windows, for its caller to close after the swapchains made on it. The window must outlive
	 * it, and must not be one another graphics API presents to: Vulkan refuses a swapchain on a window "already
	 * associated with a non-Vulkan graphics API surface" (vkCreateSwapchainKHR).
	 *
	 * @param hwnd the window's handle
	 */
	public Surface createWin32Surface(String label, long hwnd) {
		requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateWin32SurfaceKHR(instance, VkWin32SurfaceCreateInfoKHR.calloc(stack)
				.sType$Default()
				.hinstance(WinBase.GetModuleHandle((CharSequence) null))
				.hwnd(hwnd), null, handle), "making a surface on a window, " + label);
			long surface = handle.get(0);
			return new Surface(resources.add("surface", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroySurfaceKHR(instance, surface, null)), surface);
		}
	}

	/** Whether this device's queue can present to the surface. */
	public boolean canPresentTo(Surface surface) {
		requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer supported = stack.mallocInt(1);
			check(vkGetPhysicalDeviceSurfaceSupportKHR(physical, family, surface.handle(), supported), "asking whether the queue can present to the surface");
			return supported.get(0) != 0;
		}
	}

	/** What the surface offers now: its size, formats, present modes, numbers of images and uses. */
	public SwapchainChoice.Offer surfaceOffer(Surface surface) {
		requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long handle = surface.handle();
			VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.malloc(stack);
			checkSurface(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, handle, capabilities), "asking what the surface can do");
			IntBuffer count = stack.mallocInt(1);
			checkSurface(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, handle, count, null), "listing the surface's formats");
			VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
			checkSurface(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, handle, count, formats), "listing the surface's formats");
			List<SwapchainChoice.SurfaceFormat> offered = new ArrayList<>();
			for (int i = 0; i < count.get(0); i++)
				offered.add(new SwapchainChoice.SurfaceFormat(formats.get(i).format(), formats.get(i).colorSpace()));
			checkSurface(vkGetPhysicalDeviceSurfacePresentModesKHR(physical, handle, count, null), "listing the surface's present modes");
			IntBuffer modes = stack.mallocInt(count.get(0));
			checkSurface(vkGetPhysicalDeviceSurfacePresentModesKHR(physical, handle, count, modes), "listing the surface's present modes");
			int[] presentModes = new int[count.get(0)];
			modes.get(0, presentModes);
			return new SwapchainChoice.Offer(List.copyOf(offered), presentModes, capabilities.minImageCount(), capabilities.maxImageCount(),
				capabilities.currentExtent().width(), capabilities.currentExtent().height(), capabilities.minImageExtent().width(), capabilities.minImageExtent().height(),
				capabilities.maxImageExtent().width(), capabilities.maxImageExtent().height(), capabilities.supportedUsageFlags(), capabilities.supportedCompositeAlpha(),
				capabilities.currentTransform());
		}
	}

	/** Whether images of a format, laid out optimally, can be blitted to. */
	public boolean canBlitTo(int format) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties properties = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(physical, format, properties);
			return (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
		}
	}

	/**
	 * A swapchain on a surface, for its caller to close once the GPU and the presentation engine are done with it. Its
	 * images are made to be copied and blitted into, and to be shown whole, opaque or as the surface allows.
	 *
	 * @param imageCount the least number of images asked for (the swapchain may have more)
	 * @param old        the swapchain it replaces, which is retired by this whether or not it succeeds (and is still its
	 *                   caller's to close), or null
	 */
	public Swapchain createSwapchain(String label, Surface surface, SwapchainChoice.SurfaceFormat format, int width, int height, int imageCount, int presentMode,
		int compositeAlpha, int transform, Swapchain old) {
		requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateSwapchainKHR(device, VkSwapchainCreateInfoKHR.calloc(stack)
				.sType$Default()
				.surface(surface.handle())
				.minImageCount(imageCount)
				.imageFormat(format.format())
				.imageColorSpace(format.colourSpace())
				.imageExtent(extent -> extent.set(width, height))
				.imageArrayLayers(1)
				.imageUsage(VK_IMAGE_USAGE_TRANSFER_DST_BIT)
				.imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
				.preTransform(transform)
				.compositeAlpha(compositeAlpha)
				.presentMode(presentMode)
				.clipped(true)
				.oldSwapchain(old == null ? VK_NULL_HANDLE : old.handle()), null, handle), "making the swapchain " + label);
			long swapchain = handle.get(0);
			try {
				IntBuffer count = stack.mallocInt(1);
				check(vkGetSwapchainImagesKHR(device, swapchain, count, null), "listing the swapchain's images");
				LongBuffer listed = stack.mallocLong(count.get(0));
				check(vkGetSwapchainImagesKHR(device, swapchain, count, listed), "listing the swapchain's images");
				long[] images = new long[count.get(0)];
				listed.get(0, images);
				return new Swapchain(resources.add("swapchain", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroySwapchainKHR(device, swapchain, null)), swapchain,
					images, format.format(), width, height, presentMode);
			} catch (RuntimeException | Error e) {
				vkDestroySwapchainKHR(device, swapchain, null);
				throw e;
			}
		}
	}

	/** As {@link #check}, saying plainly when the surface has gone. */
	private static void checkSurface(int result, String doing) {
		if (result == org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR)
			throw new IllegalStateException("the window's surface was lost while " + doing);
		check(result, doing);
	}

	/**
	 * Primary command buffers from the device's pool, to be reset and recorded again as often as wanted. They are freed
	 * with the pool when the device is closed.
	 */
	public VkCommandBuffer[] allocateCommandBuffers(int count) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pointer = stack.mallocPointer(count);
			check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
				.sType$Default()
				.commandPool(commandPool)
				.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
				.commandBufferCount(count), pointer), "allocating command buffers");
			VkCommandBuffer[] made = new VkCommandBuffer[count];
			for (int i = 0; i < count; i++)
				made[i] = new VkCommandBuffer(pointer.get(i), device);
			return made;
		}
	}

	/**
	 * Gives command buffers {@link #allocateCommandBuffers} handed out back to the device's pool, for a user that closes
	 * before the device does. The GPU must be done with them.
	 */
	public void freeCommandBuffers(VkCommandBuffer... buffers) {
		if (closed || buffers.length == 0)
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pointers = stack.mallocPointer(buffers.length);
			for (VkCommandBuffer buffer : buffers)
				pointers.put(buffer);
			vkFreeCommandBuffers(device, commandPool, pointers.flip());
		}
	}

	/** A semaphore OpenGL can import, to hand work between the two APIs. */
	public SharedSemaphore createSharedSemaphore(String label) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack)
				.sType$Default()
				.pNext(VkExportSemaphoreCreateInfo.calloc(stack)
					.sType$Default()
					.handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT)
					.address()), null, handle), "creating a shared semaphore, " + label);
			long semaphore = handle.get(0);
			PointerBuffer pointer = stack.mallocPointer(1);
			int exported = vkGetSemaphoreWin32HandleKHR(device, VkSemaphoreGetWin32HandleInfoKHR.calloc(stack)
				.sType$Default()
				.semaphore(semaphore)
				.handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), pointer);
			if (exported != VK_SUCCESS) {
				vkDestroySemaphore(device, semaphore, null);
				check(exported, "exporting a shared semaphore");
			}
			long exportedHandle = pointer.get(0);
			windowsHandles.add(exportedHandle);
			return new SharedSemaphore(resources.add("shared semaphore", label, 0, null, VulkanResources.Owner.CALLER, () -> {
				waitIdleUnlessClosing();
				vkDestroySemaphore(device, semaphore, null);
				// (as a shared image's: the handle is closed with it, where it was kept until the device closed; the
				// presenter makes two again at every change of window size: review VK8)
				if (windowsHandles.remove(Long.valueOf(exportedHandle)))
					closeWindowsHandle(exportedHandle);
			}), semaphore, exportedHandle);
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
					vkCmdClearDepthStencilImage(commands, target.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
						VkClearDepthStencilValue.calloc(stack).depth(red), whole);
				} else {
					VkClearColorValue colour = VkClearColorValue.calloc(stack);
					colour.float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
					vkCmdClearColorImage(commands, target.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, colour, whole);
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
		return readPixel(source, 0, 0, after);
	}

	/** As {@link #readPixel(SharedImage, SharedSemaphore)}, of the pixel at column x and row y (row 0 is Vulkan's first, the top of a picture). */
	public int readPixel(SharedImage source, int x, int y, SharedSemaphore after) {
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				transition(commands, source, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stack);
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
				region.imageSubresource().aspectMask(aspect(source)).layerCount(1);
				region.imageOffset().set(x, y, 0);
				region.imageExtent().set(1, 1, 1);
				vkCmdCopyImageToBuffer(commands, source.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.handle(), region);
				transition(commands, source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
		}, after, null);
		return readback.mapped().getInt(0);
	}

	/** The first {@code count} 32-bit values of a shared buffer as they are now. Waits for the GPU. */
	public int[] readInts(SharedBuffer source, int count) {
		long bytes = (long) count * Integer.BYTES;
		if (bytes > READBACK_BYTES || bytes > source.sizeBytes())
			throw new IllegalArgumentException("can't read " + count + " values back in one go");
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, source.handle(), readback.handle(), VkBufferCopy.calloc(1, stack).size(bytes));
			}
		}, null, null);
		int[] values = new int[count];
		readback.mapped().asIntBuffer().get(values);
		return values;
	}

	/**
	 * Runs a compute shader once with a buffer as its storage block at binding 0, and waits until it is done. The
	 * pipeline is built on the first run of a shader and reused by every later run of the same one.
	 *
	 * @param spirv  the compiled shader ({@link VulkanShaderCompiler})
	 * @param groups work groups along x
	 */
	public void runCompute(ByteBuffer spirv, Buffer storage, int groups) {
		DescriptorLayout layout = descriptorLayout(new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		ComputePipeline pipeline = computePipeline("a compute shader run once", spirv, layout, 0);
		// (a run waits for the GPU before it returns, so the one set can be written again for the next)
		DescriptorSet set = runSets.computeIfAbsent(layout, key -> createDescriptorSet("a compute shader run once", key, VulkanResources.Owner.DEVICE));
		set.writeBuffer(0, storage);
		submit(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
				vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
				vkCmdDispatch(commands, groups, 1, 1);
			}
		}, null, null);
	}

	/** The device itself, for recording commands in the rest of this package. */
	VkDevice device() {
		return device;
	}

	VkPhysicalDevice physical() {
		return physical;
	}

	VkInstance instance() {
		return instance;
	}

	/**
	 * Records commands of this package's own: into the batch being gathered, to run with it, or outside a batch in a
	 * submission of their own that is waited for. For work handed to a library that records into a command buffer (NGX).
	 */
	void record(Consumer<VkCommandBuffer> record) {
		requireOpen();
		if (batch != null)
			record.accept(batch);
		else
			submit(record, null, null);
	}

	/**
	 * Takes into the device's account an object this package made through a library rather than through the device
	 * (an NGX instance, a DLSS feature): its user closes it, and one left open when the device closes is let go of then
	 * and named as forgotten, like any other.
	 *
	 * @param release what letting it go means; run once, before the device itself is destroyed
	 */
	VulkanResources.Entry track(String kind, String label, Runnable release) {
		requireOpen();
		return resources.add(kind, label, 0, null, VulkanResources.Owner.CALLER, release);
	}

	VkQueue queue() {
		return queue;
	}

	/**
	 * Submits work on the device's queue, holding the queue's lock. Vulkan has a queue "externally synchronized": the
	 * presenting thread of frame generation (FramePacer) presents on it while the render thread submits, so every use of
	 * the queue by this device and its users goes through here, {@link #present} or {@link #waitIdle}.
	 *
	 * @return Vulkan's result
	 */
	int submit(VkSubmitInfo info, long fence) {
		synchronized (queueLock) {
			return vkQueueSubmit(queue, info, fence);
		}
	}

	/** Presents on the device's queue, holding the queue's lock (see {@link #submit}). @return Vulkan's result */
	int present(VkPresentInfoKHR info) {
		synchronized (queueLock) {
			return vkQueuePresentKHR(queue, info);
		}
	}

	/**
	 * A command pool of its own, for a thread other than the one the device is used from (a pool is externally
	 * synchronized, so the presenting thread cannot record from the device's): its command buffers are allocated now,
	 * on the device's thread, and from then on used only by that other thread. Closed after that thread has stopped and
	 * the GPU is done with them; the buffers go with it.
	 */
	public CommandPool createCommandPool(String label, int buffers) {
		requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack)
				.sType$Default()
				.flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
				.queueFamilyIndex(family), null, handle), "creating the command pool " + label);
			long pool = handle.get(0);
			PointerBuffer pointer = stack.mallocPointer(buffers);
			int allocated = vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
				.sType$Default()
				.commandPool(pool)
				.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
				.commandBufferCount(buffers), pointer);
			if (allocated != VK_SUCCESS) {
				vkDestroyCommandPool(device, pool, null);
				check(allocated, "allocating the command buffers of " + label);
			}
			VkCommandBuffer[] made = new VkCommandBuffer[buffers];
			for (int i = 0; i < buffers; i++)
				made[i] = new VkCommandBuffer(pointer.get(i), device);
			return new CommandPool(resources.add("command pool", label, 0, null, VulkanResources.Owner.CALLER, () -> vkDestroyCommandPool(device, pool, null)), made);
		}
	}

	/** Records one batch of commands, submits it, and waits until the GPU has done it. For the rest of this package. */
	void runAndWait(Consumer<VkCommandBuffer> record) {
		submit(record, null, null);
	}

	/** Waits until the GPU has finished everything submitted here, and frees what those submissions used. */
	public void waitIdle() {
		synchronized (queueLock) {
			check(vkQueueWaitIdle(queue), "waiting for the GPU");
		}
		freeSubmitted(true);
		// (nothing sent still reads the staging memory; commands gathered and not yet sent may)
		staging.idle();
	}

	/**
	 * Before letting go of something the GPU may still be using; while the device closes it is idle already. Never throws:
	 * it is called from inside letting go, and a throw there would leave the object and its memory undestroyed. When the
	 * wait fails (the device lost, or out of memory) that is logged and the caller lets go anyway, which a lost device
	 * allows; what was submitted is not freed, since the GPU may not have finished with it.
	 */
	void waitIdleUnlessClosing() {
		if (closed)
			return;
		int result;
		synchronized (queueLock) {
			result = vkQueueWaitIdle(queue);
		}
		if (result == VK_SUCCESS) {
			freeSubmitted(true);
			staging.idle();
		} else if (!waitFailureLogged) {
			waitFailureLogged = true;
			LOGGER.warn("Vulkan error {} waiting for the GPU before letting something go on {}; letting go regardless", result, name);
		}
	}

	/** Whether a failed wait before letting go has been logged for this device (once). */
	private volatile boolean waitFailureLogged;

	/**
	 * Records and submits one lot of commands.
	 *
	 * @param after  a semaphore that must be signalled before the GPU starts on them, or null
	 * @param signal a semaphore to signal when they are done; null waits here until they are
	 */
	private void submit(Consumer<VkCommandBuffer> record, SharedSemaphore after, SharedSemaphore signal) {
		requireOpen();
		VkCommandBuffer commands = beginCommands();
		record.accept(commands);
		submitCommands(commands, after, signal, signal == null, List.of());
	}

	/** A command buffer from the device's pool, begun, to be recorded into and given to {@link #submitCommands}. */
	private VkCommandBuffer beginCommands() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pointer = stack.mallocPointer(1);
			check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
				.sType$Default()
				.commandPool(commandPool)
				.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
				.commandBufferCount(1), pointer), "allocating a command buffer");
			VkCommandBuffer commands = new VkCommandBuffer(pointer.get(0), device);
			check(vkBeginCommandBuffer(commands, VkCommandBufferBeginInfo.calloc(stack)
				.sType$Default()
				.flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "beginning a command buffer");
			return commands;
		}
	}

	/**
	 * @param after  a semaphore that must be signalled before the GPU starts on the commands, or null
	 * @param signal a semaphore to signal when they are done, or null
	 * @param wait    whether to wait here until the GPU has done them
	 * @param staging the staging buffers they copy from, not to be begun again until the GPU has done them
	 */
	private void submitCommands(VkCommandBuffer commands, SharedSemaphore after, SharedSemaphore signal, boolean wait, List<Buffer> staging) {
		freeSubmitted(false);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			check(vkEndCommandBuffer(commands), "ending a command buffer");
			VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commands));
			if (after != null)
				info.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(after.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT));
			if (signal != null)
				info.pSignalSemaphores(stack.longs(signal.semaphore()));
			long fence = wait ? VK_NULL_HANDLE : spareFence(stack);
			// (freed when its fence signals, or when the device is next idle)
			submitted.add(new Submitted(commands, fence, staging));
			check(submit(info, fence), "submitting");
		}
		if (wait)
			waitIdle();
	}

	private record Submitted(VkCommandBuffer commands, long fence, List<Buffer> staging) {}

	private long spareFence(MemoryStack stack) {
		Long spare = spareFences.pollFirst();
		if (spare != null)
			return spare;
		LongBuffer handle = stack.mallocLong(1);
		check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle), "creating a submission's fence");
		return handle.get(0);
	}

	/**
	 * Frees the command buffers the GPU has done with, oldest first, and keeps their fences for later submissions.
	 *
	 * @param idle whether the queue is known to be idle, so that every one is done with
	 */
	private void freeSubmitted(boolean idle) {
		Submitted first;
		while ((first = submitted.peekFirst()) != null) {
			if (!idle && (first.fence() == VK_NULL_HANDLE || vkGetFenceStatus(device, first.fence()) != VK_SUCCESS))
				return;
			submitted.pollFirst();
			vkFreeCommandBuffers(device, commandPool, first.commands());
			if (first.fence() != VK_NULL_HANDLE) {
				vkResetFences(device, first.fence());
				spareFences.add(first.fence());
			}
		}
	}

	private void transition(VkCommandBuffer commands, Image target, int from, int to, MemoryStack stack) {
		VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
			.dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
			.oldLayout(from)
			.newLayout(to)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.image(target.handle());
		barrier.subresourceRange().aspectMask(aspect(target)).levelCount(1).layerCount(1);
		vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
	}

	private static int aspect(Image target) {
		if (!target.depth())
			return VK_IMAGE_ASPECT_COLOR_BIT;
		return VulkanFormats.hasStencil(target.format()) ? VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT : VK_IMAGE_ASPECT_DEPTH_BIT;
	}

	/**
	 * Releases the device, and with it everything made on it. What its users made should be closed by them first (and
	 * what is shared, closed on the OpenGL side); anything still open is let go of here, newest first, and named in the
	 * log, since it means a user of the device forgot it. The pipeline cache is saved to its file first.
	 */
	@Override
	public void close() {
		close(true);
	}

	/**
	 * Closes the device when its user failed part of the way through setting itself up (a shader that would not
	 * compile, say): what had been made by then is let go of as {@link #close} would, but not reported as forgotten,
	 * since the user never got as far as owning it and the failure is reported by whoever caught it.
	 */
	void closeAfterFailedSetUp() {
		close(false);
	}

	private void close(boolean reportLeaks) {
		if (closed)
			return;
		closed = true;
		LIVE.remove(this);
		if (heapsReported != null)
			try {
				heapsReported.close();
			} catch (Exception e) {
				// (taking it off a list cannot fail)
			}
		synchronized (queueLock) {
			vkDeviceWaitIdle(device);
		}
		freeSubmitted(true);
		for (long fence : spareFences)
			vkDestroyFence(device, fence, null);
		spareFences.clear();
		savePipelineCache();
		List<String> wrong = resources.closeAll();
		if (reportLeaks && !wrong.isEmpty())
			LOGGER.warn("The Vulkan device on {} was closed with {} things wrong; it let go of them itself: {}", name, wrong.size(), String.join("; ", wrong));
		vkDestroyPipelineCache(device, pipelineCache, null);
		vkDestroyCommandPool(device, commandPool, null);
		vkDestroyDevice(device, null);
		VulkanValidation.detach(instance);
		vkDestroyInstance(instance, null);
		windowsHandles.forEach(VulkanDevice::closeWindowsHandle);
	}

	/** @param extensions instance extensions beyond none, which is what every device but a presenting one has */
	private static VkInstance createInstance(List<String> wantedExtensions) {
		// the validation layer, when asked for in a dev run (VulkanValidation)
		List<String> layers = VulkanValidation.layers();
		List<String> extensions = VulkanValidation.instanceExtensions(wantedExtensions, layers);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
				.sType$Default()
				.pApplicationInfo(VkApplicationInfo.calloc(stack)
					.sType$Default()
					.pApplicationName(stack.UTF8("Aetheris"))
					.apiVersion(VK12.VK_API_VERSION_1_2));
			if (!extensions.isEmpty()) {
				PointerBuffer names = stack.mallocPointer(extensions.size());
				for (String extension : extensions)
					names.put(stack.UTF8(extension));
				info.ppEnabledExtensionNames(names.flip());
			}
			if (!layers.isEmpty()) {
				PointerBuffer names = stack.mallocPointer(layers.size());
				for (String layer : layers)
					names.put(stack.UTF8(layer));
				info.ppEnabledLayerNames(names.flip());
			}
			PointerBuffer pointer = stack.mallocPointer(1);
			int result = vkCreateInstance(info, null, pointer);
			if (result == VK_ERROR_EXTENSION_NOT_PRESENT)
				throw new IllegalStateException("the system's Vulkan does not offer the instance extensions " + String.join(", ", extensions));
			check(result, "creating the instance");
			// (the instance's functions for its extensions are found from what the create info asked for)
			VkInstance instance = new VkInstance(pointer.get(0), info);
			VulkanValidation.attach(instance, layers);
			return instance;
		}
	}

	/**
	 * The card OpenGL draws on, as Vulkan sees it, with its properties filled in: the one whose device and driver UUIDs
	 * (and LUID, where both sides give one) are OpenGL's. Every Vulkan device of the engine shares memory with OpenGL, and
	 * memory made on another card or driver cannot be imported: the picture would be black or garbage, with no error.
	 * When OpenGL's adapter is not known (no {@code GL_EXT_memory_object}, so nothing can be shared in any case) the
	 * discrete card is taken, or the first listed.
	 *
	 * @throws IllegalStateException when OpenGL's adapter is known and no Vulkan device is it (a laptop drawing on its
	 *                               integrated card, two cards, or a Vulkan driver other than OpenGL's), naming both sides
	 */
	static VkPhysicalDevice openGlPhysicalDevice(VkInstance instance, VkPhysicalDeviceProperties properties, MemoryStack stack) {
		PointerBuffer devices = physicalDevices(instance, stack);
		Gl46DeviceIdentity openGl = Gl46DeviceIdentity.forVulkanMatching();
		if (openGl == null) {
			VkPhysicalDevice chosen = firstDiscreteDevice(instance, properties, devices);
			if (!unmatchedLogged) {
				unmatchedLogged = true;
				LOGGER.warn("OpenGL does not say which graphics card it is on; Vulkan takes {}", properties.deviceNameString());
			}
			return chosen;
		}
		List<String> seen = new ArrayList<>();
		for (int i = 0; i < devices.capacity(); i++) {
			VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), instance);
			vkGetPhysicalDeviceProperties(candidate, properties);
			if (VulkanOpenGlDeviceMatch.matches(openGl, candidate, stack)) {
				if (!matchLogged) {
					matchLogged = true;
					LOGGER.info("Vulkan is on the graphics card OpenGL draws on: {} ({})", properties.deviceNameString(), openGl);
				}
				return candidate;
			}
			seen.add(properties.deviceNameString() + " (" + VulkanOpenGlDeviceMatch.describe(candidate, stack) + ")");
		}
		throw new IllegalStateException("no Vulkan device is the graphics card OpenGL draws on (" + openGl + "); Vulkan offers " + String.join(", ", seen));
	}

	/** Whether the card Vulkan matched to OpenGL's, or the warning that OpenGL's is not known, has been logged (once a session). */
	private static volatile boolean matchLogged, unmatchedLogged;

	private static PointerBuffer physicalDevices(VkInstance instance, MemoryStack stack) {
		IntBuffer count = stack.mallocInt(1);
		check(vkEnumeratePhysicalDevices(instance, count, null), "listing devices");
		if (count.get(0) == 0)
			throw new IllegalStateException("no Vulkan device");
		PointerBuffer devices = stack.mallocPointer(count.get(0));
		check(vkEnumeratePhysicalDevices(instance, count, devices), "listing devices");
		return devices;
	}

	private static VkPhysicalDevice firstDiscreteDevice(VkInstance instance, VkPhysicalDeviceProperties properties, PointerBuffer devices) {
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

	/**
	 * The memory type for a near buffer (createNearBuffer): the card's own, written by the CPU, in a heap of at least
	 * NEAR_HEAP_BYTES; -1 when there is none. Says once in the log which it is, and which memory a buffer the CPU writes
	 * would have had.
	 */
	private int nearMemoryType(int allowedTypes, MemoryStack stack) {
		int wanted = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
		VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
		vkGetPhysicalDeviceMemoryProperties(physical, memory);
		int found = -1;
		for (int i = 0; i < memory.memoryTypeCount() && found < 0; i++)
			if ((allowedTypes & (1 << i)) != 0 && (memory.memoryTypes(i).propertyFlags() & wanted) == wanted
				&& memory.memoryHeaps(memory.memoryTypes(i).heapIndex()).size() >= NEAR_HEAP_BYTES)
				found = i;
		if (!nearTold) {
			nearTold = true;
			int usual = memoryType(physical, allowedTypes, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, stack);
			LOGGER.info("Vulkan: buffers the CPU writes go to memory type {} (flags {}, heap of {} MB); the ray shader's often-read ones {}", usual,
				memory.memoryTypes(usual).propertyFlags(), memory.memoryHeaps(memory.memoryTypes(usual).heapIndex()).size() >> 20,
				found < 0 ? "too: the card offers no large heap of its own memory the CPU can write (Resizable BAR off?)"
					: "to type " + found + " (flags " + memory.memoryTypes(found).propertyFlags() + ", heap of " + (memory.memoryHeaps(memory.memoryTypes(found).heapIndex()).size() >> 20)
						+ " MB), the card's own");
		}
		return found;
	}

	private static int memoryType(VkPhysicalDevice device, int allowedTypes, int properties, MemoryStack stack) {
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
