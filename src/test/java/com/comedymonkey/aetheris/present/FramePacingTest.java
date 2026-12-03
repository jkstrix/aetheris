package com.comedymonkey.aetheris.present;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

/** The pacing of frame generation's frames: when the real frame follows the generated one, and the thread that shows them. */
class FramePacingTest {
	private static final long MS = 1_000_000L;

	@Test
	void theRealFrameComesHalfTheTimeBetweenDrawnFramesAfterTheGeneratedOne() {
		FramePacing pacing = new FramePacing();
		// at once while the pace is not known
		assertEquals(1000 * MS, pacing.realAt(1000 * MS));
		long now = 0;
		for (int i = 0; i < 200; i++, now += 10 * MS)
			pacing.handedOver(now);
		assertEquals(10, pacing.intervalMillis(), 0.01);
		assertEquals(5 * MS, pacing.realAt(0), 0.01 * MS);
	}

	@Test
	void aPauseIsAGapNotThePaceAndSlowFramesAreNeverHeldBackLong() {
		FramePacing pacing = new FramePacing();
		long now = 0;
		for (int i = 0; i < 100; i++, now += 8 * MS)
			pacing.handedOver(now);
		// a second's pause (a menu, a load) leaves the pace as it was
		pacing.handedOver(now + 1000 * MS);
		assertEquals(8, pacing.intervalMillis(), 0.05);
		// drawn at 5 frames a second, the real frame is held back no more than the limit
		FramePacing slow = new FramePacing();
		for (long t = 0; t < 3000 * MS; t += 300 * MS)
			slow.handedOver(t);
		assertEquals(0, slow.intervalMillis(), "every gap of 300 ms is a pause");
		FramePacing sluggish = new FramePacing();
		for (long t = 0; t < 4000 * MS; t += 150 * MS)
			sluggish.handedOver(t);
		assertEquals(150, sluggish.intervalMillis(), 0.5);
		assertEquals(FramePacing.MOST_HELD_NANOS, sluggish.realAt(0));
	}

	@Test
	void theRatesAreCountedOverWholeSeconds() {
		FramePacing pacing = new FramePacing();
		long now = 0;
		// a little over two seconds at 100 frames a second drawn, each shown generated and real
		for (int i = 0; i <= 210; i++, now += 10 * MS) {
			pacing.handedOver(now);
			pacing.shown(now + 1 * MS, true);
			pacing.shown(now + 6 * MS, false);
			pacing.realShown(now + 6 * MS, now);
		}
		assertEquals(100, pacing.drawnPerSecond(), 1.5);
		assertEquals(200, pacing.shownPerSecond(), 3);
		assertEquals(100, pacing.generatedPerSecond(), 1.5);
		assertEquals(6, pacing.heldBackMillis(), 0.01);
	}

	/** A screen that records what it was asked to show, and when. */
	private static final class Recording implements FramePacer.Screen {
		final List<String> shown = Collections.synchronizedList(new ArrayList<>());
		final List<Long> times = Collections.synchronizedList(new ArrayList<>());
		volatile boolean leftOut;
		volatile RuntimeException fail;
		final CountDownLatch released = new CountDownLatch(1);
		volatile boolean holdFirst;

		@Override
		public boolean finished(int set) {
			return !leftOut;
		}

		@Override
		public boolean show(int set, boolean generatedFrame) {
			if (fail != null)
				throw fail;
			if (holdFirst) {
				try {
					released.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				holdFirst = false;
			}
			shown.add(set + (generatedFrame ? " generated" : " real"));
			times.add(System.nanoTime());
			return true;
		}
	}

	private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
		long until = System.nanoTime() + 5_000 * MS;
		while (!condition.getAsBoolean() && System.nanoTime() < until)
			Thread.sleep(1);
		assertTrue(condition.getAsBoolean(), "came about in time");
	}

	@Test
	void eachJobShowsTheGeneratedFrameThenTheRealOneHalfAFrameLater() throws InterruptedException {
		Recording screen = new Recording();
		FramePacing pacing = new FramePacing();
		// the pace as frames handed over 20 ms apart would give
		for (long t = -2000 * MS; t < 0; t += 20 * MS)
			pacing.handedOver(System.nanoTime() + t);
		try (FramePacer pacer = new FramePacer(screen, pacing)) {
			pacer.awaitSet(0);
			pacer.hand(new FramePacer.Job(0, true, System.nanoTime()));
			pacer.drain();
			assertEquals(List.of("0 generated", "0 real"), screen.shown);
			long between = screen.times.get(1) - screen.times.get(0);
			assertTrue(between >= 8 * MS && between < 60 * MS, "about half of 20 ms between them, not " + between / 1e6 + " ms");
		}
	}

	@Test
	void aFrameNotGeneratedFromOrLeftOutByNgxShowsTheRealFrameAlone() throws InterruptedException {
		Recording screen = new Recording();
		try (FramePacer pacer = new FramePacer(screen, new FramePacing())) {
			pacer.hand(new FramePacer.Job(1, false, System.nanoTime()));
			pacer.drain();
			screen.leftOut = true;
			pacer.hand(new FramePacer.Job(0, true, System.nanoTime()));
			pacer.drain();
			assertEquals(List.of("1 real", "0 real"), screen.shown);
		}
	}

	@Test
	void aSetIsHeldUntilTheThreadHasShownItsRealFrameAndTheRenderThreadWaitsOnlyForThat() throws InterruptedException {
		Recording screen = new Recording();
		screen.holdFirst = true;
		try (FramePacer pacer = new FramePacer(screen, new FramePacing())) {
			pacer.hand(new FramePacer.Job(0, false, System.nanoTime()));
			// the other set is free at once, and a second job can be handed over while the first is in hand
			pacer.awaitSet(1);
			pacer.hand(new FramePacer.Job(1, false, System.nanoTime()));
			AtomicBoolean waited = new AtomicBoolean();
			Thread render = new Thread(() -> {
				pacer.awaitSet(0);
				waited.set(true);
			});
			render.start();
			// (once the render thread is waiting for the set, not after a fixed time it may not yet have got there in: TD13)
			waitFor(() -> render.getState() == Thread.State.WAITING || render.getState() == Thread.State.TIMED_WAITING);
			assertTrue(!waited.get(), "set 0 is still being shown");
			screen.released.countDown();
			render.join(5_000);
			assertTrue(waited.get());
			pacer.drain();
			assertEquals(List.of("0 real", "1 real"), screen.shown);
		}
	}

	@Test
	void aFailureOnTheThreadStopsItAndIsToldToTheRenderThreadWhichNoLongerWaits() throws InterruptedException {
		Recording screen = new Recording();
		screen.fail = new IllegalStateException("the window's surface was lost while presenting");
		FramePacer pacer = new FramePacer(screen, new FramePacing());
		pacer.hand(new FramePacer.Job(0, true, System.nanoTime()));
		waitFor(() -> pacer.failure() != null);
		assertEquals("the window's surface was lost while presenting", pacer.failure().getMessage());
		// nothing waits on a thread that has stopped
		pacer.awaitSet(0);
		pacer.hand(new FramePacer.Job(1, true, System.nanoTime()));
		pacer.drain();
		waitFor(pacer::stopped);
		pacer.close();
	}
}
