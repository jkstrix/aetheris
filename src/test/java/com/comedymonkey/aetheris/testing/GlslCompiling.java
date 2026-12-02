package com.comedymonkey.aetheris.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Assumptions;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * Compiles the engine's OpenGL shaders with shaderc, as the renderer builds them (the same file through the same
 * preprocessor, with the same defines), so that a mistake in one is found by the tests and not first when the game
 * starts and the engine switches itself off (review TD13). One helper for the tests that had each their own copy of it.
 */
public final class GlslCompiling {
	/** The shader folder of the main resources. */
	public static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	/** The shader files as the renderer's loader finds them. */
	public static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	private GlslCompiling() {}

	/** Skips the test off Windows, where shaderc's natives are not on the tests' class path (as the game's are not), and makes it ready. */
	public static void ready() {
		Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
	}

	/** Compiles a file of the engine's GLSL for OpenGL as the stage its name says; fails with the compiler's message. */
	public static void compiles(String path, Map<String, String> defines) {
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
}
