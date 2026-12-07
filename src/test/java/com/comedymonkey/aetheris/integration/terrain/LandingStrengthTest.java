package com.comedymonkey.aetheris.integration.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * How hard water lands (WaterFlow.landingStrength): mostly by how far it has fallen. The owner, 2026-12-06, of a single
 * source's tall fall that barely stirred the water at its foot: "This long drop should have turbulence too".
 */
class LandingStrengthTest {
	@Test
	void aTallThinFallLandsHardAndAFullOneHardest() {
		float trickle = WaterFlow.landingStrength(12, 0), full = WaterFlow.landingStrength(12, 1);
		assertTrue(trickle >= 0.5f, "a single source falling twelve blocks: " + trickle);
		assertEquals(1, full, 1.0e-6f, "a river falling twelve blocks");
	}

	@Test
	void aSmallStepLandsSoftly() {
		float step = WaterFlow.landingStrength(1, 0), fullStep = WaterFlow.landingStrength(1, 1);
		assertTrue(step < 0.2f && fullStep < 0.35f, "a block's drop: " + step + ", " + fullStep);
		assertTrue(step < WaterFlow.landingStrength(12, 0), "softer than a tall fall");
	}

	/** Waterfall Foam's energy (WaterFlow.fallEnergy), as the owner's brief of 2026-12-07 scales it. */
	@Test
	void aShortDropHasNoEnergyAndATallFullFallAllOfIt() {
		assertEquals(0, WaterFlow.fallEnergy(1, 1), "a block's step, however much water");
		assertEquals(0, WaterFlow.fallEnergy(2, 1), "two blocks");
		float five = WaterFlow.fallEnergy(5, 0), fiveFull = WaterFlow.fallEnergy(5, 1);
		assertTrue(five > 0.15f && five < 0.3f && fiveFull > five && fiveFull < 0.5f, "a five-block fall: a little, " + five + " to " + fiveFull);
		assertEquals(0.5f, WaterFlow.fallEnergy(20, 0), 1.0e-6f, "a tall trickle: half");
		assertEquals(1, WaterFlow.fallEnergy(20, 1), 1.0e-6f, "a tall full fall");
		assertEquals(WaterFlow.fallEnergy(12, 1), WaterFlow.fallEnergy(40, 1), 1.0e-6f, "no more beyond twelve blocks");
	}
}
