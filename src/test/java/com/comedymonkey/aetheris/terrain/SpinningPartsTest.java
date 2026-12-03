package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Telling fast-spinning parts apart (LMP20, SpinningParts): the rigid turn fitted between what came back of a part last
 * time and this time, recovering the axis, the speed and a pivot on the axis; slow, still and moving-but-not-turning parts
 * not taken for spinning; and the cylinder a fast part sweeps, with the share of it the part covers.
 */
class SpinningPartsTest {
	/** A box from {@code low} to {@code high}, as six quads of four corners, three floats each. */
	private static float[] box(double[] low, double[] high) {
		double[][] c = new double[8][];
		for (int i = 0; i < 8; i++)
			c[i] = new double[] {(i & 1) == 0 ? low[0] : high[0], (i & 2) == 0 ? low[1] : high[1], (i & 4) == 0 ? low[2] : high[2]};
		int[][] faces = {{0, 2, 3, 1}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 6, 7, 3}, {0, 4, 6, 2}, {1, 3, 7, 5}};
		float[] out = new float[6 * 12];
		for (int f = 0; f < 6; f++)
			for (int k = 0; k < 4; k++)
				for (int a = 0; a < 3; a++)
					out[f * 12 + k * 3 + a] = (float) c[faces[f][k]][a];
		return out;
	}

	private static float[] join(float[]... parts) {
		int length = 0;
		for (float[] one : parts)
			length += one.length;
		float[] out = new float[length];
		int at = 0;
		for (float[] one : parts) {
			System.arraycopy(one, 0, out, at, one.length);
			at += one.length;
		}
		return out;
	}

	/** Turns every corner by {@code angle} about {@code axis} (a unit way) through {@code pivot} (Rodrigues). */
	private static float[] turned(float[] corners, double[] axis, double[] pivot, double angle) {
		float[] out = new float[corners.length];
		double cos = Math.cos(angle), sin = Math.sin(angle);
		for (int k = 0; k < corners.length; k += 3) {
			double[] p = {corners[k] - pivot[0], corners[k + 1] - pivot[1], corners[k + 2] - pivot[2]};
			double d = p[0] * axis[0] + p[1] * axis[1] + p[2] * axis[2];
			double[] x = {axis[1] * p[2] - axis[2] * p[1], axis[2] * p[0] - axis[0] * p[2], axis[0] * p[1] - axis[1] * p[0]};
			for (int a = 0; a < 3; a++)
				out[k + a] = (float) (p[a] * cos + x[a] * sin + axis[a] * d * (1 - cos) + pivot[a]);
		}
		return out;
	}

	private static float[] moved(float[] corners, double x, double y, double z) {
		float[] out = corners.clone();
		for (int k = 0; k < out.length; k += 3) {
			out[k] += (float) x;
			out[k + 1] += (float) y;
			out[k + 2] += (float) z;
		}
		return out;
	}

	private static FloatBuffer floats(float[] values) {
		FloatBuffer buffer = ByteBuffer.allocateDirect(values.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
		buffer.put(0, values);
		return buffer;
	}

	private static double[] unit(double x, double y, double z) {
		double length = Math.sqrt(x * x + y * y + z * z);
		return new double[] {x / length, y / length, z / length};
	}

	/** How far a point is from the line through {@code on} the way {@code axis}. */
	private static double offLine(double[] point, double[] on, double[] axis) {
		double[] d = {point[0] - on[0], point[1] - on[1], point[2] - on[2]};
		double along = d[0] * axis[0] + d[1] * axis[1] + d[2] * axis[2];
		return Math.sqrt(Math.max(d[0] * d[0] + d[1] * d[1] + d[2] * d[2] - along * along, 0));
	}

	/** A fan: two blades across the axis (z), a hub on it, and a third blade to make it lopsided; at the place given. */
	private static float[] fan() {
		return join(box(new double[] {-1.4, -0.12, -0.05}, new double[] {1.4, 0.12, 0.05}), box(new double[] {-0.12, -1.4, -0.05}, new double[] {0.12, 1.4, 0.05}),
			box(new double[] {-0.2, -0.2, -0.2}, new double[] {0.2, 0.2, 0.2}), box(new double[] {0.5, 0.5, -0.04}, new double[] {1.0, 0.9, 0.04}));
	}

	/** The fan stood on its own axis, (0.3, 0.8, 0.52), about the pivot (12.5, 70.25, -33.75). */
	private static final double[] AXIS = unit(0.3, 0.8, 0.52), PIVOT = {12.5, 70.25, -33.75};

	/** The fan, its z turned to AXIS and its middle put at PIVOT. */
	private static float[] placedFan() {
		float[] flat = fan();
		// (z to AXIS: turned about z x AXIS by the angle between them)
		double[] z = {0, 0, 1};
		double[] about = unit(z[1] * AXIS[2] - z[2] * AXIS[1], z[2] * AXIS[0] - z[0] * AXIS[2], z[0] * AXIS[1] - z[1] * AXIS[0]);
		return moved(turned(flat, about, new double[3], Math.acos(AXIS[2])), PIVOT[0], PIVOT[1], PIVOT[2]);
	}

	@Test
	void aTurnIsFittedWithItsAxisAnglePivotAndNothingLeftOver() {
		float[] before = placedFan();
		for (double degrees : new double[] {3, 10, 25.6, 60, 120, 170}) {
			float[] now = turned(before, AXIS, PIVOT, Math.toRadians(degrees));
			SpinningParts.Fit fit = SpinningParts.fit(floats(before), floats(now), 0, before.length / 3);
			assertNotNull(fit);
			assertEquals(degrees, Math.toDegrees(fit.angle()), 1.0e-3, "the angle");
			double sign = Math.signum(fit.axis()[0] * AXIS[0] + fit.axis()[1] * AXIS[1] + fit.axis()[2] * AXIS[2]);
			assertEquals(1, sign, "turned the way it turned, about the axis");
			for (int a = 0; a < 3; a++)
				assertEquals(AXIS[a], fit.axis()[a], 1.0e-4, "the axis, from corners in floats");
			assertTrue(offLine(fit.pivot(), PIVOT, AXIS) < 1.0e-3, "the pivot is on the axis: " + offLine(fit.pivot(), PIVOT, AXIS));
			assertEquals(0, fit.slide(), 1.0e-4);
			assertTrue(fit.residual() < 1.0e-4, "a true turn: " + fit.residual());
		}
		// the other way round: the same axis turned about backwards
		float[] back = turned(before, AXIS, PIVOT, Math.toRadians(-40));
		SpinningParts.Fit fit = SpinningParts.fit(floats(before), floats(back), 0, before.length / 3);
		assertEquals(40, Math.toDegrees(fit.angle()), 1.0e-3);
		assertEquals(-1, Math.signum(fit.axis()[0] * AXIS[0] + fit.axis()[1] * AXIS[1] + fit.axis()[2] * AXIS[2]));
	}

	@Test
	void aPartTurningFasterThanTenDegreesAFrameIsFastAndItsCylinderIsFound() {
		float[] before = placedFan();
		int quads = before.length / 12;
		// Create's top speed at 60 frames a second, one frame apart
		float[] now = turned(before, AXIS, PIVOT, Math.toRadians(25.6));
		SpinningParts.Spin spin = SpinningParts.spin(floats(before), floats(now), 0, quads, 1);
		assertNotNull(spin, "fast");
		assertEquals(Math.toRadians(25.6), spin.perFrame(), 1.0e-6);
		assertTrue(offLine(spin.pivot(), PIVOT, AXIS) < 1.0e-3);
		// the blades reach 1.4 along and 0.12 across: the farthest corner from the axis is at the root of their squares
		assertEquals(Math.hypot(1.4, 0.12), spin.radius(), 1.0e-4);
		// and along the axis, the hub's 0.2 each way, about the pivot (the pivot at the corners' middle's height, which the
		// lopsided blade does not move along the axis: it is as thick as the others each way)
		double middle = (spin.low() + spin.high()) / 2;
		assertEquals(0.4, spin.high() - spin.low(), 1.0e-4);
		assertTrue(Math.abs(middle) < 0.05, "the pivot near the hub's middle: " + middle);
		// over several frames between: 60 degrees over four frames is 15 a frame, fast; 36 over four is 9, not
		assertNotNull(SpinningParts.spin(floats(before), floats(turned(before, AXIS, PIVOT, Math.toRadians(60))), 0, quads, 4));
		assertNull(SpinningParts.spin(floats(before), floats(turned(before, AXIS, PIVOT, Math.toRadians(36))), 0, quads, 4));
	}

	@Test
	void slowStillAndMovedPartsAreNotFast() {
		float[] before = placedFan();
		int quads = before.length / 12;
		assertNull(SpinningParts.spin(floats(before), floats(turned(before, AXIS, PIVOT, Math.toRadians(5))), 0, quads, 1), "slow");
		assertNull(SpinningParts.spin(floats(before), floats(before.clone()), 0, quads, 1), "still");
		// pushed along (a piston's push, a contraption gliding): a move, not a turn
		assertNull(SpinningParts.spin(floats(before), floats(moved(before, 0.4, 0, 0.1)), 0, quads, 1), "moved");
		// turned and pushed along its axis at once: a screw, not a spin
		float[] screwed = moved(turned(before, AXIS, PIVOT, Math.toRadians(30)), AXIS[0] * 0.3, AXIS[1] * 0.3, AXIS[2] * 0.3);
		assertNull(SpinningParts.spin(floats(before), floats(screwed), 0, quads, 1), "screwed");
		// another part in its place: its corners scattered, no turn takes the one to the other
		Random random = new Random(20);
		float[] scattered = before.clone();
		for (int k = 0; k < scattered.length; k++)
			scattered[k] += (float) (random.nextGaussian() * 0.3);
		assertNull(SpinningParts.spin(floats(before), floats(scattered), 0, quads, 1), "changed");
	}

	@Test
	void eachPartOfADrawIsFittedOnItsOwn() {
		// two parts one after the other, as a draw's instances come back: the first turning fast, the second still
		float[] one = placedFan(), other = moved(placedFan(), 5, 0, 0);
		float[] before = join(one, other), now = join(turned(one, AXIS, PIVOT, Math.toRadians(20)), other);
		int quads = one.length / 12;
		assertNotNull(SpinningParts.spin(floats(before), floats(now), 0, quads, 1));
		assertNull(SpinningParts.spin(floats(before), floats(now), quads, quads, 1));
	}

	@Test
	void theCoverageIsThePartsAreaSeenAlongItsAxisOverItsDisc() {
		// A cube of one block on its axis (z): seen along z it covers a square of 1 (its top and bottom, each 1, counted once
		// between them), in a disc as wide as its half-diagonal: 1 / (pi / 2) = 2 / pi.
		float[] cube = box(new double[] {-0.5, -0.5, -0.5}, new double[] {0.5, 0.5, 0.5});
		double radius = Math.sqrt(0.5);
		assertEquals(2 / Math.PI, SpinningParts.coverage(floats(cube), 0, 6, new double[] {0, 0, 1}, radius), 1.0e-6);
		// a thin blade from the axis out to 1, 0.25 wide: 0.25 of pi
		float[] blade = box(new double[] {0, -0.125, -0.02}, new double[] {1, 0.125, 0.02});
		assertEquals(0.25 / Math.PI, SpinningParts.coverage(floats(blade), 0, 6, new double[] {0, 0, 1}, 1), 1.0e-6);
		// seen edge on, a blade along the axis covers nothing of the disc across it but its thin end
		assertEquals(0.04 * 0.25 / Math.PI, SpinningParts.coverage(floats(blade), 0, 6, new double[] {1, 0, 0}, 1), 1.0e-6);
		// and never more than all of it
		float[] many = join(cube, cube, cube, cube);
		assertEquals(1, SpinningParts.coverage(floats(many), 0, 24, new double[] {0, 0, 1}, 0.5), 1.0e-12);
	}

	@Test
	void aRayIsStoppedByACylinderOnlyWhereItGoesIntoItAheadAndWithinItsReach() {
		double[] axis = {0, 1, 0}, pivot = {0, 10, 0};
		// a disc of radius 2 from 9.9 to 10.1 high: a ray straight down through it from above goes in at 10.1
		double[] down = SpinningParts.span(new double[] {0.5, 15, 0.5}, new double[] {0, -1, 0}, axis, pivot, 2, -0.1, 0.1);
		assertEquals(4.9, down[0], 1.0e-9);
		assertEquals(5.1, down[1], 1.0e-9);
		assertTrue(SpinningParts.crosses(down, 20));
		assertFalse(SpinningParts.crosses(down, 4), "not within its reach");
		// one that passes beside it, or stops short of it, or starts inside it (from the part's own face)
		assertFalse(SpinningParts.crosses(SpinningParts.span(new double[] {3, 15, 0}, new double[] {0, -1, 0}, axis, pivot, 2, -0.1, 0.1), 20));
		assertFalse(SpinningParts.crosses(SpinningParts.span(new double[] {0, 15, 0}, new double[] {0, 1, 0}, axis, pivot, 2, -0.1, 0.1), 20));
		assertFalse(SpinningParts.crosses(SpinningParts.span(new double[] {1, 10, 0}, new double[] {0, -1, 0}, axis, pivot, 2, -0.1, 0.1), 20));
		// sideways along a shaft (a long cylinder of radius 0.2 from -3 to 3 along x): in at the side
		double[] shaft = SpinningParts.span(new double[] {1, 15, 0}, new double[] {0, -1, 0}, new double[] {1, 0, 0}, pivot, 0.2, -3, 3);
		assertEquals(4.8, shaft[0], 1.0e-9);
		assertEquals(5.2, shaft[1], 1.0e-9);
		// and slantwise, against stepping along the ray
		double[] way = unit(0.3, -1, 0.2);
		double[] slant = SpinningParts.span(new double[] {-1, 15, -0.6}, way, axis, pivot, 2, -0.1, 0.1);
		double inside = 0;
		for (double t = 0; t < 10; t += 1.0e-4) {
			double x = -1 + way[0] * t, y = 15 + way[1] * t, z = -0.6 + way[2] * t;
			if (x * x + z * z <= 4 && y >= 9.9 && y <= 10.1)
				inside += 1.0e-4;
		}
		assertEquals(inside, slant[1] - slant[0], 1.0e-3);
	}
}
