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

/** The haze over far terrain in the sky's colour and a depth in blocks (review SH19): its arithmetic and its switch. */
class FarHazeTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void farHazeTakesTheSkysColourAndADepthInBlocksOnlyWhileTheSwitchIsOn() throws IOException {
		String air = Files.readString(GlslCompiling.ROOT.resolve("sky/volumetric.frag")).replaceAll("\\s+", " ");
		// as it was without the define
		assertTrue(air.contains("#else toFog = 0.72 * (1.0 - exp(-away / (0.45 * uFar.y))); #endif"));
		// with it, the depth the default reach of 96 chunks gave
		assertTrue(air.contains("toFog = 0.72 * (1.0 - exp(-away / HAZE_DEPTH));"));
		assertTrue(air.contains("const float HAZE_DEPTH = 0.45 * 1536.0, HAZE_SKY_NEAR = 200.0, HAZE_SKY_FAR = 800.0;"));
		assertEquals(96 * 16, 1536);
		// the sky as sky/sky.frag draws it, with the look's, along the heading lifted to the horizon
		String sky = Files.readString(GlslCompiling.ROOT.resolve("sky/sky.frag")).replaceAll("\\s+", " ");
		assertTrue(sky.contains("lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-skyLight(direction) * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);"));
		assertTrue(air.contains("vec3 skyThere = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-skyAtmosphere(heading) * uTime.z), vec3(1.0 / 2.2)), heading), heading), heading);"));
		assertTrue(air.contains("if (away > HAZE_SKY_NEAR) { vec3 heading = normalize(vec3(direction.x + 1.0e-6, max(direction.y, 0.0), direction.z));"));
		assertTrue(air.contains("veilColour = mix(veilColour, skyThere, smoothstep(HAZE_SKY_NEAR, HAZE_SKY_FAR, away));"));
		// after the look's haze, so the ridge fades into the sky as the sky is drawn, and before the night's darkening
		assertTrue(air.indexOf("lookHaze(away, towardsSun, veilColour, veil);") < air.indexOf("vec3 skyThere"));
		assertTrue(air.indexOf("vec3 skyThere") < air.indexOf("veilColour = mix(veilColour, mix(veilColour * 0.22,"));
		compiles("sky/volumetric.frag", Map.of("HAZE_FROM_SKY", ""));
		// the switch: off by default (a changed look of distance)
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		// (built with airDefines, which holds it only while the switch is on)
		assertTrue(renderer.contains("GlslPreprocessor.process(\"sky/volumetric.frag\", shaders, airDefines())"));
		assertEquals(TerrainRenderer.HAZE_FROM_SKY, TerrainRenderer.airDefines().containsKey("HAZE_FROM_SKY"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.hazeFromSky\", \"false\"))"));
	}
}
