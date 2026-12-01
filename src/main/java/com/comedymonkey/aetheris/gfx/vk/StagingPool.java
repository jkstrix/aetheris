package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Where bytes written into the card's own buffers wait for the GPU to copy them (VulkanDevice's writeBuffer): one or
 * more staging buffers of the same size, each filled from the start.
 * <p>
 * Why more than one: when the buffer being filled is full and work the GPU has not yet done still reads it (a batch
 * being gathered, or one sent and not waited for), the device used to wait for its whole queue to go idle before
 * beginning it again, which in the middle of a frame is a stall. Instead the bytes go into another staging buffer that
 * nothing reads, made the first time one is needed; the full one is taken again once the work that reads it is done.
 * In practice that is two buffers at most. A full buffer that nothing reads any longer is simply begun again.
 * <p>
 * Pure bookkeeping, with the buffers given as anything: the device says which are still read by work it has sent.
 */
final class StagingPool<T> {
	private final long capacity;
	private final Supplier<T> make;
	private final List<T> buffers = new ArrayList<>();
	/** The buffers the batch being gathered reads, not yet sent. */
	private final Set<T> batchReads = new LinkedHashSet<>();
	private T current;
	private long at;

	/** @param make makes another staging buffer of {@code capacity} bytes */
	StagingPool(long capacity, Supplier<T> make) {
		this.capacity = capacity;
		this.make = make;
		this.current = make.get();
		buffers.add(current);
	}

	/** The buffer the last {@link #take} placed its bytes in. */
	T buffer() {
		return current;
	}

	/** How many staging buffers have been made. */
	int made() {
		return buffers.size();
	}

	/**
	 * Finds room for some bytes: after those taken before in the current buffer, or at the start of one that nothing
	 * reads when it is full.
	 *
	 * @param bytes    at most the capacity
	 * @param inFlight whether work sent to the GPU and not known to be done reads a buffer
	 * @return where in {@link #buffer()} the bytes go
	 */
	long take(long bytes, Predicate<T> inFlight) {
		if (bytes > capacity)
			throw new IllegalArgumentException(bytes + " bytes are more than a staging buffer holds (" + capacity + ")");
		if (at + bytes > capacity) {
			if (batchReads.contains(current) || inFlight.test(current)) {
				T free = null;
				for (T each : buffers)
					if (!batchReads.contains(each) && !inFlight.test(each)) {
						free = each;
						break;
					}
				if (free == null) {
					free = make.get();
					buffers.add(free);
				}
				current = free;
			}
			at = 0;
		}
		long from = at;
		at += bytes + 3 & ~3L;
		return from;
	}

	/** The batch being gathered now holds a copy from the current buffer. */
	void readByBatch() {
		batchReads.add(current);
	}

	/** The batch is being sent: the buffers it reads, for the device to keep with the submission until it is done. */
	List<T> batchSent() {
		List<T> read = List.copyOf(batchReads);
		batchReads.clear();
		return read;
	}

	/** The GPU has done everything sent: the current buffer is begun again, unless the batch being gathered reads it. */
	void idle() {
		if (!batchReads.contains(current))
			at = 0;
	}
}
