package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * How far lamps light what is round them in their own colour (open item RT29, docs/phases/16-far-lamps.md): the setting
 * Lamp Distance, in blocks, by default 256 and down to 48 (the near lamps alone, as before), its words in the language
 * file, on the video settings screen beside the light sources' other settings, and handed to the renderer no farther than
 * the game's render distance.
 */
class LampDistanceSettingsTest {
	private static final Path SOURCES = Path.of(System.getProperty("aetheris.mainSources"));

	@Test
	void byDefaultLampsAreLitTo256BlocksAndAt48OnlyTheNearOnesAre() {
		assertEquals(256, AetherisConfig.LAMP_DISTANCE.getDefault(), "far lamps out to 256 blocks");
		assertEquals(List.of(48, 64, 96, 128, 192, 256), AetherisConfig.LAMP_DISTANCES, "the steps, from no far lamps at all");
		assertEquals(48, AetherisConfig.LAMP_DISTANCES.get(0));
	}

	@Test
	void itsWordsAreThereAndItIsOnTheScreenAndGivenToTheRenderer() throws IOException {
		JsonObject words = JsonParser.parseString(Files.readString(SOURCES.resolveSibling("resources").resolve("assets/aetheris/lang/en_us.json"))).getAsJsonObject();
		String key = AetherisConfig.LAMP_DISTANCE.getSpec().getTranslationKey();
		assertEquals("aetheris.options.lampDistance", key);
		for (String one : new String[] {key, key + ".tooltip", key + ".near", "aetheris.options.blocks"})
			assertTrue(words.has(one), one);
		String screen = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisVideoScreen.java"));
		assertTrue(screen.contains("\"aetheris.options.lampDistance\"") && screen.contains("AetherisConfig.LAMP_DISTANCE::set"), "on the screen");
		assertTrue(screen.contains("new OptionInstance.Enum<>(AetherisConfig.LAMP_DISTANCES, Codec.INT), AetherisConfig.lampDistance()"), "by its steps");
		String client = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/integration/AetherisClient.java"));
		assertTrue(client.contains("renderer.setLampDistance(Math.min(AetherisConfig.lampDistance(), mc.options.getEffectiveRenderDistance() * 16));"),
			"handed to the renderer, no farther than the render distance");
		String renderer = Files.readString(SOURCES.resolve("com/comedymonkey/aetheris/terrain/TerrainRenderer.java"));
		assertTrue(renderer.contains("lampDistance = Math.max(LIGHT_RANGE, Math.min(blocks, MOST_LAMP_DISTANCE));"), "held to 48 to 256 by the renderer");
		assertTrue(renderer.contains("lampDistance > LIGHT_RANGE && !Boolean.getBoolean(\"aetheris.farLampsOff\")"), "at 48, or with the dev remote's switch, none");
	}
}
