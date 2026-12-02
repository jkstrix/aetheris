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

/**
 * The engine's own OpenGL shaders, each compiled here for OpenGL as the terrain renderer builds it (the same file, the
 * same defines), so that a mistake in one is found by the tests and not first when the game starts. (The ray shaders
 * and far terrain's have tests of their own: TraceShaderTest, FarShadersTest; the passes beside the terrain's are in
 * shader.EveryShaderCompilesTest.)
 */
class EngineShadersTest {
	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void theTerrainsOwnPassesCompile() {
		compiles("lib/fullscreen.vert", Map.of());
		compiles("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""));
		compiles("terrain/gbuffer.frag", Map.of());
		// (the variant for quads no fragment of which is thrown away)
		compiles("terrain/gbuffer.frag", Map.of("NO_DISCARD", ""));
		compiles("terrain/shadow.vert", Map.of("SECTION_TABLE", ""));
		compiles("terrain/shadow.frag", Map.of());
		compiles("cull/sections.comp", CulledLists.defines());
		compiles("cull/pyramid.comp", Map.of());
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", ""));
		compiles("terrain/forward.vert", Map.of());
		compiles("terrain/forward.frag", Map.of());
		compiles("foreign/light.frag", Map.of());
		compiles("foreign/light.frag", Map.of("FOREIGN_COPY", ""));
	}

	@Test
	void theSkyAndBloomCompile() {
		compiles("sky/sky.frag", Map.of());
		compiles("sky/clouds.frag", Map.of());
		compiles("sky/volumetric.frag", Map.of());
		compiles("bloom/bright.frag", Map.of());
		compiles("bloom/composite.frag", Map.of());
		compiles("bloom/blur.frag", Map.of());
		compiles("bloom/blur.frag", Map.of("HORIZONTAL", ""));
	}

	@Test
	void thePassesThatWriteThePictureAddTheSkysGrainAtTheirLastLineWhileTheSwitchIsOn() throws IOException {
		// (review SH16) the sky's own grain, half a step either way, standing still
		String grain = shader("lib/screen_grain.glsl"), sky = shader("sky/sky.frag");
		String hash = "fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453)";
		assertTrue(sky.contains(hash) && grain.contains("return (" + hash + " - 0.5) / 255.0;"));
		assertTrue(spaced(grain).contains("float screenGrain() { if (uCameraBlock.w != 1) return 0.0;"), "nothing while the switch is off");
		// at the last line of the lighting pass (lit terrain and far water), water and glass, the light in the air and bloom
		String resolve = spaced(shader("terrain/resolve.frag")), forward = spaced(shader("terrain/forward.frag"));
		assertTrue(resolve.contains("fragColor = vec4(lookFog(surface, position, fromCamera) + screenGrain(), 1.0);"));
		assertTrue(resolve.contains("fragColor = vec4(farWater(albedo.rgb, normal, faceNormal, material, lightData, position, fromCamera) + screenGrain(), 1.0);"));
		assertTrue(forward.contains("fragColor = vec4(seen + screenGrain(), 1.0);"));
		assertTrue(forward.contains("fragColor = vec4(lookFog(lookNight(picture, length(vPosition)), vPosition, fromCamera) + screenGrain(), alpha);"));
		assertTrue(spaced(shader("sky/volumetric.frag")).contains("/ amount, amount) + screenGrain();"));
		assertTrue(spaced(shader("bloom/composite.frag")).contains("if (fragColor.a > 0.0) fragColor += screenGrain();"));
		// not where the game's own shading is drawn (the engine's lighting off)
		assertTrue(resolve.contains("fragColor = vec4(applyFog(color, fogDistance(position)), 1.0);"));
		// the renderer says whether it is on in the camera's block's fourth, after the camera's own line has put nought there
		String java = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		int camera = java.indexOf(".putInt(FrameUniforms.CAMERA_BLOCK + 12, 0);"), on = java.indexOf("u.putInt(FrameUniforms.CAMERA_BLOCK + 12, SCREEN_GRAIN ? 1 : 0);");
		assertTrue(camera > 0 && on > camera);
		assertTrue(java.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.screenGrain\", \"true\"))"));
	}

	private static String shader(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path));
	}

	private static String spaced(String source) {
		return source.replaceAll("\\s+", " ");
	}

	@Test
	void thePassesBesideTheRaysCompile() {
		compiles("trace/lamps.comp", Map.of());
		compiles("trace/mirror.comp", Map.of());
		compiles("trace/depth.comp", Map.of());
		compiles("trace/bounce.frag", Map.of());
		compiles("trace/denoise.frag", Map.of());
		compiles("trace/water.frag", Map.of());
	}
}
