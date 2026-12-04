package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.ConfirmLinkScreen;

/**
 * Reads whether a link's confirmation warns that the link is not trusted, for the menus' look of the game's own ConfirmLinkScreen (integration.menus.Looks), which draws the
 * screen itself and so needs what the game keeps private. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the look is not used and the game's screen is drawn as ever.
 */
@Mixin(ConfirmLinkScreen.class)
public interface ConfirmLinkScreenAccessor {
	@Accessor("showWarning")
	boolean aetheris$showWarning();
}
