package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_RELAXED_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_A2R10G10B10_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_A8B8G8R8_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_SRGB;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

/**
 * How a swapchain for the finished picture is made, chosen from what a surface offers: its format, present mode,
 * number of images, size and the way its alpha is treated. Nothing here calls Vulkan; it works on the plain values a
 * surface reports, so it is tested without a graphics card.
 */
public final class SwapchainChoice {
	/** What Vulkan reports as a surface's current extent when the swapchain's size decides the surface's (0xFFFFFFFF). */
	static final int EXTENT_FROM_SWAPCHAIN = -1;

	/**
	 * The formats the game's picture can be blitted to without its values changing, best first. The picture is 8-bit
	 * colour already encoded for the screen, so a format that encodes again on writing (the _SRGB ones) would brighten
	 * it, and a 10-bit or floating-point format would show the same colours at more cost.
	 */
	static final int[] PLAIN_FORMATS = {VK_FORMAT_B8G8R8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_A8B8G8R8_UNORM_PACK32};

	private SwapchainChoice() {}

	/** One format a surface offers: a Vulkan format and the colour space its values are in. */
	public record SurfaceFormat(int format, int colourSpace) {}

	/**
	 * What a surface offers, as Vulkan reports it (VkSurfaceCapabilitiesKHR, the surface's formats and present modes).
	 *
	 * @param maxImages 0 when there is no limit
	 */
	public record Offer(List<SurfaceFormat> formats, int[] presentModes, int minImages, int maxImages, int currentWidth, int currentHeight, int minWidth,
		int minHeight, int maxWidth, int maxHeight, int supportedUsage, int supportedCompositeAlpha, int currentTransform) {}

	/**
	 * The format to make the swapchain's images in: the first of {@link #PLAIN_FORMATS} that the surface offers in the
	 * ordinary sRGB colour space and that can be blitted to. A surface whose one format is "undefined" lets the
	 * swapchain choose any (an old form of the report), and then the first plain format that can be blitted to is taken.
	 *
	 * @param canBlitTo whether the card can blit into images of a format
	 * @return null when nothing offered will do
	 */
	public static SurfaceFormat surfaceFormat(List<SurfaceFormat> offered, IntPredicate canBlitTo) {
		if (offered.size() == 1 && offered.get(0).format() == VK_FORMAT_UNDEFINED) {
			for (int format : PLAIN_FORMATS)
				if (canBlitTo.test(format))
					return new SurfaceFormat(format, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR);
			return null;
		}
		for (int format : PLAIN_FORMATS)
			for (SurfaceFormat each : offered)
				if (each.format() == format && each.colourSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR && canBlitTo.test(format))
					return each;
		return null;
	}

	/**
	 * The present mode for the game's vertical sync setting. With it on, the picture waits for the screen's refresh and
	 * never tears: first-in first-out, which every surface offers. With it off, the picture is shown at once, as the
	 * game's own swap interval of 0 does: immediate if offered, else mailbox (shown at the next refresh, never
	 * waited for), else first-in first-out.
	 */
	public static int presentMode(int[] offered, boolean vsync) {
		if (!vsync) {
			if (contains(offered, VK_PRESENT_MODE_IMMEDIATE_KHR))
				return VK_PRESENT_MODE_IMMEDIATE_KHR;
			if (contains(offered, VK_PRESENT_MODE_MAILBOX_KHR))
				return VK_PRESENT_MODE_MAILBOX_KHR;
		}
		return VK_PRESENT_MODE_FIFO_KHR;
	}

	/** One more image than the least the surface needs, so a frame can be drawn while another waits; held to the most it allows. */
	public static int imageCount(int minImages, int maxImages) {
		int wanted = Math.max(1, minImages) + 1;
		return maxImages > 0 ? Math.min(wanted, maxImages) : wanted;
	}

	/**
	 * Alpha ignored, the picture taken as opaque, when the surface allows it; otherwise the lowest way it allows. Either
	 * shows the picture as it is: the game's own window ignores alpha the same way, and the blit carries whatever alpha
	 * the game left in its target.
	 *
	 * @return 0 when the surface reports no way at all
	 */
	public static int compositeAlpha(int supported) {
		if ((supported & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR) != 0)
			return VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
		return Integer.lowestOneBit(supported);
	}

	/**
	 * The swapchain's width and height: the surface's own size where it reports one (on Windows it always does: the
	 * window's size, which is (0, 0) when minimised), otherwise the window's size held to what the surface allows.
	 *
	 * @return width and height; either is 0 when no swapchain can be made now
	 */
	public static int[] extent(Offer offer, int windowWidth, int windowHeight) {
		if (offer.currentWidth() != EXTENT_FROM_SWAPCHAIN)
			return new int[] {offer.currentWidth(), offer.currentHeight()};
		return new int[] {Math.clamp(windowWidth, offer.minWidth(), offer.maxWidth()), Math.clamp(windowHeight, offer.minHeight(), offer.maxHeight())};
	}

	private static boolean contains(int[] values, int wanted) {
		for (int value : values)
			if (value == wanted)
				return true;
		return false;
	}

	/** A present mode's name, for the log. */
	public static String modeName(int mode) {
		return switch (mode) {
			case VK_PRESENT_MODE_IMMEDIATE_KHR -> "immediate";
			case VK_PRESENT_MODE_MAILBOX_KHR -> "mailbox";
			case VK_PRESENT_MODE_FIFO_KHR -> "fifo";
			case VK_PRESENT_MODE_FIFO_RELAXED_KHR -> "fifo relaxed";
			default -> "mode " + mode;
		};
	}

	/** A format's name for the formats a surface is likely to offer, its number otherwise; for the log. */
	public static String formatName(int format) {
		return switch (format) {
			case VK_FORMAT_B8G8R8A8_UNORM -> "B8G8R8A8_UNORM";
			case VK_FORMAT_B8G8R8A8_SRGB -> "B8G8R8A8_SRGB";
			case VK_FORMAT_R8G8B8A8_UNORM -> "R8G8B8A8_UNORM";
			case VK_FORMAT_R8G8B8A8_SRGB -> "R8G8B8A8_SRGB";
			case VK_FORMAT_A8B8G8R8_UNORM_PACK32 -> "A8B8G8R8_UNORM";
			case VK_FORMAT_A2B10G10R10_UNORM_PACK32 -> "A2B10G10R10_UNORM";
			case VK_FORMAT_A2R10G10B10_UNORM_PACK32 -> "A2R10G10B10_UNORM";
			case VK_FORMAT_R16G16B16A16_SFLOAT -> "R16G16B16A16_SFLOAT";
			case VK_FORMAT_UNDEFINED -> "any";
			default -> "format " + format;
		};
	}

	/** Everything a surface offers, as one line for the log. */
	public static String describe(Offer offer) {
		List<String> formats = new ArrayList<>();
		for (SurfaceFormat format : offer.formats())
			formats.add(formatName(format.format()) + (format.colourSpace() == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR ? "" : " in colour space " + format.colourSpace()));
		List<String> modes = new ArrayList<>();
		for (int mode : offer.presentModes())
			modes.add(modeName(mode));
		return "formats " + String.join(", ", formats) + "; present modes " + String.join(", ", modes) + "; " + offer.minImages() + " to "
			+ (offer.maxImages() == 0 ? "any number of" : String.valueOf(offer.maxImages())) + " images; size now " + offer.currentWidth() + "x" + offer.currentHeight();
	}
}
