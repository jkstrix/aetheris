package com.comedymonkey.aetheris.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The frame time graph's frames (FrameTimeGraph): the game's frames, or with frame generation every frame the presenter
 * shows, generated ones counted in the frame rate; a pause starting it again; the newest SAMPLES kept.
 */
class FrameTimeGraphTest {
	private static final long MS = 1_000_000L;
	private final int[] frames = new int[FrameTimeGraph.SAMPLES], sorted = new int[FrameTimeGraph.SAMPLES];

	@Test
	void theGamesFramesAreTimedOneFromTheNext() {
		FrameTimeGraph graph = new FrameTimeGraph();
		for (int i = 0; i <= 100; i++)
			graph.frame(i * 10 * MS);
		int held = graph.copy(frames);
		assertEquals(100, held);
		assertEquals(10_000, frames[0]);
		double[] summary = FrameTimeGraph.summary(frames, held, sorted);
		assertEquals(100, summary[0], 0.5);
		assertEquals(0, summary[1]);
		assertEquals(10, summary[2], 1e-9);
	}

	@Test
	void withFrameGenerationEveryFrameShownCountsAndTheGamesAreLeftOut() {
		FrameTimeGraph graph = new FrameTimeGraph();
		// the game draws every 8 ms; the presenter shows a generated frame and a real one in each, 4 ms apart
		for (int i = 0; i <= 250; i++) {
			long t = 1000 * MS + i * 8 * MS;
			graph.frame(t);
			graph.presented(t + 1 * MS, true);
			graph.presented(t + 5 * MS, false);
		}
		int held = graph.copy(frames);
		assertEquals(FrameTimeGraph.SAMPLES, held);
		for (int i = 0; i < held; i++)
			assertEquals(4_000, Math.abs(frames[i]), "frame " + i);
		double[] summary = FrameTimeGraph.summary(frames, held, sorted);
		assertEquals(250, summary[0], 1);
		assertEquals(125, summary[1], 1);
	}

	@Test
	void aPauseStartsItAgain() {
		FrameTimeGraph graph = new FrameTimeGraph();
		for (int i = 0; i <= 10; i++)
			graph.frame(i * 10 * MS);
		graph.frame(5000 * MS);
		assertEquals(0, graph.copy(frames));
		graph.frame(5016 * MS);
		assertEquals(1, graph.copy(frames));
		assertEquals(16_000, frames[0]);
	}

	@Test
	void theNewestAreKeptOldestFirst() {
		FrameTimeGraph graph = new FrameTimeGraph();
		long t = 0;
		graph.frame(t);
		for (int i = 1; i <= 300; i++)
			graph.frame(t += i * 1000L);
		int held = graph.copy(frames);
		assertEquals(FrameTimeGraph.SAMPLES, held);
		assertEquals(61, frames[0]);
		assertEquals(300, frames[held - 1]);
	}
}
