package com.comedymonkey.worldrender.gfx.api;

import com.comedymonkey.worldrender.memory.MemoryCategory;

/**
 * What a 2D texture is: its size, format, mip levels, and which memory budget pays for it.
 *
 * @param mipLevels 1 for no mip chain
 */
public record TextureDesc(String label, int width, int height, TextureFormat format, int mipLevels, MemoryCategory category) {
	public TextureDesc {
		if (width <= 0 || height <= 0)
			throw new IllegalArgumentException("texture size must be positive: " + width + "x" + height);
		if (mipLevels < 1)
			throw new IllegalArgumentException("a texture has at least one mip level: " + mipLevels);
	}

	/** A texture with no mip chain. */
	public static TextureDesc of(String label, int width, int height, TextureFormat format, MemoryCategory category) {
		return new TextureDesc(label, width, height, format, 1, category);
	}

	/** The memory all its mip levels take. */
	public long sizeBytes() {
		long total = 0;
		int w = width, h = height;
		for (int level = 0; level < mipLevels; level++) {
			total += (long) w * h * format.bytesPerPixel();
			w = Math.max(1, w / 2);
			h = Math.max(1, h / 2);
		}
		return total;
	}
}
