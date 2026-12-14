package com.comedymonkey.aetheris.mixin;

import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.AetherisClient;
import com.comedymonkey.aetheris.integration.terrain.WaterSwell;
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
 * <p>
 * And draws a boat on still water, with whoever rides it, riding the swell the engine draws the water with (WaterSwell).
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
	@WrapWithCondition(method = "render", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;renderShadow(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/Entity;FFLnet/minecraft/world/level/LevelReader;F)V"))
	private boolean aetheris$roundShadow(PoseStack pose, MultiBufferSource buffers, Entity entity, float strength, float partialTick, LevelReader level,
		float size) {
		return !AetherisClient.shadowsEntity(entity);
	}

	@Unique
	private final Quaternionf aetheris$turn = new Quaternionf();
	@Unique
	private final double[] aetheris$move = new double[4];

	/**
	 * A boat on still water, and whoever rides it, drawn riding the swell the engine draws the water with (WaterSwell):
	 * raised or lowered with the water under the boat and tilted as it slopes, about the boat's middle. Only the entity's
	 * own drawing is moved, on a pose pushed before it and popped after; its flame, round shadow and hit box are drawn
	 * where the game draws them.
	 */
	@Inject(method = "render", at = @At(value = "INVOKE", target = ENTITY_RENDER), require = 0)
	private void aetheris$rideTheSwell(Entity entity, double x, double y, double z, float yaw, float partial, PoseStack pose, MultiBufferSource buffers,
		int light, CallbackInfo info) {
		pose.pushPose();
		if (!WaterSwell.ride(entity, partial, aetheris$turn, aetheris$move))
			return;
		double[] move = aetheris$move;
		pose.translate(move[0], move[1] + move[3], move[2]);
		pose.mulPose(aetheris$turn);
		pose.translate(-move[0], -move[1], -move[2]);
	}

	@Inject(method = "render", at = @At(value = "INVOKE", target = ENTITY_RENDER, shift = At.Shift.AFTER), require = 0)
	private void aetheris$rideTheSwellAfter(Entity entity, double x, double y, double z, float yaw, float partial, PoseStack pose, MultiBufferSource buffers,
		int light, CallbackInfo info) {
		pose.popPose();
	}

	@Unique
	private static final String ENTITY_RENDER = "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V";
}
