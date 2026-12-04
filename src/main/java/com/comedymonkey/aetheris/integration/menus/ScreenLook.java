package com.comedymonkey.aetheris.integration.menus;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

/**
 * Aetheris's look for one of the game's screens, drawn in the game's own screen's place. The screen stays the game's: its
 * buttons, what they do, its keys and its narration are untouched, and the game and other mods go on holding it, asking
 * what it is and calling it as ever. A look only moves the screen's buttons into its layout and draws the screen.
 */
@FunctionalInterface
interface ScreenLook {
	/**
	 * Lays out and draws the screen, once a frame, in place of the game's drawing of it. False when the look does not take
	 * this screen as it is now (a loading screen for a portal, whose look belongs to the portal crossing), and the game
	 * draws it.
	 */
	boolean draw(Screen screen, GuiGraphics graphics, int mouseX, int mouseY, float partialTick);
}
