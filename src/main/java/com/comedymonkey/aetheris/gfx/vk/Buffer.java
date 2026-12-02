package com.comedymonkey.aetheris.gfx.vk;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;

/**
 * A buffer with memory of its own. One the CPU writes or reads ({@link BufferUsage#CPU_WRITE_PERSISTENT},
 * {@link BufferUsage#CPU_READ_PERSISTENT}) is in memory both see, coherent, mapped for its whole life: nothing needs
 * flushing. Any other is in the card's own memory.
 */
public class Buffer extends Resource implements GpuBuffer {
	private final BufferDesc desc;
	private final long handle, deviceAddress, mappedAddress;

	Buffer(VulkanDevice owner, VulkanResources.Entry entry, BufferDesc desc, long handle, long deviceAddress, long mappedAddress) {
		super(owner, entry);
		this.desc = desc;
		this.handle = handle;
		this.deviceAddress = deviceAddress;
		this.mappedAddress = mappedAddress;
	}

	public long handle() {
		ensureOpen();
		return handle;
	}

	/** Where it is for shaders and acceleration structure builds; only for a buffer made with that usage. */
	public long deviceAddress() {
		ensureOpen();
		if (deviceAddress == 0)
			throw new IllegalStateException(label() + " was not made to be addressed by the GPU");
		return deviceAddress;
	}

	/** Where the CPU writes or reads it; only for a buffer the CPU writes or reads. */
	public long mappedAddress() {
		ensureOpen();
		if (mappedAddress == 0)
			throw new IllegalStateException(label() + " is not a mapped buffer");
		return mappedAddress;
	}

	@Override
	public long sizeBytes() {
		return desc.sizeBytes();
	}

	@Override
	public BufferUsage usage() {
		return desc.usage();
	}

	@Override
	public ByteBuffer mapped() {
		if (desc.sizeBytes() > Integer.MAX_VALUE)
			throw new IllegalStateException(label() + " is too large to be seen as one ByteBuffer; use mappedAddress");
		return MemoryUtil.memByteBuffer(mappedAddress(), (int) desc.sizeBytes());
	}
}
