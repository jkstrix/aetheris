package com.comedymonkey.aetheris.gfx.vk;

/** An acceleration structure, inside a buffer's memory (which is the buffer's, and counted there). */
public final class AccelerationStructure extends Resource {
	private final long handle, address;

	AccelerationStructure(VulkanDevice owner, VulkanResources.Entry entry, long handle, long address) {
		super(owner, entry);
		this.handle = handle;
		this.address = address;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}

	/** Where it is, for a top-level structure's instances to refer to it by. */
	public long address() {
		ensureOpen();
		return address;
	}
}
