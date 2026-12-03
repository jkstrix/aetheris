package com.comedymonkey.aetheris.integration.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.integration.terrain.LavaFalls.Kind;

/** Which of lava's faces are marked as part of a fall, and where the fall is taken to begin (LavaFalls). */
class LavaFallsTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	/** A column of the given kinds, the first at height {@code bottom}; NONE above and below it. */
	private static LavaFalls.Column column(int bottom, int y, Kind... kinds) {
		return dy -> {
			int at = y + dy - bottom;
			return at >= 0 && at < kinds.length ? kinds[at] : Kind.NONE;
		};
	}

	private static int top(int mark) {
		return mark - 1;
	}

	@Test
	void everyBlockOfAFallAndItsLipAgreeWhereItBegins() {
		// lava spilling over a lip at 70 (flowing, over the fall) and falling from 69 down to 60: its top is the lip's top, 71
		Kind[] kinds = new Kind[11];
		java.util.Arrays.fill(kinds, Kind.FALLING);
		kinds[10] = Kind.FLOWING;
		for (int y = 60; y <= 70; y++)
			assertEquals(Math.floorMod(71, LavaFalls.REPEAT), top(LavaFalls.mark(y, column(60, y, kinds))), "at " + y);
	}

	@Test
	void stillLavaKeepsItsLookAndFlowingLavaFallsFromItsOwnTop() {
		// a tank of still lava behind glass: sources on sources
		assertEquals(0, LavaFalls.mark(64, column(63, 64, Kind.SOURCE, Kind.SOURCE)));
		// a lake's surface, with nothing above
		assertEquals(0, LavaFalls.mark(64, column(64, 64, Kind.SOURCE)));
		// and what is not lava
		assertEquals(0, LavaFalls.mark(64, column(64, 64, Kind.NONE)));
		// the front of a stream on level ground (flowing, with nothing below), and flowing lava resting on still lava: on the
		// move, their sides rolling over from their own tops
		assertEquals(Math.floorMod(65, LavaFalls.REPEAT), top(LavaFalls.mark(64, column(64, 64, Kind.FLOWING))));
		assertEquals(Math.floorMod(65, LavaFalls.REPEAT), top(LavaFalls.mark(64, column(63, 64, Kind.SOURCE, Kind.FLOWING))));
	}

	@Test
	void aFallFromALakeBeginsAtTheLakesFloor() {
		// falling from a hole in the floor of a lake whose bottom is at 50: the fall's blocks are 40 to 49
		Kind[] kinds = new Kind[14];
		java.util.Arrays.fill(kinds, 0, 10, Kind.FALLING);
		java.util.Arrays.fill(kinds, 10, 14, Kind.SOURCE);
		for (int y = 40; y <= 49; y++)
			assertEquals(50, top(LavaFalls.mark(y, column(40, y, kinds))));
	}

	@Test
	void aFallTallerThanCanBeSeenIsTakenToBeginAsHighAsCanBe() {
		LavaFalls.Column endless = dy -> Kind.FALLING;
		assertEquals(Math.floorMod(10 + LavaFalls.MOST_ABOVE + 1, LavaFalls.REPEAT), top(LavaFalls.mark(10, endless)));
		// and below the world's height of 0 the count goes on, in sixty-fours
		assertEquals(Math.floorMod(-40 + LavaFalls.MOST_ABOVE + 1, LavaFalls.REPEAT), top(LavaFalls.mark(-40, endless)));
		for (int y = -64; y < 320; y++) {
			int mark = LavaFalls.mark(y, endless);
			assertTrue(mark >= 1 && mark <= LavaFalls.REPEAT, "a mark of 1 to " + LavaFalls.REPEAT + " at " + y);
		}
	}

	/** The mark's steps in the G-buffer's normal agree with the mesher's, and stay clear of the other marks there. */
	@Test
	void theShadersReadTheMarkAsItIsWritten() throws IOException {
		String frame = Files.readString(SHADERS.resolve("lib/terrain_frame.glsl"));
		Matcher numbers = Pattern.compile("const int LAVA_FALL_STEPS = (\\d+), LAVA_FALL_REPEAT = (\\d+);").matcher(frame);
		assertTrue(numbers.find());
		int steps = Integer.parseInt(numbers.group(1)), repeat = Integer.parseInt(numbers.group(2));
		assertEquals(LavaFalls.REPEAT, repeat);
		// (the rift's mark is a quarter, read within 0.05 of it; far water's anything over a half: terrain/resolve.frag)
		assertTrue(steps / 1023.0 > 0.30 + 1.0e-3, "clear of the rift's mark");
		assertTrue((steps + repeat - 1) / 1023.0 < 0.5 - 1.0e-3, "clear of far water's");
		// (the normal is RGB10_A2: whole steps of 1023 come back as they went in)
		assertTrue(Files.readString(SHADERS.resolve("terrain/gbuffer.frag")).contains("float(LAVA_FALL_STEPS + (vMaterial - 1u) % uint(LAVA_FALL_REPEAT)) / 1023.0"));
		// and the tracer, which draws lava its mirrored rays meet by the same file, counts the tops in the same sixty-fours
		Matcher flow = Pattern.compile("const int LAVA_FLOW_STEPS = (\\d+), LAVA_FLOW_TURNS = (\\d+);").matcher(frame);
		assertTrue(flow.find());
		int flowSteps = Integer.parseInt(flow.group(1)), turns = Integer.parseInt(flow.group(2));
		assertTrue(flowSteps >= steps + repeat, "the ways a stream flows come after the falls' tops");
		assertTrue((flowSteps + turns - 1) / 1023.0 < 0.5 - 1.0e-3, "clear of far water's");
		assertTrue(Files.readString(SHADERS.resolve("vk/traced_light.comp")).contains("const int LAVA_FALL_REPEAT = " + LavaFalls.REPEAT + ", LAVA_FLOW_TURNS = " + turns + ";"));
	}

	/** With the switch on, the passes that draw falls compile: the G-buffer's (both kinds) and the lighting pass, as built. */
	@Test
	void thePassesBuiltWithLavaFallCompile() {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		com.comedymonkey.aetheris.testing.GlslCompiling.ready();
		com.comedymonkey.aetheris.testing.GlslCompiling.compiles("terrain/gbuffer.frag", java.util.Map.of("LAVA_FALL", ""));
		com.comedymonkey.aetheris.testing.GlslCompiling.compiles("terrain/gbuffer.frag", java.util.Map.of("LAVA_FALL", "", "NO_DISCARD", ""));
		com.comedymonkey.aetheris.testing.GlslCompiling.compiles("terrain/resolve.frag", java.util.Map.of("LAVA_FALL", "", "FAR_SHADOWS", ""));
		com.comedymonkey.aetheris.testing.GlslCompiling.compiles("terrain/resolve.frag", java.util.Map.of("LAVA_FALL", "", "FAR_SHADOWS", "", "SCENE_FLOAT", "", "SCENE_LIGHT", ""));
	}

	/**
	 * The look of lava's top is approved and finished (the owner, 2026-12-03: "the current top surface is the visual target
	 * and must remain visually unchanged"): lib/lava.glsl's lavaSurface, the colours of lavaGlow and the noise they are
	 * made from are the text they were then (as of 65f4329).
	 */
	@Test
	void theTopOfLavaIsDrawnAsItWasApproved() throws IOException, NoSuchAlgorithmException {
		String lava = Files.readString(SHADERS.resolve("lib/lava.glsl")).replace("\r\n", "\n");
		StringBuilder approved = new StringBuilder();
		for (String function : new String[] {"float lavaHash(", "float lavaNoise(", "float lavaRough(", "vec3 lavaGlow(", "vec3 lavaSurface("})
			approved.append(function(lava, function)).append('\n');
		String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(approved.toString().getBytes(StandardCharsets.UTF_8)));
		assertEquals("7901970ed21b9dce5dcaf047676952fe8b25b43e066bcb8d4245bc25539be36c", digest, "the top of lava's look has changed");
	}

	/** A function's text, from the start of the line it begins on to its closing brace. */
	static String function(String source, String start) {
		int at = source.indexOf(start);
		assertTrue(at >= 0, start + " not found");
		at = source.lastIndexOf('\n', at) + 1;
		int depth = 0, end = source.indexOf('{', at);
		for (;; end++) {
			char c = source.charAt(end);
			if (c == '{')
				depth++;
			else if (c == '}' && --depth == 0)
				break;
		}
		return source.substring(at, end + 1);
	}
}
