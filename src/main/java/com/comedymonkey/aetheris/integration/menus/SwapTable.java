package com.comedymonkey.aetheris.integration.menus;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BinaryOperator;

/**
 * Which of the game's screens is swapped for one of Aetheris's as it opens, and how. A screen is found by its exact class,
 * never by what it extends: another mod's screen that extends one of the game's is that mod's, and opens as it is.
 *
 * @param <S> the screens (the game's Screen; any type in the tests)
 */
final class SwapTable<S> {
	/**
	 * How one screen is swapped.
	 *
	 * @param make   Aetheris's screen, from the screen showing now and the game's screen that is opening
	 * @param always swapped whatever the Menus setting says (the video settings screen, the only way to set the engine)
	 */
	record Entry<S>(BinaryOperator<S> make, boolean always) {}

	private final Map<Class<?>, Entry<S>> entries = new HashMap<>();

	void put(Class<? extends S> games, BinaryOperator<S> make, boolean always) {
		entries.put(games, new Entry<>(make, always));
	}

	/** How a screen of exactly this class is swapped, or null when it is not. */
	Entry<S> find(Class<?> type) {
		return entries.get(type);
	}
}
