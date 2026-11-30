package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.SignTexts;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.SignRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.phys.Vec3;

/**
 * Lets the engine draw a sign's text in the game's place (integration.SignTexts, open item E13): where the game's
 * renderer for signs (and hanging signs, which inherit it) is about to draw a face's text, the engine takes it if it can,
 * with the matrix the game would draw it with (made here by the game's own {@code translateSignText}, on a pose pushed
 * and popped again) and the game's own test of whether the outline is drawn now; and the game then does not draw it. The
 * board is drawn by the game as ever. When the engine does not take the face, the game's method runs as it is, its pose
 * stack as it found it.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON), and the injection is not required: should a
 * later NeoForge build change the method, nothing here runs, and the game draws the signs' text as it does.
 */
@Mixin(SignRenderer.class)
public abstract class SignRendererMixin {
	@Shadow
	@Final
	private Font font;

	@Shadow
	private void translateSignText(PoseStack pose, boolean front, Vec3 offset) {
		throw new AssertionError();
	}

	@Shadow
	Vec3 getTextOffset() {
		throw new AssertionError();
	}

	@Shadow
	static boolean isOutlineVisible(BlockPos pos, int colour) {
		throw new AssertionError();
	}

	@Inject(method = "renderSignText", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$engineDrawsText(BlockPos pos, SignText text, PoseStack pose, MultiBufferSource buffers, int light, int lineHeight, int maxWidth,
		boolean front, CallbackInfo ci) {
		if (!SignTexts.takes(this))
			return;
		// (as renderSignText decides it: the outline is drawn for glowing text only, by the game's own test)
		boolean outlined = text.hasGlowingText() && isOutlineVisible(pos, text.getColor().getTextColor());
		pose.pushPose();
		translateSignText(pose, front, getTextOffset());
		boolean taken = SignTexts.take(buffers, font, text, pose.last().pose(), light, lineHeight, maxWidth, outlined);
		pose.popPose();
		if (taken)
			ci.cancel();
	}
}
