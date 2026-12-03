package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.EXTFullScreenExclusive.VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;

/**
 * What the presenter does with its swapchain from one frame to the next, decided on plain values: whether the
 * swapchain must be made again before a frame (the window changed size, vertical sync was switched, Vulkan said it no
 * longer fits), what to do with the answer of acquiring an image and of presenting one, and when to give up. Nothing
 * here calls Vulkan, so it is tested without a graphics card. Not thread-safe.
 */
final class SwapchainState {
	/** How many frames running may go by without an image from the swapchain before presenting is given up. */
	static final int MOST_STALLS = 20;

	/** A Vulkan result of acquiring or presenting, as far as it matters here. */
	enum Result {
		SUCCESS,
		/** It worked, but the swapchain no longer matches the surface exactly: made again before the next frame. */
		SUBOPTIMAL,
		/** The swapchain no longer fits the surface (the window changed size): it must be made again. */
		OUT_OF_DATE,
		/** No image was free within the time allowed. */
		NOT_READY,
		/**
		 * The swapchain, made to hold exclusive full screen when the presenter asks for it, does not hold it now (lost to
		 * another window, or the game's window lost the focus): not a failure. Nothing is presented through it until it is
		 * acquired again, and OpenGL presents meanwhile (ExclusiveMode).
		 */
		EXCLUSIVE_LOST,
		SURFACE_LOST,
		DEVICE_LOST,
		/** Anything else: an error with no remedy here. */
		FAILED
	}

	/** What to do before a frame is handed over. */
	enum Before {
		/** Hand it over and present it with the swapchain there is. */
		PRESENT,
		/** Make the swapchain (and if need be the shared image) again first. */
		REMAKE,
		/** Present nothing this frame: there is no window to present to (minimised, or of no size). */
		SKIP
	}

	/** What to do once an image was asked for. */
	enum AfterAcquire {
		/** Copy the frame into the image acquired and present it. */
		DRAW,
		/** Make the swapchain again and ask once more. */
		REMAKE_AND_RETRY,
		/** Present nothing this frame (the frame handed over is let go of). */
		SKIP
	}

	private boolean made, stale;
	private int width, height, mode;
	private int stalls;
	/** Set when acquiring or presenting said exclusive full screen was lost, until the presenter takes it. */
	private boolean exclusiveLost;

	static Result classify(int code) {
		return switch (code) {
			case VK_SUCCESS -> Result.SUCCESS;
			case VK_SUBOPTIMAL_KHR -> Result.SUBOPTIMAL;
			case VK_ERROR_OUT_OF_DATE_KHR -> Result.OUT_OF_DATE;
			case VK_TIMEOUT, VK_NOT_READY -> Result.NOT_READY;
			case VK_ERROR_SURFACE_LOST_KHR -> Result.SURFACE_LOST;
			case VK_ERROR_DEVICE_LOST -> Result.DEVICE_LOST;
			case VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT -> Result.EXCLUSIVE_LOST;
			default -> Result.FAILED;
		};
	}

	/**
	 * @param windowWidth  the game window's width in pixels; 0 when it has none
	 * @param wantedMode   the present mode the game's settings ask for now
	 */
	Before before(int windowWidth, int windowHeight, int wantedMode) {
		if (windowWidth <= 0 || windowHeight <= 0)
			return Before.SKIP;
		if (!made || stale || windowWidth != width || windowHeight != height || wantedMode != mode)
			return Before.REMAKE;
		return Before.PRESENT;
	}

	/** A swapchain was made for a window of this size, in this present mode. */
	void made(int windowWidth, int windowHeight, int presentMode) {
		made = true;
		stale = false;
		width = windowWidth;
		height = windowHeight;
		mode = presentMode;
	}

	/** No swapchain could be made (the surface has no size at the moment); one is tried for again next frame. */
	void none() {
		made = false;
	}

	/**
	 * @param retried whether this was the second asking of the frame, after the swapchain was made again
	 * @throws IllegalStateException saying why presenting cannot go on
	 */
	AfterAcquire acquired(Result result, boolean retried) {
		switch (result) {
			case SUCCESS -> {
				stalls = 0;
				return AfterAcquire.DRAW;
			}
			case SUBOPTIMAL -> {
				// (the image is acquired and must be presented; the swapchain is made again after)
				stalls = 0;
				stale = true;
				return AfterAcquire.DRAW;
			}
			case OUT_OF_DATE -> {
				stale = true;
				return retried ? AfterAcquire.SKIP : AfterAcquire.REMAKE_AND_RETRY;
			}
			case NOT_READY -> {
				if (++stalls >= MOST_STALLS)
					throw new IllegalStateException("the swapchain gave no image for " + stalls + " frames running");
				return AfterAcquire.SKIP;
			}
			case EXCLUSIVE_LOST -> {
				// (no image was acquired; the presenter lets OpenGL present until exclusive full screen is held again)
				exclusiveLost = true;
				return AfterAcquire.SKIP;
			}
			default -> throw failure(result, "acquiring an image");
		}
	}

	/** @throws IllegalStateException saying why presenting cannot go on */
	void presented(Result result) {
		switch (result) {
			case SUCCESS -> {}
			// (the image was handed to the presentation engine either way; the swapchain is made again before the next)
			case SUBOPTIMAL, OUT_OF_DATE -> stale = true;
			// (the present was refused, the image given back and its semaphore waited on all the same, as for out of date)
			case EXCLUSIVE_LOST -> exclusiveLost = true;
			default -> throw failure(result, "presenting");
		}
	}

	/** Whether exclusive full screen was said to be lost since this was last asked; asking forgets it. */
	boolean takeExclusiveLost() {
		boolean lost = exclusiveLost;
		exclusiveLost = false;
		return lost;
	}

	private static IllegalStateException failure(Result result, String doing) {
		return new IllegalStateException(switch (result) {
			case SURFACE_LOST -> "the window's surface was lost while " + doing;
			case DEVICE_LOST -> "the Vulkan device was lost while " + doing;
			default -> "Vulkan failed while " + doing + " (" + result + ")";
		});
	}

	boolean stale() {
		return stale;
	}

	int stalls() {
		return stalls;
	}
}
