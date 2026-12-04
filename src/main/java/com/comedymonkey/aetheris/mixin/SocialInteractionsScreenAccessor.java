package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.social.SocialInteractionsScreen;

/**
 * Reads the screen the game's social interactions screen goes back to, so the Players screen opened in its place
 * (integration.menus.AetherisPlayersScreen) goes back there too. Changes nothing; not depended on.
 */
@Mixin(SocialInteractionsScreen.class)
public interface SocialInteractionsScreenAccessor {
	@Accessor("lastScreen")
	Screen aetheris$lastScreen();
}
