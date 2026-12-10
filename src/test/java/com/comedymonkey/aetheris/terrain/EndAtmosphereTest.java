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
 * The End's atmosphere (work list O6; EndAtmosphere) is a setting, off by default, and with it off everything must be drawn
 * exactly as before it, in the End and everywhere else. What its steps do differently is written in the shader files between
 * {@code #ifdef END_...} and its {@code #else} or {@code #endif}, and only the passes' End variants are built with those
 * names. Here every shader file of the engine, preprocessed as the renderer preprocesses it, with those parts taken out (and
 * the Nether's atmosphere's, which NetherAtmosphereTest holds the same way, and the line markers, which only say where a line
 * came from), is the same to the character as it was before either atmosphere (the test resources' nether-golden, taken from
 * main on 2026-12-03 before any of it was changed, and before any of the End's); the files the approved looks are drawn by
 * are not touched at all; every variant the steps build compiles; and the renderer, with the setting off, builds nothing of
 * it.
 */
class EndAtmosphereTest {
	private static final Path GOLDEN = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent()
		.resolve("test/resources/com/comedymonkey/aetheris/terrain/nether-golden");
	/** The End's own names, and the Nether's, each asked of by #ifdef or #ifndef alone. */
	// (and RAW, the rays' passes built for DLSS Ray Reconstruction, terrain.RawRays, whose parts SteadyingTest holds to leave
	// every pass as it was while off; and FINISH_LIGHT, util/fit.frag's finishing of what ray reconstruction made, PostChain
	// .finishLight, which without it is the fit as it was)
	// (and GL41, what a file does on the device for OpenGL 4.1 alone, gfx.gl41 and shader.Glsl41: never defined for the
	// 4.6 device, whose text is then as it was)
	// (and NOTHING_BENDS, the lighting pass built without its bending of the picture for a frame in which nothing can bend,
	// on OpenGL 4.1 only, TerrainRenderer.resolveStraightProgram; without it the pass is as it was)
	// (and EVERY_PIXEL, blur/gather.frag drawing from the upscaler's history into a picture of its own, MotionBlur.gather,
	// which writes the pixels it leaves as they are read; without it the gather is as it was)
	private static final String NAMES = "(?:END_[A-Z_]+|NETHER(?:_[A-Z_]+)?|AIR_WITHOUT_SUN|RAW|FINISH_LIGHT|LIVING_WATER|WATERFALL_FOAM|WATER_TEXELS|TEXTURE_LIGHTS|TEXTURE_GLOW_BLOOM|GL41|EVERY_PIXEL|NOTHING_BENDS|NO_HEAT_BENDS)";
	private static final Pattern OURS_IF = Pattern.compile("^\\s*#\\s*(ifdef|ifndef)\\s+" + NAMES + "\\s*$"), OUR_NAME = Pattern.compile("\\b" + NAMES + "\\b");
	private static final Pattern OTHER_IF = Pattern.compile("^\\s*#\\s*if(def|ndef)?\\b.*$");
	private static final Pattern ELSE = Pattern.compile("^\\s*#\\s*else\\b.*$"), ELIF = Pattern.compile("^\\s*#\\s*elif\\b.*$"),
		ENDIF = Pattern.compile("^\\s*#\\s*endif\\b.*$"), LINE = Pattern.compile("^\\s*#\\s*line\\b.*$");
	/** The shader files that are either atmosphere's own, which had no text before it. */
	static final List<String> ITS_OWN = List.of("nether/heat.comp", "end/far_haze.frag");

	/**
	 * The files the approved looks are drawn by, which nothing of the End's atmosphere may touch, each as its text's SHA-256
	 * (with any carriage returns taken out, as git may put them in): the End portal and gateway and what drifts from them
	 * (O5), the portal crossing, lava (its top, falls and streams, and in mirrors), the Nether portal's rift, glass and its
	 * reflections, SH15's float scene holding light (its fit to the screen and its conversions) and bloom, the item lights,
	 * and the warm torches (whose colour integration.terrain.McTerrainSource gives).
	 */
	private static final Map<String, String> UNTOUCHED = Map.ofEntries(
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/endvoid.glsl", "6ef5235fe628d51decf2bfe41d832f7d9277eff3b0fd2b85d0ba2ba7efeddb44"),
		Map.entry("src/main/java/com/comedymonkey/aetheris/integration/VoidParticles.java", "2c9e8022e836beeb5e0eb850ca74955d30eaf5418d0eae6f74553b1d69114d78"),
		Map.entry("src/main/resources/assets/aetheris/shaders/crossing/crossing.frag", "f25585917776a3ca4e1a268224227e841d0f58397a4cdc57fd43efca5a5967da"),
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/lava.glsl", "099c7ebfbb05ddd017cd8435eb6630d1b58d8465b9cc3ac213739481ba4f0b6e"),
		Map.entry("src/main/java/com/comedymonkey/aetheris/integration/terrain/LavaFalls.java", "4a84bd8e80a708d698e936f8417fefcd5bf0c535a1d3cdbde95052a0769c46e5"),
		// (changed on 2026-12-05 for ice alone, at the owner's asking: the light the rays let through it; and for the mirrored
		// rays' distance in their alpha beside the 1 every reader takes, for DLSS Ray Reconstruction)
		Map.entry("src/main/resources/assets/aetheris/shaders/vk/traced_light.comp", "b8b2c2d94ae68467088cd7f9b3d99da642d6837ced9b416343baff974daa285a"),
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/rift.glsl", "99a8ce32c9996111522b00266b7697c74d4d085280a827469492d082ac564532"),
		Map.entry("src/main/java/com/comedymonkey/aetheris/integration/RiftParticles.java", "87aebb3634048485318a8d458fe8c9b3157fcf26b79f308be57e25ada56e31b0"),
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/glass.glsl", "d37fa9daaa62471e0d78a0107d26218d13626aa7a3fc07634f939511fd7147db"),
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/reflection.glsl", "747b4036035eca823f0aabe871d2fb918d704c534091706d6d59ac919be430dd"),
		// (as main has it with the Nether's grade, N7, approved by the owner on 2026-12-04: the End's touches it not at all)
		Map.entry("src/main/resources/assets/aetheris/shaders/lib/screen_fit.glsl", "4af1b5c91aa788210efa54001525dc4c0e16bbd28545558df61ffb334a80131d"),
		Map.entry("src/main/resources/assets/aetheris/shaders/util/scene_convert.frag", "e47b5e619f84a1285bb8dfba94d4a86b57a69c50b1e9f9c8d31f0934c7c07024"),
		// (changed on 2026-12-06 for the hand's glow alone, at the owner's asking: gathered at 1.4 rather than 0.55)
		// (and on 2026-12-08, at the owner's asking: half the bloom of what glows only by a resource pack's map, glowing ores and
		// the like, TEXTURE_GLOW_BLOOM; lamps, flames, lava and portals as they were)
		Map.entry("src/main/resources/assets/aetheris/shaders/bloom/bright.frag", "85aeacd28c74ccae0d92575d97fe96a812831672b7570274499f46c177e04e9e"),
		Map.entry("src/main/resources/assets/aetheris/shaders/bloom/blur.frag", "1411c1d482c20cab502a8b3758ccb89cee10f2e50e6a167dcc860c9af9aaad96"),
		Map.entry("src/main/resources/assets/aetheris/shaders/bloom/composite.frag", "0a7587867397caf5e0bf448a636eb326b5e4c6984236457c9e8bfeee20b47b3e"),
		// (changed by the settings screen, O7: its switch became the setting Item Lights; the light it gives is as it was)
		Map.entry("src/main/java/com/comedymonkey/aetheris/integration/ItemLights.java", "e499c41d6ffcf242c006af4a63031623c0054f2393453340f3568c37d92c83fe"),
		// (changed on 2026-12-05 for ice alone, its material number for the rays, at the owner's asking; and on 2026-12-06 to
		// tell the water's shore distances whether the water is a moving structure's, which is given no living water: the
		// torches' colour as it was)
		// (and again for Glowing Textures Give Light, off by default: the mesher offers each block to integration.terrain
		// .TextureLights while that is on, and adds the lights it makes of them after the section's own; nothing of the
		// lights it recorded before, nor the torches' colour, is changed)
		// (and, with that setting on, another mod's light-giving block takes its light's colour from its textures' glowing
		// parts; the game's own blocks, the torches among them, keep theirs)
		Map.entry("src/main/java/com/comedymonkey/aetheris/integration/terrain/McTerrainSource.java", "d700cac1ad655d7cc7907dd81925f0b954912d0ca4ad302179c1e1d87744d789"));

	@Test
	void withoutTheEndEveryShaderFileIsWhatTheDriverWasGivenBeforeToTheCharacter() throws IOException {
		List<String> checked = new ArrayList<>();
		try (Stream<Path> files = Files.walk(GlslCompiling.ROOT)) {
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				String path = GlslCompiling.ROOT.relativize(file).toString().replace('\\', '/');
				if (path.endsWith(".glsl"))
					continue;
				Path golden = GOLDEN.resolve(path.replace('/', '-') + ".gz");
				if (!Files.exists(golden)) {
					// (or a file made after the atmospheres that asks nothing of them, which without them is trivially as it is)
					assertTrue(ITS_OWN.contains(path) || Files.readAllLines(file).stream().noneMatch(line -> OURS_IF.matcher(line).matches()),
						path + " has no text from before, is not one of the atmospheres' own files, and asks of their parts");
					continue;
				}
				String before;
				try (InputStream in = new GZIPInputStream(Files.newInputStream(golden))) {
					before = new String(in.readAllBytes(), StandardCharsets.UTF_8);
				}
				assertFalse(OUR_NAME.matcher(before).find(), path + ": the text kept from before knows nothing of what came after it");
				String now = GlslPreprocessor.process(path, GlslCompiling.FILES, Map.of()).source();
				List<String> nowLines = withoutOurs(now, path), beforeLines = withoutOurs(before, path);
				for (int i = 0; i < Math.min(nowLines.size(), beforeLines.size()); i++)
					if (!nowLines.get(i).equals(beforeLines.get(i)))
						fail(path + ": differs from the text before the End's atmosphere at its line " + (i + 1) + " (line markers left out):\nbefore: "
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

	/**
	 * The End's members of the frame's block are where FrameUniforms puts them: after the Nether's, whose room an End variant
	 * declares unread (EndAtmosphere.defines).
	 */
	@Test
	void theEndsMembersAreAfterTheNethersWhateverTheyComeTo() {
		int after = Integer.parseInt(EndAtmosphere.defines(Map.of()).get("END_AFTER_NETHER"));
		assertEquals(FrameUniforms.END, FrameUniforms.NETHER + after * 16);
		assertEquals(FrameUniforms.BYTES, FrameUniforms.END + 4 * 16, "four members of its own, at the block's end");
	}

	/** Every End variant the renderer builds, as it builds it, compiles; with each part alone too. */
	@Test
	void everyEndVariantCompiles() {
		GlslCompiling.ready();
		String[] resolve = EndAtmosphere.resolveParts(), lighting = EndAtmosphere.lightingParts(), grade = EndAtmosphere.gradeParts();
		assertTrue(resolve.length > 0 && lighting.length > 0 && grade.length > 0, "every part is on unless switched off");
		compiles("lib/fullscreen.vert", EndAtmosphere.defines(TerrainRenderer.LIGHTING_TRIANGLE));
		compiles("lib/fullscreen.vert", EndAtmosphere.defines(Map.of()));
		for (Map<String, String> usual : List.of(TerrainRenderer.resolveDefines(), TerrainRenderer.withSceneFloat(TerrainRenderer.resolveDefines()),
			TerrainRenderer.withSceneLight(TerrainRenderer.resolveDefines()))) {
			compiles("terrain/resolve.frag", EndAtmosphere.defines(usual, resolve));
			for (String part : resolve)
				compiles("terrain/resolve.frag", EndAtmosphere.defines(usual, part));
		}
		for (Map<String, String> usual : List.of(Map.<String, String>of(), Map.of("LIGHT_AROUND", ""), Map.of("FOREIGN_COPY", ""), Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", "13"),
			TerrainRenderer.withSceneFloat(Map.of()), TerrainRenderer.withSceneLight(Map.of("LIGHT_AROUND", ""))))
			compiles("foreign/light.frag", EndAtmosphere.defines(usual, resolve));
		compiles("terrain/forward.vert", EndAtmosphere.defines(Map.of()));
		for (Map<String, String> usual : List.of(TerrainRenderer.forwardDefines(), TerrainRenderer.forwardSceneDefines(TerrainRenderer.forwardDefines())))
			compiles("terrain/forward.frag", EndAtmosphere.defines(usual, lighting));
		// the End's grade, where the float scene is fitted to the frame and where it is finished
		compiles("util/fit.frag", EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of()), grade));
		compiles("util/fit.frag", EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("FINISH_LIGHT", "")), grade));
		compiles("foreign/take_back.frag", EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")), grade));
		// the End's air (E2), drawn without the sun, for the frame and for the float scene, and the laying over by depth that
		// keeps it off the End portal near by
		compiles("sky/volumetric.frag", EndAtmosphere.airDefines());
		compiles("sky/volumetric.frag", TerrainRenderer.withSceneFloat(EndAtmosphere.airDefines()));
		compiles("sky/volumetric.frag", EndAtmosphere.defines(Map.of("AIR_WITHOUT_SUN", ""), "END_AIR"));
		for (String part : EndAtmosphere.airDefines().keySet())
			if (part.startsWith("END_") && !part.equals("END_AIR") && !part.equals("END_ATMOSPHERE") && !part.equals("END_AFTER_NETHER"))
				compiles("sky/volumetric.frag", EndAtmosphere.defines(Map.of("AIR_WITHOUT_SUN", ""), "END_AIR", part));
		compiles("sky/air_over.frag", EndAtmosphere.defines(Map.of(), EndAtmosphere.airOverParts()));
		compiles("sky/air_over.frag", EndAtmosphere.defines(TerrainRenderer.withSceneLight(Map.of()), EndAtmosphere.airOverParts()));
		// the haze over distant islands (E6), for the frame and for the float scene of either kind
		compiles("end/far_haze.frag", EndAtmosphere.farHazeDefines());
		compiles("end/far_haze.frag", TerrainRenderer.withSceneFloat(EndAtmosphere.farHazeDefines()));
		compiles("end/far_haze.frag", TerrainRenderer.withSceneLight(EndAtmosphere.farHazeDefines()));
		compiles("end/far_haze.frag", EndAtmosphere.defines(Map.of(), "END_FAR_HAZE"));
		// the End's sky (E3), for the frame and for the float scene in each of its kinds, and under water's fog
		String[] sky = EndAtmosphere.skyParts();
		for (Map<String, String> usual : List.of(TerrainRenderer.skyDefines(Map.of()), TerrainRenderer.skyDefines(Map.of(), false),
			TerrainRenderer.withSceneFloat(TerrainRenderer.skyDefines(Map.of())), TerrainRenderer.withSceneLight(TerrainRenderer.skyDefines(Map.of())))) {
			compiles("sky/sky.frag", EndAtmosphere.defines(usual, sky));
			for (String part : sky)
				compiles("sky/sky.frag", EndAtmosphere.defines(usual, part));
		}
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
				assertFalse(program.label().contains("End"), program.label());
				for (String source : program.sources().values())
					assertFalse(source.contains("#define END_"), program.label() + " is built with the End's atmosphere");
			}
			assertFalse(renderer.settings().endAtmosphere(), "the setting is off by default");
			// in the End with the setting off, nothing either
			TestSettings.set(renderer, "end", true);
			frame(renderer);
			assertFalse(programs.stream().anyMatch(program -> program.label().contains("End")), "nothing of it is built in the End with the setting off");
			assertFalse(renderer.endAtmosphere().on(), "nor drawn");
			// the setting on: its variants are built at once, wherever the player is, and drawn with only in the End
			int before = programs.size();
			TestSettings.set(renderer, "end", false, "endAtmosphere", true);
			assertTrue(programs.size() > before, "its variants are built when the setting is first on");
			assertFalse(renderer.endAtmosphere().on(), "and drawn with only in the End");
			for (ProgramDesc program : programs.subList(before, programs.size())) {
				assertTrue(program.label().contains("End"), program.label());
				// (every stage of a variant declares the frame's block alike, its End members and all, or it does not link)
				for (String source : program.sources().values())
					assertTrue(Pattern.compile("(?m)^#define END_ATMOSPHERE[ \t]*$").matcher(source).find(), program.label() + ": every stage is built with END_ATMOSPHERE");
			}
			frame(renderer);
			int built = programs.size();
			TestSettings.set(renderer, "end", true);
			frame(renderer);
			assertTrue(renderer.endAtmosphere().on(), "drawn in the End");
			assertEquals(built, programs.size(), "nothing more is built in the End");
		} finally {
			renderer.close();
			streamer.close();
		}
	}

	private static void frame(TerrainRenderer renderer) {
		TerrainRenderer.View view = new TerrainRenderer.View(new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512), 0.5, 64, 0.5, 320, 240,
			1, 2, 3, 4, 0.5f, 0.1f, 0.1f, 1, 10, 96, false, false, 0, 1, 0, 0, 0, 0, 0, 0.1f, 0.0f, 0.12f, 0, 0.4f, 0.6f, 0, 1, 0, 0, 0, 0, Float.NaN, 0, 0, 0);
		renderer.beginFrame();
		renderer.frameStarted();
		renderer.drawSky(view);
		renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
		renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
		renderer.levelDrawn();
	}

	/**
	 * A preprocessed text's lines as the driver compiles them without the End's names or the Nether's: what stands between
	 * {@code #ifdef END_...} (or NETHER...) and its {@code #else} or {@code #endif} taken out (and the directives themselves),
	 * what stands in an {@code #ifndef} of theirs kept, and the line markers left out. The names are to be asked of in no
	 * other way.
	 */
	private static List<String> withoutOurs(String text, String path) {
		Deque<boolean[]> open = new ArrayDeque<>();
		List<String> kept = new ArrayList<>();
		for (String line : text.split("\n", -1)) {
			boolean keeping = open.stream().allMatch(frame -> frame[1]);
			if (LINE.matcher(line).matches())
				continue;
			var ours = OURS_IF.matcher(line);
			if (ours.matches()) {
				open.push(new boolean[] {true, ours.group(1).equals("ifndef")});
				continue;
			}
			if (OTHER_IF.matcher(line).matches()) {
				assertFalse(OUR_NAME.matcher(line).find(), path + ": the End's names are asked of by #ifdef or #ifndef alone: " + line);
				open.push(new boolean[] {false, true});
			} else if (ELIF.matcher(line).matches()) {
				assertFalse(open.isEmpty() || open.peek()[0], path + ": no #elif in a conditional of the End's: " + line);
				assertFalse(OUR_NAME.matcher(line).find(), path + ": the End's names are asked of by #ifdef or #ifndef alone: " + line);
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
				assertFalse(keeping && OUR_NAME.matcher(line).find(), path + ": a name of the End's outside a conditional of its own: " + line);
			}
			if (keeping)
				kept.add(line);
		}
		assertTrue(open.isEmpty(), path + ": every conditional is closed");
		return kept;
	}
}
