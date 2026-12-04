package com.comedymonkey.aetheris.integration.menus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

/**
 * The "From other mods" slot of a screen of Aetheris's that takes the place of one of the game's (the title and pause
 * screens). Those screens extend the game's own classes, so every mod's ScreenEvent.Init listener for the game's screen
 * runs for them too and adds its buttons to them; and a mod that adds its buttons through a mixin into the game's screen
 * is caught by building the game's own screen out of sight ({@link ModButtons}). Either way the buttons are the mod's,
 * still calling the mod's code; the screen only gives them a place in its column.
 */
final class ModSlot {
	/** The screen's own widgets: any other is a mod's. */
	private final Set<AbstractWidget> own = Collections.newSetFromMap(new IdentityHashMap<>());
	/** Buttons found on the game's screen built out of sight, kept for the screen's life (built once, not at every resize). */
	private List<AbstractWidget> outOfSight;
	/** Each mod widget's own size, as the mod made it, before the slot gave it its place. */
	private final Map<AbstractWidget, int[]> natural = new IdentityHashMap<>();
	/** A widget this narrow is an icon button (a mod's logo, a gear), kept at its size in a row rather than stretched. */
	static final int ICON = 24;

	void clear() {
		own.clear();
	}

	<W extends AbstractWidget> W own(W widget) {
		own.add(widget);
		return widget;
	}

	/**
	 * The mods' widgets on the screen now: those added by the mods' listeners, and those found out of sight that no widget
	 * on the screen is already (by class and label: the game's screen built out of sight has the mods' listeners' buttons
	 * too, so a button is shown once whichever way it came).
	 */
	List<AbstractWidget> theirs(Screen screen) {
		List<AbstractWidget> theirs = new ArrayList<>();
		Set<String> seen = new java.util.HashSet<>();
		Set<AbstractWidget> found = Collections.newSetFromMap(new IdentityHashMap<>());
		if (outOfSight != null)
			found.addAll(outOfSight);
		for (GuiEventListener child : screen.children())
			if (child instanceof AbstractWidget widget && !own.contains(widget) && !found.contains(widget) && widget.visible) {
				theirs.add(widget);
				seen.add(key(widget));
			}
		if (outOfSight != null)
			for (AbstractWidget widget : outOfSight)
				if (seen.add(key(widget)))
					theirs.add(widget);
		return theirs;
	}

	private static String key(AbstractWidget widget) {
		return widget.getClass().getName() + "|" + widget.getMessage().getString();
	}

	/**
	 * Gives the mods' widgets their places from {@code y} down a column {@code width} wide at {@code x}: a full-width row
	 * each, a line of words (a mod's heading over its buttons, as Dailies' on the pause menu) as a small heading in the
	 * menus' quiet colour, and the icon buttons side by side at their own size in rows after. Widgets found out of sight that are not
	 * shown (being on the screen already) are taken off it. Returns the {@code y} under the last.
	 */
	int place(Screen screen, List<AbstractWidget> theirs, int x, int y, int width, int step, Consumer<AbstractWidget> add,
		Consumer<AbstractWidget> remove) {
		Set<AbstractWidget> shown = Collections.newSetFromMap(new IdentityHashMap<>());
		shown.addAll(theirs);
		for (AbstractWidget widget : outOfSight())
			if (!shown.contains(widget) && screen.children().contains(widget))
				remove.accept(widget);
		List<AbstractWidget> icons = new ArrayList<>();
		for (AbstractWidget widget : theirs) {
			int[] size = natural.computeIfAbsent(widget, w -> new int[] {w.getWidth(), w.getHeight()});
			if (!screen.children().contains(widget))
				add.accept(widget);
			if (widget instanceof StringWidget heading) {
				heading.alignLeft();
				heading.setColor(com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.SUBTLE);
				heading.setPosition(x, y + 2);
				heading.setWidth(width);
				heading.setHeight(9);
				y += 14;
				continue;
			}
			if (size[0] <= ICON) {
				icons.add(widget);
				continue;
			}
			widget.setPosition(x, y);
			widget.setWidth(width);
			widget.setHeight(20);
			y += step;
		}
		int across = x;
		for (AbstractWidget widget : icons) {
			int[] size = natural.get(widget);
			if (across > x && across + size[0] > x + width) {
				across = x;
				y += step;
			}
			widget.setPosition(across, y);
			widget.setWidth(size[0]);
			widget.setHeight(Math.min(size[1], 20));
			across += size[0] + 4;
		}
		if (!icons.isEmpty())
			y += step;
		return y;
	}

	boolean builtOutOfSight() {
		return outOfSight != null;
	}

	void setOutOfSight(List<AbstractWidget> found) {
		outOfSight = List.copyOf(found);
	}

	List<AbstractWidget> outOfSight() {
		return outOfSight == null ? List.of() : outOfSight;
	}
}
