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
		assertTrue(renderer.contains("GlslPreprocessor.process(\"sky/clouds.frag\", shaders, withScene(CLOUD_PATTERN ? Map.of() : Map.of(\"CLOUDS_HASHED\", \"\")))"));
	}

	/** GLSL's mod, in floats. */
	private static float mod(float x, float y) {
		return x - y * (float) Math.floor(x / y);
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
