package com.comedymonkey.aetheris.integration.menus.kit;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/**
 * A small link in words (Language, Accessibility, Feedback): the game's own Button in all it does, drawn as its label
 * alone in the quiet colour, lit and underlined under the pointer or with the keyboard's focus. As wide as its label.
 */
public class MenuLink extends Button {
	public MenuLink(int x, int y, Component label, OnPress onPress) {
		super(x, y, Minecraft.getInstance().font.width(label), 10, label, onPress, DEFAULT_NARRATION);
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		Font font = Minecraft.getInstance().font;
		boolean lit = active && (isHovered() || isFocused());
		int colour = !active ? DIM : lit ? ACCENT : SUBTLE;
		graphics.drawString(font, getMessage(), getX(), getY() + 1, colour, false);
		if (lit)
			graphics.fill(getX(), getY() + 10, getX() + getWidth(), getY() + 11, colour);
	}
}
