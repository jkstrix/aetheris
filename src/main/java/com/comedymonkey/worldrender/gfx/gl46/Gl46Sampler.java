package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL33;

import com.comedymonkey.worldrender.gfx.api.GpuSampler;

final class Gl46Sampler implements GpuSampler {
	int id;
	private final String label;

	Gl46Sampler(int id, String label) {
		this.id = id;
		this.label = label;
	}

	@Override
	public String label() {
		return label;
	}

	@Override
	public void close() {
		if (id == 0)
			return;
		GL33.glDeleteSamplers(id);
		id = 0;
	}
}
