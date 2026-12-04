package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;

/**
 * The buttons kept from the game's screen for Aetheris's are those that are not the game's own: a label in the game's
 * words for that screen is the game's; a mod's own words, a key from another language file, or plain text is a mod's.
 */
class ModButtonsTest {
	private static final Set<String> TITLES = Set.of("menu.singleplayer", "menu.multiplayer", "menu.options", "menu.quit");

	@Test
	void theGamesWordsAreTheGames() {
		assertTrue(ModButtons.theGames(Component.translatable("menu.options"), TITLES));
		assertFalse(ModButtons.theGames(Component.translatable("menu.online"), TITLES), "the game's words, but not given as this screen's");
		assertFalse(ModButtons.theGames(Component.translatable("fml.menu.mods"), TITLES));
		assertFalse(ModButtons.theGames(Component.literal("Mods"), TITLES));
		assertFalse(ModButtons.theGames(Component.literal("menu.options"), TITLES), "plain text that reads like a key is not a key");
		assertFalse(ModButtons.theGames(null, TITLES));
	}

	@Test
	void theModsAreKeptInTheirOrder() {
		Map<String, Component> labels = Map.of("singleplayer", Component.translatable("menu.singleplayer"), "mods", Component.translatable("fml.menu.mods"),
			"options", Component.translatable("menu.options"), "map", Component.literal("World map"), "quit", Component.translatable("menu.quit"));
		List<String> widgets = List.of("singleplayer", "mods", "options", "map", "quit");
		assertEquals(List.of("mods", "map"), ModButtons.notTheGames(widgets, labels::get, TITLES));
	}
}
