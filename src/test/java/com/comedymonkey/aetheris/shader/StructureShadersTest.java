package com.comedymonkey.aetheris.shader;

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
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * The moving structures' vertex shaders (shaders/structure/*.vert; terrain.MovingStructures), as far as they can be
 * checked without a graphics card: each compiles for OpenGL with shaderc, as the terrain's own do (compiled here too, to
 * show the check itself is sound), and each gives the fragment shader it is paired with exactly the outputs the terrain's
 * own vertex shader gives it, so that the programs link.
 */
class StructureShadersTest {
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

	/** Compiles a file of the engine's GLSL as an OpenGL vertex or fragment shader; fails with the compiler's message. */
	private static void compiles(String path, boolean vertex, Map<String, String> defines) {
		String source = GlslPreprocessor.process(path, FILES, defines).source();
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		// (OpenGL's own GLSL leaves the places of what passes between stages to the linker; SPIR-V wants them written)
		shaderc_compile_options_set_auto_map_locations(options, true);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, vertex ? shaderc_glsl_vertex_shader : shaderc_glsl_fragment_shader, name, entry, options);
			assertTrue(result != 0, path + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> path + " did not compile for OpenGL:\n" + shaderc_result_get_error_message(made));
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

	/** What a vertex shader passes on (its "out" declarations), by kind and name. */
	private static TreeSet<String> outputs(String path) {
		TreeSet<String> found = new TreeSet<>();
		// (living water's are the terrain's own: the structures' blended pass is built without it, TerrainRenderer.withLivingWater)
		String source = GlslPreprocessor.process(path, FILES, Map.of()).source().replaceAll("(?s)#ifdef LIVING_WATER.*?#endif", "");
		Matcher matcher = Pattern.compile("(?m)^(flat )?out (\\w+) (\\w+);").matcher(source);
		while (matcher.find())
			found.add((matcher.group(1) == null ? "" : "flat ") + matcher.group(2) + " " + matcher.group(3));
		return found;
	}

	@Test
	void theTerrainsOwnVertexShadersCompileHereSoTheCheckIsSound() {
		compiles("terrain/gbuffer.vert", true, Map.of("SECTION_TABLE", ""));
		compiles("terrain/shadow.vert", true, Map.of("SECTION_TABLE", ""));
		compiles("terrain/forward.vert", true, Map.of());
	}

	@Test
	void theStructuresVertexShadersCompile() {
		compiles("structure/gbuffer.vert", true, Map.of());
		compiles("structure/shadow.vert", true, Map.of());
		compiles("structure/forward.vert", true, Map.of());
	}

	@Test
	void eachGivesItsFragmentShaderWhatTheTerrainsGivesIt() {
		assertEquals(outputs("terrain/gbuffer.vert"), outputs("structure/gbuffer.vert"), "terrain/gbuffer.frag's inputs");
		assertEquals(outputs("terrain/shadow.vert"), outputs("structure/shadow.vert"), "terrain/shadow.frag's inputs");
		assertEquals(outputs("terrain/forward.vert"), outputs("structure/forward.vert"), "terrain/forward.frag's and trace/seethrough.frag's inputs");
	}
}
