package com.comedymonkey.aetheris.integration.menus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * The buttons other mods add to one of the game's screens, for a screen of Aetheris's that takes that screen's place (the
 * title, pause and options screens), so that they are not lost with it.
 * <p>
 * The game's own screen is made and laid out out of sight, which runs every mod's listener for it
 * (NeoForge's ScreenEvent.Init), and then its widgets are sorted: a widget whose label is one of the game's own words for
 * that screen (by its key in the game's language file) is the game's, and Aetheris's screen has its own for it; any other
 * is a mod's, whether the mod added it through the event or through a mixin into the game's screen. The mod's widgets are
 * handed back as they are, still calling the mod's own code when pressed.
 */
public final class ModButtons {
	private ModButtons() {}

	/** The widgets other mods add to the game's screen, made and laid out here out of sight at the window's size. */
	public static List<AbstractWidget> of(Screen games, Set<String> gamesKeys) {
		Minecraft minecraft = Minecraft.getInstance();
		games.init(minecraft, minecraft.getWindow().getGuiScaledWidth(), minecraft.getWindow().getGuiScaledHeight());
		List<AbstractWidget> widgets = new ArrayList<>();
		for (GuiEventListener child : games.children())
			if (child instanceof AbstractWidget widget)
				widgets.add(widget);
		return notTheGames(widgets, AbstractWidget::getMessage, gamesKeys);
	}

	/** Those of the widgets whose label is not one of the game's own words, as the keys name them; in their order. */
	static <W> List<W> notTheGames(List<W> widgets, Function<W, Component> label, Set<String> gamesKeys) {
		List<W> theirs = new ArrayList<>();
		for (W widget : widgets)
			if (!theGames(label.apply(widget), gamesKeys))
				theirs.add(widget);
		return theirs;
	}

	/** Whether a label is one of the game's own words: its key in the game's language file is one of those given. */
	static boolean theGames(Component label, Set<String> gamesKeys) {
		return label != null && label.getContents() instanceof TranslatableContents words && gamesKeys.contains(words.getKey());
	}
}
