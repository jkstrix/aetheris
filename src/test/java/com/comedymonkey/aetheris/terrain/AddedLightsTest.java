package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * How lights from outside the engine are written for the lighting pass (AddedLights), and read back as lib/lighting.glsl
 * reads them: the place and reach as given, the colour held below the marks, the marks in the whole part of blue, and a
 * light's way in the whole parts of red and green.
 */
class AddedLightsTest {
	/** The colour, marks and way of a written light, taken apart as the shader takes them apart. */
	private record Read(double red, double green, double blue, int marks, int across, int up) {
		static Read of(double[] light, int at) {
			double across = Math.floor(light[at + 4] / 8), up = Math.floor(light[at + 5] / 8), marks = Math.floor(light[at + 6] / 8);
			return new Read(light[at + 4] - across * 8, light[at + 5] - up * 8, light[at + 6] - marks * 8, (int) marks, (int) across, (int) up);
		}

		boolean shadowless() {
			return ((marks - 128) & 1) != 0;
		}

		boolean shared() {
			return ((marks - 128) & 2) != 0;
		}

		int cone() {
			return (marks - 128) / 4;
		}

		double[] way() {
			return AddedLights.unfold(across / 255.0 * 2 - 1, up / 255.0 * 2 - 1);
		}
	}

	@Test
	void aPointLightKeepsItsPlaceReachAndColour() {
		double[] into = new double[14];
		assertTrue(AddedLights.point(into, 7, 10.5, -3.25, 1e6, 9.25, 0.5, 0.25, 0.125, true, false));
		assertEquals(10.5, into[7]);
		assertEquals(-3.25, into[8]);
		assertEquals(1e6, into[9]);
		assertEquals(9.25, into[10]);
		Read read = Read.of(into, 7);
		assertEquals(0.5, read.red(), 1e-12);
		assertEquals(0.25, read.green(), 1e-12);
		assertEquals(0.125, read.blue(), 1e-12);
		assertEquals(128, read.marks(), "added, shadowed, not shared, all round");
		assertEquals(0, read.across());
		assertEquals(0, read.up());
		assertEquals(0, into[0], "nothing written before where it was asked for");
	}

	@Test
	void theMarksSayShadowlessAndShared() {
		double[] into = new double[7];
		AddedLights.point(into, 0, 0, 0, 0, 5, 1, 1, 1, false, false);
		assertTrue(Read.of(into, 0).shadowless());
		assertFalse(Read.of(into, 0).shared());
		assertTrue(AddedLights.shadowless(into[6]));
		AddedLights.point(into, 0, 0, 0, 0, 5, 1, 1, 1, true, true);
		assertFalse(Read.of(into, 0).shadowless());
		assertTrue(Read.of(into, 0).shared());
		assertFalse(AddedLights.shadowless(into[6]));
		assertTrue(AddedLights.isAdded(into[6]));
		// (and what the renderer keeps of it, which is single precision)
		assertTrue(AddedLights.isAdded((float) into[6]));
	}

	/** A light-giving block's marks go up to 126 (an aim of 6 and every other mark): none of them is taken for an added light. */
	@Test
	void noLightGivingBlocksMarksAreTakenForAnAddedLight() {
		for (int marks = 0; marks <= 126; marks++) {
			double blue = 0.95 + 8 * marks;
			assertFalse(AddedLights.isAdded(blue), "marks " + marks);
			assertFalse(AddedLights.shadowless(blue), "marks " + marks);
		}
	}

	@Test
	void theColourIsHeldBelowTheMarks() {
		double[] into = new double[7];
		AddedLights.point(into, 0, 0, 0, 0, 5, 100, -2, 7.999999, true, true);
		Read read = Read.of(into, 0);
		assertEquals(AddedLights.MOST_COLOUR, read.red(), 1e-9);
		assertEquals(0, read.green());
		assertEquals(AddedLights.MOST_COLOUR, read.blue(), 1e-9);
		assertEquals(130, read.marks(), "the marks are as written, not raised by the colour");
		// as single precision, as the shaders get it, the colour still stays below the marks
		float blue = (float) into[6];
		assertEquals(130, (int) Math.floor(blue / 8.0));
	}

	@Test
	void aLightThatIsNowhereOrReachesNowhereIsNotWritten() {
		double[] into = new double[7];
		assertFalse(AddedLights.point(into, 0, Double.NaN, 0, 0, 5, 1, 1, 1, true, false));
		assertFalse(AddedLights.point(into, 0, 0, Double.POSITIVE_INFINITY, 0, 5, 1, 1, 1, true, false));
		assertFalse(AddedLights.point(into, 0, 0, 0, 0, 0, 1, 1, 1, true, false));
		assertFalse(AddedLights.point(into, 0, 0, 0, 0, -1, 1, 1, 1, true, false));
		assertFalse(AddedLights.point(into, 0, 0, 0, 0, Double.NaN, 1, 1, 1, true, false));
		assertFalse(AddedLights.point(into, 0, 0, 0, 0, 5, 1, Double.NaN, 1, true, false));
		assertFalse(AddedLights.spot(into, 0, 0, 0, 0, 5, 1, 1, 1, true, false, 0, 0, 1, 0));
		assertArrayEquals(new double[7], into, "nothing was written");
	}

	/** A dark light (a flicker's off frame) is written all the same, at no strength: it keeps its place in the choice. */
	@Test
	void aDarkLightIsWritten() {
		double[] into = new double[7];
		assertTrue(AddedLights.point(into, 0, 1, 2, 3, 5, 0, 0, 0, true, false));
		Read read = Read.of(into, 0);
		assertEquals(0, read.red() + read.green() + read.blue());
		assertEquals(128, read.marks());
	}

	@Test
	void aSpotsWayComesBackWithinAboutADegree() {
		Random random = new Random(11);
		double[] into = new double[7];
		double worst = 0;
		for (int i = 0; i < 2000; i++) {
			double x = random.nextGaussian(), y = random.nextGaussian(), z = random.nextGaussian();
			double length = Math.sqrt(x * x + y * y + z * z);
			assertTrue(AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, true, false, x * 3, y * 3, z * 3, Math.PI / 4));
			double[] way = Read.of(into, 0).way();
			double cos = (way[0] * x + way[1] * y + way[2] * z) / length;
			worst = Math.max(worst, Math.toDegrees(Math.acos(Math.min(1, cos))));
		}
		assertTrue(worst < 1.0, "the worst way came back " + worst + " degrees off");
		// and the axes, which are the folds' edges
		for (double[] axis : new double[][] {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}}) {
			AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, true, false, axis[0], axis[1], axis[2], 1);
			double[] way = Read.of(into, 0).way();
			assertTrue(way[0] * axis[0] + way[1] * axis[1] + way[2] * axis[2] > Math.cos(Math.toRadians(1)), "the way " + java.util.Arrays.toString(axis));
		}
	}

	@Test
	void aSpotsSpreadIsCountedInSteps() {
		double[] into = new double[7];
		AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, true, false, 0, -1, 0, Math.toRadians(45));
		Read read = Read.of(into, 0);
		assertEquals(Math.toRadians(45), read.cone() / 255.0 * 2 * Math.PI, 2 * Math.PI / 255 / 2 + 1e-9, "within half a step");
		assertEquals(0.5, read.red(), 1e-12, "the way does not touch the colour");
		assertEquals(0.5, read.green(), 1e-12);
		assertEquals(0.5, read.blue(), 1e-12);
		assertFalse(read.shadowless());
		// the narrowest spread is one step, never none (none is a light that shines all round)
		AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, true, false, 0, -1, 0, 1e-4);
		assertEquals(1, Read.of(into, 0).cone());
		// and the widest a full turn
		AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, true, false, 0, -1, 0, 100);
		assertEquals(255, Read.of(into, 0).cone());
	}

	@Test
	void aSpotWithNoWayShinesAllRound() {
		double[] into = new double[7];
		assertTrue(AddedLights.spot(into, 0, 0, 0, 0, 10, 0.5, 0.5, 0.5, false, true, 0, 0, 0, 1));
		Read read = Read.of(into, 0);
		assertEquals(0, read.cone());
		assertTrue(read.shadowless());
		assertTrue(read.shared());
	}
}
