package com.comedymonkey.aetheris.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.diag.FrameLedger.Kind;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The whole frame's ledger, on a made-up CPU clock and the fake device's made-up GPU clock: that the parts add up to the
 * frame on both, that nothing nested is counted twice, that a reading which comes back late is taken for the frame it
 * measured, that what cannot be read is left out and said to be, and that nothing at all is timed when nobody looks.
 */
class FrameLedgerTest {
	private static final long MS = 1_000_000;

	private final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
	private final long[] cpuClock = {1_000 * MS};
	private final FrameLedger.Parts parts = new FrameLedger.Parts();
	private final int base = parts.define("base", Kind.UNSEPARATED), game = parts.define("game work", Kind.GAME), outer = parts.define("outer", Kind.ENGINE),
		inner = parts.define("inner", Kind.ENGINE), waiting = parts.define("waiting", Kind.WAIT), out = parts.define("to Vulkan", Kind.HAND_OVER, "rays"),
		back = parts.define("back to OpenGL", Kind.HAND_OVER, "rays"), traced = parts.define("frame rays", Kind.VULKAN, "rays"),
		built = parts.define("built", Kind.VULKAN, "rays");
	/** OpenGL's flush, and the time its queue is held for the rays' wait: as WholeFrame declares its own. */
	private final int flushing = parts.define("flushing", Kind.WAIT), held = parts.define("held for Vulkan", Kind.HAND_OVER, "rays"),
		lateBack = parts.define("late back", Kind.HAND_OVER, "late rays"), lateHeld = parts.define("late held", Kind.HAND_OVER, "late rays");

	{
		parts.flush(flushing);
		parts.semaphoreWait(back, held);
		parts.semaphoreWait(lateBack, lateHeld);
	}

	@AfterEach
	void stopTheGamesLedger() {
		WholeFrame.stop();
	}

	private FrameLedger ledger() {
		return new FrameLedger(parts, () -> cpuClock[0], fake.createTimestamps("test", FrameLedger.timestampsNeeded()));
	}

	/** Moves both clocks on: the CPU by {@code cpuMillis}, the GPU by {@code gpuMillis}. */
	private void work(double cpuMillis, double gpuMillis) {
		cpuClock[0] += Math.round(cpuMillis * MS);
		fake.gpuClock += Math.round(gpuMillis * MS);
	}

	/**
	 * One frame: 1 ms of the base, 2 of the game, an outer part of 1 with an inner one of 0.25 inside it, a wait of 1, and
	 * 0.75 more of the base. On the GPU 0.5, 1, 1 + 1 round the inner's 2, nothing for the wait, 0.5: 6 ms each.
	 */
	private void frame(FrameLedger ledger) {
		ledger.frameStart(base);
		work(1, 0.5);
		ledger.flow(game);
		work(2, 1);
		ledger.enter(outer);
		work(0.5, 1);
		ledger.enter(inner);
		work(0.25, 2);
		ledger.leave(inner);
		work(0.5, 1);
		ledger.leave(outer);
		ledger.enter(waiting);
		work(1, 0);
		ledger.leave(waiting);
		ledger.flow(base);
		work(0.75, 0.5);
	}

	private static void assertAddsUp(FrameLedger ledger) {
		long[] sums = ledger.sums();
		assertEquals(sums[0], sums[1], "the parts' CPU time adds up to the frames' CPU time exactly");
		assertEquals(sums[2], sums[3], "the parts' GPU time adds up to the frames' GPU time exactly");
	}

	@Test
	void thePartsAddUpToTheFrameOnBothClocksAndWhatIsNestedIsCountedOnce() {
		FrameLedger ledger = ledger();
		for (int i = 0; i < 30; i++)
			frame(ledger);
		ledger.frameStart(base);
		// (frames are counted once their readings have had HOLD frames to come back)
		assertEquals(31 - FrameLedger.HOLD, ledger.frames());
		assertEquals(ledger.frames(), ledger.gpuFrames(), "every reading came back");
		assertEquals(6, ledger.cpuTotalMillis(), 1e-9);
		assertEquals(6, ledger.gpuTotalMillis(), 1e-9);
		assertEquals(1.75, ledger.cpuMillis(base), 1e-9);
		assertEquals(2, ledger.cpuMillis(game), 1e-9);
		assertEquals(1, ledger.cpuMillis(outer), 1e-9, "the outer part has only its own time, not the inner's");
		assertEquals(0.25, ledger.cpuMillis(inner), 1e-9);
		assertEquals(1, ledger.cpuMillis(waiting), 1e-9);
		assertEquals(1, ledger.gpuMillis(base), 1e-9);
		assertEquals(1, ledger.gpuMillis(game), 1e-9);
		assertEquals(2, ledger.gpuMillis(outer), 1e-9);
		assertEquals(2, ledger.gpuMillis(inner), 1e-9);
		assertEquals(0, ledger.gpuMillis(waiting), 1e-9, "a wait on the CPU gives the GPU nothing to do between its two marks");
		assertAddsUp(ledger);
		assertEquals(0, ledger.faults()[1], "the marks were in step");
	}

	@Test
	void aGpuReadingThatComesBackLateIsTakenForTheFrameItMeasured() {
		FrameLedger ledger = ledger();
		// the GPU's time for the game's work is k ms in frame k, so that a reading given to the wrong frame shows
		fake.timestampsArrive = false;
		for (int k = 1; k <= 20; k++) {
			if (k == 5)
				fake.timestampsArrive = true;
			ledger.frameStart(base);
			work(1, 1);
			ledger.flow(game);
			work(1, k);
			ledger.flow(base);
		}
		ledger.frameStart(base);
		// frames 1 to 15 are counted at frame 21's start; their readings were held back until frame 5 and then all came
		assertEquals(15, ledger.frames());
		assertEquals(15, ledger.gpuFrames());
		assertEquals(8, ledger.gpuMillis(game), 1e-9, "the mean of 1 to 15: each frame's reading was taken for its own frame");
		assertEquals(1, ledger.gpuMillis(base), 1e-9);
		assertAddsUp(ledger);
	}

	@Test
	void framesWhoseReadingsNeverCameAreCountedOnTheCpuAloneAndSaidToBe() {
		FrameLedger ledger = ledger();
		fake.timestampsArrive = false;
		for (int i = 0; i < 2 * FrameLedger.RING; i++)
			frame(ledger);
		fake.timestampsArrive = true;
		for (int i = 0; i < 2 * FrameLedger.RING; i++)
			frame(ledger);
		ledger.frameStart(base);
		assertTrue(ledger.faults()[2] > 0, "frames counted without their GPU are said to be");
		assertTrue(ledger.gpuFrames() > 0 && ledger.gpuFrames() < ledger.frames(), ledger.gpuFrames() + " of " + ledger.frames());
		assertEquals(6, ledger.cpuTotalMillis(), 1e-9, "every frame is counted on the CPU");
		assertEquals(6, ledger.gpuTotalMillis(), 1e-9, "the GPU's figures are of the frames whose readings came back");
		assertAddsUp(ledger);
	}

	@Test
	void vulkansReadingsGoToTheFrameTheyWereSubmittedInAndTooLateOnesAreCounted() {
		FrameLedger ledger = ledger();
		long[] submitted = new long[40];
		for (int i = 0; i < 40; i++) {
			frame(ledger);
			submitted[i] = ledger.frame();
			// read back three frames after it was submitted, as the tracer reads a slot when it uses it again
			if (i >= 3) {
				ledger.vulkan(submitted[i - 3], traced, 2 * MS);
				ledger.vulkan(submitted[i - 3], built, MS / 2);
			}
		}
		ledger.frameStart(base);
		assertEquals(2, ledger.vulkanMillis(traced), 1e-9);
		assertEquals(0.5, ledger.vulkanMillis(built), 1e-9);
		assertEquals(0, ledger.faults()[3]);
		// one for a frame already counted, one for a frame not yet begun
		ledger.vulkan(submitted[0], traced, MS);
		ledger.vulkan(ledger.frame() + 5, traced, MS);
		assertEquals(2, ledger.faults()[3]);
		assertEquals(2, ledger.vulkanMillis(traced), 1e-9, "neither changed the figures");
		// Vulkan's work is beside the frame's timeline, not in it
		assertAddsUp(ledger);
		assertEquals(6, ledger.gpuTotalMillis(), 1e-9);
	}

	@Test
	void marksOutOfStepAreCountedAndTheFrameStillAddsUp() {
		FrameLedger ledger = ledger();
		for (int i = 0; i < 12; i++) {
			ledger.frameStart(base);
			work(1, 1);
			// a failure cuts a part short: it is entered and never left, and the game's course moves on past it
			ledger.enter(outer);
			work(1, 1);
			ledger.flow(game);
			work(1, 1);
			// and a part left that was never entered
			ledger.leave(inner);
			work(1, 1);
		}
		ledger.frameStart(base);
		assertEquals(24, ledger.faults()[1]);
		assertEquals(1, ledger.cpuMillis(outer), 1e-9);
		assertEquals(2, ledger.cpuMillis(game), 1e-9, "a leave that matched nothing left the time where it was");
		assertAddsUp(ledger);
	}

	@Test
	void aFrameWithMoreMarksThanReadingsIsLeftOutOfTheGpusFiguresOnly() {
		FrameLedger ledger = ledger();
		for (int i = 0; i < 12; i++) {
			ledger.frameStart(base);
			work(1, 1);
			// the fourth frame marks more often than it has readings for
			int marks = i == 3 ? FrameLedger.STAMPS + 10 : 4;
			for (int m = 0; m < marks; m++) {
				ledger.flow(m % 2 == 0 ? game : base);
				work(0.01, 0.01);
			}
		}
		ledger.frameStart(base);
		assertEquals(12 + 1 - FrameLedger.HOLD, ledger.frames());
		assertEquals(ledger.frames() - 1, ledger.gpuFrames());
		assertEquals(1, ledger.faults()[2]);
		assertAddsUp(ledger);
	}

	@Test
	void theFiguresAreOfTheLastWindowOfFrames() {
		FrameLedger ledger = ledger();
		int frames = FrameLedger.WINDOW + 50;
		for (int k = 1; k <= frames; k++) {
			ledger.frameStart(base);
			work(1, 0);
			ledger.flow(game);
			// the game's part takes 1 ms in the first fifty frames and 3 ms after
			work(k <= 50 ? 1 : 3, 0);
		}
		ledger.frameStart(base);
		assertEquals(FrameLedger.WINDOW, ledger.frames());
		// counted: frames 1 to (frames + 1 - HOLD), of which the figures hold the last WINDOW
		int counted = frames + 1 - FrameLedger.HOLD, firstInWindow = counted - FrameLedger.WINDOW + 1, slowOnes = counted - Math.max(50, firstInWindow - 1);
		double expected = (3.0 * slowOnes + 1.0 * (FrameLedger.WINDOW - slowOnes)) / FrameLedger.WINDOW;
		assertEquals(expected, ledger.cpuMillis(game), 1e-9);
		assertAddsUp(ledger);
	}

	/**
	 * One hand-over of the rays as the driver on the card does it (open item RT26): OpenGL signals and flushes, and its
	 * queue is held for Vulkan's 1.5 ms of rays (and 0.25 more) from the start of its next batch of work, which is the
	 * stretch round the flush; the stretch round the wait itself has next to no GPU time.
	 */
	private void handOver(FrameLedger ledger) {
		ledger.enter(out);
		work(0.08, 0);
		ledger.enter(flushing);
		work(0.02, 1.75);
		ledger.leave(flushing);
		ledger.leave(out);
		ledger.enter(back);
		work(0.03, 0);
		ledger.leave(back);
	}

	@Test
	void theReportShowsTheFrameEachKindTheHandOversAndVulkansWork() {
		FrameLedger ledger = ledger();
		long[] submitted = new long[20];
		for (int i = 0; i < 20; i++) {
			ledger.frameStart(base);
			work(1, 0.5);
			ledger.flow(game);
			work(2, 1);
			handOver(ledger);
			ledger.flow(base);
			work(0.87, 0.75);
			submitted[i] = ledger.frame();
			if (i >= 3)
				ledger.vulkan(submitted[i - 3], traced, 3 * MS / 2);
		}
		ledger.frameStart(base);
		List<String> lines = ledger.lines();
		String all = String.join("\n", lines);
		assertEquals("whole frame, last 15 frames (GPU read back for 15): 4.000 ms CPU, 4.000 ms GPU, from one frame's start to the next's", lines.get(0));
		// the time OpenGL was held is the hand-over's, as a wait of its own, and not the flush's
		assertEquals("  by kind, ms CPU / GPU: engine 0.000 / 0.000, hand-overs between OpenGL and Vulkan 0.110 / 1.750, waits 0.020 / 0.000, the game 2.000 / 1.000,"
			+ " other mods 0.000 / 0.000, not accounted for 1.870 / 1.250", lines.get(1));
		assertTrue(lines.contains("  the game, ms CPU / GPU: game work 2.000 / 1.000"), all);
		assertTrue(lines.contains("  not accounted for, ms CPU / GPU: base 1.870 / 1.250"), all);
		assertTrue(lines.contains("  engine, ms CPU / GPU: none"), all);
		assertTrue(lines.contains("  waits, ms CPU / GPU: flushing 0.020 / 0.000"), all);
		assertTrue(all.contains("  hand-overs between OpenGL and Vulkan, ms CPU / GPU: total 0.110 / 1.750: to Vulkan 0.080 / 0.000, back to OpenGL 0.030 / 0.000"), all);
		assertTrue(all.contains("held for Vulkan 0.000 / 1.750"), all);
		assertTrue(all.contains("rays 1.750, Vulkan's own work 1.500, the rest about 0.250"), all);
		assertFalse(java.util.regex.Pattern.compile("-[0-9]").matcher(all).find(), "nothing negative: " + all);
		assertTrue(lines.contains("  Vulkan's own GPU work, ms a frame (its own queue, beside OpenGL's; not in the GPU total): total 1.500: rays 1.500"), all);
		assertEquals("  (frames counted 15; marks out of step 0; GPU readings missing for 0; Vulkan readings too late 0)", lines.get(lines.size() - 1));
		assertEquals("whole frame 4.000 / 4.000 ms CPU / GPU: engine 0.000 / 0.000, hand-overs between OpenGL and Vulkan 0.110 / 1.750, waits 0.020 / 0.000,"
			+ " the game 2.000 / 1.000, other mods 0.000 / 0.000, not accounted for 1.870 / 1.250", ledger.summary());
		assertAddsUp(ledger);
	}

	/**
	 * Where the time OpenGL's queue is held for Vulkan is found: the stretch round a flush goes to the first wait for
	 * Vulkan after it, before another flush; a flush no wait follows in the frame keeps it; a second wait after the same
	 * flush finds nothing left; and the frame still adds up, the time only moved from one part to another.
	 */
	@Test
	void theTimeHeldAtAFlushGoesToTheWaitAfterItAndNowhereElse() {
		FrameLedger ledger = ledger();
		for (int i = 0; i < 12; i++) {
			ledger.frameStart(base);
			work(1, 1);
			// the frame rays' hand-over: 3 ms held round the flush, 0.1 ms in the wait's own stretch
			ledger.enter(flushing);
			work(0.01, 3);
			ledger.leave(flushing);
			ledger.enter(back);
			work(0.01, 0.1);
			ledger.leave(back);
			// a second wait after the same flush (the presented frame's, in the same batch): nothing is left for it
			ledger.enter(lateBack);
			work(0.01, 0.2);
			ledger.leave(lateBack);
			// a flush and the game's work, and then the late rays' flush and wait: the first flush's time is its own
			ledger.enter(flushing);
			work(0.01, 0.4);
			ledger.leave(flushing);
			ledger.flow(game);
			work(1, 1);
			ledger.enter(flushing);
			work(0.01, 2);
			ledger.leave(flushing);
			ledger.enter(lateBack);
			work(0.01, 0);
			ledger.leave(lateBack);
			// and a last flush whose wait would come in the next frame keeps its time too
			ledger.flow(base);
			ledger.enter(flushing);
			work(0.01, 0.5);
			ledger.leave(flushing);
			work(1, 1);
		}
		ledger.frameStart(base);
		assertEquals(3, ledger.gpuMillis(held), 1e-9, "the frame rays' wait has the time held round the flush before it");
		assertEquals(0.1, ledger.gpuMillis(back), 1e-9, "and its own stretch stays its own");
		assertEquals(2, ledger.gpuMillis(lateHeld), 1e-9, "the late rays' wait has only the time round the flush just before it");
		assertEquals(0.2, ledger.gpuMillis(lateBack), 1e-9);
		assertEquals(0.4 + 0.5, ledger.gpuMillis(flushing), 1e-9, "flushes no wait followed keep their time");
		assertEquals(0.04, ledger.cpuMillis(flushing), 1e-9, "on the CPU nothing moves");
		assertEquals(0, ledger.cpuMillis(held), 1e-9, "the held time is the GPU's alone");
		assertAddsUp(ledger);
	}

	@Test
	void whatSharingCostsBeyondVulkansOwnWorkIsAnEstimateAndNeverNegative() {
		assertEquals("rays 10.700, Vulkan's own work 10.450, the rest about 0.250", FrameLedger.sharingCost("rays", 10.7, 10.45));
		assertEquals("rays 0.002, Vulkan's own work 11.298, the rest not known (OpenGL was seen held for less than Vulkan worked: the clocks disagree here, "
			+ "or the driver held OpenGL elsewhere), taken as 0", FrameLedger.sharingCost("rays", 0.002, 11.298));
		assertEquals("DLSS 0.900 (Vulkan's own work not read back)", FrameLedger.sharingCost("DLSS", 0.9, Double.NaN));
	}

	@Test
	void withoutTheGpuOnlyTheCpuIsToldAndTheReportSaysSo() {
		FrameLedger ledger = new FrameLedger(parts, () -> cpuClock[0], null);
		for (int i = 0; i < 10; i++)
			frame(ledger);
		ledger.frameStart(base);
		assertEquals(10 + 1 - FrameLedger.HOLD, ledger.frames());
		assertEquals(0, ledger.gpuFrames());
		assertEquals(0, ledger.faults()[2], "no GPU readings were asked for, so none are missing");
		assertTrue(ledger.lines().get(0).contains("(CPU only)"), ledger.lines().get(0));
		assertTrue(ledger.lines().contains("  the game, ms CPU / GPU: game work 2.000 / -"), String.join("\n", ledger.lines()));
		assertEquals(0, fake.timestampsAsked);
	}

	@Test
	void nothingIsTimedOrMadeWhileNobodyLooks() {
		// nobody looking: no ledger, no readings asked of the GPU, nothing made on the device; every mark does nothing
		for (int i = 0; i < 5; i++) {
			WholeFrame.frameStart(false, fake);
			WholeFrame.enter(WholeFrame.SOLID_PASS);
			WholeFrame.vulkan(1, WholeFrame.VK_RAYS_TRACE, MS);
			WholeFrame.leave(WholeFrame.SOLID_PASS);
			WholeFrame.flow(WholeFrame.GAME_ENTITIES);
		}
		assertFalse(WholeFrame.on());
		assertEquals(0, WholeFrame.frame());
		assertEquals(0, fake.timestampsAsked);
		assertEquals(List.of(), fake.leaked());
		assertEquals(null, WholeFrame.summary());
		assertEquals(1, WholeFrame.lines().size());
		// nor through the stage timers, which mark the whole frame as they time their stages
		try (StageTimings timings = new StageTimings(fake, "test stage")) {
			timings.begin(0);
			timings.end(0);
			timings.endFrame();
		}
		assertEquals(0, fake.timestampsAsked);

		// someone looks: the ledger takes readings on the device's GPU
		for (int i = 0; i < 10; i++) {
			WholeFrame.frameStart(true, fake);
			WholeFrame.enter(WholeFrame.SOLID_PASS);
			WholeFrame.leave(WholeFrame.SOLID_PASS);
		}
		assertTrue(WholeFrame.on());
		assertTrue(fake.timestampsAsked > 0);
		assertEquals(List.of("timestamps whole frame"), fake.leaked());
		assertTrue(WholeFrame.lines().get(0).startsWith("whole frame, last "), WholeFrame.lines().get(0));
		// and stops: what it made goes
		WholeFrame.frameStart(false, fake);
		assertFalse(WholeFrame.on());
		assertEquals(List.of(), fake.leaked());
		int asked = fake.timestampsAsked;
		WholeFrame.enter(WholeFrame.SOLID_PASS);
		WholeFrame.leave(WholeFrame.SOLID_PASS);
		assertEquals(asked, fake.timestampsAsked);
	}

	@Test
	void theEnginesDeviceClosingTakesTheReadingsWithItAndTheCpuGoesOnBeingTold() {
		for (int i = 0; i < 3; i++)
			WholeFrame.frameStart(true, fake);
		assertEquals(List.of("timestamps whole frame"), fake.leaked());
		WholeFrame.deviceClosing(fake);
		assertEquals(List.of(), fake.leaked());
		int asked = fake.timestampsAsked;
		for (int i = 0; i < 10; i++) {
			WholeFrame.frameStart(true, null);
			WholeFrame.enter(WholeFrame.SOLID_PASS);
			WholeFrame.leave(WholeFrame.SOLID_PASS);
		}
		assertEquals(asked, fake.timestampsAsked);
		assertTrue(WholeFrame.lines().get(0).contains("(CPU only)"), WholeFrame.lines().get(0));
	}

	@Test
	void aStageTimedInsideAPartIsAPartOfItsOwn() {
		try (StageTimings timings = new StageTimings(fake, "nested stage")) {
			for (int i = 0; i < 10; i++) {
				WholeFrame.frameStart(true, fake);
				timings.endFrame();
				WholeFrame.enter(WholeFrame.SOLID_PASS);
				timings.begin(0);
				// (long enough for the clock to move on)
				for (long started = System.nanoTime(); System.nanoTime() - started < 50_000;)
					Thread.onSpinWait();
				timings.end(0);
				WholeFrame.leave(WholeFrame.SOLID_PASS);
			}
		}
		assertTrue(String.join("\n", WholeFrame.lines()).contains("engine stage: nested stage "), String.join("\n", WholeFrame.lines()));
	}
}
