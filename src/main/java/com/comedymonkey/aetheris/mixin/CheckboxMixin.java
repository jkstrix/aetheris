package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.comedymonkey.aetheris.integration.menus.Restyle;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.resources.ResourceLocation;

/**
 * The game's checkboxes on a menu: the box in Aetheris's look in place of the game's texture
 * (integration.menus.Restyle); the words beside it are still the checkbox's own. Not depended on.
 */
@Mixin(Checkbox.class)
public abstract class CheckboxMixin {
	@WrapOperation(method = "renderWidget", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
	private void aetheris$box(GuiGraphics graphics, ResourceLocation sprite, int x, int y, int width, int height, Operation<Void> original) {
		if (Restyle.on())
			try {
				Checkbox self = (Checkbox) (Object) this;
				Restyle.checkbox(graphics, x, y, width, self.selected(), self.active, self.isHoveredOrFocused());
				return;
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
		original.call(graphics, sprite, x, y, width, height);
	}
}
