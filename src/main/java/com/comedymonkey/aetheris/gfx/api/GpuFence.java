package com.comedymonkey.aetheris.gfx.api;

/** Marks a point in the GPU's work, to find out later whether it has got that far. */
public interface GpuFence extends GpuResource {
	/** Whether the GPU has finished everything submitted before this fence was made. Never waits. */
	boolean isSignaled();

	/**
	 * Waits until the GPU has finished everything submitted before this fence was made, or until {@code timeoutNanos}
	 * have gone by. For a fence made frames ago, which the GPU has almost always passed already: it then returns at once,
	 * as {@link #isSignaled} does.
	 *
	 * @return whether the GPU got there in time
	 */
	boolean await(long timeoutNanos);
}
