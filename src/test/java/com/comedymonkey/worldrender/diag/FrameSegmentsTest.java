package com.comedymonkey.worldrender.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FrameSegmentsTest {
	private static final long MILLI = 1_000_000;
	/** Frames long enough for the smoothed figures to have settled to well within a millionth of a millisecond. */
	private static final int SETTLED = 800;

	/** One frame that draws the world: 2 ms before it, 5 ms drawing it, 1 ms after it. Returns when the frame ended. */
	private static long worldFrame(FrameSegments segments, long start) {
		segments.mark(FrameSegments.FRAME_START, start);
		segments.mark(FrameSegments.WORLD_START, start + 2 * MILLI);
		segments.mark(FrameSegments.WORLD_END, start + 7 * MILLI);
		segments.mark(FrameSegments.FRAME_END, start + 8 * MILLI);
		return start + 8 * MILLI;
	}

	/** {@link #SETTLED} world frames, 4 ms apart. Returns when the next frame should start. */
	private static long settle(FrameSegments segments, long start) {
		for (int i = 0; i < SETTLED; i++)
			start = worldFrame(segments, start) + 4 * MILLI;
		return start;
	}

	@Test
	void theFourPointsGiveTheFourStretchesOnceSmoothingHasSettled() {
		FrameSegments segments = new FrameSegments();
		settle(segments, 1_000_000_000L);
		assertEquals(2, segments.millis(0), 1e-6, "before the world");
		assertEquals(5, segments.millis(1), 1e-6, "the world");
		assertEquals(1, segments.millis(2), 1e-6, "after the world");
		assertEquals(4, segments.millis(3), 1e-6, "between frames");
		assertEquals("frame segments, ms: before world 2.000, world 5.000, after world 1.000, between frames 4.000, total 12.000", segments.line());
	}

	@Test
	void theFiguresTrailBehindAndTheFirstFrameHasNoStretchBeforeIt() {
		FrameSegments segments = new FrameSegments();
		for (int segment = 0; segment < 4; segment++)
			assertEquals(0, segments.millis(segment), "nothing is measured before the first mark");
		long end = worldFrame(segments, 5_000_000_000L);
		assertEquals(0, segments.millis(3), "the time before the first frame is not a stretch between frames");
		assertTrue(segments.millis(0) > 0 && segments.millis(0) < 2, "before the world: " + segments.millis(0));
		assertTrue(segments.millis(1) > 0 && segments.millis(1) < 5, "the world: " + segments.millis(1));
		assertTrue(segments.millis(2) > 0 && segments.millis(2) < 1, "after the world: " + segments.millis(2));
		segments.mark(FrameSegments.FRAME_START, end + 4 * MILLI);
		assertTrue(segments.millis(3) > 0 && segments.millis(3) < 4, "between frames: " + segments.millis(3));
	}

	/** A menu's frames have a start and an end and nothing between. */
	@Test
	void framesWithNoWorldLeaveTheWorldsStretchesAlone() {
		FrameSegments segments = new FrameSegments();
		long start = settle(segments, 1_000_000_000L);
		double before = segments.millis(0), world = segments.millis(1), after = segments.millis(2);
		for (int i = 0; i < 200; i++) {
			segments.mark(FrameSegments.FRAME_START, start);
			segments.mark(FrameSegments.FRAME_END, start + 50 * MILLI);
			start += 54 * MILLI;
		}
		assertEquals(before, segments.millis(0), "before the world");
		assertEquals(world, segments.millis(1), "the world");
		assertEquals(after, segments.millis(2), "after the world");
		assertEquals(4, segments.millis(3), 1e-6, "the stretch between frames is still measured");

		// and when the world comes back, its stretches are measured from this frame's points, not from stale ones
		settle(segments, start);
		assertEquals(2, segments.millis(0), 1e-6);
		assertEquals(5, segments.millis(1), 1e-6);
		assertEquals(1, segments.millis(2), 1e-6);
	}

	/** The end of a world pass with no start to it in the same frame says nothing about how long the world took. */
	@Test
	void aWorldEndWithoutItsStartIsNotMeasured() {
		FrameSegments segments = new FrameSegments();
		long start = settle(segments, 1_000_000_000L);
		double world = segments.millis(1), after = segments.millis(2);
		segments.mark(FrameSegments.FRAME_START, start);
		segments.mark(FrameSegments.WORLD_END, start + 30 * MILLI);
		segments.mark(FrameSegments.FRAME_END, start + 90 * MILLI);
		assertEquals(world, segments.millis(1), "the world");
		assertEquals(after, segments.millis(2), "after the world");
	}
}
