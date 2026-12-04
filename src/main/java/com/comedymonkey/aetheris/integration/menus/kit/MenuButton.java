package com.comedymonkey.aetheris.integration.menus.kit;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/**
 * The kit's button: the game's own Button in all it does (clicks, keyboard, the narrator, tooltips), drawn in the menus'
 * look ({@link MenuDraw#button}) rather than with the game's button texture.
 */
public class MenuButton extends Button {
	public MenuButton(int x, int y, int width, int height, Component label, OnPress onPress) {
		super(x, y, width, height, label, onPress, DEFAULT_NARRATION);
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		MenuDraw.button(graphics, Minecraft.getInstance().font, getX(), getY(), getWidth(), getHeight(), getMessage(), active, isHovered(), isFocused());
	}
}
