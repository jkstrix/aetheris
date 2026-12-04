package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.LevelLoadingScreen;

/**
 * Reads the chunks a world's loading screen shows, for the menus' look of the game's own LevelLoadingScreen (integration.menus.Looks), which draws the
 * screen itself and so needs what the game keeps private. The engine does not depend on this
 * (AetherisMixinPlugin.NOT_DEPENDED_ON): without it the look is not used and the game's screen is drawn as ever.
 */
@Mixin(LevelLoadingScreen.class)
public interface LevelLoadingScreenAccessor {
	@Accessor("progressListener")
	net.minecraft.server.level.progress.StoringChunkProgressListener aetheris$chunks();
}
