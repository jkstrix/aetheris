package com.comedymonkey.aetheris.present;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.present.PresentLifecycle.Action;

/** When presenting through Vulkan starts, stops, falls back to OpenGL and tries again; plain values, no graphics card. */
class PresentLifecycleTest {
	private final PresentLifecycle lifecycle = new PresentLifecycle();

	@Test
	void offByDefaultNothingHappens() {
		assertEquals(Action.NONE, lifecycle.frame(false));
		assertFalse(lifecycle.running());
		assertNull(lifecycle.failure());
	}

	@Test
	void startsWhenWantedOnceAndStopsWhenNoLongerWanted() {
		assertEquals(Action.START, lifecycle.frame(true));
		lifecycle.started();
		assertTrue(lifecycle.running());
		assertEquals(Action.NONE, lifecycle.frame(true), "started once, not every frame");
		assertEquals(Action.STOP, lifecycle.frame(false), "the setting or the engine was switched off");
		assertFalse(lifecycle.running());
		assertEquals(Action.NONE, lifecycle.frame(false));
	}

	@Test
	void aFailureLeavesOpenGlPresentingWithTheReasonUntilSwitchedOffAndOnAgain() {
		lifecycle.frame(true);
		lifecycle.started();
		lifecycle.failed("failed while presenting: the window's surface was lost");
		assertFalse(lifecycle.running());
		assertEquals("failed while presenting: the window's surface was lost", lifecycle.failure());
		for (int i = 0; i < 3; i++)
			assertEquals(Action.NONE, lifecycle.frame(true), "not tried again every frame");
		assertEquals(Action.NONE, lifecycle.frame(false), "switched off: there is nothing to stop, and the reason is let go");
		assertNull(lifecycle.failure());
		assertEquals(Action.START, lifecycle.frame(true), "switched on again: tried again");
	}

	@Test
	void aFailureToStartIsKeptTheSameWay() {
		assertEquals(Action.START, lifecycle.frame(true));
		lifecycle.failed("could not start: the card does not offer VK_KHR_swapchain");
		assertEquals(Action.NONE, lifecycle.frame(true));
		assertEquals("could not start: the card does not offer VK_KHR_swapchain", lifecycle.failure());
	}

	@Test
	void stoppedForTheGameClosingIsNotAFailure() {
		lifecycle.frame(true);
		lifecycle.started();
		lifecycle.stopped();
		assertFalse(lifecycle.running());
		assertNull(lifecycle.failure());
	}
}
