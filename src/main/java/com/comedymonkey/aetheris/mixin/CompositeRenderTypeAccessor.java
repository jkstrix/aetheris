package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.renderer.RenderType;

/**
 * Reads the pieces of state a render type of the usual kind was made from (its texture among them), which the game keeps
 * to itself. Changes nothing. Used to find the texture a creature's or a block entity's quads are drawn with, for the ray
 * tracer to know their colour (integration.TextureLooks).
 */
@Mixin(targets = "net.minecraft.client.renderer.RenderType$CompositeRenderType")
public interface CompositeRenderTypeAccessor {
	@Accessor("state")
	RenderType.CompositeState aetheris$state();
}
