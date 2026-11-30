package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.SignTexts;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;

/**
 * Marks the game's block entity pass for integration.SignTexts, which takes the signs' text drawn in it (open item E13):
 * the start of the world's drawing; the pass's start, just after the game names it to its profiler ("blockentities");
 * its end, where the game checks its pose stack after the last block entity and before it draws the batches it keeps
 * open (the signs' boards); and the end of the world's drawing. Additive injections only; nothing of the game's is
 * changed.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): should a later NeoForge build move one of
 * these places, this is not applied, SignTexts sees that, and the signs' text is drawn by the game.
 */
@Mixin(LevelRenderer.class)
public abstract class BlockEntityPassMixin {
	@Shadow
	@Final
	private RenderBuffers renderBuffers;

	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void aetheris$levelBegins(CallbackInfo ci) {
		SignTexts.levelBegins();
	}

	@Inject(method = "renderLevel", at = @At(value = "INVOKE_STRING", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V",
		args = "ldc=blockentities", shift = At.Shift.AFTER))
	private void aetheris$blockEntitiesBegin(CallbackInfo ci) {
		SignTexts.passBegins(renderBuffers.bufferSource());
	}

	@Inject(method = "renderLevel", at = @At(value = "INVOKE", ordinal = 1,
		target = "Lnet/minecraft/client/renderer/LevelRenderer;checkPoseStack(Lcom/mojang/blaze3d/vertex/PoseStack;)V"))
	private void aetheris$blockEntitiesEnd(CallbackInfo ci) {
		SignTexts.passEnds();
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void aetheris$levelEnds(CallbackInfo ci) {
		SignTexts.levelEnded();
	}
}
