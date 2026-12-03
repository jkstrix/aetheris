package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRGetSurfaceCapabilities2.vkGetPhysicalDeviceSurfaceCapabilities2KHR;
import static org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkCreateSwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkDestroySwapchainKHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkGetSwapchainImagesKHR;
import static org.lwjgl.vulkan.KHRWin32Surface.vkCreateWin32SurfaceKHR;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.vulkan.EXTFullScreenExclusive;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceSurfaceInfo2KHR;
import org.lwjgl.vulkan.VkSurfaceCapabilities2KHR;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesFullScreenExclusiveEXT;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFullScreenExclusiveInfoEXT;
import org.lwjgl.vulkan.VkSurfaceFullScreenExclusiveWin32InfoEXT;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;

/**
 * Presenting on a device made for it ({@link VulkanDevice.Extensions#PRESENTATION}): surfaces on windows of Windows,
 * what a surface offers, and swapchains on them, for {@link VulkanPresenter}. They are the device's objects like any
 * other, closed by their caller and let go of with the device if forgotten.
 */
final class VulkanPresentation {
	/** How a swapchain treats exclusive full screen (VK_EXT_full_screen_exclusive). */
	enum Exclusive {
		/**
		 * Refused, where the device can say so ({@link VulkanDevice#refusesExclusive}): while the game is not full screen.
		 * Left to the driver, the game's window maximised was taken into exclusive full screen, its frame and the taskbar
		 * gone until the Windows key brought them back.
		 */
		REFUSED,
		/** Left to the driver, nothing said: while the game is full screen and the presenter is not to control it. */
		DRIVER,
		/**
		 * Held only when the presenter asks for it and until it lets go (vkAcquireFullScreenExclusiveModeEXT and
		 * vkReleaseFullScreenExclusiveModeEXT): while the game is full screen, where the surface offers it
		 * ({@link #exclusiveOffered}). See ExclusiveMode.
		 */
		APPLICATION
	}

	private final VulkanDevice device;

	VulkanPresentation(VulkanDevice device) {
		this.device = device;
	}

	/**
	 * A surface on a window of Windows, for its caller to close after the swapchains made on it. The window must outlive
	 * it, and must not be one another graphics API presents to: Vulkan refuses a swapchain on a window "already
	 * associated with a non-Vulkan graphics API surface" (vkCreateSwapchainKHR).
	 *
	 * @param hwnd the window's handle
	 */
	public Surface createWin32Surface(String label, long hwnd) {
		device.requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateWin32SurfaceKHR(device.instance(), VkWin32SurfaceCreateInfoKHR.calloc(stack)
				.sType$Default()
				.hinstance(WinBase.GetModuleHandle((CharSequence) null))
				.hwnd(hwnd), null, handle), "making a surface on a window, " + label);
			long surface = handle.get(0);
			return new Surface(device, device.track("surface", label, () -> vkDestroySurfaceKHR(device.instance(), surface, null)), surface);
		}
	}

	/** Whether this device's queue can present to the surface. */
	public boolean canPresentTo(Surface surface) {
		device.requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer supported = stack.mallocInt(1);
			check(vkGetPhysicalDeviceSurfaceSupportKHR(device.physical(), device.family(), surface.handle(), supported), "asking whether the queue can present to the surface");
			return supported.get(0) != 0;
		}
	}

	/** What the surface offers now: its size, formats, present modes, numbers of images and uses. */
	public SwapchainChoice.Offer surfaceOffer(Surface surface) {
		device.requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long handle = surface.handle();
			VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.malloc(stack);
			checkSurface(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.physical(), handle, capabilities), "asking what the surface can do");
			IntBuffer count = stack.mallocInt(1);
			checkSurface(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), handle, count, null), "listing the surface's formats");
			VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
			checkSurface(vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), handle, count, formats), "listing the surface's formats");
			List<SwapchainChoice.SurfaceFormat> offered = new ArrayList<>();
			for (int i = 0; i < count.get(0); i++)
				offered.add(new SwapchainChoice.SurfaceFormat(formats.get(i).format(), formats.get(i).colorSpace()));
			checkSurface(vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), handle, count, null), "listing the surface's present modes");
			IntBuffer modes = stack.mallocInt(count.get(0));
			checkSurface(vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), handle, count, modes), "listing the surface's present modes");
			int[] presentModes = new int[count.get(0)];
			modes.get(0, presentModes);
			return new SwapchainChoice.Offer(List.copyOf(offered), presentModes, capabilities.minImageCount(), capabilities.maxImageCount(),
				capabilities.currentExtent().width(), capabilities.currentExtent().height(), capabilities.minImageExtent().width(), capabilities.minImageExtent().height(),
				capabilities.maxImageExtent().width(), capabilities.maxImageExtent().height(), capabilities.supportedUsageFlags(), capabilities.supportedCompositeAlpha(),
				capabilities.currentTransform());
		}
	}

	/**
	 * Whether a swapchain on the surface can be made to hold exclusive full screen on a monitor when asked
	 * ({@link Exclusive#APPLICATION}): the device has VK_EXT_full_screen_exclusive, and the surface says so
	 * (VkSurfaceCapabilitiesFullScreenExclusiveEXT, asked with the monitor, as Vulkan requires on Windows). False when
	 * asking fails.
	 *
	 * @param monitor the Windows handle of the monitor the game's window is on
	 */
	public boolean exclusiveOffered(Surface surface, long monitor) {
		device.requirePresentation();
		if (!device.refusesExclusive() || monitor == 0)
			return false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkSurfaceFullScreenExclusiveWin32InfoEXT onMonitor = VkSurfaceFullScreenExclusiveWin32InfoEXT.calloc(stack).sType$Default().hmonitor(monitor);
			VkPhysicalDeviceSurfaceInfo2KHR asked = VkPhysicalDeviceSurfaceInfo2KHR.calloc(stack).sType$Default().pNext(onMonitor.address()).surface(surface.handle());
			VkSurfaceCapabilitiesFullScreenExclusiveEXT exclusive = VkSurfaceCapabilitiesFullScreenExclusiveEXT.calloc(stack).sType$Default();
			VkSurfaceCapabilities2KHR capabilities = VkSurfaceCapabilities2KHR.calloc(stack).sType$Default().pNext(exclusive.address());
			return vkGetPhysicalDeviceSurfaceCapabilities2KHR(device.physical(), asked, capabilities) == VK_SUCCESS && exclusive.fullScreenExclusiveSupported();
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Whether images of a format, laid out optimally, can be blitted to. */
	public boolean canBlitTo(int format) {
		device.requireOpen();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties properties = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(device.physical(), format, properties);
			return (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
		}
	}

	/**
	 * A swapchain on a surface, for its caller to close once the GPU and the presentation engine are done with it. Its
	 * images are made to be copied and blitted into, and to be shown whole, opaque or as the surface allows.
	 *
	 * @param imageCount the least number of images asked for (the swapchain may have more)
	 * @param old        the swapchain it replaces, which is retired by this whether or not it succeeds (and is still its
	 *                   caller's to close), or null; exclusive full screen it holds passes to the new one
	 * @param exclusive  how it treats exclusive full screen
	 * @param monitor    with {@link Exclusive#APPLICATION}, the Windows handle of the monitor the game's window is on
	 */
	public Swapchain createSwapchain(String label, Surface surface, SwapchainChoice.SurfaceFormat format, int width, int height, int imageCount, int presentMode,
		int compositeAlpha, int transform, Swapchain old, Exclusive exclusive, long monitor) {
		device.requirePresentation();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			// Exclusive full screen refused, where the device can say so (VulkanDevice.refusesExclusive), while the game is not
			// full screen: left to the driver, the game's window maximised was taken into exclusive full screen, its frame and
			// the taskbar gone until the Windows key brought them back. While the game is full screen, refused, the Vulkan
			// window could not take OpenGL's exclusive full screen over, so the screen kept OpenGL's last picture (the owner:
			// frozen after switching the engine off and on, and on the loading screen, until switching away and back; never
			// in a window); so then it is held when the presenter asks for it (application-controlled, which on Windows
			// must name the monitor), or, with that switched off or not offered, left to the driver as before.
			long chained = 0L;
			if (exclusive == Exclusive.REFUSED && device.refusesExclusive()) {
				chained = VkSurfaceFullScreenExclusiveInfoEXT.calloc(stack)
					.sType$Default()
					.fullScreenExclusive(EXTFullScreenExclusive.VK_FULL_SCREEN_EXCLUSIVE_DISALLOWED_EXT)
					.address();
			} else if (exclusive == Exclusive.APPLICATION) {
				if (!device.refusesExclusive() || monitor == 0)
					throw new IllegalArgumentException("exclusive full screen held when asked needs VK_EXT_full_screen_exclusive and a monitor");
				VkSurfaceFullScreenExclusiveWin32InfoEXT onMonitor = VkSurfaceFullScreenExclusiveWin32InfoEXT.calloc(stack).sType$Default().hmonitor(monitor);
				chained = VkSurfaceFullScreenExclusiveInfoEXT.calloc(stack)
					.sType$Default()
					.pNext(onMonitor.address())
					.fullScreenExclusive(EXTFullScreenExclusive.VK_FULL_SCREEN_EXCLUSIVE_APPLICATION_CONTROLLED_EXT)
					.address();
			}
			check(vkCreateSwapchainKHR(device.device(), VkSwapchainCreateInfoKHR.calloc(stack)
				.sType$Default()
				.pNext(chained)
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
				check(vkGetSwapchainImagesKHR(device.device(), swapchain, count, null), "listing the swapchain's images");
				LongBuffer listed = stack.mallocLong(count.get(0));
				check(vkGetSwapchainImagesKHR(device.device(), swapchain, count, listed), "listing the swapchain's images");
				long[] images = new long[count.get(0)];
				listed.get(0, images);
				return new Swapchain(device, device.track("swapchain", label, () -> vkDestroySwapchainKHR(device.device(), swapchain, null)), swapchain,
					images, format.format(), width, height, presentMode);
			} catch (RuntimeException | Error e) {
				vkDestroySwapchainKHR(device.device(), swapchain, null);
				throw e;
			}
		}
	}

	/**
	 * Asks for exclusive full screen for a swapchain made {@link Exclusive#APPLICATION} that does not hold it. Call on the
	 * thread that made the window, with nothing else using the swapchain: Windows may send the window messages, and the
	 * swapchain is externally synchronised.
	 *
	 * @return Vulkan's result: VK_SUCCESS when held, else why not (VK_ERROR_INITIALIZATION_FAILED when it cannot be had now)
	 */
	public int acquireExclusive(Swapchain swapchain) {
		device.requirePresentation();
		return EXTFullScreenExclusive.vkAcquireFullScreenExclusiveModeEXT(device.device(), swapchain.handle());
	}

	/**
	 * Lets go of exclusive full screen held by a swapchain made {@link Exclusive#APPLICATION}, on the same terms as
	 * {@link #acquireExclusive}.
	 *
	 * @return Vulkan's result
	 */
	public int releaseExclusive(Swapchain swapchain) {
		device.requirePresentation();
		return EXTFullScreenExclusive.vkReleaseFullScreenExclusiveModeEXT(device.device(), swapchain.handle());
	}

	/** As check, saying plainly when the surface has gone. */
	private static void checkSurface(int result, String doing) {
		if (result == org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR)
			throw new IllegalStateException("the window's surface was lost while " + doing);
		check(result, doing);
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}
}
