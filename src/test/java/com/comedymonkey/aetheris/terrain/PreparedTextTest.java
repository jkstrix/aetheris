package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * Text laid out once and drawn from the engine's buffers (PreparedText): the commands each frame's pieces become (a draw
 * for each page and batch, a command for each piece in the order given, its vertices where they were written and its
 * instance by its place), what each instance carries, that a released piece's room is taken back without moving what
 * the others draw, and that its shaders compile for OpenGL.
 */
class PreparedTextTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};
	private static final PreparedText.Page PAGE_A = new PreparedText.Page(11, false), PAGE_B = new PreparedText.Page(12, true);
	private static final PreparedText.FrameState STATE = new PreparedText.FrameState(new float[16], new float[16], new float[] {1, 1, 1, 1}, 0, 100,
		new float[4], 0, 3, false);

	/** {@code quads} quads of vertices, each vertex's x its number from {@code first}, so that where it went can be read back. */
	private static ByteBuffer quads(int quads, int first) {
		ByteBuffer bytes = ByteBuffer.allocate(quads * 4 * PreparedText.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		for (int i = 0; i < quads * 4; i++)
			bytes.putFloat(first + i).putFloat(0).putFloat(0).putInt(-1).putFloat(0).putFloat(0).putInt(0).putInt(0);
		return bytes.flip();
	}

	private static float vertexX(FakeDevice device, PreparedText text, int vertex, com.comedymonkey.aetheris.gfx.api.GpuBuffer glyphs) {
		ByteBuffer into = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder());
		device.readBuffer(glyphs, (long) vertex * PreparedText.VERTEX_BYTES, into);
		return into.getFloat(0);
	}

	@Test
	void aFramesPiecesAreADrawForEachPageACommandForEachPieceInTheOrderGiven() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		PreparedText text = new PreparedText(device, FILES);
		PreparedText.Piece one = text.prepare(List.of(PAGE_A), List.of(quads(3, 0)));
		PreparedText.Piece two = text.prepare(List.of(PAGE_A, PAGE_B), List.of(quads(2, 100), quads(5, 200)));
		text.beginFrame();
		float[] matrix = new float[16];
		for (int i = 0; i < 16; i++)
			matrix[i] = i + 0.5f;
		text.add(PreparedText.Batch.LIT, two, matrix, 0x00F00070);
		text.add(PreparedText.Batch.GLOWING, one, matrix, 15728880);
		text.add(PreparedText.Batch.LIT, one, matrix, 0x00100020);
		text.draw(PreparedText.Batch.LIT, STATE, false);
		assertEquals(2, device.draws.size(), "the lit batch: page A, then page B");
		// page A: piece two (instance 0), then piece one (instance 2); index count, instances, first index, base vertex, base instance
		assertArrayEquals(new int[][] {{2 * 6, 1, 0, 12, 0}, {3 * 6, 1, 0, 0, 2}}, device.draws.get(0).commands());
		assertArrayEquals(new int[][] {{5 * 6, 1, 0, 20, 0}}, device.draws.get(1).commands());
		// the commands' base vertices are where each run was written
		com.comedymonkey.aetheris.gfx.api.GpuBuffer glyphs = device.draws.get(0).storage().get(0).buffer();
		assertEquals(100, vertexX(device, text, 12, glyphs));
		assertEquals(200, vertexX(device, text, 20, glyphs));
		assertEquals(0, vertexX(device, text, 0, glyphs));

		// each instance: its matrix, its light as block and sky, and whether it glows
		BufferBinding instances = device.draws.get(0).storage().get(1);
		ByteBuffer read = ByteBuffer.allocate(3 * PreparedText.INSTANCE_BYTES).order(ByteOrder.nativeOrder());
		device.readBuffer(instances.buffer(), 0, read);
		for (int i = 0; i < 16; i++)
			assertEquals(i + 0.5f, read.getFloat(i * 4));
		assertEquals(0x70, read.getInt(64));
		assertEquals(0xF0, read.getInt(68));
		assertEquals(0, read.getInt(72));
		assertEquals(240, read.getInt(PreparedText.INSTANCE_BYTES + 64));
		assertEquals(240, read.getInt(PreparedText.INSTANCE_BYTES + 68));
		assertEquals(PreparedText.INSTANCE_GLOWS, read.getInt(PreparedText.INSTANCE_BYTES + 72), "glowing: the light texture's alpha taken whole");

		device.draws.clear();
		text.draw(PreparedText.Batch.GLOWING, STATE, false);
		assertArrayEquals(new int[][] {{3 * 6, 1, 0, 0, 1}}, device.draws.get(0).commands(), "the glowing batch, later in the frame");
		device.draws.clear();
		text.draw(PreparedText.Batch.GLOWING, STATE, false);
		assertTrue(device.draws.isEmpty(), "a batch is drawn once");
		text.close();
	}

	@Test
	void aReleasedPiecesRoomIsTakenBackAndTheOthersAreWrittenAnewWhereTheirCommandsSay() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		PreparedText text = new PreparedText(device, FILES);
		PreparedText.Piece kept = text.prepare(List.of(PAGE_A), List.of(quads(10, 0)));
		// pieces made and let go until the buffer must be made anew (4096 vertices at first)
		for (int i = 0; i < 40; i++)
			text.release(text.prepare(List.of(PAGE_A), List.of(quads(100, 1000))));
		text.beginFrame();
		text.add(PreparedText.Batch.LIT, kept, new float[16], 0);
		text.draw(PreparedText.Batch.LIT, STATE, false);
		int[] command = device.draws.get(0).commands()[0];
		assertEquals(10 * 6, command[0]);
		com.comedymonkey.aetheris.gfx.api.GpuBuffer glyphs = device.draws.get(0).storage().get(0).buffer();
		for (int i = 0; i < 40; i++)
			assertEquals(i, vertexX(device, text, command[3] + i, glyphs), "the kept piece's vertices, where its command reads them");
		text.close();
	}

	// ---- The shaders

	@Test
	void theShadersCompileForOpenGlAndPassWhatTheOtherReads() {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		compiles("text/prepared.vert", true);
		compiles("text/prepared.frag", false);
		assertEquals(declared("text/prepared.vert", "out"), declared("text/prepared.frag", "in"));
	}

	private static TreeSet<String> declared(String path, String direction) {
		TreeSet<String> found = new TreeSet<>();
		Matcher matcher = Pattern.compile("(?m)^(flat )?" + direction + " (\\w+) (\\w+);").matcher(GlslPreprocessor.process(path, FILES, Map.of()).source());
		while (matcher.find())
			found.add((matcher.group(1) == null ? "" : "flat ") + matcher.group(2) + " " + matcher.group(3));
		return found;
	}

	private static void compiles(String path, boolean vertex) {
		String source = GlslPreprocessor.process(path, FILES, Map.of()).source();
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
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
}
