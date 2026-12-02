package com.comedymonkey.aetheris.mixin;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.HandRelight;
import com.comedymonkey.aetheris.integration.PortalCrossing;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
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
 * <p>
 * And, while the Portal Crossing replaces a Nether portal's effects, leaves out the game's wobble; see
 * {@link #aetheris$noWobble}.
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
	 * <p>
	 * This is also where the world starts to be drawn at its render size, when that is smaller than the window (stage
	 * U3, integration.RenderSize): the main target lends itself a smaller target's textures from here until the hand.
	 */
	@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;resetProjectionMatrix(Lorg/joml/Matrix4f;)V"))
	private void aetheris$jitter(DeltaTracker delta, CallbackInfo ci, @Local(ordinal = 0) Matrix4f projection) {
		AetherisClient.worldProjection(projection);
	}

	/**
	 * The world is drawn, and the hand, and the entity outlines and whatever post-processing follows them (the game's,
	 * and Veil's, which it runs after the outlines): the game is about to bind the main target for the interface. The
	 * world is brought up to the window's size here (the temporal upscaler, or a plain stretch from the render size) and
	 * the main target is itself again. Everything before this in the frame is at the render size, the hand too, so that
	 * what Veil draws for the hand and after it agrees with what it drew for the world, and none of Veil's buffers need
	 * be remade within a frame (integration.RenderSize, compat.veil.VeilSizes). This {@code bindWrite} is the only one
	 * in {@code render}, and it is reached only when the world was drawn.
	 */
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;bindWrite(Z)V"))
	private void aetheris$worldFinished(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
		AetherisClient.worldFinished();
	}

	/**
	 * The strength of the game's wobble, which it interpolates between the player's last tick and this one
	 * ({@code Mth.lerp(partialTick, oSpinningEffectIntensity, spinningEffectIntensity)}, the only {@code Mth.lerp} in
	 * {@code renderLevel}) and, when above nothing, warps the projection by. While the Portal Crossing replaces the
	 * portal's effects (docs/phases/16-the-portal-crossing.md) the strength is taken as nothing, so the projection is left
	 * as it is; with the Confusion effect, or the crossing off, the game's own value goes on untouched. Not required: if
	 * this does not apply, the game's wobble simply stays.
	 */
	@ModifyExpressionValue(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;lerp(FFF)F"), require = 0)
	private float aetheris$noWobble(float strength) {
		return PortalCrossing.wobble(strength);
	}

	/** The window has changed size: the game has resized its targets and post chains to it, so the world's own sizes are set again. */
	@Inject(method = "resize", at = @At("TAIL"))
	private void aetheris$resized(int width, int height, CallbackInfo ci) {
		AetherisClient.windowResized();
	}

	@Inject(method = "renderItemInHand", at = @At("HEAD"))
	private void aetheris$handToBeDrawn(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
		HandRelight.toBeDrawn();
	}

	/**
	 * The hands are drawn and the screen's overlays (the inside of water, of a block, fire) are next. Motion blur marks the
	 * hand here (integration.MotionBlurring), while the depth the hands were drawn into holds them alone: the overlays come
	 * after and can leave a depth over the whole screen. Reached only in first person when not sleeping, as the overlays
	 * are; in any other frame the game draws no hand.
	 */
	@Inject(method = "renderItemInHand", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ScreenEffectRenderer;renderScreenEffect(Lnet/minecraft/client/Minecraft;Lcom/mojang/blaze3d/vertex/PoseStack;)V"))
	private void aetheris$handsDrawn(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
		HandRelight.handsDrawn(camera);
	}

	@Inject(method = "renderItemInHand", at = @At("RETURN"))
	private void aetheris$handDrawn(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
		HandRelight.finished(camera);
	}
}
