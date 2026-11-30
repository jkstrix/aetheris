package com.comedymonkey.aetheris.compat.veil;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * The arithmetic that turns a Veil light's numbers into the engine's (VeilLightValues), on plain numbers: no Veil is
 * needed, and none is on the tests' classpath.
 */
class VeilLightValuesTest {
	@Test
	void aColourIsMadeLinearAndScaledByItsBrightnessAndTheStrength() {
		assertEquals(1, VeilLightValues.light(1, 1, 1), 1e-12);
		assertEquals(0.5, VeilLightValues.light(1, 0.5, 1), 1e-12);
		assertEquals(Math.pow(0.5, 2.2), VeilLightValues.light(0.5, 1, 1), 1e-12);
		assertEquals(Math.pow(0.8, 2.2) * 0.2 * 1.5, VeilLightValues.light(0.8, 0.2, 1.5), 1e-12);
	}

	/** Flight Goggles Compat's dyed lamp at full warmth: brightness 0.5 on a colour whose largest part is 1. */
	@Test
	void aFullDyedLampsStrongestPartIsHalfALinearUnit() {
		assertEquals(0.5, VeilLightValues.light(1, 0.5, 1), 1e-12);
		// and warming up from a quarter of that (0.25 + 0.75 × warmth, warmth 0)
		assertEquals(0.125, VeilLightValues.light(1, 0.5 * 0.25, 1), 1e-12);
	}

	@Test
	void nothingNegativeOrMissingGivesLight() {
		assertEquals(0, VeilLightValues.light(0, 1, 1));
		assertEquals(0, VeilLightValues.light(-0.5, 1, 1));
		assertEquals(0, VeilLightValues.light(1, 0, 1), "a flicker's off frame");
		assertEquals(0, VeilLightValues.light(1, -1, 1));
		assertEquals(0, VeilLightValues.light(1, 1, 0), "the strength setting at 0");
		assertEquals(0, VeilLightValues.light(Double.NaN, 1, 1));
		assertEquals(0, VeilLightValues.light(1, Double.NaN, 1));
	}

	/** The way is the orientation's inverse applied to (0, 0, 1), as Veil's area.vsh places the light: checked against JOML. */
	@Test
	void anAreaLightsWayIsItsOrientationsInverseAppliedToZ() {
		Random random = new Random(3);
		for (int i = 0; i < 500; i++) {
			Quaternionf turn = new Quaternionf((float) random.nextGaussian(), (float) random.nextGaussian(), (float) random.nextGaussian(),
				(float) random.nextGaussian());
			// (Veil does not keep its orientations of length 1; the way must not depend on the length)
			float scale = 0.2f + random.nextFloat() * 3;
			Quaternionf scaled = new Quaternionf(turn.x * scale, turn.y * scale, turn.z * scale, turn.w * scale);
			Vector3f expected = new Quaternionf(turn).normalize().conjugate().transform(new Vector3f(0, 0, 1));
			double[] way = VeilLightValues.areaWay(scaled.x, scaled.y, scaled.z, scaled.w);
			assertEquals(expected.x, way[0], 1e-4);
			assertEquals(expected.y, way[1], 1e-4);
			assertEquals(expected.z, way[2], 1e-4);
			assertEquals(1, Math.sqrt(way[0] * way[0] + way[1] * way[1] + way[2] * way[2]), 1e-9);
		}
	}

	/** Veil's own area light set to the camera (AreaLightData.setTo) is turned to shine the way the camera looks. */
	@Test
	void anAreaLightSetToTheCameraShinesTheWayTheCameraLooks() {
		Vector3f look = new Vector3f(0.3f, -0.5f, 0.8f).normalize(), up = new Vector3f(0, 1, 0);
		Quaternionf turn = new Quaternionf().identity().lookAlong(new Vector3f(look).mul(-1), up);
		double[] way = VeilLightValues.areaWay(turn.x, turn.y, turn.z, turn.w);
		assertEquals(look.x, way[0], 1e-5);
		assertEquals(look.y, way[1], 1e-5);
		assertEquals(look.z, way[2], 1e-5);
	}

	@Test
	void anOrientationOfNoLengthLeavesZ() {
		double[] way = VeilLightValues.areaWay(0, 0, 0, 0);
		assertEquals(0, way[0]);
		assertEquals(0, way[1]);
		assertEquals(1, way[2]);
	}

	@Test
	void anAreaLightsSpreadIsHeldToAFullTurn() {
		assertEquals(Math.toRadians(45), VeilLightValues.areaSpread(Math.toRadians(45)), 1e-12);
		assertEquals(2 * Math.PI, VeilLightValues.areaSpread(20), 1e-12);
		assertEquals(0, VeilLightValues.areaSpread(0));
		assertEquals(0, VeilLightValues.areaSpread(-1));
		assertEquals(0, VeilLightValues.areaSpread(Double.NaN));
	}
}
