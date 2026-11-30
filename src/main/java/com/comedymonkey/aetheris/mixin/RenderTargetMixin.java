package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.mojang.blaze3d.pipeline.RenderTarget;

/**
 * Tells the engine when the game has remade a render target's textures. The game does so not only when the window
 * changes size but also, at the same size, when the interface's scale changes; the new textures can be given the very
 * numbers the old ones had, so the engine cannot tell by looking at the numbers. Additive: the game's own code runs as
 * before.
 */
@Mixin(RenderTarget.class)
public abstract class RenderTargetMixin {
	@Inject(method = "createBuffers", at = @At("TAIL"))
	private void aetheris$buffersRemade(int width, int height, boolean clearError, CallbackInfo ci) {
		AetherisClient.targetRemade((RenderTarget) (Object) this);
	}

	/**
	 * While the entities are being drawn into their shadow map, nothing may bind another target for drawing. Some of the
	 * game's ways of drawing (item entities, translucent things, weather) finish by binding the game's main target, so
	 * that whatever was drawn after them in the same batch went to the screen: creatures many blocks away appeared on it
	 * as flat black shapes seen from the sun's or moon's side, coming and going as the map was redrawn (the owner:
	 * "strange entity shadow flickering ... entities I can't see and are many blocks away from me"). The bind is turned
	 * into a bind of the shadow map; outside that pass the game's code runs as before.
	 */
	@Inject(method = "bindWrite", at = @At("HEAD"), cancellable = true)
	private void aetheris$keepShadowTarget(boolean setViewport, CallbackInfo ci) {
		if (com.comedymonkey.aetheris.integration.EntityShadows.keepTarget())
			ci.cancel();
	}
}
