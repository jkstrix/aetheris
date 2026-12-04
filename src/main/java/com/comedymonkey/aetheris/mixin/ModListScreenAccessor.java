package com.comedymonkey.aetheris.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.gui.ModListScreen;

/**
 * Reads the screen NeoForge's mod list goes back to, so the Mods screen opened in its place
 * (integration.menus.AetherisModsScreen) goes back there too. Changes nothing; not depended on.
 */
@Mixin(ModListScreen.class)
public interface ModListScreenAccessor {
	@Accessor("parentScreen")
	Screen aetheris$lastScreen();
}
