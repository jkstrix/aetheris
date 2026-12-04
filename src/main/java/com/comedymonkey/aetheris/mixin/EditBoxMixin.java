package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.menus.Restyle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.resources.ResourceLocation;

/**
 * The game's text boxes on a menu: their well in Aetheris's look in place of the game's texture
 * (integration.menus.Restyle); the text, the cursor and the hint are still the box's own. Not depended on.
 */
@Mixin(EditBox.class)
public abstract class EditBoxMixin {
	@WrapOperation(method = "renderWidget", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
	private void aetheris$well(GuiGraphics graphics, ResourceLocation sprite, int x, int y, int width, int height, Operation<Void> original) {
		if (Restyle.on())
			try {
				EditBox self = (EditBox) (Object) this;
				Restyle.textBox(graphics, x, y, width, height, self.isActive(), self.isFocused());
				return;
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
		original.call(graphics, sprite, x, y, width, height);
	}
}
