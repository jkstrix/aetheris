package com.comedymonkey.aetheris.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.terrain.PartCulling;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * The parts' test against the depth pyramid (shaders/cull/parts.comp; terrain.PartOcclusion), as far as it can be checked
 * without a graphics card: it compiles for OpenGL with shaderc, as the renderer has the driver compile it, the terrain's
 * own culling shader beside it to show the check is sound; its tests are laid out as PartCulling.Lists sends them (twenty
 * bytes apart) and its entries four bytes apart; and the numbers it shares with the CPU's side are the same.
 */
class PartCullShaderTest {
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
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
	}

	/** Compiles a compute shader of the engine's for OpenGL; fails with the compiler's message; gives the array strides its module declares. */
	private static TreeSet<Integer> compiles(String path) {
		return compiles(path, Map.of());
	}

	private static TreeSet<Integer> compiles(String path, Map<String, String> defines) {
		String source = GlslPreprocessor.process(path, FILES, defines).source();
		long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize(), result = 0;
		ByteBuffer bytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
			result = shaderc_compile_into_spv(compiler, bytes, shaderc_glsl_compute_shader, name, entry, options);
			assertTrue(result != 0, path + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> path + " did not compile for OpenGL:\n" + shaderc_result_get_error_message(made));
			// (OpDecorate, 71, with ArrayStride, 6: word count 4, target, decoration, stride)
			ByteBuffer spirv = shaderc_result_get_bytes(made).order(ByteOrder.LITTLE_ENDIAN);
			TreeSet<Integer> strides = new TreeSet<>();
			for (int at = 5 * 4; at + 4 <= spirv.limit();) {
				int word = spirv.getInt(at), count = word >>> 16, op = word & 0xFFFF;
				if (op == 71 && count == 4 && spirv.getInt(at + 8) == 6)
					strides.add(spirv.getInt(at + 12));
				at += Math.max(count, 1) * 4;
			}
			return strides;
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
			MemoryUtil.memFree(bytes);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(entry);
		}
	}

	@Test
	void theTerrainsOwnCullingShaderCompilesHereSoTheCheckIsSound() {
		compiles("cull/sections.comp", com.comedymonkey.aetheris.terrain.CulledLists.defines());
	}

	@Test
	void thePartsTestCompilesWithItsTestsAndEntriesLaidOutAsTheyAreSent() {
		TreeSet<Integer> strides = compiles("cull/parts.comp");
		assertTrue(strides.contains(PartCulling.TEST_BYTES), "tests twenty bytes apart: " + strides);
		assertTrue(strides.contains(4), "entries four bytes apart: " + strides);
	}

	@Test
	void theNumbersItSharesWithTheCpuAreTheSame() {
		String source = GlslPreprocessor.process("cull/parts.comp", FILES, Map.of()).source();
		assertTrue(source.contains("IN_VIEW = 0x" + Integer.toHexString(PartCulling.IN_VIEW) + "u"), "the bit that says an entry is drawn");
		assertTrue(source.contains("NEAREST_W = " + PartCulling.NEAREST_W + ";"), "how near the camera a corner may come");
		// (the block is the uniform buffer PartOcclusion writes: a matrix, then the pyramid, then the count)
		int matrix = source.indexOf("mat4 uPartViewProjection;"), pyramid = source.indexOf("vec4 uPartPyramid;"), count = source.indexOf("uvec4 uPartCount;");
		assertTrue(matrix >= 0 && matrix < pyramid && pyramid < count, "matrix, pyramid, count, in that order");
	}
}
