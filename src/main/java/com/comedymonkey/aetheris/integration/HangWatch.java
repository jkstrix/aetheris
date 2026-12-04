package com.comedymonkey.aetheris.integration;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Says what the game was doing when it stops drawing (the owner, 2026-12-04: flying faster than the world could generate,
 * the game froze for over a minute and Windows closed it, with nothing in the log and no crash report; it could not be
 * made to happen again on purpose). A thread of its own looks once a second at when the last frame began; if none has
 * begun for {@link #STALL_SECONDS} seconds, it writes to the log what the render thread and the server's thread are
 * doing, with every lock either holds or waits for and which thread holds that, and once more if the frame is still held
 * at {@link #AGAIN_SECONDS}. Next to nothing each frame: one number written.
 */
final class HangWatch {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris/HangWatch");
	static final int STALL_SECONDS = 10, AGAIN_SECONDS = 40;
	/** When the last frame began (System.nanoTime), written by the render thread. */
	private static volatile long frameBegan;
	private static Thread watcher;

	private HangWatch() {}

	/** A frame begins (the frame's start event). Watching starts with the first, after the game's loading. */
	static void frame() {
		frameBegan = System.nanoTime();
		if (watcher == null)
			start();
	}

	private static synchronized void start() {
		if (watcher != null)
			return;
		frameBegan = System.nanoTime();
		watcher = new Thread(HangWatch::watch, "Aetheris hang watch");
		watcher.setDaemon(true);
		watcher.setPriority(Thread.MIN_PRIORITY);
		watcher.start();
	}

	private static void watch() {
		long toldFor = 0;
		int told = 0;
		while (true) {
			try {
				Thread.sleep(1000);
			} catch (InterruptedException e) {
				return;
			}
			long began = frameBegan, held = (System.nanoTime() - began) / 1_000_000_000L;
			if (began != toldFor) {
				if (told > 0)
					LOGGER.warn("The game drew again after {} seconds without a frame", (began - toldFor) / 1_000_000_000L);
				toldFor = began;
				told = 0;
			}
			if (told == 0 && held >= STALL_SECONDS || told == 1 && held >= AGAIN_SECONDS) {
				told++;
				tell(held);
			}
		}
	}

	private static void tell(long held) {
		StringBuilder out = new StringBuilder(String.format(Locale.ROOT,
			"No frame has begun for %d seconds: what the game's threads are doing (please send this with a report)%n", held));
		try {
			ThreadInfo[] threads = ManagementFactory.getThreadMXBean().dumpAllThreads(true, true);
			for (ThreadInfo thread : threads)
				if (thread.getThreadName().equals("Render thread") || thread.getThreadName().equals("Server thread"))
					describe(out, thread);
			// and every thread that holds a lock one of those two waits for
			for (ThreadInfo thread : threads)
				for (ThreadInfo waiter : threads)
					if ((waiter.getThreadName().equals("Render thread") || waiter.getThreadName().equals("Server thread"))
						&& waiter.getLockOwnerId() == thread.getThreadId())
						describe(out, thread);
		} catch (RuntimeException | Error e) {
			out.append("(the threads could not be read: ").append(e).append(')');
		}
		LOGGER.warn(out.toString());
	}

	private static void describe(StringBuilder out, ThreadInfo thread) {
		out.append(String.format(Locale.ROOT, "\"%s\" %s", thread.getThreadName(), thread.getThreadState()));
		LockInfo lock = thread.getLockInfo();
		if (lock != null)
			out.append(" waiting for ").append(lock).append(thread.getLockOwnerName() != null ? " held by \"" + thread.getLockOwnerName() + "\"" : "");
		out.append(System.lineSeparator());
		StackTraceElement[] stack = thread.getStackTrace();
		MonitorInfo[] monitors = thread.getLockedMonitors();
		for (int i = 0; i < Math.min(stack.length, 60); i++) {
			out.append("    at ").append(stack[i]).append(System.lineSeparator());
			for (MonitorInfo monitor : monitors)
				if (monitor.getLockedStackDepth() == i)
					out.append("      holding ").append(monitor).append(System.lineSeparator());
		}
		for (LockInfo synchronizer : thread.getLockedSynchronizers())
			out.append("    holding ").append(synchronizer).append(System.lineSeparator());
	}
}
