package com.comedymonkey.aetheris.gfx.vk;

/** A pool of queries of one kind, which commands write their answers into and the CPU reads them back from. */
public final class QueryPool extends Resource {
	private final long handle;

	QueryPool(VulkanDevice owner, VulkanResources.Entry entry, long handle) {
		super(owner, entry);
		this.handle = handle;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}
}
