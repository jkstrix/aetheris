package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_ERROR_INITIALIZATION_FAILED;
import static org.lwjgl.vulkan.VK10.VK_ERROR_OUT_OF_HOST_MEMORY;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.vk.ExclusiveMode.Step;

/**
 * Exclusive full screen held by the presenter's swapchain while the game is full screen: acquired as the swapchain is
 * made, OpenGL presenting whenever it is not held, let go of on leaving full screen and on losing the focus, and tried
 * for again. Plain values; no graphics card.
 */
class ExclusiveModeTest {
	private static final long SECOND = 1_000_000_000L;
	private final ExclusiveMode mode = new ExclusiveMode();

	/** The game full screen with the focus, its swapchain made application-controlled and exclusive full screen granted. */
	private void held() {
		assertEquals(Step.NONE, mode.screen(true, true));
		mode.made(true);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(0));
		mode.acquired();
		assertTrue(mode.held());
	}

	@Test
	void inAWindowNothingIsAskedAndVulkanPresentsAsBefore() {
		assertEquals(Step.NONE, mode.screen(false, true));
		mode.made(false);
		assertEquals(Step.NONE, mode.beforeFrame(0));
		assertTrue(mode.vulkanPresents());
		assertFalse(mode.controlled());
	}

	@Test
	void fullScreenWithoutApplicationControlLeavesItToTheDriverAsBefore() {
		// (the switch off, or the surface not offering it: the swapchain is made with nothing said)
		mode.screen(true, true);
		mode.made(false);
		assertEquals(Step.NONE, mode.beforeFrame(0));
		assertTrue(mode.vulkanPresents());
	}

	@Test
	void itIsAskedForAsSoonAsTheSwapchainIsMadeAndVulkanPresentsOnlyOnceHeld() {
		mode.screen(true, true);
		mode.made(true);
		assertFalse(mode.vulkanPresents(), "not held yet: OpenGL presents");
		assertEquals(Step.ACQUIRE, mode.beforeFrame(0));
		mode.acquired();
		assertTrue(mode.vulkanPresents());
		assertEquals(Step.NONE, mode.beforeFrame(1), "held: not asked again");
		assertEquals(Step.NONE, mode.screen(true, true));
	}

	@Test
	void aHoldPassesToASwapchainMadeAgainForANewSize() {
		held();
		mode.made(true);
		assertTrue(mode.held(), "Vulkan passes it from the retired swapchain to the new one");
		assertEquals(Step.NONE, mode.beforeFrame(2), "so it is not asked for again, which Vulkan forbids while held");
	}

	@Test
	void leavingFullScreenLetsGoOfItFirstThenTheSwapchainIsMadeToRefuseIt() {
		held();
		assertEquals(Step.RELEASE, mode.screen(false, true), "in the frame the game's setting turns off, before anything else");
		mode.released();
		assertFalse(mode.vulkanPresents(), "the swapchain is still application-controlled until it is made again, in the same frame");
		assertEquals(Step.NONE, mode.screen(false, true), "nothing held is let go of twice");
		mode.made(false);
		assertTrue(mode.vulkanPresents());
		assertFalse(mode.controlled());
	}

	@Test
	void refusedOpenGlPresentsAndItIsAskedAgainAfterASecondThenLessOften() {
		mode.screen(true, true);
		mode.made(true);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(0));
		assertTrue(mode.refused(VK_ERROR_INITIALIZATION_FAILED, 0), "the first refusal is said");
		assertFalse(mode.vulkanPresents(), "OpenGL presents: the picture is never left frozen");
		assertEquals(Step.NONE, mode.beforeFrame(SECOND - 1));
		assertEquals(Step.ACQUIRE, mode.beforeFrame(SECOND));
		assertFalse(mode.refused(VK_ERROR_INITIALIZATION_FAILED, SECOND), "the same refusal again is not said again");
		assertEquals(Step.NONE, mode.beforeFrame(SECOND + 2 * SECOND - 1), "then two seconds");
		assertEquals(Step.ACQUIRE, mode.beforeFrame(3 * SECOND));
		mode.refused(VK_ERROR_INITIALIZATION_FAILED, 3 * SECOND);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(7 * SECOND), "then four");
		mode.refused(VK_ERROR_INITIALIZATION_FAILED, 7 * SECOND);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(15 * SECOND), "then eight");
		assertTrue(mode.refused(VK_ERROR_OUT_OF_HOST_MEMORY, 15 * SECOND), "another refusal is said");
		assertEquals(Step.NONE, mode.beforeFrame(23 * SECOND - 1));
		assertEquals(Step.ACQUIRE, mode.beforeFrame(23 * SECOND), "and never longer than eight");
		assertEquals(5, mode.refusals());
	}

	@Test
	void lostOpenGlPresentsAndItIsAskedAgainLater() {
		held();
		assertTrue(mode.lost(10 * SECOND));
		assertFalse(mode.lost(10 * SECOND), "a second present on its way saying so is not said again");
		assertFalse(mode.vulkanPresents());
		assertEquals(Step.NONE, mode.beforeFrame(11 * SECOND - 1));
		assertEquals(Step.ACQUIRE, mode.beforeFrame(11 * SECOND));
		mode.acquired();
		assertTrue(mode.lost(12 * SECOND));
		assertEquals(Step.NONE, mode.beforeFrame(14 * SECOND - 1), "granted and lost again: asked less often, so the screen is not switched every second");
		assertEquals(Step.ACQUIRE, mode.beforeFrame(14 * SECOND));
	}

	@Test
	void switchingAwayLetsGoOfItAndComingBackAsksAtOnce() {
		held();
		assertEquals(Step.RELEASE, mode.screen(true, false), "the window lost the focus (minimised, as GLFW does to a full screen window)");
		mode.released();
		assertFalse(mode.vulkanPresents());
		assertEquals(Step.NONE, mode.beforeFrame(100 * SECOND), "not asked while away");
		assertEquals(Step.NONE, mode.screen(true, true));
		assertEquals(Step.ACQUIRE, mode.beforeFrame(100 * SECOND), "the focus back: asked at once");
		mode.acquired();
		assertTrue(mode.vulkanPresents());
	}

	@Test
	void comingBackAfterBeingLostAsksAtOnceAndStartsBeingPatientAgain() {
		held();
		mode.lost(0);
		mode.acquired();
		mode.lost(SECOND);
		mode.screen(true, false);
		assertEquals(Step.NONE, mode.beforeFrame(SECOND));
		mode.screen(true, true);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(SECOND), "not left to wait the longer interval");
		mode.refused(VK_ERROR_INITIALIZATION_FAILED, SECOND);
		assertEquals(Step.ACQUIRE, mode.beforeFrame(2 * SECOND), "and the next wait is a second again");
	}

	@Test
	void aSwapchainNotMadeOrClosedHoldsNothing() {
		held();
		mode.gone();
		assertFalse(mode.held());
		assertTrue(mode.vulkanPresents());
		assertEquals(Step.NONE, mode.screen(false, true), "nothing is let go of twice");
	}

	@Test
	void refusedAsTheSwapchainIsMadeOpenGlPresentsInFullScreenAndVulkanInAWindowAndNothingIsAskedAgain() {
		ExclusiveMode mode = new ExclusiveMode();
		mode.screen(true, true);
		// the driver refused to make it application-controlled (the owner's card: a child window cannot hold it)
		mode.unmakeable();
		mode.madeFullScreenWithout();
		assertTrue(mode.isUnmakeable());
		assertFalse(mode.vulkanPresents(), "OpenGL presents while full screen");
		assertEquals(Step.NONE, mode.beforeFrame(0), "not asked for");
		assertEquals(Step.NONE, mode.beforeFrame(60_000_000_000L), "nor later");
		mode.screen(true, false);
		mode.screen(true, true);
		assertEquals(Step.NONE, mode.beforeFrame(61_000_000_000L), "nor when the focus comes back");
		// the game goes into a window: the swapchain is made again to refuse it, and Vulkan presents
		mode.screen(false, true);
		mode.made(false);
		assertTrue(mode.vulkanPresents(), "Vulkan presents in a window");
		// and back to full screen: OpenGL again
		mode.screen(true, true);
		mode.madeFullScreenWithout();
		assertFalse(mode.vulkanPresents());
	}
}
