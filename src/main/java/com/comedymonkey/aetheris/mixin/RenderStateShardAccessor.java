package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.renderer.RenderStateShard;

/**
 * Reads the name a render type (or any piece of render state) was made with, which the game keeps to itself: "solid",
 * "entity_cutout", "beacon_beam", "text". Changes nothing. Used to tell which of what a block entity's renderer draws
 * is a solid shape that stops light (integration.BlockEntityCapture).
 */
@Mixin(RenderStateShard.class)
public interface RenderStateShardAccessor {
	@Accessor("name")
	String aetheris$name();
}
