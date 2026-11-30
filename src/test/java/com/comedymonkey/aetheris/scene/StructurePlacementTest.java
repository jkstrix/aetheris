package com.comedymonkey.aetheris.scene;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Where a moving structure's blocks are in the world: a Sable pose as Sable itself takes a plot's point into the world
 * (Pose3dc.transformPosition: orientation (scale (p - rotationPoint)) + position), a Create contraption's matrix, and the
 * way back.
 */
class StructurePlacementTest {
	private static double[] apply(double[] placement, double x, double y, double z) {
		double[] into = new double[3];
		StructurePlacement.apply(placement, x, y, z, into);
		return into;
	}

	@Test
	void aPoseThatNeitherTurnsNorScalesOnlyShiftsByThePositionLessThePivot() {
		double[] placement = StructurePlacement.ofPose(10, 64, -20, 0, 0, 0, 1, 20_480_008, 72, 20_480_008, 1, 1, 1, new double[12]);
		// a plot's point twenty million blocks out comes to the world exactly, with nothing lost to rounding
		assertArrayEquals(new double[] {11, 64, -19}, apply(placement, 20_480_009, 72, 20_480_009), 0);
	}

	@Test
	void aTurnedScaledPoseAgreesWithSablesOwnSum() {
		Quaterniond turn = new Quaterniond().rotateXYZ(0.3, -1.1, 0.7);
		Vector3d position = new Vector3d(105.25, 70.5, -340.75), pivot = new Vector3d(20_480_016.5, 80.25, 20_481_000.5), scale = new Vector3d(1.5, 1.5, 1.5);
		double[] placement = StructurePlacement.ofPose(position.x, position.y, position.z, turn.x, turn.y, turn.z, turn.w, pivot.x, pivot.y, pivot.z, scale.x,
			scale.y, scale.z, new double[12]);
		Vector3d point = new Vector3d(20_480_003, 77, 20_480_990);
		// Pose3dc.transformPosition, as Sable 2.0.6 writes it
		Vector3d expected = turn.transform(new Vector3d(point).sub(pivot).mul(scale)).add(position);
		assertArrayEquals(new double[] {expected.x, expected.y, expected.z}, apply(placement, point.x, point.y, point.z), 1e-6);
	}

	@Test
	void aQuaternionNotOfUnitLengthIsMadeOne() {
		double[] unit = StructurePlacement.ofPose(0, 0, 0, 0, 0.6, 0, 0.8, 0, 0, 0, 1, 1, 1, new double[12]);
		double[] long_ = StructurePlacement.ofPose(0, 0, 0, 0, 1.2, 0, 1.6, 0, 0, 0, 1, 1, 1, new double[12]);
		assertArrayEquals(unit, long_, 1e-12);
	}

	@Test
	void aContraptionsMatrixIsTakenColumnByColumnAndShiftedToItsEntity() {
		Matrix4f turns = new Matrix4f().translate(0.5f, 0, 0.5f).rotateY((float) Math.toRadians(30)).translate(-0.5f, 0, -0.5f);
		float[] columns = turns.get(new float[16]);
		double[] placement = StructurePlacement.ofMatrix(columns, 1000.25, 65, -2000.75, new double[12]);
		org.joml.Vector3f local = turns.transformPosition(new org.joml.Vector3f(3, 1, -2));
		assertArrayEquals(new double[] {1000.25 + local.x, 65 + local.y, -2000.75 + local.z}, apply(placement, 3, 1, -2), 1e-5);
	}

	@Test
	void unapplyIsTheWayBack() {
		double[] placement = StructurePlacement.ofPose(5, 6, 7, 0.1, 0.7, -0.2, 0.68, 100, 50, 25, 2, 2, 2, new double[12]);
		double[] world = apply(placement, 103, 49, 30);
		double[] back = new double[3];
		StructurePlacement.unapply(placement, world[0], world[1], world[2], back);
		assertArrayEquals(new double[] {103, 49, 30}, back, 1e-9);
	}

	@Test
	void aPlacementThatFlattensSpaceHasNoWayBackAndGivesItsOrigin() {
		double[] flat = StructurePlacement.ofPose(5, 6, 7, 0, 0, 0, 1, 0, 0, 0, 0, 1, 1, new double[12]);
		double[] back = {9, 9, 9};
		StructurePlacement.unapply(flat, 100, 100, 100, back);
		assertEquals(0, back[0] + back[1] + back[2]);
	}
}
