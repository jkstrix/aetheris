package com.comedymonkey.aetheris.gfx.vk;

import java.util.List;

/** A descriptor set layout. Made once for each distinct list of bindings; it belongs to the device. */
public final class DescriptorLayout {
	private final long handle;
	private final List<DescriptorBinding> bindings;

	DescriptorLayout(long handle, List<DescriptorBinding> bindings) {
		this.handle = handle;
		this.bindings = bindings;
	}

	public long handle() {
		return handle;
	}

	public List<DescriptorBinding> bindings() {
		return bindings;
	}
}
