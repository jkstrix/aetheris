package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.List;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * The Play screen's own pieces, drawn in code as the kit's are: a card's face, the warning mark, wrapped lines of text
 * and a server's signal bars. None of the game's world-list or server-list sprites is used.
 */
final class PlayDraw {
	/** A card's face, and the face of one chosen or under the pointer. */
	static final int CARD_FACE = 0xFF16181D;

	private PlayDraw() {}

	static void card(GuiGraphics graphics, int left, int top, int right, int bottom, boolean chosen, boolean hovered) {
		graphics.fill(left, top, right, bottom, chosen ? SELECTED : CARD_FACE);
		if (hovered && !chosen)
			graphics.fill(left, top, right, bottom, HOVER);
		if (chosen)
			graphics.fill(left, top, left + 2, bottom, ACCENT);
	}

	/** A warning triangle with a mark in it, nine pixels wide and eight high, its top-left corner at x, y. */
	static void warning(GuiGraphics graphics, int x, int y, int colour) {
		for (int row = 0; row < 8; row++) {
			int half = row / 2;
			graphics.fill(x + 4 - half, y + row, x + 5 + half, y + row + 1, colour);
		}
		graphics.fill(x + 4, y + 2, x + 5, y + 5, PANEL);
		graphics.fill(x + 4, y + 6, x + 5, y + 7, PANEL);
	}

	/** Draws text wrapped to the width, at most {@code most} lines (the last cut short); returns the y under it. */
	static int lines(GuiGraphics graphics, Font font, Component text, int x, int y, int width, int colour, int most) {
		List<FormattedCharSequence> lines = font.split(text, width);
		for (int i = 0; i < Math.min(most, lines.size()); i++) {
			// (with no graphics, only measured)
			if (graphics != null)
				graphics.drawString(font, lines.get(i), x, y, colour, false);
			y += 10;
		}
		return y;
	}

	/** How many of five bars a ping fills, as the game's server list grades it. */
	static int bars(long ping) {
		if (ping < 150L)
			return 5;
		if (ping < 300L)
			return 4;
		if (ping < 600L)
			return 3;
		if (ping < 1000L)
			return 2;
		return 1;
	}

	/**
	 * Five signal bars ten pixels wide and eight high, its top-left corner at x, y: {@code lit} of them in the colour, the
	 * rest dim. While pinging ({@code lit} below zero), a lit bar sweeps across them.
	 */
	static void signal(GuiGraphics graphics, int x, int y, int lit, int colour, long millis) {
		int sweep = (int) (millis / 120 % 8);
		if (sweep > 4)
			sweep = 8 - sweep;
		for (int bar = 0; bar < 5; bar++) {
			int height = 2 + bar * 3 / 2;
			boolean on = lit < 0 ? bar == sweep : bar < lit;
			graphics.fill(x + bar * 2, y + 8 - height, x + bar * 2 + 1, y + 8, on ? colour : CONTROL_EDGE);
		}
	}

	/** A cross seven pixels square: a server that cannot be reached. */
	static void cross(GuiGraphics graphics, int x, int y, int colour) {
		for (int i = 0; i < 7; i++) {
			graphics.fill(x + i, y + i, x + i + 1, y + i + 1, colour);
			graphics.fill(x + 6 - i, y + i, x + 7 - i, y + i + 1, colour);
		}
	}
}
