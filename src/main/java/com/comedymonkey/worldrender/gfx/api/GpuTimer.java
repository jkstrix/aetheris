package com.comedymonkey.worldrender.gfx.api;

import java.util.OptionalLong;

/**
 * Measures how long the GPU spends between {@link #begin} and {@link #end}. The answer arrives a few frames later;
 * asking never waits for it. Timers may be nested inside one another.
 */
public interface GpuTimer extends GpuResource {
	void begin();

	void end();

	/** The oldest finished measurement in nanoseconds that hasn't been returned yet, if one is ready. */
	OptionalLong poll();
}
