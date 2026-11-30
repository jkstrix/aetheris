package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Motion blur's two settings (docs/phases/13-motion-blur.md): off by default, a shutter of half the step by default and
 * from 0 to 100, and every key the settings and the video settings screen name has its words in the language file.
 */
class MotionBlurSettingsTest {
	private static final Path RESOURCES = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources");

	@Test
	void offByDefaultWithAHalfShutter() {
		assertFalse(AetherisConfig.MOTION_BLUR.getDefault(), "off unless switched on: off, the frame is as it was");
		assertEquals(50, AetherisConfig.MOTION_BLUR_SHUTTER.getDefault(), "a film camera's 180-degree shutter");
		assertEquals(0, AetherisConfig.MOTION_BLUR_SHUTTER.getSpec().<Integer>getRange().getMin());
		assertEquals(100, AetherisConfig.MOTION_BLUR_SHUTTER.getSpec().<Integer>getRange().getMax());
	}

	@Test
	void everyKeyHasItsWords() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(RESOURCES.resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		for (String key : new String[] {AetherisConfig.MOTION_BLUR.getSpec().getTranslationKey(), AetherisConfig.MOTION_BLUR_SHUTTER.getSpec().getTranslationKey()}) {
			assertTrue(words.has(key), key);
			// the video settings screen shows each setting's tooltip under its key with ".tooltip"
			assertTrue(words.has(key + ".tooltip"), key + ".tooltip");
		}
		String screen = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/integration/AetherisVideoScreen.java"));
		assertTrue(screen.contains("toggle(\"motionBlur\"") && screen.contains("\"aetheris.options.motionBlurShutter\""), "both are on the video settings screen");
	}
}
