package com.comedymonkey.worldrender.gfx.api;

import java.util.List;

/**
 * The textures a set of draws writes into: colour targets in output order, and optionally depth.
 *
 * @param depth null for none; a depth-stencil texture attaches as both
 */
public record FramebufferDesc(String label, List<GpuTexture> colors, GpuTexture depth) {
	public FramebufferDesc {
		colors = List.copyOf(colors);
		for (GpuTexture color : colors)
			if (color.format().kind() != TextureFormat.Kind.COLOR)
				throw new IllegalArgumentException(color.label() + " is not a colour texture");
		if (depth != null && depth.format().kind() == TextureFormat.Kind.COLOR)
			throw new IllegalArgumentException(depth.label() + " is not a depth texture");
		if (colors.isEmpty() && depth == null)
			throw new IllegalArgumentException("a framebuffer needs at least one texture");
	}
}
