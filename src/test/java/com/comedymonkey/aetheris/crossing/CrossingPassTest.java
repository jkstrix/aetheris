package com.comedymonkey.aetheris.crossing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * The crossing's pass and its shader (docs/phases/16-the-portal-crossing.md), and the crossing as a whole frame by frame
 * on the fake device: nothing at all made, read or drawn while there is no crossing, or while the setting, the look or the
 * engine is off, or for a player with the Confusion effect; three draws a frame while there is one; everything let go of
 * when it is switched off; the game's accessibility settings and the owner's properties reaching the shader; the shader
 * compiling for OpenGL, its block laid out as the pass writes it; and the portal's own look untouched.
 */
class CrossingPassTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};
	private static final GlslPreprocessor.SourceLoader EMPTY = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	/** A fake device that counts what is imported (the window's colour read) and created. */
	private static final class Rig implements AutoCloseable {
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
		final GfxDevice device;
		final CrossingPass pass;
		final Crossing crossing = new Crossing();
		int imports, creations;

		Rig() {
			device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
				if (method.getName().equals("importTexture"))
					imports++;
				if (method.getName().startsWith("create"))
					creations++;
				try {
					return method.invoke(fake, arguments);
				} catch (InvocationTargetException e) {
					throw e.getCause();
				}
			});
			pass = new CrossingPass(device, EMPTY);
		}

		long held() {
			return fake.leaked().stream().filter(label -> label.contains("crossing/")).count();
		}

		@Override
		public void close() {
			pass.close();
		}
	}

	private static final Crossing.Conditions ALL_ON = new Crossing.Conditions(true, true, true, true);
	private static final Object PLAYER = new Object();

	private static Crossing.Frame frame(Crossing.Conditions conditions, Crossing.Player player, double seconds, float distortion, boolean hideFlashes,
		CrossingOverrides overrides, long number) {
		return new Crossing.Frame(conditions, player, 0.5f, false, seconds, 30, distortion, hideFlashes, overrides, 77, 1920, 1080, number);
	}

	private static Crossing.Player inPortal(float before, float now) {
		return new Crossing.Player(PLAYER, false, before, now, 100);
	}

	// ---- nothing when there is nothing to draw

	@Test
	void nothingIsMadeReadOrDrawnWithoutACrossing() {
		try (Rig rig = new Rig()) {
			for (int i = 0; i < 10; i++)
				assertFalse(rig.crossing.frame(frame(ALL_ON, inPortal(0, 0), i, 1, false, CrossingOverrides.NONE, i), rig.pass).shown());
			assertNothingTouched(rig);
		}
	}

	@Test
	void nothingWithTheSettingTheLookOrTheEngineOffOrADebugLayer() {
		for (Crossing.Conditions off : new Crossing.Conditions[] {new Crossing.Conditions(false, true, true, true), new Crossing.Conditions(true, false, true, true),
			new Crossing.Conditions(true, true, false, true), new Crossing.Conditions(true, true, true, false)}) {
			try (Rig rig = new Rig()) {
				for (int i = 0; i < 10; i++)
					assertFalse(rig.crossing.frame(frame(off, inPortal(0.5f, 0.5125f), i, 1, false, CrossingOverrides.NONE, i), rig.pass).shown(), off.toString());
				assertNothingTouched(rig);
				assertFalse(Crossing.replacesGame(off, true, false), "the game's own wobble and overlay stay: " + off);
			}
		}
	}

	/** The Confusion effect's wobble is the game's: nothing of the crossing, and its hooks leave the game alone. */
	@Test
	void nothingForAPlayerWithConfusion() {
		try (Rig rig = new Rig()) {
			for (int i = 0; i < 10; i++)
				assertFalse(rig.crossing.frame(frame(ALL_ON, new Crossing.Player(PLAYER, true, 0.5f, 0.5067f, 100), i, 1, false, CrossingOverrides.NONE, i), rig.pass)
					.shown());
			assertNothingTouched(rig);
			assertFalse(Crossing.replacesGame(ALL_ON, true, true));
			assertTrue(Crossing.replacesGame(ALL_ON, true, false));
			assertFalse(Crossing.replacesGame(ALL_ON, false, false), "no player");
		}
	}

	@Test
	void nothingWithoutAPlayer() {
		try (Rig rig = new Rig()) {
			assertFalse(rig.crossing.frame(frame(ALL_ON, null, 1, 1, false, CrossingOverrides.NONE, 1), rig.pass).shown());
			assertNothingTouched(rig);
		}
	}

	private static void assertNothingTouched(Rig rig) {
		assertFalse(rig.pass.made());
		assertEquals(0, rig.fake.fullscreenDraws, "nothing drawn");
		assertEquals(0, rig.fake.scopes, "the graphics state not touched");
		assertEquals(0, rig.imports, "the window's colour not read");
		assertEquals(0, rig.creations, "nothing made");
		assertTrue(rig.fake.leaked().isEmpty(), "nothing held: " + rig.fake.leaked());
	}

	// ---- a crossing

	/**
	 * Three draws a frame (the copy, the tear at the portal's pixels, the crossing at the window's size), in one preserved
	 * state, the copy and the tear's picture held only while there is a crossing.
	 */
	@Test
	void aFrameIsACopyAndTheCrossing() {
		try (Rig rig = new Rig()) {
			assertTrue(rig.crossing.frame(frame(ALL_ON, inPortal(0.5f, 0.5125f), 1, 1, false, CrossingOverrides.NONE, 1), rig.pass).shown());
			assertTrue(rig.pass.made());
			assertTrue(rig.pass.drawnIn(1));
			assertEquals(3, rig.fake.fullscreenDraws);
			assertEquals(1, rig.fake.scopes);
			assertTrue(rig.fake.leaked().contains("texture crossing/the tear"), "the tear's own picture: " + rig.fake.leaked());
			assertEquals(1, rig.imports);
			assertTrue(rig.pass.holdsCopy());
			rig.crossing.frame(frame(ALL_ON, inPortal(0.5125f, 0.525f), 1.05, 1, false, CrossingOverrides.NONE, 2), rig.pass);
			assertEquals(6, rig.fake.fullscreenDraws);
			assertEquals(1, rig.imports, "the window's colour is imported again only when its identifier changes");
			// over: the copy goes at once, the programs are kept a while
			rig.crossing.frame(frame(ALL_ON, inPortal(0, 0), 1.1, 1, false, CrossingOverrides.NONE, 3), rig.pass);
			assertEquals(6, rig.fake.fullscreenDraws);
			assertFalse(rig.pass.holdsCopy());
			assertTrue(rig.pass.made());
			assertFalse(rig.fake.leaked().stream().anyMatch(label -> label.startsWith("texture crossing/") || label.startsWith("framebuffer crossing/")),
				"the window-sized copy and the tear's picture let go of: " + rig.fake.leaked());
			// and after a while with no crossing, everything
			rig.crossing.frame(frame(ALL_ON, inPortal(0, 0), 1.1 + Crossing.KEPT_AFTER + 1, 1, false, CrossingOverrides.NONE, 4), rig.pass);
			assertFalse(rig.pass.made());
			assertEquals(0, rig.held(), "left behind: " + rig.fake.leaked());
		}
	}

	/** Switched off (or the look, the engine, a debug layer), what the pass held is let go of at once, the programs too. */
	@Test
	void switchedOffItIsReleased() {
		for (Crossing.Conditions off : new Crossing.Conditions[] {new Crossing.Conditions(false, true, true, true), new Crossing.Conditions(true, false, true, true),
			new Crossing.Conditions(true, true, false, true)}) {
			try (Rig rig = new Rig()) {
				rig.crossing.frame(frame(ALL_ON, inPortal(0.5f, 0.5125f), 1, 1, false, CrossingOverrides.NONE, 1), rig.pass);
				assertTrue(rig.held() > 0);
				rig.crossing.frame(frame(off, inPortal(0.5125f, 0.525f), 1.05, 1, false, CrossingOverrides.NONE, 2), rig.pass);
				assertFalse(rig.pass.made());
				assertEquals(0, rig.held(), "left behind: " + rig.fake.leaked());
				assertTrue(rig.fake.leaked().isEmpty(), "left behind: " + rig.fake.leaked());
				rig.crossing.standAside(rig.pass);
				assertTrue(rig.fake.leaked().isEmpty());
			}
		}
	}

	/** What the shader is told: the strength, the phase, the window's shape, the game's accessibility settings, the time. */
	@Test
	void theShaderIsToldTheFrameAndTheGamesSettings() {
		try (Rig rig = new Rig()) {
			rig.crossing.frame(frame(ALL_ON, inPortal(0.5f, 0.5125f), 1, 0.25f, false, CrossingOverrides.NONE, 1), rig.pass);
			ByteBuffer b = rig.pass.uniformBytes();
			assertEquals(30, b.getFloat(CrossingPass.TIME_AT), 1e-5f, "the rift clock starts at the portal's own time");
			assertEquals(0.50625f, b.getFloat(CrossingPass.CROSSING_AT), 1e-6f, "the strength");
			assertEquals(0, b.getFloat(CrossingPass.CROSSING_AT + 4), "going in");
			assertEquals(1920f / 1080f, b.getFloat(CrossingPass.CROSSING_AT + 8), 1e-6f, "the window's shape");
			assertEquals(1, b.getFloat(CrossingPass.CROSSING_AT + 12), "lightning and flashes may be shown");
			assertEquals(0.25f, b.getFloat(CrossingPass.MOTION_AT + 8), 1e-6f, "the pull scaled by Distortion Effects");
			assertEquals(0.25f, b.getFloat(CrossingPass.MOTION_AT + 12), 1e-6f, "Distortion Effects");
			assertEquals(1080, b.getFloat(CrossingPass.BEAT_AT + 12), "the window's height in pixels");
			assertEquals(CrossingPass.tearCellsAcross(1920, 1080), b.getFloat(CrossingPass.COUNT_AT + 4), "the tear's picture, across");
			assertEquals(CrossingPass.TEAR_CELLS_UP, b.getFloat(CrossingPass.COUNT_AT + 8), "and up");
		}
	}

	/** Hide Lightning Flashes reaches the shader: no lightning and no flash, whatever the timeline holds. */
	@Test
	void hiddenFlashesReachTheShader() {
		try (Rig rig = new Rig()) {
			for (int i = 0; i < 240; i++) {
				rig.crossing.frame(frame(ALL_ON, inPortal(1, 1), 10 + i / 60.0, 1, true, CrossingOverrides.NONE, i), rig.pass);
				ByteBuffer b = rig.pass.uniformBytes();
				assertEquals(0, b.getFloat(CrossingPass.CROSSING_AT + 12));
				assertEquals(0, b.getFloat(CrossingPass.FLASH_AT + 4), "no flash");
				assertEquals(0, b.getFloat(CrossingPass.COUNT_AT), "no bolts");
			}
		}
	}

	/** At the full crossing with everything on, bolts and flashes reach the shader. */
	@Test
	void boltsAndFlashesReachTheShader() {
		try (Rig rig = new Rig()) {
			boolean bolts = false, flash = false;
			for (int i = 0; i < 240; i++) {
				rig.crossing.frame(frame(ALL_ON, inPortal(1, 1), 10 + i / 60.0, 1, false, CrossingOverrides.NONE, i), rig.pass);
				ByteBuffer b = rig.pass.uniformBytes();
				float count = b.getFloat(CrossingPass.COUNT_AT);
				assertTrue(count <= CrossingTimeline.MOST_BOLTS);
				bolts |= count > 0 && b.getFloat(CrossingPass.BOLT_LOOK_AT + 4) > 0;
				flash |= b.getFloat(CrossingPass.FLASH_AT + 4) > 0;
			}
			assertTrue(bolts && flash);
		}
	}

	/** The owner's properties: a held strength without a portal, shown as arriving if asked, and the multipliers. */
	@Test
	void thePropertiesHoldAndTune() {
		try (Rig rig = new Rig()) {
			CrossingOverrides held = CrossingOverrides.read(Map.of("aetheris.crossing", "0.3", "aetheris.crossingArriving", "true", "aetheris.crossingPull", "2")::get);
			CrossingStrength.Moment moment = rig.crossing.frame(frame(ALL_ON, inPortal(0, 0), 1, 0.5f, false, held, 1), rig.pass);
			assertTrue(moment.shown(), "held without a portal");
			assertEquals(0.3f, moment.strength());
			assertTrue(moment.arriving());
			ByteBuffer b = rig.pass.uniformBytes();
			assertEquals(0.3f, b.getFloat(CrossingPass.CROSSING_AT), 1e-6f);
			assertEquals(1, b.getFloat(CrossingPass.CROSSING_AT + 4), "arriving");
			assertEquals(1.0f, b.getFloat(CrossingPass.MOTION_AT + 8), 1e-6f, "the pull: Distortion Effects 0.5 times the owner's 2");
			// held at nothing: nothing, even standing in a portal
			assertFalse(rig.crossing.frame(frame(ALL_ON, inPortal(0.5f, 0.5125f), 1.1, 1, false, CrossingOverrides.read(Map.of("aetheris.crossing", "0")::get), 2),
				rig.pass).shown());
			// the turn multiplier: no turning at 0
			CrossingOverrides still = CrossingOverrides.read(Map.of("aetheris.crossing", "0.9", "aetheris.crossingTurn", "0")::get);
			for (int i = 0; i < 60; i++)
				rig.crossing.frame(frame(ALL_ON, inPortal(0, 0), 2 + i / 60.0, 1, false, still, 3 + i), rig.pass);
			assertEquals(0, rig.pass.uniformBytes().getFloat(CrossingPass.MOTION_AT), 0f);
		}
	}

	// ---- the shader

	private static String source(Map<String, String> defines) {
		return GlslPreprocessor.process("crossing/crossing.frag", FILES, defines).source();
	}

	/** Both programs the file makes, the tear's and the crossing's, as crossing.CrossingPass makes them. */
	@Test
	void theShaderCompilesForOpenGL() {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		compiles(source(Map.of("TEAR", "")));
		compiles(source(Map.of()));
	}

	private static void compiles(String source) {
		long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize(), result = 0;
		ByteBuffer text = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8("crossing/crossing.frag"), entry = MemoryUtil.memUTF8("main");
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
			shaderc_compile_options_set_auto_map_locations(options, true);
			result = shaderc_compile_into_spv(compiler, text, shaderc_glsl_fragment_shader, name, entry, options);
			long made = result;
			assertTrue(made != 0);
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made), () -> "did not compile:\n" + shaderc_result_get_error_message(made));
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(text);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}

	/** The block, as std140 lays it out (every member a vec4 or an array of them), is what the pass writes, where it writes it. */
	@Test
	void theUniformBlockIsLaidOutAsWritten() throws IOException {
		String source = Files.readString(ROOT.resolve("crossing/crossing.frag"));
		int start = source.indexOf("uniform Crossing {"), end = source.indexOf("};", start);
		assertTrue(start >= 0 && end > start, "the block was not found");
		String block = source.substring(start, end);
		Matcher member = Pattern.compile("^[ \t]*vec4[ \t]+([A-Za-z0-9_]+)(?:\\[([A-Z_0-9]+)\\])?;", Pattern.MULTILINE).matcher(block);
		int bytes = 0, members = 0;
		Map<String, Integer> expected = Map.of("uTime", CrossingPass.TIME_AT, "uCrossing", CrossingPass.CROSSING_AT, "uMotion", CrossingPass.MOTION_AT, "uBeat",
			CrossingPass.BEAT_AT, "uFlash", CrossingPass.FLASH_AT, "uCount", CrossingPass.COUNT_AT, "uBoltWhere", CrossingPass.BOLT_WHERE_AT, "uBoltLook",
			CrossingPass.BOLT_LOOK_AT);
		while (member.find()) {
			assertEquals(expected.get(member.group(1)), bytes, member.group(1) + " is where it is written");
			int count = member.group(2) == null ? 1 : member.group(2).equals("MOST_BOLTS") ? CrossingTimeline.MOST_BOLTS : -1;
			assertTrue(count > 0, "an array of an unknown length: " + member.group(2));
			bytes += 16 * count;
			members++;
		}
		long declared = block.lines().filter(line -> line.strip().endsWith(";") && !line.strip().startsWith("//")).count();
		assertEquals(declared, members, "a member that is not a vec4; this test must learn its size");
		assertEquals(expected.size(), members);
		assertEquals(CrossingPass.UNIFORM_BYTES, bytes);
	}

	/** The numbers the CPU and the shader share are the same in both. */
	@Test
	void theSharedNumbersAgree() throws IOException {
		String source = Files.readString(ROOT.resolve("crossing/crossing.frag"));
		assertEquals(CrossingTimeline.MOST_BOLTS, Integer.parseInt(constant(source, "int", "MOST_BOLTS")));
		assertEquals(CrossingTimeline.VORTICES, Integer.parseInt(constant(source, "int", "VORTICES")));
		assertEquals(CrossingTimeline.RUSH_WRAP, Float.parseFloat(constant(source, "float", "RUSH_WRAP")));
		// the tear's picture holds the screen's height in the portal's pixels, sixteen to a block
		assertTrue(Float.parseFloat(constant(source, "float", "SCREEN_BLOCKS_HIGH")) * 16 <= CrossingPass.TEAR_CELLS_UP);
		// five colours of bolts, and the heartbeat's after them
		assertEquals(CrossingTimeline.COLOUR_ODDS.length, CrossingTimeline.HEARTBEAT_COLOUR);
		assertTrue(source.contains("const vec3 BOLT_COLOURS[" + (CrossingTimeline.HEARTBEAT_COLOUR + 1) + "]"));
		float odds = 0;
		for (float odd : CrossingTimeline.COLOUR_ODDS)
			odds += odd;
		assertEquals(1, odds, 1e-6f);
		// the turning speeds are whole hundredths, so that the CPU bringing the angle back by a thousand turns is unseen
		for (String speed : new String[] {"COUNTER_TURN", "THROAT_SPEED", "VORTEX_SPIN", "DEPTH_TURN"}) {
			double value = Double.parseDouble(constant(source, "float", speed));
			assertEquals(Math.round(value * 100), value * 100, 1e-9, speed);
		}
	}

	private static String constant(String source, String type, String name) {
		Matcher found = Pattern.compile("const " + type + " (?:[A-Z_0-9]+ = [^,;]+, )*" + name + " = ([0-9.]+)").matcher(source);
		assertTrue(found.find(), name + " is not in the shader");
		return found.group(1);
	}

	/**
	 * The approved Nether portal look is untouched: lib/rift.glsl, which the portal's shaders (terrain/forward.frag,
	 * terrain/gbuffer.frag) draw it by, is the text it was when the portal was approved (as of 4db9cc8), and the crossing
	 * only includes it and defines none of its functions again.
	 */
	@Test
	void thePortalsOwnLookIsUntouched() throws IOException, NoSuchAlgorithmException {
		String rift = Files.readString(ROOT.resolve("lib/rift.glsl")).replace("\r\n", "\n");
		String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rift.getBytes(StandardCharsets.UTF_8)));
		assertEquals("99a8ce32c9996111522b00266b7697c74d4d085280a827469492d082ac564532", digest, "lib/rift.glsl has changed");
		String crossing = Files.readString(ROOT.resolve("crossing/crossing.frag"));
		assertTrue(crossing.contains("#include \"lib/rift.glsl\""));
		for (String function : new String[] {"riftSurface(", "riftFrame(", "riftBeat(", "riftHash(", "riftNoise(", "riftRough(", "riftTurned("})
			assertFalse(Pattern.compile("^(?:vec4|vec2|float) " + Pattern.quote(function), Pattern.MULTILINE).matcher(crossing).find(), function + " defined again");
		String forward = Files.readString(ROOT.resolve("terrain/forward.frag")), gbuffer = Files.readString(ROOT.resolve("terrain/gbuffer.frag"));
		assertTrue(forward.contains("riftSurface(vPosition, vNormal, fromCentre, reach, glows)") && gbuffer.contains("riftFrame(vPosition, vNormal)"),
			"the portal is drawn as it was");
	}
}
