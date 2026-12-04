package com.comedymonkey.aetheris.integration.menus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.screens.Screen;

/**
 * Every screen in the game and in NeoForge is in exactly one of MenuCoverage's groups, replaced, restyled or left alone; so
 * a screen a game update adds fails here until it is given one. And every screen named there is a screen, so a renamed one
 * is noticed too.
 */
class MenuCoverageTest {
	private static final List<String> PACKAGES = List.of("net/minecraft/client/gui/screens/", "com/mojang/realmsclient/", "net/neoforged/neoforge/client/gui/");

	@Test
	void everyScreenIsInOneGroup() throws Exception {
		Set<String> screens = screens();
		assertTrue(screens.size() > 100, "the game's screens were found: " + screens.size());
		List<String> wrong = new ArrayList<>();
		for (String screen : screens) {
			List<String> groups = MenuCoverage.groups(screen);
			if (groups.size() != 1)
				wrong.add(screen + (groups.isEmpty() ? " is in no group" : " is in " + groups));
		}
		assertEquals(List.of(), wrong);
	}

	@Test
	void everyScreenNamedIsOne() throws Exception {
		Set<String> screens = screens();
		List<String> notScreens = new ArrayList<>();
		for (Set<String> group : List.of(MenuCoverage.REPLACED, MenuCoverage.RESTYLED, MenuCoverage.LEFT_ALONE, MenuCoverage.BUILT))
			for (String name : group)
				if (!screens.contains(name))
					notScreens.add(name);
		assertEquals(List.of(), notScreens);
		assertTrue(MenuCoverage.REPLACED.containsAll(MenuCoverage.BUILT), "every screen built is one replaced");
	}

	/** The top-level screen classes, not abstract, in the game's and NeoForge's menu packages. */
	private static Set<String> screens() throws IOException, URISyntaxException {
		Set<String> names = new TreeSet<>();
		for (String sample : List.of("net/minecraft/client/gui/screens/TitleScreen.class", "com/mojang/realmsclient/RealmsMainScreen.class",
			"net/neoforged/neoforge/client/gui/ModListScreen.class"))
			names.addAll(classesBeside(sample));
		Set<String> screens = new TreeSet<>();
		ClassLoader loader = MenuCoverageTest.class.getClassLoader();
		for (String name : names)
			try {
				Class<?> type = Class.forName(name, false, loader);
				if (Screen.class.isAssignableFrom(type) && !Modifier.isAbstract(type.getModifiers()) && type.getEnclosingClass() == null)
					screens.add(name);
			} catch (ClassNotFoundException | LinkageError e) {
				// a class that will not load here is not a screen this test can see; the screens all load
			}
		return screens;
	}

	/** The top-level classes in the menu packages of the jar or folder the sample class is in. */
	private static List<String> classesBeside(String sample) throws IOException, URISyntaxException {
		URL url = MenuCoverageTest.class.getClassLoader().getResource(sample);
		assertTrue(url != null, sample + " is on the test's classpath");
		List<String> paths = new ArrayList<>();
		if (url.openConnection() instanceof JarURLConnection jar) {
			try (JarFile file = new JarFile(Path.of(jar.getJarFileURL().toURI()).toFile())) {
				for (Enumeration<JarEntry> entries = file.entries(); entries.hasMoreElements();)
					paths.add(entries.nextElement().getName());
			}
		} else {
			Path classFile = Path.of(url.toURI());
			Path root = classFile;
			for (int i = 0; i < sample.split("/").length; i++)
				root = root.getParent();
			Path base = root;
			try (Stream<Path> walk = Files.walk(base)) {
				walk.filter(Files::isRegularFile).forEach(p -> paths.add(base.relativize(p).toString().replace('\\', '/')));
			}
		}
		List<String> classes = new ArrayList<>();
		for (String path : paths)
			if (path.endsWith(".class") && !path.contains("$") && PACKAGES.stream().anyMatch(path::startsWith))
				classes.add(path.substring(0, path.length() - ".class".length()).replace('/', '.'));
		return classes;
	}
}
