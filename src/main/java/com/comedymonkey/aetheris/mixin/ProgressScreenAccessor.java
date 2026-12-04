package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.ProgressScreen;

/**
 * Reads a progress screen's header, stage and percentage, and whether it has stopped, for the menus' look of the game's own ProgressScreen (integration.menus.Looks), which draws the
 * screen itself and so needs what the game keeps private. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the look is not used and the game's screen is drawn as ever.
 */
@Mixin(ProgressScreen.class)
public interface ProgressScreenAccessor {
	@Accessor("header")
	net.minecraft.network.chat.Component aetheris$header();

	@Accessor("stage")
	net.minecraft.network.chat.Component aetheris$stage();

	@Accessor("progress")
	int aetheris$progress();

	@Accessor("stop")
	boolean aetheris$stopped();

	@Accessor("clearScreenAfterStop")
	boolean aetheris$clearsAfterStop();
}
