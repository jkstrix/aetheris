package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

import org.junit.jupiter.api.Test;

/**
 * The client's jar as the build makes it, which is what a player's launcher loads (review TD6, open item R-V.6): the
 * unit tests run from the compiled classes, so this is the one test of the jar itself. It must hold the SPIR-V of every
 * shader the game makes (gfx.vk.ShippedSpirv), since the game cannot compile them, and the shader files they were built
 * from; the Vulkan binding inside it, as a jar the loader unpacks; the DLSS bridge exactly when its manifest says so;
 * and the licence. It must not need shaderc, so nothing of shaderc's is in it, and it must have none of the dev tools
 * (gradle/dev-only.txt).
 */
class ClientJarTest {
	private static final String SPIRV = "aetheris-spirv/";

	private static byte[] read(JarFile jar, String name) throws IOException {
		ZipEntry entry = jar.getEntry(name);
		if (entry == null)
			return null;
		try (InputStream in = jar.getInputStream(entry)) {
			return in.readAllBytes();
		}
	}

	@Test
	void theJarHasWhatAPlayersGameNeedsAndNothingOfTheDevRuns() throws IOException {
		Path built = Path.of(System.getProperty("aetheris.clientJar"));
		assertTrue(Files.isRegularFile(built), "the client's jar was built at " + built);
		try (JarFile jar = new JarFile(built.toFile())) {
			List<String> names = Collections.list(jar.entries()).stream().map(ZipEntry::getName).toList();

			// the mod: its metadata, its mixins, its entry class, its licence
			assertTrue(names.contains("META-INF/neoforge.mods.toml"));
			assertTrue(names.contains("aetheris.mixins.json"));
			assertTrue(names.contains("com/comedymonkey/aetheris/AetherisMod.class"));
			assertTrue(names.contains("LICENSE"));

			// the shipped SPIR-V: every file its index lists, the same bytes as the built resources the tests use
			byte[] index = read(jar, SPIRV + "shipped.txt");
			assertNotNull(index, "the jar has the shipped shaders' index");
			List<String> listed = new String(index, StandardCharsets.UTF_8).lines().filter(line -> !line.startsWith("#") && !line.isBlank())
				.map(line -> line.substring(0, line.indexOf(' '))).toList();
			assertEquals(17, listed.size(), "six ray shaders, each with opacity micromaps and without, the micromap indices' shader, the keeping shader and the three check shaders");
			for (String file : listed) {
				byte[] inJar = read(jar, SPIRV + file);
				assertNotNull(inJar, file + " is in the jar");
				try (InputStream fromBuild = ClientJarTest.class.getResourceAsStream("/" + SPIRV + file)) {
					assertNotNull(fromBuild, file + " is among the built resources");
					assertArrayEquals(fromBuild.readAllBytes(), inJar, file + " in the jar is what the build compiled");
				}
			}
			assertEquals(listed.size() + 1, names.stream().filter(name -> name.startsWith(SPIRV) && !name.equals(SPIRV)).count(), "and nothing else is there");
			// and the files they were compiled from, which the game reads to find them
			for (String source : List.of("traced_light.comp", "traced_light_lamps.glsl", "lamps_kept.comp", "micromap_indices.comp"))
				assertTrue(names.contains("assets/aetheris/shaders/vk/" + source), source);

			// the Vulkan binding, inside as a jar of its own for the loader to unpack, not its classes loose
			assertTrue(names.stream().anyMatch(name -> Pattern.matches("META-INF/jarjar/lwjgl-vulkan-[0-9.]+[.]jar", name)), "the Vulkan binding is inside");
			byte[] jarJar = read(jar, "META-INF/jarjar/metadata.json");
			assertNotNull(jarJar, "with the loader's list of what is inside");
			assertTrue(new String(jarJar, StandardCharsets.UTF_8).contains("lwjgl-vulkan"));
			assertFalse(names.stream().anyMatch(name -> name.startsWith("org/lwjgl/")), "no LWJGL classes loose in the jar");

			// no shaderc: not its classes, not its native library, not its jar (the mod's own VulkanShaderCompiler is in, and
			// is never called for a shipped shader: gfx.vk.ShippedSpirvTest)
			Pattern ofShaderc = Pattern.compile("(?i)(lwjgl-shaderc|/shaderc/|(^|/)(lib)?shaderc(_shared)?[.](dll|so|dylib))");
			List<String> shaderc = names.stream().filter(name -> ofShaderc.matcher(name).find()).toList();
			assertTrue(shaderc.isEmpty(), "nothing of shaderc's: " + shaderc);

			// the DLSS bridge exactly when the manifest says it was built
			String bridge = jar.getManifest().getMainAttributes().getValue("Aetheris-DLSS-Bridge");
			assertNotNull(bridge, "the manifest says whether the DLSS bridge is in");
			if (bridge.equals("included"))
				assertTrue(names.contains("aetheris-native/aetheris_dlss.dll"), "the manifest says the bridge is in");
			else {
				assertTrue(bridge.startsWith("absent"), bridge);
				assertFalse(names.stream().anyMatch(name -> name.startsWith("aetheris-native/")), "the manifest says the bridge is not in");
			}

			// none of the dev tools
			List<Pattern> devOnly = new ArrayList<>();
			for (String line : Files.readAllLines(Path.of(System.getProperty("aetheris.devOnlyList"))))
				if (!line.isBlank() && !line.strip().startsWith("#"))
					devOnly.add(ServerJarTest.pattern(line.strip()));
			List<String> dev = names.stream().filter(name -> devOnly.stream().anyMatch(pattern -> pattern.matcher(name).matches())).toList();
			assertTrue(dev.isEmpty(), "dev tools in the jar: " + dev);
			assertNull(jar.getEntry("com/comedymonkey/aetheris/integration/DevRemote.class"), "the dev remote above all");
			assertNotNull(jar.getEntry("com/comedymonkey/aetheris/integration/DevHooks.class"), "the hooks, which do nothing without them, are in");
		}
	}
}
