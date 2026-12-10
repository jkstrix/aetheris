package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The texture units named in TextureUnits are the shaders' own (review TR13). Each pass is built as its class builds it
 * (the file through the engine's preprocessor, with each set of defines a switch gives it) and then preprocessed by the
 * compiler, so that what is read is exactly what the driver compiles: the defines' numbers put in (FAR_SHADOW_UNIT,
 * LIGHTMAP_ENDS) and the parts the defines leave out taken out. Then every sampler the pass declares, in its own file or a
 * library it includes, is named, at the unit the shader gives it; every name is declared by some build of its pass; no
 * two samplers of one pass share a unit; and no two names of one class do.
 */
class TextureUnitsTest {
	private static final Pattern SAMPLER = Pattern.compile("layout\\s*\\(\\s*binding\\s*=\\s*(\\d+)\\s*\\)\\s*uniform\\s+(?:(?:lowp|mediump|highp)\\s+)?[iu]?sampler\\w*\\s+(\\w+)\\s*;");
	private static final Pattern BUFFER = Pattern.compile("layout\\s*\\(\\s*std430\\s*,\\s*binding\\s*=\\s*(\\d+)\\s*\\)\\s*readonly\\s+buffer\\s+(\\w+)");
	/** A shader file named in the code: a program built from it. */
	private static final Pattern FILE = Pattern.compile("\"(\\w+/\\w+\\.(?:vert|frag|comp))\"");

	/** One stage of a pass: the file and the defines it is built with. */
	private record Stage(String path, Map<String, String> defines) {}

	/** A pass as one of its builds makes it: its stages. */
	private record Build(List<Stage> stages) {}

	private static Build build(Object... pathsAndDefines) {
		List<Stage> stages = new ArrayList<>();
		for (int i = 0; i < pathsAndDefines.length; i++) {
			String path = (String) pathsAndDefines[i];
			@SuppressWarnings("unchecked")
			Map<String, String> defines = i + 1 < pathsAndDefines.length && pathsAndDefines[i + 1] instanceof Map<?, ?> map ? (Map<String, String>) map : Map.of();
			if (i + 1 < pathsAndDefines.length && pathsAndDefines[i + 1] instanceof Map<?, ?>)
				i++;
			stages.add(new Stage(path, defines));
		}
		return new Build(stages);
	}

	private static Map<String, String> light(Map<String, String> defines) {
		return TerrainRenderer.withSceneLight(defines);
	}

	private static Map<String, String> floated(Map<String, String> defines) {
		return TerrainRenderer.withSceneFloat(defines);
	}

	private static Map<String, String> with(Map<String, String> defines, String... more) {
		Map<String, String> all = new HashMap<>(defines);
		for (int i = 0; i < more.length; i += 2)
			all.put(more[i], more[i + 1]);
		return all;
	}

	/** Each class of TextureUnits, and the builds of its pass: as the classes build them, with each switch that changes them. */
	private static Map<Class<?>, List<Build>> passes() {
		Map<Class<?>, List<Build>> passes = new LinkedHashMap<>();
		Map<String, String> farShadows = Map.of("FAR_SHADOWS", "");
		passes.put(TextureUnits.Resolve.class, List.of(build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", farShadows),
			build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", with(farShadows, "FAR_SHADOWS_NEAR", "32")),
			build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", with(farShadows, "OUTLINE_AMBIENT", "")),
			build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", with(farShadows, "LINEAR_DISTANCE", "")),
			build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", floated(farShadows)),
			build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "terrain/resolve.frag", light(farShadows)),
			// (its Nether variants: NetherAtmosphere)
			build("lib/fullscreen.vert", NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE), "terrain/resolve.frag",
				NetherAtmosphere.defines(farShadows, NetherAtmosphere.resolveParts())),
			build("lib/fullscreen.vert", NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE), "terrain/resolve.frag",
				NetherAtmosphere.defines(light(farShadows), NetherAtmosphere.resolveParts())),
			// (and its End variants: EndAtmosphere)
			build("lib/fullscreen.vert", EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE), "terrain/resolve.frag",
				EndAtmosphere.defines(farShadows, EndAtmosphere.resolveParts())),
			build("lib/fullscreen.vert", EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE), "terrain/resolve.frag",
				EndAtmosphere.defines(light(farShadows), EndAtmosphere.resolveParts()))));
		Map<String, String> forwardFar = Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", Integer.toString(TextureUnits.Forward.SHADOW_FAR_MAP));
		passes.put(TextureUnits.Forward.class, List.of(build("terrain/forward.vert", "terrain/forward.frag"), build("structure/forward.vert", "terrain/forward.frag"),
			build("terrain/forward.vert", "terrain/forward.frag", Map.of("SEARCH_AS_BEFORE", "")), build("terrain/forward.vert", "terrain/forward.frag", forwardFar),
			build("terrain/forward.vert", TerrainRenderer.withLivingWater(Map.of()), "terrain/forward.frag", TerrainRenderer.withLivingWater(TerrainRenderer.forwardDefines())),
			build("structure/forward.vert", "terrain/forward.frag", with(forwardFar, "FAR_SHADOWS_NEAR", "32")),
			build("terrain/forward.vert", "terrain/forward.frag", floated(Map.of())), build("terrain/forward.vert", "terrain/forward.frag", light(Map.of())),
			build("terrain/forward.vert", "terrain/forward.frag", light(Map.of("SCENE_GLASS_FINISHED", ""))),
			build("terrain/forward.vert", EndAtmosphere.defines(Map.of()), "terrain/forward.frag", EndAtmosphere.defines(TerrainRenderer.forwardDefines(), EndAtmosphere.lightingParts())),
			build("terrain/forward.vert", EndAtmosphere.defines(Map.of()), "terrain/forward.frag",
				EndAtmosphere.defines(TerrainRenderer.forwardSceneDefines(TerrainRenderer.forwardDefines()), EndAtmosphere.lightingParts()))));
		passes.put(TextureUnits.Gbuffer.class, List.of(build("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""), "terrain/gbuffer.frag"),
			build("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""), "terrain/gbuffer.frag", Map.of("LAVA_FALL", "")),
			// (as the terrain's is built: with the light a texture's glowing parts lend the rest of it, and its atlas)
			build("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""), "terrain/gbuffer.frag", TerrainRenderer.gbufferDefines(Map.of())),
			build("terrain/gbuffer.vert", Map.of("SECTION_TABLE", ""), "terrain/gbuffer.frag", TerrainRenderer.gbufferDefines(Map.of("NO_DISCARD", ""))),
			build("structure/gbuffer.vert", "terrain/gbuffer.frag"), build("terrain/shadow.vert", Map.of("SECTION_TABLE", ""), "terrain/shadow.frag"),
			build("structure/shadow.vert", "terrain/shadow.frag")));
		passes.put(TextureUnits.SeeThrough.class, List.of(build("terrain/forward.vert", "trace/seethrough.frag"), build("structure/forward.vert", "trace/seethrough.frag"),
			build("terrain/forward.vert", "trace/water.frag")));
		Map<String, String> foreignFar = Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", Integer.toString(TextureUnits.Foreign.SHADOW_FAR_MAP));
		List<Build> foreign = new ArrayList<>();
		for (Map<String, String> defines : List.of(Map.<String, String>of(), Map.of("LIGHT_AROUND", ""), Map.of("FOREIGN_COPY", ""), Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", ""),
			foreignFar, with(foreignFar, "FAR_SHADOWS_NEAR", "32"), floated(Map.of()), light(Map.of()), light(Map.of("LIGHT_AROUND", ""))))
			foreign.add(build("lib/fullscreen.vert", TerrainRenderer.LIGHTING_TRIANGLE, "foreign/light.frag", defines));
		for (Map<String, String> defines : List.of(foreignFar, light(Map.of("LIGHT_AROUND", ""))))
			foreign.add(build("lib/fullscreen.vert", EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE), "foreign/light.frag", EndAtmosphere.defines(defines, EndAtmosphere.resolveParts())));
		passes.put(TextureUnits.Foreign.class, foreign);
		passes.put(TextureUnits.ForeignCopy.class, List.of(build("lib/fullscreen.vert", "foreign/copy.frag")));
		passes.put(TextureUnits.LightAround.class, List.of(build("lib/fullscreen.vert", "foreign/light_around.frag")));
		passes.put(TextureUnits.LightAroundSpread.class,
			List.of(build("foreign/light_around.frag", Map.of("ACROSS", "")), build("foreign/light_around.frag", Map.of("DOWN", ""))));
		passes.put(TextureUnits.TakeBack.class, List.of(build("foreign/take_back.frag", floated(Map.of())), build("foreign/take_back.frag", light(Map.of())),
			build("foreign/take_back.frag", light(Map.of("SCENE_FINISH", ""))),
			build("foreign/take_back.frag", NetherAtmosphere.defines(light(Map.of("SCENE_FINISH", "")), NetherAtmosphere.gradeParts())),
			build("foreign/take_back.frag", EndAtmosphere.defines(light(Map.of("SCENE_FINISH", "")), EndAtmosphere.gradeParts()))));
		passes.put(TextureUnits.Volumetric.class, List.of(build("sky/volumetric.frag"), build("sky/volumetric.frag", Map.of("HAZE_FROM_SKY", "")),
			build("sky/volumetric.frag", floated(Map.of())), build("sky/volumetric.frag", TerrainRenderer.airDefines()),
			build("sky/volumetric.frag", floated(TerrainRenderer.airDefines())), build("sky/volumetric.frag", NetherAtmosphere.airDefines()),
			build("sky/volumetric.frag", floated(NetherAtmosphere.airDefines())), build("sky/volumetric.frag", EndAtmosphere.airDefines()),
			build("sky/volumetric.frag", floated(EndAtmosphere.airDefines()))));
		passes.put(TextureUnits.AirOver.class, List.of(build("sky/air_over.frag"), build("sky/air_over.frag", light(Map.of())),
			build("sky/air_over.frag", NetherAtmosphere.defines(Map.of(), NetherAtmosphere.airOverParts())),
			build("sky/air_over.frag", NetherAtmosphere.defines(light(Map.of()), NetherAtmosphere.airOverParts())),
			build("sky/air_over.frag", EndAtmosphere.defines(Map.of(), EndAtmosphere.airOverParts())),
			build("sky/air_over.frag", EndAtmosphere.defines(light(Map.of()), EndAtmosphere.airOverParts()))));
		passes.put(TextureUnits.Blit.class, List.of(build("util/blit.frag"), build("util/blit.frag", light(Map.of()))));
		passes.put(TextureUnits.Clouds.class, List.of(build("sky/clouds.frag"), build("sky/clouds.frag", Map.of("CLOUDS_HASHED", "")), build("sky/clouds.frag", floated(Map.of())),
			build("sky/clouds.frag", light(Map.of())), build("sky/clouds.frag", light(Map.of("CLOUDS_HASHED", ""))), build("sky/clouds.frag", Map.of("CLOUD_SQUARES", "")),
			build("sky/clouds.frag", floated(Map.of("CLOUD_SQUARES", ""))), build("sky/clouds.frag", light(Map.of("CLOUD_SQUARES", "")))));
		passes.put(TextureUnits.CloudSquares.class, List.of(build("sky/cloud_squares.frag")));
		passes.put(TextureUnits.Sky.class, List.of(build("sky/sky.frag"), build("sky/sky.frag", Map.of("SKY_SKIPS", "")), build("sky/sky.frag", Map.of("SKY_FILL", "")),
			build("sky/sky.frag", light(Map.of("SKY_SKIPS", ""))), build("sky/sky.frag", light(Map.of("SKY_FILL", ""))),
			build("lib/fullscreen.vert", EndAtmosphere.defines(Map.of()), "sky/sky.frag", EndAtmosphere.defines(TerrainRenderer.skyDefines(Map.of()), EndAtmosphere.skyParts())),
			build("lib/fullscreen.vert", EndAtmosphere.defines(Map.of()), "sky/sky.frag", EndAtmosphere.defines(light(TerrainRenderer.skyDefines(Map.of())), EndAtmosphere.skyParts()))));
		passes.put(TextureUnits.SkyMarks.class, List.of(build("sky/sky_cover.frag")));
		passes.put(TextureUnits.Cull.class, List.of(build("cull/sections.comp", CulledLists.defines()), build("cull/parts.comp")));
		passes.put(TextureUnits.Pyramid.class, List.of(build("cull/pyramid.comp")));
		passes.put(TextureUnits.Motion.class, List.of(build("upscale/motion.frag")));
		passes.put(TextureUnits.MotionView.class, List.of(build("upscale/motion_view.frag")));
		passes.put(TextureUnits.Copy.class, List.of(build("util/copy.frag")));
		passes.put(TextureUnits.HandShown.class, List.of(build("lib/fullscreen.vert", "foreign/hand_shown.frag")));
		passes.put(TextureUnits.EndFarHaze.class, List.of(build("lib/fullscreen.vert", EndAtmosphere.defines(Map.of()), "end/far_haze.frag", EndAtmosphere.farHazeDefines()),
			build("lib/fullscreen.vert", EndAtmosphere.defines(Map.of()), "end/far_haze.frag", light(EndAtmosphere.farHazeDefines()))));
		passes.put(TextureUnits.Fit.class, List.of(build("util/fit.frag", floated(Map.of())), build("util/fit.frag", light(Map.of())),
			build("util/fit.frag", NetherAtmosphere.defines(light(Map.of()), NetherAtmosphere.gradeParts())),
			build("util/fit.frag", EndAtmosphere.defines(light(Map.of()), EndAtmosphere.gradeParts())),
			// (the finishing of what DLSS Ray Reconstruction made: PostChain.finishLight)
			build("util/fit.frag", light(Map.of("FINISH_LIGHT", ""))),
			build("util/fit.frag", NetherAtmosphere.defines(light(Map.of("FINISH_LIGHT", "")), NetherAtmosphere.gradeParts())),
			build("util/fit.frag", EndAtmosphere.defines(light(Map.of("FINISH_LIGHT", "")), EndAtmosphere.gradeParts()))));
		passes.put(TextureUnits.SceneConvert.class, List.of(build("util/scene_convert.frag", light(Map.of())), build("util/scene_convert.frag", light(Map.of("SCENE_GLASS_FINISHED", ""))),
			build("util/scene_convert.frag", light(Map.of("UNFIT", ""))), build("util/scene_convert.frag", light(Map.of("HISTORY", "")))));
		passes.put(TextureUnits.BloomBright.class, List.of(build("bloom/bright.frag"), build("bloom/bright.frag", light(Map.of()))));
		passes.put(TextureUnits.BloomBlur.class, List.of(build("bloom/blur.frag"), build("bloom/blur.frag", Map.of("HORIZONTAL", ""))));
		passes.put(TextureUnits.BloomComposite.class, List.of(build("bloom/composite.frag"), build("bloom/composite.frag", floated(Map.of())),
			build("bloom/composite.frag", light(Map.of())), build("bloom/glow_aside.frag")));
		passes.put(TextureUnits.SignText.class, List.of(build("text/prepared.vert", "text/prepared.frag")));
		passes.put(TextureUnits.TraceDepth.class, List.of(build("trace/depth.comp")));
		passes.put(TextureUnits.TraceMirror.class, List.of(build("trace/mirror.comp")));
		passes.put(TextureUnits.TraceLate.class, List.of(build("trace/late.comp")));
		passes.put(TextureUnits.SteadySun.class, List.of(build("trace/denoise.frag"), build("trace/steady_sun.comp")));
		passes.put(TextureUnits.Bounce.class, List.of(build("trace/bounce.frag"), build("trace/bounce.comp"), build("trace/bounce.comp", Map.of("STEADY", ""))));
		passes.put(TextureUnits.Lamps.class, List.of(build("trace/lamps.comp"), build("trace/lamps.comp", Map.of("STEADY", ""))));
		passes.put(TextureUnits.SteadyDistance.class, List.of(build("trace/steady_distance.frag")));
		passes.put(TextureUnits.NetherHeat.class, List.of(build("nether/heat.comp"), build("lib/fullscreen.vert", "nether/heat.frag")));
		passes.put(TextureUnits.WaterRipples.class, List.of(build("water/ripples.comp"), build("lib/fullscreen.vert", "water/ripples.frag")));
		passes.put(TextureUnits.WaterFoam.class, List.of(build("water/foam.comp"), build("lib/fullscreen.vert", "water/foam.frag")));
		return passes;
	}

	/** The passes the terrain package builds that read no texture at all. */
	private static final List<Build> READING_NONE = List.of(build("lib/fullscreen.vert"), build("sky/cloud_pattern.frag"),
		build("util/look_table.frag", light(Map.of("LOOK_TABLE_FILL", ""))), build("trace/sunmap.frag", Map.of("MAP_SIZE", "2048", "MAP_DEPTH", "512.0")));

	@Test
	void everySamplerOfEveryPassIsNamedAtItsUnitAndNoTwoShareOne() throws ReflectiveOperationException {
		GlslCompiling.ready();
		Map<String, Integer> shared = units(TextureUnits.class);
		for (Map.Entry<Class<?>, List<Build>> pass : passes().entrySet()) {
			String name = pass.getKey().getSimpleName();
			Map<String, Integer> named = units(pass.getKey());
			Set<String> declared = new TreeSet<>();
			for (Build build : pass.getValue()) {
				Map<String, Integer> samplers = samplers(build);
				Map<Integer, String> byUnit = new TreeMap<>();
				for (Map.Entry<String, Integer> sampler : samplers.entrySet()) {
					String constant = constant(sampler.getKey());
					Integer unit = named.containsKey(constant) ? named.get(constant) : shared.get(constant);
					assertTrue(unit != null, name + " " + build + ": " + sampler.getKey() + " is not named (TextureUnits." + name + "." + constant + ")");
					assertEquals(sampler.getValue(), unit, name + "." + constant + " is " + sampler.getKey() + "'s unit in " + build);
					String other = byUnit.put(sampler.getValue(), sampler.getKey());
					assertTrue(other == null, build + ": " + other + " and " + sampler.getKey() + " are both at unit " + sampler.getValue());
					declared.add(constant);
				}
			}
			for (String constant : named.keySet())
				assertTrue(declared.contains(constant), name + "." + constant + " is declared by no build of its pass: " + declared);
			assertEquals(named.size(), new TreeSet<>(named.values()).size(), name + ": no two names share a unit: " + named);
		}
		for (Build build : READING_NONE)
			assertEquals(Map.of(), samplers(build), build + " reads no texture");
	}

	@Test
	void everyClassIsHeldAndEveryShaderTheTerrainBuildsIsInAPass() throws IOException {
		Set<Class<?>> held = passes().keySet();
		for (Class<?> nested : TextureUnits.class.getDeclaredClasses())
			assertTrue(held.contains(nested), "TextureUnits." + nested.getSimpleName() + " is held to its shaders here");
		Set<String> covered = new TreeSet<>();
		for (List<Build> builds : passes().values())
			for (Build build : builds)
				build.stages().forEach(stage -> covered.add(stage.path()));
		READING_NONE.forEach(build -> build.stages().forEach(stage -> covered.add(stage.path())));
		Set<String> built = new TreeSet<>();
		try (Stream<Path> walk = Files.list(terrainSources())) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList())
				for (Matcher found = FILE.matcher(Files.readString(file)); found.find();)
					built.add(found.group(1));
		}
		built.removeAll(covered);
		assertEquals(Set.of(), built, "shader files the terrain package builds that no pass here holds");
	}

	/**
	 * Every unit bound through the kept bindings is given by its name in TextureUnits, and is one of the sixteen PassBindings
	 * keeps for each user of them.
	 */
	@Test
	void theUnitsBoundThroughTheKeptBindingsAreNamedAndBelowSixteen() throws IOException, ReflectiveOperationException {
		Pattern bound = Pattern.compile("bound\\(PassBindings\\.FOR_\\w+,\\s*([^,]+),");
		Pattern name = Pattern.compile("TextureUnits\\.(\\w+)\\.(\\w+)");
		int found = 0;
		try (Stream<Path> walk = Files.list(terrainSources())) {
			for (Path file : walk.filter(path -> path.toString().endsWith(".java")).toList())
				for (Matcher binding = bound.matcher(Files.readString(file)); binding.find(); found++) {
					Matcher named = name.matcher(binding.group(1).strip());
					assertTrue(named.matches(), file.getFileName() + ": " + binding.group() + " gives its unit by a name of TextureUnits");
					Field field = Class.forName(TextureUnits.class.getName() + "$" + named.group(1)).getDeclaredField(named.group(2));
					field.setAccessible(true);
					int unit = field.getInt(null);
					assertTrue(unit >= 0 && unit < 16, file.getFileName() + ": " + binding.group() + " is unit " + unit);
				}
		}
		assertTrue(found > 50, "found the kept bindings: " + found);
	}

	/**
	 * The far shadow map's units in the blended pass and the relight are those TraceShaderTest and SceneFloatTest build the
	 * passes with (15 and 13), and the lighting pass's is the one lib/lighting.glsl gives FAR_SHADOW_UNIT when not told.
	 */
	@Test
	void theFarShadowMapsUnitsAreThoseThePassesAreTestedWith() {
		assertEquals(15, TextureUnits.Forward.SHADOW_FAR_MAP);
		assertEquals(13, TextureUnits.Foreign.SHADOW_FAR_MAP);
		assertEquals(13, TextureUnits.Resolve.SHADOW_FAR_MAP);
		assertEquals(Map.of("LIGHTMAP_ENDS", Integer.toString(TextureUnits.LIGHTING_LIGHTMAP)), TerrainRenderer.LIGHTING_TRIANGLE);
	}

	/**
	 * Where one list of textures is drawn with two passes, the unit it is bound at is the same in both: the light in the
	 * air laid over the float scene, by depth (sky/air_over.frag) or by a stretch (util/blit.frag).
	 */
	@Test
	void aListDrawnWithTwoPassesHasTheSameUnitsInBoth() {
		assertEquals(TextureUnits.AirOver.SCENE, TextureUnits.Blit.SCENE);
	}

	/**
	 * The storage buffers of the terrain's own draws (the draws, the sections, the moving structures' draws and the quads'
	 * records: TerrainVertex.RECORDS_BINDING) are at bindings of their own in every pass that reads them, as the shaders
	 * declare them.
	 */
	@Test
	void theTerrainsStorageBuffersShareNoBinding() {
		GlslCompiling.ready();
		for (Build build : List.of(build("terrain/gbuffer.vert", Map.of("SECTION_TABLE", "")), build("terrain/shadow.vert", Map.of("SECTION_TABLE", "")),
			build("terrain/forward.vert"), build("structure/gbuffer.vert"), build("structure/shadow.vert"), build("structure/forward.vert"))) {
			Map<Integer, String> byBinding = new TreeMap<>();
			for (Stage stage : build.stages()) {
				for (Matcher buffer = BUFFER.matcher(preprocessed(stage)); buffer.find();) {
					String other = byBinding.put(Integer.parseInt(buffer.group(1)), buffer.group(2));
					assertTrue(other == null || other.equals(buffer.group(2)), build + ": " + other + " and " + buffer.group(2) + " at binding " + buffer.group(1));
				}
			}
			assertTrue(byBinding.containsValue("QuadRecords"), build + " reads the quads' records: " + byBinding);
			byBinding.forEach((binding, block) -> {
				if (block.equals("QuadRecords"))
					assertEquals(TerrainVertex.RECORDS_BINDING, binding.intValue(), "the quads' records are at TerrainVertex.RECORDS_BINDING");
			});
		}
	}

	private static Path terrainSources() {
		return Path.of(System.getProperty("aetheris.mainSources")).resolve("com/comedymonkey/aetheris/terrain");
	}

	/** A class's units by name: its static int constants. */
	private static Map<String, Integer> units(Class<?> type) throws IllegalAccessException {
		Map<String, Integer> units = new TreeMap<>();
		for (Field field : type.getDeclaredFields())
			if (Modifier.isStatic(field.getModifiers()) && field.getType() == int.class) {
				field.setAccessible(true);
				units.put(field.getName(), field.getInt(null));
			}
		return units;
	}

	/** A sampler's name as TextureUnits names it: {@code uShadowNear} is {@code SHADOW_NEAR}. */
	static String constant(String sampler) {
		String bare = sampler.startsWith("u") ? sampler.substring(1) : sampler;
		return bare.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(java.util.Locale.ROOT);
	}

	/** The samplers a build of a pass declares, in all its stages, and the unit of each. */
	private static Map<String, Integer> samplers(Build build) {
		Map<String, Integer> samplers = new TreeMap<>();
		for (Stage stage : build.stages())
			for (Matcher sampler = SAMPLER.matcher(preprocessed(stage)); sampler.find();) {
				Integer before = samplers.put(sampler.group(2), Integer.parseInt(sampler.group(1)));
				assertTrue(before == null || before == Integer.parseInt(sampler.group(1)), build + ": " + sampler.group(2) + " is at two units");
			}
		return samplers;
	}

	private static final Map<Stage, String> PREPROCESSED = new HashMap<>();

	/** A stage as the engine's preprocessor makes it, preprocessed again by the compiler: the text the driver compiles, every macro put in. */
	private static String preprocessed(Stage stage) {
		return PREPROCESSED.computeIfAbsent(stage, TextureUnitsTest::preprocess);
	}

	private static String preprocess(Stage stage) {
		String source = GlslPreprocessor.process(stage.path(), GlslCompiling.FILES, stage.defines()).source();
		int kind = stage.path().endsWith(".vert") ? shaderc_glsl_vertex_shader : stage.path().endsWith(".frag") ? shaderc_glsl_fragment_shader : shaderc_glsl_compute_shader;
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8(stage.path()), entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_preprocessed_text(compiler, sourceBytes, kind, name, entry, options);
			assertTrue(result != 0, stage + ": the compiler returned nothing");
			long made = result;
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made),
				() -> stage + " did not preprocess:\n" + shaderc_result_get_error_message(made));
			ByteBuffer bytes = shaderc_result_get_bytes(made);
			byte[] text = new byte[bytes.remaining()];
			bytes.get(text);
			return new String(text, StandardCharsets.UTF_8);
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
