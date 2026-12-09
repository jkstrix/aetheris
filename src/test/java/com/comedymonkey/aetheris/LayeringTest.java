package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.JavaSources;

/**
 * Holds the engine to its layering (docs/architecture/00-rendering-architecture.md, section 4) by reading the imports
 * of every source file:
 * <ul>
 * <li>only {@code gfx.gl46} and {@code gfx.gl41} (the devices for OpenGL 4.6 and for a Mac's 4.1) may use OpenGL, so another graphics API can be added without touching the engine;</li>
 * <li>only the Vulkan device ({@code gfx.vk}) and the features made on Vulkan alone ({@code trace}, the ray tracer;
 * {@code dlss}, NVIDIA's DLSS; {@code present}, presenting through Vulkan) may use Vulkan;</li>
 * <li>only the integration layer (the mod's entry class, {@code integration}, {@code mixin}, {@code compat}) may use
 * Minecraft, NeoForge or another mod, so the engine can be built and tested without them.</li>
 * </ul>
 * Comments may speak of anything, and are left out (testing.JavaSources). Which way the engine's own packages may depend
 * on each other is PackageLayersTest's.
 */
class LayeringTest {
	private static final String ROOT_PACKAGE = "com/comedymonkey/aetheris/";
	// (and the other mods, reached only from compat and the mixins that go with them: Veil, foundry.veil; Flywheel,
	// dev.engine_room.flywheel; Sable, dev.ryanhcode.sable; Create, com.simibubi.create; review TD14, hole 1)
	private static final List<String> GAME_PACKAGES = List.of("net.minecraft.", "net.neoforged.", "com.mojang.", "foundry.", "dev.engine_room.", "dev.ryanhcode.",
		"com.simibubi.");
	private static final List<String> INTEGRATION = List.of("integration/", "mixin/", "compat/");
	// (the device, and the features moved out of its package that are made on Vulkan alone: review TD16)
	private static final List<String> VULKAN = List.of("gfx/vk/", "trace/", "dlss/", "present/");

	@Test
	void onlyTheGlDeviceUsesOpenGlAndOnlyIntegrationUsesTheGame() throws IOException {
		List<String> violations = new ArrayList<>();
		int files = 0;
		for (Map.Entry<String, String> source : JavaSources.code().entrySet()) {
			files++;
			String relative = source.getKey();
			String inEngine = relative.startsWith(ROOT_PACKAGE) ? relative.substring(ROOT_PACKAGE.length()) : relative;
			boolean gl = inEngine.startsWith("gfx/gl46/") || inEngine.startsWith("gfx/gl41/");
			boolean vulkan = VULKAN.stream().anyMatch(inEngine::startsWith);
			// the entry class sits directly in the root package
			boolean integration = !inEngine.contains("/") || INTEGRATION.stream().anyMatch(inEngine::startsWith);
			for (String line : source.getValue().split("\\R")) {
				// fully qualified uses in code count as much as imports
				if (!gl && line.contains("org.lwjgl.opengl"))
					violations.add(relative + " uses OpenGL: " + line.strip());
				if (!vulkan && line.contains("org.lwjgl.vulkan"))
					violations.add(relative + " uses Vulkan: " + line.strip());
				if (!integration)
					for (String game : GAME_PACKAGES)
						if (line.contains(game))
							violations.add(relative + " uses the game: " + line.strip());
			}
		}
		assertTrue(files > 20, "found the engine's sources (" + files + " files under " + JavaSources.mainSources() + ")");
		assertTrue(violations.isEmpty(), String.join("\n", violations));
	}
}
