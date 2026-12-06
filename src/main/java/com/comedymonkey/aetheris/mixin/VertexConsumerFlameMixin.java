package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.UprightFlames;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.block.model.BakedQuad;

/**
 * The flames of the mod's torches drawn upright wherever a torch is drawn turned (integration.UprightFlames): every way
 * a model's quads are drawn whole (the hand, other mods' held torches, frames, the world's entities) comes here. Not
 * depended on: without it, a held torch's flame leans with the torch.
 */
@Mixin(VertexConsumer.class)
public interface VertexConsumerFlameMixin {
	@Inject(method = "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V",
		at = @At("HEAD"), cancellable = true)
	private void aetheris$uprightFlame(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float red, float green, float blue, float alpha,
		int[] lights, int overlay, boolean readExistingColor, CallbackInfo info) {
		if (UprightFlames.draw((VertexConsumer) this, pose, quad, red, green, blue, alpha, lights, overlay, readExistingColor))
			info.cancel();
	}
}
