package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.AlertScreen;

/**
 * Reads an alert's message, for the menus' look of the game's own AlertScreen (integration.menus.Looks), which draws the
 * screen itself and so needs what the game keeps private. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the look is not used and the game's screen is drawn as ever.
 */
@Mixin(AlertScreen.class)
public interface AlertScreenAccessor {
	@Accessor("messageText")
	net.minecraft.network.chat.Component aetheris$message();
}
