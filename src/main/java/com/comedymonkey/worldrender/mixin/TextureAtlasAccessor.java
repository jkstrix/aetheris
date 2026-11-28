package com.comedymonkey.worldrender.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.renderer.texture.TextureAtlas;

/** Reads the size of a texture atlas and how many times it is halved, which the game keeps to itself. Changes nothing. */
@Mixin(TextureAtlas.class)
public interface TextureAtlasAccessor {
	@Accessor("width")
	int worldrender$width();

	@Accessor("height")
	int worldrender$height();

	@Accessor("mipLevel")
	int worldrender$mipLevel();
}
