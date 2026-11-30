package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.renderer.LightTexture;

/**
 * Marks what is drawn at full brightness, so the engine can tell it from what is merely well lit. A thing that gives
 * off light is drawn by its maker with {@link LightTexture#FULL_BRIGHT} (a lamp's lit lens, a glowing creature's
 * eyes): the corner of the game's light texture that stands for it is given an alpha a shade under whole, which the
 * game's shaders (and Flywheel's) multiply into what they draw, and the engine reads it back from the frame
 * (foreign/light.frag). The difference is too small to see. Only while the engine is drawing; with it off the light texture is the game's own.
 */
@Mixin(LightTexture.class)
public abstract class LightTextureMixin {
	@Shadow
	@Final
	private NativeImage lightPixels;

	@Inject(method = "updateLightTexture", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/DynamicTexture;upload()V"))
	private void aetheris$markFullBright(float partialTick, CallbackInfo ci) {
		if (AetherisClient.controller() != null && AetherisClient.controller().isActive())
			lightPixels.setPixelRGBA(15, 15, lightPixels.getPixelRGBA(15, 15) & 0x00FFFFFF | AetherisClient.FULL_BRIGHT_MARK << 24);
	}
}
