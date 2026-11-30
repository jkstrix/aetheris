package com.comedymonkey.aetheris.crossing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** The owner's run-time properties (docs/phases/16-the-portal-crossing.md): not set is nothing held and multipliers of 1. */
class CrossingOverridesTest {
	@Test
	void notSetIsNothingHeld() {
		CrossingOverrides none = CrossingOverrides.read(name -> null);
		assertNull(none.strength());
		assertFalse(none.arriving());
		assertEquals(1, none.bolts());
		assertEquals(1, none.flash());
		assertEquals(1, none.turn());
		assertEquals(1, none.pull());
		assertEquals(CrossingOverrides.NONE, none);
	}

	@Test
	void eachIsRead() {
		Map<String, String> set = Map.of("aetheris.crossing", "0.7", "aetheris.crossingArriving", "true", "aetheris.crossingBolts", "2",
			"aetheris.crossingFlash", " 0.5 ", "aetheris.crossingTurn", "0", "aetheris.crossingPull", "1.5");
		CrossingOverrides read = CrossingOverrides.read(set::get);
		assertEquals(0.7f, read.strength());
		assertTrue(read.arriving());
		assertEquals(2, read.bolts());
		assertEquals(0.5f, read.flash());
		assertEquals(0, read.turn());
		assertEquals(1.5f, read.pull());
	}

	@Test
	void nonsenseIsNotSetAndNumbersAreHeldInRange() {
		Map<String, String> set = Map.of("aetheris.crossing", "lots", "aetheris.crossingBolts", "", "aetheris.crossingFlash", "NaN", "aetheris.crossingTurn", "-3",
			"aetheris.crossingPull", "1e9");
		CrossingOverrides read = CrossingOverrides.read(set::get);
		assertNull(read.strength());
		assertEquals(1, read.bolts());
		assertEquals(1, read.flash());
		assertEquals(0, read.turn());
		assertEquals(CrossingOverrides.MOST, read.pull());
		assertEquals(1f, CrossingOverrides.read(Map.of("aetheris.crossing", "4")::get).strength());
		assertEquals(0f, CrossingOverrides.read(Map.of("aetheris.crossing", "-1")::get).strength());
	}
}
