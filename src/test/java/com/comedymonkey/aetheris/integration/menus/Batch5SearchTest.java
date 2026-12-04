package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The searches of the Statistics, Players and Mods screens: by name in any case, and a mod by its id too. */
class Batch5SearchTest {
	@Test
	void aStatisticIsFoundByNameInAnyCase() {
		assertTrue(AetherisStatsScreen.matches("", "Jumps"));
		assertTrue(AetherisStatsScreen.matches("JUMP", "Jumps"));
		assertTrue(AetherisStatsScreen.matches("oak", "Oak Planks"));
		assertFalse(AetherisStatsScreen.matches("birch", "Oak Planks"));
	}

	@Test
	void aPlayerIsFoundByNameInAnyCase() {
		assertTrue(AetherisPlayersScreen.matches("", "Alex"));
		assertTrue(AetherisPlayersScreen.matches("lE", "Alex"));
		assertFalse(AetherisPlayersScreen.matches("steve", "Alex"));
	}

	@Test
	void aModIsFoundByNameOrIdInAnyCaseWithoutItsColours() {
		assertTrue(AetherisModsScreen.matches("", "Aetheris", "aetheris"));
		assertTrue(AetherisModsScreen.matches("AETH", "Aetheris", "aetheris"));
		assertTrue(AetherisModsScreen.matches("neoforge", "NeoForge", "neoforge"));
		assertTrue(AetherisModsScreen.matches("create", "Create: Steam 'n' Rails", "railways"));
		assertTrue(AetherisModsScreen.matches("railways", "Create: Steam 'n' Rails", "railways"));
		assertTrue(AetherisModsScreen.matches("gold", "§6Gold§r Tools", "goldtools"));
		assertTrue(AetherisModsScreen.matches("gold tools", "§6Gold§r Tools", "gt"));
		assertFalse(AetherisModsScreen.matches("jei", "Aetheris", "aetheris"));
	}
}
