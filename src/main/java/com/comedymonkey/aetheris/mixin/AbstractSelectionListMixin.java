package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.menus.Restyle;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSelectionList;

/**
 * The game's lists on a menu (worlds, servers, options, packs): their background and the rules above and below them in
 * Aetheris's look in place of the game's textures (integration.menus.Restyle). Not depended on.
 */
@Mixin(AbstractSelectionList.class)
public abstract class AbstractSelectionListMixin {
	@Inject(method = "renderListBackground", at = @At("HEAD"), cancellable = true)
	private void aetheris$background(GuiGraphics graphics, CallbackInfo info) {
		if (Restyle.on())
			try {
				AbstractSelectionList<?> self = (AbstractSelectionList<?>) (Object) this;
				Restyle.listBackground(graphics, self.getX(), self.getY(), self.getRight(), self.getBottom());
				info.cancel();
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
	}

	@Inject(method = "renderListSeparators", at = @At("HEAD"), cancellable = true)
	private void aetheris$rules(GuiGraphics graphics, CallbackInfo info) {
		if (Restyle.on())
			try {
				AbstractSelectionList<?> self = (AbstractSelectionList<?>) (Object) this;
				Restyle.listRules(graphics, self.getX(), self.getY(), self.getRight(), self.getBottom());
				info.cancel();
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
	}
}
