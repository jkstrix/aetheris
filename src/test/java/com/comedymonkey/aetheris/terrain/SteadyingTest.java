package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * Batch 14's steadying (docs/engineering-work-list.md, items 10 and 12): the bounced light gathered by groups (review
 * RT-A11, FrameRays.BOUNCE_TILE), worked out step for step as the pass a pixel at a time works it out; the shared
 * steadying's rules (lib/steady.glsl, FrameRays.SHARED_STEADYING), done here in Java as the shader does them, against
 * what steadying must do; and with every switch off, the passes built from the files as they were before batch 14
 * (kept in the test resources, steadying-golden).
 */
class SteadyingTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final Path GOLDEN = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent()
		.resolve("test/resources/com/comedymonkey/aetheris/terrain/steadying-golden");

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

	/**
	 * The lines as the driver compiles them without STEADY (the bounced light and the lamps' shadows on the shared
	 * steadying, items 10b and 10c): what stands between {@code #ifdef STEADY} and its {@code #else} or {@code #endif} left
	 * out, the directives with it; the lines kept joined as they were.
	 */
	private static String withoutSteady(String source) {
		List<String> kept = new ArrayList<>();
		boolean inSteady = false, keeping = true;
		for (String line : source.split("\n", -1)) {
			String bare = line.strip();
			if (bare.equals("#ifdef STEADY")) {
				assertFalse(inSteady, "no STEADY inside another");
				inSteady = true;
				keeping = false;
				continue;
			}
			if (inSteady && bare.startsWith("#if"))
				throw new AssertionError("no conditional inside a STEADY one: " + line);
			if (inSteady && bare.equals("#else")) {
				keeping = true;
				continue;
			}
			if (inSteady && bare.equals("#endif")) {
				inSteady = false;
				keeping = true;
				continue;
			}
			if (keeping)
				kept.add(line);
		}
		assertFalse(inSteady, "every STEADY conditional is closed");
		return String.join("\n", kept);
	}

	/**
	 * The lines as built without RAW (the raw answers passed through while DLSS Ray Reconstruction denoises, terrain
	 * .RawRays): each {@code #ifdef RAW} to its {@code #endif} left out, with nothing else inside a RAW block.
	 */
	private static String withoutRaw(String source) {
		List<String> kept = new ArrayList<>();
		boolean inRaw = false;
		for (String line : source.split("\n", -1)) {
			String bare = line.strip();
			if (bare.equals("#ifdef RAW")) {
				assertFalse(inRaw, "no RAW inside another");
				inRaw = true;
				continue;
			}
			if (inRaw && (bare.startsWith("#if") || bare.equals("#else")))
				throw new AssertionError("a RAW block is plain lines: " + line);
			if (inRaw && bare.equals("#endif")) {
				inRaw = false;
				continue;
			}
			if (!inRaw)
				kept.add(line);
		}
		assertFalse(inRaw, "every RAW block is closed");
		return String.join("\n", kept);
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
		// (as built without STEADY: the bounced light on the shared steadying is held below)
		String fragment = shader("trace/bounce.frag"), compute = withoutSteady(shader("trace/bounce.comp"));
		// (built with RAW the same: the RAW lines are held to each other with the rest)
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

	// ---- the shared steadying (lib/steady.glsl), in Java as the shader has it

	/** steadySameSurface: within 5% of the second distance and 0.3 blocks, and no surface (a negative distance) is none. */
	private static boolean sameSurface(double there, double here) {
		return there >= 0 && Math.abs(there - here) <= 0.05 * here + 0.3;
	}

	/** steadyAge. */
	private static double age(double keptAge, boolean kept) {
		return kept ? Math.min(keptAge + 1, 64) : 1;
	}

	/** steadyTake. */
	private static double take(double age, double rate) {
		return Math.max(1 / age, rate);
	}

	/**
	 * steadyTaps: the weights of the four texels round a place (in shares of the picture, whose distances are
	 * {@code ahead[y][x]}), as reading blended weighs them, each nothing off the picture or on another surface; in the
	 * order the shader takes them (across, then up), with their sum last.
	 */
	private static double[] taps(double[][] ahead, double placeX, double placeY, double aheadThen) {
		int height = ahead.length, width = ahead[0].length;
		double texelX = placeX * width - 0.5, texelY = placeY * height - 0.5;
		int baseX = (int) Math.floor(texelX), baseY = (int) Math.floor(texelY);
		double alongX = texelX - baseX, alongY = texelY - baseY;
		double[] weights = new double[5];
		for (int i = 0; i < 4; i++) {
			int sideX = i & 1, sideY = i >> 1, x = baseX + sideX, y = baseY + sideY;
			double share = (sideX == 1 ? alongX : 1 - alongX) * (sideY == 1 ? alongY : 1 - alongY);
			boolean inside = x >= 0 && y >= 0 && x < width && y < height;
			weights[i] = inside && sameSurface(ahead[Math.clamp(y, 0, height - 1)][Math.clamp(x, 0, width - 1)], aheadThen) ? share : 0;
			weights[4] += weights[i];
		}
		return weights;
	}

	private static double[][] copy(double[][] picture) {
		return Arrays.stream(picture).map(double[]::clone).toArray(double[][]::new);
	}

	/** The library's rules are the ones above, line for line, and its same surface the one every steadying pass has. */
	@Test
	void theSharedRulesAreTheLibrarysLineForLine() throws IOException {
		String library = shader("lib/steady.glsl");
		assertTrue(library.contains("return there >= 0.0 && abs(there - here) <= 0.05 * here + 0.3;"));
		assertTrue(library.contains("const float STEADY_MOST_AGE = 64.0;"));
		assertTrue(library.contains("return kept ? min(keptAge + 1.0, STEADY_MOST_AGE) : 1.0;"));
		assertTrue(library.contains("return max(1.0 / age, rate);"));
		assertTrue(library.contains("vec2 texel = place * vec2(size) - 0.5;") && library.contains("ivec2 side = ivec2(i & 1, i >> 1), at = base + side;")
			&& library.contains("vec2 share = mix(1.0 - along, along, vec2(side));"));
		assertTrue(library.contains("taps.weight[i] = inside && steadySameSurface(texelFetch(lastAhead, taps.at[i], 0).r, aheadThen) ? share.x * share.y : 0.0;"));
		// last frame's place through the motion matrices, which are set whenever there was a last frame (not the
		// reflections' matrices, set only while screen reflections are on)
		assertTrue(library.contains("vec4 before = uMotionPrevious * vec4(position + uMotionFrame.xyz, 1.0);"));
		assertTrue(library.contains("return steadyPlaceAt(clip.xyz / clip.w, place, aheadThen);"), "from the screen, through the same");
		assertTrue(library.contains("return uMotionFrame.w > 0.5 && before.w > 0.0"));
		assertFalse(library.contains("uReflection") || library.contains("uPreviousViewProjection"));
		// the same surface as the bounced light's gathering and the lamps' steadying have it
		assertTrue(shader("trace/bounce.frag").contains("abs(thereAhead - ahead) > 0.05 * ahead + 0.3"));
		assertTrue(shader("trace/lamps.comp").contains("abs(tileAhead[there] - ahead) > 0.05 * ahead + 0.3"));
	}

	/**
	 * A pixel with no past takes all of this frame's answer; each frame it is steadied it takes less, 1 / its age, until
	 * that is less than its signal's rate, which it then keeps.
	 */
	@Test
	void aPixelWithNoPastTakesThisFramesAnswerAndALongSteadiedOneItsSignalsRate() {
		assertEquals(1, take(age(0, false), 0.12));
		assertEquals(1, take(age(37, false), 0.12), "nothing kept: no past, whatever was there");
		double age = age(0, false);
		for (int frame = 2; frame <= 100; frame++) {
			age = age(age, true);
			assertEquals(Math.min(frame, 64), age);
			assertEquals(Math.max(1.0 / Math.min(frame, 64), 0.12), take(age, 0.12), 1e-12);
		}
		assertEquals(0.12, take(age, 0.12), "the sun's own rate once steadied");
		assertEquals(0.07, take(age, 0.07), "the bounced light's");
	}

	/**
	 * Standing still, a pixel steadied by the shared steadying comes to what the old pass gives it: from its ninth frame
	 * the two take the same share of each frame's answer, and what differs from the frames before fades by 0.88 a frame.
	 */
	@Test
	void standingStillTheSunIsSteadiedAsTheOldPassSteadiesIt() {
		Random random = new Random(14);
		double old = Double.NaN, shared = 0, age = 0;
		boolean kept = false;
		for (int frame = 0; frame < 120; frame++) {
			// a soft edge's grain: about half the sun arrives, each frame's few rays finding more or less of it
			double now = Math.clamp(0.5 + random.nextGaussian() * 0.25, 0, 1);
			old = Double.isNaN(old) ? now : old + (now - old) * 0.12;
			age = age(age, kept);
			shared = kept ? shared + (now - shared) * take(age, 0.12) : now;
			kept = true;
			if (frame >= 80)
				assertEquals(old, shared, 1.0e-4, "frame " + frame);
		}
	}

	/**
	 * What was kept is read where last frame's surface was this one: on one surface, as reading blended reads it; a texel
	 * of another surface (what stood in front, or behind) has no say; and a pixel whose four texels were all another
	 * surface's, ground newly out from behind something, keeps nothing and shows this frame's answer at once.
	 */
	@Test
	void whatWasKeptIsReadOnlyWhereLastFramesSurfaceWasThisOne() {
		// a picture of four by four, all of it ground 20 blocks ahead
		double[][] ground = new double[4][4];
		for (double[] row : ground)
			Arrays.fill(row, 20);
		// a place a quarter of the way from texel 1 to texel 2 across, half way from row 1 to row 2
		double placeX = 1.75 / 4, placeY = 2.0 / 4;
		double[] all = taps(ground, placeX, placeY, 20.4);
		assertEquals(1, all[4], 1e-12, "on one surface, the four weigh as reading blended weighs them");
		assertEquals(0.75 * 0.5, all[0], 1e-12);
		assertEquals(0.25 * 0.5, all[1], 1e-12);
		// a post 5 blocks ahead stood at texel (2, 2) last frame: it has no say, and the rest are weighed among themselves
		double[][] post = copy(ground);
		post[2][2] = 5;
		double[] some = taps(post, placeX, placeY, 20.4);
		assertEquals(0, some[3]);
		assertEquals(1 - 0.25 * 0.5, some[4], 1e-12);
		// the post stood over all four: the ground now seen there keeps nothing of it
		double[][] covered = copy(ground);
		for (int y = 1; y <= 2; y++)
			for (int x = 1; x <= 2; x++)
				covered[y][x] = 5;
		assertEquals(0, taps(covered, placeX, placeY, 20.4)[4], "nothing kept");
		assertEquals(1, take(age(12, false), 0.12), "so this frame's answer is shown at once");
		// no surface last frame (the sky, -1) is no surface's
		double[][] sky = copy(ground);
		for (double[] row : sky)
			Arrays.fill(row, -1);
		assertEquals(0, taps(sky, placeX, placeY, 0.1)[4]);
		// and off the picture nothing is read: a place at the corner has a quarter of one texel inside it
		assertEquals(0.25, taps(ground, 0.0, 0.0, 20)[4], 1e-12);
	}

	/**
	 * The sun on the shared steadying gives each pixel this frame what trace/denoise.frag gives it, and the settled bit as
	 * it works it out: the nine answers' loop and sums are its, line for line; it keeps the pixel's age beside its shadow
	 * and takes from it how much of this frame to mix in at trace/denoise.frag's rate; a young pixel's answer is taken from
	 * the 5 by 5 on the same surface; and what was kept is held to the 3 by 3's bounds widened by the 5 by 5's same surface.
	 */
	@Test
	void theSunOnTheSharedSteadyingGivesEachPixelTodaysAnswerAndSettledBit() throws IOException {
		String old = withoutRaw(shader("trace/denoise.frag")), shared = shader("trace/steady_sun.comp");
		String nine = code(from(old, "float sum = 0.0, least = 1.0, most = 0.0, tintWeight = 0.0;"));
		nine = nine.substring(0, nine.indexOf("vec4 clip"));
		String nineShared = code(from(shared, "float sum = 0.0, least = 1.0, most = 0.0, tintWeight = 0.0;"));
		nineShared = nineShared.substring(0, nineShared.indexOf("if (!kept) {"));
		// (each answer taken apart once, into the group's memory, by trace/denoise.frag's own lines: how much arrives, and
		// the colour)
		assertEquals(nine.replace("float answer = texelFetch(uTraced, clamp(pixel + ivec2(dx, dy), ivec2(0), last), 0).a;",
			"vec4 sun = tileSun[centre + dy * SPAN + dx];").replace("float one = fract(answer) * 2.0;", "float one = sun.x;")
			.replace("vec3 tint = tintOf(answer);", "vec3 tint = sun.yzw;"), nineShared);
		assertTrue(old.contains("float one = fract(answer) * 2.0;") && old.contains("vec3 tint = tintOf(answer);"));
		assertTrue(shared.contains("float answer = texelFetch(uTraced, at, 0).a;\n") && shared.contains("tileSun[k] = vec4(fract(answer) * 2.0, tintOf(answer));"));
		assertTrue(shared.contains("ivec2 at = clamp(corner + ivec2(k % SPAN, k / SPAN) - RING, ivec2(0), last);"), "off the frame, its edge, as the clamped reads have it");
		assertTrue(old.contains("oSun = mix(kept, now, 0.12);") && shared.contains("const float TAKE = 0.12;"));
		assertTrue(code(old).contains(code(shared.substring(shared.indexOf("vec3 tintOf(float answer) {"), shared.indexOf("void main()")))),
			"the colour glass gave the light read as trace/denoise.frag reads it");
		assertTrue(shared.contains("float age = steadyAge(keptAge, kept);") && shared.contains("float take = steadyTake(age, TAKE);"));
		assertTrue(shared.contains("imageStore(uSun, pixel, vec4(mix(clamp(keptShare, least, most), now, take), age, 0.0, 0.0));"));
		assertTrue(shared.contains("imageStore(uTint, pixel, vec4(mix(clamp(keptTint, tintLeast, tintMost), tintNow, take), unsettled));"));
		// nothing kept: this frame's nine stand in for what was kept, before a young pixel's answer is taken from the 5 by 5
		assertTrue(shared.contains("if (!kept) {\n\t\tkeptShare = now;\n\t\tkeptTint = tintNow;\n\t}"));
		assertTrue(shared.indexOf("keptTint = tintNow;") < shared.indexOf("if (age < 4.0) {"));
		assertTrue(shared.contains("\t\tnow = wideSum / wideCounts;\n\t\ttintNow = wideTintSum / wideTintWeight;\n\t}"));
		assertTrue(shared.contains("float counts = float((3 - abs(dx)) * (3 - abs(dy)));"));
		// the bounds widened by the rest of the 5 by 5 on the same surface, after the settled bit is worked out from the nine
		assertTrue(shared.contains("if (inner || !steadySameSurface(tileAhead[there], ahead))\n\t\t\t\tcontinue;"));
		assertTrue(shared.indexOf("float unsettled =") < shared.indexOf("if (inner || !steadySameSurface"));
		// the sky's: lit, white and unsettled, as trace/denoise.frag writes it
		assertTrue(old.contains("oSun = 1.0;\n\t\toTint = vec4(1.0);"));
		assertTrue(shared.contains("imageStore(uSun, pixel, vec4(1.0, 0.0, 0.0, 0.0));\n\t\timageStore(uTint, pixel, vec4(1.0));"));
		// what it kept is built on only where it was made last frame (the pass's number, FrameRays.sunKept)
		assertTrue(shared.contains("bool placed = depth < 1.0 && (uCull.w & 1) != 0 && steadyPlace("));
		// read a gather at a time, weighed as steadyTaps weighs them, summed in its order
		assertTrue(shared.contains("SteadyWeights taps = steadyGatherWeights(uLastAhead, aheadThere, place, aheadThen);"));
		assertTrue(shared.contains("shareAge += vec2(share[i], age[i]) * taps.weight[i];") && shared.contains("tint += vec3(red[i], green[i], blue[i]) * taps.weight[i];"));
		// and the distance picture next frame reads, as trace/steady_distance.frag writes it: -1 where there is no surface
		assertTrue(shader("trace/steady_distance.frag").contains("oAhead = depth < 1.0 ? distanceAhead(vScreen, depth) : -1.0;"));
		assertTrue(shared.contains("tileAhead[k] = deep < 1.0 ? distanceAhead((vec2(at) + 0.5) / vec2(size), deep) : -1.0;"));
		assertTrue(shared.contains("imageStore(uAhead, pixel, vec4(ahead));") && shared.contains("imageStore(uAhead, pixel, vec4(-1.0));"));
	}

	/**
	 * trace/steady_sun.comp before its cost was cut, a pixel's steadying in Java as the shader had it: the 5 by 5 walked
	 * whole, its sums made whatever the pixel's age. {@code share[y][x]} and {@code tint[y][x]} are the patch's answers
	 * taken apart, {@code ahead[y][x]} its distances, the pixel in the middle. {sun, age, red, green, blue, unsettled}.
	 */
	private static double[] sunAsItWas(double[][] share, double[][][] tint, double[][] ahead, boolean kept, double keptShare, double keptAge, double[] keptTint) {
		Nine nine = nine(share, tint);
		double here = ahead[2][2];
		double wideSum = 0, wideCounts = 0, wideTintWeight = 0;
		double[] wideTintSum = new double[3];
		for (int dy = -2; dy <= 2; dy++)
			for (int dx = -2; dx <= 2; dx++) {
				boolean inner = Math.abs(dx) <= 1 && Math.abs(dy) <= 1;
				if (!sameSurface(ahead[2 + dy][2 + dx], here))
					continue;
				double one = share[2 + dy][2 + dx];
				double[] colour = tint[2 + dy][2 + dx];
				if (!inner)
					nine.widen(one, colour);
				double counts = (3 - Math.abs(dx)) * (3 - Math.abs(dy));
				wideSum += one * counts;
				wideCounts += counts;
				double weight = counts * (one + 0.05);
				for (int c = 0; c < 3; c++)
					wideTintSum[c] += colour[c] * weight;
				wideTintWeight += weight;
			}
		double shareKept = kept ? keptShare : nine.now;
		double[] tintKept = kept ? keptTint : nine.tintNow.clone();
		double age = age(keptAge, kept);
		if (age < 4) {
			nine.now = wideSum / wideCounts;
			for (int c = 0; c < 3; c++)
				nine.tintNow[c] = wideTintSum[c] / wideTintWeight;
		}
		return nine.steadied(shareKept, tintKept, age);
	}

	/**
	 * trace/steady_sun.comp as it is: the bounds widened by the outer ring of the 5 by 5 alone (the 3 by 3 is in them
	 * already), and the 5 by 5's sums made only for a young pixel, the one that reads them.
	 */
	private static double[] sunAsItIs(double[][] share, double[][][] tint, double[][] ahead, boolean kept, double keptShare, double keptAge, double[] keptTint) {
		Nine nine = nine(share, tint);
		double here = ahead[2][2];
		double shareKept = kept ? keptShare : nine.now;
		double[] tintKept = kept ? keptTint : nine.tintNow.clone();
		for (int dy = -2; dy <= 2; dy++)
			for (int dx = -2; dx <= 2; dx++) {
				boolean inner = Math.abs(dx) <= 1 && Math.abs(dy) <= 1;
				if (inner || !sameSurface(ahead[2 + dy][2 + dx], here))
					continue;
				nine.widen(share[2 + dy][2 + dx], tint[2 + dy][2 + dx]);
			}
		double age = age(keptAge, kept);
		if (age < 4) {
			double wideSum = 0, wideCounts = 0, wideTintWeight = 0;
			double[] wideTintSum = new double[3];
			for (int dy = -2; dy <= 2; dy++)
				for (int dx = -2; dx <= 2; dx++) {
					if (!sameSurface(ahead[2 + dy][2 + dx], here))
						continue;
					double one = share[2 + dy][2 + dx];
					double counts = (3 - Math.abs(dx)) * (3 - Math.abs(dy));
					wideSum += one * counts;
					wideCounts += counts;
					double weight = counts * (one + 0.05);
					for (int c = 0; c < 3; c++)
						wideTintSum[c] += tint[2 + dy][2 + dx][c] * weight;
					wideTintWeight += weight;
				}
			nine.now = wideSum / wideCounts;
			for (int c = 0; c < 3; c++)
				nine.tintNow[c] = wideTintSum[c] / wideTintWeight;
		}
		return nine.steadied(shareKept, tintKept, age);
	}

	/** This frame's nine answers round a pixel, as trace/denoise.frag sums them, and the bounds and settled bit from them. */
	private static final class Nine {
		double now, least = 1, most;
		double[] tintNow = new double[3], tintLeast = {1, 1, 1}, tintMost = new double[3];
		double unsettled;

		/** The bounds widened by one more answer. */
		void widen(double one, double[] colour) {
			least = Math.min(least, one);
			most = Math.max(most, one);
			for (int c = 0; c < 3; c++) {
				tintLeast[c] = Math.min(tintLeast[c], colour[c]);
				tintMost[c] = Math.max(tintMost[c], colour[c]);
			}
		}

		/** What the pass stores: what was kept held to the bounds, with this frame's answer mixed in by the pixel's age. */
		double[] steadied(double keptShare, double[] keptTint, double age) {
			double take = take(age, 0.12);
			double held = Math.clamp(keptShare, least, most);
			double[] out = {held + (now - held) * take, age, 0, 0, 0, unsettled};
			for (int c = 0; c < 3; c++) {
				double heldTint = Math.clamp(keptTint[c], tintLeast[c], tintMost[c]);
				out[2 + c] = heldTint + (tintNow[c] - heldTint) * take;
			}
			return out;
		}
	}

	private static Nine nine(double[][] share, double[][][] tint) {
		Nine nine = new Nine();
		double sum = 0, tintWeight = 0;
		double[] tintSum = new double[3];
		for (int dy = -1; dy <= 1; dy++)
			for (int dx = -1; dx <= 1; dx++) {
				double one = share[2 + dy][2 + dx];
				double counts = dx == 0 && dy == 0 ? 4 : dx == 0 || dy == 0 ? 2 : 1;
				sum += one * counts;
				nine.widen(one, tint[2 + dy][2 + dx]);
				double weight = counts * (one + 0.05);
				for (int c = 0; c < 3; c++)
					tintSum[c] += tint[2 + dy][2 + dx][c] * weight;
				tintWeight += weight;
			}
		nine.now = sum / 16;
		for (int c = 0; c < 3; c++)
			nine.tintNow[c] = tintSum[c] / tintWeight;
		boolean oneColour = true;
		for (int c = 0; c < 3; c++)
			oneColour &= nine.tintMost[c] - nine.tintLeast[c] < 0.5 / 15;
		nine.unsettled = nine.least == nine.most && (nine.most == 0 || nine.most == 1) && oneColour ? 0 : 1;
		return nine;
	}

	/** What glass made of the sun's light, from the tracer's answer, as trace/denoise.frag's tintOf has it. */
	private static double[] tintOf(double answer) {
		double taken = Math.floor(answer);
		return new double[] {1 - taken % 16 / 15, 1 - Math.floor(taken / 16) % 16 / 15, 1 - Math.floor(taken / 256) % 16 / 15};
	}

	/**
	 * The sun's steadying with its cost cut gives every pixel what it gave before, to the bit in this arithmetic: the
	 * bounds widened by the outer ring alone are the bounds widened by the whole 5 by 5 (whose inner 3 by 3 was in them
	 * already), the 5 by 5's sums are only ever read by a young pixel, and what was kept stands in for nothing kept as it
	 * did. Over patches of soft edges, glass, surfaces' edges and the sky, young pixels and old, kept and not.
	 */
	@Test
	void theSunsSteadyingWithItsCostCutGivesEveryPixelWhatItGaveBefore() {
		Random random = new Random(1014);
		for (int trial = 0; trial < 20000; trial++) {
			double[][] share = new double[5][5], ahead = new double[5][5];
			double[][][] tint = new double[5][5][];
			// a near surface and a far one, and the sky, round a middle that is always on the near one; now and then all
			// lit or all dark
			double near = 2 + random.nextDouble() * 40, far = near * (1.1 + random.nextDouble());
			int lighting = random.nextInt(4);
			for (int y = 0; y < 5; y++)
				for (int x = 0; x < 5; x++) {
					int what = random.nextInt(10);
					ahead[y][x] = what < 6 ? near + random.nextDouble() * 0.2 : what < 9 ? far : -1;
					// the answer as the tracer stores it: the colour glass gave the light, and half of how much arrives
					double arrives = lighting == 0 ? 1 : lighting == 1 ? 0 : random.nextInt(9) / 8.0;
					double answer = (random.nextInt(3) == 0 ? random.nextInt(4096) : 0) + arrives / 2;
					share[y][x] = (answer - Math.floor(answer)) * 2;
					tint[y][x] = tintOf(answer);
				}
			ahead[2][2] = near;
			boolean kept = random.nextBoolean();
			double keptShare = random.nextDouble(), keptAge = random.nextInt(8);
			double[] keptTint = {random.nextDouble(), random.nextDouble(), random.nextDouble()};
			double[] before = sunAsItWas(share, tint, ahead, kept, keptShare, keptAge, keptTint);
			double[] now = sunAsItIs(share, tint, ahead, kept, keptShare, keptAge, keptTint);
			assertTrue(Arrays.equals(before, now), "trial " + trial + ": " + Arrays.toString(before) + " against " + Arrays.toString(now));
		}
	}

	/**
	 * A gather at steadyGatherAt reads steadyTaps' four texels, clamped to the picture's edge as its reads are, wherever
	 * the place falls, even where the card works out where it reads to no more than a 256th of a texel; and the weights
	 * worked out from what it read, in steadyTaps' order, are steadyTaps' to the bit.
	 */
	@Test
	void aGatherReadsTheFourTexelsSteadyTapsReads() throws IOException {
		String library = shader("lib/steady.glsl");
		assertTrue(library.contains("return (floor(place * vec2(size) - 0.5) + 1.0) / vec2(size);"));
		assertTrue(library.contains("return gathered.wzxy;"));
		assertTrue(library.contains("taps.weight[i] = inside && steadySameSurface(there[i], aheadThen) ? share.x * share.y : 0.0;"));
		Random random = new Random(10);
		int width = 7, height = 5;
		double[][] ahead = new double[height][width];
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				ahead[y][x] = random.nextInt(3) == 0 ? -1 : 10 + random.nextInt(3) * 2;
		// (a gather's order: (0, 1), (1, 1), (1, 0), (0, 0))
		int[][] sides = {{0, 1}, {1, 1}, {1, 0}, {0, 0}};
		for (int trial = 0; trial < 20000; trial++) {
			// (now and then exactly on a texel's middle or its edge, and at the picture's sides)
			double placeX = random.nextInt(4) == 0 ? random.nextInt(2 * width + 1) / (2.0 * width) : random.nextDouble();
			double placeY = random.nextInt(4) == 0 ? random.nextInt(2 * height + 1) / (2.0 * height) : random.nextDouble();
			double aheadThen = 10 + random.nextInt(3) * 2 + random.nextDouble() * 0.5;
			// where the gather is given, and the four texels the card reads there: those round the place it is given, as a
			// reading blended would weigh them, the place worked out to a 256th of a texel and rounded either way
			double atX = (Math.floor(placeX * width - 0.5) + 1) / width, atY = (Math.floor(placeY * height - 0.5) + 1) / height;
			double rounding = (random.nextDouble() - 0.5) / 256;
			int baseX = (int) Math.floor(Math.round((atX * width - 0.5) * 256) / 256.0 + rounding);
			int baseY = (int) Math.floor(Math.round((atY * height - 0.5) * 256) / 256.0 + rounding);
			double[] gathered = new double[4];
			for (int i = 0; i < 4; i++)
				gathered[i] = ahead[Math.clamp(baseY + sides[i][1], 0, height - 1)][Math.clamp(baseX + sides[i][0], 0, width - 1)];
			// steadyGathered, then steadyGatherWeights
			double[] there = {gathered[3], gathered[2], gathered[0], gathered[1]};
			double texelX = placeX * width - 0.5, texelY = placeY * height - 0.5;
			int fromX = (int) Math.floor(texelX), fromY = (int) Math.floor(texelY);
			double alongX = texelX - fromX, alongY = texelY - fromY;
			double[] weights = new double[5];
			for (int i = 0; i < 4; i++) {
				int sideX = i & 1, sideY = i >> 1, x = fromX + sideX, y = fromY + sideY;
				double weight = (sideX == 1 ? alongX : 1 - alongX) * (sideY == 1 ? alongY : 1 - alongY);
				boolean inside = x >= 0 && y >= 0 && x < width && y < height;
				weights[i] = inside && sameSurface(there[i], aheadThen) ? weight : 0;
				weights[4] += weights[i];
			}
			assertEquals(fromX, baseX, "the gather's four, across");
			assertEquals(fromY, baseY, "and up");
			assertTrue(Arrays.equals(taps(ahead, placeX, placeY, aheadThen), weights), "trial " + trial);
		}
	}

	/** trace/bounce.comp with STEADY: what it gathers and holds what was kept to, as the shader has it. */
	private static double[] heldTo(double[] answers, double kept) {
		double sum = 0, squares = 0;
		for (double answer : answers) {
			sum += Math.min(answer, 1.5);
			squares += Math.min(answer, 1.5) * Math.min(answer, 1.5);
		}
		int count = answers.length;
		double now = count > 0 ? sum / count : 0;
		if (count >= 4) {
			double spread = Math.sqrt(Math.max(squares / count - now * now, 0));
			kept = Math.clamp(kept, now - 1.5 * spread, now + 1.5 * spread);
		}
		return new double[] {now, kept};
	}

	/**
	 * The bounced light on the shared steadying (item 10b, trace/bounce.comp with STEADY) gathers this frame's light as
	 * trace/bounce.frag does, and keeps what it kept as the shared steadying keeps it: found through the motion matrices
	 * and read only on the same surface (so no glow is left behind an edge that moved), the pixel's age in alpha, at least
	 * trace/bounce.frag's 0.07 of this frame's light, and what was kept held to this frame's mean and one and a half times
	 * its spread where four answers or more give one. A glow that has gone is let go of in a frame or two, where
	 * trace/bounce.frag faded it at 0.07 a frame.
	 */
	@Test
	void theBouncedLightOnTheSharedSteadyingKeepsNothingBehindAnEdgeAndLetsGoOfLightThatHasGone() throws IOException {
		String steady = shader("trace/bounce.comp");
		assertTrue(steady.contains("#ifdef STEADY\n#include \"lib/steady.glsl\"\n#endif"));
		assertTrue(steady.contains("const float TAKE = 0.07;") && shader("trace/bounce.frag").contains("mix(kept.rgb, now, 0.07)"));
		assertTrue(steady.contains("if ((uCull.w & 2) != 0 && steadyPlace(screen, depth, place, aheadThen)) {"));
		assertTrue(steady.contains("SteadyTaps taps = steadyTaps(uLastAhead, place, aheadThen);"));
		assertTrue(steady.contains("squares += min(one.rgb, vec3(1.5)) * min(one.rgb, vec3(1.5));"));
		assertTrue(steady.contains("else if (count >= 4.0) {\n\t\tvec3 spread = sqrt(max(squares / count - now * now, vec3(0.0)));\n"
			+ "\t\tkeptLight = clamp(keptLight, now - 1.5 * spread, now + 1.5 * spread);"));
		assertTrue(steady.contains("if (kept && count == 0.0 && unasked > 0.0)\n\t\tnow = keptLight;"), "where none round about was asked, what was kept stands");
		assertTrue(steady.contains("imageStore(uLight, pixel, vec4(mix(keptLight, now, steadyTake(age, TAKE)), age));"), "the age in alpha");
		// a glow that has gone: five answers round the pixel find nothing much now, and what was kept, bright, is held to
		// what they allow at once
		double[] gone = heldTo(new double[] {0.02, 0.05, 0.0, 0.03, 0.01}, 0.9);
		assertTrue(gone[1] < 0.1, "held down to " + gone[1]);
		// a soft glow standing still, its answers a grain about what was kept: what was kept stands
		double[] standing = heldTo(new double[] {0.2, 0.6, 0.35, 0.5, 0.15, 0.45}, 0.38);
		assertEquals(0.38, standing[1], 1e-12);
		// with fewer than four answers the spread says little: nothing is held
		assertEquals(0.9, heldTo(new double[] {0.02, 0.05, 0.0}, 0.9)[1], 1e-12);
		// and a speck is held down before it is counted, as trace/bounce.frag holds it
		assertEquals(1.5, heldTo(new double[] {9, 9, 9, 9}, 2)[0], 1e-12);
	}

	/**
	 * trace/lamps.comp with STEADY: what was kept for one pixel, from the four texels round last frame's place, each with
	 * its weight from steadyTaps (nothing on another surface) and its share, alpha and age as the pictures hold them: the
	 * share as reading blended reads it, taken back out by its alpha, and the age weighed by how far lamps lit each texel.
	 * {share, alpha, age}; the share and age are NaN where nothing is kept (less than a quarter's alpha, or no weight).
	 */
	private static double[] keptLamps(double[] weights, double[] shares, double[] alphas, double[] ages) {
		double total = 0, share = 0, alpha = 0, age = 0, ageWeight = 0;
		for (int i = 0; i < 4; i++) {
			total += weights[i];
			share += shares[i] * alphas[i] * weights[i];
			alpha += alphas[i] * weights[i];
			age += ages[i] * weights[i] * alphas[i];
			ageWeight += weights[i] * alphas[i];
		}
		if (total <= 1.0e-3 || !(alpha / total > 0.25))
			return new double[] {Double.NaN, alpha / Math.max(total, 1.0e-12), Double.NaN};
		return new double[] {share / alpha, alpha / total, age / ageWeight};
	}

	/** The age as the lamps' age picture holds it: eight bits, in thirds of a frame, rounded. */
	private static double storedAge(double age) {
		return Math.floor(age * 3 + 0.5) / 3;
	}

	/**
	 * The lamps on the shared steadying (item 10c, trace/lamps.comp with STEADY): this frame's share and bounds are worked
	 * out as before (the bounds from the 5 by 5, LMP18's lesson, kept), and what was kept is read through lib/steady.glsl:
	 * the motion matrices alone, the four texels on the same surface, the pixel's age in a picture of its own, and 1 / age
	 * of this frame's share, never less than the old 0.15. At a pillar's edge in motion, the lit floor no longer takes a
	 * share of the pillar's shadowed face; a pixel newly lit shows its share at once.
	 */
	@Test
	void theLampsOnTheSharedSteadyingKeepOnlyTheirOwnSurfaceAndCountTheirAge() throws IOException {
		String lamps = shader("trace/lamps.comp");
		String steady = lamps.substring(lamps.indexOf("#ifdef STEADY\n// As below, on the shared steadying"));
		steady = steady.substring(0, steady.indexOf("#else"));
		// what this frame gives and the bounds, as the old keeping has them (the old keeping is in the #else)
		String old = withoutSteady(withoutRaw(lamps));
		for (String line : List.of("vec3 toPicture = tileFull * 1.7 * clamp(weight * 4.0, 0.0, 1.0);", "vec3 all = blockAll * toPicture + addedAll;",
			"vec3 share = lampShare(blockNow * toPicture + addedNow, all), lowest = lampShare(blockLeast * toPicture + addedLeast, all),",
			"highest = lampShare(blockMost * toPicture + addedMost, all);", "vec3 steady = clamp(kept.rgb / kept.a, lowest, highest);",
			"if (!(kept.a > 0.25) || !(kept.r >= 0.0 && kept.g >= 0.0 && kept.b >= 0.0))"))
			assertTrue(steady.contains(line) && old.contains(line), line);
		assertTrue(old.contains("sameSurfaceBounds(centre, ahead, facing, allReach, someReach);"), "the bounds from the 5 by 5 stand (LMP18)");
		// what was kept, through the library, and only where this pass ran last frame
		assertTrue(steady.contains("if (uLamps.w < 0.5 || !steadyPlaceAt(position, place, aheadThen))"));
		assertTrue(steady.contains("SteadyTaps taps = steadyTaps(uLastAhead, place, aheadThen);"));
		assertTrue(steady.contains("keptAge += float(texelFetch(uKeptAge, taps.at[i], 0).r) / 3.0 * taps.weight[i] * one.a;"));
		assertTrue(steady.contains("steadiedAge = steadyAge(keptAge / max(ageWeight, 1.0e-6), true);"));
		assertTrue(steady.contains("return vec4(mix(steady, share, steadyTake(steadiedAge, TAKE)), 1.0);"));
		assertFalse(steady.contains("uReflection") || steady.contains("textureLod"), "no blended reading, nor the reflections' matrices");
		assertTrue(lamps.contains("imageStore(uSteadyAge, pixel, uvec4(uint(steadiedAge * 3.0 + 0.5)));"));
		assertTrue(lamps.contains("const float TAKE = 0.15;"));

		// A pillar's edge in motion: last frame's place falls between two texels of the lit floor (share 0.8, long
		// steadied) and two of the pillar's face beside it (share 0.1, a nearer surface). Read blended, the floor took half
		// of the face's darkness; on the shared steadying the face's texels have no say.
		double[][] ahead = {{12, 4}, {12, 4}};
		double[] weights = taps(ahead, 1.0 / 2, 1.0 / 2, 12.2);
		assertEquals(0, weights[1]);
		assertEquals(0, weights[3]);
		double[] kept = keptLamps(weights, new double[] {0.8, 0.1, 0.8, 0.1}, new double[] {1, 1, 1, 1}, new double[] {64, 64, 64, 64});
		assertEquals(0.8, kept[0], 1e-12, "the floor's own share, where reading blended took (0.8 + 0.1) / 2");
		assertEquals(64, kept[2], 1e-12);
		assertEquals(0.15, take(age(kept[2], true), 0.15), "long steadied: the old rate");

		// A texel no lamp lit (alpha 0, its age any old number) has no say in the share nor the age.
		double[] edge = keptLamps(new double[] {0.25, 0.25, 0.25, 0.25}, new double[] {0.6, 0, 0.6, 0}, new double[] {1, 0, 1, 0}, new double[] {10, 255, 10, 3});
		assertEquals(0.6, edge[0], 1e-12);
		assertEquals(10, edge[2], 1e-12);
		// Mostly unlit last frame: nothing kept, so a pixel newly lit takes all of this frame's share
		double[] newly = keptLamps(new double[] {0.25, 0.25, 0.25, 0.25}, new double[] {0.6, 0, 0, 0}, new double[] {1, 0, 0, 0}, new double[] {10, 0, 0, 0});
		assertTrue(Double.isNaN(newly[0]), "not kept below a quarter's alpha");
		assertEquals(1, take(age(0, false), 0.15));
		// and newly out from behind the pillar: none of the four on this surface, nothing kept
		assertEquals(0, taps(new double[][] {{4, 4}, {4, 4}}, 0.5, 0.5, 12.2)[4]);

		// The age, kept in eight bits, still counts each frame and reaches the most it counts: from nothing, a pixel takes
		// 1, 1/2, 1/3 ... of each frame's share, as the shared steadying has it, and then the old rate.
		double age = age(0, false);
		for (int frame = 2; frame <= 80; frame++) {
			double next = storedAge(age(storedAge(age), true));
			assertEquals(Math.min(frame, 64), next, 1e-12, "frame " + frame);
			age = next;
		}
		assertEquals(64, age, 1e-12);
		assertTrue(64 * 3 <= 255, "the most it counts fits in eight bits");
		assertEquals(0.15, take(age, 0.15));
	}

	// ---- with the switches off

	/** A shader file as it was before batch 14 (the test resources' steadying-golden, taken before any of it was changed). */
	private static String golden(String path) throws IOException {
		try (InputStream in = new GZIPInputStream(Files.newInputStream(GOLDEN.resolve(path.replace('/', '-') + ".gz")))) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
		}
	}

	/**
	 * With the shared steadying off (the setting Denoiser's default), the sun's shadow and the bounced light are
	 * steadied by the passes they were steadied by before it, built from their files with no defines, and those files are
	 * as they were before batch 14 to the character; the lamps' shadows by trace/lamps.comp built with no defines, whose
	 * lines without STEADY (all the driver compiles of it then) are the file as it was before item 10c to the character;
	 * nothing of the shared steadying, or of the bounced light gathered by groups, is built.
	 */
	@Test
	void withTheSwitchesOffThePassesAreBuiltFromTheFilesAsTheyWereBefore() throws Exception {
		assertFalse(SharedSteadying.on(), "off until the setting Denoiser says Shared, or -Daetheris.sharedSteadying=true");
		// (and without RAW: what is built while ray reconstruction denoises, never with the switches off)
		assertEquals(golden("trace/lamps.comp"), withoutSteady(withoutRaw(shader("trace/lamps.comp"))), "trace/lamps.comp without STEADY or RAW is as it was before item 10c");
		assertFalse(FrameRays.BOUNCE_TILE);
		for (String file : List.of("trace/denoise.frag", "trace/bounce.frag"))
			assertEquals(golden(file), withoutRaw(shader(file)), file + " without RAW is as it was before batch 14");
		List<ProgramDesc> programs = new ArrayList<>();
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createProgram"))
				programs.add((ProgramDesc) arguments[0]);
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, GlslCompiling.FILES);
		// (the rays' passes are made with the first tracer)
		renderer.setSunTracer(com.comedymonkey.aetheris.testing.IdleTracer.make());
		renderer.close();
		streamer.close();
		Map<String, String> built = new HashMap<>();
		for (ProgramDesc program : programs) {
			assertFalse(program.label().contains("steady") || program.label().contains("by groups") || program.label().contains("raw"),
				program.label() + " is built with the switches off");
			if (program.sources().containsKey(ShaderStage.FRAGMENT))
				built.put(program.label(), program.sources().get(ShaderStage.FRAGMENT));
			else if (program.sources().containsKey(ShaderStage.COMPUTE))
				built.put(program.label(), program.sources().get(ShaderStage.COMPUTE));
		}
		String lamps = GlslPreprocessor.process("trace/lamps.comp", GlslCompiling.FILES, Map.of()).source();
		assertEquals(lamps, built.get("trace/lamps"), "built with no defines");
		assertFalse(lamps.contains("#define STEADY"));
		assertEquals(GlslPreprocessor.process("trace/denoise.frag", GlslCompiling.FILES, Map.of()).source(), built.get("trace/denoise"));
		assertEquals(GlslPreprocessor.process("trace/bounce.frag", GlslCompiling.FILES, Map.of()).source(), built.get("trace/bounce"));
	}
}
