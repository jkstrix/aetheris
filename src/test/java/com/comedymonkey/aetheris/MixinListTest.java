package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;

/**
 * Every mixin in the mod's mixin config is accounted for by its plugin, and nothing more: as one the engine depends on
 * (its list checked before the engine switches on), one into another mod, or one into the game that the engine does
 * without. A mixin added to one and not the other would either never be checked or be checked for and never applied.
 */
class MixinListTest {
	@Test
	void theConfigsMixinsAreThePluginsMixins() throws IOException, ReflectiveOperationException {
		Path config = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("aetheris.mixins.json");
		String json = Files.readString(config);
		Matcher client = Pattern.compile("\"client\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(json);
		client.find();
		TreeSet<String> listed = new TreeSet<>();
		Matcher name = Pattern.compile("\"([A-Za-z0-9_]+)\"").matcher(client.group(1));
		while (name.find())
			listed.add(name.group(1));

		TreeSet<String> accounted = new TreeSet<>();
		accounted.addAll(field("TARGETS").keySet());
		accounted.addAll(field("OPTIONAL").keySet());
		accounted.addAll(AetherisMixinPlugin.NOT_DEPENDED_ON.keySet());
		assertEquals(accounted, listed);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, String> field(String name) throws ReflectiveOperationException {
		Field field = AetherisMixinPlugin.class.getDeclaredField(name);
		field.setAccessible(true);
		return (Map<String, String>) field.get(null);
	}
}
