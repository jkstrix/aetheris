package com.comedymonkey.aetheris.integration.menus.kit;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * The kit's pieces, drawn: panels, dialog boxes, buttons, checkboxes, the small marks (chevron, lock), bars and text cut to
 * fit. Everything is drawn in code from fills and the game's font; none of the game's widget textures is used or copied.
 * Each piece is a static method so that a screen of the kit, and the looks given to the game's own screens
 * (integration.menus.Looks), draw them alike.
 */
public final class MenuDraw {
	/** A button's height, as the game's own. */
	public static final int BUTTON_HEIGHT = 20;

	private MenuDraw() {}

	/** A panel: its edge, and the panel within it. */
	public static void panel(GuiGraphics graphics, int left, int top, int right, int bottom) {
		graphics.fill(left - 1, top - 1, right + 1, bottom + 1, PANEL_EDGE);
		graphics.fill(left, top, right, bottom, PANEL);
	}

	/** A dialog's box: a panel with the accent down its left side. */
	public static void dialogBox(GuiGraphics graphics, int left, int top, int right, int bottom) {
		panel(graphics, left, top, right, bottom);
		graphics.fill(left, top, left + 2, bottom, ACCENT);
	}

	/**
	 * A button: a face with an edge that lightens under the pointer, the label in the middle cut to fit, greyed while the
	 * button is inactive, and the accent round it while it has the keyboard's focus.
	 */
	public static void button(GuiGraphics graphics, Font font, int x, int y, int width, int height, Component label, boolean active, boolean hovered,
		boolean focused) {
		buttonFace(graphics, x, y, width, height, active, hovered, focused);
		Component shown = ellipsis(font, label, width - 8);
		graphics.drawString(font, shown, x + (width - font.width(shown)) / 2, y + (height - 8) / 2, active ? TEXT : DIM, false);
	}

	/** A button's face and edge without its label: for the game's own buttons restyled, which write their own label. */
	public static void buttonFace(GuiGraphics graphics, int x, int y, int width, int height, boolean active, boolean hovered, boolean focused) {
		int edge = !active ? PANEL_EDGE : hovered ? CONTROL_HOVER : CONTROL_EDGE;
		if (focused && active)
			edge = ACCENT;
		graphics.fill(x, y, x + width, y + height, edge);
		graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, hovered && active ? 0xFF262932 : CONTROL);
	}

	/** The button the eye goes to first (Continue, Resume): the accent's edge, and its tint over the face. */
	public static void primaryFace(GuiGraphics graphics, int x, int y, int width, int height, boolean active, boolean hovered, boolean focused) {
		buttonFace(graphics, x, y, width, height, active, hovered, focused);
		if (!active)
			return;
		int edge = focused || hovered ? 0xFFF0BC62 : ACCENT;
		graphics.fill(x, y, x + width, y + 1, edge);
		graphics.fill(x, y + height - 1, x + width, y + height, edge);
		graphics.fill(x, y, x + 1, y + height, edge);
		graphics.fill(x + width - 1, y, x + width, y + height, edge);
		graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, hovered ? 0x40E3A33A : 0x24E3A33A);
	}

	/** A text box's well: darker than a button, lit at the edge while it has the keyboard. */
	public static void textBox(GuiGraphics graphics, int x, int y, int width, int height, boolean active, boolean focused) {
		graphics.fill(x, y, x + width, y + height, focused && active ? ACCENT : active ? CONTROL_EDGE : PANEL_EDGE);
		graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, 0xFF101115);
	}

	/** A slider: the track, the part up to the handle in the accent, and the handle. */
	public static void slider(GuiGraphics graphics, int x, int y, int width, int height, double value, boolean active, boolean hovered, boolean focused) {
		buttonFace(graphics, x, y, width, height, active, hovered, focused);
		int handle = x + (int) (Math.max(0, Math.min(1, value)) * (width - 8));
		graphics.fill(x + 1, y + height - 3, handle + 4, y + height - 1, active ? 0xC0E3A33A : DIM);
		graphics.fill(handle, y + 1, handle + 8, y + height - 1, active ? (hovered || focused ? 0xFF8D929D : CONTROL_HOVER) : PANEL_EDGE);
	}

	/** A dropdown's chevron, seven pixels wide, its top-left corner at x, y. */
	public static void chevron(GuiGraphics graphics, int x, int y, int colour) {
		for (int i = 0; i < 4; i++)
			graphics.fill(x + i, y + i, x + 7 - i, y + i + 1, colour);
	}

	/** A padlock, seven pixels wide and eight high: beside the reason a row is greyed for. */
	public static void lock(GuiGraphics graphics, int x, int y, int colour) {
		graphics.fill(x + 1, y, x + 6, y + 1, colour);
		graphics.fill(x + 1, y, x + 2, y + 3, colour);
		graphics.fill(x + 5, y, x + 6, y + 3, colour);
		graphics.fill(x, y + 3, x + 7, y + 8, colour);
	}

	/** A checkbox twelve pixels square, ticked when on; greyed boxes show their state without the accent. */
	public static void checkbox(GuiGraphics graphics, int x, int y, boolean on, boolean greyed, boolean hovered) {
		graphics.fill(x, y, x + 12, y + 12, hovered && !greyed ? CONTROL_HOVER : CONTROL_EDGE);
		graphics.fill(x + 1, y + 1, x + 11, y + 11, on && !greyed ? ACCENT : CONTROL);
		if (on) {
			int mark = greyed ? DIM : TICK;
			// a tick, from fills
			graphics.fill(x + 3, y + 6, x + 4, y + 8, mark);
			graphics.fill(x + 4, y + 7, x + 5, y + 9, mark);
			for (int i = 0; i < 4; i++)
				graphics.fill(x + 5 + i, y + 7 - i, x + 6 + i, y + 9 - i, mark);
		}
	}

	/** A group's heading: its name in the accent and a rule after it to the right edge. */
	public static void heading(GuiGraphics graphics, Font font, Component text, int x, int y, int right) {
		graphics.drawString(font, text, x, y + 6, ACCENT, false);
		int after = x + font.width(text) + 6;
		graphics.fill(after, y + 10, right, y + 11, PANEL_EDGE);
	}

	/** A scroll bar at x, two pixels wide, for content of {@code total} height of which {@code shown} is seen. */
	public static void scrollBar(GuiGraphics graphics, int x, int top, int bottom, int total, double scroll) {
		int shown = bottom - top;
		if (total <= shown)
			return;
		int barHeight = Math.max(16, shown * shown / total), barTop = top + (int) ((shown - barHeight) * scroll / (total - shown));
		graphics.fill(x, top, x + 2, bottom, 0x30FFFFFF);
		graphics.fill(x, barTop, x + 2, barTop + barHeight, 0xA0FFFFFF);
	}

	/** A bar three pixels high filled to {@code share} (0 to 1) in the accent. */
	public static void progressBar(GuiGraphics graphics, int x, int y, int width, double share) {
		graphics.fill(x, y, x + width, y + 3, CONTROL_EDGE);
		graphics.fill(x, y, x + (int) Math.round(width * Math.max(0, Math.min(1, share))), y + 3, ACCENT);
	}

	/** A bar for work of unknown length: a third of it in the accent, sliding across and round again every 1.6 seconds. */
	public static void busyBar(GuiGraphics graphics, int x, int y, int width, long millis) {
		graphics.fill(x, y, x + width, y + 3, CONTROL_EDGE);
		int length = width / 3, travel = width + length, at = (int) (millis % 1600 * travel / 1600) - length;
		graphics.fill(x + Math.max(0, at), y, x + Math.min(width, at + length), y + 3, ACCENT);
	}

	// the Journal's shapes for the three kinds of advancement (AetherisAdvancementsScreen, and the HUD's ribbons)

	/** A task's shape: a square of side {@code 2 * half + 1} round x, y, its edge and its face. */
	public static void box(GuiGraphics graphics, int x, int y, int half, int edge, int fill) {
		graphics.fill(x - half, y - half, x + half + 1, y + half + 1, edge);
		graphics.fill(x - half + 1, y - half + 1, x + half, y + half, fill);
	}

	/** A rectangle's edge, one pixel wide. */
	public static void outline(GuiGraphics graphics, int left, int top, int right, int bottom, int colour) {
		graphics.fill(left, top, right, top + 1, colour);
		graphics.fill(left, bottom - 1, right, bottom, colour);
		graphics.fill(left, top, left + 1, bottom, colour);
		graphics.fill(right - 1, top, right, bottom, colour);
	}

	/** A rectangle's edge in dashes of three pixels, two apart: the Journal's mark of the advancement chosen. */
	public static void dashed(GuiGraphics graphics, int left, int top, int right, int bottom, int colour) {
		for (int x = left; x < right; x += 5) {
			graphics.fill(x, top, Math.min(right, x + 3), top + 1, colour);
			graphics.fill(x, bottom - 1, Math.min(right, x + 3), bottom, colour);
		}
		for (int y = top; y < bottom; y += 5) {
			graphics.fill(left, y, left + 1, Math.min(bottom, y + 3), colour);
			graphics.fill(right - 1, y, right, Math.min(bottom, y + 3), colour);
		}
	}

	/** A goal's shape: a square with its corners cut by {@code cut}, drawn row by row. */
	public static void octagon(GuiGraphics graphics, int x, int y, int half, int cut, int edge, int fill) {
		for (int dy = -half; dy <= half; dy++) {
			int fromEdge = Math.min(dy + half, half - dy);
			int inset = Math.max(0, cut - fromEdge);
			int left = x - half + inset, right = x + half + 1 - inset;
			if (dy == -half || dy == half) {
				graphics.fill(left, y + dy, right, y + dy + 1, edge);
				continue;
			}
			// the diagonal steps join the rows above and below them
			int nextInset = Math.max(0, cut - Math.min(dy + 1 + half, half - dy - 1));
			int priorInset = Math.max(0, cut - Math.min(dy - 1 + half, half - dy + 1));
			int edgeWidth = Math.max(1, Math.max(Math.abs(inset - nextInset), Math.abs(inset - priorInset)));
			graphics.fill(left, y + dy, left + edgeWidth, y + dy + 1, edge);
			graphics.fill(right - edgeWidth, y + dy, right, y + dy + 1, edge);
			graphics.fill(left + edgeWidth, y + dy, right - edgeWidth, y + dy + 1, fill);
		}
	}

	/** The text, cut with "..." to fit in {@code width} pixels; as it is when it fits. */
	public static Component ellipsis(Font font, Component text, int width) {
		if (font.width(text) <= width)
			return text;
		String plain = font.plainSubstrByWidth(text.getString(), Math.max(0, width - font.width("...")));
		return Component.literal(plain + "...").withStyle(text.getStyle());
	}
}
