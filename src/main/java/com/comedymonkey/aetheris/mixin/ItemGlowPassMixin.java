package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.ItemGlow;

import net.minecraft.client.renderer.LevelRenderer;

/**
 * Marks for integration.ItemGlow the stretch of the world's drawing in which the game draws items: from its start to
 * where the game draws the batches it has kept (the items' own, then their glints, and last the water mask), which is
 * where the items' glow is drawn over them, before the water and glass and the engine's relighting. Additive injections
 * only; nothing of the game's is changed.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): where it does not apply, items in the world
 * do not glow.
 */
@Mixin(LevelRenderer.class)
public abstract class ItemGlowPassMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"), require = 0)
	private void aetheris$itemsBegin(CallbackInfo ci) {
		ItemGlow.opens();
	}

	@Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderType;waterMask()Lnet/minecraft/client/renderer/RenderType;"),
		require = 0)
	private void aetheris$itemsDrawn(CallbackInfo ci) {
		ItemGlow.closes();
	}
}
