package com.comedymonkey.aetheris.gfx.vk;

import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;

/**
 * A texture as the engine describes one: an image and a view of it, kept in the general layout from the moment it is
 * made, in which it can be sampled, written as an image and handed to OpenGL alike.
 */
public class Texture extends Resource implements GpuTexture {
	private final TextureDesc desc;
	public final Image image;
	public final ImageView view;

	Texture(VulkanDevice owner, VulkanResources.Entry entry, TextureDesc desc, Image image, ImageView view) {
		super(owner, entry);
		this.desc = desc;
		this.image = image;
		this.view = view;
	}

	@Override
	public int width() {
		return desc.width();
	}

	@Override
	public int height() {
		return desc.height();
	}

	@Override
	public TextureFormat format() {
		return desc.format();
	}

	@Override
	public boolean owned() {
		return true;
	}
}
