package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;

/**
 * Reads the screen the game's advancements screen goes back to, so the Journal opened in its place
 * (integration.menus.AetherisAdvancementsScreen) goes back there too. Changes nothing; not depended on.
 */
@Mixin(AdvancementsScreen.class)
public interface AdvancementsScreenAccessor {
	@Accessor("lastScreen")
	Screen aetheris$lastScreen();
}
