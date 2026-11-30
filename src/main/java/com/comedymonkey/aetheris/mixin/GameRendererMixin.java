package com.comedymonkey.aetheris.mixin;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.comedymonkey.aetheris.integration.AetherisClient;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;

/**
 * Tells the engine when the game has drawn the player's hand, so the hand can be put in the same light as the world
 * behind it. The game clears the frame's depth just before drawing the hand, so afterwards the hand is exactly what
 * has a depth. Additive: the game's own drawing runs as before.
 * <p>
 * Also moves the far limit of the game's view out while the engine draws far terrain, so that everything drawn into the
 * frame, the game's and the engine's, shares one projection and one depth. The limit is only ever moved outwards.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
	@Inject(method = "getDepthFar", at = @At("RETURN"), cancellable = true)
	private void aetheris$farLimit(CallbackInfoReturnable<Float> cir) {
		float wanted = AetherisClient.farLimit();
		if (wanted > cir.getReturnValueF())
			cir.setReturnValue(wanted);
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
