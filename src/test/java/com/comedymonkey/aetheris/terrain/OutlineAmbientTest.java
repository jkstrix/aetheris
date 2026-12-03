package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/** The lighting pass's light from all round on an outline pixel (review SH2): its test, its use, and its switch. */
class OutlineAmbientTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void anOutlinePixelsLightFromAllRoundIsNotDarkenedForTiltOnlyWhileTheSwitchIsOn() throws IOException {
		String resolve = spaced("terrain/resolve.frag"), lighting = spaced("lib/lighting.glsl"), foreign = spaced("foreign/light.frag");
		// the relighting pass's own outline test, word for word, and its guard for a face of no direction
		String test = "abs(dFdx(depth)) + abs(dFdy(depth)) > 0.002 * (1.0 - depth) + 1.0e-5;";
		assertTrue(foreign.contains("bool outline = " + test));
		assertTrue(resolve.contains("#ifdef OUTLINE_AMBIENT"));
		assertTrue(resolve.contains("faceUnknown = " + test));
		assertTrue(resolve.contains("if (any(isnan(faceNormal)) || any(isinf(faceNormal))) { faceNormal = -normalize(position); faceUnknown = true; } #endif"));
		// worked out before the pixel may be thrown away (the screen's differences need every pixel of the four), and a
		// plant's face, which is set and not worked out, is known
		assertTrue(resolve.indexOf("faceUnknown = " + test) < resolve.indexOf("if (albedo.a == 0.0) discard;"));
		assertTrue(resolve.contains("faceNormal = vec3(0.0, 1.0, 0.0); // (which is known) faceUnknown = false;"));
		// what it changes: the tilt of the light from all round, and nothing else
		assertTrue(lighting.contains("bool faceUnknown = false;"));
		assertTrue(lighting.contains("float tilted = faceUnknown ? 1.0 : max(dot(normal, faceNormal), 0.3); around *= mix(1.0, tilted * tilted, 0.7);"));
		assertTrue(lighting.split("faceUnknown").length == 3, "set nowhere in the library, and read once");
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", "", "OUTLINE_AMBIENT", ""));
		// the switch: off by default (a changed look)
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("OUTLINE_AMBIENT ? Map.of(\"FAR_SHADOWS\", \"\", \"OUTLINE_AMBIENT\", \"\") : Map.of(\"FAR_SHADOWS\", \"\")"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.outlineAmbient\", \"false\"))"));
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
