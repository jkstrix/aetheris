package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The numbers every pixel of a frame worked out alike, worked out once (review SH6): the lightmap's two fixed places by
 * the full-screen triangle, on the card, by the very sums the pixels did; the rest on the CPU (FrameTerms,
 * SkyModel.throughAir) by the sums the shaders did, held here against those sums as the shaders had them, written out
 * again in double. The CPU's numbers may differ from a pixel's in their last bit or two (the card's exp, pow, sin and the
 * rest are approximations), which is what the tolerances allow.
 */
class FrameTermsTest {
	private static final float[] AIR = {0.0487f + 0.025f, 0.1134f + 0.025f, 0.2780f + 0.025f};

	@Test
	void theLightingPassesHaveTheLightmapsTwoFixedPlacesFromTheFullScreenTriangleBuiltWithTheirUnit() throws IOException {
		GlslCompiling.ready();
		compiles("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE);
		compiles("lib/fullscreen.vert", Map.of());
		String triangle = spaced("lib/fullscreen.vert"), lighting = spaced("lib/lighting.glsl");
		// the same sums, on the same card, as the pixels did (toLinear is that power)
		assertTrue(lighting.contains("vec3 toLinear(vec3 c) { return pow(c, vec3(2.2)); }"));
		assertTrue(triangle.contains("vLightmapNone = pow(lightmapColor(uLightmap, vec2(0.0)).rgb, vec3(2.2));"));
		assertTrue(triangle.contains("vLightmapFull = pow(lightmapColor(uLightmap, vec2(240.0, 0.0)).rgb, vec3(2.2));"));
		assertTrue(lighting.contains("vec3 lightmapNone() { return toLinear(lightmapColor(uLightmap, vec2(0.0)).rgb); }"), "and without the triangle, as it was");
		assertTrue(lighting.contains("vec3 lightmapFull() { return toLinear(lightmapColor(uLightmap, vec2(240.0, 0.0)).rgb); }"));
		assertFalse(lighting.contains("lightmapColor(uLightmap, vec2(0.0)).rgb) - "), "no pixel reads the corner itself");
		// the two passes that read them say so and read the lightmap at the unit the triangle is built with; every program
		// made of them is made with the triangle built so
		assertEquals("5", TerrainRenderer.LIGHTING_TRIANGLE.get("LIGHTMAP_ENDS"));
		for (String pass : new String[] {"terrain/resolve.frag", "foreign/light.frag"}) {
			String source = spaced(pass);
			assertTrue(source.contains("#define LIGHTMAP_ENDS 5 #include \"lib/lighting.glsl\""), pass);
			assertTrue(source.contains("layout(binding = 5) uniform sampler2D uLightmap;"), pass);
		}
		for (String file : new String[] {"TerrainRenderer.java", "PostChain.java"}) {
			String java = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain/" + file)).replaceAll("\\s+", " ");
			int builds = count(java, "GlslPreprocessor.process(\"terrain/resolve.frag\"") + count(java, "GlslPreprocessor.process(\"foreign/light.frag\"");
			assertTrue(builds > 0, file);
			// (their Nether variants with it as well, and the Nether's frame block: NetherAtmosphere; and their End variants,
			// with the End's: EndAtmosphere)
			String unit = (file.startsWith("Post") ? "TerrainRenderer." : "") + "LIGHTING_TRIANGLE";
			assertEquals(builds, count(java, "GlslPreprocessor.process(\"lib/fullscreen.vert\", shaders, " + unit + ")")
				+ count(java, "GlslPreprocessor.process(\"lib/fullscreen.vert\", shaders, NetherAtmosphere.defines(" + unit + "))")
				+ count(java, "GlslPreprocessor.process(\"lib/fullscreen.vert\", shaders, EndAtmosphere.defines(" + unit + "))"),
				file + ": every program of the two passes has the triangle built with their unit");
		}
		// the blended pass, drawn with its own vertex shader, works them out as it did
		assertFalse(spaced("terrain/forward.frag").contains("LIGHTMAP_ENDS"));
	}

	@Test
	void theLooksMeasuresAreTheSumsLookGlslHad() throws IOException {
		String look = spaced("lib/look.glsl");
		for (String member : new String[] {"float lookDay() { return uLookTerms.x; }", "float lookDark() { return uLookTerms.y; }",
			"float lookTwilight() { return uLookTerms.z; }", "float lookSky() { return uLookTerms.w; }"})
			assertTrue(look.contains(member), member);
		float[] terms = new float[4];
		Random random = new Random(6);
		for (int i = 0; i < 20_000; i++) {
			float sunY = (float) (random.nextDouble() * 2 - 1);
			float r = i % 7 == 0 ? 0 : random.nextFloat() * 3, g = i % 7 == 0 ? 0 : random.nextFloat() * 3, b = i % 7 == 0 ? 0 : random.nextFloat() * 3;
			FrameTerms.look(sunY, r, g, b, terms);
			double sky = Math.max(r, Math.max(g, b)) > 0 ? 1 : 0;
			assertEquals(smoothstep(-0.05, 0.12, sunY) * sky, terms[0], 1.0e-6);
			assertEquals((1 - smoothstep(-0.12, 0.05, sunY)) * sky, terms[1], 1.0e-6);
			assertEquals(smoothstep(-0.14, -0.02, sunY) * (1 - smoothstep(0.12, 0.38, sunY)) * sky, terms[2], 1.0e-6);
			assertEquals(sky, terms[3]);
			// (nought where the shader's was: those decide whether whole sums are worked out)
			if (sunY <= -0.05 || sky == 0)
				assertEquals(0, terms[0]);
			if (sunY >= 0.05 || sky == 0)
				assertEquals(0, terms[1]);
			if (sunY <= -0.14 || sunY >= 0.38 || sky == 0)
				assertEquals(0, terms[2]);
		}
	}

	@Test
	void theSunAndMoonThroughTheAirAreTheSumsTheSkyAndTheCloudsHad() throws IOException {
		assertTrue(spaced("lib/sky.glsl").contains("vec3 sunColour = uSunThroughAir.rgb;"));
		assertTrue(spaced("lib/sky.glsl").contains("vec3 through = uMoonThroughAir.rgb;"));
		String clouds = spaced("sky/clouds.frag");
		assertTrue(clouds.contains("vec3 light = sunAndMoon * (brightness * shaded + forwards) + uSkyOverhead.rgb * 1.2;"));
		assertFalse(Files.readString(GlslCompiling.ROOT.resolve("sky/clouds.frag")).replaceAll("//[^\n]*", "").contains("skyAirmass("),
			"the clouds work out nothing of the air at a pixel (but in what they say it was)");
		float[] air = new float[9];
		for (int i = 0; i <= 2000; i++) {
			float sunY = -1 + i / 1000f, look = (i % 5) / 4f;
			SkyModel.throughAir(sunY, look, air);
			double sunMass = airmass(sunY), moonMass = airmass(-sunY);
			double[] ozone = {0.010, 0.045, 0.003}, tint = {0.6, 0.7, 1.0};
			for (int c = 0; c < 3; c++) {
				assertEquals(Math.exp(-AIR[c] * sunMass), air[c], 1.0e-6 * Math.max(1, air[c]), "the sun's disc");
				assertEquals(Math.exp(-AIR[c] * moonMass * 0.5), air[3 + c], 1.0e-6, "the moon's face");
				double sunlight = Math.exp(-AIR[c] * sunMass * 0.9) * Math.exp(-ozone[c] * sunMass) * 4.6 * 0.75 * smoothstep(-0.1, 0.05, sunY);
				double moonlight = tint[c] * 0.02 * 3.0 * (1.0 + 3.0 * look) * smoothstep(-0.1, 0.05, -sunY);
				assertEquals(sunlight + moonlight, air[6 + c], 1.0e-5, "the clouds' light");
			}
		}
		// the clouds' air overhead is the frame's uSkyOverhead, which SkyModel.frameTerms works out as skyAtmosphere straight up
		assertTrue(spaced("lib/terrain_frame.glsl").contains("// rgb: the colour of the air straight overhead (skyAtmosphere of straight up) vec4 uSkyOverhead;"));
	}

	@Test
	void theAirsAndTheSurroundingsNumbersAreTheSumsTheirShadersHad() throws IOException {
		String air = spaced("sky/volumetric.frag"), lighting = spaced("lib/lighting.glsl");
		assertTrue(air.contains("float drifts = skyNoise3(vec3(world.x + 14.3 * uHazeDrift.x, world.y * 2.2, world.z + 14.3 * uHazeDrift.y) / 37.0);"));
		assertTrue(air.contains("vec2 stride = 0.35 * uViewScale.xy / clip.w;"));
		assertTrue(air.contains("vec3 shaftColour = uShaftColour.rgb;"));
		assertTrue(lighting.contains("vec3 horizon = uSurroundHorizon.rgb, overhead = uSurroundOverhead.rgb; vec3 ground = uSurroundGround.rgb;"));
		Random random = new Random(66);
		float[] two = new float[2], three = new float[3], nine = new float[9];
		for (int i = 0; i < 20_000; i++) {
			float seconds = random.nextFloat() * 180;
			FrameTerms.hazeDrift(seconds, two);
			assertEquals(Math.cos(seconds * (6.2831853 / 180.0)), two[0], 1.0e-5);
			assertEquals(Math.sin(seconds * (6.2831853 / 180.0)), two[1], 1.0e-5);
			float r = random.nextFloat() * 4, g = random.nextFloat() * 4, b = i % 9 == 0 ? 0 : random.nextFloat() * 4;
			FrameTerms.shaftColour(r, g, b, three);
			double most = Math.max(Math.max(r, g), Math.max(b, 1.0e-4));
			assertEquals(Math.pow(r / most, 1 / 2.2), three[0], 1.0e-6);
			assertEquals(Math.pow(g / most, 1 / 2.2), three[1], 1.0e-6);
			assertEquals(Math.pow(b / most, 1 / 2.2), three[2], 1.0e-6);
			float fr = random.nextFloat(), fg = random.nextFloat(), fb = random.nextFloat(), sr = random.nextFloat(), sg = random.nextFloat(), sb = random.nextFloat();
			FrameTerms.surroundings(fr, fg, fb, sr, sg, sb, r, g, b, nine);
			double strength = Math.max(r, Math.max(g, b)), brightness = 0.25 + strength * 0.3;
			double[] fog = {fr, fg, fb}, sky = {sr, sg, sb}, ground = {0.16, 0.17, 0.11};
			for (int c = 0; c < 3; c++) {
				assertEquals(Math.pow(fog[c], 2.2) * brightness, nine[c], 1.0e-5);
				assertEquals(Math.pow(sky[c], 2.2) * brightness, nine[3 + c], 1.0e-5);
				assertEquals(ground[c] * (strength * 0.8 + 0.35), nine[6 + c], 1.0e-5);
			}
		}
	}

	@Test
	void theyAreWorkedOutFromTheBlocksOwnNumbersAndWrittenWhereTheShadersReadThem() {
		ByteBuffer u = ByteBuffer.allocate(FrameUniforms.BYTES).order(ByteOrder.nativeOrder());
		u.putFloat(FrameUniforms.SKY + 4, 0.3f);
		u.putFloat(FrameUniforms.SUN_COLOR, 2.0f).putFloat(FrameUniforms.SUN_COLOR + 4, 1.8f).putFloat(FrameUniforms.SUN_COLOR + 8, 1.5f);
		u.putFloat(FrameUniforms.LOOK, 0.75f);
		u.putFloat(FrameUniforms.TIME, 47.5f);
		u.putFloat(FrameUniforms.FOG_COLOR, 0.6f).putFloat(FrameUniforms.FOG_COLOR + 4, 0.7f).putFloat(FrameUniforms.FOG_COLOR + 8, 0.9f);
		u.putFloat(FrameUniforms.SKY_COLOR, 0.4f).putFloat(FrameUniforms.SKY_COLOR + 4, 0.5f).putFloat(FrameUniforms.SKY_COLOR + 8, 1.0f);
		// a view whose first row is (3, 4, 0, .) and second (0, 0, 2, .), kept a column at a time
		u.putFloat(FrameUniforms.VIEW_PROJECTION, 3).putFloat(FrameUniforms.VIEW_PROJECTION + 16, 4).putFloat(FrameUniforms.VIEW_PROJECTION + 36, 2);
		FrameTerms.put(u);
		float[] look = new float[4], air = new float[9], two = new float[2], three = new float[3], nine = new float[9];
		FrameTerms.look(0.3f, 2.0f, 1.8f, 1.5f, look);
		SkyModel.throughAir(0.3f, 0.75f, air);
		FrameTerms.hazeDrift(47.5f, two);
		FrameTerms.shaftColour(2.0f, 1.8f, 1.5f, three);
		FrameTerms.surroundings(0.6f, 0.7f, 0.9f, 0.4f, 0.5f, 1.0f, 2.0f, 1.8f, 1.5f, nine);
		for (int i = 0; i < 4; i++)
			assertEquals(look[i], u.getFloat(FrameUniforms.LOOK_TERMS + i * 4));
		for (int c = 0; c < 3; c++) {
			assertEquals(air[c], u.getFloat(FrameUniforms.SUN_THROUGH_AIR + c * 4));
			assertEquals(air[3 + c], u.getFloat(FrameUniforms.MOON_THROUGH_AIR + c * 4));
			assertEquals(air[6 + c], u.getFloat(FrameUniforms.CLOUD_LIGHT + c * 4));
			assertEquals(three[c], u.getFloat(FrameUniforms.SHAFT_COLOUR + c * 4));
			assertEquals(nine[c], u.getFloat(FrameUniforms.SURROUND_HORIZON + c * 4));
			assertEquals(nine[3 + c], u.getFloat(FrameUniforms.SURROUND_OVERHEAD + c * 4));
			assertEquals(nine[6 + c], u.getFloat(FrameUniforms.SURROUND_GROUND + c * 4));
		}
		assertEquals(two[0], u.getFloat(FrameUniforms.HAZE_DRIFT));
		assertEquals(two[1], u.getFloat(FrameUniforms.HAZE_DRIFT + 4));
		assertEquals(5, u.getFloat(FrameUniforms.VIEW_SCALE));
		assertEquals(2, u.getFloat(FrameUniforms.VIEW_SCALE + 4));
		// the last of them, so nothing after them is written
		assertEquals(FrameUniforms.LAMP_HUE, FrameUniforms.SURROUND_GROUND + 16);
	}

	/** lib/sky.glsl's skyAirmass, in double. */
	private static double airmass(double up) {
		up = Math.max(0, Math.min(1, up));
		return 1 / (up + 0.15 * Math.pow(93.885 - Math.toDegrees(Math.acos(up)), -1.253));
	}

	private static double smoothstep(double from, double to, double x) {
		double t = Math.max(0, Math.min(1, (x - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	private static int count(String text, String part) {
		int found = 0;
		for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1))
			found++;
		return found;
	}

	private static String spaced(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
