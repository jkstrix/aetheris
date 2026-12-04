package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.menus.Restyle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.resources.ResourceLocation;

/**
 * The game's sliders on a menu: the track and handle in Aetheris's look in place of the game's two textures
 * (integration.menus.Restyle); the label is still the slider's own. Not depended on: without it, the game's textures.
 */
@Mixin(AbstractSliderButton.class)
public abstract class AbstractSliderButtonMixin {
	@Shadow
	protected double value;

	@WrapOperation(method = "renderWidget", at = @At(value = "INVOKE", ordinal = 0,
		target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
	private void aetheris$track(GuiGraphics graphics, ResourceLocation sprite, int x, int y, int width, int height, Operation<Void> original) {
		if (Restyle.on())
			try {
				AbstractSliderButton self = (AbstractSliderButton) (Object) this;
				Restyle.slider(graphics, x, y, width, height, value, self.active, self.isHovered(), self.isFocused());
				return;
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
		original.call(graphics, sprite, x, y, width, height);
	}

	@WrapOperation(method = "renderWidget", at = @At(value = "INVOKE", ordinal = 1,
		target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
	private void aetheris$handle(GuiGraphics graphics, ResourceLocation sprite, int x, int y, int width, int height, Operation<Void> original) {
		// (the handle is drawn with the track)
		if (!Restyle.on())
			original.call(graphics, sprite, x, y, width, height);
	}
}
