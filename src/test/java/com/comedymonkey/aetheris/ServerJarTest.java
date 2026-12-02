package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * The server's jar is built from a list of classes (gradle/server-jar.txt). A dedicated server has none of the client's
 * classes and none of the classes left out of its jar, so the list must be closed: nothing in it may use a client
 * class, a graphics library, or one of the mod's own classes that is not in it too. A class that broke this would
 * compile, pass every other test, work in singleplayer, and fail only on a real dedicated server, when it was loaded.
 * <p>
 * Like {@link LayeringTest} this reads the sources, and counts a class as used wherever its full name appears in code,
 * or its simple name appears in a class of the same package. A class used without ever being named (the type a method
 * returns, a lambda's) is not in the source's text, so the jar as the build makes it is read too: every class name in
 * each compiled class's constant pool, which names every class it can load (review TD14, hole 3). Whether the jar loads
 * on an installed dedicated server is still known only by starting one.
 */
class ServerJarTest {
	private static final String ROOT = "com.comedymonkey.aetheris";
	private static final List<String> NOT_ON_A_SERVER = List.of("net.minecraft.client", "net.neoforged.neoforge.client", "net.neoforged.api.distmarker.OnlyIn",
		"com.mojang.blaze3d", "org.lwjgl", "org.spongepowered.asm");
	private static final Pattern OWN_CLASS = Pattern.compile(Pattern.quote(ROOT) + "([.][a-z][a-z0-9_]*)*[.][A-Z][A-Za-z0-9_]*");

	/** The same, as a compiled class names them. */
	private static final List<String> NOT_ON_A_SERVER_COMPILED = List.of("net/minecraft/client/", "net/neoforged/neoforge/client/",
		"net/neoforged/api/distmarker/OnlyIn", "com/mojang/blaze3d/", "org/lwjgl/", "org/spongepowered/asm/");
	private static final Pattern OWN_CLASS_COMPILED = Pattern.compile("com/comedymonkey/aetheris/[A-Za-z0-9_/$]+");

	private final List<Pattern> taken = new ArrayList<>(), leftOut = new ArrayList<>();

	/** Whether a class, named with dots, goes into the server's jar. */
	private boolean inJar(String className) {
		String path = className.replace('.', '/') + ".class";
		return taken.stream().anyMatch(pattern -> pattern.matcher(path).matches()) && leftOut.stream().noneMatch(pattern -> pattern.matcher(path).matches());
	}

	/** An Ant pattern as a regular expression: two stars for any folders, one for anything within a name. */
	static Pattern pattern(String ant) {
		StringBuilder regex = new StringBuilder();
		for (int i = 0; i < ant.length(); i++) {
			char c = ant.charAt(i);
			if (c == '*' && i + 1 < ant.length() && ant.charAt(i + 1) == '*') {
				regex.append(".*");
				i++;
				// "folder/**/more" also matches "folder/more"
				if (i + 1 < ant.length() && ant.charAt(i + 1) == '/')
					i++;
			} else if (c == '*')
				regex.append("[^/]*");
			else
				regex.append(Pattern.quote(String.valueOf(c)));
		}
		return Pattern.compile(regex.toString());
	}

	@Test
	void theServersJarHoldsEverythingItsClassesUseAndNothingOfTheClients() throws IOException {
		for (String line : Files.readAllLines(Path.of(System.getProperty("aetheris.serverJarList")))) {
			line = line.strip();
			if (line.startsWith("+"))
				taken.add(pattern(line.substring(1).strip()));
			else if (line.startsWith("-"))
				leftOut.add(pattern(line.substring(1).strip()));
		}
		assertFalse(taken.isEmpty(), "the list was read");

		Path sources = Path.of(System.getProperty("aetheris.mainSources"));
		List<Path> files;
		try (Stream<Path> walk = Files.walk(sources)) {
			files = walk.filter(path -> path.toString().endsWith(".java")).toList();
		}
		List<String> all = new ArrayList<>();
		for (Path file : files) {
			String name = sources.relativize(file).toString().replace(java.io.File.separatorChar, '/').replace('/', '.');
			all.add(name.substring(0, name.length() - ".java".length()));
		}

		List<String> wrong = new ArrayList<>();
		int inside = 0;
		for (int i = 0; i < files.size(); i++) {
			String name = all.get(i);
			if (!inJar(name))
				continue;
			inside++;
			String ownPackage = name.substring(0, name.lastIndexOf('.'));
			StringBuilder text = new StringBuilder();
			for (String line : Files.readAllLines(files.get(i))) {
				String code = line.strip();
				// comments may speak of anything
				if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//"))
					continue;
				text.append(code).append('\n');
				for (String absent : NOT_ON_A_SERVER)
					if (code.contains(absent))
						wrong.add(name + " uses " + absent + ", which a dedicated server does not have: " + code);
				for (Matcher named = OWN_CLASS.matcher(code); named.find();)
					if (all.contains(named.group()) && !inJar(named.group()))
						wrong.add(name + " uses " + named.group() + ", which is not in the server's jar: " + code);
			}
			// classes of the same package are used without being imported
			for (String other : all)
				if (!inJar(other) && other.startsWith(ownPackage + ".") && other.indexOf('.', ownPackage.length() + 1) < 0
					&& Pattern.compile("\\b" + Pattern.quote(other.substring(ownPackage.length() + 1)) + "\\b").matcher(text).find())
					wrong.add(name + " uses " + other + ", which is not in the server's jar");
		}
		assertTrue(wrong.isEmpty(), String.join("\n", wrong));

		// the test is only worth having if the list says what it is thought to say
		assertTrue(inside > 20, "the list takes in the far terrain classes: " + inside);
		assertTrue(inJar(ROOT + ".AetherisCommon"), "the server's entry class is in");
		assertTrue(inJar(ROOT + ".far.store.FarStore") && inJar(ROOT + ".integration.far.server.FarServing"), "with the store and the serving");
		assertFalse(inJar(ROOT + ".AetherisMod") || inJar(ROOT + ".integration.AetherisClient"), "the client's entry is out");
		assertFalse(inJar(ROOT + ".far.render.FarMesher") || inJar(ROOT + ".integration.far.net.client.FarClientNet"), "and so is what draws, and the client's end");
	}

	@Test
	void theServersJarAsBuiltNamesNothingItLacks() throws IOException {
		Path built = Path.of(System.getProperty("aetheris.serverJar"));
		assertTrue(Files.isRegularFile(built), "the server's jar was built at " + built);
		List<String> wrong = new ArrayList<>();
		try (java.util.jar.JarFile jar = new java.util.jar.JarFile(built.toFile())) {
			java.util.Set<String> inside = new java.util.HashSet<>();
			for (java.util.zip.ZipEntry entry : java.util.Collections.list(jar.entries()))
				inside.add(entry.getName());
			int classes = 0;
			for (String name : inside) {
				if (!name.endsWith(".class"))
					continue;
				classes++;
				byte[] bytes;
				try (java.io.InputStream in = jar.getInputStream(jar.getEntry(name))) {
					bytes = in.readAllBytes();
				}
				for (String text : constantTexts(bytes)) {
					for (String absent : NOT_ON_A_SERVER_COMPILED)
						if (text.contains(absent))
							wrong.add(name + " names " + text + ", which a dedicated server does not have");
					for (Matcher named = OWN_CLASS_COMPILED.matcher(text); named.find();)
						if (!inside.contains(named.group() + ".class"))
							wrong.add(name + " names " + named.group() + ", which is not in the server's jar");
				}
			}
			assertTrue(classes > 20, "the jar holds the far terrain classes: " + classes);
			assertTrue(inside.contains("com/comedymonkey/aetheris/AetherisCommon.class"), "and the server's entry class");
		}
		assertTrue(wrong.isEmpty(), String.join("\n", wrong));
	}

	/**
	 * The texts of a compiled class's constant pool: the names of the classes it refers to, the descriptors of every
	 * field and method it declares or calls (which name the classes of their parameters and results), its string
	 * constants and the like. Read from the class file's format (The Java Virtual Machine Specification, 4.4).
	 */
	static List<String> constantTexts(byte[] bytes) throws IOException {
		java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes));
		if (in.readInt() != 0xCAFEBABE)
			throw new IOException("not a class file");
		in.readUnsignedShort();
		in.readUnsignedShort();
		int count = in.readUnsignedShort();
		List<String> texts = new ArrayList<>();
		for (int i = 1; i < count; i++) {
			int tag = in.readUnsignedByte();
			switch (tag) {
				case 1 -> texts.add(in.readUTF());
				case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
				case 15 -> {
					in.readUnsignedByte();
					in.readUnsignedShort();
				}
				case 3, 4, 9, 10, 11, 12, 17, 18 -> in.readInt();
				case 5, 6 -> {
					in.readLong();
					// (a long or a double takes two entries)
					i++;
				}
				default -> throw new IOException("constant of unknown kind " + tag);
			}
		}
		return texts;
	}
}
