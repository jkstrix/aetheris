package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The mod's torches are on unless the player switched them off (BuiltInTorches): turned on the first time, put back
 * when something else leaves them out (the game drops every chosen pack after an error loading them; in the owner's
 * modpack: "torch resource pack wasn't on in modpack"), and left off once the player says so.
 */
class BuiltInTorchesTest {
	private static final String ID = BuiltInTorches.PACK_ID;

	@Test
	void turnedOnTheFirstTimeUnderThePlayersOwnPacks(@TempDir Path dir) {
		Path mark = dir.resolve("aetheris/torches-offered");
		List<String> chosen = new ArrayList<>(List.of("vanilla", "mod_resources", "file/Mine.zip"));
		assertTrue(BuiltInTorches.keepChosen(chosen, true, mark));
		assertEquals(List.of("vanilla", "mod_resources", ID, "file/Mine.zip"), chosen);
		assertTrue(Files.exists(mark));
	}

	@Test
	void putBackAfterTheGameDroppedEveryPack(@TempDir Path dir) {
		Path mark = dir.resolve("torches-offered");
		List<String> chosen = new ArrayList<>(List.of("vanilla"));
		BuiltInTorches.keepChosen(chosen, true, mark);
		// (the game's recovery after an error loading resource packs: Minecraft.clearResourcePacksOnError)
		chosen.clear();
		chosen.add("vanilla");
		assertTrue(BuiltInTorches.keepChosen(chosen, true, mark));
		assertTrue(chosen.contains(ID));
	}

	@Test
	void leftOffOnceThePlayerSwitchesThemOff(@TempDir Path dir) {
		Path mark = dir.resolve("torches-offered");
		List<String> chosen = new ArrayList<>(List.of("vanilla"));
		BuiltInTorches.keepChosen(chosen, true, mark);
		chosen.remove(ID);
		BuiltInTorches.chosenByPlayer(chosen, mark);
		assertFalse(BuiltInTorches.keepChosen(chosen, true, mark));
		assertFalse(chosen.contains(ID));
		// and back on when they turn them on again
		chosen.add(ID);
		BuiltInTorches.chosenByPlayer(chosen, mark);
		chosen.remove(ID);
		assertTrue(BuiltInTorches.keepChosen(chosen, true, mark));
	}

	@Test
	void anOlderMarkIsNoWordAgainstThem(@TempDir Path dir) throws Exception {
		Path mark = dir.resolve("torches-offered");
		Files.writeString(mark, "The Aetheris torches were turned on once; switched off, they stay off.\n");
		List<String> chosen = new ArrayList<>(List.of("vanilla"));
		assertTrue(BuiltInTorches.keepChosen(chosen, true, mark));
	}

	@Test
	void nothingWithoutThePack(@TempDir Path dir) {
		List<String> chosen = new ArrayList<>(List.of("vanilla"));
		assertFalse(BuiltInTorches.keepChosen(chosen, false, dir.resolve("torches-offered")));
		assertEquals(List.of("vanilla"), chosen);
	}
}
