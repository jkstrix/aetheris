package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.hud.ModToasts;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * Another mod's toast drawn on Aetheris's card (integration.hud.ModToasts): while it draws, a texture over the whole toast
 * (its background) is left out so the card's panel shows, and dark words are lightened to read on it. At any other time
 * each hook only tests a flag and the game draws as ever. Not depended on: without it, a mod's toast keeps its own
 * background over the panel.
 */
@Mixin(GuiGraphics.class)
public abstract class GuiGraphicsToastMixin {
	/** A sprite by name, at any scaling (stretched, tiled or nine-sliced, which would otherwise reach innerBlit in pieces). */
	@Inject(method = "blitSprite(Lnet/minecraft/resources/ResourceLocation;IIIII)V", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$sprite(ResourceLocation sprite, int x, int y, int z, int width, int height, CallbackInfo ci) {
		if (ModToasts.leaveOut(x, y, x + width, y + height))
			ci.cancel();
	}

	/** A texture: every other blit ends here. */
	@Inject(method = "innerBlit(Lnet/minecraft/resources/ResourceLocation;IIIIIFFFF)V", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$blit(ResourceLocation texture, int x1, int x2, int y1, int y2, int z, float u1, float u2, float v1, float v2, CallbackInfo ci) {
		if (ModToasts.leaveOut(x1, y1, x2, y2))
			ci.cancel();
	}

	/** A tinted texture. */
	@Inject(method = "innerBlit(Lnet/minecraft/resources/ResourceLocation;IIIIIFFFFFFFF)V", at = @At("HEAD"), cancellable = true, require = 0)
	private void aetheris$tintedBlit(ResourceLocation texture, int x1, int x2, int y1, int y2, int z, float u1, float u2, float v1, float v2, float red,
		float green, float blue, float alpha, CallbackInfo ci) {
		if (ModToasts.leaveOut(x1, y1, x2, y2))
			ci.cancel();
	}

	@ModifyVariable(method = "drawString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;FFIZ)I", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
	private int aetheris$words(int colour) {
		return ModToasts.text(colour);
	}

	@ModifyVariable(method = "drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/util/FormattedCharSequence;FFIZ)I", at = @At("HEAD"), argsOnly = true, ordinal = 0,
		require = 0)
	private int aetheris$line(int colour) {
		return ModToasts.text(colour);
	}
}
