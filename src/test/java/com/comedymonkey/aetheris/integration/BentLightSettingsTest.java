package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Light bent by glass (docs/phases/14-light-through-glass.md) is a setting of its own beside the other ray-traced ones:
 * on by default, as the other traced features are, its words in the language file, on the video settings screen, and
 * handed to the renderer.
 */
class BentLightSettingsTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));

	@Test
	void onByDefault() {
		assertTrue(AetherisConfig.TRACED_REFRACTION.getDefault(), "on, as traced reflections are; off, light passes glass straight");
	}

	@Test
	void itsWordsAreThereAndItIsOnTheScreenAndGivenToTheRenderer() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		String key = AetherisConfig.TRACED_REFRACTION.getSpec().getTranslationKey();
		assertTrue(words.has(key), key);
		assertTrue(words.has(key + ".tooltip"), key + ".tooltip");
		String screen = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisVideoScreen.java"));
		assertTrue(screen.contains("toggle(\"tracedRefraction\""), "on the video settings screen");
		assertTrue(SettingsGiven.of(AetherisConfig.TRACED_REFRACTION, true).tracedRefraction(), "handed to the renderer");
		assertFalse(SettingsGiven.of(AetherisConfig.TRACED_REFRACTION, false).tracedRefraction());
	}
}
