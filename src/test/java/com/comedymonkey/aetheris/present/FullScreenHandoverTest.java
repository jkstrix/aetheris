package com.comedymonkey.aetheris.present;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.present.FullScreenHandover.Decision;

/**
 * When the full-screen hand-over runs: once each spell of presenting through Vulkan in full screen, again after OpenGL
 * has presented, and not after the game has left full screen and set the window's style itself. The style bit NVIDIA's
 * present method at Auto keys on. Plain values; no window and no graphics card.
 */
class FullScreenHandoverTest {
	/** A full-screen popup, as GLFW sets it: WS_POPUP, WS_VISIBLE, WS_CLIPCHILDREN, WS_CLIPSIBLINGS. */
	private static final long POPUP = 0x8000_0000L | 0x1000_0000L | 0x0200_0000L | 0x0400_0000L;

	@Test
	void popupBitIsTakenOffAndSurvivesBeingSignExtended() {
		assertTrue(FullScreenHandover.hasPopup(POPUP));
		assertTrue(FullScreenHandover.hasPopup(0xFFFF_FFFF_8000_0000L));
		assertFalse(FullScreenHandover.hasPopup(POPUP & ~0x8000_0000L));
		assertEquals(POPUP & ~0x8000_0000L, FullScreenHandover.composedStyle(POPUP));
		assertEquals(POPUP & ~0x8000_0000L, FullScreenHandover.composedStyle(0xFFFF_FFFF_8000_0000L | (POPUP & ~0x8000_0000L)));
	}

	@Test
	void handsOverOncePerSpellOfFullScreen() {
		Decision decision = new Decision();
		assertEquals(Decision.Action.NONE, decision.frame(false, true));
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
		decision.composed(true);
		assertEquals(Decision.Action.NONE, decision.frame(true, true));
		assertTrue(decision.composed());
		// OpenGL presents again (the engine switched off): the popup style goes back, and the next spell hands over again
		assertEquals(Decision.Action.RESTORE, decision.frame(true, false));
		decision.composed(false);
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
	}

	@Test
	void leavingFullScreenForgetsTheHandOver() {
		Decision decision = new Decision();
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
		decision.composed(true);
		// the game left full screen and set the window's style itself: nothing is written back
		assertEquals(Decision.Action.NONE, decision.frame(false, true));
		assertFalse(decision.composed());
		assertEquals(Decision.Action.NONE, decision.frame(false, false));
		// and entering full screen again hands over, rather than restoring a style the game has replaced
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
	}

	@Test
	void aFrameOpenGlSwapsInPassingDoesNotCountWhenNothingWasChanged() {
		Decision decision = new Decision();
		assertEquals(Decision.Action.NONE, decision.frame(true, false));
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
		// the hand-over changed nothing (it failed): OpenGL presenting does not restore a style it does not own
		assertEquals(Decision.Action.NONE, decision.frame(true, false));
	}

	@Test
	void aFailedHandOverIsTriedAgainOnceOpenGlHasPresented() {
		Decision decision = new Decision();
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
		decision.composed(false);
		// not hammered while Vulkan goes on presenting
		assertEquals(Decision.Action.NONE, decision.frame(true, true));
		// the engine switched off (OpenGL presents) and on again in the same full screen: tried again, not left frozen
		assertEquals(Decision.Action.NONE, decision.frame(true, false));
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
	}

	@Test
	void thePopupStylePutBackByGlfwIsHandedOverAgain() {
		Decision decision = new Decision();
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true));
		decision.composed(true);
		assertEquals(Decision.Action.NONE, decision.frame(true, true, false));
		// a change of the full-screen video mode: GLFW sets the popup style again
		assertEquals(Decision.Action.COMPOSE, decision.frame(true, true, true));
	}

	@Test
	void onlyThePopupBitIsPutBackIntoTheStyleAsItIsNow() {
		long composed = FullScreenHandover.composedStyle(POPUP);
		// minimised since (WS_MINIMIZE): kept, and the popup bit added
		long minimised = composed | 0x2000_0000L;
		assertEquals(minimised | 0x8000_0000L, FullScreenHandover.restoredStyle(minimised));
		assertTrue(FullScreenHandover.hasPopup(FullScreenHandover.restoredStyle(composed)));
	}
}