package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/** The clouds' pattern of drifts made once into a texture for the clouds' walk by cells (review SH10). */
class CloudPatternTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void theWalkReadsEachCellsDriftsFromATextureOfTheSameSumWhileTheSwitchIsOn() throws IOException {
		compiles("sky/cloud_pattern.frag", Map.of());
		compiles("sky/clouds.frag", Map.of("CLOUDS_HASHED", ""));
		String pattern = spaced("sky/cloud_pattern.frag"), clouds = spaced("sky/clouds.frag"), library = spaced("lib/clouds.glsl");
		// the same sum, at each whole cell of the 256 by 256 over which the pattern repeats
		assertTrue(pattern.contains("fragColor = vec4(cloudDrifts(floor(gl_FragCoord.xy)), 0.0, 0.0, 1.0);"));
		assertTrue(clouds.contains("return texelFetch(uCloudPattern, ivec2(cell) & 255, 0).r;"));
		assertTrue(clouds.contains("#else float cellDrifts(vec2 cell) { return cloudDrifts(cell); } #endif"));
		// the walk's two cell tests, and nothing else of the clouds, read it; cloudAt as the library has it otherwise
		assertTrue(library.contains("float cloudAt(vec2 place) { vec2 cell = floor(place / CLOUD_CELL); if (cloudDrifts(cell) < 1.0 - uClouds.w) return 0.0; return cloudThickness(place / CLOUD_CELL); }"));
		assertTrue(clouds.contains("float cloudAtCell(vec2 place) { vec2 cell = floor(place / CLOUD_CELL); if (cellDrifts(cell) < 1.0 - uClouds.w) return 0.0; return cloudThickness(place / CLOUD_CELL); }"));
		assertTrue(clouds.contains("float isCloud = cloudAtCell((cell + 0.5) * CLOUD_CELL);"));
		assertTrue(clouds.contains("float thickness = cloudAtCell(cloudPlace(direction * (along + out_) * 0.5));"));
		assertEquals(-1, clouds.indexOf("cloudAt("));
		// The pattern at a whole cell is that at the cell wrapped to 256, to the bit: each noise's place, its whole part
		// wrapped to its period and its fraction, are the same numbers in floats for a cell and the cell 256 on (so the same
		// hashes and the same blend), which is what the texture's wrapping relies on.
		for (int cell = -600; cell < 900; cell++) {
			int wrapped = cell & 255;
			assertEquals(Math.floorMod(cell, 256), wrapped);
			for (float[] noise : new float[][] {{0.125f, 0f, 32f}, {0.390625f, 40f, 100f}}) {
				float a = cell * noise[0] + noise[1], b = wrapped * noise[0] + noise[1];
				assertEquals(a - (float) Math.floor(a), b - (float) Math.floor(b), 0f);
				assertEquals(mod((float) Math.floor(a), noise[2]), mod((float) Math.floor(b), noise[2]), 0f);
				assertEquals(mod((float) Math.floor(a) + 1, noise[2]), mod((float) Math.floor(b) + 1, noise[2]), 0f);
			}
		}
		// the switch: on by default; off builds the pass as it was
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"))
			.replaceAll("\\s+", " ");
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.cloudPattern\", \"true\"))"));
		assertTrue(renderer.contains("GlslPreprocessor.process(\"sky/clouds.frag\", shaders, Map.of(\"CLOUDS_HASHED\", \"\"))"));
		assertTrue(renderer.contains("cloudPattern = device.createTexture(TextureDesc.of(\"clouds' pattern\", 256, 256, TextureFormat.R32F, MemoryCategory.ATMOSPHERE));"));
		assertTrue(renderer.contains("if (CLOUD_PATTERN) read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.CLOUD_PATTERN, cloudPattern, layerSampler));"));
		// (and into the float scene, review SH15, with the pass built for it as the switch above chose it, for either stage;
		// each drawn, blended or not, only where the layer can be seen, CloudBounds)
		assertTrue(renderer.contains("else drawFullscreenWithin(CLOUD_PATTERN ? cloudsProgram : cloudsHashedProgram, into, read, true, within);"));
		assertTrue(renderer.contains("GlslPreprocessor.process(\"sky/clouds.frag\", shaders, withScene(CLOUD_PATTERN ? cloudDefines() : Map.of(\"CLOUDS_HASHED\", \"\")))"));
	}

	/**
	 * The walk passes through a square of 4 by 4 cells with no cloud without reading each cell, and that leaves every cell
	 * as it was: a cell is no cloud where the greatest of its square is under the threshold, which is so only where its own
	 * drifts are, by the same test. The walk's sums are not touched.
	 */
	@Test
	void aSquareWithNoCloudIsPassedThroughWithoutReadingItsCellsWhileTheSwitchIsOn() throws IOException {
		compiles("sky/cloud_squares.frag", Map.of());
		compiles("sky/clouds.frag", Map.of("CLOUD_SQUARES", ""));
		compiles("sky/clouds.frag", Map.of("CLOUD_SQUARES", "", "CLOUDS_HASHED", ""));
		String squares = spaced("sky/cloud_squares.frag"), clouds = spaced("sky/clouds.frag");
		// the greatest of the very numbers the walk reads, from the pattern's texture: its first and every other of the sixteen
		assertTrue(squares.contains("ivec2 first = ivec2(gl_FragCoord.xy) * 4; float most = texelFetch(uCloudPattern, first, 0).r;"
			+ " for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) most = max(most, texelFetch(uCloudPattern, first + ivec2(x, y), 0).r);"
			+ " fragColor = vec4(most, 0.0, 0.0, 1.0);"));
		// read against the threshold each cell is tested against, the square of the cell wrapped as the pattern is
		assertTrue(clouds.contains("ivec2 cellSquare = (ivec2(cell) & 255) >> 2; if (cellSquare != square) { square = cellSquare;"
			+ " clear = texelFetch(uCloudSquares, square, 0).r < 1.0 - uClouds.w; }"));
		assertTrue(clouds.contains("float isCloud = clear ? 0.0 : cloudAtCell((cell + 0.5) * CLOUD_CELL); #else float isCloud = cloudAtCell((cell + 0.5) * CLOUD_CELL); #endif"));
		assertTrue(clouds.contains("if (cellDrifts(cell) < 1.0 - uClouds.w) return 0.0;"));

		// For any pattern and any threshold, a cell whose square is clear is not cloud, below nought too.
		java.util.Random random = new java.util.Random(6);
		int passed = 0;
		for (int trial = 0; trial < 20; trial++) {
			float[] pattern = new float[256 * 256];
			for (int i = 0; i < pattern.length; i++)
				pattern[i] = random.nextInt(4) == 0 ? random.nextFloat() : (float) Math.pow(random.nextFloat(), 3);
			float[] most = new float[64 * 64];
			for (int sy = 0; sy < 64; sy++)
				for (int sx = 0; sx < 64; sx++) {
					float greatest = pattern[(sy * 4) * 256 + sx * 4];
					for (int y = 0; y < 4; y++)
						for (int x = 0; x < 4; x++)
							greatest = Math.max(greatest, pattern[(sy * 4 + y) * 256 + sx * 4 + x]);
					most[sy * 64 + sx] = greatest;
				}
			float threshold = 1.0f - random.nextFloat();
			for (int cy = -700; cy < 700; cy += 1 + random.nextInt(3))
				for (int cx = -700; cx < 700; cx += 1 + random.nextInt(3)) {
					int sx = (cx & 255) >> 2, sy = (cy & 255) >> 2;
					if (most[sy * 64 + sx] < threshold) {
						passed++;
						assertTrue(pattern[(cy & 255) * 256 + (cx & 255)] < threshold, "cell " + cx + ", " + cy);
					}
				}
		}
		assertTrue(passed > 10_000, "the test saw cells of clear squares: " + passed);

		// the switch: on by default, with the pattern only; off builds the pass as it was before it
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"))
			.replaceAll("\\s+", " ");
		assertTrue(renderer.contains("CLOUD_SQUARES = CLOUD_PATTERN && Boolean.parseBoolean(System.getProperty(\"aetheris.cloudSquares\", \"true\"));"));
		assertTrue(renderer.contains("return CLOUD_SQUARES ? Map.of(\"CLOUD_SQUARES\", \"\") : Map.of();"));
		assertTrue(renderer.contains("cloudSquares = device.createTexture(TextureDesc.of(\"clouds' squares\", 64, 64, TextureFormat.R32F, MemoryCategory.ATMOSPHERE));"));
		assertTrue(renderer.contains("if (CLOUD_SQUARES) read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.CLOUD_SQUARES, cloudSquares, layerSampler));"));
		assertTrue(renderer.contains("GlslPreprocessor.process(\"sky/clouds.frag\", shaders, cloudDefines())"));
	}

	/** GLSL's mod, in floats. */
	private static float mod(float x, float y) {
		return x - y * (float) Math.floor(x / y);
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
