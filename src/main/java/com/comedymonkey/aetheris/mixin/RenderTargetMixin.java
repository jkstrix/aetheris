package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.TargetTextures;
import com.mojang.blaze3d.pipeline.RenderTarget;

/**
 * Tells the engine when the game has remade a render target's textures. The game does so not only when the window
 * changes size but also, at the same size, when the interface's scale changes; the new textures can be given the very
 * numbers the old ones had, so the engine cannot tell by looking at the numbers. Additive: the game's own code runs as
 * before.
 * <p>
 * Also gives the mod the target's texture identifiers, which the game keeps protected ({@link TargetTextures}), and
 * tells it before a target's textures are destroyed, so that the main target is never destroyed while it is lending
 * itself the textures of the smaller one the world is drawn into (integration.RenderSize).
 */
@Mixin(RenderTarget.class)
public abstract class RenderTargetMixin implements TargetTextures {
	@Shadow
	protected int colorTextureId;
	@Shadow
	protected int depthBufferId;

	@Inject(method = "createBuffers", at = @At("TAIL"))
	private void aetheris$buffersRemade(int width, int height, boolean clearError, CallbackInfo ci) {
		AetherisClient.targetRemade((RenderTarget) (Object) this);
	}

	@Inject(method = "destroyBuffers", at = @At("HEAD"))
	private void aetheris$buffersToBeDestroyed(CallbackInfo ci) {
		AetherisClient.targetToBeDestroyed((RenderTarget) (Object) this);
	}

	@Override
	public int aetheris$colourTexture() {
		return colorTextureId;
	}

	@Override
	public int aetheris$depthTexture() {
		return depthBufferId;
	}

	@Override
	public void aetheris$setTextures(int colour, int depth) {
		colorTextureId = colour;
		depthBufferId = depth;
	}
}
