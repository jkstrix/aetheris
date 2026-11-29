package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL30;

import com.comedymonkey.worldrender.gfx.api.GpuFramebuffer;

final class Gl46Framebuffer implements GpuFramebuffer {
	private int id;
	private final String label;
	private final int status, width, height;
	/** The part of it that draws and depth clears are limited to. */
	int regionX, regionY, regionWidth, regionHeight;

	Gl46Framebuffer(int id, String label, int status, int width, int height) {
		this.id = id;
		this.label = label;
		this.status = status;
		this.width = width;
		this.height = height;
		this.regionWidth = width;
		this.regionHeight = height;
	}

	@Override
	public int width() {
		return width;
	}

	@Override
	public int height() {
		return height;
	}

	int id() {
		if (id == 0)
			throw new IllegalStateException(label + " was closed");
		return id;
	}

	@Override
	public String label() {
		return label;
	}

	@Override
	public boolean isComplete() {
		return status == GL30.GL_FRAMEBUFFER_COMPLETE;
	}

	@Override
	public String status() {
		return Gl46Formats.framebufferStatus(status);
	}

	@Override
	public void close() {
		if (id == 0)
			return;
		GL30.glDeleteFramebuffers(id);
		id = 0;
	}
}
