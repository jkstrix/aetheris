package com.comedymonkey.worldrender.gfx.api;

/** Marks a point in the GPU's work, to find out later whether it has got that far. */
public interface GpuFence extends GpuResource {
	/** Whether the GPU has finished everything submitted before this fence was made. Never waits. */
	boolean isSignaled();
}
