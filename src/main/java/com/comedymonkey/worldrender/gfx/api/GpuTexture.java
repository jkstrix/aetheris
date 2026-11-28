package com.comedymonkey.worldrender.gfx.api;

/** A 2D texture on the GPU. */
public interface GpuTexture extends GpuResource {
	int width();

	int height();

	TextureFormat format();

	/**
	 * False for a texture the engine was given by someone else ({@link GfxDevice#importTexture}): closing it releases
	 * nothing, and it is not counted against any memory budget.
	 */
	boolean owned();
}
