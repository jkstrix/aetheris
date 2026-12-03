package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * Far terrain's shaders (shaders/far; docs/phases/15-far-terrain-culling-and-shader.md), as far as they can be checked
 * without a graphics card: every one compiles for OpenGL with shaderc, the patch shader in both its forms and the
 * occlusion test in both its passes (the game's terrain's culling shaders are compiled too, to show the check is sound);
 * the form that leaves nothing out has no discard left in it and asks for its depth test before it runs, and the other
 * still has every one; and the numbers the occlusion test grows a box by, and the layouts both sides write and read, are
 * those the Java side has.
 */
class FarShadersTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	@BeforeAll
	static void compilerReady() {
		// (shaderc's natives are on the tests' class path for Windows only, as the game's are)
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
	}

	private static String source(String path, Map<String, String> defines) {
		return GlslPreprocessor.process(path, FILES, defines).source();
	}

	/** Compiles a file of the engine's GLSL for OpenGL as the stage its name says; fails with the compiler's message. */
	private static void compiles(String path, Map<String, String> defines) {
		String source = source(path, defines);
		int kind = path.endsWith(".vert") ? shaderc_glsl_vertex_shader : path.endsWith(".frag") ? shaderc_glsl_fragment_shader : shaderc_glsl_compute_shader;
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		shaderc_compile_options_set_auto_map_locations(options, true);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, kind, name, entry, options);
			assertTrue(result != 0, path + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> path + " " + defines + " did not compile for OpenGL:\n" + shaderc_result_get_error_message(made));
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}

	@Test
	void theGamesTerrainsCullingShadersCompileHereSoTheCheckIsSound() {
		compiles("cull/sections.comp", com.comedymonkey.aetheris.terrain.CulledLists.defines());
		compiles("cull/pyramid.comp", Map.of());
	}

	@Test
	void everyFarShaderCompilesInEveryForm() {
		compiles("far/terrain.vert", Map.of());
		compiles("far/terrain.frag", Map.of());
		compiles("far/terrain.frag", Map.of("FAR_WHOLE", ""));
		compiles("far/shadow.vert", Map.of());
		compiles("far/shadow.frag", Map.of());
	}

	@Test
	void theFarShadowMapsDepthOffsetIsOffByDefaultAndNeverLessThanTheShadersBiasOverTheMapsFarThreeQuarters() {
		// (review FAR17, the second part) by default the map is drawn as before, with far/shadow.frag's bias
		assertFalse(FarShadowMap.OFFSET, "-Daetheris.farShadowOffset is off by default");
		assertEquals(com.comedymonkey.aetheris.gfx.api.DrawState.OPAQUE, FarShadowMap.drawState());
		// With it on, the rasteriser adds factor * max(|dz/dx|, |dz/dy|) + units * r, where in a 32-bit float depth r is
		// 2^(e - 23) for the exponent e of the triangle's largest depth (OpenGL 4.6, 14.6.5). The shader added
		// 1.5 * (|dz/dx| + |dz/dy|) + 6e-5. Over slopes of every kind and depths from a quarter up, never less, and at
		// most about twice.
		java.util.Random random = new java.util.Random(17);
		for (int i = 0; i < 100_000; i++) {
			float dx = (float) Math.pow(10, -7 + 5 * random.nextDouble()), dy = random.nextBoolean() ? 0 : (float) Math.pow(10, -7 + 5 * random.nextDouble());
			float depth = 0.25f + 0.75f * random.nextFloat();
			float shader = 1.5f * (dx + dy) + 6.0e-5f;
			float offset = FarShadowMap.OFFSET_SLOPE * Math.max(dx, dy) + FarShadowMap.OFFSET_UNITS * Math.scalb(1.0f, Math.getExponent(depth) - 23);
			assertTrue(offset >= shader && offset <= 2.01f * shader, "at slopes " + dx + ", " + dy + " and depth " + depth + ": " + offset + " against " + shader);
		}
	}

	@Test
	void theLightingPassReadsTheFarMapWithinTheDrawnMapsOnlyWithItsSwitchAndOnlyForWhatStandsWellTowardsTheSun() throws IOException {
		// (open item FR2) the lighting pass as it is built with -Daetheris.farShadowsNear=true, and as by default
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", "", "FAR_SHADOWS_NEAR", "32"));
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", ""));
		String lighting = Files.readString(ROOT.resolve("lib/lighting.glsl")).replaceAll("\\s+", " ");
		assertTrue(lighting.contains("place.z -= 0.5 * length(away) * lift;"), "a lift moves the point only nearer the sun in the map's depth");
		assertTrue(lighting.contains("arrives = min(arrives, farShadow(position, 1.0, float(FAR_SHADOWS_NEAR)));"), "the darker of the drawn maps' and the far map's answers");
		assertTrue(lighting.contains("return farShadow(position, otherwise, 0.0);"), "beyond the wide map the far map is read as it was");
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.farShadowsNear\", \"false\"))"), "off by default");
	}

	/** What a stage of a form passes on or takes in ("out" or "in" declarations), by kind and name. */
	private static java.util.TreeSet<String> declared(String path, Map<String, String> defines, String way) {
		java.util.TreeSet<String> found = new java.util.TreeSet<>();
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(?m)^(flat )?" + way + " (\\w+) (\\w+);").matcher(keptBy(source(path, defines), defines));
		while (matcher.find())
			found.add((matcher.group(1) == null ? "" : "flat ") + matcher.group(2) + " " + matcher.group(3));
		return found;
	}

	@Test
	void theVertexShaderGivesItsFragmentShaderWhatItTakes() {
		for (Map<String, String> defines : List.of(Map.<String, String>of(), Map.of("FAR_WHOLE", "")))
			assertEquals(declared("far/terrain.vert", Map.of(), "out"), declared("far/terrain.frag", defines, "in"), defines.toString());
		// (the place, where on the quad, where in the patch, the quad's words and the patch's number: twelve numbers in all)
		assertEquals(5, declared("far/terrain.vert", Map.of(), "out").size(), "the vertex shader hands over five things");
	}

	/** The lines of a source the compiler keeps with these names defined (only FAR_WHOLE and FAR_LEAN are looked at). */
	private static String keptBy(String source, Map<String, String> defines) {
		StringBuilder kept = new StringBuilder();
		java.util.ArrayDeque<Boolean> keeping = new java.util.ArrayDeque<>();
		keeping.push(true);
		for (String line : source.split("\n")) {
			String bare = line.strip();
			if (bare.startsWith("#ifdef FAR_WHOLE") || bare.startsWith("#ifdef FAR_LEAN"))
				keeping.push(keeping.peek() && defines.containsKey(bare.substring(7)));
			else if (bare.startsWith("#ifndef FAR_WHOLE") || bare.startsWith("#ifndef FAR_LEAN"))
				keeping.push(keeping.peek() && !defines.containsKey(bare.substring(8)));
			else if (bare.startsWith("#if"))
				keeping.push(keeping.peek());
			else if (bare.startsWith("#else")) {
				boolean was = keeping.pop();
				keeping.push(keeping.peek() && !was);
			} else if (bare.startsWith("#endif"))
				keeping.pop();
			else if (keeping.peek())
				kept.append(line).append('\n');
		}
		return kept.toString();
	}

	@Test
	void theWholeFormLeavesNothingOutAndIsTestedBeforeItRuns() {
		String whole = source("far/terrain.frag", Map.of("FAR_WHOLE", "")), discarding = source("far/terrain.frag", Map.of());
		// (the preprocessor leaves the conditionals for the compiler; what the compiler keeps is worked out here as it would)
		String kept = keptBy(whole, Map.of("FAR_WHOLE", "")), keptOther = keptBy(discarding, Map.of());
		assertFalse(kept.contains("discard"), "no discard is left in the form that leaves nothing out");
		assertTrue(kept.contains("layout(early_fragment_tests) in;"), "its depth test is made before it runs");
		assertFalse(keptOther.contains("early_fragment_tests"), "the other form's is not");
		assertEquals(6, keptOther.split("\\bdiscard;", -1).length - 1, "the other form keeps every one of its six");
	}

	@Test
	void theQuadsAndPatchesLayoutsAreTheJavaSides() throws Exception {
		// a command is five numbers
		assertEquals(20, field("COMMAND_BYTES"));
		// one buffer of quads a call, where the renderer binds it
		String quad = Files.readString(ROOT.resolve("far/quad.glsl"));
		assertTrue(quad.contains("layout(std430, binding = 3) readonly buffer FarQuads {"));
		assertFalse(quad.contains("binding = 6"), "no second buffer of quads");
		// FarPatch: three four-part members, as the renderer writes it
		int start = quad.indexOf("struct FarPatch {"), end = quad.indexOf("};", start);
		assertEquals(3, java.util.regex.Pattern.compile("(?m)^[ 	]*(ivec4|vec4|uvec4) [A-Za-z0-9_]+;").matcher(quad.substring(start, end)).results().count());
		assertEquals(48, field("PATCH_BYTES"));
		// (the occlusion test and the switches for measuring are gone: review FAR19)
		assertFalse(Files.exists(ROOT.resolve("far/cull.comp")));
		for (String shader : List.of("far/terrain.vert", "far/terrain.frag"))
			assertFalse(Files.readString(ROOT.resolve(shader)).contains("FAR_LEAN"), shader + " has one form of the hand-over");
	}

	private static int field(String name) throws Exception {
		return (int) declared(name);
	}

	private static Object declared(String name) throws Exception {
		java.lang.reflect.Field field = FarTerrainRenderer.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(null);
	}

	@Test
	void farWaterIsAsSeeThroughAsTheWaterTextureTheRendererGivesAndOtherwiseAsBefore() throws IOException {
		// (left from review SH22) the lighting pass reads the water texture's opacity from the frame's numbers, where the
		// renderer puts it, and the constant it had where nothing is put; and nothing else writes over it
		compiles("terrain/resolve.frag", Map.of("FAR_SHADOWS", ""));
		String resolve = Files.readString(ROOT.resolve("terrain/resolve.frag")).replaceAll("\\s+", " ");
		assertTrue(resolve.contains("const float WATER_SOLID_BEFORE = 0.7; #define WATER_SOLID (uRayShares.z > 0.0 ? uRayShares.z : WATER_SOLID_BEFORE)"));
		assertTrue(resolve.contains("overMirrored(scattered, WATER_SOLID, reflected, strength, alpha)"));
		Path java = Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain");
		String renderer = Files.readString(java.resolve("TerrainRenderer.java")), rays = Files.readString(java.resolve("FrameRays.java"));
		assertTrue(renderer.contains("u.putFloat(FrameUniforms.RAY_SHARES + 8, WATER_OPACITY_FROM_TEXTURE ? waterOpacity : 0);"));
		assertTrue(renderer.contains("private float waterOpacity = 180f / 255f;"), "the mod's own water texture's until the textures are read");
		assertFalse(rays.contains("RAY_SHARES + 8,"), "the rays' numbers leave it alone");
	}
}
