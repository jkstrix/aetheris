package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Flywheel's parts that spin fast, told apart from the rest for a blurred, part shadow (LMP20 of
 * docs/engineering-work-list.md): what the eye sees of a fan or a sail turning faster than the light's steadying can
 * follow is a soft shadow over the whole disc it sweeps, not a blade's shadow sweeping round. Each part (an instance of a
 * draw that came back from the GPU, terrain.ShapeCapture) is set against what came back of it last time, corner for
 * corner, and the rigid turn that takes the one to the other is fitted ({@link #fit}). One that turns more than about 10
 * degrees a frame ({@link #FAST_PER_FRAME}) is fast: Create's top speed, 256 turns a minute, is 25.6 degrees a frame at 60
 * frames a second, so the fit is never near half a turn, where a turn one way and the other the other way could not be
 * told apart.
 * <p>
 * A fast part is given to the tracer apart (SunTracer.setSpinners): it is seen in mirrors as it is, but stops neither the
 * sun's light nor a lamp's; in its place stands what it sweeps, a cylinder round its axis as wide as its farthest corner
 * from the axis and as long as it reaches along it ({@link Spin}), which a ray that crosses it is stopped by with the
 * chance that the part covers it: the part's area seen along its axis over the disc's ({@link #coverage}). The rays'
 * steadying averages those chances into the part shadow. Plain arithmetic on memory, kept apart so that it can be tested
 * without a graphics card.
 * <p>
 * {@code -Daetheris.blurredSpinners=true} turns it on (off by default: the picture changes, and LMP19's rule, by which
 * Flywheel's parts cast no shadow from a light within two blocks, then stands down for the parts found fast, which go
 * from the parts' set to their own). Read once.
 */
public final class SpinningParts {
	/** Whether fast-spinning parts cast a blurred, part shadow (LMP20); read once. */
	public static final boolean ON = Boolean.getBoolean("aetheris.blurredSpinners");
	/** More than this much of a turn a frame, in radians, is fast: about 10 degrees. */
	public static final double FAST_PER_FRAME = Math.toRadians(10);
	/** The most fast parts given to the tracer at once; past them a part is given as a part (a sharp shadow, as before). */
	public static final int MOST_PROXIES = 64;
	/**
	 * Each fast part's cylinder as the tracer takes it, twelve floats: the axis (a unit way) and the radius; the pivot (a
	 * point on the axis, relative to the place the corners are given relative to) and the coverage; how far the part
	 * reaches along the axis from the pivot each way (least, most); its turn a frame, in radians; and nothing.
	 */
	public static final int PROXY_FLOATS = 12, PROXY_BYTES = PROXY_FLOATS * Float.BYTES;

	private SpinningParts() {}

	/**
	 * The rigid turn that takes a part's corners last time to its corners this time (Horn's closed form: the unit
	 * quaternion is the eigenvector of the largest eigenvalue of a 4 by 4 matrix made from the corners' cross sums).
	 *
	 * @param angle    how far it turned, 0 to pi radians
	 * @param axis     the axis it turned about (a unit way; any, where it did not turn)
	 * @param pivot    a point on that axis, at the height along it of the corners' middle
	 * @param slide    how far it moved along the axis besides (a screw; nothing for a spinning part)
	 * @param residual how far, at the root of the mean square, the corners this time are from those last time turned so
	 */
	record Fit(double angle, double[] axis, double[] pivot, double slide, double residual) {}

	/**
	 * A fast part's cylinder: its axis, a point on it, the radius, how far it reaches along the axis from that point each
	 * way, the share of a ray across the disc the part covers, and its turn a frame.
	 */
	record Spin(double[] axis, double[] pivot, double radius, double low, double high, double coverage, double perFrame) {}

	/**
	 * Fits the turn of {@code count} corners, three floats each, from corner {@code first} in each of the two (the same
	 * corners in the same order: a draw whose layout is the same as last time). Null where there are fewer than three.
	 */
	static Fit fit(FloatBuffer before, FloatBuffer now, int first, int count) {
		if (count < 3)
			return null;
		double[] middleBefore = new double[3], middleNow = new double[3];
		for (int k = 0; k < count; k++)
			for (int c = 0; c < 3; c++) {
				middleBefore[c] += before.get((first + k) * 3 + c);
				middleNow[c] += now.get((first + k) * 3 + c);
			}
		for (int c = 0; c < 3; c++) {
			middleBefore[c] /= count;
			middleNow[c] /= count;
		}
		// the cross sums, s[i][j] = sum of (before - its middle)_i (now - its middle)_j
		double[][] s = new double[3][3];
		for (int k = 0; k < count; k++)
			for (int i = 0; i < 3; i++) {
				double b = before.get((first + k) * 3 + i) - middleBefore[i];
				for (int j = 0; j < 3; j++)
					s[i][j] += b * (now.get((first + k) * 3 + j) - middleNow[j]);
			}
		double[][] n = {
			{s[0][0] + s[1][1] + s[2][2], s[1][2] - s[2][1], s[2][0] - s[0][2], s[0][1] - s[1][0]},
			{s[1][2] - s[2][1], s[0][0] - s[1][1] - s[2][2], s[0][1] + s[1][0], s[2][0] + s[0][2]},
			{s[2][0] - s[0][2], s[0][1] + s[1][0], -s[0][0] + s[1][1] - s[2][2], s[1][2] + s[2][1]},
			{s[0][1] - s[1][0], s[2][0] + s[0][2], s[1][2] + s[2][1], -s[0][0] - s[1][1] + s[2][2]}};
		double[] q = largestEigenvector(n);
		// (the same turn either sign; taken with w at least nothing, so that the angle is at most half a turn)
		if (q[0] < 0)
			for (int i = 0; i < 4; i++)
				q[i] = -q[i];
		double sine = Math.sqrt(q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
		double angle = 2 * Math.atan2(sine, q[0]);
		double[] axis = sine > 1.0e-12 ? new double[] {q[1] / sine, q[2] / sine, q[3] / sine} : new double[] {0, 1, 0};
		double[][] r = turn(q);
		// what is left over once the middle is turned: t = middle now - R middle before
		double[] t = new double[3];
		for (int i = 0; i < 3; i++)
			t[i] = middleNow[i] - (r[i][0] * middleBefore[0] + r[i][1] * middleBefore[1] + r[i][2] * middleBefore[2]);
		double slide = dot(t, axis);
		// A point p on the axis is where (I - R) p = t across the axis. In a plane across it, with u and v such that u, v
		// and the axis are right-handed, R turns u to cos u + sin v and v to -sin u + cos v.
		double[] u = across(axis), v = cross(axis, u);
		double cos = Math.cos(angle), sin = Math.sin(angle), tu = dot(t, u), tv = dot(t, v);
		double det = (1 - cos) * (1 - cos) + sin * sin;
		double alpha = 0, beta = 0;
		if (det > 1.0e-18) {
			alpha = ((1 - cos) * tu - sin * tv) / det;
			beta = (sin * tu + (1 - cos) * tv) / det;
		}
		double height = dot(middleNow, axis);
		double[] pivot = new double[3];
		for (int i = 0; i < 3; i++)
			pivot[i] = axis[i] * height + u[i] * alpha + v[i] * beta;
		double squares = 0;
		for (int k = 0; k < count; k++) {
			double[] b = {before.get((first + k) * 3), before.get((first + k) * 3 + 1), before.get((first + k) * 3 + 2)};
			for (int i = 0; i < 3; i++) {
				double moved = r[i][0] * b[0] + r[i][1] * b[1] + r[i][2] * b[2] + t[i] - now.get((first + k) * 3 + i);
				squares += moved * moved;
			}
		}
		return new Fit(angle, axis, pivot, slide, Math.sqrt(squares / count));
	}

	/**
	 * Whether a part whose corners are given is spinning fast, and its cylinder if it is: its turn since last time fitted,
	 * taken over the frames between, more than {@link #FAST_PER_FRAME} a frame, and the turn a true one (the corners this
	 * time where the fitted turn puts last time's, to within a hundredth of a block and 2% of the part's radius, and no
	 * slide along the axis to speak of: a piston's push, a part that changed shape, or another part come into its place
	 * is not a spin). Null for a part that is not.
	 *
	 * @param corners the part's corners this time, by quads, four corners of three floats each, as the tracer takes them
	 * @param first   its first quad
	 * @param quads   how many quads it has
	 * @param frames  how many frames there were between the two (at least one)
	 */
	static Spin spin(FloatBuffer before, FloatBuffer corners, int first, int quads, int frames) {
		Fit fit = fit(before, corners, first * 4, quads * 4);
		if (fit == null)
			return null;
		double perFrame = fit.angle() / Math.max(frames, 1);
		if (!(perFrame > FAST_PER_FRAME))
			return null;
		double[] axis = fit.axis(), pivot = fit.pivot();
		double radius = 0, low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
		for (int k = first * 4; k < (first + quads) * 4; k++) {
			double[] off = {corners.get(k * 3) - pivot[0], corners.get(k * 3 + 1) - pivot[1], corners.get(k * 3 + 2) - pivot[2]};
			double along = dot(off, axis);
			low = Math.min(low, along);
			high = Math.max(high, along);
			double squared = dot(off, off) - along * along;
			radius = Math.max(radius, Math.sqrt(Math.max(squared, 0)));
		}
		if (radius < 1.0e-3 || fit.residual() > 0.01 + 0.02 * radius || Math.abs(fit.slide()) > 0.01 + 0.02 * radius)
			return null;
		return new Spin(axis, pivot, radius, low, high, coverage(corners, first, quads, axis, radius), perFrame);
	}

	/**
	 * The share of a ray across a part's disc, along its axis, that the part covers as it spins: its quads' area seen along
	 * the axis over the disc's, pi r squared, at most all of it. Each quad's area as seen along the axis is half the length
	 * of the cross of its diagonals taken along the axis; a closed part is seen through twice (its faces towards the axis
	 * and away from it), so half the sum is the area it covers. A part of single faces (a sail of one quad) is counted at
	 * half what it covers.
	 */
	static double coverage(FloatBuffer corners, int first, int quads, double[] axis, double radius) {
		double seen = 0;
		for (int q = first; q < first + quads; q++) {
			int at = q * 12;
			double[] one = {corners.get(at + 6) - corners.get(at), corners.get(at + 7) - corners.get(at + 1), corners.get(at + 8) - corners.get(at + 2)};
			double[] other = {corners.get(at + 9) - corners.get(at + 3), corners.get(at + 10) - corners.get(at + 4), corners.get(at + 11) - corners.get(at + 5)};
			seen += Math.abs(dot(cross(one, other), axis)) * 0.5;
		}
		return Math.min(seen * 0.5 / (Math.PI * radius * radius), 1);
	}

	/**
	 * Puts a fast part's cylinder down as the tracer takes it ({@link #PROXY_FLOATS} floats, from float {@code at}).
	 */
	static void put(ByteBuffer into, int index, Spin spin) {
		int at = index * PROXY_BYTES;
		double[] axis = spin.axis(), pivot = spin.pivot();
		into.putFloat(at, (float) axis[0]).putFloat(at + 4, (float) axis[1]).putFloat(at + 8, (float) axis[2]).putFloat(at + 12, (float) spin.radius());
		into.putFloat(at + 16, (float) pivot[0]).putFloat(at + 20, (float) pivot[1]).putFloat(at + 24, (float) pivot[2]).putFloat(at + 28, (float) spin.coverage());
		into.putFloat(at + 32, (float) spin.low()).putFloat(at + 36, (float) spin.high()).putFloat(at + 40, (float) spin.perFrame()).putFloat(at + 44, 0);
	}

	/**
	 * How far along a ray it is within a cylinder, as the ray shader works it out (vk/traced_light_spinners.glsl's
	 * spinnerSpan, line for line): {enter, leave}; enter more than leave where it never is. The ray from {@code from} the
	 * unit way {@code along}; the cylinder round {@code axis} through {@code pivot}, of {@code radius}, from {@code low} to
	 * {@code high} along the axis.
	 */
	static double[] span(double[] from, double[] along, double[] axis, double[] pivot, double radius, double low, double high) {
		double[] off = {from[0] - pivot[0], from[1] - pivot[1], from[2] - pivot[2]};
		double startHeight = dot(off, axis), wayHeight = dot(along, axis);
		double[] offAcross = {off[0] - axis[0] * startHeight, off[1] - axis[1] * startHeight, off[2] - axis[2] * startHeight};
		double[] wayAcross = {along[0] - axis[0] * wayHeight, along[1] - axis[1] * wayHeight, along[2] - axis[2] * wayHeight};
		double a = dot(wayAcross, wayAcross), b = dot(offAcross, wayAcross), c = dot(offAcross, offAcross) - radius * radius;
		double enter, leave;
		if (a < 1.0e-8) {
			if (c > 0)
				return new double[] {1, 0};
			enter = -1.0e30;
			leave = 1.0e30;
		} else {
			double d = b * b - a * c;
			if (d < 0)
				return new double[] {1, 0};
			double root = Math.sqrt(d);
			enter = (-b - root) / a;
			leave = (-b + root) / a;
		}
		if (Math.abs(wayHeight) < 1.0e-8) {
			if (startHeight < low || startHeight > high)
				return new double[] {1, 0};
		} else {
			double one = (low - startHeight) / wayHeight, other = (high - startHeight) / wayHeight;
			enter = Math.max(enter, Math.min(one, other));
			leave = Math.min(leave, Math.max(one, other));
		}
		return new double[] {enter, leave};
	}

	/**
	 * Whether a ray of that reach is one a cylinder may stop (spinnerStops): it goes into the cylinder ahead of where it
	 * starts and before its reach. A ray that starts inside one (from the part's own faces, or a lamp within what it
	 * sweeps) is not stopped by it.
	 */
	static boolean crosses(double[] span, double reach) {
		return span[0] <= span[1] && span[0] > 0 && span[0] < reach;
	}

	// ---- small arithmetic

	private static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	private static double[] cross(double[] a, double[] b) {
		return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	/** A unit way across a unit way. */
	private static double[] across(double[] axis) {
		double[] other = Math.abs(axis[0]) < 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
		double[] u = cross(axis, other);
		double length = Math.sqrt(dot(u, u));
		return new double[] {u[0] / length, u[1] / length, u[2] / length};
	}

	/** The turn a unit quaternion (w, x, y, z) stands for, as a 3 by 3 matrix. */
	private static double[][] turn(double[] q) {
		double w = q[0], x = q[1], y = q[2], z = q[3];
		return new double[][] {
			{w * w + x * x - y * y - z * z, 2 * (x * y - w * z), 2 * (x * z + w * y)},
			{2 * (x * y + w * z), w * w - x * x + y * y - z * z, 2 * (y * z - w * x)},
			{2 * (x * z - w * y), 2 * (y * z + w * x), w * w - x * x - y * y + z * z}};
	}

	/** The unit eigenvector of a symmetric 4 by 4 matrix's largest eigenvalue, by Jacobi's turns. */
	static double[] largestEigenvector(double[][] matrix) {
		double[][] a = new double[4][4], v = new double[4][4];
		for (int i = 0; i < 4; i++) {
			a[i] = matrix[i].clone();
			v[i][i] = 1;
		}
		for (int sweep = 0; sweep < 64; sweep++) {
			double off = 0, scale = 0;
			for (int i = 0; i < 4; i++)
				for (int j = 0; j < 4; j++) {
					if (i != j)
						off += a[i][j] * a[i][j];
					scale += a[i][j] * a[i][j];
				}
			if (off <= 1.0e-24 * Math.max(scale, 1.0e-300))
				break;
			for (int p = 0; p < 3; p++)
				for (int q = p + 1; q < 4; q++) {
					if (Math.abs(a[p][q]) < 1.0e-300)
						continue;
					double theta = (a[q][q] - a[p][p]) / (2 * a[p][q]);
					double t = Math.signum(theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
					if (theta == 0)
						t = 1;
					double c = 1 / Math.sqrt(t * t + 1), s = t * c;
					for (int k = 0; k < 4; k++) {
						double kp = a[k][p], kq = a[k][q];
						a[k][p] = c * kp - s * kq;
						a[k][q] = s * kp + c * kq;
					}
					for (int k = 0; k < 4; k++) {
						double pk = a[p][k], qk = a[q][k];
						a[p][k] = c * pk - s * qk;
						a[q][k] = s * pk + c * qk;
					}
					for (int k = 0; k < 4; k++) {
						double kp = v[k][p], kq = v[k][q];
						v[k][p] = c * kp - s * kq;
						v[k][q] = s * kp + c * kq;
					}
				}
		}
		int best = 0;
		for (int i = 1; i < 4; i++)
			if (a[i][i] > a[best][best])
				best = i;
		double[] vector = {v[0][best], v[1][best], v[2][best], v[3][best]};
		double length = Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2] + vector[3] * vector[3]);
		for (int i = 0; i < 4; i++)
			vector[i] /= length;
		return vector;
	}
}
