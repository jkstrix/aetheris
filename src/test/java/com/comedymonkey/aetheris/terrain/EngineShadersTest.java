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
	void theStillGrainsMoveWithTheJittersPhaseOnlyWhileTheWorldIsShiftedAndTheSwitchIsOn() throws java.io.IOException {
		// (review SH18) the same interleaved gradient noise as each had, moved by Jimenez's step for each phase
		String number = java.nio.file.Files.readString(GlslCompiling.ROOT.resolve("lib/pixel_number.glsl")).replaceAll("\\s+", " ");
		org.junit.jupiter.api.Assertions.assertTrue(number.contains("vec2 pixel = gl_FragCoord.xy; if (uCameraFraction.w > 0.5 && uJitter.w > 0.0) pixel += 5.588238 * uJitter.z; "
			+ "return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));"));
		// used by the four still patterns, and none of them keeps its own still number
		for (String path : new String[] {"far/terrain.frag", "terrain/gbuffer.frag", "sky/volumetric.frag", "foreign/light.frag"}) {
			String source = java.nio.file.Files.readString(GlslCompiling.ROOT.resolve(path));
			org.junit.jupiter.api.Assertions.assertTrue(source.contains("#include \"lib/pixel_number.glsl\"") && source.contains("pixelNumberNow()"), path);
			org.junit.jupiter.api.Assertions.assertFalse(source.contains("52.9829189"), path);
		}
		// the renderer says whether it is on in the camera's fraction's fourth, after the camera's own line has put nought there
		String renderer = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources"))
			.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		int camera = renderer.indexOf(".putFloat(FrameUniforms.CAMERA_FRACTION + 12, 0);"), on = renderer.indexOf("u.putFloat(FrameUniforms.CAMERA_FRACTION + 12, MOVING_GRAINS ? 1 : 0);");
		org.junit.jupiter.api.Assertions.assertTrue(camera > 0 && on > camera);
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.movingGrains\", \"false\"))"));
	}

	@Test
	void theTerrainsOwnPassesCompile() {
		compiles("lib/fullscreen.vert", Map.of());
		compiles("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""));
		compiles("terrain/gbuffer.frag", Map.of());
		// (the variant for quads no fragment of which is thrown away)
		compiles("terrain/gbuffer.frag", Map.of("NO_DISCARD", ""));
		// (and that variant with the roughness as the specular map gives it: -Daetheris.normalRoughness=false, review SH20)
		compiles("terrain/gbuffer.frag", Map.of("NO_DISCARD", "", "ROUGHNESS_AS_GIVEN", ""));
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
	void aSolidBlocksRoughnessIsWidenedByHowFastItsMappedNormalTurnsAcrossTheScreenAndOtherwiseLeftToTheBit() throws java.io.IOException {
		// (review SH20) Filament's normal filtering: the variance (0.15 of the squared changes, doubled, held to a fifth) added
		// to the square of GGX's roughness, which is the square of the perceptual roughness written here (lib/lighting.glsl)
		String gbuffer = java.nio.file.Files.readString(GlslCompiling.ROOT.resolve("terrain/gbuffer.frag")).replaceAll("\\s+", " ");
		String lighting = java.nio.file.Files.readString(GlslCompiling.ROOT.resolve("lib/lighting.glsl"));
		org.junit.jupiter.api.Assertions.assertTrue(lighting.contains("float roughness = max(material.x * material.x, 0.02);"));
		org.junit.jupiter.api.Assertions.assertTrue(gbuffer.contains("#if defined(NO_DISCARD) && !defined(ROUGHNESS_AS_GIVEN)"));
		org.junit.jupiter.api.Assertions.assertTrue(gbuffer.contains("float spread = min(2.0 * 0.15 * (dot(normalAcross, normalAcross) + dot(normalDown, normalDown)), 0.2) * covered;"));
		org.junit.jupiter.api.Assertions.assertTrue(gbuffer.contains("if (engineLit && (vFlags & FLAG_UNSHADED) == 0u && spread > 0.0) roughness = sqrt(sqrt(clamp(roughness * roughness * roughness * roughness + spread, 0.0, 1.0)));"));
		org.junit.jupiter.api.Assertions.assertTrue(gbuffer.contains("oMaterial = vec4(roughness, specularMap.g,"));
		// a perceptual roughness written back exactly where nothing is added, and never made smoother where something is
		for (int step = 0; step <= 255; step++) {
			float given = step / 255.0f;
			org.junit.jupiter.api.Assertions.assertTrue(widened(given, 0.0f) == given || Math.abs(widened(given, 0.0f) - given) < 1.0e-6f);
			org.junit.jupiter.api.Assertions.assertTrue(widened(given, 0.05f) >= given - 1.0e-6f && widened(given, 0.2f) <= 1.0f);
		}
		// the most it widens a mirror-smooth surface: to the fourth root of a fifth, two thirds rough
		org.junit.jupiter.api.Assertions.assertEquals(0.669, widened(0.0f, 0.2f), 0.001);
		// the switch: on by default, and off builds the variant with the roughness as given
		String renderer = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources"))
			.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("NORMAL_ROUGHNESS ? Map.of(\"NO_DISCARD\", \"\") : Map.of(\"NO_DISCARD\", \"\", \"ROUGHNESS_AS_GIVEN\", \"\")"));
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.normalRoughness\", \"true\"))"));
	}

	/** terrain/gbuffer.frag's widening, in floats, where it is applied. */
	private static float widened(float roughness, float spread) {
		return (float) Math.sqrt(Math.sqrt(Math.min(Math.max(roughness * roughness * roughness * roughness + spread, 0.0f), 1.0f)));
	}

	@Test
	void theSkyAndBloomCompile() {
		compiles("sky/sky.frag", Map.of());
		compiles("sky/clouds.frag", Map.of());
		compiles("sky/volumetric.frag", Map.of());
		// (the light in the air laid over the frame with regard to depth: review SH17)
		compiles("sky/air_over.frag", Map.of());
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

	@Test
	void theLightInTheAirIsLaidOverWithRegardToDepthOnlyWhileTheSwitchIsOn() throws java.io.IOException {
		// (review SH17) the four half-size pixels as the stretch counts them, each only as far as its depth is near the pixel's
		String over = spacedFile("sky/air_over.frag");
		org.junit.jupiter.api.Assertions.assertTrue(over.contains("vec2 share = mix(1.0 - within, within, vec2(offset)); float weight = share.x * share.y * (1.0 - smoothstep(0.05, 0.15, apart));"));
		org.junit.jupiter.api.Assertions.assertTrue(over.contains("fragColor = total > 1.0e-4 ? sum / total : nearestAir;"));
		// each half-size pixel's depth read where the half-size pass read it
		org.junit.jupiter.api.Assertions.assertTrue(spacedFile("sky/volumetric.frag").contains("float depth = texelFetch(uDepth, ivec2(vScreen * vec2(textureSize(uDepth, 0))), 0).r;"));
		org.junit.jupiter.api.Assertions.assertTrue(over.contains("vec2 itsPlace = (vec2(one) + 0.5) / vec2(half_); float there = ahead(itsPlace, texelFetch(uDepth, ivec2(itsPlace * vec2(whole)), 0).r);"));
		// and given the depth the half-size pass is given; the plain stretch while the switch is off, its default
		String renderer = java.nio.file.Files.readString(java.nio.file.Path.of(System.getProperty("aetheris.mainSources"))
			.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java")).replaceAll("\\s+", " ");
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("asked.add(bound(PassBindings.FOR_SHAFTS, 0, targets.sharedDepth, layerSampler));"));
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("laid.add(bound(PassBindings.FOR_BLIT, 1, targets.sharedDepth, layerSampler)); device.drawFullscreenBlended(airOverProgram, null, laid, uniforms);"));
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.airByDepth\", \"false\"))"));
	}

	/** A shader file with each run of white space made one space. */
	private static String spacedFile(String path) throws java.io.IOException {
		return java.nio.file.Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
