package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.menus.Restyle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.resources.ResourceLocation;

/**
 * The game's buttons (and its cycling buttons, and every button that draws as they do) on a menu: their face in Aetheris's
 * look in place of the game's button texture (integration.menus.Restyle). The label is still the button's own, written by
 * the game over the face. Not depended on: without it, the game's texture.
 */
@Mixin(AbstractButton.class)
public abstract class AbstractButtonMixin {
	@WrapOperation(method = "renderWidget", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
	private void aetheris$face(GuiGraphics graphics, ResourceLocation sprite, int x, int y, int width, int height, Operation<Void> original) {
		if (Restyle.on())
			try {
				AbstractButton self = (AbstractButton) (Object) this;
				Restyle.buttonFace(graphics, x, y, width, height, self.active, self.isHoveredOrFocused(), self.isFocused());
				return;
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
		original.call(graphics, sprite, x, y, width, height);
	}
}
