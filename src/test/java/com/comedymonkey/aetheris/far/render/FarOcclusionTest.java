package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;

/**
 * The arithmetic of far terrain's occlusion test (far/cull.comp's hidden, written out in Java as PyramidMirror;
 * docs/phases/15-far-terrain-culling-and-shader.md), tried against made-up depth and made-up pyramids:
 * <ul>
 * <li>every texel of every level of the pyramid is at least as far as every pixel of the frame it stands for;</li>
 * <li>a box is never called hidden when any pixel whose middle its outline covers has something there as far as the box's
 * nearest point or farther (so nothing that would be seen is ever left out), over thousands of random boxes, views and
 * depths, of odd and even sizes;</li>
 * <li>and the test is not empty: boxes behind a wall are left out, boxes over the sky, in front of the wall, or reaching
 * behind the camera are not.</li>
 * </ul>
 */
class FarOcclusionTest {
	private static Matrix4f view(Random random, int width, int height) {
		return new Matrix4f().perspective((float) Math.toRadians(50 + random.nextInt(40)), width / (float) height, 0.05f, 1600)
			.rotateX((float) Math.toRadians(random.nextDouble() * 30 - 15)).rotateY((float) (random.nextDouble() * Math.PI * 2));
	}

	/** Depth as the GPU stores it for a place relative to the camera; NaN if it is behind the camera. */
	private static double depthOf(Matrix4f matrix, double x, double y, double z) {
		Vector4d clip = new Vector4d(x, y, z, 1).mul(new org.joml.Matrix4d(matrix));
		return clip.w <= 0 ? Double.NaN : clip.z / clip.w * 0.5 + 0.5;
	}

	/** A made-up frame: the sky, with blocks of depth here and there, some of them walls across much of it. */
	private static float[] frame(Random random, int width, int height) {
		float[] depth = new float[width * height];
		java.util.Arrays.fill(depth, 1);
		for (int block = 0; block < 12; block++) {
			int x0 = random.nextInt(width), y0 = random.nextInt(height), x1 = Math.min(width, x0 + 1 + random.nextInt(width)), y1 = Math.min(height, y0 + 1 + random.nextInt(height));
			float d = 0.9f + random.nextFloat() * 0.1f;
			for (int y = y0; y < y1; y++)
				for (int x = x0; x < x1; x++)
					depth[y * width + x] = Math.min(depth[y * width + x], d - random.nextFloat() * 0.0001f);
		}
		return depth;
	}

	@Test
	void everyTexelIsAsFarAsEveryPixelItStandsFor() {
		Random random = new Random(1);
		int[][] sizes = {{1, 1}, {2, 3}, {7, 5}, {37, 23}, {64, 64}, {101, 47}, {160, 90}};
		for (int[] size : sizes) {
			int width = size[0], height = size[1];
			float[] depth = new float[width * height];
			for (int i = 0; i < depth.length; i++)
				depth[i] = random.nextFloat();
			PyramidMirror pyramid = PyramidMirror.build(depth, width, height);
			for (int level = 0; level < pyramid.levels.length; level++) {
				int w = pyramid.widths[level], h = pyramid.heights[level];
				for (int y = 0; y < height; y++)
					for (int x = 0; x < width; x++) {
						// the texel the pixel's middle falls in, as the shader finds it from a place on the screen
						int tx = Math.min(w - 1, (int) ((x + 0.5) / width * w)), ty = Math.min(h - 1, (int) ((y + 0.5) / height * h));
						assertTrue(pyramid.levels[level][ty * w + tx] >= depth[y * width + x], "level " + level + " of " + width + " by " + height + " at " + x + " " + y);
					}
			}
		}
	}

	@Test
	void aBoxIsNeverHiddenWhereAnyPixelItCoversShowsSomethingAsFarAsIt() {
		Random random = new Random(2);
		int hidden = 0, trials = 0;
		int[][] sizes = {{160, 90}, {161, 91}, {97, 130}};
		for (int[] size : sizes) {
			int width = size[0], height = size[1];
			for (int round = 0; round < 40; round++) {
				Matrix4f matrix = view(random, width, height);
				float[] depth = frame(random, width, height);
				PyramidMirror pyramid = PyramidMirror.build(depth, width, height);
				for (int box = 0; box < 150; box++) {
					double distance = 5 + random.nextDouble() * 1400, angle = random.nextDouble() * Math.PI * 2;
					double cx = Math.cos(angle) * distance, cz = Math.sin(angle) * distance, cy = random.nextDouble() * 200 - 100;
					double half = 1 + random.nextDouble() * 120, tall = 1 + random.nextDouble() * 150;
					double[] b = {cx - half, cy - tall, cz - half, cx + half, cy + tall, cz + half};
					trials++;
					if (!pyramid.hidden(b, matrix, width, height))
						continue;
					hidden++;
					// every corner in front: the outline on the screen, and the nearest depth, of the box as it is (not grown)
					double fromX = Double.MAX_VALUE, fromY = Double.MAX_VALUE, toX = -Double.MAX_VALUE, toY = -Double.MAX_VALUE, nearest = Double.MAX_VALUE;
					for (int i = 0; i < 8; i++) {
						double x = (i & 1) != 0 ? b[3] : b[0], y = (i & 2) != 0 ? b[4] : b[1], z = (i & 4) != 0 ? b[5] : b[2];
						Vector4d clip = new Vector4d(x, y, z, 1).mul(new org.joml.Matrix4d(matrix));
						assertTrue(clip.w > 0, "a hidden box is wholly in front of the camera");
						fromX = Math.min(fromX, (clip.x / clip.w * 0.5 + 0.5) * width);
						toX = Math.max(toX, (clip.x / clip.w * 0.5 + 0.5) * width);
						fromY = Math.min(fromY, (clip.y / clip.w * 0.5 + 0.5) * height);
						toY = Math.max(toY, (clip.y / clip.w * 0.5 + 0.5) * height);
						nearest = Math.min(nearest, clip.z / clip.w * 0.5 + 0.5);
					}
					// a fifth of a pixel more all round: the quads are drawn that much larger
					for (int y = Math.max(0, (int) Math.floor(fromY - 0.7)); y <= Math.min(height - 1, (int) Math.ceil(toY + 0.2)); y++)
						for (int x = Math.max(0, (int) Math.floor(fromX - 0.7)); x <= Math.min(width - 1, (int) Math.ceil(toX + 0.2)); x++) {
							if (x + 0.5 < fromX - 0.2 || x + 0.5 > toX + 0.2 || y + 0.5 < fromY - 0.2 || y + 0.5 > toY + 0.2)
								continue;
							assertTrue(depth[y * width + x] < nearest, "a hidden box has nothing as far as it at pixel " + x + " " + y);
						}
				}
			}
		}
		assertTrue(hidden > trials / 50, "some boxes were hidden: " + hidden + " of " + trials);
	}

	@Test
	void boxesBehindAWallAreHiddenAndThoseOverTheSkyInFrontOrBehindTheCameraAreNot() {
		int width = 320, height = 180;
		Matrix4f matrix = new Matrix4f().perspective((float) Math.toRadians(70), width / (float) height, 0.05f, 1600);
		// a wall across the whole view 100 blocks ahead, and over the top tenth of the screen the sky
		float wall = (float) depthOf(matrix, 0, 0, -100);
		float[] depth = new float[width * height];
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				depth[y * width + x] = y >= height * 9 / 10 ? 1 : wall;
		PyramidMirror pyramid = PyramidMirror.build(depth, width, height);
		assertTrue(pyramid.hidden(new double[] {-20, -30, -400, 20, 10, -300}, matrix, width, height), "behind the wall and below the sky");
		assertTrue(pyramid.hidden(new double[] {-64, -40, -1500, 64, 20, -1300}, matrix, width, height), "far behind it");
		assertFalse(pyramid.hidden(new double[] {-20, -30, -90, 20, 10, -50}, matrix, width, height), "in front of the wall");
		assertFalse(pyramid.hidden(new double[] {-20, -30, -101.5, 20, 10, -99}, matrix, width, height), "within the grown margin of the wall");
		assertFalse(pyramid.hidden(new double[] {-20, 200, -400, 20, 260, -300}, matrix, width, height), "over the sky");
		assertFalse(pyramid.hidden(new double[] {-20, -30, -400, 20, 10, 5}, matrix, width, height), "reaching behind the camera");
	}
}
