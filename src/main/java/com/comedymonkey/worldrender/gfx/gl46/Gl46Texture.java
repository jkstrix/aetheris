package com.comedymonkey.worldrender.gfx.gl46;

import org.lwjgl.opengl.GL11;

import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.memory.MemoryBudget;

final class Gl46Texture implements GpuTexture {
	private int id;
	private final String label;
	private final int width, height;
	private final TextureFormat format;
	/** What it was created from; null for a texture that belongs to someone else. */
	private final TextureDesc owned;
	private final MemoryBudget budget;

	Gl46Texture(int id, String label, int width, int height, TextureFormat format, TextureDesc owned, MemoryBudget budget) {
		this.id = id;
		this.label = label;
		this.width = width;
		this.height = height;
		this.format = format;
		this.owned = owned;
		this.budget = budget;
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
	public int width() {
		return width;
	}

	@Override
	public int height() {
		return height;
	}

	@Override
	public TextureFormat format() {
		return format;
	}

	@Override
	public boolean owned() {
		return owned != null;
	}

	@Override
	public void close() {
		if (id == 0)
			return;
		if (owned != null) {
			GL11.glDeleteTextures(id);
			budget.onFree(owned.category(), owned.sizeBytes());
		}
		id = 0;
	}
}
