package com.comedymonkey.aetheris.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.resources.ResourceLocation;

/**
 * Asks a render type's texture state which texture it binds first (the game's own question, asked for its cut-out
 * outlines), which the game keeps to itself. Changes nothing (integration.TextureLooks).
 */
@Mixin(RenderStateShard.EmptyTextureStateShard.class)
public interface TextureStateShardAccessor {
	@Invoker("cutoutTexture")
	Optional<ResourceLocation> aetheris$cutoutTexture();
}
