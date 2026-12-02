package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The Vulkan side's shader files (shaders/vk) are not GLSL as they stand: the Java that reads them fills in numbers by
 * name (LampKeeping.numbered) and the part and variant of the ray shader (TracedSun.shaderSource), and puts the lamps'
 * part into the ray shader. A name added to a file and not to the Java, or spelt differently, would be left in the text
 * and found only when it failed to compile; so every text made from the files is checked here to have none left.
 * Whether what they then say agrees with the Java (bindings, strides, offsets) is TraceShaderTest's.
 */
class VulkanShaderFilesTest {
	private static final Pattern MARKER = Pattern.compile("%[A-Z_]+%");

	private static void noMarkerLeft(String what, String source) {
		Matcher left = MARKER.matcher(source);
		assertFalse(left.find(), () -> what + " still has " + left.group() + " in it, which nothing filled in");
	}

	@Test
	void everyTextMadeFromTheFilesHasEveryMarkedNameFilledIn() {
		for (int part = 0; part < 3; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++)
				noMarkerLeft("the ray shader for part " + part + ", variant " + variant, TracedSun.shaderSource(part, variant));
		noMarkerLeft("the lamps' part of the ray shader", LampKeeping.RAY_SOURCE);
		noMarkerLeft("the lamps' keeping shader", LampKeeping.KEEPING_SOURCE);
	}

	@Test
	void theRayShaderHasTheLampsPartOnceInThePlaceMarkedForIt() {
		String source = TracedSun.shaderSource(0, 0);
		int at = source.indexOf(LampKeeping.RAY_SOURCE);
		assertTrue(at > 0, "the lamps' part is in the ray shader");
		assertEquals(-1, source.indexOf(LampKeeping.RAY_SOURCE, at + 1), "and only once");
		assertTrue(source.startsWith("#version 460\n"), "the text begins with its version, with line feeds alone between lines");
		assertFalse(source.contains("\r"), "no carriage return is left from a checkout's line endings");
	}
}
