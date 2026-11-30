package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Holds the engine to its layering (docs/architecture/00-rendering-architecture.md, section 4) by reading the imports
 * of every source file:
 * <ul>
 * <li>only {@code gfx.gl46} may use OpenGL, so another graphics API can be added without touching the engine;</li>
 * <li>only the integration layer (the mod's entry class, {@code integration}, {@code mixin}, {@code compat}) may use
 * Minecraft, NeoForge or another mod, so the engine can be built and tested without them.</li>
 * </ul>
 */
class LayeringTest {
	private static final String ROOT_PACKAGE = "com/comedymonkey/aetheris/";
	// (and Veil, foundry.veil: another mod, reached only from compat.veil and the mixin that goes with it)
	private static final List<String> GAME_PACKAGES = List.of("net.minecraft.", "net.neoforged.", "com.mojang.", "foundry.");
	private static final List<String> INTEGRATION = List.of("integration/", "mixin/", "compat/");

	@Test
	void onlyTheGlDeviceUsesOpenGlAndOnlyIntegrationUsesTheGame() throws IOException {
		Path sources = Path.of(System.getProperty("aetheris.mainSources"));
		List<String> violations = new ArrayList<>();
		int files = 0;
		try (Stream<Path> walk = Files.walk(sources)) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList()) {
				files++;
				String relative = sources.relativize(file).toString().replace('\\', '/');
				String inEngine = relative.startsWith(ROOT_PACKAGE) ? relative.substring(ROOT_PACKAGE.length()) : relative;
				boolean gl = inEngine.startsWith("gfx/gl46/");
				// the entry class sits directly in the root package
				boolean integration = !inEngine.contains("/") || INTEGRATION.stream().anyMatch(inEngine::startsWith);
				for (String line : Files.readAllLines(file)) {
					// fully qualified uses in code count as much as imports
					if (!gl && line.contains("org.lwjgl.opengl"))
						violations.add(relative + " uses OpenGL: " + line.strip());
					if (!inEngine.startsWith("gfx/vk/") && line.contains("org.lwjgl.vulkan"))
						violations.add(relative + " uses Vulkan: " + line.strip());
					if (!integration)
						for (String game : GAME_PACKAGES)
							if (line.contains(game))
								violations.add(relative + " uses the game: " + line.strip());
				}
			}
		}
		assertTrue(files > 20, "found the engine's sources (" + files + " files under " + sources + ")");
		assertTrue(violations.isEmpty(), String.join("\n", violations));
	}
}
