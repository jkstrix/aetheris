package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.renderer.texture.TextureAtlas;

/** Reads the size of a texture atlas and how many times it is halved, which the game keeps to itself. Changes nothing. */
@Mixin(TextureAtlas.class)
public interface TextureAtlasAccessor {
	@Accessor("width")
	int aetheris$width();

	@Accessor("height")
	int aetheris$height();

	@Accessor("mipLevel")
	int aetheris$mipLevel();
}
