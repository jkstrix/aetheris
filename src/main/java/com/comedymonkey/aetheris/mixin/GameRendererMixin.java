package com.comedymonkey.aetheris.mixin;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;

/**
 * Tells the engine when the game has drawn the player's hand, so the hand can be put in the same light as the world
 * behind it. The game clears the frame's depth just before drawing the hand, so afterwards the hand is exactly what
 * has a depth. Additive: the game's own drawing runs as before.
 * <p>
 * Also moves the far limit of the game's view out while the engine draws far terrain, so that everything drawn into the
 * frame, the game's and the engine's, shares one projection and one depth. The limit is only ever moved outwards.
 * <p>
 * And, with jitter on (docs/architecture/13-upscaling-and-frame-generation.md, stage U1), shifts the world's projection
 * by a fraction of a pixel just before the game makes it the projection of the frame; see {@link #aetheris$jitter}.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
	@Inject(method = "getDepthFar", at = @At("RETURN"), cancellable = true)
	private void aetheris$farLimit(CallbackInfoReturnable<Float> cir) {
		float wanted = AetherisClient.farLimit();
		if (wanted > cir.getReturnValueF())
			cir.setReturnValue(wanted);
	}

	/**
	 * The game has finished the world's projection (the perspective, view bobbing and the hurt tilt folded into it, and
	 * the nausea warp) and is about to make it the frame's projection and hand the same object to
	 * {@code LevelRenderer.renderLevel} and to the {@code AFTER_LEVEL} stage. The engine shifts that object in place by
	 * this frame's jitter, so the game, the engine and every other mod draw the world with one shift. Nothing is
	 * redirected: the call goes on with the same object. The hand is drawn later with a projection the game makes afresh
	 * ({@code renderItemInHand}), the game's own culling with another made afresh ({@code prepareCullFrustum}), and the
	 * interface with its own flat one, so none of those is shifted.
	 */
	@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;resetProjectionMatrix(Lorg/joml/Matrix4f;)V"))
	private void aetheris$jitter(DeltaTracker delta, CallbackInfo ci, @Local(ordinal = 0) Matrix4f projection) {
		AetherisClient.jitterProjection(projection);
	}

	@Inject(method = "renderItemInHand", at = @At("HEAD"))
	private void aetheris$handToBeDrawn(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
		AetherisClient.handToBeDrawn();
	}

	@Inject(method = "renderItemInHand", at = @At("RETURN"))
	private void aetheris$handDrawn(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
		AetherisClient.handDrawn(camera);
	}
}
