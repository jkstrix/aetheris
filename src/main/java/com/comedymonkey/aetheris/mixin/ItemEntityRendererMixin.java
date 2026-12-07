package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.terrain.WaterContact;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.world.entity.item.ItemEntity;

/**
 * Draws an item floating on water sitting in it, half under, where the game draws it hovering over the water (batch 3 of
 * the water's work, Items Sit in Water: WaterContact.itemOffset). The game's method runs as it is, on a pose pushed (and
 * moved to the water's top, for such an item) before it and popped after.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON), and the injections are not required: should a
 * later NeoForge build change the method, nothing here runs, and items are drawn as the game draws them.
 */
@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererMixin {
	@Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
		at = @At("HEAD"), require = 0)
	private void aetheris$sitInWater(ItemEntity item, float yaw, float partial, PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo info) {
		pose.pushPose();
		// (only while the engine draws: switched to vanilla, items are drawn as the game draws them, whatever the switch
		// was left at when the engine last drew)
		float moved = AetherisClient.drawsTerrain() ? WaterContact.itemOffset(item, partial) : Float.NaN;
		if (!Float.isNaN(moved))
			pose.translate(0, moved, 0);
	}

	@Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
		at = @At("RETURN"), require = 0)
	private void aetheris$sitInWaterAfter(ItemEntity item, float yaw, float partial, PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo info) {
		pose.popPose();
	}
}
