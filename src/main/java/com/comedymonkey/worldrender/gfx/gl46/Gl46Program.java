package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL20;

import com.comedymonkey.worldrender.gfx.api.GpuProgram;

final class Gl46Program implements GpuProgram {
	int id;
	private final String label;

	Gl46Program(int id, String label) {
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
		GL20.glDeleteProgram(id);
		id = 0;
	}
}
