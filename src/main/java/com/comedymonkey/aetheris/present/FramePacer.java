package com.comedymonkey.aetheris.present;

/**
 * The thread that shows frames while frame generation is on (docs/phases/12-frame-generation.md, "The pacing"). The
 * frame generation guide asks for it: the real frame is to be shown "at the correct time to achieve equal time intervals
 * between frames. This typically requires you to present asynchronously from the main render thread" (section 7).
 * <p>
 * The render thread hands it one job a frame ({@link #hand}): a set of {@link GeneratedFrames}'s outputs, already
 * submitted to the GPU, and whether a frame was generated in it. For each job the thread:
 * <ol>
 * <li>waits on the CPU until the GPU has finished the set's work (its fence), so the generated frame is shown "as soon
 * as EvaluateFeature completes", and finds whether NGX left interpolation out (then there is nothing to show but the
 * real frame, which is the same picture);</li>
 * <li>shows the generated frame: acquires a swapchain image, blits the frame into it and presents it;</li>
 * <li>waits until half the time between drawn frames has gone by ({@link FramePacing#realAt}), or until the next job
 * comes, whichever is first;</li>
 * <li>shows the real frame the same way, and lets go of the set.</li>
 * </ol>
 * A job with no generated frame (a frame frame generation did not run on) is shown at once.
 * <p>
 * Who waits where: the render thread waits in {@link #hand} only when the thread has not yet taken the last job, and
 * before submitting work on a set only until the thread has let go of that set ({@link #awaitSet}), which with two sets
 * is the job before last; so it is held back only when presenting falls more than a frame behind, which is what keeps
 * the frames drawn to half the screen's refresh with vertical sync on. The thread waits on the set's fence, on the
 * swapchain for an image (as the render thread did before), in presenting (which blocks under first-in first-out as a
 * vertical-synced swap does), and for the pacing time.
 * <p>
 * What it shares with the render thread: the device's one queue, which every submission and presentation on it holds
 * the device's queue lock for ({@link VulkanDevice#submit}, {@link VulkanDevice#present}), as Vulkan's external
 * synchronisation of a queue requires; the swapchain, which while this thread runs only it acquires from and presents to
 * (the render thread makes it again only after {@link #drain} has found this thread idle, and the lock round handing
 * jobs over makes what the render thread did before visible here); and a set's images, which only one of the two touches
 * at a time ({@link #awaitSet}). Everything this thread records is in a command pool of its own. NGX is never called here.
 * <p>
 * A failure on the thread (Vulkan losing the surface or the device, the swapchain giving no image for many frames
 * running) stops it; the render thread finds it at its next frame ({@link #failure}) and gives presenting through Vulkan
 * up, as for any presenting failure.
 */
final class FramePacer implements AutoCloseable {
	/** What showing a picture means; the presenter's, run on this thread only. */
	interface Screen {
		/**
		 * Waits until the GPU has finished set {@code set}'s work.
		 *
		 * @return whether a frame was generated in it that is not the real one
		 */
		boolean finished(int set);

		/**
		 * Shows set {@code set}'s generated frame or its real one: acquires a swapchain image, blits the frame in and presents.
		 *
		 * @return whether it was handed to the presentation engine (false when the swapchain had no image to give)
		 */
		boolean show(int set, boolean generatedFrame);
	}

	/** One frame handed over: its set, whether a frame was generated in it, and when it was handed over. */
	record Job(int set, boolean generated, long handedOver) {}

	private final Screen screen;
	private final FramePacing pacing;
	private final Thread thread;
	private final Object lock = new Object();
	private final boolean[] held = new boolean[GeneratedFrames.SETS];
	private Job pending;
	private boolean busy, stopping;
	private volatile Throwable failure;

	FramePacer(Screen screen, FramePacing pacing) {
		this.screen = screen;
		this.pacing = pacing;
		this.thread = new Thread(this::run, "Aetheris frame pacer");
		thread.setDaemon(true);
		thread.start();
	}

	/**
	 * Waits until this thread has let go of a set, so the render thread may submit new work on it. Returns at once once
	 * the thread has failed or is stopping.
	 */
	void awaitSet(int set) {
		synchronized (lock) {
			while (held[set] && failure == null && !stopping)
				waitOn();
		}
	}

	/** Hands a frame over; waits only while the thread has not yet taken the one before. */
	void hand(Job job) {
		synchronized (lock) {
			while (pending != null && failure == null && !stopping)
				waitOn();
			if (failure != null || stopping)
				return;
			held[job.set()] = true;
			pending = job;
			pacing.handedOver(job.handedOver());
			lock.notifyAll();
		}
	}

	/** Waits until the thread has nothing handed over and nothing in hand: for the render thread to touch the swapchain. */
	void drain() {
		synchronized (lock) {
			while ((pending != null || busy) && failure == null && !stopping)
				waitOn();
		}
	}

	/** Why the thread stopped, or null while it runs. */
	Throwable failure() {
		return failure;
	}

	private void run() {
		try {
			while (true) {
				Job job;
				synchronized (lock) {
					while (pending == null && !stopping)
						lock.wait();
					if (stopping)
						return;
					job = pending;
					pending = null;
					busy = true;
					lock.notifyAll();
				}
				show(job);
				synchronized (lock) {
					held[job.set()] = false;
					busy = false;
					lock.notifyAll();
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException | Error e) {
			failure = e;
		} finally {
			synchronized (lock) {
				busy = false;
				pending = null;
				java.util.Arrays.fill(held, false);
				lock.notifyAll();
			}
		}
	}

	/** One job: the generated frame as soon as it is made, then the real one half a frame's time later. */
	private void show(Job job) throws InterruptedException {
		boolean generated = screen.finished(job.set()) && job.generated();
		if (generated && screen.show(job.set(), true)) {
			long shownAt = System.nanoTime();
			pacing.shown(shownAt, true);
			long realAt = pacing.realAt(shownAt);
			// (the next job's arrival cuts the wait short: then this real frame is late already)
			synchronized (lock) {
				for (long left = realAt - System.nanoTime(); left > 0 && pending == null && !stopping; left = realAt - System.nanoTime())
					lock.wait(left / 1_000_000, (int) (left % 1_000_000));
			}
		}
		if (screen.show(job.set(), false)) {
			long now = System.nanoTime();
			pacing.shown(now, false);
			pacing.realShown(now, job.handedOver());
		}
	}

	private void waitOn() {
		try {
			lock.wait();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while waiting for the frame pacer");
		}
	}

	/** Stops the thread after the job in hand, and waits for it. Jobs handed over and not taken are dropped. */
	@Override
	public void close() {
		synchronized (lock) {
			stopping = true;
			lock.notifyAll();
		}
		try {
			thread.join(5_000);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** Whether the thread has finished (after {@link #close} or a failure). */
	boolean stopped() {
		return !thread.isAlive();
	}
}
