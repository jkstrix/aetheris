package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.ItemGlow;

import net.minecraft.client.renderer.ItemInHandRenderer;

/**
 * Marks for integration.ItemGlow the game's drawing of the player's hands and what they hold: its start, and its end,
 * just after the game has drawn the batches it kept (the items themselves), where the glow of what is held is drawn over
 * it. Here and not later: the game turns its view for the hands and turns it back as soon as this returns, and a glow
 * drawn after that lies elsewhere. Additive injections only; nothing of the game's is changed.
 * <p>
 * The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): where it does not apply, an item in the
 * player's own hand does not glow.
 */
@Mixin(ItemInHandRenderer.class)
public abstract class ItemGlowHandMixin {
	@Inject(method = "renderHandsWithItems", at = @At("HEAD"), require = 0)
	private void aetheris$handsBegin(CallbackInfo ci) {
		ItemGlow.opens();
	}

	@Inject(method = "renderHandsWithItems", at = @At("TAIL"), require = 0)
	private void aetheris$handsDrawn(CallbackInfo ci) {
		ItemGlow.closes();
	}
}
