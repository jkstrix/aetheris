package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;

/**
 * Keeps a font set that a reload has closed from being remembered as the current one. The game remembers the last font
 * set asked for (FontManager.getFontSetCached, lastFontSetCache) and forgets it when resources are loaded again
 * (FontManager.apply), on the render thread, just before it closes the old sets and makes the new. A thread other than
 * the render thread that asks for a font between the two is given the old set and writes it back as the one
 * remembered, and from then on every text is laid out with a set whose pictures are closed: the first glyph not yet
 * drawn throws "Image is not allocated". Other mods do ask off the render thread during a reload (Ponder measures its
 * tooltip's progress bar while the item search trees are rebuilt on a worker), and it was seen on 2026-12-05 as the
 * menus' look for ProgressScreen failing on leaving a world after three reloads; the game's own screens would have
 * failed alike. So only the render thread, which cannot be between the two, reads or writes what is remembered; any
 * other thread is given the set by name, as the game itself finds it when nothing is remembered. What is drawn is
 * unchanged. The engine does not depend on this (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the game is as it was.
 */
@Mixin(FontManager.class)
public abstract class FontManagerMixin {
	@Shadow
	private FontSet getFontSetRaw(ResourceLocation id) {
		throw new AssertionError();
	}

	@Inject(method = "getFontSetCached", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$onlyTheRenderThreadRemembers(ResourceLocation id, CallbackInfoReturnable<FontSet> cir) {
		if (!RenderSystem.isOnRenderThread())
			cir.setReturnValue(getFontSetRaw(id));
	}
}
