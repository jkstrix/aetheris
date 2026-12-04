package com.comedymonkey.aetheris.diag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

import com.comedymonkey.aetheris.gfx.api.GpuTimestamps;

/**
 * The whole of each frame told part by part, on the CPU and on the GPU, so that the parts add up to the frame and what
 * nobody could separate is shown as such (docs/phases/15-the-whole-frame-accounted-for.md).
 * <p>
 * The frame is a timeline. At each point where the work changes hands (the game starts its entities, the engine starts
 * its solid pass, the tracer waits for a fence) a mark is made: the CPU's clock is read, and the GPU is asked for its
 * clock at that point in its work ({@link GpuTimestamps}). The time from one mark to the next belongs to whichever part
 * was current between them, on the CPU and on the GPU alike. A part can be entered inside another and left again
 * ({@link #enter}, {@link #leave}); the outer part is then given only the time outside the inner one, so nothing is
 * counted twice however the parts nest. The game's own course through the frame moves the outermost part on
 * ({@link #flow}). The frame runs from one {@link #frameStart} to the next, and its parts add up to that exactly, on the
 * CPU because every nanosecond between two marks goes to one part, on the GPU because every stretch between two
 * readings does.
 * <p>
 * What the GPU's time for a part means: how long the GPU took to get from the mark before it to the mark after it. That
 * is the part's own work when the GPU is busy throughout, as it is in a frame the GPU holds back; when the GPU runs out
 * of work and idles, the idle stretch falls in the part during which the next work was being got ready on the CPU. Time
 * OpenGL spends waiting on the GPU for Vulkan is in the part in which OpenGL was told to wait.
 * <p>
 * The GPU's readings arrive a few frames late, and Vulkan's later still (they are read when the frame that used their
 * place has finished, {@link #vulkan}). Each is kept with the frame it measured, and a frame is counted only once its
 * readings have had {@link #HOLD} frames to arrive: the figures are of the last {@link #WINDOW} frames counted, as exact
 * sums, so that the parts shown add up to the totals shown. A frame whose GPU readings did not all arrive is counted on
 * the CPU and left out of the GPU's figures, and said to be.
 * <p>
 * For the render thread only. Making a mark allocates nothing.
 */
public final class FrameLedger implements AutoCloseable {
	/** Frames whose records are kept while their readings come back. */
	static final int RING = 10;
	/** Frames a finished frame waits for late readings before it is counted. */
	static final int HOLD = 6;
	/** Readings of the GPU's clock a frame can have; marks past this many still count on the CPU, and the frame's GPU is left out. */
	static final int STAMPS = 384;
	/** Frames the figures are taken over. */
	public static final int WINDOW = 200;
	/** How deep parts can be entered inside one another. */
	static final int DEPTH = 24;

	/** What kind of time a part is, which decides the line of the report it is shown on. */
	public enum Kind {
		/** The engine's own work. */
		ENGINE("engine"),
		/** Handing work and pictures between OpenGL and Vulkan, on the CPU, and OpenGL's waiting for Vulkan on the GPU. */
		HAND_OVER("hand-overs between OpenGL and Vulkan"),
		/** Waiting: for a fence, the swapchain, vertical sync, the frame limiter, the driver. */
		WAIT("waits"),
		/** The game's own work, in a stretch the game's hooks mark off (any mod working inside that stretch is in it too). */
		GAME("the game"),
		/** Other mods, where they are called at points of their own (the game's stage events). */
		OTHER_MODS("other mods"),
		/** Stretches in which the game's and other mods' work cannot be told apart with the hooks there are. */
		UNSEPARATED("not accounted for"),
		/** Vulkan's own GPU work, on its own queue beside OpenGL's: never on the frame's timeline, and not in its GPU total. */
		VULKAN("Vulkan's own GPU work");

		private final String heading;

		Kind(String heading) {
			this.heading = heading;
		}

		public String heading() {
			return heading;
		}
	}

	/** The parts a frame is told in: defined once each, by name, and the same for every ledger made with them. */
	public static final class Parts {
		/**
		 * The most parts there can be. (It was 128; Flywheel's pass told piece by piece took it past that, with the engine's
		 * stages, which define their own parts, as many as the tests make: docs/phases/15-flywheel-parts-out-of-sight.md.)
		 */
		public static final int MOST = 192;
		private final List<String> names = new ArrayList<>();
		private final List<Kind> kinds = new ArrayList<>();
		private final List<String> groups = new ArrayList<>();
		/** For a part that is OpenGL's wait for Vulkan, the part its queue's being held goes to; -1 for any other. */
		private final int[] held = new int[MOST];
		/** Whether a part is OpenGL's flush of its queued work. */
		private final boolean[] flushes = new boolean[MOST];

		{
			java.util.Arrays.fill(held, -1);
		}

		/** A part, or the one already defined by that name. */
		public int define(String name, Kind kind) {
			return define(name, kind, "");
		}

		/**
		 * A part that belongs with others of the same group: the parts of one Vulkan submission ("rays") and the
		 * hand-overs that send that submission and take its answers back, whose GPU time is compared with it.
		 */
		public synchronized int define(String name, Kind kind, String group) {
			int found = names.indexOf(name);
			if (found >= 0) {
				if (kinds.get(found) != kind)
					throw new IllegalArgumentException("the part \"" + name + "\" is already defined as " + kinds.get(found));
				return found;
			}
			if (names.size() == MOST)
				throw new IllegalStateException("more than " + MOST + " parts of the frame: " + name);
			names.add(name);
			kinds.add(kind);
			groups.add(group);
			return names.size() - 1;
		}

		public synchronized int count() {
			return names.size();
		}

		public synchronized String name(int part) {
			return names.get(part);
		}

		public synchronized Kind kind(int part) {
			return kinds.get(part);
		}

		public synchronized String group(int part) {
			return groups.get(part);
		}

		/**
		 * Says that {@code waitPart} is where OpenGL is told to wait for Vulkan, and that the GPU time OpenGL's queue is
		 * held for that wait goes to {@code heldPart}, which must be of the same group. See {@link FrameLedger} for where
		 * that time is found.
		 */
		public synchronized void semaphoreWait(int waitPart, int heldPart) {
			if (kinds.get(heldPart) != Kind.HAND_OVER || !groups.get(heldPart).equals(groups.get(waitPart)))
				throw new IllegalArgumentException("the time held for \"" + names.get(waitPart) + "\" goes to a hand-over of its own group");
			held[waitPart] = heldPart;
		}

		/** Says that {@code part} is OpenGL's flush of its queued work, which ends one of the driver's batches of it. */
		public synchronized void flush(int part) {
			flushes[part] = true;
		}

		/** The part the held time of OpenGL's wait {@code part} goes to, or -1 for a part that is not such a wait. */
		public synchronized int heldFor(int part) {
			return held[part];
		}

		public synchronized boolean isFlush(int part) {
			return flushes[part];
		}
	}

	/** One frame's record, kept while its readings come back. */
	private static final class Record {
		long frame;
		boolean closed, counted;
		long cpuStart, cpuTotal;
		final long[] cpu = new long[Parts.MOST], vulkan = new long[Parts.MOST];
		/** Readings taken; owner[k] is the part the GPU's stretch from reading k - 1 to reading k belongs to. */
		int stamps;
		final int[] owner = new int[STAMPS];
		/** The part the stretch from the last reading to the next frame's first belongs to. */
		int closingOwner;
		/** Some reading could not be taken: the frame's GPU figures are not whole. */
		boolean gpuBroken;

		void reset(long frame, long now) {
			this.frame = frame;
			closed = counted = gpuBroken = false;
			cpuStart = now;
			cpuTotal = 0;
			stamps = 0;
			java.util.Arrays.fill(cpu, 0);
			java.util.Arrays.fill(vulkan, 0);
		}
	}

	private final Parts parts;
	private final LongSupplier clock;
	private GpuTimestamps timestamps;
	private final Record[] records = new Record[RING];
	private Record current;
	private int currentSlot;
	private final int[] stack = new int[DEPTH];
	private int depth;
	private long last, frame;

	// the figures: the last WINDOW frames counted, kept whole so that leaving one out is exact
	private final long[][] windowCpu = new long[WINDOW][], windowGpu = new long[WINDOW][], windowVulkan = new long[WINDOW][];
	private final long[] windowCpuTotal = new long[WINDOW], windowGpuTotal = new long[WINDOW];
	private final boolean[] windowGpuWhole = new boolean[WINDOW];
	private int windowNext, windowCount;
	private final long[] sumCpu = new long[Parts.MOST], sumGpu = new long[Parts.MOST], sumVulkan = new long[Parts.MOST];
	private long sumCpuTotal, sumGpuTotal;
	private int gpuFrames;
	private final long[] gpuScratch = new long[Parts.MOST];

	// what went wrong, in all
	private long framesCounted, outOfStep, gpuMissing, vulkanTooLate;

	/**
	 * Slow frames told one by one ({@code -Daetheris.slowFrames=true}, or the dev remote's "prop aetheris.slowFrames true"):
	 * a frame whose CPU time is more than twice the usual and at least 4 ms over it is logged with the parts that took
	 * longest in it, so that a hitch can be put down to what was running in it. For finding hitches; read each frame.
	 */
	private static final org.slf4j.Logger SLOW_LOG = org.slf4j.LoggerFactory.getLogger("Aetheris/SlowFrames");
	/** The usual frame's CPU time and GPU time (OpenGL's and Vulkan's), in nanoseconds: slow averages hitches do not drag up. */
	private double usualCpu, usualGpu;

	/**
	 * @param clock      the CPU's clock in nanoseconds (System::nanoTime)
	 * @param timestamps where the GPU's readings go, at least {@link #RING} times {@link #STAMPS} places; null to time the CPU alone
	 */
	public FrameLedger(Parts parts, LongSupplier clock, GpuTimestamps timestamps) {
		this.parts = parts;
		this.clock = clock;
		requireRoom(timestamps);
		this.timestamps = timestamps;
		for (int i = 0; i < RING; i++)
			records[i] = new Record();
		for (int i = 0; i < WINDOW; i++) {
			windowCpu[i] = new long[Parts.MOST];
			windowGpu[i] = new long[Parts.MOST];
			windowVulkan[i] = new long[Parts.MOST];
		}
	}

	/** How many places of GPU readings a ledger needs. */
	public static int timestampsNeeded() {
		return RING * STAMPS;
	}

	private static void requireRoom(GpuTimestamps timestamps) {
		if (timestamps != null && timestamps.size() < RING * STAMPS)
			throw new IllegalArgumentException("a ledger needs " + RING * STAMPS + " timestamps, not " + timestamps.size());
	}

	/**
	 * Takes the GPU's readings into other places from now on (the engine's device was made again), or none. Readings
	 * asked for in the old places are not waited for: the frames that had them are counted without their GPU. The old
	 * places are the caller's to close.
	 */
	public void useTimestamps(GpuTimestamps replacement) {
		requireRoom(replacement);
		for (Record record : records)
			if (!record.counted)
				record.gpuBroken = true;
		timestamps = replacement;
	}

	/** The number of the frame being told: 1 for the first, 0 before it. Vulkan's readings are given back with it. */
	public long frame() {
		return frame;
	}

	/**
	 * A frame starts, and the one before it ends here. Readings that have come back are taken, and frames whose readings
	 * have had their time are counted.
	 *
	 * @param first the part the frame starts in
	 */
	public void frameStart(int first) {
		long now = clock.getAsLong();
		if (current != null) {
			current.cpu[stack[depth - 1]] += now - last;
			if (depth != 1)
				outOfStep++;
			current.closingOwner = stack[depth - 1];
			current.cpuTotal = now - current.cpuStart;
			current.closed = true;
			slowFrame(current);
		}
		frame++;
		currentSlot = (int) (frame % RING);
		Record record = records[currentSlot];
		// (a frame still held here has waited as long as any can: it is counted with whatever it has)
		if (record.frame != 0 && record.closed && !record.counted)
			count(record, false);
		record.reset(frame, now);
		current = record;
		depth = 1;
		stack[0] = first;
		last = now;
		stamp(-1);
		collect();
	}

	/** A frame just closed, logged if it was slow and slow frames are asked for (see SLOW_LOG). */
	private void slowFrame(Record record) {
		long total = record.cpuTotal;
		if (usualCpu == 0)
			usualCpu = total;
		boolean slow = total > usualCpu * 2 && total - usualCpu > 4_000_000;
		usualCpu += (Math.min(total, usualCpu * 1.5) - usualCpu) * 0.05;
		if (!slow || !Boolean.getBoolean("aetheris.slowFrames"))
			return;
		// the six parts that took longest
		StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "Slow frame %d: %.2f ms CPU (usually %.2f):", record.frame, total / 1e6, usualCpu / 1e6));
		appendTop(line, record.cpu, " ");
		SLOW_LOG.info(line.toString());
	}

	/** The work moves into {@code part}, inside whatever part it was in; {@link #leave} moves it back. */
	public void enter(int part) {
		if (current == null)
			return;
		mark();
		if (depth == DEPTH) {
			outOfStep++;
			stack[depth - 1] = part;
		} else {
			stack[depth++] = part;
		}
	}

	/** The work leaves {@code part}, and goes back to the part it was entered from. A part left that was never entered is counted as out of step. */
	public void leave(int part) {
		if (current == null)
			return;
		mark();
		for (int i = depth - 1; i >= 1; i--) {
			if (stack[i] == part) {
				// (a part entered inside it and never left, after a failure, is left with it, and said to be out of step)
				if (i != depth - 1)
					outOfStep++;
				depth = i;
				return;
			}
		}
		outOfStep++;
	}

	/**
	 * The game's course through the frame moves on into {@code part}: the outermost part is now that one. A part entered
	 * and not yet left (a failure cut it short) is left here, and the frame said to be out of step.
	 */
	public void flow(int part) {
		if (current == null)
			return;
		mark();
		if (depth != 1) {
			outOfStep++;
			depth = 1;
		}
		stack[0] = part;
	}

	private void mark() {
		long now = clock.getAsLong();
		int owner = stack[depth - 1];
		current.cpu[owner] += now - last;
		last = now;
		stamp(owner);
	}

	/** Asks the GPU for its clock here; the stretch since the last reading belongs to {@code owner}. */
	private void stamp(int owner) {
		if (timestamps == null)
			return;
		Record record = current;
		if (record.stamps == STAMPS) {
			record.gpuBroken = true;
			return;
		}
		timestamps.stamp(currentSlot * STAMPS + record.stamps);
		record.owner[record.stamps++] = owner;
	}

	/**
	 * Vulkan's GPU time for {@code part} in frame {@code frameNumber} (the {@link #frame} it was submitted in), read when
	 * that work had finished. Added to that frame, not to the one now being told; dropped and counted when that frame has
	 * already been counted, or is no longer held.
	 */
	public void vulkan(long frameNumber, int part, long nanos) {
		Record record = frameNumber <= 0 || frameNumber > frame ? null : records[(int) (frameNumber % RING)];
		if (record == null || record.frame != frameNumber || record.counted) {
			vulkanTooLate++;
			return;
		}
		record.vulkan[part] += nanos;
	}

	/**
	 * Counts the frames whose readings have had their time to come back: {@link #HOLD} frames, or, for one whose GPU
	 * readings have not all arrived by then, as long as its record can be kept.
	 */
	private void collect() {
		for (long f = Math.max(1, frame - RING + 1); f < frame; f++) {
			Record record = records[(int) (f % RING)];
			long age = frame - f;
			if (record.frame != f || !record.closed || record.counted || age < HOLD)
				continue;
			boolean whole = timestamps != null && gpuWhole(record, f);
			if (whole || timestamps == null || age >= RING - 1)
				count(record, whole);
		}
	}

	/** Whether every reading of the frame, and the next frame's first, has arrived; and if so its GPU time per part, into gpuScratch. */
	private boolean gpuWhole(Record record, long f) {
		Record next = records[(int) ((f + 1) % RING)];
		// (of the next frame only its first reading is needed, which is always taken: whether it lost later ones is its own affair)
		if (record.gpuBroken || record.stamps == 0 || next.frame != f + 1 || next.stamps == 0)
			return false;
		int base = (int) (f % RING) * STAMPS, nextBase = (int) ((f + 1) % RING) * STAMPS;
		// (latest first: a frame not yet done is found out at the first question)
		if (!timestamps.ready(nextBase))
			return false;
		for (int k = record.stamps - 1; k >= 0; k--)
			if (!timestamps.ready(base + k))
				return false;
		java.util.Arrays.fill(gpuScratch, 0);
		heldFlush = -1;
		heldTime = 0;
		long first = timestamps.read(base), previous = first;
		for (int k = 1; k < record.stamps; k++) {
			long now = timestamps.read(base + k);
			if (now < previous)
				return false;
			attribute(record.owner[k], now - previous);
			previous = now;
		}
		long end = timestamps.read(nextBase);
		if (end < previous)
			return false;
		attribute(record.closingOwner, end - previous);
		// (a flush with no wait of OpenGL's for Vulkan after it in the frame keeps its time)
		if (heldFlush >= 0)
			gpuScratch[heldFlush] += heldTime;
		return true;
	}

	/** The flush whose stretch's GPU time has not yet been claimed by a wait after it, -1 for none; and that time. */
	private int heldFlush;
	private long heldTime;

	/**
	 * Gives the GPU's time for one stretch to the part that owns it, but for OpenGL's waiting for Vulkan. The driver
	 * holds OpenGL's queue for a wait not where the wait was asked for but from the start of the batch of OpenGL's work
	 * the wait is in, which is where OpenGL's last flush before it ended the batch before: on the card, the GPU's time
	 * for a frame's rays fell in the stretch round the flush that sent them, and next to none in the stretch round the
	 * wait itself (open item RT26). So the GPU time of a flush's stretch is held back, and given to the first wait for
	 * Vulkan that follows it before another flush, as that wait's held time; a flush that no wait follows in the frame
	 * keeps it. The stretch round a flush has nothing of OpenGL's own work in it (a flush asks the GPU for nothing), so
	 * nothing of anything else's is moved.
	 */
	private void attribute(int owner, long nanos) {
		if (parts.isFlush(owner)) {
			if (heldFlush >= 0)
				gpuScratch[heldFlush] += heldTime;
			heldFlush = owner;
			heldTime = nanos;
			return;
		}
		int held = parts.heldFor(owner);
		if (held >= 0 && heldFlush >= 0) {
			gpuScratch[held] += heldTime;
			heldFlush = -1;
			heldTime = 0;
		}
		gpuScratch[owner] += nanos;
	}

	/** Puts a frame into the figures, in place of the oldest when the window is full. */
	private void count(Record record, boolean gpuWhole) {
		record.counted = true;
		framesCounted++;
		if (!gpuWhole && timestamps != null)
			gpuMissing++;
		int slot = windowNext;
		windowNext = (windowNext + 1) % WINDOW;
		if (windowCount == WINDOW) {
			for (int p = 0; p < Parts.MOST; p++) {
				sumCpu[p] -= windowCpu[slot][p];
				sumVulkan[p] -= windowVulkan[slot][p];
			}
			sumCpuTotal -= windowCpuTotal[slot];
			if (windowGpuWhole[slot]) {
				for (int p = 0; p < Parts.MOST; p++)
					sumGpu[p] -= windowGpu[slot][p];
				sumGpuTotal -= windowGpuTotal[slot];
				gpuFrames--;
			}
		} else {
			windowCount++;
		}
		long gpuTotal = 0;
		for (int p = 0; p < Parts.MOST; p++) {
			windowCpu[slot][p] = record.cpu[p];
			sumCpu[p] += record.cpu[p];
			windowVulkan[slot][p] = record.vulkan[p];
			sumVulkan[p] += record.vulkan[p];
			windowGpu[slot][p] = gpuWhole ? gpuScratch[p] : 0;
			gpuTotal += windowGpu[slot][p];
		}
		windowCpuTotal[slot] = record.cpuTotal;
		sumCpuTotal += record.cpuTotal;
		windowGpuWhole[slot] = gpuWhole;
		if (gpuWhole) {
			for (int p = 0; p < Parts.MOST; p++)
				sumGpu[p] += windowGpu[slot][p];
			windowGpuTotal[slot] = gpuTotal;
			sumGpuTotal += gpuTotal;
			gpuFrames++;
			slowGpu(record, windowGpu[slot], gpuTotal);
		}
	}

	/** A frame's GPU figures came back whole: logged if the GPU was slow in it and slow frames are asked for (SLOW_LOG). */
	private void slowGpu(Record record, long[] gpu, long gpuTotal) {
		long vulkanTotal = 0;
		for (int p = 0; p < Parts.MOST; p++)
			vulkanTotal += record.vulkan[p];
		long total = gpuTotal + vulkanTotal;
		if (usualGpu == 0)
			usualGpu = total;
		boolean slow = total > usualGpu * 2 && total - usualGpu > 4_000_000;
		usualGpu += (Math.min(total, usualGpu * 1.5) - usualGpu) * 0.05;
		if (!slow || !Boolean.getBoolean("aetheris.slowFrames"))
			return;
		StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "Slow GPU frame %d: %.2f ms OpenGL, %.2f ms Vulkan (usually %.2f in all):",
			record.frame, gpuTotal / 1e6, vulkanTotal / 1e6, usualGpu / 1e6));
		appendTop(line, gpu, " GL ");
		appendTop(line, record.vulkan, " VK ");
		SLOW_LOG.info(line.toString());
	}

	/** The six parts with the most time in {@code times}, appended as "name ms;". */
	private void appendTop(StringBuilder line, long[] times, String prefix) {
		int count = parts.count();
		int[] top = new int[6];
		java.util.Arrays.fill(top, -1);
		for (int part = 0; part < count; part++)
			for (int i = 0; i < top.length; i++)
				if (top[i] < 0 || times[part] > times[top[i]]) {
					System.arraycopy(top, i, top, i + 1, top.length - i - 1);
					top[i] = part;
					break;
				}
		for (int part : top)
			if (part >= 0 && times[part] > 0)
				line.append(String.format(Locale.ROOT, "%s%s %.2f;", prefix, parts.name(part), times[part] / 1e6));
	}

	// ---- the figures

	/** Frames in the figures. */
	public int frames() {
		return windowCount;
	}

	/** Frames in the GPU's figures (those whose readings all came back). */
	public int gpuFrames() {
		return gpuFrames;
	}

	/** A part's CPU time a frame, in milliseconds, over the frames in the figures. */
	public double cpuMillis(int part) {
		return windowCount == 0 ? 0 : sumCpu[part] / 1.0e6 / windowCount;
	}

	/** A part's GPU time a frame, in milliseconds, over the frames in the GPU's figures. */
	public double gpuMillis(int part) {
		return gpuFrames == 0 ? 0 : sumGpu[part] / 1.0e6 / gpuFrames;
	}

	/** A Vulkan part's GPU time a frame, in milliseconds, over the frames in the figures (0 in a frame it did not run in). */
	public double vulkanMillis(int part) {
		return windowCount == 0 ? 0 : sumVulkan[part] / 1.0e6 / windowCount;
	}

	/** The frame's CPU time, from one frame's start to the next's, in milliseconds. */
	public double cpuTotalMillis() {
		return windowCount == 0 ? 0 : sumCpuTotal / 1.0e6 / windowCount;
	}

	/** The frame's GPU time, from the GPU's reaching one frame's start to its reaching the next's, in milliseconds. */
	public double gpuTotalMillis() {
		return gpuFrames == 0 ? 0 : sumGpuTotal / 1.0e6 / gpuFrames;
	}

	/** The sums behind the figures, in nanoseconds, for checking that the parts add up: CPU total, the parts' CPU, GPU total, the parts' GPU. */
	long[] sums() {
		long cpu = 0, gpu = 0;
		for (int p = 0; p < Parts.MOST; p++) {
			cpu += sumCpu[p];
			gpu += sumGpu[p];
		}
		return new long[] {sumCpuTotal, cpu, sumGpuTotal, gpu};
	}

	/** Frames counted since the ledger was made; frames whose marks were out of step; frames counted without their GPU; Vulkan readings that came too late. */
	public long[] faults() {
		return new long[] {framesCounted, outOfStep, gpuMissing, vulkanTooLate};
	}

	// ---- the report

	/**
	 * The report: the frame's total; each kind of time with its total; each kind's parts; Vulkan's own GPU work by
	 * submission; and the sharing between the two APIs as one group with its total. Parts that took no time at all in the
	 * frames counted are left out (which changes no total).
	 */
	public List<String> lines() {
		List<String> lines = new ArrayList<>();
		boolean gpu = gpuFrames > 0;
		lines.add(String.format(Locale.ROOT, "whole frame, last %d frames%s: %.3f ms CPU%s, from one frame's start to the next's", windowCount,
			timestamps == null ? " (CPU only)" : String.format(Locale.ROOT, " (GPU read back for %d)", gpuFrames), cpuTotalMillis(),
			gpu ? String.format(Locale.ROOT, ", %.3f ms GPU", gpuTotalMillis()) : ""));
		int count = parts.count();
		// each kind's totals in one line, then each kind's parts
		lines.add("  by kind, ms CPU / GPU:" + byKind(count, gpu));
		for (Kind kind : Kind.values()) {
			if (kind == Kind.VULKAN || kind == Kind.HAND_OVER)
				continue;
			List<String> items = new ArrayList<>();
			for (int p = 0; p < count; p++)
				if (parts.kind(p) == kind && (sumCpu[p] != 0 || sumGpu[p] != 0))
					items.add(parts.name(p) + " " + pair(cpuMillis(p), gpuMillis(p), gpu));
			wrap(lines, "  " + kind.heading() + ", ms CPU / GPU:", items);
		}
		handOvers(lines, count, gpu);
		vulkanWork(lines, count);
		long[] faults = faults();
		lines.add(String.format(Locale.ROOT, "  (frames counted %d; marks out of step %d; GPU readings missing for %d; Vulkan readings too late %d)", faults[0], faults[1],
			faults[2], faults[3]));
		return lines;
	}

	/** The frame's total and each kind's, in one line: what the overlay's summary shows. */
	public String summary() {
		boolean gpu = gpuFrames > 0;
		return String.format(Locale.ROOT, "whole frame %s ms CPU / GPU:", pair(cpuTotalMillis(), gpuTotalMillis(), gpu)) + byKind(parts.count(), gpu);
	}

	/** Each kind of time but Vulkan's with its total, as " kind cpu / gpu," for each, the last without its comma. */
	private String byKind(int count, boolean gpu) {
		StringBuilder kinds = new StringBuilder();
		for (Kind kind : Kind.values()) {
			if (kind == Kind.VULKAN)
				continue;
			double cpu = 0, gpuTime = 0;
			for (int p = 0; p < count; p++)
				if (parts.kind(p) == kind) {
					cpu += cpuMillis(p);
					gpuTime += gpuMillis(p);
				}
			kinds.append(' ').append(kind.heading()).append(' ').append(pair(cpu, gpuTime, gpu)).append(',');
		}
		kinds.setLength(kinds.length() - 1);
		return kinds.toString();
	}

	/**
	 * The sharing between OpenGL and Vulkan (open item R-V.2): every hand-over's CPU time, and OpenGL's GPU time over it,
	 * which for the hand-over that takes Vulkan's answers back is OpenGL waiting for them; with each submission's own
	 * Vulkan work, and what OpenGL's waiting came to beyond it.
	 */
	private void handOvers(List<String> lines, int count, boolean gpu) {
		// for each group, OpenGL's GPU time waiting for Vulkan: its waits' own stretches and the time held for them
		Map<String, double[]> groups = new LinkedHashMap<>();
		List<String> items = new ArrayList<>();
		double cpuTotal = 0, gpuTotal = 0;
		for (int p = 0; p < count; p++) {
			if (parts.kind(p) != Kind.HAND_OVER || sumCpu[p] == 0 && sumGpu[p] == 0)
				continue;
			items.add(parts.name(p) + " " + pair(cpuMillis(p), gpuMillis(p), gpu));
			cpuTotal += cpuMillis(p);
			gpuTotal += gpuMillis(p);
			double[] group = groups.computeIfAbsent(parts.group(p), name -> new double[1]);
			if (parts.heldFor(p) >= 0 || isHeldPart(p, count))
				group[0] += gpuMillis(p);
		}
		wrap(lines, String.format(Locale.ROOT, "  hand-overs between OpenGL and Vulkan, ms CPU / GPU: total %s:", pair(cpuTotal, gpuTotal, gpu)), items);
		if (!gpu)
			return;
		List<String> beyond = new ArrayList<>();
		for (Map.Entry<String, double[]> group : groups.entrySet()) {
			if (group.getKey().isEmpty())
				continue;
			double vulkan = 0;
			boolean any = false;
			for (int p = 0; p < count; p++)
				if (parts.kind(p) == Kind.VULKAN && parts.group(p).equals(group.getKey())) {
					vulkan += vulkanMillis(p);
					any |= sumVulkan[p] != 0;
				}
			beyond.add(sharingCost(group.getKey(), group.getValue()[0], any ? vulkan : Double.NaN));
		}
		wrap(lines, "  OpenGL held for Vulkan, ms GPU (found after the flush before each wait; the rest is an estimate, on two clocks):", beyond);
	}

	/** Whether {@code part} is where some wait's held time goes. */
	private boolean isHeldPart(int part, int count) {
		for (int p = 0; p < count; p++)
			if (parts.heldFor(p) == part)
				return true;
		return false;
	}

	/**
	 * One group's line: OpenGL's GPU time held for Vulkan, Vulkan's own GPU time for the same work, and the rest, what
	 * sharing costs the GPU beyond Vulkan's own work. The two are read on two clocks (OpenGL's timestamps and Vulkan's), so
	 * the rest is an estimate; never negative: where OpenGL was held for less than Vulkan's own work took, the two clocks
	 * or the place the held time is looked for do not agree, and that is said in place of a figure.
	 *
	 * @param vulkan Vulkan's own GPU time, or NaN where none was read back
	 */
	static String sharingCost(String group, double held, double vulkan) {
		if (Double.isNaN(vulkan))
			return String.format(Locale.ROOT, "%s %.3f (Vulkan's own work not read back)", group, held);
		if (held >= vulkan)
			return String.format(Locale.ROOT, "%s %.3f, Vulkan's own work %.3f, the rest about %.3f", group, held, vulkan, held - vulkan);
		return String.format(Locale.ROOT, "%s %.3f, Vulkan's own work %.3f, the rest not known (OpenGL was seen held for less than Vulkan worked: "
			+ "the clocks disagree here, or the driver held OpenGL elsewhere), taken as 0", group, held, vulkan);
	}

	/** Vulkan's own GPU work, each submission with its total and its parts. */
	private void vulkanWork(List<String> lines, int count) {
		Map<String, List<Integer>> submissions = new LinkedHashMap<>();
		for (int p = 0; p < count; p++)
			if (parts.kind(p) == Kind.VULKAN && sumVulkan[p] != 0)
				submissions.computeIfAbsent(parts.group(p), group -> new ArrayList<>()).add(p);
		List<String> items = new ArrayList<>();
		double total = 0;
		for (Map.Entry<String, List<Integer>> submission : submissions.entrySet()) {
			double sum = 0;
			StringBuilder inside = new StringBuilder();
			for (int p : submission.getValue()) {
				sum += vulkanMillis(p);
				if (submission.getValue().size() > 1)
					inside.append(inside.length() == 0 ? " (" : ", ").append(parts.name(p)).append(String.format(Locale.ROOT, " %.3f", vulkanMillis(p)));
			}
			if (inside.length() > 0)
				inside.append(')');
			total += sum;
			items.add(String.format(Locale.ROOT, "%s %.3f%s", submission.getKey(), sum, inside));
		}
		wrap(lines, String.format(Locale.ROOT, "  Vulkan's own GPU work, ms a frame (its own queue, beside OpenGL's; not in the GPU total): total %.3f:", total), items);
	}

	private static String pair(double cpu, double gpu, boolean gpuKnown) {
		return gpuKnown ? String.format(Locale.ROOT, "%.3f / %.3f", cpu, gpu) : String.format(Locale.ROOT, "%.3f / -", cpu);
	}

	/** A heading and its items, as few lines as keep each about the width of the overlay. */
	private static void wrap(List<String> lines, String heading, List<String> items) {
		StringBuilder line = new StringBuilder(heading);
		if (items.isEmpty()) {
			lines.add(line.append(" none").toString());
			return;
		}
		boolean first = true;
		for (String item : items) {
			if (!first && line.length() + item.length() > 130) {
				lines.add(line.append(',').toString());
				line = new StringBuilder("    ");
				first = true;
			}
			line.append(first ? " " : ", ").append(item);
			first = false;
		}
		lines.add(line.toString());
	}

	/** The GPU's readings are no longer asked for; their places are the caller's to close. */
	@Override
	public void close() {
		timestamps = null;
		current = null;
	}
}
