package com.comedymonkey.aetheris.blur;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * What motion blur measures each frame against (docs/phases/13-motion-blur.md): the camera at the last moment of game
 * time before this frame's, so that the blur follows game time, as a paused game and a video export need, and not the
 * frames drawn.
 */
class ShutterClockTest {
	private static final Object WORLD = new Object(), OTHER_WORLD = new Object();

	/** A view looking along -z turned by a yaw (radians). */
	private static Matrix4f view(float yaw) {
		return new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 2000).rotateY(yaw);
	}

	/** Live play: game time moves on every frame, and each frame is measured against the one before. */
	@Test
	void eachFrameOfLivePlayIsMeasuredAgainstTheLastOne() {
		ShutterClock clock = new ShutterClock();
		assertEquals(ShutterClock.Reference.NONE, clock.frame(1, WORLD, 100, 0.1f, view(0), 0, 64, 0), "the first frame has nothing before it");
		assertFalse(clock.hasReference());
		assertEquals(ShutterClock.Reference.STEP, clock.frame(2, WORLD, 100, 0.4f, view(0.01f), 0.1, 64, 0));
		assertTrue(clock.referenceView().equals(view(0), 1e-6f), "measured against the frame before");
		assertEquals(0, clock.referenceX());
		assertEquals(ShutterClock.Reference.STEP, clock.frame(3, WORLD, 101, 0.05f, view(0.02f), 0.2, 64, 0));
		assertTrue(clock.referenceView().equals(view(0.01f), 1e-6f));
		assertEquals(0.1, clock.referenceX(), 1e-12);
	}

	/**
	 * A video export draws one moment again and again while terrain loads, then runs a whole step of game time before the
	 * next picture: the picture is measured against the moment before it, not against the frame drawn just before it
	 * (which shows the same moment and would leave no blur at all).
	 */
	@Test
	void aMomentDrawnAgainKeepsTheBlurOfTheStepThatLedToIt() {
		ShutterClock clock = new ShutterClock();
		clock.frame(1, WORLD, 200, 0.0f, view(0), 0, 64, 0);
		assertEquals(ShutterClock.Reference.STEP, clock.frame(2, WORLD, 201, 0.5f, view(0.05f), 0.5, 64, 0));
		for (long frame = 3; frame < 10; frame++) {
			assertEquals(ShutterClock.Reference.HELD, clock.frame(frame, WORLD, 201, 0.5f, view(0.05f), 0.5, 64, 0), "the same moment, drawn again");
			assertTrue(clock.referenceView().equals(view(0), 1e-6f), "still measured against the moment before");
			assertEquals(0, clock.referenceX());
		}
		// the next picture's step is measured against this moment, however many times it was drawn
		assertEquals(ShutterClock.Reference.STEP, clock.frame(10, WORLD, 203, 0.0f, view(0.1f), 1.0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0.05f), 1e-6f));
		assertEquals(0.5, clock.referenceX(), 1e-12);
	}

	/** A paused game is the same moment drawn again: the paused picture keeps the blur it had, steadily. */
	@Test
	void aPausedGameHoldsItsBlur() {
		ShutterClock clock = new ShutterClock();
		clock.frame(1, WORLD, 50, 0.2f, view(0), 0, 64, 0);
		clock.frame(2, WORLD, 50, 0.7f, view(0.03f), 0, 64, 0);
		for (long frame = 3; frame < 100; frame++)
			assertEquals(ShutterClock.Reference.HELD, clock.frame(frame, WORLD, 50, 0.7f, view(0.03f), 0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0), 1e-6f));
	}

	/**
	 * With game time standing still and the camera moving (looking round while the game's ticks are frozen), the camera is
	 * not following game time: it is blurred over its own step, and not at all once it stands still.
	 */
	@Test
	void lookingRoundWithTimeStoppedBlursTheCamerasOwnStepAndThenNothing() {
		ShutterClock clock = new ShutterClock();
		clock.frame(1, WORLD, 10, 1.0f, view(0), 0, 64, 0);
		assertEquals(ShutterClock.Reference.LOOKED, clock.frame(2, WORLD, 10, 1.0f, view(0.1f), 0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0), 1e-6f));
		assertEquals(ShutterClock.Reference.LOOKED, clock.frame(3, WORLD, 10, 1.0f, view(0.2f), 0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0.1f), 1e-6f), "each frame against the last: the turn of one frame");
		// standing still again: measured against the last frame, which is the same view, so nothing is blurred
		assertEquals(ShutterClock.Reference.LOOKED, clock.frame(4, WORLD, 10, 1.0f, view(0.2f), 0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0.2f), 1e-6f));
		assertEquals(ShutterClock.Reference.LOOKED, clock.frame(5, WORLD, 10, 1.0f, view(0.2f), 0, 64, 0));
		assertTrue(clock.referenceView().equals(view(0.2f), 1e-6f));
	}

	/** A moment drawn again from the start, with no step before it, has nothing to show. */
	@Test
	void aMomentHeldFromTheStartHasNoBlur() {
		ShutterClock clock = new ShutterClock();
		clock.frame(1, WORLD, 10, 0.5f, view(0), 0, 64, 0);
		assertEquals(ShutterClock.Reference.NONE, clock.frame(2, WORLD, 10, 0.5f, view(0), 0, 64, 0));
		assertEquals(ShutterClock.Reference.NONE, clock.frame(3, WORLD, 10, 0.5f, view(0), 0, 64, 0));
	}

	/** The chain breaks at a missed frame, another world, a teleport, and when forgotten (the blur switched off). */
	@Test
	void theChainBreaks() {
		ShutterClock clock = new ShutterClock();
		clock.frame(1, WORLD, 10, 0.1f, view(0), 0, 64, 0);
		assertEquals(ShutterClock.Reference.NONE, clock.frame(3, WORLD, 10, 0.4f, view(0), 0, 64, 0), "a frame went by without the blur");
		assertEquals(ShutterClock.Reference.STEP, clock.frame(4, WORLD, 10, 0.7f, view(0), 0, 64, 0));
		assertEquals(ShutterClock.Reference.NONE, clock.frame(5, OTHER_WORLD, 10, 0.9f, view(0), 0, 64, 0), "another world");
		assertEquals(ShutterClock.Reference.STEP, clock.frame(6, OTHER_WORLD, 11, 0.1f, view(0), 0, 64, 0));
		assertEquals(ShutterClock.Reference.NONE, clock.frame(7, OTHER_WORLD, 11, 0.4f, view(0), 5, 64, 5), "more than eight blocks in a step: a teleport");
		assertEquals(ShutterClock.Reference.STEP, clock.frame(8, OTHER_WORLD, 11, 0.7f, view(0), 5.5, 64, 5), "walking on from there");
		clock.forget();
		assertEquals(ShutterClock.Reference.NONE, clock.frame(9, OTHER_WORLD, 11, 0.9f, view(0), 5.5, 64, 5), "forgotten: starts afresh");
		assertEquals(ShutterClock.Reference.STEP, clock.frame(10, OTHER_WORLD, 12, 0.0f, view(0), 5.6, 64, 5));
	}
}
