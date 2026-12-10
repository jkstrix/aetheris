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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.GlslCompiling;

/**
 * The float scene (review SH15, stage 1; TerrainRenderer.SCENE_FLOAT) is a switch, off by default, and with it off every
 * frame must be drawn exactly as before it. Its passes are the engine's own shader files built a second time with
 * SCENE_FLOAT, so whatever they do differently is written in those files between {@code #ifdef SCENE_FLOAT} and
 * {@code #else} (or {@code #endif}), with the lines as they were after the {@code #else}. The preprocessor pastes such
 * lines through for the driver to decide, so the text given to the driver is not the same as before; what the driver
 * compiles of it without SCENE_FLOAT must be. Here that is held to the preprocessed text of each pass as it was before
 * SH15 (kept in the test resources, scene-float-golden, one for each shader file, taken before any of them was changed):
 * with the SCENE_FLOAT parts taken out, and the line markers (which only say where a line came from), the text of each
 * pass, as each switch that changes its defines builds it, is the same to the character. And the renderer, with the
 * switch off, makes nothing of the float scene and builds no pass with SCENE_FLOAT.
 * <p>
 * Stage 2 (TerrainRenderer.SCENE_LIGHT: the float scene holding light) is held the same way: its parts are written between
 * {@code #ifdef SCENE_LIGHT} (or SCENE_GLASS_FINISHED, or SCENE_FINISH) and its {@code #else} or {@code #endif}, in the
 * files above and in the shared libraries they include, and in three files that had no SCENE_FLOAT part before (bloom's
 * gathering, the light in the air laid over by depth, and the stretch), whose text from before stage 2 is kept in
 * scene-light-golden. Every variant either stage builds compiles, and the sums of lib/screen_fit.glsl are held by
 * ScreenFitTest.
 */
class SceneFloatTest {
	/**
	 * A pass as its class builds it today: the shader file and the defines (as each switch that changes them makes them),
	 * and the folder its text from before is kept in (scene-float-golden from before stage 1, scene-light-golden from
	 * before stage 2).
	 */
	private record Case(String path, Map<String, String> defines, String golden) {
		Case(String path, Map<String, String> defines) {
			this(path, defines, "scene-float-golden");
		}
	}

	/** Every pass with a SCENE_FLOAT variant, as built today with the defaults and with each switch that changes its defines. */
	private static final List<Case> CASES = List.of(
		// the blended pass, the terrain's and the moving structures' (TerrainRenderer.forwardDefines): as it is, with
		// -Daetheris.tightReflections=false, and with -Daetheris.farShadowsWaterEntities=true
		new Case("terrain/forward.frag", Map.of()),
		new Case("terrain/forward.frag", Map.of("SEARCH_AS_BEFORE", "")),
		new Case("terrain/forward.frag", Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", "15")),
		// the lighting pass (TerrainRenderer.resolveDefines): as it is, with -Daetheris.outlineAmbient=true, with
		// -Daetheris.farShadowsNear=true
		new Case("terrain/resolve.frag", Map.of("FAR_SHADOWS", "")),
		new Case("terrain/resolve.frag", Map.of("FAR_SHADOWS", "", "OUTLINE_AMBIENT", "")),
		new Case("terrain/resolve.frag", Map.of("FAR_SHADOWS", "", "FAR_SHADOWS_NEAR", "32")),
		// the sky, whole, and shaded only where seen (SkyCover)
		new Case("sky/sky.frag", Map.of()),
		new Case("sky/sky.frag", Map.of("SKY_SKIPS", "")),
		new Case("sky/sky.frag", Map.of("SKY_FILL", "")),
		// the clouds, reading their pattern and (-Daetheris.cloudPattern=false) working it out
		new Case("sky/clouds.frag", Map.of()),
		new Case("sky/clouds.frag", Map.of("CLOUDS_HASHED", "")),
		// the light in the air, as it is and with -Daetheris.hazeFromSky=true
		new Case("sky/volumetric.frag", Map.of()),
		new Case("sky/volumetric.frag", Map.of("HAZE_FROM_SKY", "")),
		// bloom's last step
		new Case("bloom/composite.frag", Map.of()),
		// the relight (PostChain): as it is, with the light around, by way of a copy, both, and with the far shadows
		new Case("foreign/light.frag", Map.of()),
		new Case("foreign/light.frag", Map.of("LIGHT_AROUND", "")),
		new Case("foreign/light.frag", Map.of("FOREIGN_COPY", "")),
		new Case("foreign/light.frag", Map.of("FOREIGN_COPY", "", "LIGHT_AROUND", "")),
		new Case("foreign/light.frag", Map.of("FAR_SHADOWS", "", "FAR_SHADOW_UNIT", "13")),
		// stage 2's: bloom's gathering, the light in the air laid over by depth, and the stretch it is laid over with
		// otherwise (-Daetheris.airByDepth=false; also the upscaler's stretch)
		new Case("bloom/bright.frag", Map.of(), "scene-light-golden"),
		new Case("sky/air_over.frag", Map.of(), "scene-light-golden"),
		new Case("util/blit.frag", Map.of(), "scene-light-golden"));

	private static final Path GOLDEN = Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent()
		.resolve("test/resources/com/comedymonkey/aetheris/terrain");
	/**
	 * The float scene's own names, each asked of by #ifdef or #ifndef alone: stage 1's and stage 2's. And the names of
	 * other switches whose parts must leave every pass as it was while they are off, held here the same way: LAVA_FALL
	 * (the sides of lava falls drawn falling, TerrainRenderer.LAVA_FALL) and LINEAR_DISTANCE (places rebuilt from the
	 * distance ahead, TerrainRenderer.LINEAR_DISTANCE, review SH3), SEA_EDGE_FOG (the sky from under water in the water's
	 * own fog, TerrainRenderer.SEA_EDGE_FOG; SeaEdgeFogTest), and the Nether's atmosphere's (NETHER and the NETHER_... names
	 * of its parts, and AIR_WITHOUT_SUN, the light in the air drawn without the sun: terrain.NetherAtmosphere), which
	 * NetherAtmosphereTest holds for every shader file besides, and the End's atmosphere's (END_ATMOSPHERE and the END_...
	 * names of its steps: terrain.EndAtmosphere), which EndAtmosphereTest holds so. And living water's (LIVING_WATER) and
	 * the waterfalls' foam on it (WATERFALL_FOAM: terrain.WaterFoam, which lays nothing while there is none). And GL41,
	 * which only the 4.10 form of a shader defines (shader.Glsl41): what is under it is not there for any other device.
	 * And NOTHING_BENDS, which only the lighting pass's variant for a frame in which nothing can bend defines, on OpenGL 4.1
	 * (TerrainRenderer.resolveStraightProgram).
	 */
	private static final String SCENE_NAMES = "(?:SCENE_(?:FLOAT|LIGHT|GLASS_FINISHED|FINISH)|LAVA_FALL|LINEAR_DISTANCE|SEA_EDGE_FOG|NETHER(?:_[A-Z_]+)?|AIR_WITHOUT_SUN|END_[A-Z_]+|LIVING_WATER|WATERFALL_FOAM|WATER_TEXELS|TEXTURE_LIGHTS|TEXTURE_GLOW_BLOOM|GL41|NOTHING_BENDS|NO_HEAT_BENDS)";
	private static final Pattern SCENE_IF = Pattern.compile("^\\s*#\\s*(ifdef|ifndef)\\s+" + SCENE_NAMES + "\\s*$"),
		SCENE_NAME = Pattern.compile("\\b" + SCENE_NAMES + "\\b");
	private static final Pattern OTHER_IF = Pattern.compile("^\\s*#\\s*if(def|ndef)?\\b.*$");
	private static final Pattern ELSE = Pattern.compile("^\\s*#\\s*else\\b.*$"), ELIF = Pattern.compile("^\\s*#\\s*elif\\b.*$"),
		ENDIF = Pattern.compile("^\\s*#\\s*endif\\b.*$"), LINE = Pattern.compile("^\\s*#\\s*line\\b.*$");

	@Test
	void withoutSceneFloatEveryPassIsWhatTheDriverWasGivenBeforeToTheCharacter() throws IOException {
		for (Case pass : CASES) {
			String now = GlslPreprocessor.process(pass.path(), GlslCompiling.FILES, pass.defines()).source();
			String before = golden(pass);
			assertFalse(before.contains(pass.golden().equals("scene-float-golden") ? "SCENE_FLOAT" : "SCENE_LIGHT"),
				pass.path() + ": the text kept from before knows nothing of what came after it");
			List<String> nowLines = withoutSceneFloat(body(now), pass), beforeLines = withoutSceneFloat(body(before), pass);
			for (int i = 0; i < Math.min(nowLines.size(), beforeLines.size()); i++)
				if (!nowLines.get(i).equals(beforeLines.get(i)))
					fail(pass + ": differs from the text before SH15 at its line " + (i + 1) + " (line markers left out):\nbefore: " + beforeLines.get(i)
						+ "\nnow:    " + nowLines.get(i));
			assertEquals(beforeLines.size(), nowLines.size(), pass + ": as many lines as before SH15");
		}
	}

	@Test
	void everyPassBuiltForTheFloatSceneCompiles() {
		GlslCompiling.ready();
		for (Case pass : CASES)
			if (pass.golden().equals("scene-float-golden"))
				compiles(pass.path(), TerrainRenderer.withSceneFloat(pass.defines()));
		// and the float scene's own passes: its fitting to the frame, and its taking back of what was drawn into the frame alone
		compiles("util/fit.frag", TerrainRenderer.withSceneFloat(Map.of()));
		compiles("foreign/take_back.frag", TerrainRenderer.withSceneFloat(Map.of()));
		// and its cut to the window's colour once it has been brought up to the window's size (upscale.Upscaler.quantise)
		compiles("util/quantise.frag", Map.of());
	}

	/**
	 * Every pass built for the float scene holding light (stage 2) compiles: each of stage 1's passes as each switch builds
	 * it, and the blended pass with glass blended in finished colour too; the three passes stage 2 adds a variant of; and
	 * its own passes: the conversions of util/scene_convert.frag, the taking back that finishes the float scene, the fit.
	 */
	@Test
	void everyPassBuiltForTheFloatSceneHoldingLightCompiles() {
		GlslCompiling.ready();
		for (Case pass : CASES) {
			if (pass.defines().containsKey("FOREIGN_COPY"))
				continue; // (the relight by way of a copy keeps the float scene off)
			compiles(pass.path(), TerrainRenderer.withSceneLight(pass.defines()));
			if (pass.path().equals("terrain/forward.frag")) {
				Map<String, String> finished = new java.util.HashMap<>(TerrainRenderer.withSceneLight(pass.defines()));
				finished.put("SCENE_GLASS_FINISHED", "");
				compiles(pass.path(), finished);
			}
		}
		compiles("foreign/light.frag", TerrainRenderer.withSceneLight(Map.of("LIGHT_AROUND", "", "FAR_SHADOWS", "", "FAR_SHADOW_UNIT", "13")));
		compiles("util/fit.frag", TerrainRenderer.withSceneLight(Map.of()));
		// (with DLSS Ray Reconstruction given the light: bloom's glow kept aside, and the finishing of what it made)
		compiles("bloom/glow_aside.frag", Map.of());
		compiles("util/fit.frag", TerrainRenderer.withSceneLight(Map.of("FINISH_LIGHT", "")));
		compiles("foreign/take_back.frag", TerrainRenderer.withSceneLight(Map.of()));
		compiles("foreign/take_back.frag", TerrainRenderer.withSceneLight(Map.of("SCENE_FINISH", "")));
		for (Map<String, String> conversion : List.of(Map.<String, String>of(), Map.of("SCENE_GLASS_FINISHED", ""), Map.of("UNFIT", ""), Map.of("HISTORY", "")))
			compiles("util/scene_convert.frag", TerrainRenderer.withSceneLight(conversion));
		// the table the look's grade is undone by (LookTable), and each pass that undoes it with the table switched off
		// (-Daetheris.lookTable=false: LOOK_UNGRADE_EXACT, the sums at every pixel as before)
		compiles("util/look_table.frag", TerrainRenderer.withSceneLight(Map.of("LOOK_TABLE_FILL", "")));
		for (String pass : List.of("terrain/resolve.frag", "terrain/forward.frag", "sky/sky.frag", "sky/clouds.frag", "sky/air_over.frag", "util/blit.frag", "foreign/light.frag",
			"foreign/take_back.frag", "bloom/composite.frag", "util/fit.frag"))
			compiles(pass, withExact(TerrainRenderer.withSceneLight(pass.equals("terrain/resolve.frag") ? Map.of("FAR_SHADOWS", "") : Map.of())));
		compiles("util/scene_convert.frag", withExact(TerrainRenderer.withSceneLight(Map.of("UNFIT", ""))));
		compiles("util/scene_convert.frag", withExact(TerrainRenderer.withSceneLight(Map.of("HISTORY", ""))));
	}

	private static Map<String, String> withExact(Map<String, String> defines) {
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("LOOK_UNGRADE_EXACT", "");
		return more;
	}

	@Test
	void withTheSwitchOffTheRendererMakesNothingOfTheFloatSceneAndBuildsEveryPassAsBefore() throws Exception {
		assertFalse(TerrainRenderer.SCENE_FLOAT, "the switch is off unless -Daetheris.sceneFloat=true");
		List<ProgramDesc> programs = new ArrayList<>();
		List<TextureDesc> textures = new ArrayList<>();
		List<FramebufferDesc> framebuffers = new ArrayList<>();
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createProgram"))
				programs.add((ProgramDesc) arguments[0]);
			else if (method.getName().equals("createTexture"))
				textures.add((TextureDesc) arguments[0]);
			else if (method.getName().equals("createFramebuffer"))
				framebuffers.add((FramebufferDesc) arguments[0]);
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, GlslCompiling.FILES);
		try {
			TerrainRenderer.View view = new TerrainRenderer.View(new Matrix4f().setPerspective((float) Math.toRadians(70), 320f / 240f, 0.05f, 512), 0.5, 64, 0.5, 320, 240,
				1, 2, 3, 4, 0.5f, 0.6f, 0.7f, 1, 100, 200, false, false, 0.6f, 0.8f, 0, 1, 1, 1, 0, 0.4f, 0.6f, 1, 1, 1, 0, 0.6f, 0.8f, 0, 0, 0, 0, Float.NaN, 0, 0.4f, 0);
			renderer.beginFrame();
			renderer.frameStarted();
			renderer.drawSky(view);
			renderer.draw(TerrainRenderer.Pass.OPAQUE, view);
			renderer.draw(TerrainRenderer.Pass.TRANSLUCENT, view);
			renderer.levelDrawn();
		} finally {
			renderer.close();
			streamer.close();
		}
		assertTrue(programs.size() > 20 && textures.size() > 10, "the renderer was built and its targets made: " + programs.size() + " programs, " + textures.size() + " textures");
		for (ProgramDesc program : programs) {
			assertFalse(program.label().contains("float scene"), program.label());
			for (String source : program.sources().values()) {
				assertFalse(source.contains("#define SCENE_FLOAT"), program.label() + " is built with SCENE_FLOAT");
				assertFalse(source.contains("#define SCENE_LIGHT"), program.label() + " is built with SCENE_LIGHT");
			}
			assertFalse(program.label().contains("scene convert") || program.label().contains("quantise"), program.label());
		}
		for (TextureDesc texture : textures) {
			assertFalse(texture.label().equals("g-buffer/scene"), "the float scene's target is made");
			if (texture.label().equals("g-buffer/light in the air") || texture.label().equals("g-buffer/behind water") || texture.label().equals("g-buffer/history"))
				assertEquals(TextureFormat.RGBA8, texture.format(), texture.label());
		}
		for (FramebufferDesc framebuffer : framebuffers)
			assertFalse(framebuffer.label().contains("float scene"), framebuffer.label());
	}

	/** The text of a shader file preprocessed before SH15, or before its stage 2, with no defines (each pass's own defines are only lines before the first marker). */
	private static String golden(Case pass) throws IOException {
		try (InputStream in = new GZIPInputStream(Files.newInputStream(GOLDEN.resolve(pass.golden()).resolve(pass.path().replace('/', '-') + ".gz")))) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	/** A preprocessed text without its version, its defines and the first line marker: the shader file's own lines on. */
	private static List<String> body(String text) {
		List<String> lines = List.of(text.split("\n", -1));
		int start = lines.indexOf("#line 2 0");
		assertTrue(start > 0, "the preprocessor's first line marker");
		return lines.subList(start + 1, lines.size());
	}

	/**
	 * The lines as the driver compiles them without SCENE_FLOAT: what stands between {@code #ifdef SCENE_FLOAT} and its
	 * {@code #else} or {@code #endif} taken out (and the directives themselves), what stands in an
	 * {@code #ifndef SCENE_FLOAT} kept, and the line markers left out. SCENE_FLOAT is to be asked of in no other way. The
	 * same for stage 2's names (SCENE_NAMES).
	 */
	private static List<String> withoutSceneFloat(List<String> lines, Case pass) {
		// for each open conditional: whether it asks of SCENE_FLOAT, and whether its lines are kept
		Deque<boolean[]> open = new ArrayDeque<>();
		List<String> kept = new ArrayList<>();
		for (String line : lines) {
			boolean keeping = open.stream().allMatch(frame -> frame[1]);
			if (LINE.matcher(line).matches())
				continue;
			var scene = SCENE_IF.matcher(line);
			if (scene.matches()) {
				open.push(new boolean[] {true, scene.group(1).equals("ifndef")});
				continue;
			}
			if (OTHER_IF.matcher(line).matches()) {
				assertFalse(SCENE_NAME.matcher(line).find(), pass + ": the float scene's names are asked of by #ifdef or #ifndef alone: " + line);
				open.push(new boolean[] {false, true});
			} else if (ELIF.matcher(line).matches()) {
				assertFalse(open.isEmpty() || open.peek()[0], pass + ": no #elif in a SCENE_FLOAT conditional: " + line);
				assertFalse(SCENE_NAME.matcher(line).find(), pass + ": the float scene's names are asked of by #ifdef or #ifndef alone: " + line);
			} else if (ELSE.matcher(line).matches()) {
				assertFalse(open.isEmpty(), pass + ": an #else with no conditional");
				if (open.peek()[0]) {
					open.peek()[1] = !open.peek()[1];
					continue;
				}
			} else if (ENDIF.matcher(line).matches()) {
				assertFalse(open.isEmpty(), pass + ": an #endif with no conditional");
				if (open.pop()[0])
					continue;
			} else {
				assertFalse(keeping && SCENE_NAME.matcher(line).find(), pass + ": a name of the float scene outside a conditional of its own: " + line);
			}
			if (keeping)
				kept.add(line);
		}
		assertTrue(open.isEmpty(), pass + ": every conditional is closed");
		return kept;
	}
}
