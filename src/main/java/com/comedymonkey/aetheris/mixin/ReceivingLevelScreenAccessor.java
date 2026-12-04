package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.ReceivingLevelScreen;

/**
 * Reads why the world is loading (a portal, or anything else), for the menus' look of the game's own ReceivingLevelScreen (integration.menus.Looks), which draws the
 * screen itself and so needs what the game keeps private. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the look is not used and the game's screen is drawn as ever.
 */
@Mixin(ReceivingLevelScreen.class)
public interface ReceivingLevelScreenAccessor {
	@Accessor("reason")
	net.minecraft.client.gui.screens.ReceivingLevelScreen.Reason aetheris$reason();
}
