package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.EntityShadows;
import com.mojang.blaze3d.platform.GlStateManager;

/**
 * While the entities are being drawn into their shadow map, no other framebuffer may be bound for drawing by way of
 * the game's state manager. {@link RenderTargetMixin} stops the game's own render targets being bound then; other
 * mods' ways of drawing entities (Veil's, which Sable and the owner's mod draw through) bind framebuffers of their own
 * and bind the game's back afterwards by this method, and what was drawn after that went to the screen: creatures
 * far off appeared on it as flat dark shapes in mid air, coming and going as the map was redrawn. Outside that pass
 * the game's code runs as before.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
	@Inject(method = "_glBindFramebuffer", at = @At("HEAD"), cancellable = true)
	private static void aetheris$keepShadowTarget(int target, int framebuffer, CallbackInfo ci) {
		if (EntityShadows.holdsTarget(target, framebuffer))
			ci.cancel();
	}
}
