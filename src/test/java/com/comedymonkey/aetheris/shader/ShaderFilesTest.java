package com.comedymonkey.aetheris.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The engine's real shader files, as far as they can be checked without a graphics card: every program's file is put
 * through the preprocessor, so a wrong {@code #include} path or a file that is missing is found here and not in the
 * game; and the frame's uniform block as GLSL lays it out is the size the renderer writes.
 */
class ShaderFilesTest {
	/** Found from the main Java sources' folder, which the build tells the tests (as it does for LayeringTest). */
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	@Test
	void everyProgramsFileResolvesItsIncludes() throws IOException {
		List<Path> programs;
		try (Stream<Path> all = Files.walk(ROOT)) {
			programs = all.filter(file -> file.toString().matches(".*[.](vert|frag|comp)")).toList();
		}
		assertFalse(programs.isEmpty(), "the shader folder was not found at " + ROOT.toAbsolutePath());
		for (Path program : programs) {
			String path = ROOT.relativize(program).toString().replace(java.io.File.separatorChar, '/');
			String source = GlslPreprocessor.process(path, FILES, Map.of("SECTION_TABLE", "")).source();
			assertTrue(source.startsWith("#version"), path + " does not begin with its version");
			assertFalse(source.contains("#include"), path + " has an include left in it");
		}
	}

	/**
	 * std140: a mat4 is 64 bytes, a vec4 or ivec4 is 16, and an array of either is that many times as much. (The End's
	 * atmosphere's variants declare the room the Nether's members take before their own, as many as END_AFTER_NETHER says,
	 * which are the Nether's members counted already: terrain.EndAtmosphere.defines.)
	 */
	@Test
	void theFramesUniformBlockIsTheSizeTheRendererWrites() throws Exception {
		String source = Files.readString(ROOT.resolve("lib/terrain_frame.glsl"));
		int start = source.indexOf("uniform TerrainFrame {"), end = source.indexOf("};", start);
		assertTrue(start >= 0 && end > start, "the block was not found");
		Matcher member = Pattern.compile("^[ \t]*(mat4|vec4|ivec4|uvec4)[ \t]+[A-Za-z0-9_]+(?:[\\[]([0-9]+|END_AFTER_NETHER)[\\]])?;", Pattern.MULTILINE)
			.matcher(source.substring(start, end));
		int bytes = 0, members = 0;
		while (member.find()) {
			int count = member.group(2) == null ? 1 : member.group(2).equals("END_AFTER_NETHER") ? 0 : Integer.parseInt(member.group(2));
			bytes += (member.group(1).equals("mat4") ? 64 : 16) * count;
			members++;
		}
		// every member must be one of the kinds counted, or the sum is not the block's size
		long declared = source.substring(start, end).lines().filter(line -> line.strip().endsWith(";") && !line.strip().startsWith("//")).count();
		assertEquals(declared, members, "the block has a member that is not a mat4 or a four-part vector; this test must learn its size");
		Field written = Class.forName("com.comedymonkey.aetheris.terrain.FrameUniforms").getDeclaredField("BYTES");
		written.setAccessible(true);
		assertEquals(written.getInt(null), bytes, "lib/terrain_frame.glsl and FrameUniforms.BYTES disagree");
	}
}
