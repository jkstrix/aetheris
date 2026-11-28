package com.comedymonkey.worldrender.memory;

import java.util.ArrayDeque;

/**
 * Space for data on its way to the GPU, used in a circle: each frame writes after the last, and a frame's space is
 * reused only once the GPU has finished reading it (its owner calls {@link #releaseOldestFrame} when that frame's
 * fence has signalled). An allocation never wraps around the end; it moves to the start instead.
 * <p>
 * Knows nothing about what the space is. Not thread-safe.
 */
public final class RingAllocator {
	/** Returned by {@link #allocate} when the space still in use by earlier frames is in the way. */
	public static final long NO_SPACE = -1;

	private final long capacity;
	/** Where the next allocation starts. */
	private long head;
	/** Bytes in use: sealed frames plus the frame being written, including space skipped at the end. */
	private long inUse;
	/** Bytes taken by the frame being written. */
	private long currentFrameBytes;
	/** Bytes each sealed, unreleased frame holds, oldest first. */
	private final ArrayDeque<Long> sealedFrames = new ArrayDeque<>();

	public RingAllocator(long capacity) {
		if (capacity <= 0)
			throw new IllegalArgumentException("capacity must be positive: " + capacity);
		this.capacity = capacity;
	}

	/**
	 * A range of {@code size} bytes at a multiple of {@code alignment}, for the frame being written.
	 *
	 * @return its offset, or {@link #NO_SPACE} when earlier frames must be released first
	 */
	public long allocate(long size, long alignment) {
		if (size <= 0 || size > capacity)
			throw new IllegalArgumentException("size must be 1.." + capacity + ": " + size);
		if (alignment <= 0)
			throw new IllegalArgumentException("alignment must be positive: " + alignment);
		long start = alignUp(head, alignment);
		long skipped = start - head;
		if (start + size > capacity) {
			// doesn't fit before the end: the rest of the ring is skipped and it goes at the start
			skipped = capacity - head;
			start = 0;
		}
		long cost = skipped + size;
		if (inUse + cost > capacity)
			return NO_SPACE;
		head = start + size == capacity ? 0 : start + size;
		inUse += cost;
		currentFrameBytes += cost;
		return start;
	}

	/** Ends the frame being written. Its space stays in use until {@link #releaseOldestFrame} reaches it. */
	public void sealFrame() {
		sealedFrames.addLast(currentFrameBytes);
		currentFrameBytes = 0;
	}

	/** Frees the oldest sealed frame's space: the GPU has finished with it. */
	public void releaseOldestFrame() {
		Long bytes = sealedFrames.pollFirst();
		if (bytes == null)
			throw new IllegalStateException("no sealed frame to release");
		inUse -= bytes;
	}

	public int sealedFrameCount() {
		return sealedFrames.size();
	}

	public long capacity() {
		return capacity;
	}

	public long inUseBytes() {
		return inUse;
	}

	private static long alignUp(long value, long alignment) {
		long remainder = value % alignment;
		return remainder == 0 ? value : value + alignment - remainder;
	}
}
