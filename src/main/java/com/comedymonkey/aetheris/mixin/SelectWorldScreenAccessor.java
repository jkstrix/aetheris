package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;

/**
 * Reads the screen the game's world list goes back to, so the Play screen opened in its place
 * (integration.menus.AetherisPlayScreen) goes back there too. Changes nothing; not depended on.
 */
@Mixin(SelectWorldScreen.class)
public interface SelectWorldScreenAccessor {
	@Accessor("lastScreen")
	Screen aetheris$lastScreen();
}
