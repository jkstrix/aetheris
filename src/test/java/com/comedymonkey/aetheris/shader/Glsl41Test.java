package com.comedymonkey.aetheris.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The GLSL 4.10 form of the engine's shaders, for OpenGL 4.1 (docs/research/2026-12-09-two-modes/05-plan.md, stage 2):
 * what {@link Glsl41} does to a shader's text, that every shader it can convert by rote compiles as 4.10 wherever it
 * compiles as 4.60, and which shaders still need the shader itself to say what a Mac does instead. That last list is
 * written out here and only shrinks: a shader that no longer needs anything fails the test until it is taken off, and
 * one that newly needs something fails it until that is dealt with or it is added on purpose.
 */
class Glsl41Test {
	/**
	 * The shaders 4.10 has no form of as they stand: compute shaders, and those that read storage blocks or find their
	 * draw by gl_BaseInstance. The first group serves only the ray tracer and has no place on OpenGL 4.1; the rest wait
	 * for their own 4.10 path (stages 3 and 4).
	 */
	private static final Set<String> ONLY_FOR_THE_RAYS = Set.of("trace/bounce.comp", "trace/depth.comp", "trace/lamps.comp", "trace/late.comp",
		"trace/mirror.comp", "trace/steady_sun.comp", "trace/sunmap.frag");
	private static final Set<String> STILL_TO_BE_GIVEN_A_FORM = Set.of(
		// compute: culling to the CPU, the pyramid to a fragment pass
		"cull/parts.comp", "cull/pyramid.comp", "cull/sections.comp");
	/**
	 * Compute shaders whose work 4.1 does with a fragment pass of the same step: water's ripples (water/ripples.frag), the
	 * foam where waterfalls land (water/foam.frag) and the Nether's heat (nether/heat.frag), each from the one include its
	 * compute pass runs; and the exposure meter's two, in whose place each sample's bin is drawn (exposure/meter.frag, by
	 * the include the histogram finds bins with) and added up on the CPU.
	 */
	private static final Set<String> DRAWN_INSTEAD = Set.of("exposure/histogram.comp", "exposure/take.comp", "nether/heat.comp", "water/foam.comp",
		"water/ripples.comp");

	@Test
	void theVersionBecomes410AndBindingsGoIntoATable() {
		Glsl41.Result made = Glsl41.convert(String.join("\n", "#version 460 core", "#define SHADOW_UNIT 7", "layout(binding = 3) uniform sampler2D uAlbedo;",
			"layout(binding = SHADOW_UNIT) uniform sampler2DShadow uShadow;", "layout(std140, binding = 0) uniform Frame {", "	mat4 view;", "};",
			"layout(location = 0) out vec4 colour;", "void main() { colour = texture(uAlbedo, vec2(0.0)); }"));
		String[] lines = made.source().split("\n");
		assertEquals("#version 410 core", lines[0]);
		assertEquals("#define GL41", lines[1]);
		assertTrue(made.source().contains("\nuniform sampler2D uAlbedo;\n"), made.source());
		assertTrue(made.source().contains("\nuniform sampler2DShadow uShadow;\n"), made.source());
		assertTrue(made.source().contains("\nlayout(std140) uniform Frame {\n"), made.source());
		assertTrue(made.source().contains("layout(location = 0) out vec4 colour;"), "what 4.10 has stays as it is");
		assertEquals(Map.of("uAlbedo", 3, "uShadow", 7), made.samplers());
		assertEquals(Map.of("Frame", 0), made.blocks());
	}

	@Test
	void whatOnlyLetsTheCardRejectPixelsSoonerIsTakenOutAndTheLinesKeepTheirNumbers() {
		String source = String.join("\n", "#version 460 core", "layout(early_fragment_tests) in;", "layout(depth_greater) out float gl_FragDepth;",
			"float edge(float v) { return dFdxFine(v) + dFdyFine(v); }", "void main() { gl_FragDepth = edge(1.0); }");
		Glsl41.Result made = Glsl41.convert(source);
		assertFalse(made.source().contains("early_fragment_tests"));
		assertFalse(made.source().contains("depth_greater"));
		assertTrue(made.source().contains("return dFdx(v) + dFdy(v);"));
		// one line more than the source, the #define after the version; every other line where it was
		assertEquals(source.split("\n").length + 1, made.source().split("\n", -1).length);
	}

	@Test
	void aSamplerLeftOutBecomesAnotherWordForTheFirstKeptOneOfItsTypeOutsideEveryIf() {
		GlslCompiling.ready();
		String source = String.join("\n", "#version 460 core", "#ifdef HEAT", "layout(binding = 9) uniform sampler2D uHeat;", "#endif",
			"layout(binding = 0) uniform sampler2D uAlbedo;", "layout(binding = 1) uniform sampler2D uTraced;",
			"layout(binding = 2) uniform usampler2D uWords;", "layout(location = 0) out vec4 colour;",
			"void main() { colour = texture(uAlbedo, vec2(0.0)) + texture(uTraced, vec2(0.0)) + vec4(texelFetch(uWords, ivec2(0), 0)); }");
		Glsl41.Result made = Glsl41.convert(source, Set.of("uTraced", "uWords"));
		String[] lines = made.source().split("\n");
		assertEquals("#define uTraced uAlbedo", lines[6], "on the declaration's own line, and not uHeat, which may not be there");
		// (no kept sampler of its type to stand for it: it stays)
		assertEquals("uniform usampler2D uWords;", lines[7]);
		assertEquals(Map.of("uHeat", 9, "uAlbedo", 0, "uWords", 2), made.samplers());
		assertEquals(null, error("left_out.frag", made.source()));
	}

	@Test
	void whatOpenGl41HasNoFormOfIsRefusedWithItsLine() {
		Glsl41.Unsupported refused = assertThrows(Glsl41.Unsupported.class, () -> Glsl41.convert(String.join("\n", "#version 460 core",
			"// a storage buffer Sections { is only spoken of here", "layout(std430, binding = 2) readonly buffer Sections {", "	vec4 origin[];", "};",
			"void main() { gl_Position = origin[gl_BaseInstance]; }")));
		assertTrue(refused.getMessage().contains("line 3: a shader storage block"), refused.getMessage());
		assertFalse(refused.getMessage().contains("line 2"), "a comment is not a use");
	}

	/** Every stage file: converted where it can be, and compiled as 4.10 wherever the same text compiles as 4.60. */
	@Test
	void everyShaderConvertedByRoteCompilesAs410AndTheRestAreTheOnesListed() throws IOException {
		GlslCompiling.ready();
		Set<String> needing = new TreeSet<>();
		List<String> failures = new ArrayList<>();
		int compiled = 0;
		try (Stream<Path> walk = Files.walk(GlslCompiling.ROOT)) {
			for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
				String path = GlslCompiling.ROOT.relativize(file).toString().replace(File.separatorChar, '/');
				// (Vulkan's shaders are not OpenGL's at all)
				if (!path.matches(".*[.](vert|frag|comp)") || path.startsWith("vk/"))
					continue;
				String source = GlslPreprocessor.process(path, GlslCompiling.FILES, Map.of()).source();
				Glsl41.Result made;
				try {
					made = Glsl41.convert(source);
				} catch (Glsl41.Unsupported e) {
					// (a binding that is a macro the renderer gives, not given here, is not a thing 4.10 lacks)
					if (!e.getMessage().contains("is not a number this can read") || e.getMessage().lines().count() > 2)
						needing.add(path);
					continue;
				}
				// (a file that wants defines or pasted text to compile at all is compiled, with them, by its own test)
				if (error(path, source) != null)
					continue;
				String error = error(path, made.source());
				if (error != null)
					failures.add(path + ":\n" + error);
				compiled++;
			}
		}
		assertTrue(failures.isEmpty(), "these compile as GLSL 4.60 and not as 4.10:\n" + String.join("\n", failures));
		Set<String> listed = new TreeSet<>(ONLY_FOR_THE_RAYS);
		listed.addAll(STILL_TO_BE_GIVEN_A_FORM);
		listed.addAll(DRAWN_INSTEAD);
		assertEquals(listed, needing, "the shaders OpenGL 4.1 has no form of are not the ones listed");
		assertTrue(compiled >= 40, "only " + compiled + " shaders were compiled as 4.10");
	}

	/**
	 * The solid passes' vertex shaders, built with the section table as TerrainRenderer builds them: as 4.10 they read
	 * each quad's slot from the slots beside its mesh buffer, and no draw's base instance, so that the 4.1 device can draw
	 * a mesh buffer's sections in one call (Gl41Device.drawIndexedIndirectRuns); and they compile. (The uniform for the base
	 * instance is still declared, for the 4.60 text under #else, which the conversion keeps; nothing reads it, so the
	 * driver gives it no location, and the device draws many to a call.)
	 */
	@Test
	void theSolidPassesFindTheirSectionsWithoutABaseInstanceOn41() {
		GlslCompiling.ready();
		for (String path : List.of("terrain/gbuffer.vert", "terrain/shadow.vert")) {
			Glsl41.Result made = Glsl41.convert(GlslPreprocessor.process(path, GlslCompiling.FILES, Map.of("SECTION_TABLE", "")).source());
			String taken = preprocessed(path, made.source());
			assertTrue(taken.contains("quadSlots41"), path);
			assertEquals(1, taken.split(Glsl41.BASE_INSTANCE, -1).length - 1, path + ": the base instance is declared and never read");
			assertFalse(taken.contains(Glsl41.DRAW_ID), path);
			assertEquals(com.comedymonkey.aetheris.gfx.gl41.Gl41Device.STORAGE_UNITS + com.comedymonkey.aetheris.mesh.TerrainVertex.SLOTS_BINDING,
				made.samplers().get("quadSlots41"), path);
			assertEquals(null, error(path, made.source()), path);
		}
	}

	/** The text of a vertex shader as the compiler takes it, its untaken #ifs gone. */
	private static String preprocessed(String path, String source) {
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = shaderc_compile_into_preprocessed_text(compiler, sourceBytes, shaderc_glsl_vertex_shader, name, entry, options);
		try {
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(result), shaderc_result_get_error_message(result));
			return MemoryUtil.memUTF8(shaderc_result_get_bytes(result));
		} finally {
			shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}

	/** The compiler's message for this text as the stage its name says, for OpenGL, or null when it compiles. */
	private static String error(String path, String source) {
		int kind = path.endsWith(".vert") ? shaderc_glsl_vertex_shader : path.endsWith(".frag") ? shaderc_glsl_fragment_shader : shaderc_glsl_compute_shader;
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		shaderc_compile_options_set_auto_map_locations(options, true);
		// (4.10 text has no bindings of its own: the device gives them after linking, and here the compiler does)
		shaderc_compile_options_set_auto_bind_uniforms(options, true);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(path), entry = MemoryUtil.memUTF8("main");
		long result = shaderc_compile_into_spv(compiler, sourceBytes, kind, name, entry, options);
		try {
			return shaderc_result_get_compilation_status(result) == shaderc_compilation_status_success ? null : shaderc_result_get_error_message(result);
		} finally {
			shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
