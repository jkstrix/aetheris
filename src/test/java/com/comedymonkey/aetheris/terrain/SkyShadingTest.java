package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The shading of the sky, the clouds and what they do to the ground, and of distance (batch 13 of the engineering work
 * list): each change's arithmetic, modelled here as the shader has it, and its switch.
 */
class SkyShadingTest {
	@Test
	void aCloudsShadowHasAnEdgeSoftenedOverAWidthInBlocksWhileTheSwitchIsOn() throws IOException {
		String clouds = spacedFile("lib/clouds.glsl");
		assertTrue(clouds.contains("if (uClouds.z > 1.5) {"), "softened only while the renderer says so");
		assertTrue(clouds.contains("float spread = max(CLOUD_EDGE_SHARE * 0.5, 0.5 * (CLOUD_PENUMBRA + CLOUD_PENUMBRA_SLANT * slant) * slope);"));
		assertTrue(clouds.contains("cloud = smoothstep(-spread, spread, drifts.x - (1.0 - uClouds.w) - CLOUD_EDGE_SHARE * 0.5) * cloudThickness(cells);"));
		// and as it was otherwise
		assertTrue(clouds.contains("} else { cloud = cloudSmooth(cells, CLOUD_EDGE_SHARE); }"));
		assertTrue(clouds.contains("const float CLOUD_EDGE_SHARE = 0.035,"));
		// the noise's slope is that of its blend: checked against the change of the noise itself over a small step
		for (int i = 0; i < 2000; i++) {
			double x = i * 0.7317 + 0.013, y = i * 0.4129 + 0.29;
			double[] sloped = noiseSloped(x, y, 32);
			double h = 1.0e-5;
			assertEquals(noise(x, y, 32), sloped[0], 1.0e-12);
			// (away from a step's edge, where the blend's slope is continuous anyway)
			assertEquals((noise(x + h, y, 32) - noise(x - h, y, 32)) / (2 * h), sloped[1], 1.0e-4);
			assertEquals((noise(x, y + h, 32) - noise(x, y - h, 32)) / (2 * h), sloped[2], 1.0e-4);
		}
		// the edge is never sharper than it was, and where the pattern changes slowly it is exactly as it was
		for (double slope = 0; slope < 0.05; slope += 0.0005)
			for (double slant = 64; slant < 2000; slant *= 1.5) {
				double spread = spread(slope, slant);
				assertTrue(spread >= 0.0175);
				for (double over = -0.05; over < 0.1; over += 0.001) {
					double soft = smoothstep(-spread, spread, over - 0.0175), before = smoothstep(0, 0.035, over);
					if (spread == 0.0175)
						assertEquals(before, soft, 1.0e-12);
					// (the middle of the edge stays where it was)
					if (Math.abs(over - 0.0175) < 1.0e-9)
						assertEquals(0.5, soft, 1.0e-9);
				}
			}
		// where the pattern changes as fast as it does at its steepest, the edge is some ten blocks wide under a high sun
		double steep = 0.65 * 1.5 / 128 + 0.35 * 1.5 / 40.96;
		assertEquals(10, 2 * spread(steep, 128) / steep, 0.1);
		// the switch: on by default, told to the shaders by a 2 where a 1 says there are clouds
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains(".putFloat(FrameUniforms.CLOUDS + 8, cloudy ? (SOFT_CLOUD_SHADOWS ? 2 : 1) : 0)"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.softCloudShadows\", \"true\"))"));
	}

	/** lib/clouds.glsl's cloudShadow, softened: half the width of the edge as a share of the pattern's range. */
	private static double spread(double slopePerBlock, double slant) {
		return Math.max(0.035 * 0.5, 0.5 * (8.0 + 0.015 * slant) * slopePerBlock);
	}

	private static double smoothstep(double from, double to, double x) {
		double t = Math.min(Math.max((x - from) / (to - from), 0), 1);
		return t * t * (3 - 2 * t);
	}

	/** lib/clouds.glsl's cloudHash, in doubles (the test is of the blend, not of the hash's bits). */
	private static double hash(double x, double y) {
		double a = fract(x * 0.1031), b = fract(y * 0.1030), c = fract(x * 0.0973);
		double d = a * (b + 33.33) + b * (c + 33.33) + c * (a + 33.33);
		a += d;
		b += d;
		c += d;
		return fract((a + b) * c);
	}

	private static double fract(double x) {
		return x - Math.floor(x);
	}

	private static double mod(double x, double period) {
		return x - period * Math.floor(x / period);
	}

	/** lib/clouds.glsl's cloudNoise. */
	private static double noise(double x, double y, double period) {
		double cx = Math.floor(x), cy = Math.floor(y), fx = x - cx, fy = y - cy;
		fx = fx * fx * (3 - 2 * fx);
		fy = fy * fy * (3 - 2 * fy);
		double hx = mod(cx, period), hy = mod(cy, period), nx = mod(cx + 1, period), ny = mod(cy + 1, period);
		double a = hash(hx, hy), b = hash(nx, hy), c = hash(hx, ny), d = hash(nx, ny);
		return mix(mix(a, b, fx), mix(c, d, fx), fy);
	}

	/** lib/clouds.glsl's cloudNoiseSloped. */
	private static double[] noiseSloped(double x, double y, double period) {
		double cx = Math.floor(x), cy = Math.floor(y), rx = x - cx, ry = y - cy;
		double wx = rx * rx * (3 - 2 * rx), wy = ry * ry * (3 - 2 * ry), tx = 6 * rx * (1 - rx), ty = 6 * ry * (1 - ry);
		double hx = mod(cx, period), hy = mod(cy, period), nx = mod(cx + 1, period), ny = mod(cy + 1, period);
		double a = hash(hx, hy), b = hash(nx, hy), c = hash(hx, ny), d = hash(nx, ny);
		double twist = a - b - c + d;
		return new double[] {mix(mix(a, b, wx), mix(c, d, wx), wy), tx * (b - a + twist * wy), ty * (c - a + twist * wx)};
	}

	private static double mix(double a, double b, double t) {
		return a + (b - a) * t;
	}

	/** A shader file with each run of white space made one space. */
	static String spacedFile(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
