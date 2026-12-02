package com.comedymonkey.aetheris.testing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The main sources read as code, for the tests that hold the code to its structure (LayeringTest, PackageLayersTest).
 * Comments may speak of anything, so they are blanked out; string literals are kept, since a class named in a string
 * (to be found by reflection) is used as much as one named in code.
 */
public final class JavaSources {
	public static final String ROOT = "com.comedymonkey.aetheris";
	/** A full name of one of the mod's classes: the package is group 1, less its last dot. */
	private static final Pattern OWN_CLASS = Pattern.compile(Pattern.quote(ROOT) + "((?:\\.[a-z][a-z0-9_]*)*)\\.[A-Z][A-Za-z0-9_]*");

	private JavaSources() {}

	/** The main sources, from the property the build sets. */
	public static Path mainSources() {
		return Path.of(System.getProperty("aetheris.mainSources"));
	}

	/** Every main source file's code (comments blanked), by its path under the sources with forward slashes. */
	public static Map<String, String> code() throws IOException {
		Path sources = mainSources();
		Map<String, String> code = new LinkedHashMap<>();
		try (Stream<Path> walk = Files.walk(sources)) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).sorted().toList())
				code.put(sources.relativize(file).toString().replace('\\', '/'), withoutComments(Files.readString(file)));
		}
		return code;
	}

	/**
	 * The package a source file is in, from its path: "terrain" for com/comedymonkey/aetheris/terrain/X.java, "" for the
	 * root package.
	 */
	public static String packageOf(String path) {
		String inRoot = path.substring(ROOT.length() + 1);
		int last = inRoot.lastIndexOf('/');
		return last < 0 ? "" : inRoot.substring(0, last).replace('/', '.');
	}

	/** The packages of the mod's own classes that {@code code} names in full ("" for the root package). */
	public static java.util.Set<String> packagesNamed(String code) {
		java.util.Set<String> named = new java.util.TreeSet<>();
		for (Matcher m = OWN_CLASS.matcher(code); m.find();)
			named.add(m.group(1).isEmpty() ? "" : m.group(1).substring(1));
		return named;
	}

	/**
	 * The source with every comment's characters made spaces, line breaks kept so that lines still number as they did.
	 * String and character literals and text blocks are left as they are.
	 */
	public static String withoutComments(String source) {
		StringBuilder out = new StringBuilder(source.length());
		int i = 0, n = source.length();
		while (i < n) {
			char c = source.charAt(i);
			if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
				while (i < n && source.charAt(i) != '\n' && source.charAt(i) != '\r') {
					out.append(' ');
					i++;
				}
			} else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
				int end = source.indexOf("*/", i + 2);
				end = end < 0 ? n : end + 2;
				for (; i < end; i++)
					out.append(source.charAt(i) == '\n' || source.charAt(i) == '\r' ? source.charAt(i) : ' ');
			} else if (source.startsWith("\"\"\"", i)) {
				int end = source.indexOf("\"\"\"", i + 3);
				end = end < 0 ? n : end + 3;
				out.append(source, i, end);
				i = end;
			} else if (c == '"' || c == '\'') {
				out.append(c);
				i++;
				while (i < n && source.charAt(i) != c && source.charAt(i) != '\n') {
					if (source.charAt(i) == '\\' && i + 1 < n) {
						out.append(source.charAt(i));
						i++;
					}
					out.append(source.charAt(i));
					i++;
				}
				if (i < n) {
					out.append(source.charAt(i));
					i++;
				}
			} else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}
}
