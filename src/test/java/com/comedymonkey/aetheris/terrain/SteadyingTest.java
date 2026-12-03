package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * Batch 14's steadying (docs/engineering-work-list.md, items 10 and 12): the bounced light gathered by groups (review
 * RT-A11, FrameRays.BOUNCE_TILE), worked out step for step as the pass a pixel at a time works it out.
 */
class SteadyingTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	private static String shader(String path) throws IOException {
		// (as checked out on Windows the lines may end in a carriage return as well)
		return Files.readString(SHADERS.resolve(path)).replace("\r\n", "\n");
	}

	/** The text from the first line that holds {@code from} to the end. */
	private static String from(String source, String from) {
		int at = source.indexOf(from);
		assertTrue(at >= 0, "/" + from + "/ was not found: the shader has changed and this test must learn the new form");
		return source.substring(source.lastIndexOf('\n', at) + 1);
	}

	/** The code alone: comments, blank lines and the spaces at either end of each line left out. */
	private static String code(String source) {
		return Arrays.stream(source.split("\n")).map(line -> line.replaceAll("//.*$", "").strip()).filter(line -> !line.isEmpty())
			.collect(Collectors.joining("\n"));
	}

	/**
	 * trace/bounce.comp gathers what trace/bounce.frag gathers: from where the patch is walked to the end, its lines are
	 * trace/bounce.frag's with each read of a neighbour turned into a read of the group's shared memory, the place on the
	 * screen worked out from the pixel, and the answer stored where it was written; nothing else is changed, added, left
	 * out or put in another order. And what the group reads into its memory is what trace/bounce.frag read, the distance
	 * ahead by the same sum.
	 */
	@Test
	void theBouncedLightGatheredByGroupsIsWorkedOutStepForStepAsAPixelAtATime() throws IOException {
		String fragment = shader("trace/bounce.frag"), compute = shader("trace/bounce.comp");
		String asGroups = from(fragment, "vec3 sum = vec3(0.0);")
			.replace("ivec2 at = clamp(pixel + ivec2(dx, dy) * 2, ivec2(0), last);", "int there = centre + dy * 2 * SPAN + dx * 2;")
			.replace("vec4 one = texelFetch(uTraced, at, 0);", "vec4 one = tileAnswer[there];")
			.replace("float there = texelFetch(uDepth, at, 0).r;", "")
			.replace("|| there >= 1.0)", "|| tileDepth[there] >= 1.0)")
			.replace("float thereAhead = distanceAhead((vec2(at) + 0.5) / vec2(last + 1), there);", "float thereAhead = tileAhead[there];")
			.replace("texelFetch(uNormals, at, 0).xy", "tileFacing[there]")
			.replace("vScreen", "screen")
			.replaceAll("oLight = ([^;]*);", "imageStore(uLight, pixel, $1);");
		assertEquals(code(asGroups), code(from(compute, "vec3 sum = vec3(0.0);")));
		// the pixel's own depth, normal and distance ahead, and the sky's nothing
		assertTrue(fragment.contains("if (depth >= 1.0) {\n\t\toLight = vec4(0.0);") && compute.contains("if (depth >= 1.0) {\n\t\timageStore(uLight, pixel, vec4(0.0));"));
		assertTrue(fragment.contains("float ahead = distanceAhead(vScreen, depth);") && compute.contains("float ahead = distanceAhead(screen, depth);"));
		assertTrue(compute.contains("vec2 screen = (vec2(pixel) + 0.5) / vec2(size);"));
		assertTrue(compute.contains("float depth = tileDepth[centre];") && compute.contains("vec2 facing = tileFacing[centre];"));
		// what the group reads: each texel of its tile, clamped to the frame as trace/bounce.frag's reads were
		assertTrue(compute.contains("ivec2 at = clamp(corner + ivec2(k % SPAN, k / SPAN) - RING, ivec2(0), last);"));
		assertTrue(compute.contains("tileAnswer[k] = texelFetch(uTraced, at, 0);") && compute.contains("tileFacing[k] = texelFetch(uNormals, at, 0).xy;"));
		assertTrue(compute.contains("tileAhead[k] = there < 1.0 ? distanceAhead((vec2(at) + 0.5) / vec2(last + 1), there) : 0.0;"));
		// a ring of four, two steps of two, round 16 by 16
		assertTrue(compute.contains("const int TILE = 16, RING = 4, SPAN = TILE + 2 * RING;"));
		assertTrue(compute.contains("layout(local_size_x = 16, local_size_y = 16) in;"));
		// every thread reads its part and waits before any returns
		assertTrue(compute.indexOf("barrier();") < compute.indexOf("return;"));
	}

	/** The switch is off unless asked for: the bounced light is gathered a pixel at a time, as before, by default. */
	@Test
	void theBouncedLightIsGatheredByGroupsOnlyWhenAskedFor() {
		assertFalse(FrameRays.BOUNCE_TILE, "off unless -Daetheris.bounceTile=true");
	}
}
