package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_RELAXED_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.vk.SwapchainChoice.Offer;
import com.comedymonkey.aetheris.gfx.vk.SwapchainChoice.SurfaceFormat;

/** How a swapchain is made from what a surface offers, on plain values as Vulkan reports them; no graphics card. */
class SwapchainChoiceTest {
	/** An HDR colour space (VK_COLOR_SPACE_HDR10_ST2084_EXT), in which the same numbers mean other colours. */
	private static final int HDR10 = 1000104008;

	private static SurfaceFormat srgb(int format) {
		return new SurfaceFormat(format, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
	}

	@Test
	void theFirstPlainFormatOfferedIsTakenAndEncodingFormatsAreNot() {
		// what an NVIDIA card typically offers a window of Windows: the encoding form first
		List<SurfaceFormat> offered = List.of(srgb(VK_FORMAT_B8G8R8A8_SRGB), srgb(VK_FORMAT_A2B10G10R10_UNORM_PACK32), srgb(VK_FORMAT_R8G8B8A8_UNORM),
			srgb(VK_FORMAT_B8G8R8A8_UNORM));
		assertEquals(srgb(VK_FORMAT_B8G8R8A8_UNORM), SwapchainChoice.surfaceFormat(offered, format -> true));
		assertEquals(srgb(VK_FORMAT_R8G8B8A8_UNORM), SwapchainChoice.surfaceFormat(List.of(srgb(VK_FORMAT_B8G8R8A8_SRGB), srgb(VK_FORMAT_R8G8B8A8_UNORM)), format -> true));
		assertNull(SwapchainChoice.surfaceFormat(List.of(srgb(VK_FORMAT_B8G8R8A8_SRGB), srgb(VK_FORMAT_A2B10G10R10_UNORM_PACK32)), format -> true),
			"a format that would encode the picture again, or one of another depth, is not taken");
	}

	@Test
	void aFormatThatCannotBeBlittedToOrIsInAnotherColourSpaceIsPassedOver() {
		List<SurfaceFormat> offered = List.of(srgb(VK_FORMAT_B8G8R8A8_UNORM), srgb(VK_FORMAT_R8G8B8A8_UNORM));
		assertEquals(srgb(VK_FORMAT_R8G8B8A8_UNORM), SwapchainChoice.surfaceFormat(offered, format -> format != VK_FORMAT_B8G8R8A8_UNORM));
		assertNull(SwapchainChoice.surfaceFormat(offered, format -> false));
		assertNull(SwapchainChoice.surfaceFormat(List.of(new SurfaceFormat(VK_FORMAT_B8G8R8A8_UNORM, HDR10)), format -> true));
	}

	@Test
	void anUndefinedFormatLetsTheSwapchainChoose() {
		assertEquals(srgb(VK_FORMAT_B8G8R8A8_UNORM), SwapchainChoice.surfaceFormat(List.of(srgb(VK_FORMAT_UNDEFINED)), format -> true));
		assertNull(SwapchainChoice.surfaceFormat(List.of(), format -> true), "a surface that offers nothing gives nothing");
	}

	@Test
	void verticalSyncWaitsForTheScreenAndOffShowsAtOnce() {
		int[] all = {VK_PRESENT_MODE_FIFO_KHR, VK_PRESENT_MODE_FIFO_RELAXED_KHR, VK_PRESENT_MODE_MAILBOX_KHR, VK_PRESENT_MODE_IMMEDIATE_KHR};
		assertEquals(VK_PRESENT_MODE_FIFO_KHR, SwapchainChoice.presentMode(all, true));
		assertEquals(VK_PRESENT_MODE_IMMEDIATE_KHR, SwapchainChoice.presentMode(all, false));
		assertEquals(VK_PRESENT_MODE_MAILBOX_KHR, SwapchainChoice.presentMode(new int[] {VK_PRESENT_MODE_FIFO_KHR, VK_PRESENT_MODE_MAILBOX_KHR}, false));
		assertEquals(VK_PRESENT_MODE_FIFO_KHR, SwapchainChoice.presentMode(new int[] {VK_PRESENT_MODE_FIFO_KHR, VK_PRESENT_MODE_FIFO_RELAXED_KHR}, false),
			"first-in first-out, which every surface offers, when nothing faster is");
		assertEquals(VK_PRESENT_MODE_FIFO_KHR, SwapchainChoice.presentMode(new int[0], true));
	}

	@Test
	void oneImageMoreThanTheLeastHeldToTheMost() {
		assertEquals(3, SwapchainChoice.imageCount(2, 8));
		assertEquals(3, SwapchainChoice.imageCount(2, 3));
		assertEquals(2, SwapchainChoice.imageCount(2, 2));
		assertEquals(5, SwapchainChoice.imageCount(4, 0), "no limit");
		assertEquals(2, SwapchainChoice.imageCount(0, 0), "at least one is always asked for");
	}

	@Test
	void opaqueWhenAllowedElseTheLowestWayOffered() {
		assertEquals(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, SwapchainChoice.compositeAlpha(VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR | VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR));
		assertEquals(VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR, SwapchainChoice.compositeAlpha(VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR | VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR));
		assertEquals(0, SwapchainChoice.compositeAlpha(0));
	}

	private static Offer offer(int currentWidth, int currentHeight) {
		return new Offer(List.of(), new int[] {VK_PRESENT_MODE_FIFO_KHR}, 2, 8, currentWidth, currentHeight, 1, 1, 4096, 4096, 0, VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, 1);
	}

	@Test
	void theSurfacesOwnSizeWinsAndAMinimisedWindowHasNone() {
		assertArrayEquals(new int[] {3840, 2160}, SwapchainChoice.extent(offer(3840, 2160), 1920, 1080), "Windows reports the window's size, which is what is used");
		assertArrayEquals(new int[] {0, 0}, SwapchainChoice.extent(offer(0, 0), 1920, 1080), "a minimised window: no swapchain can be made");
	}

	@Test
	void withoutASizeOfItsOwnTheWindowsIsHeldToWhatTheSurfaceAllows() {
		assertArrayEquals(new int[] {1920, 1080}, SwapchainChoice.extent(offer(SwapchainChoice.EXTENT_FROM_SWAPCHAIN, SwapchainChoice.EXTENT_FROM_SWAPCHAIN), 1920, 1080));
		assertArrayEquals(new int[] {4096, 1}, SwapchainChoice.extent(offer(SwapchainChoice.EXTENT_FROM_SWAPCHAIN, SwapchainChoice.EXTENT_FROM_SWAPCHAIN), 5000, 0));
	}

	@Test
	void namesForTheLog() {
		assertEquals("B8G8R8A8_UNORM", SwapchainChoice.formatName(VK_FORMAT_B8G8R8A8_UNORM));
		assertEquals("format 12345", SwapchainChoice.formatName(12345));
		assertEquals("mailbox", SwapchainChoice.modeName(VK_PRESENT_MODE_MAILBOX_KHR));
		assertEquals("formats B8G8R8A8_UNORM, B8G8R8A8_UNORM in colour space " + HDR10 + "; present modes fifo; 2 to 8 images; size now 800x600",
			SwapchainChoice.describe(new Offer(List.of(srgb(VK_FORMAT_B8G8R8A8_UNORM), new SurfaceFormat(VK_FORMAT_B8G8R8A8_UNORM, HDR10)), new int[] {VK_PRESENT_MODE_FIFO_KHR},
				2, 8, 800, 600, 1, 1, 4096, 4096, 0, 1, 1)));
	}
}
