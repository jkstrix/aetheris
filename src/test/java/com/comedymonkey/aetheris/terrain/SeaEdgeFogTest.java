package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.render.FarMesher;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The sea fading into fog where the drawing of it stops (TerrainRenderer.SEA_EDGE_FOG): the sky as sky/sky.frag colours
 * it from under water, its switch, and the sky's text with the switch off, which is the text from before it to the
 * character. (Far terrain's part, the sea given to empty columns, is held by far.render.FarMesherTest.)
 */
class SeaEdgeFogTest {
	private static final Path MAIN = Path.of(System.getProperty("aetheris.mainSources"));
	private static final Path GOLDEN = MAIN.getParent().getParent().resolve("test/resources/com/comedymonkey/aetheris/terrain/sea-edge-golden");

	@BeforeAll
	static void compilerReady() {
		GlslCompiling.ready();
	}

	@Test
	void everySkyPassCompilesWithTheSwitchOnAndOff() {
		for (Map<String, String> pass : List.of(Map.<String, String>of(), Map.of("SKY_SKIPS", ""), Map.of("SKY_FILL", "")))
			for (boolean on : new boolean[] {false, true}) {
				Map<String, String> defines = TerrainRenderer.skyDefines(pass, on);
				compiles("sky/sky.frag", defines);
				compiles("sky/sky.frag", TerrainRenderer.withSceneFloat(defines));
				compiles("sky/sky.frag", TerrainRenderer.withSceneLight(defines));
			}
	}

	@Test
	void withTheSwitchOffTheSkysTextIsWhatItWasBefore() throws IOException {
		String now = Files.readString(GlslCompiling.ROOT.resolve("sky/sky.frag")).replace("\r\n", "\n");
		String before = Files.readString(GOLDEN.resolve("sky-sky.frag.txt")).replace("\r\n", "\n");
		assertFalse(before.contains("SEA_EDGE_FOG"), "the text kept from before knows nothing of the switch");
		assertTrue(now.contains("#ifdef SEA_EDGE_FOG"));
		// (the End's atmosphere's parts taken out as well, whose text EndAtmosphereTest holds)
		assertEquals(before, withoutSeaEdgeFog(withoutTheEnd(now)));
		// and the renderer builds no sky without asking the switch: every sky pass goes through skyDefines (the End's
		// variants as well, within EndAtmosphere.defines)
		String renderer = Files.readString(MAIN.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java")),
			cover = Files.readString(MAIN.resolve("com/comedymonkey/aetheris/terrain/SkyCover.java"));
		for (String java : List.of(renderer, cover)) {
			int built = count(java, Pattern.quote("process(\"sky/sky.frag\", shaders, ")), asked = count(java, Pattern.quote("process(\"sky/sky.frag\", shaders, ")
				+ "(?:EndAtmosphere\\.defines\\()?(?:withScene\\(|TerrainRenderer\\.withScene\\()?(?:TerrainRenderer\\.)?skyDefines\\(");
			assertTrue(built > 0);
			assertEquals(built, asked);
		}
		assertEquals(4, count(renderer, Pattern.quote("process(\"sky/sky.frag\", shaders, ")));
		assertEquals(4, count(cover, Pattern.quote("process(\"sky/sky.frag\", shaders, ")));
	}

	@Test
	void theSwitchIsOnByDefaultAndAddsOneDefine() throws IOException {
		assertTrue(TerrainRenderer.SEA_EDGE_FOG, "on unless -Daetheris.seaEdgeFog=false");
		assertTrue(FarMesher.SEA_ACROSS_HOLES, "the same switch, on");
		String renderer = Files.readString(MAIN.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java")),
			mesher = Files.readString(MAIN.resolve("com/comedymonkey/aetheris/far/render/FarMesher.java"));
		assertTrue(renderer.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.seaEdgeFog\", \"true\"))"));
		assertTrue(mesher.contains("Boolean.parseBoolean(System.getProperty(\"aetheris.seaEdgeFog\", \"true\"))"));
		Map<String, String> fill = Map.of("SKY_FILL", "");
		assertEquals(fill, TerrainRenderer.skyDefines(fill, false));
		assertEquals(Map.of("SKY_FILL", "", "SEA_EDGE_FOG", ""), TerrainRenderer.skyDefines(fill, true));
		assertEquals(Map.of("SEA_EDGE_FOG", ""), TerrainRenderer.skyDefines(Map.of()));
	}

	/** The sky's sums are the water's own (lib/look.glsl) and the surface's from below (terrain/forward.frag), as this test mirrors them. */
	@Test
	void theSkysSumsAreTheWatersAndTheSurfacesFromBelow() throws IOException {
		String sky = spaced("sky/sky.frag"), forward = spaced("terrain/forward.frag"), look = spaced("lib/look.glsl");
		// the window and the colour beyond it, as the surface from below has them
		assertTrue(forward.contains("float bent = 1.0 - 1.33 * 1.33 * (1.0 - dot(sight, -normal) * dot(sight, -normal)); float window = smoothstep(0.0, 0.16, bent); vec3 below = lookWaterBody(uLook.z + 9.0) * 1.15;"));
		assertTrue(forward.contains("float dark = 1.0 - smoothstep(LOOK_WATER_NIGHT, 0.30, lookWaterLight());"));
		assertTrue(forward.contains("fragColor = vec4(lookWater(skin, vPosition) + screenGrain(), 1.0 - mix(0.86, 0.0, dark) * window);"));
		assertTrue(sky.contains("float bent = 1.0 - 1.33 * 1.33 * (1.0 - direction.y * direction.y); float window = direction.y > 0.0 ? smoothstep(0.0, 0.16, bent) : 0.0;"
			+ " float dark = 1.0 - smoothstep(LOOK_WATER_NIGHT, 0.30, lookWaterLight());"));
		assertTrue(sky.contains("vec3 water = lookWater(lookWaterBody(uLook.z + 9.0) * 1.15, direction * 400.0); colour = mix(water, colour, window * (1.0 - dark));"));
		// only under water, and after the sky's colour and before the grain and the outputs
		assertTrue(sky.contains("#ifdef SEA_EDGE_FOG"));
		assertTrue(sky.indexOf("if (lookSubmerged()) {") > sky.lastIndexOf("vec3 colour = lookNightSky("));
		assertTrue(sky.indexOf("if (lookSubmerged()) {") < sky.indexOf("float grain = fract("));
		// the water's sums, as mirrored here
		assertTrue(look.contains("float there = uLook.z - position.y; float wet = there >= 0.0 ? away : away * clamp(uLook.z / max(position.y, 1.0e-3), 0.0, 1.0);"));
		assertTrue(look.contains("colour *= exp(-max(there, 0.0) * vec3(0.050, 0.013, 0.006)); vec3 kept = exp(-wet * vec3(0.060, 0.021, 0.0115));"));
		assertTrue(look.contains("vec3 body = lookWaterBody(max(uLook.z - position.y * 0.5 * wet / max(away, 1.0e-3), 0.0)); return colour * kept + body * (1.0 - kept);"));
		assertTrue(look.contains("vec3 body = mix(mix(shallow, vec3(0.04, 0.25, 0.60), smoothstep(0.0, 14.0, depth)), vec3(0.06, 0.06, 0.33), smoothstep(12.0, 46.0, depth));"
			+ " return body * lookWaterLight() * exp(-depth * 0.022);"));
		assertTrue(look.contains("vec3 shallow = mix(vec3(0.10, 0.60, 0.64), vec3(0.42, 0.66, 0.80), uLook.w);"));
		assertTrue(look.contains("const float LOOK_WATER_NIGHT = 0.07;"));
	}

	@Test
	void fromUnderWaterTheEndOfTheWorldIsTheWatersOwnFog() {
		double[] sky = {0.55, 0.70, 0.95};
		double depth = 6, day = 0.9, night = Water.NIGHT;
		// looking level or down nothing of the sky is left (four hundred blocks of water let next to nothing through):
		// what is there is the water's own light, the same whatever the sky behind
		for (double down : new double[] {0, -0.05, -0.3, -1}) {
			double[] a = Water.seen(sky, direction(down), depth, day, 0), b = Water.seen(new double[] {0, 0, 0}, direction(down), depth, day, 0);
			for (int i = 0; i < 3; i++)
				assertEquals(a[i], b[i], 0.003, "looking " + down);
		}
		// looking level, that light is the water's at the eye's depth
		double[] level = Water.seen(sky, direction(0), depth, day, 0), body = Water.body(depth, day, 0);
		for (int i = 0; i < 3; i++)
			assertEquals(body[i], level[i], 0.01);
		// darker looking down than level: the light comes from deeper water
		assertTrue(luma(Water.seen(sky, direction(-0.5), depth, day, 0)) < luma(level));
		// straight up by day, in the window on the sky, the sky is left as it was: terrain/forward.frag lays the surface over it
		double[] up = Water.seen(sky, direction(1), depth, day, 0);
		for (int i = 0; i < 3; i++)
			assertEquals(sky[i], up[i], 1.0e-12);
		// looking up beyond the window the sky is what the surface from below is there: the deeper water's colour mirrored,
		// seen through the water up to the surface, exactly as terrain/forward.frag draws a flat surface at that place
		double rise = 0.4;
		double[] beyond = Water.seen(sky, direction(rise), depth, day, 0);
		double[] at = direction(rise);
		double toSurface = depth / rise;
		double[] surface = Water.lookWater(Water.below(depth, day, 0), new double[] {at[0] * toSurface, at[1] * toSurface, at[2] * toSurface}, depth, day, 0);
		assertEquals(0.0, Water.window(rise));
		for (int i = 0; i < 3; i++)
			assertEquals(surface[i], beyond[i], 1.0e-9);
		// by night the window is shut, as terrain/forward.frag shuts it: no hole on the sky even straight up
		double[] dark = Water.seen(sky, direction(1), depth, night, 0), darkBelow = Water.seen(new double[] {1, 1, 1}, direction(1), depth, night, 0);
		for (int i = 0; i < 3; i++)
			assertEquals(dark[i], darkBelow[i], 1.0e-12);
		// and nothing jumps at the horizon
		double[] above = Water.seen(sky, direction(1.0e-4), depth, day, 0), under = Water.seen(sky, direction(-1.0e-4), depth, day, 0);
		for (int i = 0; i < 3; i++)
			assertEquals(above[i], under[i], 0.002);
		// nor round the window's edge: a fine walk up from level to straight up changes by little each step
		double[] last = Water.seen(sky, direction(0), depth, day, 0);
		for (int step = 1; step <= 2000; step++) {
			double[] next = Water.seen(sky, direction(step / 2000.0), depth, day, 0);
			for (int i = 0; i < 3; i++)
				assertTrue(Math.abs(next[i] - last[i]) < 0.02, "at a rise of " + step / 2000.0);
			last = next;
		}
	}

	private static double luma(double[] colour) {
		return 0.2126 * colour[0] + 0.7152 * colour[1] + 0.0722 * colour[2];
	}

	/** A unit direction rising by {@code rise} (its y), heading east. */
	private static double[] direction(double rise) {
		double y = Math.max(-1, Math.min(1, rise)), across = Math.sqrt(Math.max(0, 1 - y * y));
		return new double[] {across, y, 0};
	}

	/** The sums of sky/sky.frag's SEA_EDGE_FOG part and of lib/look.glsl's water, mirrored in Java. */
	private static final class Water {
		static final double NIGHT = 0.07;

		static double smoothstep(double a, double b, double x) {
			double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
			return t * t * (3 - 2 * t);
		}

		static double mix(double a, double b, double t) {
			return a + (b - a) * t;
		}

		/** lookWaterBody, with lookWaterLight's answer given ({@code light}) and the surface covered or not ({@code covered}, 0 or 1). */
		static double[] body(double depth, double light, double covered) {
			double[] shallow = {mix(0.10, 0.42, covered), mix(0.60, 0.66, covered), mix(0.64, 0.80, covered)};
			double[] deep = {0.04, 0.25, 0.60}, deepest = {0.06, 0.06, 0.33};
			double[] out = new double[3];
			for (int i = 0; i < 3; i++)
				out[i] = mix(mix(shallow[i], deep[i], smoothstep(0, 14, depth)), deepest[i], smoothstep(12, 46, depth)) * light * Math.exp(-depth * 0.022);
			return out;
		}

		/** lookWater, the camera {@code eye} blocks under the surface. */
		static double[] lookWater(double[] colour, double[] position, double eye, double light, double covered) {
			double away = Math.sqrt(position[0] * position[0] + position[1] * position[1] + position[2] * position[2]);
			double there = eye - position[1];
			double wet = there >= 0 ? away : away * Math.max(0, Math.min(1, eye / Math.max(position[1], 1.0e-3)));
			double[] taken = {0.050, 0.013, 0.006}, keep = {0.060, 0.021, 0.0115};
			double[] body = body(Math.max(eye - position[1] * 0.5 * wet / Math.max(away, 1.0e-3), 0), light, covered);
			double[] out = new double[3];
			for (int i = 0; i < 3; i++) {
				double c = colour[i] * Math.exp(-Math.max(there, 0) * taken[i]), kept = Math.exp(-wet * keep[i]);
				out[i] = c * kept + body[i] * (1 - kept);
			}
			return out;
		}

		/** The colour of the surface from below beyond the window (terrain/forward.frag's below). */
		static double[] below(double eye, double light, double covered) {
			double[] b = body(eye + 9, light, covered);
			return new double[] {b[0] * 1.15, b[1] * 1.15, b[2] * 1.15};
		}

		static double window(double rise) {
			double bent = 1 - 1.33 * 1.33 * (1 - rise * rise);
			return rise > 0 ? smoothstep(0, 0.16, bent) : 0;
		}

		/** The sky as sky/sky.frag shows it from under water, the camera {@code eye} blocks down. */
		static double[] seen(double[] sky, double[] direction, double eye, double light, double covered) {
			double dark = 1 - smoothstep(NIGHT, 0.30, light);
			double[] water = lookWater(below(eye, light, covered), new double[] {direction[0] * 400, direction[1] * 400, direction[2] * 400}, eye, light, covered);
			double share = window(direction[1]) * (1 - dark);
			return new double[] {mix(water[0], sky[0], share), mix(water[1], sky[1], share), mix(water[2], sky[2], share)};
		}
	}

	/**
	 * The text with every part of the End's atmosphere's taken out ({@code #ifdef END_...}, what it holds and the directives,
	 * what stands in its {@code #else} kept), as the shader is built anywhere but in the End's variants.
	 */
	private static String withoutTheEnd(String text) {
		List<String> kept = new ArrayList<>();
		java.util.Deque<boolean[]> open = new java.util.ArrayDeque<>();
		for (String line : text.split("\n", -1)) {
			String bare = line.trim();
			boolean keeping = open.stream().allMatch(frame -> frame[1]);
			if (bare.matches("#ifdef END_[A-Z_]+")) {
				open.push(new boolean[] {true, false});
				continue;
			}
			if (bare.startsWith("#if")) {
				open.push(new boolean[] {false, true});
			} else if (bare.startsWith("#else") && !open.isEmpty() && open.peek()[0]) {
				open.peek()[1] = true;
				continue;
			} else if (bare.startsWith("#endif") && !open.isEmpty() && open.pop()[0]) {
				continue;
			}
			if (keeping)
				kept.add(line);
		}
		return String.join("\n", kept);
	}

	/** The text with every {@code #ifdef SEA_EDGE_FOG} part taken out, with what is nested in it. */
	private static String withoutSeaEdgeFog(String text) {
		List<String> kept = new ArrayList<>();
		int depth = 0;
		boolean inside = false;
		for (String line : text.split("\n", -1)) {
			String bare = line.trim();
			if (!inside && bare.equals("#ifdef SEA_EDGE_FOG")) {
				inside = true;
				depth = 1;
				continue;
			}
			if (inside) {
				if (bare.startsWith("#if"))
					depth++;
				else if (bare.startsWith("#endif") && --depth == 0)
					inside = false;
				continue;
			}
			kept.add(line);
		}
		assertFalse(inside, "every SEA_EDGE_FOG part is closed");
		return String.join("\n", kept);
	}

	private static int count(String text, String pattern) {
		var matcher = Pattern.compile(pattern).matcher(text);
		int count = 0;
		while (matcher.find())
			count++;
		return count;
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
