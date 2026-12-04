package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The title screen's record of the world or server played last reads back as written, and a bad file reads as none. */
class LastPlayedTest {
	@Test
	void aWorldAndAServerReadBackAsWritten() {
		LastPlayed world = new LastPlayed("world", "New World (2)", "My \"best\" world · é");
		assertEquals(world, LastPlayed.fromJson(world.toJson()));
		assertTrue(world.world());
		LastPlayed server = new LastPlayed("server", "play.example.net:25570", "Example");
		assertEquals(server, LastPlayed.fromJson(server.toJson()));
		assertFalse(server.world());
	}

	@Test
	void theNameShownDefaultsToTheId() {
		assertEquals(new LastPlayed("world", "Survival", "Survival"), LastPlayed.fromJson("{\"kind\":\"world\",\"id\":\"Survival\"}"));
	}

	@Test
	void aBadFileIsNoRecord() {
		assertNull(LastPlayed.fromJson(""));
		assertNull(LastPlayed.fromJson("{"));
		assertNull(LastPlayed.fromJson("[]"));
		assertNull(LastPlayed.fromJson("{\"kind\":\"realm\",\"id\":\"x\"}"));
		assertNull(LastPlayed.fromJson("{\"kind\":\"world\",\"id\":\"  \"}"));
		assertNull(LastPlayed.fromJson("{\"kind\":\"world\"}"));
		assertNull(LastPlayed.fromJson("{\"kind\":\"world\",\"id\":{}}"));
	}
}
