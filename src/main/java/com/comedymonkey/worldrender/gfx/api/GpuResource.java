package com.comedymonkey.worldrender.gfx.api;

/** Something that holds GPU memory until it is closed. Closing twice is harmless. */
public interface GpuResource extends AutoCloseable {
	/** The name it was created with, shown in graphics debuggers and error messages. */
	String label();

	@Override
	void close();
}
