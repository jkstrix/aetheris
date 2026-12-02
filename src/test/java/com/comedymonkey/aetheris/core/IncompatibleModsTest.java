package com.comedymonkey.aetheris.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** The mods the engine will not run beside, each named to the player (review TD1 added Distant Horizons). */
class IncompatibleModsTest {
	@Test
	void distantHorizonsKeepsTheEngineOffAndIsNamed() {
		List<ActivationBlocker> blockers = IncompatibleMods.find(Set.of("distanthorizons")::contains);
		assertEquals(1, blockers.size());
		assertEquals(ActivationBlocker.Kind.INCOMPATIBLE_MOD, blockers.get(0).kind());
		assertEquals("Distant Horizons is installed, and draws a far terrain of its own into the frame, beside the engine's", blockers.get(0).message());
	}

	@Test
	void theOthersSayTheyReplaceTheSamePartsOfTheRenderer() {
		assertEquals("Sodium is installed, and replaces the same parts of the renderer", IncompatibleMods.find("sodium"::equals).get(0).message());
	}

	@Test
	void withNoneOfThemNothingBlocks() {
		assertTrue(IncompatibleMods.find(Set.of("create", "sable", "flywheel", "veil")::contains).isEmpty());
	}
}
