package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

/**
 * Reads which texture a render type's state binds and how it blends, which the game keeps to itself. Changes nothing
 * (integration.TextureLooks, integration.GlowMarks).
 */
@Mixin(RenderType.CompositeState.class)
public interface CompositeStateAccessor {
	@Accessor("textureState")
	RenderStateShard.EmptyTextureStateShard aetheris$textureState();

	@Accessor("transparencyState")
	RenderStateShard.TransparencyStateShard aetheris$transparencyState();
}
