package com.comedymonkey.aetheris.gfx.vk;

/** A compute pipeline and its layout. Built once for each shader and layout; it belongs to the device. */
public final class ComputePipeline {
	private final long handle, layout;

	ComputePipeline(long handle, long layout) {
		this.handle = handle;
		this.layout = layout;
	}

	public long handle() {
		return handle;
	}

	/** The pipeline layout, for binding descriptor sets and pushing constants. */
	public long layout() {
		return layout;
	}
}
