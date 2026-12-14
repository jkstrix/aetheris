package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * Each light of the frame taken apart once on the CPU (review SH9 and LMP14; LampRecords), for lib/lighting.glsl's
 * directBlockLight, which took every light apart again at every pixel. Held here against lib/lamps.glsl's lampAt and
 * lampOwnColour and lib/lamp_marks.glsl, written out again below line for line in double, over lights of every kind: the
 * marks the same exactly, the numbers to within what float and the card's approximations leave.
 */
class LampRecordsTest {
	@Test
	void everyKindOfLightIsTakenApartAsLampAtTakesItApart() {
		Random random = new Random(9);
		float[] record = new float[12];
		for (int trial = 0; trial < 200_000; trial++) {
			float x = (float) (random.nextGaussian() * 40), y = (float) (random.nextGaussian() * 10), z = (float) (random.nextGaussian() * 40);
			float r, g, b, kind;
			int choice = trial % 3;
			if (choice == 0) {
				// a light-giving block: its colour, and marks of its aim, wavering, portals and beacon (McTerrainSource)
				r = random.nextFloat() * 2;
				g = random.nextFloat() * 2;
				b = random.nextFloat() * 2;
				int marks = random.nextInt(7) + 8 * random.nextInt(2) + 16 * random.nextInt(2) + 32 * random.nextInt(2) + 64 * random.nextInt(2);
				b += 8 * marks;
				kind = random.nextInt(3) == 0 ? 0 : 2 + random.nextInt(7);
			} else if (choice == 1) {
				// an added light (AddedLights): its colour, its way folded into red and green, marks of 128 and up
				r = random.nextFloat() * 7.9f + 8 * random.nextInt(256);
				g = random.nextFloat() * 7.9f + 8 * random.nextInt(256);
				b = random.nextFloat() * 7.9f + 8 * (128 + random.nextInt(2) + 2 * random.nextInt(2) + 4 * (random.nextBoolean() ? 0 : random.nextInt(256)));
				kind = random.nextInt(3) == 0 ? 0 : 2 + random.nextInt(7);
			} else {
				// a carried light
				r = random.nextFloat();
				g = random.nextFloat();
				b = random.nextFloat();
				kind = random.nextBoolean() ? 1 : 1.25f;
			}
			int cameraX = random.nextInt(60_000) - 30_000, cameraY = random.nextInt(300) - 64, cameraZ = random.nextInt(60_000) - 30_000;
			float fx = random.nextFloat(), fy = random.nextFloat(), fz = random.nextFloat(), seconds = random.nextFloat() * 180;
			LampRecords.decode(x, y, z, r, g, b, kind, cameraX, cameraY, cameraZ, fx, fy, fz, seconds, record);
			Expected lamp = lampAt(x, y, z, r, g, b, kind, cameraX, cameraY, cameraZ, fx, fy, fz, seconds);
			String at = "light " + trial + " (" + r + ", " + g + ", " + b + ", " + kind + ")";
			assertEquals(lamp.marks, (int) record[11], at + ": what it is");
			// (the wavering's sines are of numbers of some thousands, which a float holds to a few ten-thousandths: that much
			// of a flicker of a fifth either way, as on the card)
			double close = 3.0e-4;
			for (int c = 0; c < 3; c++) {
				assertEquals(lamp.hue[c], record[c], close * Math.max(1, Math.abs(lamp.hue[c])), at + ": its colour");
				assertEquals(lamp.way[c], record[4 + c], 1.0e-6, at + ": its way");
				assertEquals(lamp.own[c], record[8 + c], close * Math.max(1, Math.abs(lamp.own[c])), at + ": its colour made strong");
			}
			assertEquals(lamp.fourth, record[3], close, at + ": its wavering, or its spread");
			assertEquals(0, record[7], at + ": the hand-over is put apart");
			// (the marks are whole numbers, and come out exactly)
			if (choice == 1)
				for (int c = 0; c < 3; c++)
					assertEquals(lamp.hue[c], record[c], 0, at + ": an added light's colour, its marks taken out");
		}
	}

	@Test
	void theHandOverIsTheSumTheShaderHad() {
		Random random = new Random(14);
		for (int trial = 0; trial < 100_000; trial++) {
			float x = (float) (random.nextGaussian() * 60), y = (float) (random.nextGaussian() * 10), z = (float) (random.nextGaussian() * 60);
			float reach = 1 + random.nextFloat() * 14, far = trial % 5 == 0 ? 0 : 1 + random.nextInt(2), range = random.nextFloat() * 60, edge = trial % 3 == 0 ? 1.0e6f : random.nextFloat() * 90;
			float fade = trial % 4 == 0 ? random.nextFloat() : 0;
			double expected = 0;
			if (far >= 0.5) {
				double e = Math.min(range + reach, edge), band = Math.max(FarLamps.HAND_OVER_LEAST_BAND, Math.min(FarLamps.HAND_OVER_BAND, e * 0.4));
				expected = Math.max(smoothstep(e - band, e - FarLamps.HAND_OVER_SLACK, Math.sqrt(x * x + y * y + z * z)), fade);
			}
			assertEquals(expected, LampRecords.handOver(x, y, z, reach, far, range, edge, fade), 1.0e-5);
		}
	}

	@Test
	void theLightsAreTakenApartFromTheBlocksOwnNumbersAndWrittenWhereTheShadersReadThem() {
		ByteBuffer u = ByteBuffer.allocate(FrameUniforms.BYTES).order(ByteOrder.nativeOrder());
		// three lights: a wavering block with its lens up, an added light, a carried light; and stale numbers past them
		float[][] lights = {{3, 1, -2, 12, 1.0f, 0.5f, 0.25f + 8 * (3 + 8), 0}, {-5, 2, 7, 9, 0.5f + 8 * 200, 0.75f + 8 * 40, 0.5f + 8 * (128 + 1 + 4 * 30), 3},
			{0, -0.35f, 0, 6, 0.9f, 0.8f, 0.7f, 1}, {9, 9, 9, 9, 9, 9, 9, 9}};
		for (int i = 0; i < lights.length; i++)
			for (int k = 0; k < 4; k++) {
				u.putFloat(FrameUniforms.LIGHT_PLACE + i * 16 + k * 4, lights[i][k]);
				u.putFloat(FrameUniforms.LIGHT_COLOR + i * 16 + k * 4, lights[i][4 + k]);
			}
		u.putFloat(FrameUniforms.LIGHT_INFO, 3);
		u.putInt(FrameUniforms.CAMERA_BLOCK, -1234).putInt(FrameUniforms.CAMERA_BLOCK + 4, 70).putInt(FrameUniforms.CAMERA_BLOCK + 8, 5678);
		u.putFloat(FrameUniforms.CAMERA_FRACTION, 0.25f).putFloat(FrameUniforms.CAMERA_FRACTION + 4, 0.5f).putFloat(FrameUniforms.CAMERA_FRACTION + 8, 0.75f);
		u.putFloat(FrameUniforms.TIME, 99.5f);
		u.putFloat(FrameUniforms.FAR_LAMPS, 1).putFloat(FrameUniforms.FAR_LAMPS + 4, 16).putFloat(FrameUniforms.FAR_LAMPS + 8, 30);
		u.putFloat(FrameUniforms.LIGHT_FADE + 4, 0.6f);
		for (int at = FrameUniforms.LAMP_HUE; at < FrameUniforms.BYTES; at += 4)
			u.putFloat(at, 7);
		LampRecords.put(u);
		float[] record = new float[12];
		for (int i = 0; i < LampRecords.LIGHTS; i++) {
			if (i < 3) {
				float[] l = lights[i];
				LampRecords.decode(l[0], l[1], l[2], l[4], l[5], l[6], l[7], -1234, 70, 5678, 0.25f, 0.5f, 0.75f, 99.5f, record);
				record[7] = LampRecords.handOver(l[0], l[1], l[2], l[3], 1, 16, 30, i == 1 ? 0.6f : 0);
			} else {
				java.util.Arrays.fill(record, 0);
			}
			for (int k = 0; k < 4; k++) {
				assertEquals(record[k], u.getFloat(FrameUniforms.LAMP_HUE + i * 16 + k * 4), "light " + i);
				assertEquals(record[4 + k], u.getFloat(FrameUniforms.LAMP_WAY + i * 16 + k * 4), "light " + i);
				assertEquals(record[8 + k], u.getFloat(FrameUniforms.LAMP_OWN + i * 16 + k * 4), "light " + i);
			}
		}
		assertEquals(LampRecords.AIMED, (int) u.getFloat(FrameUniforms.LAMP_OWN + 12), "the block: its lens one way");
		assertEquals(1, u.getFloat(FrameUniforms.LAMP_WAY + 4), "up");
		assertEquals(LampRecords.ADDED | LampRecords.SHADOWLESS, (int) u.getFloat(FrameUniforms.LAMP_OWN + 16 + 12), "the added light");
		assertEquals(30 / 255.0f * 6.2831853f, u.getFloat(FrameUniforms.LAMP_HUE + 16 + 12), 1.0e-6, "its spread");
		assertTrue(u.getFloat(FrameUniforms.LAMP_WAY + 16 + 12) >= 0.6f, "its hand-over is at least its fade");
		assertEquals(FrameUniforms.ENTITY_BOX_COUNT, FrameUniforms.LAMP_OWN + LampRecords.LIGHTS * 16, "the lights taken apart end where the entity boxes begin (FrameUniforms.ENTITY_BOX_COUNT), the last numbers but the Nether's atmosphere's");
	}

	@Test
	void theLightingPassReadsTheLightsTakenApartAndTakesNoneApartItself() throws IOException {
		String lighting = Files.readString(GlslCompiling.ROOT.resolve("lib/lighting.glsl")).replace("\r\n", "\n");
		int from = lighting.indexOf("void directBlockLight("), to = lighting.indexOf("\n}\n", from);
		String near = lighting.substring(from, to).replaceAll("//[^\n]*", "").replaceAll("\\s+", " ");
		for (String read : new String[] {"int marks = int(uLampOwn[i].w + 0.5);", "if ((marks & LAMP_RECORD_ADDED) != 0) {", "vec3 own = uLampHue[i].rgb;",
			"bool shadowless = (marks & LAMP_RECORD_SHADOWLESS) != 0, alsoDrawn = (marks & LAMP_RECORD_ALSO_DRAWN) != 0;", "float spread = uLampHue[i].w; if (spread > 0.0) {",
			"vec3 way = uLampWay[i].xyz;", "vec3 hue = uLampHue[i].rgb; float wavers = uLampHue[i].w;", "if ((marks & LAMP_RECORD_PORTAL) != 0) {",
			"if ((marks & LAMP_RECORD_AIMED) != 0) { open = smoothstep(-0.3, 0.15, dot(-toLight, uLampWay[i].xyz)); }", "vec3 own = uLampOwn[i].rgb;"})
			assertTrue(near.contains(read), "directBlockLight does not read: " + read);
		for (String gone : new String[] {"/ 8.0", "* 8.0", "mod(", "lampWavers(", "lampAimWay(", "lampAddedWay(", "lampAddedSpread(", "/ max(dot(hue"})
			assertFalse(near.contains(gone), "directBlockLight still takes its lights apart: " + gone);
		// the kinds as the shader names them
		String frame = Files.readString(GlslCompiling.ROOT.resolve("lib/terrain_frame.glsl"));
		assertTrue(frame.contains("const int LAMP_RECORD_ADDED = " + LampRecords.ADDED + ", LAMP_RECORD_SHADOWLESS = " + LampRecords.SHADOWLESS + ", LAMP_RECORD_ALSO_DRAWN = "
			+ LampRecords.ALSO_DRAWN + ", LAMP_RECORD_PORTAL = " + LampRecords.PORTAL + ", LAMP_RECORD_AIMED = " + LampRecords.AIMED + ";"));
		assertTrue(frame.contains("vec4 uLampHue[" + LampRecords.LIGHTS + "];") && frame.contains("vec4 uLightPlace[" + LampRecords.LIGHTS + "];"));
		// what this test writes out again is what lib/lamps.glsl and lib/lamp_marks.glsl say
		String lamps = Files.readString(GlslCompiling.ROOT.resolve("lib/lamps.glsl")).replaceAll("\\s+", " "),
			marks = Files.readString(GlslCompiling.ROOT.resolve("lib/lamp_marks.glsl")).replaceAll("\\s+", " ");
		for (String rule : new String[] {"if (uLightColor[i].w > 0.5 && uLightColor[i].w < 1.5) {", "float marks = floor(hue.b / 8.0); if (marks > 127.5) {",
			"vec2 folded = floor(hue.rg / 8.0); hue.rg -= folded * 8.0; hue.b -= marks * 8.0; marks -= 128.0;", "lamp.shadowless = mod(marks, 2.0) > 0.5;",
			"float cone = floor(marks / 4.0); if (cone > 0.5) { lamp.way = lampAddedWay(folded); lamp.spread = lampAddedSpread(cone); }", "float aim = marks; hue.b -= aim * 8.0;",
			"if (aim > 63.5) { aim -= 64.0; lamp.portal = true; } if (aim > 31.5) aim -= 32.0; if (aim > 15.5) { aim -= 16.0; lamp.portal = true; }",
			"if (aim > 7.5) { aim -= 8.0; lamp.wavers = lampWavers(uLightPlace[i].xyz); hue *= lamp.wavers;", "if (aim > 0.5) lamp.aim = lampAimWay(aim);",
			"vec3 own = hue / max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3); own = max(mix(vec3(dot(own, vec3(0.299, 0.587, 0.114))), own, 2.2), 0.0);"})
			assertTrue(lamps.contains(rule), "lib/lamps.glsl no longer has: " + rule + " (LampRecords and this test follow it)");
		for (String rule : new String[] {"vec3 at = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + place;",
			"float own = at.x * 1.7 + at.z * 2.3 + at.y * 0.9, turn = 6.2831853 * uTime.x / 180.0;",
			"return 0.8 + 0.2 * (0.6 * sin(turn * 67.0 + own) + 0.4 * sin(turn * 151.0 + own * 1.9));", "vec2 f = folded / 255.0 * 2.0 - 1.0;",
			"return cone / 255.0 * 6.2831853;"})
			assertTrue(marks.contains(rule), "lib/lamp_marks.glsl no longer has: " + rule);
		// and the Nether portal's mark (16) is the one that dims daylight: the End portal's (64) is not, as before
		assertTrue(spacedFile("lib/lighting.glsl").contains("if (aim > 15.5) { aim -= 16.0; riftShade = max(riftShade, nearness * kept); }"), "the far rule, as the near one was");
	}

	/** What lampAt and lampOwnColour make of a light, in double, and what LampRecords calls its kind. */
	private record Expected(double[] hue, double fourth, double[] way, double[] own, int marks) {}

	/** lib/lamps.glsl's lampAt and lampOwnColour, and lib/lamp_marks.glsl, written out again in double. */
	private static Expected lampAt(double x, double y, double z, double r, double g, double b, double w, int cameraX, int cameraY, int cameraZ, double fx, double fy,
		double fz, double seconds) {
		double[] hue = {r, g, b}, way = new double[3], own = new double[3];
		if (w > 0.5 && w < 1.5)
			return new Expected(hue, 0, way, own, 0);
		double marks = Math.floor(hue[2] / 8.0);
		if (marks > 127.5) {
			double foldedX = Math.floor(hue[0] / 8.0), foldedY = Math.floor(hue[1] / 8.0);
			hue[0] -= foldedX * 8.0;
			hue[1] -= foldedY * 8.0;
			hue[2] -= marks * 8.0;
			marks -= 128.0;
			int kind = LampRecords.ADDED | (glslMod(marks, 2.0) > 0.5 ? LampRecords.SHADOWLESS : 0)
				| (glslMod(Math.floor(marks / 2.0), 2.0) > 0.5 ? LampRecords.ALSO_DRAWN : 0);
			double cone = Math.floor(marks / 4.0), spread = 0;
			if (cone > 0.5) {
				double ux = foldedX / 255.0 * 2.0 - 1.0, uy = foldedY / 255.0 * 2.0 - 1.0, uz = 1.0 - Math.abs(ux) - Math.abs(uy);
				double under = Math.max(-uz, 0.0);
				ux += ux >= 0.0 ? -under : under;
				uy += uy >= 0.0 ? -under : under;
				double length = Math.sqrt(ux * ux + uy * uy + uz * uz);
				way = new double[] {ux / length, uy / length, uz / length};
				spread = cone / 255.0 * 6.2831853;
			}
			return new Expected(hue, spread, way, own, kind);
		}
		double aim = marks, wavers = 1.0;
		hue[2] -= aim * 8.0;
		int kind = 0;
		if (aim > 63.5)
			aim -= 64.0;
		if (aim > 31.5)
			aim -= 32.0;
		if (aim > 15.5) {
			aim -= 16.0;
			kind |= LampRecords.PORTAL;
		}
		if (aim > 7.5) {
			aim -= 8.0;
			double atX = (cameraX & 1023) + fx + x, atY = (cameraY & 1023) + fy + y, atZ = (cameraZ & 1023) + fz + z;
			double turn = 6.2831853 * seconds / 180.0, place = atX * 1.7 + atZ * 2.3 + atY * 0.9;
			wavers = 0.8 + 0.2 * (0.6 * Math.sin(turn * 67.0 + place) + 0.4 * Math.sin(turn * 151.0 + place * 1.9));
			for (int c = 0; c < 3; c++)
				hue[c] *= wavers;
		}
		if (aim > 0.5) {
			kind |= LampRecords.AIMED;
			int axis = aim < 2.5 ? 0 : aim < 4.5 ? 1 : 2;
			way[axis] = aim < 1.5 || aim >= 2.5 && aim < 3.5 || aim >= 4.5 && aim < 5.5 ? 1 : -1;
		}
		double bright = Math.max(hue[0] * 0.299 + hue[1] * 0.587 + hue[2] * 0.114, 0.3);
		double grey = (hue[0] * 0.299 + hue[1] * 0.587 + hue[2] * 0.114) / bright;
		for (int c = 0; c < 3; c++)
			own[c] = Math.max(grey + (hue[c] / bright - grey) * 2.2, 0.0);
		return new Expected(hue, wavers, way, own, kind);
	}

	private static double glslMod(double x, double y) {
		return x - y * Math.floor(x / y);
	}

	private static double smoothstep(double from, double to, double x) {
		double t = Math.max(0, Math.min(1, (x - from) / (to - from)));
		return t * t * (3 - 2 * t);
	}

	private static String spacedFile(String path) throws IOException {
		return Files.readString(GlslCompiling.ROOT.resolve(path)).replaceAll("\\s+", " ");
	}
}
