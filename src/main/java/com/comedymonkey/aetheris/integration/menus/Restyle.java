package com.comedymonkey.aetheris.integration.menus;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;

/**
 * The game's own widgets drawn in Aetheris's look, on every menu that is not one of Aetheris's (the restyled screens of
 * the plan: Realms, reporting, the connection screens, NeoForge's and other mods' config screens; and, until their batch,
 * the game's screens still to be rebuilt): its buttons, sliders, checkboxes and text boxes, and the menu's background and
 * its lists' backgrounds and rules. Only how they are drawn changes; each keeps its words (the game's own, in the game's
 * colours), its place, and all it does.
 * <p>
 * The game itself is left alone: inventories and every container (a mod's too), chat, signs, books, the command block's
 * screen, and whatever MenuCoverage lists as left alone. Nothing is restyled while the menus are the game's own. The
 * hooks are mixins (mixin.AbstractButtonMixin and its fellows) that ask {@link #on} before each widget is drawn; should
 * drawing one throw, restyling stops for the session and the game draws its own.
 */
public final class Restyle {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** Screens of mods' as well as the game's that are the game, not menus, by what they are. */
	private static final List<Class<?>> GAME_ITSELF = List.of(AbstractContainerScreen.class, ChatScreen.class, AbstractSignEditScreen.class,
		BookEditScreen.class, BookViewScreen.class, AbstractCommandBlockEditScreen.class);
	private static boolean failed;
	private static Screen lastScreen;
	private static boolean lastAnswer;

	private Restyle() {}

	/** Whether the widgets now being drawn are restyled: the menus are Aetheris's, and the screen showing is a menu. */
	public static boolean on() {
		if (failed || !Menus.on())
			return false;
		Screen screen = Minecraft.getInstance().screen;
		if (screen == null)
			return false;
		if (screen != lastScreen) {
			lastScreen = screen;
			lastAnswer = menu(screen.getClass());
		}
		return lastAnswer;
	}

	/** Whether a screen of this class is a menu, to be restyled; not the game itself. */
	static boolean menu(Class<?> type) {
		for (Class<?> game : GAME_ITSELF)
			if (game.isAssignableFrom(type))
				return false;
		String name = type.getName();
		int nested = name.indexOf('$');
		return !MenuCoverage.groups(nested < 0 ? name : name.substring(0, nested)).contains("left alone");
	}

	/** Stops restyling for the session after a widget failed to draw. */
	public static void fail(Throwable e) {
		if (!failed) {
			failed = true;
			LOGGER.error("Drawing one of the game's widgets in Aetheris's look failed, so the game draws its own for the rest of this session", e);
		}
	}

	// ---- the pieces, as the mixins draw them (each in place of one of the game's textures)

	public static void buttonFace(GuiGraphics graphics, int x, int y, int width, int height, boolean active, boolean hoveredOrFocused, boolean focused) {
		MenuDraw.buttonFace(graphics, x, y, width, height, active, hoveredOrFocused, focused);
	}

	public static void slider(GuiGraphics graphics, int x, int y, int width, int height, double value, boolean active, boolean hovered, boolean focused) {
		MenuDraw.slider(graphics, x, y, width, height, value, active, hovered, focused);
	}

	/** A checkbox of the game's size (the font's height and eight), with the kit's twelve-pixel box in its middle. */
	public static void checkbox(GuiGraphics graphics, int x, int y, int size, boolean on, boolean active, boolean hovered) {
		int inset = Math.max(0, (size - 12) / 2);
		MenuDraw.checkbox(graphics, x + inset, y + inset, on, !active, hovered);
	}

	public static void textBox(GuiGraphics graphics, int x, int y, int width, int height, boolean active, boolean focused) {
		MenuDraw.textBox(graphics, x, y, width, height, active, focused);
	}

	/** A menu's background, in place of the game's dark tiled texture: the panel's colour, a little see-through. */
	public static void menuBackground(GuiGraphics graphics, int x, int y, int width, int height) {
		graphics.fill(x, y, x + width, y + height, 0xB00D0E11);
	}

	/** A list's background, in place of the game's darker tiles. */
	public static void listBackground(GuiGraphics graphics, int left, int top, int right, int bottom) {
		graphics.fill(left, top, right, bottom, 0x70000000);
	}

	/** The rules above and below a list, in place of the game's two-pixel textured ones. */
	public static void listRules(GuiGraphics graphics, int left, int top, int right, int bottom) {
		graphics.fill(left, top - 1, right, top, 0xFF2B2E36);
		graphics.fill(left, bottom, right, bottom + 1, 0xFF2B2E36);
	}
}
