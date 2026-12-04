package com.comedymonkey.aetheris.integration.menus.kit;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.List;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * The frame the batch 5 screens share (Statistics, Players, Mods): the panel, the sidebar with the screen's title at
 * its top and its sections under it, the header line over the content, and where everything goes. A helper the screen
 * holds rather than a class it extends, as two of those screens extend the game's own classes (so that the game, and
 * other mods, still find the screen they look for).
 */
public final class MenuFrame {
	public static final int SIDE_ITEM = 16, SIDE_HEAD = 15;

	/** One line of the sidebar: a heading (key null), or a section or action under its key; greyed with a reason when not null. */
	public record Item(Component name, Object key, Component reason) {
		public static Item heading(Component name) {
			return new Item(name, null, null);
		}

		public static Item of(Component name, Object key) {
			return new Item(name, key, null);
		}
	}

	// worked out by layout
	public int left, right, top, bottom, sidebarRight, contentLeft, contentRight, contentTop, contentBottom;

	/** Places the frame in a screen of that size, the panel at most {@code most} wide. */
	public void layout(int width, int height, int most) {
		int panelWidth = Math.min(width - 16, most);
		left = (width - panelWidth) / 2;
		right = left + panelWidth;
		top = 8;
		bottom = height - 8;
		sidebarRight = left + Math.max(96, Math.min(132, panelWidth / 5));
		contentTop = top + 26;
		contentBottom = bottom - 30;
		contentLeft = sidebarRight + 10;
		contentRight = right - 10;
	}

	public void background(GuiGraphics graphics) {
		MenuDraw.panel(graphics, left, top, right, bottom);
		graphics.fill(left, top, sidebarRight, bottom, SIDEBAR);
	}

	/** The screen's title at the top of the sidebar, the header over the content (cut to end before headerRight), and the rule under it. */
	public void titles(GuiGraphics graphics, Font font, Component title, Component header, int headerRight) {
		graphics.drawString(font, MenuDraw.ellipsis(font, title, sidebarRight - left - 14), left + 10, top + 9, ACCENT, false);
		if (header != null)
			graphics.drawString(font, MenuDraw.ellipsis(font, header, headerRight - contentLeft - 8), contentLeft, top + 9, TEXT, false);
		graphics.fill(contentLeft, contentTop - 5, contentRight, contentTop - 4, PANEL_EDGE);
	}

	/** Where each item of the sidebar starts, from the top of the content (a heading after the first has a gap over it). */
	public static int[] places(List<Item> items) {
		int[] ys = new int[items.size()];
		int y = 0;
		for (int i = 0; i < items.size(); i++) {
			Item item = items.get(i);
			if (item.key() == null && i > 0)
				y += 6;
			ys[i] = y;
			y += item.key() == null ? SIDE_HEAD : SIDE_ITEM;
		}
		return ys;
	}

	/** Draws the sidebar, {@code chosen} marked; returns the reason of a greyed item under the pointer, for its tooltip, or null. */
	public Component sidebar(GuiGraphics graphics, Font font, List<Item> items, Object chosen, int mouseX, int mouseY) {
		int[] ys = places(items);
		Component hoveredReason = null;
		for (int i = 0; i < items.size(); i++) {
			Item item = items.get(i);
			int y = contentTop + ys[i];
			if (item.key() == null) {
				graphics.drawString(font, MenuDraw.ellipsis(font, item.name(), sidebarRight - left - 14), left + 8, y + 5, SUBTLE, false);
				continue;
			}
			boolean isChosen = item.key().equals(chosen);
			boolean hovered = mouseX >= left && mouseX < sidebarRight && mouseY >= y && mouseY < y + SIDE_ITEM;
			boolean greyed = item.reason() != null;
			if (isChosen) {
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, SELECTED);
				graphics.fill(left, y, left + 2, y + SIDE_ITEM, ACCENT);
			} else if (hovered && !greyed)
				graphics.fill(left, y, sidebarRight, y + SIDE_ITEM, HOVER);
			graphics.drawString(font, MenuDraw.ellipsis(font, item.name(), sidebarRight - left - 16), left + 12, y + 4, greyed ? DIM : isChosen ? TEXT : TEXT_SIDE, false);
			if (hovered && greyed)
				hoveredReason = item.reason();
		}
		return hoveredReason;
	}

	/** The key of the sidebar item clicked (not a heading, not greyed), or null. */
	public Object clicked(List<Item> items, double mouseX, double mouseY) {
		if (mouseX < left || mouseX >= sidebarRight || mouseY < contentTop)
			return null;
		int[] ys = places(items);
		for (int i = 0; i < items.size(); i++) {
			Item item = items.get(i);
			int y = contentTop + ys[i];
			if (item.key() != null && item.reason() == null && mouseY >= y && mouseY < y + SIDE_ITEM)
				return item.key();
		}
		return null;
	}

	public boolean inContent(double mouseX, double mouseY) {
		return mouseX >= contentLeft && mouseX < contentRight && mouseY >= contentTop && mouseY < contentBottom;
	}
}
