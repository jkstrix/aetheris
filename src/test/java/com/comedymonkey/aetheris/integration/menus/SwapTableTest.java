package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A screen is swapped by its exact class only: another mod's screen that extends one of the game's is that mod's, and
 * opens as it is.
 */
class SwapTableTest {
	static class Games {}

	static class ModsOwn extends Games {}

	@Test
	void theExactClassIsFound() {
		SwapTable<Object> table = new SwapTable<>();
		table.put(Games.class, (current, opening) -> "ours", true);
		SwapTable.Entry<Object> entry = table.find(Games.class);
		assertNotNull(entry);
		assertEquals("ours", entry.make().apply(null, new Games()));
		assertTrue(entry.always());
	}

	@Test
	void aScreenThatExtendsItIsNot() {
		SwapTable<Object> table = new SwapTable<>();
		table.put(Games.class, (current, opening) -> "ours", false);
		assertNull(table.find(ModsOwn.class));
		assertNull(table.find(Object.class));
	}
}
