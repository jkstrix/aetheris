package com.comedymonkey.aetheris.far.render;

import org.joml.Matrix4f;

/**
 * The depth pyramid (cull/pyramid.comp) and far terrain's test of a box against it (far/cull.comp, hidden), written out
 * again in Java, in floats as the GPU works, for tests and measurements. The pyramid is the one the game's terrain is
 * culled against, and must be changed with that shader. Far terrain's occlusion test was taken out by review FAR19 (FR1
 * measured it as a loss, and it was off from then on): its arithmetic is kept here as what FarCullMeasurements measured,
 * and as the record of a test to try elsewhere.
 */
final class PyramidMirror {
	/** far/cull.comp: a box is made this much larger all round, in blocks, and by this share of its farthest distance. */
	static final float GROW_BLOCKS = 1.0f, GROW_SHARE = 0.004f;
	/** far/cull.comp: a corner this near the camera's plane, or behind it, and the box is not hidden. */
	static final float NEAREST_W = 0.05f;

	final float[][] levels;
	final int[] widths, heights;

	private PyramidMirror(float[][] levels, int[] widths, int[] heights) {
		this.levels = levels;
		this.widths = widths;
		this.heights = heights;
	}

	/** Builds the pyramid from a frame's depth (rows from the bottom), as TerrainRenderer and cull/pyramid.comp do. */
	static PyramidMirror build(float[] depth, int width, int height) {
		int w = Math.max(1, width / 2), h = Math.max(1, height / 2);
		int count = 32 - Integer.numberOfLeadingZeros(Math.max(w, h));
		float[][] levels = new float[count][];
		int[] widths = new int[count], heights = new int[count];
		float[] source = depth;
		int sourceWidth = width, sourceHeight = height;
		for (int level = 0; level < count; level++) {
			int lw = Math.max(1, w >> level), lh = Math.max(1, h >> level);
			float[] made = new float[lw * lh];
			int reachX = 2 + (sourceWidth & 1), reachY = 2 + (sourceHeight & 1);
			for (int y = 0; y < lh; y++)
				for (int x = 0; x < lw; x++) {
					float farthest = 0;
					for (int dy = 0; dy < reachY; dy++)
						for (int dx = 0; dx < reachX; dx++)
							farthest = Math.max(farthest, source[Math.min(y * 2 + dy, sourceHeight - 1) * sourceWidth + Math.min(x * 2 + dx, sourceWidth - 1)]);
					made[y * lw + x] = farthest;
				}
			levels[level] = made;
			widths[level] = lw;
			heights[level] = lh;
			source = made;
			sourceWidth = lw;
			sourceHeight = lh;
		}
		return new PyramidMirror(levels, widths, heights);
	}

	/**
	 * far/cull.comp's hidden: whether everything already drawn where the box (least x, y, z, then greatest, relative to the
	 * camera) appears is nearer than the nearest point of it, the box grown as the shader grows it.
	 */
	boolean hidden(double[] box, Matrix4f matrix, int frameWidth, int frameHeight) {
		float lowX = (float) box[0], lowY = (float) box[1], lowZ = (float) box[2], highX = (float) box[3], highY = (float) box[4], highZ = (float) box[5];
		float farX = Math.max(Math.abs(lowX), Math.abs(highX)), farY = Math.max(Math.abs(lowY), Math.abs(highY)), farZ = Math.max(Math.abs(lowZ), Math.abs(highZ));
		float grow = GROW_BLOCKS + GROW_SHARE * (float) Math.sqrt(farX * farX + farY * farY + farZ * farZ);
		lowX -= grow;
		lowY -= grow;
		lowZ -= grow;
		highX += grow;
		highY += grow;
		highZ += grow;
		float fromX = 1, fromY = 1, toX = 0, toY = 0, nearest = 1;
		for (int i = 0; i < 8; i++) {
			float x = (i & 1) != 0 ? highX : lowX, y = (i & 2) != 0 ? highY : lowY, z = (i & 4) != 0 ? highZ : lowZ;
			float cx = matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30();
			float cy = matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31();
			float cz = matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32();
			float cw = matrix.m03() * x + matrix.m13() * y + matrix.m23() * z + matrix.m33();
			if (cw <= NEAREST_W)
				return false;
			float px = cx / cw * 0.5f + 0.5f, py = cy / cw * 0.5f + 0.5f, pz = cz / cw * 0.5f + 0.5f;
			fromX = Math.min(fromX, px);
			fromY = Math.min(fromY, py);
			toX = Math.max(toX, px);
			toY = Math.max(toY, py);
			nearest = Math.min(nearest, pz);
		}
		// a texel of the largest level more all round
		float pyramidWidth = widths[0], pyramidHeight = heights[0];
		fromX = clamp(fromX - 1 / pyramidWidth);
		fromY = clamp(fromY - 1 / pyramidHeight);
		toX = clamp(toX + 1 / pyramidWidth);
		toY = clamp(toY + 1 / pyramidHeight);
		float texels = Math.max(Math.max((toX - fromX) * pyramidWidth, (toY - fromY) * pyramidHeight), 1);
		int level = Math.min(Math.max((int) Math.ceil(Math.log(texels) / Math.log(2)), 0), levels.length - 1);
		int w = widths[level], h = heights[level];
		int ax = Math.min(Math.max((int) (fromX * w), 0), w - 1), ay = Math.min(Math.max((int) (fromY * h), 0), h - 1);
		int bx = Math.min(Math.max((int) (toX * w), 0), w - 1), by = Math.min(Math.max((int) (toY * h), 0), h - 1);
		float[] at = levels[level];
		float farthest = Math.max(Math.max(at[ay * w + ax], at[ay * w + bx]), Math.max(at[by * w + ax], at[by * w + bx]));
		return nearest > farthest;
	}

	private static float clamp(float value) {
		return Math.min(1, Math.max(0, value));
	}
}
