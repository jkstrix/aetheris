package com.comedymonkey.aetheris.integration.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
}
