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
		compiles("cull/sections.comp", Map.of("SECTION_TABLE", ""));
		compiles("cull/pyramid.comp", Map.of());
	}

	@Test
	void everyFarShaderCompilesInEveryForm() {
		compiles("far/terrain.vert", Map.of());
		compiles("far/terrain.frag", Map.of());
		compiles("far/terrain.frag", Map.of("FAR_WHOLE", ""));
		compiles("far/shadow.vert", Map.of());
		compiles("far/shadow.frag", Map.of());
		compiles("far/cull.comp", Map.of());
		compiles("far/cull.comp", Map.of("FAR_CULL_SECOND", ""));
	}

	@Test
	void theWholeFormLeavesNothingOutAndIsTestedBeforeItRuns() {
		String whole = source("far/terrain.frag", Map.of("FAR_WHOLE", "")), discarding = source("far/terrain.frag", Map.of());
		// (the preprocessor leaves the conditionals for the compiler; what the compiler keeps is worked out here as it would)
		String kept = keptByCompiler(whole, true), keptOther = keptByCompiler(discarding, false);
		assertFalse(kept.contains("discard"), "no discard is left in the form that leaves nothing out");
		assertTrue(kept.contains("layout(early_fragment_tests) in;"), "its depth test is made before it runs");
		assertFalse(keptOther.contains("early_fragment_tests"), "the other form's is not");
		assertEquals(6, keptOther.split("\\bdiscard;", -1).length - 1, "the other form keeps every one of its six");
	}

	/** The lines of a source the compiler keeps with FAR_WHOLE defined or not (only that one name is looked at). */
	private static String keptByCompiler(String source, boolean whole) {
		StringBuilder kept = new StringBuilder();
		java.util.ArrayDeque<Boolean> keeping = new java.util.ArrayDeque<>();
		keeping.push(true);
		for (String line : source.split("\n")) {
			String bare = line.strip();
			if (bare.equals("#ifdef FAR_WHOLE"))
				keeping.push(keeping.peek() && whole);
			else if (bare.equals("#ifndef FAR_WHOLE"))
				keeping.push(keeping.peek() && !whole);
			else if (bare.startsWith("#if"))
				keeping.push(keeping.peek());
			else if (bare.startsWith("#endif"))
				keeping.pop();
			else if (keeping.peek())
				kept.append(line).append('\n');
		}
		return kept.toString();
	}

	@Test
	void theOcclusionTestsNumbersAndLayoutsAreTheJavaSides() throws Exception {
		String cull = Files.readString(ROOT.resolve("far/cull.comp"));
		assertTrue(cull.contains("const float GROW_BLOCKS = " + PyramidMirror.GROW_BLOCKS + ", GROW_SHARE = " + PyramidMirror.GROW_SHARE + ";"), "the box is grown as PyramidMirror grows it");
		assertTrue(cull.contains("if (clip.w <= " + PyramidMirror.NEAREST_W + ")"), "a corner near the camera's plane");
		assertTrue(cull.contains("from = clamp(from - 1.0 / uPyramid.xy, 0.0, 1.0);") && cull.contains("to = clamp(to + 1.0 / uPyramid.xy, 0.0, 1.0);"),
			"a texel of the largest level more all round");
		// FarCull: an ivec4 and two vec4s, 48 bytes, after a header of 16; a command is five numbers
		assertTrue(cull.contains("ivec4 commands;") && cull.contains("vec4 low;") && cull.contains("vec4 high;") && cull.contains("ivec4 header;"));
		assertEquals(48, field("CULL_BYTES"));
		assertEquals(20, field("COMMAND_BYTES"));
		assertEquals(8, field("CULL_COUNTS"));
		// the four buffers of quads one call is given, at the places the renderer binds them
		String quad = Files.readString(ROOT.resolve("far/quad.glsl"));
		int[] bindings = (int[]) declared("QUAD_BINDINGS");
		assertEquals(FarTerrainRenderer.GROUP, bindings.length);
		for (int binding : bindings)
			assertTrue(quad.contains("layout(std430, binding = " + binding + ") readonly buffer FarQuads"), "a buffer of quads at " + binding);
		assertTrue(quad.contains("uint holder = drawn.cells.w;"), "a patch says which holds its quads");
		// FarPatch: four four-part members, as the renderer writes it
		int start = quad.indexOf("struct FarPatch {"), end = quad.indexOf("};", start);
		assertEquals(4, java.util.regex.Pattern.compile("(?m)^[ \t]*(ivec4|vec4|uvec4) [A-Za-z0-9_]+;").matcher(quad.substring(start, end)).results().count());
		assertEquals(64, field("PATCH_BYTES"));
		// the switches the shaders read
		String vertex = Files.readString(ROOT.resolve("far/terrain.vert")), fragment = Files.readString(ROOT.resolve("far/terrain.frag"));
		assertTrue(vertex.contains("SHADER_VERTICES_ONLY = " + FarTerrainRenderer.SHADER_VERTICES_ONLY + "u, SHADER_NO_WATER = " + FarTerrainRenderer.SHADER_NO_WATER
			+ "u, SHADER_SHORT_CURTAINS = " + FarTerrainRenderer.SHADER_SHORT_CURTAINS + "u;"));
		assertTrue(fragment.contains("if ((vSwitches & " + FarTerrainRenderer.SHADER_PLAIN + "u) != 0u) {"));
	}

	private static int field(String name) throws Exception {
		return (int) declared(name);
	}

	private static Object declared(String name) throws Exception {
		java.lang.reflect.Field field = FarTerrainRenderer.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(null);
	}
}
