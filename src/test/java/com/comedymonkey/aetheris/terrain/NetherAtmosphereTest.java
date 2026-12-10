package com.comedymonkey.aetheris.terrain;

import static com.comedymonkey.aetheris.testing.GlslCompiling.compiles;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The Nether's atmosphere (work list O4; NetherAtmosphere) is a setting, off by default, and with it off everything must be
 * drawn exactly as before it, in the Nether and everywhere else. What its parts do differently is written in the shader
 * files between {@code #ifdef NETHER...} (or AIR_WITHOUT_SUN) and its {@code #else} or {@code #endif}, and only the passes'
 * Nether variants are built with those names. Here every shader file of the engine, preprocessed as the renderer
 * preprocesses it, with those parts taken out (and the line markers, which only say where a line came from), is the same
 * to the character as it was before this work (kept in the test resources, nether-golden, one for each file, taken from
 * main on 2026-12-03 before any of them was changed); the files the approved looks are drawn by are not touched at all;
 * every variant the parts build compiles; and the renderer, with the setting off, builds nothing of it.
 */
class NetherAtmosphereTest {
	private static final Path GOLDEN = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent()
		.resolve("test/resources/com/comedymonkey/aetheris/terrain/nether-golden");
	/**
	 * The Nether's own names, each asked of by #ifdef or #ifndef alone; and the End's atmosphere's (END_ATMOSPHERE and the
	 * END_... names of its steps: EndAtmosphere), which are taken out the same way, the End's variants being drawn only in
	 * the End (EndAtmosphereTest holds them against the same text).
	 */
	// (and RAW, the rays' passes built for DLSS Ray Reconstruction, terrain.RawRays, whose parts SteadyingTest holds to leave
	// every pass as it was while off; and FINISH_LIGHT, util/fit.frag's finishing of what ray reconstruction made, PostChain
	// .finishLight, which without it is the fit as it was)
	// (and GL41, what a file does on the device for OpenGL 4.1 alone, gfx.gl41 and shader.Glsl41: never defined for the
	// 4.6 device, whose text is then as it was)
	// (and NOTHING_BENDS, the lighting pass built without its bending of the picture for a frame in which nothing can bend,
	// on OpenGL 4.1 only, TerrainRenderer.resolveStraightProgram; without it the pass is as it was)
	// (and EVERY_PIXEL, blur/gather.frag drawing from the upscaler's history into a picture of its own, MotionBlur.gather,
	// which writes the pixels it leaves as they are read; without it the gather is as it was)
	private static final String NAMES = "(?:NETHER(?:_[A-Z_]+)?|AIR_WITHOUT_SUN|END_[A-Z_]+|RAW|FINISH_LIGHT|LIVING_WATER|WATERFALL_FOAM|WATER_TEXELS|TEXTURE_LIGHTS|TEXTURE_GLOW_BLOOM|GL41|EVERY_PIXEL|NOTHING_BENDS|NO_HEAT_BENDS)";
	private static final Pattern NETHER_IF = Pattern.compile("^\\s*#\\s*(ifdef|ifndef)\\s+" + NAMES + "\\s*$"), NETHER_NAME = Pattern.compile("\\b" + NAMES + "\\b");
	private static final Pattern OTHER_IF = Pattern.compile("^\\s*#\\s*if(def|ndef)?\\b.*$");
	private static final Pattern ELSE = Pattern.compile("^\\s*#\\s*else\\b.*$"), ELIF = Pattern.compile("^\\s*#\\s*elif\\b.*$"),
		ENDIF = Pattern.compile("^\\s*#\\s*endif\\b.*$"), LINE = Pattern.compile("^\\s*#\\s*line\\b.*$");
	/** The shader files that are the atmosphere's own, which had no text before it. */
	private static final List<String> ITS_OWN = List.of("nether/heat.comp",
		// (and the End's atmosphere's own: EndAtmosphereTest)
		"end/far_haze.frag");

	/**
	 * The files the approved looks are drawn by, which nothing of the atmosphere may touch, each as its text's SHA-256 (with
	 * any carriage returns taken out, as git may put them in): lava's top, its falls and streams (lib/lava.glsl, LavaFalls),
	 * lava in mirrors (vk/traced_light.comp), the Nether portal's rift and its particles, the portal crossing, the End portal
	 * and gateway and their particles.
	 */
	private static final Map<String, String> UNTOUCHED = Map.of(
		"src/main/resources/assets/aetheris/shaders/lib/lava.glsl", "099c7ebfbb05ddd017cd8435eb6630d1b58d8465b9cc3ac213739481ba4f0b6e",
		"src/main/resources/assets/aetheris/shaders/lib/rift.glsl", "99a8ce32c9996111522b00266b7697c74d4d085280a827469492d082ac564532",
		"src/main/resources/assets/aetheris/shaders/lib/endvoid.glsl", "6ef5235fe628d51decf2bfe41d832f7d9277eff3b0fd2b85d0ba2ba7efeddb44",
		"src/main/resources/assets/aetheris/shaders/crossing/crossing.frag", "f25585917776a3ca4e1a268224227e841d0f58397a4cdc57fd43efca5a5967da",
		// (changed on 2026-12-05 for ice alone, at the owner's asking: the light the rays let through it; and for the mirrored rays'
		// distance in their alpha beside the 1 every reader takes, for DLSS Ray Reconstruction: lava in mirrors as it was)
		"src/main/resources/assets/aetheris/shaders/vk/traced_light.comp", "b8b2c2d94ae68467088cd7f9b3d99da642d6837ced9b416343baff974daa285a",
		"src/main/java/com/comedymonkey/aetheris/integration/RiftParticles.java", "87aebb3634048485318a8d458fe8c9b3157fcf26b79f308be57e25ada56e31b0",
		"src/main/java/com/comedymonkey/aetheris/integration/terrain/LavaFalls.java", "4a84bd8e80a708d698e936f8417fefcd5bf0c535a1d3cdbde95052a0769c46e5",
		"src/main/java/com/comedymonkey/aetheris/integration/VoidParticles.java", "2c9e8022e836beeb5e0eb850ca74955d30eaf5418d0eae6f74553b1d69114d78");

	@Test
	void withoutTheNetherEveryShaderFileIsWhatTheDriverWasGivenBeforeToTheCharacter() throws IOException {
		List<String> checked = new ArrayList<>();
		try (Stream<Path> files = Files.walk(GlslCompiling.ROOT)) {
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				String path = GlslCompiling.ROOT.relativize(file).toString().replace('\\', '/');
				if (path.endsWith(".glsl"))
					continue;
				Path golden = GOLDEN.resolve(path.replace('/', '-') + ".gz");
				if (!Files.exists(golden)) {
					// (or a file made after the atmosphere that asks nothing of it, which without it is trivially as it is)
					assertTrue(ITS_OWN.contains(path) || Files.readAllLines(file).stream().noneMatch(line -> NETHER_IF.matcher(line).matches()),
						path + " has no text from before, is not one of the atmosphere's own files, and asks of its parts");
					continue;
				}
				String before;
				try (InputStream in = new GZIPInputStream(Files.newInputStream(golden))) {
					before = new String(in.readAllBytes(), StandardCharsets.UTF_8);
				}
				assertFalse(NETHER_NAME.matcher(before).find(), path + ": the text kept from before knows nothing of what came after it");
				String now = GlslPreprocessor.process(path, GlslCompiling.FILES, Map.of()).source();
				List<String> nowLines = withoutNether(now, path), beforeLines = withoutNether(before, path);
				for (int i = 0; i < Math.min(nowLines.size(), beforeLines.size()); i++)
					if (!nowLines.get(i).equals(beforeLines.get(i)))
						fail(path + ": differs from the text before the Nether's atmosphere at its line " + (i + 1) + " (line markers left out):\nbefore: "
							+ beforeLines.get(i) + "\nnow:    " + nowLines.get(i));
				assertEquals(beforeLines.size(), nowLines.size(), path + ": as many lines as before");
				checked.add(path);
			}
		}
		assertTrue(checked.size() >= 67, "every shader file of the engine was held: " + checked.size());
	}

	@Test
	void theFilesTheApprovedLooksAreDrawnByAreNotTouched() throws IOException, NoSuchAlgorithmException {
		Path project = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent().getParent();
		for (Map.Entry<String, String> file : UNTOUCHED.entrySet()) {
			byte[] text = Files.readString(project.resolve(file.getKey())).replace("\r", "").getBytes(StandardCharsets.UTF_8);
			assertEquals(file.getValue(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text)), file.getKey() + " is as it was");
		}
	}

	/** Every Nether variant the renderer builds, as it builds it, compiles; with each part alone too. */
	@Test
	void everyNetherVariantCompiles() {
		GlslCompiling.ready();
		String[] resolve = NetherAtmosphere.resolveParts(), lighting = NetherAtmosphere.lightingParts();
		assertTrue(resolve.length > 0 && lighting.length > 0, "every part is on unless switched off");
		for (Map<String, String> usual : List.of(TerrainRenderer.resolveDefines(), TerrainRenderer.withSceneFloat(TerrainRenderer.resolveDefines()),
			TerrainRenderer.withSceneLight(TerrainRenderer.resolveDefines()))) {
			compiles("terrain/resolve.frag", NetherAtmosphere.defines(usual, resolve));
			for (String part : resolve)
				compiles("terrain/resolve.frag", NetherAtmosphere.defines(usual, part));
		}
		compiles("lib/fullscreen.vert", NetherAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE));
		for (Map<String, String> usual : List.of(Map.<String, String>of(), Map.of("LIGHT_AROUND", ""), Map.of("FOREIGN_COPY", ""), Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", ""),
			Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", "13"), TerrainRenderer.withSceneFloat(Map.of()), TerrainRenderer.withSceneLight(Map.of("LIGHT_AROUND", ""))))
			compiles("foreign/light.frag", NetherAtmosphere.defines(usual, lighting));
		// the layered atmosphere (-Daetheris.netherLayered, off unless asked for): the lighting pass's fog, the air, and the
		// laying of it over the frame, each with it
		String[] resolveLayered = java.util.stream.Stream.concat(java.util.Arrays.stream(resolve), java.util.stream.Stream.of("NETHER_AIR", "NETHER_LAYERED"))
			.distinct().toArray(String[]::new);
		for (Map<String, String> usual : List.of(TerrainRenderer.resolveDefines(), TerrainRenderer.withSceneLight(TerrainRenderer.resolveDefines())))
			compiles("terrain/resolve.frag", NetherAtmosphere.defines(usual, resolveLayered));
		Map<String, String> airLayered = new java.util.HashMap<>(NetherAtmosphere.airDefines());
		airLayered.put("NETHER_LAYERED", "");
		compiles("sky/volumetric.frag", airLayered);
		compiles("sky/volumetric.frag", TerrainRenderer.withSceneFloat(airLayered));
		compiles("sky/air_over.frag", NetherAtmosphere.defines(Map.of(), "NETHER_AIR", "NETHER_LAYERED"));
		compiles("sky/air_over.frag", NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of()), "NETHER_AIR", "NETHER_LAYERED"));
		// the blended pass (glass and water), lit with the Nether's darkness floor as the ground is
		compiles("terrain/forward.vert", NetherAtmosphere.defines(Map.of()));
		for (Map<String, String> usual : List.of(TerrainRenderer.forwardDefines(), TerrainRenderer.forwardSceneDefines(TerrainRenderer.forwardDefines())))
			compiles("terrain/forward.frag", NetherAtmosphere.defines(usual, lighting));
		// the heat volume's step (N2)
		compiles("nether/heat.comp", Map.of());
		// the Nether's air (N3), drawn without the sun, for the frame and for the float scene, with the heat volume and without
		compiles("sky/volumetric.frag", NetherAtmosphere.airDefines());
		compiles("sky/volumetric.frag", TerrainRenderer.withSceneFloat(NetherAtmosphere.airDefines()));
		compiles("sky/volumetric.frag", NetherAtmosphere.defines(Map.of("AIR_WITHOUT_SUN", ""), "NETHER_AIR"));
		compiles("lib/fullscreen.vert", NetherAtmosphere.defines(Map.of()));
		// and the laying over by depth that keeps it off lava
		compiles("sky/air_over.frag", NetherAtmosphere.defines(Map.of(), NetherAtmosphere.airOverParts()));
		compiles("sky/air_over.frag", NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of()), NetherAtmosphere.airOverParts()));
	}

	/**
	 * Lava glows through the Nether's fog at its own brightness, top and falls alike, at every distance it is drawn (the
	 * owner, 2026-12-04: "Falling lava should never be in silhouette", "the lava top should never fade to dark"): the fog
	 * takes from a lava pixel at most a little of its green and blue, never mixes it towards the dark far colour, and a lava
	 * pixel past the fog's end is lit, not painted the fog's colour. And the ground glows faintly, never pitch black.
	 */
	@Test
	void lavaGlowsThroughTheFogAndTheGroundNeverGoesBlack() throws IOException {
		String frame = Files.readString(GlslCompiling.ROOT.resolve("lib/terrain_frame.glsl")).replaceAll("\\s+", " ");
		assertTrue(frame.contains("if (netherLavaGlows) return color * mix(vec3(1.0), NETHER_LAVA_IN_FOG, amount * uFogColor.a);"));
		assertTrue(frame.contains("const vec3 NETHER_LAVA_IN_FOG = vec3(1.0, 0.9, 0.8);"));
		String resolve = Files.readString(GlslCompiling.ROOT.resolve("terrain/resolve.frag")).replaceAll("\\s+", " ");
		assertTrue(resolve.contains("netherLavaGlows = lightData.z > 0.998;"));
		assertTrue(resolve.contains("if (fromCamera >= uFogParams.y && uFogColor.a >= 1.0 && !lookSubmerged() && !netherLavaGlows)"));
		assertTrue(resolve.contains("netherOwnGlow = true;"));
		String nether = Files.readString(GlslCompiling.ROOT.resolve("lib/nether.glsl")).replaceAll("\\s+", " ");
		assertTrue(nether.contains("const float NETHER_GLOW = 0.22, NETHER_GLOW_OTHER = 0.5;"));
		// (and nothing of the air, the smoke or the falls' glow is laid over lava, nor the grade on it)
		String air = Files.readString(GlslCompiling.ROOT.resolve("lib/nether_air.glsl")).replaceAll("\\s+", " ");
		assertTrue(air.contains("bool onLava = !line.sky && texelFetch(uTerrainLight, line.frame, 0).z > 0.998 && texelFetch(uTerrainDepth, line.frame, 0).r < 1.0;"));
		assertTrue(air.contains("#else // (a line that ends on lava has nothing laid over it: the G-buffer's mark, as the heat shimmer knows lava) if (onLava) return vec4(0.0); #endif"));
		String over = Files.readString(GlslCompiling.ROOT.resolve("sky/air_over.frag")).replaceAll("\\s+", " ");
		assertTrue(over.contains("> 0.998 && texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0) #ifdef NETHER_LAYERED"));
		assertTrue(over.contains("#else fragColor = vec4(0.0); #endif"));
		// with the layered atmosphere (off unless asked for), lava darkens into the air and the fog with distance but always
		// keeps a faint glow: the air over it eased in from 16 to 48 blocks and never more than 0.6 of it, the fog's never
		// more than 0.6 (the owner, 2026-12-04: "Dark with distance but lava should still glow faint through the fog")
		assertTrue(air.contains("const float NETHER_LAVA_CLEAR = 16.0, NETHER_LAVA_UNDER = 48.0, NETHER_LAVA_AIR_MOST = 0.6;"));
		assertTrue(air.contains("if (onLava) amount = min(amount * overLava, NETHER_LAVA_AIR_MOST);"));
		assertTrue(over.contains("fragColor.a = min(fragColor.a * smoothstep(NETHER_LAVA_CLEAR, NETHER_LAVA_UNDER, here), NETHER_LAVA_AIR_MOST);"));
		assertTrue(frame.contains("const float NETHER_LAVA_FOG_MOST = 0.6;"));
		assertTrue(frame.contains("if (netherLavaGlows) return mix(color, uFogColor.rgb, amount * uFogColor.a * NETHER_LAVA_FOG_MOST);"));
		assertTrue(nether.contains("if (amount <= 0.0 || netherUngraded) return s;"));
	}

	/** The Nether's grade (N7): where the float scene is made the finished picture, for the frame and for what is brought up to the window's size. */
	@Test
	void theGradesPassesCompile() {
		GlslCompiling.ready();
		compiles("util/fit.frag", NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of()), NetherAtmosphere.gradeParts()));
		compiles("util/fit.frag", NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("FINISH_LIGHT", "")), NetherAtmosphere.gradeParts()));
		compiles("foreign/take_back.frag", NetherAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")), NetherAtmosphere.gradeParts()));
		Map<String, String> exact = new java.util.HashMap<>(TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")));
		exact.put("LOOK_UNGRADE_EXACT", "");
		compiles("foreign/take_back.frag", NetherAtmosphere.defines(exact, NetherAtmosphere.gradeParts()));
	}

	/**
	 * The Nether's grade (N7), its sums written again here as lib/nether.glsl has them: near the identity everywhere, so a
	 * dark colour keeps its brightness near enough; the darkest tones take maroon and purple-black (red and blue over green);
	 * mid-tones lose a little colour; and the brightest, as lava's white-hot glow, are left exactly as they are.
	 */
	@Test
	void theGradePullsTheBlacksToMaroonAndLeavesTheBrightestAlone() throws IOException {
		String file = Files.readString(GlslCompiling.ROOT.resolve("lib/nether.glsl")).replaceAll("\\s+", " ");
		assertTrue(file.contains("const vec3 NETHER_GRADE_DARK = vec3(1.25, 0.72, 1.05), NETHER_GRADE_LIFT = vec3(0.012, 0.002, 0.008);"));
		assertTrue(file.contains("const float NETHER_GRADE_MUTED = 0.15;"));
		assertTrue(file.contains("const vec3 NETHER_GRADE_WARM = vec3(1.03, 1.0, 0.95);"));
		assertTrue(file.contains("float dark = 1.0 - smoothstep(0.0, 0.18, bright); vec3 g = mix(s, bright * NETHER_GRADE_DARK, 0.35 * dark * dark) + NETHER_GRADE_LIFT * dark * dark;"));
		assertTrue(file.contains("float middle = smoothstep(0.06, 0.25, bright) * (1.0 - smoothstep(0.45, 0.75, bright)); g = mix(g, vec3(dot(g, vec3(0.299, 0.587, 0.114))), NETHER_GRADE_MUTED * middle);"));
		assertTrue(file.contains("float high = smoothstep(0.45, 0.7, bright) * (1.0 - smoothstep(0.8, 0.95, bright)); g *= mix(vec3(1.0), NETHER_GRADE_WARM, high);"));
		double most = 0;
		for (int r = 0; r <= 16; r++)
			for (int g = 0; g <= 16; g++)
				for (int b = 0; b <= 16; b++) {
					double[] s = {r / 16.0, g / 16.0, b / 16.0}, graded = grade(s);
					for (int k = 0; k < 3; k++)
						most = Math.max(most, Math.abs(graded[k] - s[k]));
					if (luma(s) >= 0.95)
						assertTrue(java.util.Arrays.equals(s, graded), "the brightest left as they are: " + java.util.Arrays.toString(s));
				}
		assertTrue(most < 0.12, "near the identity: at most " + most);
		double[] black = grade(new double[] {0.04, 0.04, 0.04});
		assertTrue(black[0] > black[1] && black[2] > black[1], "a dark grey goes to maroon and purple-black: " + java.util.Arrays.toString(black));
	}

	private static double luma(double[] s) {
		return 0.299 * s[0] + 0.587 * s[1] + 0.114 * s[2];
	}

	private static double smoothstep(double low, double high, double x) {
		double t = Math.max(0, Math.min(1, (x - low) / (high - low)));
		return t * t * (3 - 2 * t);
	}

	/** lib/nether.glsl's netherGrade at the look's full amount. */
	private static double[] grade(double[] s) {
		double[] darkHue = {1.25, 0.72, 1.05}, lift = {0.012, 0.002, 0.008}, warm = {1.03, 1.0, 0.95};
		double bright = luma(s), dark = 1 - smoothstep(0, 0.18, bright);
		double[] g = new double[3];
		for (int k = 0; k < 3; k++)
			g[k] = s[k] + (bright * darkHue[k] - s[k]) * 0.35 * dark * dark + lift[k] * dark * dark;
		double middle = smoothstep(0.06, 0.25, bright) * (1 - smoothstep(0.45, 0.75, bright)), grey = luma(g);
		double high = smoothstep(0.45, 0.7, bright) * (1 - smoothstep(0.8, 0.95, bright));
		for (int k = 0; k < 3; k++) {
			g[k] += (grey - g[k]) * 0.15 * middle;
			g[k] *= 1 + (warm[k] - 1) * high;
			g[k] = Math.max(0, Math.min(1, g[k]));
		}
		// (mixed in by the look's amount, 1: the graded colour itself; the identity exactly where nothing moved it)
		return dark == 0 && middle == 0 && high == 0 ? s.clone() : g;
	}

	/** The Nether's far colour (N3) is dark, keeps its darkness in every biome, and takes some of each biome's hue (decision 1). */
	@Test
	void theFarColourIsDarkAndTintedByTheBiome() {
		float[] wastes = NetherAtmosphere.farColour(0.2f, 0.03f, 0.03f),
			warped = NetherAtmosphere.farColour(0.1f, 0.02f, 0.1f),
			souls = NetherAtmosphere.farColour(0.106f, 0.278f, 0.27f);
		for (float[] far : List.of(wastes, warped, souls)) {
			float luma = 0.299f * far[0] + 0.587f * far[1] + 0.114f * far[2];
			assertTrue(luma < 0.05f && luma > 0.02f, "dark, never wholly black: " + luma);
		}
		assertTrue(wastes[0] > wastes[2] && warped[2] > wastes[2] && souls[1] > wastes[1], "each takes some of its biome's hue");
	}

	/** The heat volume's slots are where nether/heat.comp looks for them, for sections on both sides of the world's origin. */
	@Test
	void theHeatVolumesSlotsAreTheShadersOwn() {
		assertEquals(0, HeatVolume.slot(0, 0, 0));
		assertEquals(HeatVolume.slot(16, 6, 16), HeatVolume.slot(0, 0, 0), "the window's size apart, the same slot");
		assertEquals(15, HeatVolume.slot(-1, 0, 0));
		assertEquals(5 * 256, HeatVolume.slot(0, -1, 0));
		assertEquals(15 * 16, HeatVolume.slot(0, 0, -1));
		java.util.Set<Integer> slots = new java.util.HashSet<>();
		for (int y = -3; y < 3; y++)
			for (int z = -8; z < 8; z++)
				for (int x = -8; x < 8; x++)
					assertTrue(slots.add(HeatVolume.slot(x + 1000, y - 7, z - 333)), "a window's sections each have a slot of their own");
		assertEquals(HeatVolume.SECTIONS_X * HeatVolume.SECTIONS_Y * HeatVolume.SECTIONS_Z, slots.size());
	}

	@Test
	void withTheSettingOffTheRendererBuildsNothingOfItAndOnItBuildsItsVariants() throws Exception {
		List<ProgramDesc> programs = new ArrayList<>();
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createProgram"))
				programs.add((ProgramDesc) arguments[0]);
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, GlslCompiling.FILES);
		try {
			frame(renderer);
			assertTrue(programs.size() > 20, "the renderer was built: " + programs.size() + " programs");
			for (ProgramDesc program : programs) {
				assertFalse(program.label().contains("Nether"), program.label());
				for (String source : program.sources().values())
					assertFalse(source.contains("#define NETHER"), program.label() + " is built with the Nether's atmosphere");
			}
			assertFalse(renderer.settings().netherAtmosphere(), "the setting is off by default");
			// in the Nether with the setting off, nothing either
			TestSettings.set(renderer, "nether", true);
			frame(renderer);
			assertFalse(programs.stream().anyMatch(program -> program.label().contains("Nether")), "nothing of it is built in the Nether with the setting off");
			// the setting on: its variants are built at once, wherever the player is, and drawn with only in the Nether
			int before = programs.size();
			TestSettings.set(renderer, "nether", false, "netherAtmosphere", true);
			assertTrue(programs.size() > before, "its variants are built when the setting is first on");
			for (ProgramDesc program : programs.subList(before, programs.size())) {
				// (its own passes, from its own shader files: the heat volume's spreading)
				if (program.label().startsWith("nether/"))
					continue;
				assertTrue(program.label().contains("Nether"), program.label());
				// (every stage of a variant declares the frame's block alike, its Nether members and all, or it does not link)
				for (String source : program.sources().values())
					assertTrue(Pattern.compile("(?m)^#define NETHER[ \t]*$").matcher(source).find(), program.label() + ": every stage is built with NETHER");
			}
			frame(renderer);
			int built = programs.size();
			TestSettings.set(renderer, "nether", true);
			frame(renderer);
			assertEquals(built, programs.size(), "nothing more is built in the Nether");
		} finally {
			renderer.close();
			streamer.close();
		}
	}

	private static void frame(TerrainRenderer renderer) {
		TerrainRenderer.View view = new TerrainRenderer.View(new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512), 0.5, 64, 0.5, 320, 240,
			1, 2, 3, 4, 0.5f, 0.1f, 0.1f, 1, 10, 96, false, true, 0, 1, 0, 0, 0, 0, 0, 0.2f, 0.03f, 0.03f, 0, 0.4f, 0.6f, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0, 0);
		renderer.beginFrame();
		renderer.frameStarted();
		renderer.drawSky(view);
		renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
		renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
		renderer.levelDrawn();
	}

	/**
	 * A preprocessed text's lines as the driver compiles them without the Nether's names: what stands between
	 * {@code #ifdef NETHER...} and its {@code #else} or {@code #endif} taken out (and the directives themselves), what stands
	 * in an {@code #ifndef NETHER...} kept, and the line markers left out. The names are to be asked of in no other way.
	 */
	private static List<String> withoutNether(String text, String path) {
		Deque<boolean[]> open = new ArrayDeque<>();
		List<String> kept = new ArrayList<>();
		for (String line : text.split("\n", -1)) {
			boolean keeping = open.stream().allMatch(frame -> frame[1]);
			if (LINE.matcher(line).matches())
				continue;
			var ours = NETHER_IF.matcher(line);
			if (ours.matches()) {
				open.push(new boolean[] {true, ours.group(1).equals("ifndef")});
				continue;
			}
			if (OTHER_IF.matcher(line).matches()) {
				assertFalse(NETHER_NAME.matcher(line).find(), path + ": the Nether's names are asked of by #ifdef or #ifndef alone: " + line);
				open.push(new boolean[] {false, true});
			} else if (ELIF.matcher(line).matches()) {
				assertFalse(open.isEmpty() || open.peek()[0], path + ": no #elif in a conditional of the Nether's: " + line);
				assertFalse(NETHER_NAME.matcher(line).find(), path + ": the Nether's names are asked of by #ifdef or #ifndef alone: " + line);
			} else if (ELSE.matcher(line).matches()) {
				assertFalse(open.isEmpty(), path + ": an #else with no conditional");
				if (open.peek()[0]) {
					open.peek()[1] = !open.peek()[1];
					continue;
				}
			} else if (ENDIF.matcher(line).matches()) {
				assertFalse(open.isEmpty(), path + ": an #endif with no conditional");
				if (open.pop()[0])
					continue;
			} else {
				assertFalse(keeping && NETHER_NAME.matcher(line).find(), path + ": a name of the Nether's outside a conditional of its own: " + line);
			}
			if (keeping)
				kept.add(line);
		}
		assertTrue(open.isEmpty(), path + ": every conditional is closed");
		return kept;
	}
}
