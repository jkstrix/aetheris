package com.comedymonkey.aetheris.integration.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The built-in packs (BuiltInPbr) carry SPBR's licence and credits, and nothing but LabPBR maps under their assets, so
 * they change nothing with the engine off; and nothing of water, sky or clouds (the owner's word of 2026-12-05).
 */
class BuiltInPacksTest {
	private static final Path PACKS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("resourcepacks");

	@ParameterizedTest
	@ValueSource(strings = {"spbr", "spbr_glowing_ore"})
	void packHoldsOnlyCreditedMaps(String name) throws IOException {
		Path pack = PACKS.resolve(name);
		for (String file : List.of("LICENSE", "NOTICE.txt", "SPBR_README.txt", "pack.png", "pack.mcmeta"))
			assertTrue(Files.isRegularFile(pack.resolve(file)), name + " has no " + file);
		assertTrue(Files.readString(pack.resolve("LICENSE")).contains("GNU GENERAL PUBLIC LICENSE"), name + "'s licence is not the GPL");
		assertTrue(Files.readString(pack.resolve("NOTICE.txt")).contains("ShulkerSakura"), name + "'s notice does not credit ShulkerSakura");
		var meta = JsonParser.parseString(Files.readString(pack.resolve("pack.mcmeta"))).getAsJsonObject().getAsJsonObject("pack");
		assertEquals(34, meta.get("pack_format").getAsInt(), name + " is not for 1.21.1");
		assertTrue(meta.get("description").toString().contains("ShulkerSakura"), name + "'s description does not credit ShulkerSakura");

		List<String> files;
		try (Stream<Path> walk = Files.walk(pack.resolve("assets"))) {
			files = walk.filter(Files::isRegularFile).map(p -> pack.relativize(p).toString().replace('\\', '/')).toList();
		}
		assertTrue(!files.isEmpty(), name + " has no maps");
		for (String file : files) {
			// (the block atlas's textures: block/, and a few of entity/ such as the bell's body)
			assertTrue((file.startsWith("assets/minecraft/textures/block/") || file.startsWith("assets/minecraft/textures/entity/"))
				&& (file.endsWith("_n.png") || file.endsWith("_s.png")), name + " holds something other than a LabPBR map: " + file);
			for (String never : List.of("water", "sky", "cloud", "environment"))
				assertTrue(!file.contains(never), name + " holds a map of " + never + ": " + file);
		}
	}

	/**
	 * The mod's torches (integration.BuiltInTorches): models for the game's four torches and two torch items, and only the
	 * flame's own textures, none of the game's; every part of a flame is full bright, the stick is not.
	 */
	@Test
	void torchesHaveLitFlamesAndNoTexturesButTheirOwn() throws IOException {
		Path pack = PACKS.resolve("torches");
		var meta = JsonParser.parseString(Files.readString(pack.resolve("pack.mcmeta"))).getAsJsonObject().getAsJsonObject("pack");
		assertEquals(34, meta.get("pack_format").getAsInt(), "the torches are not for 1.21.1");
		assertTrue(Files.isRegularFile(pack.resolve("pack.png")), "the torches have no picture");
		for (String model : List.of("block/torch", "block/wall_torch", "block/soul_torch", "block/soul_wall_torch", "item/torch", "item/soul_torch"))
			assertTrue(Files.isRegularFile(pack.resolve("assets/minecraft/models/" + model + ".json")), "no model of " + model);
		List<Path> files;
		try (Stream<Path> walk = Files.walk(pack.resolve("assets"))) {
			files = walk.filter(Files::isRegularFile).toList();
		}
		for (Path file : files) {
			String name = pack.relativize(file).toString().replace('\\', '/');
			assertTrue(name.contains("/models/") || name.startsWith("assets/aetheris/textures/block/"), "the torches hold " + name);
			if (!name.endsWith(".json"))
				continue;
			JsonObject model = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
			if (!model.has("elements"))
				continue;
			int flames = 0;
			for (JsonElement element : model.getAsJsonArray("elements")) {
				JsonObject part = element.getAsJsonObject();
				String texture = part.getAsJsonObject("faces").entrySet().iterator().next().getValue().getAsJsonObject().get("texture").getAsString();
				boolean lit = part.has("neoforge_data") && part.getAsJsonObject("neoforge_data").get("block_light").getAsInt() == 15;
				assertEquals(texture.equals("#flame") || texture.equals("#ember"), lit, name + ": only the flame and its ember are full bright");
				flames += lit ? 1 : 0;
			}
			assertTrue(flames > 0, name + " has no flame");
		}
	}
}
