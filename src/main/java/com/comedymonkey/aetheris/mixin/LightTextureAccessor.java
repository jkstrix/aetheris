package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.renderer.LightTexture;

/**
 * Reads the game's light texture as the CPU last made it: sixteen by sixteen colours, block light across and sky light
 * down, by which the game multiplies what it draws. Changes nothing. Used to know how bright the game draws a creature
 * where it is, so that what glows on it is added only as far as the place's light falls short (integration.GlowLayer).
 */
@Mixin(LightTexture.class)
public interface LightTextureAccessor {
	@Accessor("lightPixels")
	NativeImage aetheris$lightPixels();
}
