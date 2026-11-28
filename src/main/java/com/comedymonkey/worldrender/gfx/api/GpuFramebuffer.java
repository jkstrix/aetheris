package com.comedymonkey.worldrender.gfx.api;

/** A set of textures that draws write into. It does not own the textures. */
public interface GpuFramebuffer extends GpuResource {
	int width();

	int height();

	/** Whether the device accepts this combination of textures as a draw target. */
	boolean isComplete();

	/** Why it is not complete, for a log message; "complete" when it is. */
	String status();
}
