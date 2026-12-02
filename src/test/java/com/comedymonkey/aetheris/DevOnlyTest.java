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
 * The jars leave the dev tools out (gradle/dev-only.txt; review TD9), while the dev run and these tests have them. A
 * class the jar keeps that used one would compile, pass every test and work in every dev run, and fail only in a
 * player's game, when it was loaded: so nothing outside the list may use anything in it. The frame reaches the tools
 * through integration.DevHooks, which names its dev side only as text, looked up by name.
 * <p>
 * Like {@link ServerJarTest} this reads the sources, and counts a class as used wherever its full name appears in code
 * (not in comments or text in quotes), or its simple name appears in a class of the same package.
 */
class DevOnlyTest {
	private static final String ROOT = "com.comedymonkey.aetheris";
	private static final Pattern OWN_CLASS = Pattern.compile(Pattern.quote(ROOT) + "([.][a-z][a-z0-9_]*)*[.][A-Z][A-Za-z0-9_]*");
	private static final Pattern QUOTED = Pattern.compile("\"(\\\\.|[^\"\\\\])*\"");

	private final List<Pattern> leftOut = new ArrayList<>();
	private final List<String> lines = new ArrayList<>();

	private boolean devOnly(String className) {
		String path = className.replace('.', '/') + ".class";
		return leftOut.stream().anyMatch(pattern -> pattern.matcher(path).matches());
	}

	@Test
	void nothingTheJarsKeepUsesADevToolTheyLeaveOut() throws IOException {
		for (String line : Files.readAllLines(Path.of(System.getProperty("aetheris.devOnlyList")))) {
			line = line.strip();
			if (!line.isEmpty() && !line.startsWith("#")) {
				lines.add(line);
				leftOut.add(ServerJarTest.pattern(line));
			}
		}
		assertFalse(leftOut.isEmpty(), "the list was read");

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
		for (int i = 0; i < files.size(); i++) {
			String name = all.get(i);
			if (devOnly(name))
				continue;
			String ownPackage = name.substring(0, name.lastIndexOf('.'));
			StringBuilder text = new StringBuilder();
			for (String line : Files.readAllLines(files.get(i))) {
				String code = line.strip();
				// comments may speak of anything, and so may text in quotes (DevHooks finds its dev side by name)
				if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//"))
					continue;
				code = QUOTED.matcher(code).replaceAll("\"\"");
				int comment = code.indexOf("//");
				if (comment >= 0)
					code = code.substring(0, comment);
				text.append(code).append('\n');
				for (Matcher named = OWN_CLASS.matcher(code); named.find();)
					if (all.contains(named.group()) && devOnly(named.group()))
						wrong.add(name + " uses " + named.group() + ", which the jars leave out: " + code);
			}
			for (String other : all)
				if (devOnly(other) && other.startsWith(ownPackage + ".") && other.indexOf('.', ownPackage.length() + 1) < 0
					&& Pattern.compile("\\b" + Pattern.quote(other.substring(ownPackage.length() + 1)) + "\\b").matcher(text).find())
					wrong.add(name + " uses " + other + ", which the jars leave out");
		}
		assertTrue(wrong.isEmpty(), String.join("\n", wrong));

		// every line of the list names a class there is, so that a class renamed is not quietly shipped again
		for (String line : lines)
			assertTrue(line.endsWith("$*.class") || all.stream().anyMatch(name -> ServerJarTest.pattern(line).matcher(name.replace('.', '/') + ".class").matches()),
				line + " names no class");
		// and the list says what it is thought to say
		for (String tool : List.of("integration.DevRemote", "integration.DevScreenshots", "integration.DevTools", "far.render.DevFarSource", "gfx.vk.TraceSpike",
			"integration.far.gen.FarGenDev", "gfx.gl46.Gl46Trace"))
			assertTrue(devOnly(ROOT + "." + tool), tool + " is left out");
		assertTrue(devOnly(ROOT + ".integration.DevRemote$Instruction"), "with its nested classes");
		for (String kept : List.of("integration.DevHooks", "integration.AetherisClient", "gfx.vk.TracedSun", "gfx.gl46.Gl46Framebuffers", "far.render.FarTerrainRenderer"))
			assertFalse(devOnly(ROOT + "." + kept), kept + " is kept");
	}

	@Test
	void theHooksLookForTheirDevSideByTheNameItHas() throws IOException {
		Path sources = Path.of(System.getProperty("aetheris.mainSources"));
		String hooks = Files.readString(sources.resolve("com/comedymonkey/aetheris/integration/DevHooks.java"));
		Matcher named = Pattern.compile("String DEV_TOOLS = \"([A-Za-z0-9_.]+)\";").matcher(hooks);
		assertTrue(named.find(), "DevHooks names its dev side");
		String devTools = named.group(1);
		assertTrue(Files.isRegularFile(sources.resolve(devTools.replace('.', '/') + ".java")), devTools + " is a class");
		for (String line : Files.readAllLines(Path.of(System.getProperty("aetheris.devOnlyList"))))
			if (line.strip().equals(devTools.replace('.', '/') + ".class"))
				return;
		throw new AssertionError(devTools + " is not in the list of what the jars leave out");
	}

	@Test
	void farGenerationsMeasuringRunIsStartedByTheNameItHasAndLeftOutOfTheJars() throws Exception {
		// (review TD2: it was wired to nothing; AetherisCommon finds it by name, since the jars leave it out)
		Class<?> run = Class.forName(AetherisCommon.FAR_GEN_TEST);
		assertTrue(java.lang.reflect.Modifier.isStatic(run.getMethod("install").getModifiers()), "a static install()");
		assertTrue(Files.readAllLines(Path.of(System.getProperty("aetheris.devOnlyList"))).contains(AetherisCommon.FAR_GEN_TEST.replace('.', '/') + ".class"),
			"left out of the jars");
	}
}
