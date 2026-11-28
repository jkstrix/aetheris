package com.comedymonkey.worldrender.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.worldrender.integration.WorldRenderClient;

import net.minecraft.client.renderer.ViewArea;

/**
 * Tells the engine when a section's blocks or light have changed. Every such change in the game passes through this
 * one method (docs/analysis/01-minecraft-neoforge-rendering.md, section 2). Additive: the game's own handling runs as
 * before, and Sable's hook on the same method is unaffected.
 */
@Mixin(ViewArea.class)
public abstract class ViewAreaMixin {
	@Inject(method = "setDirty", at = @At("HEAD"))
	private void worldrender$sectionChanged(int sectionX, int sectionY, int sectionZ, boolean reRenderOnMainThread, CallbackInfo ci) {
		WorldRenderClient.sectionChanged(sectionX, sectionY, sectionZ);
	}
}
