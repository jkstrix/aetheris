package com.comedymonkey.aetheris.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.terrain.SpinningParts;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * Resampled lamps in the ray shader (LMP8, -Daetheris.resampledLamps): with the switch off, as by default, the shader is as
 * it was, with nothing of them in it (so the one shipped), and the words of what lies near each lamp are as many as
 * before; with it on (ResampledLamps.into) it compiles for every part and variant, with the parts spinning fast too, the
 * walk gives way to the choice, no lamp is asked in turn, a lamp glass colours is marked, and the choice's arithmetic is
 * ResampledLamps's, line for line.
 */
class ResampledLampsShaderTest {
	private static void windowsOnly() {
		// (shaderc's natives are on the tests' class path for Windows only, as the game's are)
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
	}

	@Test
	void offByDefaultAndThenTheShaderIsAsItWas() {
		assertFalse(ResampledLamps.ON, "off unless -Daetheris.resampledLamps=true");
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++)
				assertFalse(TracedSun.shaderSource(part, variant, false).contains("resampled"), "nothing of them with the switch off");
		assertEquals(LampKeeping.OWN_MOVERS + 2, LampKeeping.HASH_WORDS, "no words for the marks of glass without the switch");
		assertEquals(LampKeeping.OWN_MOVERS + 2, LampKeeping.GLASS_SEEN);
		assertEquals(2, ResampledLamps.EXACT);
		assertEquals(1, ResampledLamps.RAYS);
	}

	@Test
	void withTheSwitchTheShaderChoosesAndCompilesForEveryPartAndVariant() {
		windowsOnly();
		for (int exact : new int[] {0, 2, 3})
			for (int rays = 1; rays <= ResampledLamps.MOST_RAYS; rays++)
				for (int part = 0; part < TracedSun.PARTS; part++)
					for (int variant = 0; variant < TracedSun.VARIANTS; variant++) {
						String with = ResampledLamps.into(TracedSun.shaderSource(part, variant, false), exact, rays);
						ByteBuffer compiled = VulkanShaderCompiler.compileCompute("traced light, with lamps resampled", with);
						MemoryUtil.memFree(compiled);
						assertTrue(with.contains("const int RESAMPLED_EXACT = " + exact + ", RESAMPLED_RAYS = " + rays + ";"));
						assertTrue(with.contains("void pixelLamps(ivec2 pixel, uvec2 groupList, bool inTurn) {\n\t// (lamps resampled: LMP8)\n\tresampledLamps(pixel, groupList);\n}\n"),
							"the walk gives way to the choice");
						assertTrue(with.contains("bool lampsInTurnThisFrame(uvec2 groupList) {\n\t// (no lamp asked in turn while lamps are resampled, which chooses for itself: LMP8)\n\treturn false;\n}\n"));
						assertTrue(with.contains("\t\tif (steps != uvec3(0u))\n\t\t\tresampledGlassSeen(i);\n"), "a lamp glass coloured is marked");
					}
		// and with the parts spinning fast put in as well, in either order of the two
		String both = ResampledLamps.into(TracedSun.withSpinners(TracedSun.shaderSource(TracedSun.PART_FIRST, TracedSun.VARIANT_NO_WALK, false)));
		ByteBuffer compiled = VulkanShaderCompiler.compileCompute("traced light, with lamps resampled and the parts spinning fast", both);
		MemoryUtil.memFree(compiled);
		assertTrue(both.contains("spinnerStops") && both.contains("resampledLamps("));
		assertFalse(SpinningParts.ON);
	}

	@Test
	void theChoiceIsTheJavasLineForLine() {
		String glsl = VulkanShaderFiles.read("traced_light_resampled.glsl");
		for (String line : List.of("uint state = value * 747796405u + 2891336453u;", "uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;",
			"return (word >> 22u) ^ word;", "return float(bits >> 8u) * (1.0 / 16777216.0);", "return uint(frame.towardsSun.w + 0.5) + 1u;",
			"uint seed = resampledStep(floatBitsToUint(place.x) ^ resampledStep(floatBitsToUint(place.y) ^ resampledStep(floatBitsToUint(place.z) ^ resampledStamp())));",
			"if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)", "if (glass < int(LAMPS_LISTED) && resampledGlassy(i)) {",
			"float weight = max(lampWeight(one, place, normal), RESAMPLED_LEAST);", "if (strongestWeight[k] < strongestWeight[weakest])",
			"if (weight > strongestWeight[weakest]) {", "int s = RESAMPLED_RAYS > 1 ? int((uint(fed) * 0x9E3779B1u + seed) >> 31u) : 0;",
			"state = resampledStep(state);", "if (resampledUnit(state) * total[s] < fedWeight)",
			"return seen != 0u && ((resampledStamp() - seen) & 255u) < RESAMPLED_GLASS_FRAMES;"))
			assertTrue(glsl.contains(line), line);
		// the weight the choice draws by is the shader's lampWeight, which ResampledLamps.weight follows
		String shader = TracedSun.shaderSource(TracedSun.PART_FIRST, TracedSun.VARIANT_NO_WALK, false);
		for (String line : List.of("if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)\n\t\treturn 0.0;", "float left = 1.0 - away / one.w;",
			"return left * left * left / (1.0 + 0.08 * away * away) * one.w * max(dot(normal, normalize(-to + normal * 0.6)), 0.0);"))
			assertTrue(shader.contains(line), line);
		// the numbers put in are the Java's: the frames a mark holds, the slots, where the marks are, the least weight
		String with = ResampledLamps.into(shader);
		assertTrue(with.contains("const uint RESAMPLED_GLASS = " + LampKeeping.GLASS_SEEN + "u, RESAMPLED_SLOTS = " + LampKeeping.SLOTS + "u, RESAMPLED_GLASS_FRAMES = "
			+ ResampledLamps.GLASS_FRAMES + "u;"));
		assertTrue(with.contains("const float RESAMPLED_LEAST = " + ResampledLamps.LEAST_WEIGHT + ";"));
		assertEquals(3, ResampledLamps.MOST_GLASSY, "as many as a pixel lists with their own colour (LAMPS_LISTED)");
		assertTrue(shader.contains("const uint LAMPS_LISTED = 3u,"));
	}
}
