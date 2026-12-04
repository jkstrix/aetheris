package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The Play screen's search finds a world by name or folder and a server by name or address; a ping shows as its bars. */
class PlayScreenTest {
	@Test
	void aWorldIsFoundByNameOrFolderInAnyCase() {
		assertTrue(PlayWorlds.matches("", "New World", "New World (2)"));
		assertTrue(PlayWorlds.matches("castle", "My Castle", "world"));
		assertTrue(PlayWorlds.matches("(2)", "New World", "New World (2)"));
		assertTrue(PlayWorlds.matches("ÉTÉ", "Été", "summer"));
		assertFalse(PlayWorlds.matches("nether", "My Castle", "world"));
	}

	@Test
	void aServerIsFoundByNameOrAddressInAnyCase() {
		assertTrue(PlayServers.matches("", "Example", "play.example.net"));
		assertTrue(PlayServers.matches("EXAMPLE", "Friends", "play.example.net:25570"));
		assertTrue(PlayServers.matches("friend", "Friends", "10.0.0.2"));
		assertFalse(PlayServers.matches("hypixel", "Friends", "10.0.0.2"));
	}

	@Test
	void aPingShowsAsTheGamesBars() {
		assertEquals(5, PlayDraw.bars(0));
		assertEquals(5, PlayDraw.bars(149));
		assertEquals(4, PlayDraw.bars(150));
		assertEquals(4, PlayDraw.bars(299));
		assertEquals(3, PlayDraw.bars(300));
		assertEquals(3, PlayDraw.bars(599));
		assertEquals(2, PlayDraw.bars(600));
		assertEquals(2, PlayDraw.bars(999));
		assertEquals(1, PlayDraw.bars(1000));
		assertEquals(1, PlayDraw.bars(60_000));
	}
}
