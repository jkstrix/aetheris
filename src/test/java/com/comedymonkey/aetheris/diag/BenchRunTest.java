package com.comedymonkey.aetheris.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BenchRunTest {
	@Test
	void averagesLowsAndPercentilesOverEveryFrame() {
		BenchRun run = new BenchRun("t", 200);
		// 198 frames of 10 ms and two of 50 ms
		for (int i = 0; i < 198; i++)
			run.frame(10_000_000L, 4_000_000L);
		run.frame(50_000_000L, 4_000_000L);
		assertFalse(run.done());
		run.frame(50_000_000L, 4_000_000L);
		assertTrue(run.done());
		assertEquals(200 * 1000.0 / (198 * 10 + 2 * 50), run.averageFps(), 1e-9);
		// the slowest hundredth is the two 50 ms frames
		assertEquals(20, run.onePercentLowFps(), 1e-9);
		assertEquals(10, run.percentileMillis(0.99), 1e-9);
		assertEquals(50, run.percentileMillis(1.0), 1e-9);
		assertEquals(10, run.percentileMillis(0.5), 1e-9);
		assertEquals(4, run.cpuMillis(), 1e-9);
	}

	@Test
	void framesPastTheCountAreLeftOut() {
		BenchRun run = new BenchRun("t", 2);
		run.frame(1_000_000L, 0);
		run.frame(1_000_000L, 0);
		run.frame(100_000_000L, 0);
		assertEquals(2, run.frames());
		assertEquals(1000, run.averageFps(), 1e-9);
	}

	@Test
	void gpuIsTheMeanOfItsReadingsAndCpuIsUnknownWhenNotMeasured() {
		BenchRun run = new BenchRun("t", 3);
		assertTrue(Double.isNaN(run.gpuMillis()));
		run.gpuMillis(2);
		run.gpuMillis(Double.NaN);
		run.gpuMillis(4);
		assertEquals(3, run.gpuMillis(), 1e-9);
		run.frame(1_000_000L, -1);
		assertTrue(Double.isNaN(run.cpuMillis()));
	}

	@Test
	void aShortRunStillHasALow() {
		BenchRun run = new BenchRun("t", 10);
		for (int i = 1; i <= 10; i++)
			run.frame(i * 1_000_000L, 0);
		assertEquals(100, run.onePercentLowFps(), 1e-9);
		assertTrue(run.line(0).startsWith("bench=t frames=10 avgFps="));
	}

	@Test
	void lineRecordsFarSettleOutcome() {
		BenchRun settled = new BenchRun("t", 1, true, 12.5);
		settled.frame(1_000_000L, 0);
		assertTrue(settled.line(0).contains("settled=1 farSettleSec=12.50"));
		BenchRun unsettled = new BenchRun("t", 1, false, 180);
		unsettled.frame(1_000_000L, 0);
		assertTrue(unsettled.line(0).contains("settled=0 farSettleSec=180.00"));
	}
}
