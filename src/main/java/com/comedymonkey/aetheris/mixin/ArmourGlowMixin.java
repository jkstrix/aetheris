package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.ArmourGlow;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;

/**
 * Tells integration.ArmourGlow of each layer of armour the game has drawn on a figure, so that the glowing parts of its
 * texture are drawn again over it. An additive injection only; nothing of the game's is changed.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): where it does not apply, armour does not
 * glow.
 */
@Mixin(HumanoidArmorLayer.class)
public abstract class ArmourGlowMixin {
	@Inject(
		method = "renderModel(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/model/Model;ILnet/minecraft/resources/ResourceLocation;)V",
		at = @At("TAIL"), require = 0)
	private void aetheris$armourDrawn(PoseStack pose, MultiBufferSource buffers, int light, Model model, int dye, ResourceLocation texture, CallbackInfo ci) {
		ArmourGlow.drawn(pose, buffers, light, model, texture);
	}
}
