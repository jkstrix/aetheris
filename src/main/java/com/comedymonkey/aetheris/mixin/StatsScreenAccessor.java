package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;

/**
 * Reads the screen the game's statistics screen goes back to, so the Statistics screen opened in its place
 * (integration.menus.AetherisStatsScreen) goes back there too. Changes nothing; not depended on.
 */
@Mixin(StatsScreen.class)
public interface StatsScreenAccessor {
	@Accessor("lastScreen")
	Screen aetheris$lastScreen();
}
