package com.comedymonkey.worldrender.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.worldrender.integration.WorldRenderClient;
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
	private void worldrender$buffersRemade(int width, int height, boolean clearError, CallbackInfo ci) {
		WorldRenderClient.targetRemade((RenderTarget) (Object) this);
	}
}
