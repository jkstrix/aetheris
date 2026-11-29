package com.comedymonkey.worldrender;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Holds the mod to loading on a dedicated server. A dedicated server has no client classes: the first class that
 * names one, once it is loaded, takes the server down. {@link WorldRenderCommon} is the entry class a server
 * constructs, so nothing that can be reached from it, through any chain of the mod's own classes, may use a client
 * class, the engine's graphics code or a window library.
 * <p>
 * Like {@link LayeringTest} this reads the sources. A class reaches another when it imports it, names it in full, or
 * names a class of its own package (which needs no import); the last is found by looking for the class's name as a
 * word, which errs on the side of reaching too much.
 */
class CommonEntryTest {
	private static final String ROOT = "com.comedymonkey.worldrender";
	private static final String ENTRY = ROOT + ".WorldRenderCommon";
	/** What a dedicated server does not have, or must not start. */
	private static final List<String> FORBIDDEN = List.of("net.minecraft.client", "net.neoforged.neoforge.client", "net.neoforged.api.distmarker.OnlyIn",
		"com.mojang.blaze3d", "org.lwjgl", ROOT + ".gfx", ROOT + ".mixin");
	private static final Pattern OWN_CLASS = Pattern.compile(Pattern.quote(ROOT) + "(\\.[a-z][a-z0-9_]*)*\\.[A-Z][A-Za-z0-9_]*");

	@Test
	void nothingReachableFromTheCommonEntryClassUsesAClientClass() throws IOException {
		Path sources = Path.of(System.getProperty("worldrender.mainSources"));
		Map<String, List<String>> linesByClass = new HashMap<>();
		try (Stream<Path> walk = Files.walk(sources)) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
				String name = sources.relativize(file).toString().replace('\\', '/').replace('/', '.');
				linesByClass.put(name.substring(0, name.length() - ".java".length()), Files.readAllLines(file));
			}
		}
		assertTrue(linesByClass.containsKey(ENTRY), "found the common entry class under " + sources);

		Map<String, String> reachedFrom = new HashMap<>();
		ArrayDeque<String> toVisit = new ArrayDeque<>();
		reachedFrom.put(ENTRY, "");
		toVisit.add(ENTRY);
		List<String> violations = new ArrayList<>();
		while (!toVisit.isEmpty()) {
			String current = toVisit.poll();
			String ownPackage = current.substring(0, current.lastIndexOf('.'));
			StringBuilder text = new StringBuilder();
			for (String line : linesByClass.get(current)) {
				String code = line.strip();
				// comments may speak of anything
				if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//"))
					continue;
				text.append(code).append('\n');
				for (String forbidden : FORBIDDEN)
					if (code.contains(forbidden))
						violations.add(current + " (" + chain(reachedFrom, current) + ") uses " + forbidden + ": " + code);
				for (Matcher named = OWN_CLASS.matcher(code); named.find();)
					reach(named.group(), current, linesByClass, reachedFrom, toVisit);
			}
			for (String other : linesByClass.keySet())
				if (!reachedFrom.containsKey(other) && other.startsWith(ownPackage + ".") && other.indexOf('.', ownPackage.length() + 1) < 0
					&& Pattern.compile("\\b" + Pattern.quote(other.substring(ownPackage.length() + 1)) + "\\b").matcher(text).find())
					reach(other, current, linesByClass, reachedFrom, toVisit);
		}
		assertTrue(violations.isEmpty(), String.join("\n", violations));

		// the test is only worth having if it follows the chain: these are known to be on it and off it
		assertTrue(reachedFrom.containsKey(ROOT + ".integration.far.server.FarServing"), "followed the entry class to serving");
		assertTrue(reachedFrom.containsKey(ROOT + ".far.store.FarStore"), "and on to the store");
		assertFalse(reachedFrom.containsKey(ROOT + ".integration.WorldRenderClient"), "the client's side is not reached");
		assertFalse(reachedFrom.containsKey(ROOT + ".integration.far.net.client.FarClientNet"), "nor the client's end of the network");
	}

	private static void reach(String name, String from, Map<String, List<String>> linesByClass, Map<String, String> reachedFrom, ArrayDeque<String> toVisit) {
		if (linesByClass.containsKey(name) && !reachedFrom.containsKey(name)) {
			reachedFrom.put(name, from);
			toVisit.add(name);
		}
	}

	private static String chain(Map<String, String> reachedFrom, String name) {
		StringBuilder chain = new StringBuilder("reached");
		for (String at = reachedFrom.get(name); at != null && !at.isEmpty(); at = reachedFrom.get(at))
			chain.append(" from ").append(at.substring(ROOT.length() + 1));
		return chain.toString();
	}
}
