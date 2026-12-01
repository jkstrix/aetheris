package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * The engine's own OpenGL shaders, each compiled here for OpenGL as the terrain renderer builds it (the same file, the
 * same defines), so that a mistake in one is found by the tests and not first when the game starts. (The ray shaders
 * and far terrain's have tests of their own: TraceShaderTest, FarShadersTest.)
 */
class EngineShadersTest {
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

	/** Compiles a file of the engine's GLSL for OpenGL as the stage its name says; fails with the compiler's message. */
	private static void compiles(String path, Map<String, String> defines) {
		String source = GlslPreprocessor.process(path, FILES, defines).source();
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
		compiles("terrain/shadow.vert", Map.of("SECTION_TABLE", ""));
		compiles("terrain/shadow.frag", Map.of());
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
	void thePassesBesideTheRaysCompile() {
		compiles("trace/lamps.comp", Map.of());
		compiles("trace/mirror.comp", Map.of());
		compiles("trace/depth.comp", Map.of());
		compiles("trace/bounce.frag", Map.of());
		compiles("trace/denoise.frag", Map.of());
		compiles("trace/water.frag", Map.of());
	}
}
