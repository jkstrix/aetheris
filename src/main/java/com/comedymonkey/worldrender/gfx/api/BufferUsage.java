package com.comedymonkey.worldrender.gfx.api;

/** How a buffer's contents get there, which decides how the device creates it. */
public enum BufferUsage {
	/** Filled by copies from other buffers or by the GPU itself; the CPU never writes it directly. */
	GPU_ONLY,
	/** Written by the CPU through {@link GpuBuffer#mapped()}, which stays valid for the buffer's life. */
	CPU_WRITE_PERSISTENT,
	/** Small and rewritten through {@link GfxDevice#writeBuffer}; read back through {@link GfxDevice#readBuffer}. */
	DYNAMIC
}
