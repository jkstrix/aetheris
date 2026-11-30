package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * How many of the frame's rays are sent, traded for the picture (docs/phases/15-cost-of-the-frames-rays.md): two settings
 * beside the other ray-traced ones, each by default the picture as it was approved (every lamp at every pixel, every
 * pixel's bounced ray), their words in the language file, on the video settings screen, and handed to the renderer.
 */
class RaySharesSettingsTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));

	@Test
	void byDefaultEveryRayIsSent() {
		assertEquals(1, AetherisConfig.TRACED_LAMP_RAYS.getDefault(), "every lamp at every pixel, every frame");
		assertEquals(1, AetherisConfig.TRACED_BOUNCE_RAYS.getDefault(), "every pixel's bounced ray, every frame");
		assertEquals(1, AetherisConfig.TRACED_FAINT_LAMPS.getDefault(), "every lamp in reach asked about, faint or not (docs/phases/15-culling-the-lights.md)");
	}

	@Test
	void theirWordsAreThereAndTheyAreOnTheScreenAndGivenToTheRenderer() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		for (String key : new String[] {AetherisConfig.TRACED_LAMP_RAYS.getSpec().getTranslationKey(), AetherisConfig.TRACED_BOUNCE_RAYS.getSpec().getTranslationKey(),
			AetherisConfig.TRACED_FAINT_LAMPS.getSpec().getTranslationKey()}) {
			assertTrue(words.has(key), key);
			assertTrue(words.has(key + ".tooltip"), key + ".tooltip");
		}
		for (String key : new String[] {"aetheris.options.tracedLampRays.all", "aetheris.options.tracedLampRays.half", "aetheris.options.tracedBounceRays.all",
			"aetheris.options.tracedBounceRays.oneIn", "aetheris.options.tracedFaintLamps.all", "aetheris.options.tracedFaintLamps.notFaint"})
			assertTrue(words.has(key), key);
		String screen = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisVideoScreen.java"));
		assertTrue(screen.contains("\"aetheris.options.tracedLampRays\"") && screen.contains("AetherisConfig.TRACED_LAMP_RAYS::set"), "lamp rays on the screen");
		assertTrue(screen.contains("\"aetheris.options.tracedBounceRays\"") && screen.contains("AetherisConfig.TRACED_BOUNCE_RAYS::set"), "bounced rays on the screen");
		String client = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisClient.java"));
		assertTrue(client.contains("renderer.setTracedRayShares(AetherisConfig.TRACED_LAMP_RAYS.get(), AetherisConfig.TRACED_BOUNCE_RAYS.get());"), "handed to the renderer");
		assertTrue(screen.contains("\"aetheris.options.tracedFaintLamps\"") && screen.contains("AetherisConfig.TRACED_FAINT_LAMPS::set"), "faint lamps on the screen");
		assertTrue(client.contains("renderer.setTracedFaintLamps(AetherisConfig.TRACED_FAINT_LAMPS.get());"), "handed to the renderer");
		String renderer = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("sunTracer.setFaintLamps(tracedFaintLamps >= 2 ? FAINT_LAMPS_SHARE : 0);"), "and by the renderer to the tracer, 0 at the default");
	}
}
