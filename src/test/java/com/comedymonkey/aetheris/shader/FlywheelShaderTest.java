package com.comedymonkey.aetheris.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * The vertex shaders of the engine's Flywheel backend (assets/aetheris/flywheel/gbuffer.vert, and gbuffer_sable.vert with
 * Sable's shader files in place of Flywheel's, as Sable puts them there when it is installed), put together as Flywheel's
 * pipeline compiler puts it together for its instancing backend (PipelineCompiler.create, ShaderCache.expand, Flywheel
 * 1.0.6) and compiled for OpenGL with shaderc: Flywheel's own files read out of Flywheel's jar, Create's rotating
 * instance's vertex shader out of Create's, the default material, and in the two places where Flywheel generates GLSL
 * from an instance type's layout (InstanceStructComponent, BufferTextureInstanceComponent) what it generates for Create's
 * rotating instances, written out here by the same rules. Flywheel's own instancing main file is put together and
 * compiled the same way, to show the check itself is sound.
 * <p>
 * What this does not check: the generated parts are this test's writing of Flywheel's generators, not their output; the
 * program is not linked, and nothing is run. Neither jar's classes are loaded: their files are read as a zip.
 */
class FlywheelShaderTest {
	private static final Path AETHERIS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/flywheel");
	private static final Pattern INCLUDE = Pattern.compile("^\\s*#\\s*include\\s+\"(.*)\"", Pattern.MULTILINE);
	private static ZipFile flywheel, create, sable;
	/** Whether Sable's shader files stand in front of Flywheel's, as Sable's resources do when it is installed. */
	private static boolean withSable;

	/** What InstanceStructComponent makes of Create's rotating layout (AllInstanceTypes.ROTATING): a field per element, by LayoutInterpreter's type names. */
	private static final String ROTATING_STRUCT = """
		struct FlwInstance {
		    vec4 color;
		    ivec2 light;
		    ivec2 overlay;
		    vec4 rotation;
		    vec3 pos;
		    float speed;
		    float offset;
		    vec3 axis;
		};
		""";
	/**
	 * What BufferTextureInstanceComponent makes of it: 51 bytes, so four texels of the instance buffer, each element taken
	 * apart from its words by InstanceAssemblerComponent's rules (bytes and shorts shifted out and masked, signed ones
	 * sign-extended, normalised ones divided, floats by uintBitsToFloat).
	 */
	private static final String ROTATING_UNPACK = """
		uniform usamplerBuffer _flw_instances;

		FlwInstance _flw_unpackInstance(int index) {
		    int base = index * 4;
		    uvec4 u0 = texelFetch(_flw_instances, base + 0);
		    uvec4 u1 = texelFetch(_flw_instances, base + 1);
		    uvec4 u2 = texelFetch(_flw_instances, base + 2);
		    uvec4 u3 = texelFetch(_flw_instances, base + 3);
		    return FlwInstance(vec4(float((u0.x >> 0) & 255u) / 255.0, float((u0.x >> 8) & 255u) / 255.0, float((u0.x >> 16) & 255u) / 255.0,
		        float((u0.x >> 24) & 255u) / 255.0),
		        ivec2(int((((u0.y >> 0) & 65535u) ^ 32768u) - 32768u), int((((u0.y >> 16) & 65535u) ^ 32768u) - 32768u)),
		        ivec2(int((((u0.z >> 0) & 65535u) ^ 32768u) - 32768u), int((((u0.z >> 16) & 65535u) ^ 32768u) - 32768u)),
		        vec4(uintBitsToFloat(u0.w), uintBitsToFloat(u1.x), uintBitsToFloat(u1.y), uintBitsToFloat(u1.z)),
		        vec3(uintBitsToFloat(u1.w), uintBitsToFloat(u2.x), uintBitsToFloat(u2.y)),
		        uintBitsToFloat(u2.z),
		        uintBitsToFloat(u2.w),
		        vec3(clamp(float(int((((u3.x >> 0) & 255u) ^ 128u) - 128u)) / 127.0, -1.0, 1.0),
		            clamp(float(int((((u3.x >> 8) & 255u) ^ 128u) - 128u)) / 127.0, -1.0, 1.0),
		            clamp(float(int((((u3.x >> 16) & 255u) ^ 128u) - 128u)) / 127.0, -1.0, 1.0)));
		}
		""";

	@BeforeAll
	static void ready() throws IOException {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		Path jars = Path.of(System.getProperty("aetheris.compatJars"));
		try (Stream<Path> files = Files.list(jars)) {
			flywheel = new ZipFile(files.filter(path -> path.getFileName().toString().startsWith("flywheel-neoforge-")).findFirst().orElseThrow().toFile());
		}
		create = new ZipFile(System.getProperty("aetheris.createJar"));
		sable = new ZipFile(System.getProperty("aetheris.sableJar"));
	}

	@AfterAll
	static void close() throws IOException {
		if (flywheel != null)
			flywheel.close();
		if (create != null)
			create.close();
		if (sable != null)
			sable.close();
	}

	/** A file of Flywheel's sources by its name, "namespace:path", where Flywheel's ShaderSources looks: assets/namespace/flywheel/path. */
	private static String file(String name) {
		String namespace = name.substring(0, name.indexOf(':')), path = name.substring(name.indexOf(':') + 1);
		try {
			if (namespace.equals("aetheris"))
				return Files.readString(AETHERIS.resolve(path));
			ZipFile jar = namespace.equals("create") ? create : flywheel;
			// (Sable's resources hold files of Flywheel's namespace, which stand in front of Flywheel's own)
			if (withSable && namespace.equals("flywheel") && sable.getEntry("assets/flywheel/flywheel/" + path) != null)
				jar = sable;
			var entry = jar.getEntry("assets/" + namespace + "/flywheel/" + path);
			assertTrue(entry != null, name + " is in " + jar.getName());
			try (var in = jar.getInputStream(entry)) {
				return new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** A part of the shader: a file (its includes taken out and put before it, each once) or generated text. */
	private record Part(String name, String text) {}

	private static Part source(String name) {
		return new Part(name, null);
	}

	private static Part generated(String text) {
		return new Part(null, text);
	}

	/** Each file a file includes, deepest first, then the file: ShaderCache.expand's order, every file once. */
	private static void expand(String name, LinkedHashSet<String> into) {
		Matcher includes = INCLUDE.matcher(file(name));
		while (includes.find())
			expand(includes.group(1), into);
		into.add(name);
	}

	/** The whole vertex shader as Flywheel's Compilation writes it: version, defines, then the parts in order. */
	private static String assemble(String main, boolean embedded) {
		List<Part> parts = List.of(source("flywheel:internal/api_impl.vert"), generated(ROTATING_STRUCT), source("create:instance/rotating.vert"),
			source("flywheel:material/default.vert"), source("flywheel:internal/vertex_input.vert"), generated(ROTATING_UNPACK), source(main));
		StringBuilder out = new StringBuilder("#version 460\n");
		// (the light smoothness Flywheel's setting has by default, SMOOTH; the embedded context's define for contraptions)
		out.append("#define _FLW_LIGHT_SMOOTHNESS 2\n");
		if (embedded)
			out.append("#define FLW_EMBEDDED\n");
		LinkedHashSet<String> written = new LinkedHashSet<>();
		for (Part part : parts) {
			if (part.text() != null) {
				out.append('\n').append(part.text());
				continue;
			}
			LinkedHashSet<String> files = new LinkedHashSet<>();
			expand(part.name(), files);
			for (String name : files)
				if (written.add(name))
					out.append("\n// ").append(name).append('\n').append(INCLUDE.matcher(file(name)).replaceAll(""));
		}
		return out.toString();
	}

	private static void compiles(String main, boolean embedded) {
		String source = assemble(main, embedded);
		long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize(), result = 0;
		ByteBuffer bytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(main), entry = MemoryUtil.memUTF8("main");
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
			// (OpenGL's GLSL leaves places and bindings of loose uniforms, samplers and blocks to the linker and to Flywheel's
			// calls after it; SPIR-V wants them written, so the compiler is let choose them)
			shaderc_compile_options_set_auto_map_locations(options, true);
			shaderc_compile_options_set_auto_bind_uniforms(options, true);
			result = shaderc_compile_into_spv(compiler, bytes, shaderc_glsl_vertex_shader, name, entry, options);
			assertTrue(result != 0, main + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> main + (embedded ? " (embedded)" : "") + " did not compile for OpenGL as Flywheel puts it together:\n" + shaderc_result_get_error_message(made));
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
	void flywheelsOwnInstancingMainCompilesPutTogetherSoTheCheckIsSound() {
		compiles("flywheel:internal/instancing/main.vert", false);
		compiles("flywheel:internal/instancing/main.vert", true);
	}

	@Test
	void theBackendsVertexShaderCompilesPutTogetherAsFlywheelDoes() {
		compiles("aetheris:gbuffer.vert", false);
		compiles("aetheris:gbuffer.vert", true);
	}

	@Test
	void withSablesFilesSablesOwnInstancingMainCompilesPutTogetherSoTheCheckIsSound() {
		withSable(() -> {
			compiles("flywheel:internal/instancing/main.vert", false);
			compiles("flywheel:internal/instancing/main.vert", true);
		});
	}

	@Test
	void withSablesFilesTheBackendsSableVertexShaderCompiles() {
		withSable(() -> {
			compiles("aetheris:gbuffer_sable.vert", false);
			compiles("aetheris:gbuffer_sable.vert", true);
		});
	}

	@Test
	void theSableVertexShaderSetsEverythingSablesInstancingMainSetsForAnEmbedding() {
		// Sable's main sets, for an embedding, globals of its files from uniforms (_flw_x = _flw_xUniform): every one of
		// them is set by the backend's Sable main too, or an embedding's light is looked up wrong (2026-12-08: contraptions
		// drawn dark). A Sable that sets something more fails here.
		String sables = withSable(() -> file("flywheel:internal/instancing/main.vert"));
		String ours = file("aetheris:gbuffer_body.glsl") + file("aetheris:gbuffer_sable.vert");
		Matcher set = Pattern.compile("(_flw_\\w+)\\s*=\\s*(_flw_\\w+Uniform)\\s*;").matcher(sables);
		int found = 0;
		while (set.find()) {
			found++;
			assertTrue(Pattern.compile(Pattern.quote(set.group(1)) + "\\s*=\\s*" + Pattern.quote(set.group(2)) + "\\s*;").matcher(ours).find(),
				"the backend's Sable main sets " + set.group(1) + " from " + set.group(2) + ", as Sable's does");
		}
		assertTrue(found >= 5, "Sable's main sets its embedding's globals from uniforms (found " + found + ")");
	}

	@Test
	void theBackendTellsSablesFilesByWhatItsInstancingMainSets() {
		// compat.flywheel.GbufferPrograms.SABLE_UNIFORMS names Flywheel's classes and so is not loaded here: read from its source
		String programs = javaSource("GbufferPrograms.java");
		Matcher list = Pattern.compile("SABLE_UNIFORMS = List\\.of\\(([^)]*)\\)").matcher(programs);
		assertTrue(list.find(), "SABLE_UNIFORMS in GbufferPrograms.java");
		List<String> uniforms = Pattern.compile("\"(\\w+)\"").matcher(list.group(1)).results().map(found -> found.group(1)).toList();
		assertEquals(3, uniforms.size());
		String sables = withSable(() -> file("flywheel:internal/instancing/main.vert")), flywheels = file("flywheel:internal/instancing/main.vert");
		for (String uniform : uniforms) {
			assertTrue(sables.contains(uniform), "Sable's instancing main declares " + uniform);
			assertTrue(!flywheels.contains(uniform), "Flywheel's own does not: " + uniform);
		}
	}

	private static void withSable(Runnable check) {
		withSable(() -> {
			check.run();
			return null;
		});
	}

	private static <T> T withSable(java.util.function.Supplier<T> check) {
		withSable = true;
		try {
			return check.get();
		} finally {
			withSable = false;
		}
	}

	@Test
	void theEntriesAndTheCaptureAreWhereTheBackendBindsThem() {
		String vertex = file("aetheris:gbuffer_body.glsl");
		Matcher entries = Pattern.compile("layout\\(std430, binding = (\\d+)\\) readonly buffer _AetherisEntries").matcher(vertex);
		Matcher capture = Pattern.compile("layout\\(std430, binding = (\\d+)\\) writeonly buffer _AetherisCapture").matcher(vertex);
		assertTrue(entries.find() && capture.find(), "both blocks are there");
		// (compat.flywheel.GbufferEngine.ENTRIES_BINDING and GbufferPrograms.CAPTURE_BINDING name Flywheel's classes and so
		// are not loaded here: the numbers are read from their sources)
		assertEquals(constant("GbufferEngine.java", "ENTRIES_BINDING"), Integer.parseInt(entries.group(1)));
		assertEquals(constant("GbufferPrograms.java", "CAPTURE_BINDING"), Integer.parseInt(capture.group(1)));
		// the top bit of an entry is terrain.PartCulling.IN_VIEW
		assertTrue(vertex.contains("_AETHERIS_IN_VIEW = 0x" + Integer.toHexString(com.comedymonkey.aetheris.terrain.PartCulling.IN_VIEW) + "u"));
	}

	/** A whole-number constant as written in one of compat.flywheel's sources. */
	private static int constant(String file, String name) {
		Matcher found = Pattern.compile("\\b" + name + " = (\\d+)").matcher(javaSource(file));
		assertTrue(found.find(), name + " in " + file);
		return Integer.parseInt(found.group(1));
	}

	/** One of compat.flywheel's sources, as text. */
	private static String javaSource(String file) {
		try {
			return Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/compat/flywheel").resolve(file));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
