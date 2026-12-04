package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * The Settings screen opened in place of one of the game's settings screens goes back where the game's would, not to the
 * screen showing as it opened, so that Done never goes round between two screens (found by the owner, 2026-12-04).
 */
class SettingsWayBackTest {
	/** A screen, standing in for the game's: its name, and the screen it goes back to (null: none known). */
	private record Fake(String name, Fake back, boolean readable) {}

	private static Object read(Fake screen) {
		return screen.readable() ? screen.back() : Menus.UNREAD;
	}

	@Test
	void doneOnSettingsLeavesForWhereTheGamesOptionsGoBack() {
		// with the game's menus, the game's Options (from the pause screen) opened Video settings, which is always the
		// Settings screen, going back to the game's Options; the menus were then switched on, and Done pressed
		Fake pause = new Fake("pause", null, true);
		Fake gamesOptions = new Fake("game's Options", pause, true);
		Fake leaving = new Fake("Settings", gamesOptions, true);
		// the game's Options opens again, and is the Settings screen: it goes back to the pause screen, not the one left
		assertEquals(pause, Menus.wayBack(gamesOptions, leaving, SettingsWayBackTest::read));
	}

	@Test
	void theScreenShowingIsTheWayBackOnlyWhenTheGamesCannotBeRead() {
		Fake pause = new Fake("pause", null, true);
		Fake unreadable = new Fake("a sub-screen", pause, false);
		Fake showing = new Fake("showing", null, true);
		assertEquals(showing, Menus.wayBack(unreadable, showing, SettingsWayBackTest::read));
	}

	@Test
	void noWayBackIsKeptAsNone() {
		// the game's screen goes back to nothing (it closes to the game): so does the Settings screen
		Fake toNothing = new Fake("game's Options", null, true);
		Fake showing = new Fake("showing", null, true);
		assertNull(Menus.wayBack(toNothing, showing, SettingsWayBackTest::read));
	}
}
