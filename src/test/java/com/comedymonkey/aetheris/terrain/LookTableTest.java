package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.GlslCompiling;
import com.comedymonkey.aetheris.testing.JavaSources;

/**
 * The look's grade undone by a table where the float scene holds light (review SH15's cost; LookTable,
 * lib/screen_fit.glsl, lookUngradeTable): the table is where the passes read it, at a texture unit no pass that reads it
 * uses for anything else, and every draw of such a pass binds it. A draw that did not would read whatever was left at
 * the unit, and the renderer's tests run with the float scene holding light off (build.gradle), so no draw of these
 * passes is made by them: the draws are held to it by their code instead, as it reads.
 */
class LookTableTest {
	private static final Pattern SAMPLER = Pattern.compile("layout\\s*\\(\\s*binding\\s*=\\s*(\\w+)\\s*\\)\\s*uniform\\s+\\w*sampler\\w*\\s+(\\w+)");
	private static final Pattern DEFINE = Pattern.compile("#\\s*define\\s+(\\w+)\\s+(\\d+)");

	/** The shader and the class agree on the table's size and unit. */
	@Test
	void theShaderAndTheClassAgree() throws IOException {
		String fit = Files.readString(GlslCompiling.ROOT.resolve("lib/screen_fit.glsl"));
		assertTrue(fit.contains("const int LOOK_TABLE_SIZE = " + LookTable.SIZE + ";"), "lib/screen_fit.glsl's LOOK_TABLE_SIZE is LookTable.SIZE");
		Matcher sampler = SAMPLER.matcher(fit);
		List<String> found = new ArrayList<>();
		while (sampler.find())
			found.add(sampler.group(2) + " at " + sampler.group(1));
		assertEquals(List.of("uLookTable at " + LookTable.UNIT), found, "lib/screen_fit.glsl's one sampler is the table, at LookTable.UNIT");
	}

	/**
	 * No shader file but lib/screen_fit.glsl names a sampler at the table's unit, nor a unit given by a define of that value
	 * (FAR_SHADOW_UNIT and the like), and none of the units the classes give their passes by a constant is it.
	 */
	@Test
	void theTablesUnitIsUsedByNothingElse() throws IOException {
		Map<String, Set<String>> byUnit = new TreeMap<>();
		try (Stream<Path> walk = Files.walk(GlslCompiling.ROOT)) {
			for (Path file : walk.filter(Files::isRegularFile).toList()) {
				String name = GlslCompiling.ROOT.relativize(file).toString().replace('\\', '/');
				String text = Files.readString(file);
				Map<String, String> defined = new HashMap<>();
				for (Matcher define = DEFINE.matcher(text); define.find();) {
					defined.putIfAbsent(define.group(1), define.group(2));
					if (define.group(1).endsWith("UNIT"))
						assertNotEquals(String.valueOf(LookTable.UNIT), define.group(2), name + " gives " + define.group(1) + " the table's unit");
				}
				for (Matcher sampler = SAMPLER.matcher(text); sampler.find();)
					byUnit.computeIfAbsent(defined.getOrDefault(sampler.group(1), sampler.group(1)), unit -> new TreeSet<>()).add(name + " " + sampler.group(2));
			}
		}
		assertEquals(Set.of("lib/screen_fit.glsl uLookTable"), byUnit.get(String.valueOf(LookTable.UNIT)), "only the table is at unit " + LookTable.UNIT + ": " + byUnit);
		for (int unit : new int[] {TextureUnits.Forward.SHADOW_FAR_MAP, TextureUnits.Foreign.SHADOW_FAR_MAP})
			assertNotEquals(LookTable.UNIT, unit, "a far shadow map's unit is the table's");
	}

	/** What starts a draw of a pass, in the code: the device's calls, and the renderer's own that end in them. */
	private static final Pattern DRAW = Pattern.compile("\\b(drawFullscreen|drawFullscreenBlended|drawFullscreenWithin|drawIndexedIndirect\\w*|submit)\\s*\\(");
	/** The fragment shader a program is built from. */
	private static final Pattern FRAGMENT = Pattern.compile("\"(\\w+/\\w+\\.frag)\"");
	/** What builds a program for the float scene holding light (TerrainRenderer.withSceneLight, directly or as the switches choose). */
	private static final Pattern FOR_LIGHT = Pattern.compile("\\b(withScene|withSceneLight|forwardSceneDefines|sceneProgram)\\s*\\(");
	private static final Pattern ASSIGNED = Pattern.compile("(?:this\\.)?(\\w+)\\s*=(?!=)");
	/** A pass's Nether variant, built for drawing in a field's program's place (NetherAtmosphere.register, swap). */
	private static final Pattern NETHER_VARIANT = Pattern.compile("\\b(?:nether|end)\\.register\\((\\w+),");

	/**
	 * Every program built for the float scene holding light from a shader that includes lib/screen_fit.glsl is drawn with the
	 * table bound: each statement that draws it passes its textures through LookTable.with. Two hand the program or the
	 * textures on to another class, and are followed there: the sky (TerrainRenderer.drawSky gives SkyCover.drawSky the
	 * program as {@code whole}), and the moving structures' blended quads (MovingStructures.drawBlended draws with the
	 * textures the terrain's blended pass gives it, which TerrainRenderer passes through LookTable.with).
	 */
	@Test
	void everyPassThatReadsTheTableIsDrawnWithItBound() throws IOException {
		Map<String, String> code = JavaSources.code();
		Map<String, Set<String>> programs = new TreeMap<>();
		Map<String, Boolean> readsTable = new HashMap<>();
		for (Map.Entry<String, String> file : code.entrySet()) {
			if (file.getKey().endsWith("/LookTable.java"))
				continue;
			for (String statement : file.getValue().split(";")) {
				if (!statement.contains("createProgram(") && !statement.contains("sceneProgram("))
					continue;
				Matcher fragment = FRAGMENT.matcher(statement);
				if (!fragment.find() || !FOR_LIGHT.matcher(statement).find())
					continue;
				if (!readsTable.computeIfAbsent(fragment.group(1), LookTableTest::includesScreenFit))
					continue;
				// (a pass's Nether variant, NetherAtmosphere, is drawn in its place, by the same draw: it stands for that field; and
				// its End variant, EndAtmosphere, likewise)
				Matcher registered = NETHER_VARIANT.matcher(statement);
				if (registered.find()) {
					programs.computeIfAbsent(file.getKey(), key -> new TreeSet<>()).add(registered.group(1));
					continue;
				}
				Matcher assigned = ASSIGNED.matcher(statement);
				assertTrue(assigned.find(), "a program built for the float scene is kept in a field: " + statement.strip());
				programs.computeIfAbsent(file.getKey(), key -> new TreeSet<>()).add(assigned.group(1));
			}
		}
		// (the scan finds what is known to be there, so that it is seen to work)
		assertEquals(Map.of(
			path("TerrainRenderer"), Set.of("forwardSceneProgram", "resolveSceneProgram", "resolveSceneStraightProgram", "resolveSceneNoHeatProgram", "skySceneProgram", "cloudsSceneProgram", "fitProgram", "airOverSceneProgram", "blitSceneProgram"),
			path("PostChain"), Set.of("foreignLightSceneProgram", "bloomCompositeSceneProgram", "takeBackProgram", "fittedCopyProgram", "fittedBothProgram", "unfitProgram",
				"historySceneProgram", "finishProgram", "finishLightProgram"),
			path("SkyCover"), Set.of("skyScene", "fillScene"),
			path("MovingStructures"), Set.of("forwardSceneProgram")), programs, "the programs that read the table, as they are built");
		// the sky's hand-off: SkyCover draws the program TerrainRenderer gives it as whole
		assertTrue(statements(code, "TerrainRenderer", "skyCover.drawSky(").stream().allMatch(call -> call.contains("skySceneProgram")),
			"TerrainRenderer gives SkyCover.drawSky the sky built for the float scene");
		programs.get(path("SkyCover")).add("whole");
		// the moving structures' hand-off: they draw with the textures the terrain's blended pass gives them
		List<String> structures = statements(code, "TerrainRenderer", "structures.drawBlended(");
		assertEquals(1, structures.size(), "the moving structures' blended quads are drawn from one place");
		assertTrue(structures.get(0).contains("lookTable.with("), "TerrainRenderer gives MovingStructures.drawBlended the table: " + structures.get(0).strip());

		Map<String, Integer> drawn = new TreeMap<>();
		drawn.put(path("TerrainRenderer") + " skySceneProgram", 0); // (drawn by SkyCover, as whole)
		for (Map.Entry<String, Set<String>> file : programs.entrySet())
			for (String statement : code.get(file.getKey()).split(";")) {
				if (!DRAW.matcher(statement).find())
					continue;
				for (String program : file.getValue()) {
					if (!Pattern.compile("\\b" + program + "\\b").matcher(statement).find())
						continue;
					drawn.merge(file.getKey() + " " + program, 1, Integer::sum);
					if (file.getKey().equals(path("MovingStructures")))
						continue; // (its textures are drawBlended's, followed above)
					assertTrue(statement.contains("lookTable.with("), file.getKey() + ": " + program + " is drawn with the table bound: " + statement.strip());
				}
			}
		for (Map.Entry<String, Set<String>> file : programs.entrySet())
			for (String program : file.getValue())
				assertTrue(drawn.containsKey(file.getKey() + " " + program), file.getKey() + ": " + program + " is drawn somewhere the scan sees: " + drawn);
	}

	private static String path(String name) {
		return "com/comedymonkey/aetheris/terrain/" + name + ".java";
	}

	private static List<String> statements(Map<String, String> code, String name, String containing) {
		List<String> found = new ArrayList<>();
		for (String statement : code.get(path(name)).split(";"))
			if (statement.contains(containing))
				found.add(statement);
		assertFalse(found.isEmpty(), name + " has " + containing);
		return found;
	}

	/** Whether a shader file, with what it includes, includes lib/screen_fit.glsl (whatever its defines: the includes are made whatever they say). */
	private static boolean includesScreenFit(String fragment) {
		return GlslPreprocessor.process(fragment, GlslCompiling.FILES, TerrainRenderer.withSceneLight(Map.of())).source().contains("uniform sampler2D uLookTable");
	}
}
