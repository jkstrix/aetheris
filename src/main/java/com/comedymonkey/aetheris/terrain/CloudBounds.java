package com.comedymonkey.aetheris.terrain;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * The part of the screen the clouds can be drawn in (sky/clouds.frag), worked out on the CPU so that the pass runs there
 * alone. A pixel's line of sight draws cloud only where it reaches the cloud layer within CLOUD_END blocks: with the
 * layer above the camera, where it rises more steeply than the layer's height over CLOUD_END; with the layer below, where
 * it falls more steeply than the layer's depth under the camera over CLOUD_END; and with the camera inside the layer,
 * anywhere. Each is a cone of directions round the vertical. The screen sees such a cone as the inside of a conic, which
 * is convex, so its bounding box on the screen is the box of the screen's corners inside it, the places its edge crosses
 * the screen's edges, and the places its edge runs level or upright. That box, widened by two pixels each way, holds
 * every pixel the shader draws. A check of the shader's own test at a grid of places on the screen falls back to the
 * whole screen should the box ever miss one. Pure arithmetic, for one thread.
 */
final class CloudBounds {
	/** sky/clouds.frag's CLOUD_END, and lib/clouds.glsl's CLOUD_THICK. */
	static final float CLOUD_END = 9000, CLOUD_THICK = 4;
	/** For timing both ways: the clouds drawn over the whole screen, as they were before. */
	static final boolean WHOLE_FRAME = Boolean.getBoolean("aetheris.cloudsWholeFrame");
	/** No pixel draws cloud. */
	static final int[] NONE = new int[0];
	/** The pixels added to each side of the box: room for the shader's sums in floats against these in doubles. */
	private static final int MARGIN = 2;
	/** The places checked by the shader's own test: a grid of this many steps each way, edges included. */
	private static final int CHECKS = 16;
	/**
	 * Beyond this, the cone is too narrow round the vertical for the box to be trusted to a pixel (the steepness of a line
	 * of sight changes slowly across the screen near the vertical), and the whole screen is drawn.
	 */
	private static final double NARROWEST = 0.5;

	private CloudBounds() {}

	/**
	 * The pixels the clouds can be drawn in.
	 *
	 * @param viewProjection the view as drawn, from camera-relative positions to clip space: the shader's uViewProjection,
	 *                       inverted here as the frame's uniforms invert it
	 * @param cloudHeight    the layer's underside less the camera's height (the shader's uClouds.x)
	 * @param width          the target's size in pixels, the whole of which the pass covers
	 * @return x and y from the bottom left, width and height, in pixels of the target; null for the whole target;
	 *         {@link #NONE} for none at all
	 */
	static int[] region(Matrix4fc viewProjection, float cloudHeight, int width, int height) {
		float under = cloudHeight, top = cloudHeight + CLOUD_THICK;
		// (the camera inside the layer: every line of sight is in it from the start)
		if (!(under > 0) && !(top < 0))
			return null;
		double steepest = (under > 0 ? under : -top) / (double) CLOUD_END;
		if (steepest > 1.001)
			return NONE;
		if (steepest > NARROWEST)
			return null;
		// The far point at a place x, y on the screen (-1 to 1), as the shader finds it: the inverse in floats, as the
		// uniforms hold it, times (x, y, 1, 1). Each of its four numbers is a x + b y + k.
		Matrix4f inverse = new Matrix4f(viewProjection).invert();
		double[] a = new double[4], b = new double[4], k = new double[4];
		double wScale = 0;
		for (int row = 0; row < 4; row++) {
			a[row] = inverse.get(0, row);
			b[row] = inverse.get(1, row);
			k[row] = (double) inverse.get(2, row) + inverse.get(3, row);
		}
		for (int column = 0; column < 4; column++)
			wScale += Math.abs(inverse.get(column, 3));
		// The far point must be in front, w above nought, across the whole screen, with room for the shader's rounding
		// (w is a x + b y + k: above nought at the corners, it is above nought everywhere between).
		for (int corner = 0; corner < 4; corner++) {
			double x = (corner & 1) == 0 ? -1 : 1, y = (corner & 2) == 0 ? -1 : 1;
			if (!(a[3] * x + b[3] * y + k[3] > 1.0e-6 * wScale))
				return null;
		}
		double side = under > 0 ? 1 : -1;
		// Inside the cone: side * H.y > steepest * |H.xyz|, that is side * H.y > 0 and
		// Q = (1 - steepest^2) H.y^2 - steepest^2 (H.x^2 + H.z^2) > 0, Q a quadratic in x and y with these coefficients.
		double s2 = steepest * steepest;
		double[][] q = new double[3][3];
		for (int i = 0; i < 3; i++)
			for (int j = 0; j < 3; j++)
				q[i][j] = (1 - s2) * coefficient(a, b, k, 1, i) * coefficient(a, b, k, 1, j)
					- s2 * (coefficient(a, b, k, 0, i) * coefficient(a, b, k, 0, j) + coefficient(a, b, k, 2, i) * coefficient(a, b, k, 2, j));
		Box box = new Box();
		Conic conic = new Conic(q, a, b, k, side);
		// the screen's corners inside the cone
		for (int corner = 0; corner < 4; corner++) {
			double x = (corner & 1) == 0 ? -1 : 1, y = (corner & 2) == 0 ? -1 : 1;
			if (conic.inside(x, y))
				box.add(x, y);
		}
		// where the cone's edge crosses the screen's edges
		for (double edge = -1; edge <= 1; edge += 2) {
			// x = edge: Q is q11 y^2 + 2 (q01 x + q12) y + (q00 x^2 + 2 q02 x + q22)
			if (!conic.rootsAlong(false, edge, q[1][1], 2 * (q[0][1] * edge + q[1][2]), q[0][0] * edge * edge + 2 * q[0][2] * edge + q[2][2], box))
				return null;
			if (!conic.rootsAlong(true, edge, q[0][0], 2 * (q[0][1] * edge + q[0][2]), q[1][1] * edge * edge + 2 * q[1][2] * edge + q[2][2], box))
				return null;
		}
		// where the cone's edge runs level (dQ/dx = 0: x = p y + r) and upright (dQ/dy = 0: y = p x + r)
		if (!conic.tangents(box))
			return null;
		int[] made = box.pixels(width, height);
		// the shader's own test at a grid of places: one that draws must be in the box, or the whole screen is drawn
		for (int j = 0; j <= CHECKS; j++)
			for (int i = 0; i <= CHECKS; i++) {
				double x = -1 + 2.0 * i / CHECKS, y = -1 + 2.0 * j / CHECKS;
				if (draws(a, b, k, x, y, under, top) && !holds(made, x, y, width, height))
					return null;
			}
		return made;
	}

	/** The coefficient of x (0), y (1) or the constant (2) in the far point's number {@code row}. */
	private static double coefficient(double[] a, double[] b, double[] k, int row, int which) {
		return which == 0 ? a[row] : which == 1 ? b[row] : k[row];
	}

	/** sky/clouds.frag's test of whether the line of sight through a place on the screen reaches the layer in time. */
	static boolean draws(double[] a, double[] b, double[] k, double x, double y, float under, float top) {
		double hx = a[0] * x + b[0] * y + k[0], hy = a[1] * x + b[1] * y + k[1], hz = a[2] * x + b[2] * y + k[2], hw = a[3] * x + b[3] * y + k[3];
		double fx = hx / hw, fy = hy / hw, fz = hz / hw, length = Math.sqrt(fx * fx + fy * fy + fz * fz);
		double up = fy / length, from = 0, leaves = CLOUD_END;
		if (Math.abs(up) > 1.0e-5) {
			double one = under / up, other = top / up;
			from = Math.max(Math.min(one, other), 0);
			leaves = Math.min(Math.max(one, other), leaves);
		} else if (under > 0 || top < 0) {
			return false;
		}
		return leaves > from;
	}

	/** Whether a place on the screen is within the pixels given (null: all of them; NONE: none), its pixel's middle taken. */
	private static boolean holds(int[] pixels, double x, double y, int width, int height) {
		if (pixels == null)
			return true;
		if (pixels.length == 0)
			return false;
		double column = (x + 1) * 0.5 * width - 0.5, row = (y + 1) * 0.5 * height - 0.5;
		// (a place on the screen's very edge is in the edge's pixel)
		column = Math.max(0, Math.min(width - 1, column));
		row = Math.max(0, Math.min(height - 1, row));
		return column >= pixels[0] - 1 && column <= pixels[0] + pixels[2] && row >= pixels[1] - 1 && row <= pixels[1] + pixels[3];
	}

	/** The places on the screen found so far, as a box. */
	private static final class Box {
		double left = Double.POSITIVE_INFINITY, right = Double.NEGATIVE_INFINITY, bottom = Double.POSITIVE_INFINITY, top = Double.NEGATIVE_INFINITY;

		void add(double x, double y) {
			x = Math.max(-1, Math.min(1, x));
			y = Math.max(-1, Math.min(1, y));
			left = Math.min(left, x);
			right = Math.max(right, x);
			bottom = Math.min(bottom, y);
			top = Math.max(top, y);
		}

		/** The pixels whose middles are in the box, and {@link CloudBounds#MARGIN} more each way, held to the target. */
		int[] pixels(int width, int height) {
			if (left > right)
				return NONE;
			int fromX = Math.max(0, (int) Math.floor((left + 1) * 0.5 * width - 0.5) - MARGIN);
			int toX = Math.min(width - 1, (int) Math.ceil((right + 1) * 0.5 * width - 0.5) + MARGIN);
			int fromY = Math.max(0, (int) Math.floor((bottom + 1) * 0.5 * height - 0.5) - MARGIN);
			int toY = Math.min(height - 1, (int) Math.ceil((top + 1) * 0.5 * height - 0.5) + MARGIN);
			if (fromX > toX || fromY > toY)
				return NONE;
			return new int[] {fromX, fromY, toX - fromX + 1, toY - fromY + 1};
		}
	}

	/** The cone's edge on the screen: Q = 0, on the side where side * H.y is above nought. */
	private static final class Conic {
		/** How near a place must be to the screen, and to the right side, to be taken: generous, since more is never wrong. */
		private static final double NEAR = 1.0e-7;
		final double[][] q;
		final double[] a, b, k;
		final double side;

		Conic(double[][] q, double[] a, double[] b, double[] k, double side) {
			this.q = q;
			this.a = a;
			this.b = b;
			this.k = k;
			this.side = side;
		}

		double value(double x, double y) {
			return q[0][0] * x * x + 2 * q[0][1] * x * y + q[1][1] * y * y + 2 * q[0][2] * x + 2 * q[1][2] * y + q[2][2];
		}

		/** How long the far point's x, y and z are at a place, and its y on the cone's side. */
		double length(double x, double y) {
			double hx = a[0] * x + b[0] * y + k[0], hy = a[1] * x + b[1] * y + k[1], hz = a[2] * x + b[2] * y + k[2];
			return Math.sqrt(hx * hx + hy * hy + hz * hz);
		}

		boolean onItsSide(double x, double y) {
			return side * (a[1] * x + b[1] * y + k[1]) >= -NEAR * length(x, y);
		}

		boolean inside(double x, double y) {
			double length = length(x, y);
			return onItsSide(x, y) && value(x, y) >= -NEAR * length * length;
		}

		boolean onScreen(double x, double y) {
			return Math.abs(x) <= 1 + NEAR && Math.abs(y) <= 1 + NEAR;
		}

		/**
		 * The places along one edge of the screen where Q, as a quadratic along it, is nought, added to the box.
		 *
		 * @param level whether the edge runs level (y fixed at {@code edge}, x the unknown) or upright
		 * @return false when the quadratic is too near nothing to trust, and the whole screen is to be drawn
		 */
		boolean rootsAlong(boolean level, double edge, double squared, double linear, double constant, Box box) {
			double[] roots = roots(squared, linear, constant);
			if (roots == null)
				return false;
			for (double root : roots) {
				double x = level ? root : edge, y = level ? edge : root;
				if (onScreen(x, y) && onItsSide(x, y))
					box.add(x, y);
			}
			return true;
		}

		/** The places inside the screen where the edge of the cone runs level or upright, added to the box. */
		boolean tangents(Box box) {
			double scale = 0;
			for (double[] row : q)
				for (double each : row)
					scale = Math.max(scale, Math.abs(each));
			if (Math.abs(q[0][0]) <= 1.0e-9 * scale || Math.abs(q[1][1]) <= 1.0e-9 * scale)
				return false;
			for (int along = 0; along < 2; along++) {
				// level: dQ/dx = 0 gives x = p y + r; upright: dQ/dy = 0 gives y = p x + r
				int u = along == 0 ? 0 : 1, v = 1 - u;
				double p = -q[0][1] / q[u][u], r = -q[u][2] / q[u][u];
				// Q with the first unknown put as p t + r, t the other: a quadratic in t
				double squared = q[u][u] * p * p + 2 * q[0][1] * p + q[v][v];
				double linear = 2 * q[u][u] * p * r + 2 * q[0][1] * r + 2 * q[u][2] * p + 2 * q[v][2];
				double constant = q[u][u] * r * r + 2 * q[u][2] * r + q[2][2];
				double[] roots = roots(squared, linear, constant);
				if (roots == null)
					return false;
				for (double t : roots) {
					double first = p * t + r, x = u == 0 ? first : t, y = u == 0 ? t : first;
					if (onScreen(x, y) && onItsSide(x, y))
						box.add(x, y);
				}
			}
			return true;
		}

		/**
		 * The real roots of a t^2 + b t + c, a discriminant a little under nought taken as nought (a tangent missed by
		 * rounding would be a place missed); null when the quadratic is nearly nothing at all.
		 */
		static double[] roots(double squared, double linear, double constant) {
			double scale = Math.abs(squared) + Math.abs(linear) + Math.abs(constant);
			if (scale == 0 || !Double.isFinite(scale))
				return null;
			if (Math.abs(squared) <= 1.0e-12 * scale) {
				if (Math.abs(linear) <= 1.0e-12 * scale)
					return null;
				return new double[] {-constant / linear};
			}
			double discriminant = linear * linear - 4 * squared * constant;
			if (discriminant < 0) {
				if (discriminant < -1.0e-9 * Math.max(linear * linear, Math.abs(4 * squared * constant)))
					return new double[0];
				discriminant = 0;
			}
			double root = Math.sqrt(discriminant);
			// (the root farther from nought first, the other from it, so that neither loses its digits)
			double far = (-linear - Math.copySign(root, linear)) / (2 * squared);
			double near = far != 0 ? constant / (squared * far) : 0;
			return new double[] {far, near};
		}
	}
}
