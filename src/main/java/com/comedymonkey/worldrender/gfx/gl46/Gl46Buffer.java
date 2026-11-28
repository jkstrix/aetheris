package com.comedymonkey.worldrender.gfx.gl46;

import java.nio.ByteBuffer;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL45;

import com.comedymonkey.worldrender.gfx.api.BufferDesc;
import com.comedymonkey.worldrender.gfx.api.BufferUsage;
import com.comedymonkey.worldrender.gfx.api.GpuBuffer;
import com.comedymonkey.worldrender.memory.MemoryBudget;

final class Gl46Buffer implements GpuBuffer {
	private int id;
	private final BufferDesc desc;
	private final ByteBuffer mapped;
	private final MemoryBudget budget;

	Gl46Buffer(int id, BufferDesc desc, ByteBuffer mapped, MemoryBudget budget) {
		this.id = id;
		this.desc = desc;
		this.mapped = mapped;
		this.budget = budget;
	}

	int id() {
		if (id == 0)
			throw new IllegalStateException(desc.label() + " was closed");
		return id;
	}

	@Override
	public String label() {
		return desc.label();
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
		if (mapped == null)
			throw new IllegalStateException(desc.label() + " is not a mapped buffer");
		id();
		return mapped;
	}

	@Override
	public void close() {
		if (id == 0)
			return;
		if (mapped != null)
			GL45.glUnmapNamedBuffer(id);
		GL15.glDeleteBuffers(id);
		id = 0;
		budget.onFree(desc.category(), desc.sizeBytes());
	}
}
