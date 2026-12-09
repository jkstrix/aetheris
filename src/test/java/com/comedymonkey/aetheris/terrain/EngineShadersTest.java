package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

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
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.movingGrains\", \"true\"))"));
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
		// (and each as the terrain's is built: with the light a texture's glowing parts lend the rest of it, TEXTURE_LIGHTS)
		compiles("terrain/gbuffer.frag", TerrainRenderer.gbufferDefines(Map.of()));
		compiles("terrain/gbuffer.frag", TerrainRenderer.gbufferDefines(Map.of("NO_DISCARD", "")));
		compiles("terrain/gbuffer.frag", TerrainRenderer.gbufferDefines(Map.of("NO_DISCARD", "", "ROUGHNESS_AS_GIVEN", "")));
		compiles("terrain/shadow.vert", Map.of("SECTION_TABLE", ""));
		compiles("terrain/shadow.frag", Map.of());
		// (and the shadow pictures' variant for the quads with no holes)
		compiles("terrain/shadow.frag", Map.of("NO_DISCARD", ""));
		compiles("cull/sections.comp", CulledLists.defines());
		compiles("cull/pyramid.comp", Map.of());
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", ""));
		compiles("terrain/forward.vert", Map.of());
		compiles("terrain/forward.frag", Map.of());
		// (and with the screen's search as it was: -Daetheris.tightReflections=false)
		compiles("terrain/forward.frag", Map.of("SEARCH_AS_BEFORE", ""));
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
		// (as it is built: knowing the mark for what glows by a pack's map alone)
		compiles("bloom/bright.frag", Map.of(TerrainRenderer.TEXTURE_GLOW_BLOOM, ""));
		compiles("bloom/composite.frag", Map.of());
		compiles("bloom/blur.frag", Map.of());
		compiles("bloom/blur.frag", Map.of("HORIZONTAL", ""));
	}

	/**
	 * Bloom's glow kept aside for DLSS Ray Reconstruction (bloom/glow_aside.frag) is the glow bloom/composite.frag adds to the
	 * float scene holding light: the same sum of the near and wide spreads, at the same strength in light.
	 */
	@Test
	void theGlowKeptAsideIsTheGlowBloomAddsInLight() throws IOException {
		String sum = "vec3 glow = (textureLod(uNear, vScreen, 0.0).rgb * 1.6 + textureLod(uWide, vScreen, 0.0).rgb * 2.4) * uShadowFar.w * BLOOM_IN_LIGHT;";
		String strength = "const float BLOOM_IN_LIGHT = 0.75;";
		for (String path : List.of("bloom/composite.frag", "bloom/glow_aside.frag")) {
			assertTrue(spaced(shader(path)).contains(sum), path + " sums the glow so");
			assertTrue(spaced(shader(path)).contains(strength), path + " has bloom's strength in light");
		}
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

	@Test
	void theBlendedPassesScreenSearchMeetsOnlyAThinSlabBehindWhatTheScreenShowsWhileTheSwitchIsOn() throws IOException {
		// (lib/reflection.glsl) the tight search where the shader gives the solid terrain's normals and the switch is on:
		// the blended pass only; the lighting pass's (smooth solid blocks, far water) is the search as it was
		String reflection = spaced(shader("lib/reflection.glsl")), forward = spaced(shader("terrain/forward.frag"));
		assertTrue(reflection.contains("#if defined(SCENE_NORMALS) && !defined(SEARCH_AS_BEFORE)"));
		assertTrue(forward.contains("#define SCENE_NORMALS uSceneNormals #include \"lib/reflection.glsl\""));
		assertTrue(!shader("terrain/resolve.frag").contains("SCENE_NORMALS"), "the lighting pass keeps the search as it was");
		// a fixed slab, a little more far off, not one that grows with the step; met from the side the line came from
		assertTrue(reflection.contains("return behindBy >= 0.0 && behindBy < 0.5 + 0.005 * point.z && dot(facing, way) < 0.1;"));
		assertTrue(reflection.contains("if (found) trust *= 1.0 - smoothstep(20.0, 40.0, reached);"));
		// (the search as it was, kept whole for the switch and the lighting pass)
		assertTrue(reflection.contains("if (at.z > terrain && at.z - terrain < 0.5 + stride * 1.5) { found = true; break; }"));
		// The two, worked through on lines along which the screen shows the terrain at given distances: a wall straight
		// ahead is met by both, near where the line reaches it; a pillar standing well in front of the line far out is met
		// by the old search (its slab is wide there) and passed by the new, which then meets the wall beyond it.
		double[] wall = search(t -> 2.0 + 0.9 * t, t -> 2.0 + 0.9 * 12.0, false), wallTight = search(t -> 2.0 + 0.9 * t, t -> 2.0 + 0.9 * 12.0, true);
		assertTrue(wall[0] > 0 && Math.abs(wall[1] - 12.0) < 0.3, "the old search meets the wall: " + wall[1]);
		assertTrue(wallTight[0] > 0 && Math.abs(wallTight[1] - 12.0) < 0.3, "the new search meets the wall: " + wallTight[1]);
		java.util.function.DoubleUnaryOperator pillar = t -> t > 19.0 && t < 24.0 ? 2.0 + 0.9 * t - 6.0 : 2.0 + 0.9 * 34.0;
		double[] old = search(t -> 2.0 + 0.9 * t, pillar, false), tight = search(t -> 2.0 + 0.9 * t, pillar, true);
		assertTrue(old[0] > 0 && old[1] < 25.0, "the old search takes the pillar six blocks in front of the line: " + old[1]);
		assertTrue(tight[0] > 0 && Math.abs(tight[1] - 34.0) < 0.6, "the new search passes behind the pillar and meets the wall: " + tight[1]);
		// and trusts what it met at 34 blocks less than what it met at 12
		assertTrue(tight[2] < 0.5 && wallTight[2] == 1.0);
		// the switch: on by default; off builds the blended pass with the search as it was
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.tightReflections\", \"true\"))"));
		assertTrue(renderer.contains("TIGHT_REFLECTIONS ? Map.of() : Map.of(\"SEARCH_AS_BEFORE\", \"\")"));
		assertTrue(renderer.contains("textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SCENE_NORMALS, targets.normal, layerSampler));"));
		String structures = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/MovingStructures.java"));
		assertTrue(structures.contains("TerrainRenderer.forwardDefines()"), "the moving structures' blended pass alike");
	}

	/**
	 * lib/reflection.glsl's march, on a line along which the line's own distance ahead is {@code line(t)} and the terrain's
	 * as the screen shows it there {@code terrain(t)}, t blocks along it (the screen's edges never reached, every surface
	 * facing the line): whether it met something (1 or 0), how far along, and the trust left by how far it went.
	 */
	private static double[] search(java.util.function.DoubleUnaryOperator line, java.util.function.DoubleUnaryOperator terrain, boolean tight) {
		double reached = 0, stride = 0.15, before = 0;
		boolean inFront = true;
		for (int i = 0; i < 18; i++) {
			before = reached;
			reached += stride;
			stride *= 1.27;
			double z = line.applyAsDouble(reached), there = terrain.applyAsDouble(reached);
			boolean behind = z > there;
			if (!tight) {
				if (behind && z - there < 0.5 + stride * 1.5)
					return new double[] {1, halved(line, terrain, before, reached), 1};
				continue;
			}
			if (behind) {
				double metAt = inFront ? halved(line, terrain, before, reached) : reached;
				if (!slab(line, terrain, metAt))
					metAt = reached;
				if (slab(line, terrain, metAt)) {
					double edge = Math.min(Math.max((metAt - 20.0) / 20.0, 0.0), 1.0);
					return new double[] {1, metAt, 1.0 - edge * edge * (3.0 - 2.0 * edge)};
				}
			}
			inFront = !behind;
		}
		return new double[] {0, reached, 0};
	}

	private static double halved(java.util.function.DoubleUnaryOperator line, java.util.function.DoubleUnaryOperator terrain, double near, double far) {
		for (int j = 0; j < 5; j++) {
			double middle = (near + far) * 0.5;
			if (line.applyAsDouble(middle) > terrain.applyAsDouble(middle))
				far = middle;
			else
				near = middle;
		}
		return far;
	}

	private static boolean slab(java.util.function.DoubleUnaryOperator line, java.util.function.DoubleUnaryOperator terrain, double at) {
		double behindBy = line.applyAsDouble(at) - terrain.applyAsDouble(at);
		return behindBy >= 0.0 && behindBy < 0.5 + 0.005 * line.applyAsDouble(at);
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
		// (and the bounced light gathered by groups, FrameRays.BOUNCE_TILE)
		compiles("trace/bounce.comp", Map.of());
		// (and the shared steadying's passes, FrameRays.SHARED_STEADYING: the sun's, and the distance picture)
		compiles("trace/steady_sun.comp", Map.of());
		compiles("trace/steady_distance.frag", Map.of());
		// (and the bounced light on the shared steadying, FrameRays.STEADY_BOUNCE)
		compiles("trace/bounce.comp", Map.of("STEADY", ""));
		// (and the lamps' shadows on the shared steadying, FrameRays.STEADY_LAMPS)
		compiles("trace/lamps.comp", Map.of("STEADY", ""));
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
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.DEPTH, targets.sharedDepth, layerSampler));"));
		// (over the frame, or over the float scene in its place: review SH15)
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("GpuFramebuffer over = scene ? targets.sceneTarget : null;"));
		// (and in the End, the End portal's: EndAtmosphere)
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.DEPTH, targets.sharedDepth, layerSampler)); // (in the Nether with its atmosphere, the G-buffer's light levels too, whose mark keeps the air off lava) // (and in the End with its atmosphere, whose mark keeps the air off the End portal and gateway near by) if (nether.on() || end.on()) laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.LIGHT, targets.light, layerSampler)); if (light)"));
		// (or reading its own pixel of the float scene where that holds light: review SH15, stage 2)
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("device.drawFullscreen(end.swap(nether.swap(airOverSceneProgram)), over, lookTable.with(laid), uniforms); else device.drawFullscreenBlended(end.swap(nether.swap(airOverProgram)), over, laid, uniforms);"));
		org.junit.jupiter.api.Assertions.assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.airByDepth\", \"true\"))"));
	}

	/** A shader file with each run of white space made one space. */
	private static String spacedFile(String path) throws java.io.IOException {
		return java.nio.file.Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
