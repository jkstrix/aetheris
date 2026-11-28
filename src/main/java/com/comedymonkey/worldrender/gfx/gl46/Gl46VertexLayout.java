package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL30;

import com.comedymonkey.worldrender.gfx.api.GpuVertexLayout;

/** A vertex array object describing one vertex layout; the buffers are attached to it at each draw. */
final class Gl46VertexLayout implements GpuVertexLayout {
	int id;
	final int stride;
	private final String label;

	Gl46VertexLayout(int id, int stride, String label) {
		this.id = id;
		this.stride = stride;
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
		GL30.glDeleteVertexArrays(id);
		id = 0;
	}
}
