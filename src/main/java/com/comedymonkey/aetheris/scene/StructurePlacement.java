package com.comedymonkey.aetheris.scene;

/**
 * Where a moving structure is: how a point of its own space (in blocks) is taken into the world. Twelve numbers, three
 * rows of four: a turn (which may also scale) in the first three of each row, and a shift in the fourth, so that a
 * point p of the structure is at {@code M p + t} in the world. Kept in doubles: a Sable sub-level's own space lies
 * twenty million blocks out, where a float cannot tell one block from the next.
 */
public final class StructurePlacement {
	private StructurePlacement() {}

	/**
	 * A Sable pose (dev.ryanhcode.sable.companion.math.Pose3dc, read in Sable 2.0.6): a point p of the sub-level's plot is
	 * in the world at {@code orientation (scale (p - rotationPoint)) + position}, which is Pose3dc.transformPosition.
	 *
	 * @param qx the orientation as a quaternion (x, y, z, w); made unit length here
	 * @return {@code into}, filled
	 */
	public static double[] ofPose(double px, double py, double pz, double qx, double qy, double qz, double qw, double rx, double ry, double rz, double sx,
		double sy, double sz, double[] into) {
		double length = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
		if (length == 0)
			length = qw = 1;
		qx /= length;
		qy /= length;
		qz /= length;
		qw /= length;
		// the turn the quaternion stands for, as JOML's Quaterniond.transform applies it
		double[] turn = {1 - 2 * (qy * qy + qz * qz), 2 * (qx * qy - qz * qw), 2 * (qx * qz + qy * qw),
			2 * (qx * qy + qz * qw), 1 - 2 * (qx * qx + qz * qz), 2 * (qy * qz - qx * qw),
			2 * (qx * qz - qy * qw), 2 * (qy * qz + qx * qw), 1 - 2 * (qx * qx + qy * qy)};
		double[] scale = {sx, sy, sz}, pivot = {rx, ry, rz}, position = {px, py, pz};
		for (int row = 0; row < 3; row++) {
			double shift = position[row];
			for (int column = 0; column < 3; column++) {
				double value = turn[row * 3 + column] * scale[column];
				into[row * 4 + column] = value;
				shift -= value * pivot[column];
			}
			into[row * 4 + 3] = shift;
		}
		return into;
	}

	/**
	 * A matrix as JOML keeps a Matrix4f (sixteen numbers, column by column: what a PoseStack's last pose holds) taking
	 * points of the structure to places relative to {@code (originX, originY, originZ)} in the world: a Create
	 * contraption's {@code applyLocalTransforms} on top of the entity's place.
	 *
	 * @return {@code into}, filled
	 */
	public static double[] ofMatrix(float[] columns, double originX, double originY, double originZ, double[] into) {
		double[] origin = {originX, originY, originZ};
		for (int row = 0; row < 3; row++) {
			for (int column = 0; column < 3; column++)
				into[row * 4 + column] = columns[column * 4 + row];
			into[row * 4 + 3] = origin[row] + columns[12 + row];
		}
		return into;
	}

	/** Where a point of the structure, in its own blocks, is in the world. */
	public static void apply(double[] placement, double x, double y, double z, double[] into) {
		for (int row = 0; row < 3; row++)
			into[row] = placement[row * 4] * x + placement[row * 4 + 1] * y + placement[row * 4 + 2] * z + placement[row * 4 + 3];
	}

	/**
	 * The turn's undoing applied to a place relative to the structure's shift: where a place in the world is in the
	 * structure's own blocks. The turn may scale; a placement that flattens space (a zero scale) has no undoing, and the
	 * structure's own origin is given for any place.
	 */
	public static void unapply(double[] placement, double x, double y, double z, double[] into) {
		double a = placement[0], b = placement[1], c = placement[2], d = placement[4], e = placement[5], f = placement[6], g = placement[8],
			h = placement[9], i = placement[10];
		double det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
		double px = x - placement[3], py = y - placement[7], pz = z - placement[11];
		if (Math.abs(det) < 1.0e-12) {
			into[0] = into[1] = into[2] = 0;
			return;
		}
		double inv = 1 / det;
		into[0] = ((e * i - f * h) * px - (b * i - c * h) * py + (b * f - c * e) * pz) * inv;
		into[1] = (-(d * i - f * g) * px + (a * i - c * g) * py - (a * f - c * d) * pz) * inv;
		into[2] = ((d * h - e * g) * px - (a * h - b * g) * py + (a * e - b * d) * pz) * inv;
	}

	/**
	 * Whether any point of a box of the structure (its least and greatest corner, in its own blocks), as it is placed in the
	 * world, may be within {@code reach} of a place: the box round its eight corners, so placed, is tested. A box whose
	 * numbers are not numbers may reach.
	 */
	public static boolean boxMayReach(double[] placement, double lowX, double lowY, double lowZ, double highX, double highY, double highZ, double x, double y,
		double z, double reach) {
		double[] corner = new double[3];
		double fromX = Double.POSITIVE_INFINITY, fromY = Double.POSITIVE_INFINITY, fromZ = Double.POSITIVE_INFINITY;
		double toX = Double.NEGATIVE_INFINITY, toY = Double.NEGATIVE_INFINITY, toZ = Double.NEGATIVE_INFINITY;
		for (int c = 0; c < 8; c++) {
			apply(placement, (c & 1) == 0 ? lowX : highX, (c & 2) == 0 ? lowY : highY, (c & 4) == 0 ? lowZ : highZ, corner);
			fromX = Math.min(fromX, corner[0]);
			fromY = Math.min(fromY, corner[1]);
			fromZ = Math.min(fromZ, corner[2]);
			toX = Math.max(toX, corner[0]);
			toY = Math.max(toY, corner[1]);
			toZ = Math.max(toZ, corner[2]);
		}
		double dx = Math.max(Math.max(fromX - x, x - toX), 0), dy = Math.max(Math.max(fromY - y, y - toY), 0), dz = Math.max(Math.max(fromZ - z, z - toZ), 0);
		return !(dx * dx + dy * dy + dz * dz > reach * reach);
	}
}
