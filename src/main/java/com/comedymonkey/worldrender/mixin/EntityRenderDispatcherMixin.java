package com.comedymonkey.worldrender.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.worldrender.integration.WorldRenderClient;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;

/**
 * Leaves out the round patch the game draws under an entity where the engine gives that entity a shadow of its true
 * shape: under an open sky, while the engine's entity shadows are on. Under cover, where the sun's shadow does not
 * reach, the game's patch is drawn as before. The call is wrapped, not removed, and the player's own Entity Shadows
 * setting is never touched.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
	@WrapWithCondition(method = "render", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;renderShadow(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/Entity;FFLnet/minecraft/world/level/LevelReader;F)V"))
	private boolean worldrender$roundShadow(PoseStack pose, MultiBufferSource buffers, Entity entity, float strength, float partialTick, LevelReader level,
		float size) {
		return !WorldRenderClient.shadowsEntity(entity);
	}
}
