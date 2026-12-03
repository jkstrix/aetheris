package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.EXTFullScreenExclusive.VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.vk.SwapchainState.AfterAcquire;
import com.comedymonkey.aetheris.gfx.vk.SwapchainState.Before;
import com.comedymonkey.aetheris.gfx.vk.SwapchainState.Result;

/**
 * What the presenter does with its swapchain from frame to frame: resizing, minimising, switching vertical sync, a
 * swapchain that no longer fits, one that gives no image, and a surface or device lost. Plain values; no graphics card.
 */
class SwapchainStateTest {
	private final SwapchainState state = new SwapchainState();

	private SwapchainState made(int width, int height, int mode) {
		state.made(width, height, mode);
		return state;
	}

	@Test
	void vulkansAnswersAreSortedAsTheyMatterHere() {
		assertEquals(Result.SUCCESS, SwapchainState.classify(VK_SUCCESS));
		assertEquals(Result.SUBOPTIMAL, SwapchainState.classify(VK_SUBOPTIMAL_KHR));
		assertEquals(Result.OUT_OF_DATE, SwapchainState.classify(VK_ERROR_OUT_OF_DATE_KHR));
		assertEquals(Result.NOT_READY, SwapchainState.classify(VK_TIMEOUT));
		assertEquals(Result.NOT_READY, SwapchainState.classify(VK_NOT_READY));
		assertEquals(Result.SURFACE_LOST, SwapchainState.classify(VK_ERROR_SURFACE_LOST_KHR));
		assertEquals(Result.DEVICE_LOST, SwapchainState.classify(VK_ERROR_DEVICE_LOST));
		assertEquals(Result.EXCLUSIVE_LOST, SwapchainState.classify(VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT));
		assertEquals(Result.FAILED, SwapchainState.classify(VK_ERROR_OUT_OF_DEVICE_MEMORY));
	}

	@Test
	void theFirstFrameMakesTheSwapchainAndTheNextPresentWithIt() {
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertEquals(Before.PRESENT, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
	}

	@Test
	void aResizeOrASwitchOfVerticalSyncMakesItAgain() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertEquals(Before.REMAKE, state.before(2560, 1440, VK_PRESENT_MODE_FIFO_KHR), "the window changed size");
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_IMMEDIATE_KHR), "vertical sync was switched off");
	}

	@Test
	void aWindowOfNoSizeIsNotPresentedToAndTheSwapchainIsKeptForWhenItComesBack() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertEquals(Before.SKIP, state.before(0, 0, VK_PRESENT_MODE_FIFO_KHR));
		assertEquals(Before.SKIP, state.before(1920, 0, VK_PRESENT_MODE_FIFO_KHR));
		assertEquals(Before.PRESENT, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR), "restored at the same size: nothing to make");
	}

	@Test
	void whenTheSurfaceHasNoSizeNothingIsMadeAndItIsTriedForAgain() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		state.none();
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
	}

	@Test
	void anOutOfDateSwapchainIsMadeAgainAndAskedOnceMoreThenTheFrameGoesBy() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertEquals(AfterAcquire.REMAKE_AND_RETRY, state.acquired(Result.OUT_OF_DATE, false));
		assertTrue(state.stale());
		assertEquals(AfterAcquire.SKIP, state.acquired(Result.OUT_OF_DATE, true), "out of date again straight after: not asked a third time");
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertFalse(state.stale());
		assertEquals(Before.PRESENT, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
	}

	@Test
	void aSuboptimalImageIsStillPresentedAndTheSwapchainMadeAgainAfter() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertEquals(AfterAcquire.DRAW, state.acquired(Result.SUBOPTIMAL, false));
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
	}

	@Test
	void presentingIntoAStaleSwapchainMakesItAgainBeforeTheNextFrame() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		state.presented(Result.SUCCESS);
		assertEquals(Before.PRESENT, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
		state.presented(Result.OUT_OF_DATE);
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		state.presented(Result.SUBOPTIMAL);
		assertEquals(Before.REMAKE, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR));
	}

	@Test
	void framesWithNoImageGoByUntilTooManyRunningGiveUp() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		for (int i = 1; i < SwapchainState.MOST_STALLS; i++)
			assertEquals(AfterAcquire.SKIP, state.acquired(Result.NOT_READY, false));
		assertEquals(AfterAcquire.DRAW, state.acquired(Result.SUCCESS, false), "an image after all: the count starts again");
		assertEquals(0, state.stalls());
		for (int i = 1; i < SwapchainState.MOST_STALLS; i++)
			state.acquired(Result.NOT_READY, false);
		IllegalStateException given = assertThrows(IllegalStateException.class, () -> state.acquired(Result.NOT_READY, false));
		assertTrue(given.getMessage().contains("no image for " + SwapchainState.MOST_STALLS + " frames"), given.getMessage());
	}

	@Test
	void aLostSurfaceOrDeviceOrAnyOtherErrorEndsPresentingWithItsReason() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertTrue(assertThrows(IllegalStateException.class, () -> state.acquired(Result.SURFACE_LOST, false)).getMessage().contains("surface was lost"));
		assertTrue(assertThrows(IllegalStateException.class, () -> state.acquired(Result.DEVICE_LOST, false)).getMessage().contains("device was lost"));
		assertTrue(assertThrows(IllegalStateException.class, () -> state.presented(Result.FAILED)).getMessage().contains("presenting"));
		assertTrue(assertThrows(IllegalStateException.class, () -> state.presented(Result.DEVICE_LOST)).getMessage().contains("device was lost"));
	}

	@Test
	void exclusiveFullScreenLostIsNoFailureTheFrameGoesByAndThePresenterIsTold() {
		made(1920, 1080, VK_PRESENT_MODE_FIFO_KHR);
		assertFalse(state.takeExclusiveLost());
		assertEquals(AfterAcquire.SKIP, state.acquired(Result.EXCLUSIVE_LOST, false), "no image: nothing to draw into, and not made again");
		assertEquals(0, state.stalls(), "not a stall");
		assertTrue(state.takeExclusiveLost());
		assertFalse(state.takeExclusiveLost(), "told once");
		assertEquals(AfterAcquire.SKIP, state.acquired(Result.EXCLUSIVE_LOST, true), "nor on the presenting thread, which asks as a second asking");
		state.takeExclusiveLost();
		state.presented(Result.EXCLUSIVE_LOST);
		assertTrue(state.takeExclusiveLost());
		assertEquals(Before.PRESENT, state.before(1920, 1080, VK_PRESENT_MODE_FIFO_KHR), "the swapchain still fits: it is kept");
	}
}
