package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.comedymonkey.aetheris.integration.menus.Menus;
import com.comedymonkey.aetheris.integration.menus.MenuPanorama;
import com.comedymonkey.aetheris.integration.menus.Restyle;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.PanoramaRenderer;

/**
 * Behind a menu: Aetheris's panorama in place of the game's, while the menus are Aetheris's and the mod ships one
 * (integration.menus.MenuPanorama); and on a menu Aetheris restyles, the menu's background in its look in place of the
 * game's dark tiled texture (integration.menus.Restyle). Not depended on: without it, the game's.
 */
@Mixin(Screen.class)
public abstract class MenuBackgroundMixin {
	@Inject(method = "renderPanorama", at = @At("HEAD"), cancellable = true)
	private void aetheris$panorama(GuiGraphics graphics, float partialTick, CallbackInfo info) {
		if (!Menus.on())
			return;
		try {
			PanoramaRenderer ours = MenuPanorama.get();
			if (ours != null) {
				Screen self = (Screen) (Object) this;
				ours.render(graphics, self.width, self.height, 1.0F, partialTick);
				info.cancel();
			}
		} catch (RuntimeException e) {
			Restyle.fail(e);
		}
	}

	@Inject(method = "renderMenuBackground(Lnet/minecraft/client/gui/GuiGraphics;IIII)V", at = @At("HEAD"), cancellable = true)
	private void aetheris$background(GuiGraphics graphics, int x, int y, int width, int height, CallbackInfo info) {
		if (Restyle.on())
			try {
				Restyle.menuBackground(graphics, x, y, width, height);
				info.cancel();
			} catch (RuntimeException e) {
				Restyle.fail(e);
			}
	}
}
