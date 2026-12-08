package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.ItemGlow;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * Tells integration.ItemGlow of each item the game draws: how it is to be seen, and each model's faces as they have been
 * drawn, with the pose they were drawn in, so that the glowing parts of its texture are drawn again over it. Additive
 * injections only; nothing of the game's is changed.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): where it does not apply, items do not glow.
 */
@Mixin(ItemRenderer.class)
public abstract class ItemGlowMixin {
	@Inject(method = "render", at = @At("HEAD"), require = 0)
	private void aetheris$itemBegins(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack pose, MultiBufferSource buffers, int light,
		int overlay, BakedModel model, CallbackInfo ci) {
		ItemGlow.itemBegins(context);
	}

	@Inject(method = "render", at = @At("RETURN"), require = 0)
	private void aetheris$itemEnds(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack pose, MultiBufferSource buffers, int light,
		int overlay, BakedModel model, CallbackInfo ci) {
		ItemGlow.itemEnds();
	}

	@Inject(method = "renderModelLists", at = @At("TAIL"), require = 0)
	private void aetheris$facesDrawn(BakedModel model, ItemStack stack, int light, int overlay, PoseStack pose, VertexConsumer consumer, CallbackInfo ci) {
		ItemGlow.drawn(model, stack, light, pose);
	}
}
