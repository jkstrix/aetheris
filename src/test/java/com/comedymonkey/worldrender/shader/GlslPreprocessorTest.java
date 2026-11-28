package com.comedymonkey.worldrender.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.shader.GlslPreprocessor.PreprocessException;
import com.comedymonkey.worldrender.shader.GlslPreprocessor.Result;

class GlslPreprocessorTest {
	private static GlslPreprocessor.SourceLoader files(Map<String, String> files) {
		return path -> Optional.ofNullable(files.get(path));
	}

	@Test
	void pastesIncludesAndKeepsLineNumbersPointingAtTheOriginalFiles() {
		Result result = GlslPreprocessor.process("main.frag", files(Map.of(
			"main.frag", "#version 460 core\n#include \"lib/a.glsl\"\nvoid main() {}\n",
			"lib/a.glsl", "float a() { return 1.0; }\n")), Map.of());
		assertEquals(List.of("main.frag", "lib/a.glsl"), result.files());
		assertEquals("""
			#version 460 core
			#line 2 0
			#line 1 1
			float a() { return 1.0; }

			#line 3 0
			void main() {}

			""", result.source());
	}

	@Test
	void definesGoStraightAfterTheVersionInAStableOrder() {
		Map<String, String> files = Map.of("s.comp", "#version 460 core\nvoid main() {}");
		Result one = GlslPreprocessor.process("s.comp", files(files), Map.of("B", "2", "A", ""));
		assertTrue(one.source().startsWith("#version 460 core\n#define A\n#define B 2\n#line 2 0\n"), one.source());
		Result same = GlslPreprocessor.process("s.comp", files(files), new java.util.LinkedHashMap<>(Map.of("A", "", "B", "2")));
		assertEquals(one.hash(), same.hash(), "the same defines give the same text whatever order they were given in");
		Result other = GlslPreprocessor.process("s.comp", files(files), Map.of("B", "3", "A", ""));
		assertNotEquals(one.hash(), other.hash());
	}

	@Test
	void aFileIsIncludedOnceHoweverOftenItIsNamed() {
		Result result = GlslPreprocessor.process("m.frag", files(Map.of(
			"m.frag", "#version 460 core\n#include \"a.glsl\"\n#include \"b.glsl\"\n",
			"a.glsl", "#include \"common.glsl\"\nA\n",
			"b.glsl", "#include \"common.glsl\"\nB\n",
			"common.glsl", "COMMON\n")), Map.of());
		assertEquals(1, result.source().split("COMMON", -1).length - 1);
		assertEquals(List.of("m.frag", "a.glsl", "common.glsl", "b.glsl"), result.files());
	}

	@Test
	void aFileThatIncludesItselfIsReportedWithTheChain() {
		PreprocessException e = assertThrows(PreprocessException.class, () -> GlslPreprocessor.process("m.frag", files(Map.of(
			"m.frag", "#version 460 core\n#include \"a.glsl\"\n",
			"a.glsl", "#include \"b.glsl\"\n",
			"b.glsl", "\n#include \"a.glsl\"\n")), Map.of()));
		assertTrue(e.getMessage().contains("b.glsl:2"), e.getMessage());
		assertTrue(e.getMessage().contains("m.frag > a.glsl > b.glsl > a.glsl"), e.getMessage());
	}

	@Test
	void missingFilesAndMisplacedVersionsAreErrors() {
		assertThrows(PreprocessException.class, () -> GlslPreprocessor.process("none.frag", files(Map.of()), Map.of()));
		PreprocessException missing = assertThrows(PreprocessException.class, () -> GlslPreprocessor.process("m.frag",
			files(Map.of("m.frag", "#version 460 core\n\n#include \"gone.glsl\"\n")), Map.of()));
		assertTrue(missing.getMessage().startsWith("m.frag:3"), missing.getMessage());
		assertThrows(PreprocessException.class, () -> GlslPreprocessor.process("m.frag",
			files(Map.of("m.frag", "// comment first\n#version 460 core\n")), Map.of()));
		assertThrows(PreprocessException.class, () -> GlslPreprocessor.process("m.frag", files(Map.of(
			"m.frag", "#version 460 core\n#include \"a.glsl\"\n", "a.glsl", "#version 330\n")), Map.of()));
	}

	@Test
	void windowsLineEndingsMakeNoDifference() {
		Result unix = GlslPreprocessor.process("m.frag", files(Map.of("m.frag", "#version 460 core\nvoid main() {}\n")), Map.of());
		Result windows = GlslPreprocessor.process("m.frag", files(Map.of("m.frag", "#version 460 core\r\nvoid main() {}\r\n")), Map.of());
		assertEquals(unix.hash(), windows.hash());
	}
}
