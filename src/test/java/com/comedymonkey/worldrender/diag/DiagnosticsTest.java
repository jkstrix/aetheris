package com.comedymonkey.worldrender.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.gfx.api.Capabilities;
import com.comedymonkey.worldrender.gfx.api.CapabilityRequirements;

class DiagnosticsTest {
	@Test
	void histogramAnswersMedianAndTailOverItsWindow() {
		FrameTimeHistogram histogram = new FrameTimeHistogram(100);
		assertEquals(0, histogram.percentileMillis(0.5));
		assertEquals(0, histogram.medianFps());
		for (int i = 1; i <= 100; i++)
			histogram.record(i * 1_000_000L);
		assertEquals(50, histogram.percentileMillis(0.5), 1e-9);
		assertEquals(99, histogram.percentileMillis(0.99), 1e-9);
		assertEquals(100, histogram.worstMillis(), 1e-9);
		assertEquals(20, histogram.medianFps(), 1e-9);
		// older frames fall out of the window
		for (int i = 0; i < 100; i++)
			histogram.record(5_000_000L);
		assertEquals(5, histogram.worstMillis(), 1e-9);
		assertEquals(100, histogram.count());
		assertThrows(IllegalArgumentException.class, () -> histogram.percentileMillis(1.5));
	}

	@Test
	void profilerAddsUpAScopeWithinAFrameAndStartsAgainNextFrame() {
		Profiler profiler = new Profiler();
		int a = profiler.scope("a"), b = profiler.scope("b");
		assertEquals(a, profiler.scope("a"), "registering twice finds the same scope");
		profiler.add(a, 2_000_000);
		profiler.add(a, 3_000_000);
		profiler.add(b, 1_000_000);
		profiler.endFrame();
		assertEquals(5, profiler.lastMillis(a), 1e-9);
		assertEquals(1, profiler.lastMillis(b), 1e-9);
		profiler.endFrame();
		assertEquals(0, profiler.lastMillis(a), 1e-9, "nothing was timed in the second frame");
		assertTrue(profiler.smoothedMillis(a) > 0 && profiler.smoothedMillis(a) < 5, "the smoothed figure trails behind");
		assertEquals(List.of("a", "b"), profiler.scopeNames());
		// more scopes than it started with room for
		for (int i = 0; i < 40; i++)
			profiler.add(profiler.scope("scope " + i), 1);
		profiler.endFrame();
		assertEquals(42, profiler.scopeNames().size());
	}

	@Test
	void profilerTimesRealWork() throws InterruptedException {
		Profiler profiler = new Profiler();
		int scope = profiler.scope("sleep");
		profiler.begin(scope);
		Thread.sleep(5);
		profiler.end(scope);
		profiler.endFrame();
		assertTrue(profiler.lastMillis(scope) >= 4, "slept 5 ms, measured " + profiler.lastMillis(scope));
	}

	@Test
	void requirementsNameWhatADeviceLacks() {
		Capabilities full = new Capabilities("X", "v", "r", "d", true, true, true, true, true, true, true, true, false, false, false, 16384, OptionalLong.empty());
		assertEquals(List.of(), CapabilityRequirements.missing(full), "the optional capabilities are not required");
		Capabilities old = new Capabilities("X", "v", "r", "d", true, false, false, true, true, true, true, true, true, true, true, 4096, OptionalLong.empty());
		List<String> missing = CapabilityRequirements.missing(old);
		assertEquals(3, missing.size(), missing.toString());
		assertTrue(missing.get(0).contains("compute"));
		assertTrue(missing.get(2).contains("4096"));
	}
}
