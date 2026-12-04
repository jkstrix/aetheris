package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;

/**
 * Reads the screen the game's Options screen goes back to, so the Settings screen opened in its place
 * (integration.menus.Menus.wayBack) goes back there too, and never to the screen it is leaving. Changes nothing; not
 * depended on.
 */
@Mixin(OptionsScreen.class)
public interface OptionsScreenAccessor {
	@Accessor("lastScreen")
	Screen aetheris$lastScreen();
}
