package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The End's atmosphere (work list O6; docs/analysis/2026-12-03-end-atmosphere-plan.md): an unstable reality outside normal
 * space and time, made of light, the air, the sky, particles and grading alone. Everything here is drawn only in the End,
 * and only while the setting End Atmosphere is on (RendererSettings.endAtmosphere, off by default until the owner has seen
 * it); its steps each have a switch of their own as well, so that each can be judged alone, all of them on unless switched
 * off ({@code -PdevProps=aetheris.endLight=false} and the like). Read once.
 * <p>
 * How it leaves everything else as it was, as the Nether's does (NetherAtmosphere): what a step does differently is written
 * in the shader files between {@code #ifdef END_...} and its {@code #else} or {@code #endif}, and a pass is built a second
 * time with those names defined (its End variant, {@link #register}), only when the setting is first seen on. In the End,
 * with the setting on, the renderer draws with the variant in the pass's place ({@link #swap}); anywhere else, and always
 * with the setting off, with the pass as it was, whose text is held to what it was before this work by EndAtmosphereTest
 * and SceneFloatTest.
 */
public final class EndAtmosphere implements AutoCloseable {
	/**
	 * E1, light from nowhere and the End's grade ({@code -Daetheris.endLight}): the game's End lightmap, a flat bright floor
	 * with a green cast, is replaced in the engine's lighting by a weak light from all round, every face lit alike, whose
	 * colour drifts slowly between grey-violet and grey-teal (lib/end.glsl, lib/lighting.glsl); what nothing reaches is near
	 * black, and form comes from occlusion. The End's grade (near colours to dark grey with a faint violet, the blacks deep,
	 * bright cool colours left cool and a little lifted) is laid on where the float scene is fitted to the frame, and nowhere
	 * before it (util/fit.frag, and the taking back that finishes the float scene), so nothing has to undo it; the End portal
	 * and gateway keep their own colours. Automatic exposure does not open past the night's (integration.AutoExposure).
	 */
	public static final boolean LIGHT = part("aetheris.endLight");
	/**
	 * E2, the air ({@code -Daetheris.endAir}): the light in the air drawn without the sun (lib/air_without_sun.glsl, the
	 * groundwork shared with the Nether's N3) with the End's own air (lib/end_air.glsl): haze that gathers much faster with
	 * distance than ordinary air, so everything reads as farther off and larger; violet-grey near, lavender, then cyan and
	 * white-blue far off; broken up by drifts of ancient dust; its brighter side turning slowly about the sky; deepening to
	 * black over the void below. Nothing of it is laid over the End portal or gateway near by (sky/air_over.frag's End
	 * variant). Read with the setting Light in the Air, as the walk under a sun is.
	 */
	public static final boolean AIR = part("aetheris.endAir");
	/**
	 * E3, the sky, not space ({@code -Daetheris.endSky}): the engine draws the End's sky in the place of the game's tiled stars
	 * (integration.AetherisClient.sky), a sky of its own kind (lib/end_sky.glsl): a deep, dim gradient darkest overhead with no
	 * stars; vast, slow ribbons of faint light high up that fold over themselves and drift against the way they lean; a weak
	 * glow along the horizon, lavender to cyan, which the air fades into. Reflections keep the colours they had in the End.
	 */
	public static final boolean SKY = part("aetheris.endSky");
	/**
	 * E4, the storm over the main island ({@code -Daetheris.endStorm}; drawn in the End's sky, E3): a vortex of purple-black
	 * cloud high above the island's centre (EndStorm.LOW to HIGH), strongest over the island and calm by about a thousand
	 * blocks out, its masses turning at their own speeds, cyan plasma rivers along its spiral arms, white fractures opening and
	 * closing, magenta discharges between the masses, and lightning branching inside it that now and then reaches down out of
	 * it (EndStorm's bolts; lib/end_sky.glsl). The air under it is violet (lib/end_air.glsl). Its mood follows the dragon
	 * (decision 1, integration.EndLook): furious while the dragon lives, settling into a slower, brooding storm once it is
	 * dead, and back to full fury if it is summoned again.
	 */
	public static final boolean STORM = part("aetheris.endStorm");

	/** The define of every End variant: the frame block's End members, and lib/end.glsl. */
	static final String END = "END_ATMOSPHERE";
	/**
	 * The define that says how many four-part members the Nether's atmosphere has in the frame's block before the End's
	 * (FrameUniforms): an End variant declares that many it never reads, so its own members are where FrameUniforms puts
	 * them whatever the Nether's come to.
	 */
	static final String AFTER_NETHER = "END_AFTER_NETHER";

	private static boolean part(String name) {
		return Boolean.parseBoolean(System.getProperty(name, "true"));
	}

	/** A pass's End variant: how to build it, and the program once built. */
	private static final class Variant {
		final Supplier<GpuProgram> make;
		GpuProgram made;

		Variant(Supplier<GpuProgram> make) {
			this.make = make;
		}
	}

	private final GfxDevice device;
	private final GlslPreprocessor.SourceLoader shaders;
	private final Map<GpuProgram, Variant> variants = new IdentityHashMap<>();
	/** The End's air (E2), for the frame and for the float scene, made with the variants; null before, or with its switch off. */
	private GpuProgram air, airScene;
	/** Whether the variants have been built: the first time the setting was seen on. */
	private boolean built;
	/** Whether the End's look is drawn this frame: the setting on, in the End, with the engine's lighting. */
	private boolean on;
	/** The moment, as the client last gave it (setMoment, setBolt). */
	private float mood, fight, distortion, turn, boltBrightness, boltSeed;
	private double boltX, boltY, boltZ;

	EndAtmosphere(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
	}

	/**
	 * The defines of a pass's End variant: its own, with END_ATMOSPHERE, how many members the Nether's atmosphere has before
	 * the End's, and each of {@code parts} (the END_... names) added.
	 */
	public static Map<String, String> defines(Map<String, String> usual, String... parts) {
		Map<String, String> more = new HashMap<>(usual);
		more.put(END, "");
		more.put(AFTER_NETHER, Integer.toString((FrameUniforms.END - FrameUniforms.NETHER) / 16));
		for (String part : parts)
			more.put(part, "");
		return Map.copyOf(more);
	}

	/** The parts the passes that light surfaces (terrain/resolve.frag, terrain/forward.frag, foreign/light.frag) are built with in the End. */
	static String[] lightingParts() {
		List<String> parts = new ArrayList<>();
		if (LIGHT)
			parts.add("END_LIGHT");
		return parts.toArray(String[]::new);
	}

	/** The parts the lighting pass (terrain/resolve.frag) and the relight of what others drew (foreign/light.frag) are built with in the End. */
	static String[] resolveParts() {
		return lightingParts();
	}

	/**
	 * The parts the fitting of the float scene to the frame (util/fit.frag) and the taking back that finishes it
	 * (foreign/take_back.frag built with SCENE_FINISH) are built with in the End: the End's grade, laid on there alone.
	 */
	static String[] gradeParts() {
		return LIGHT ? new String[] {"END_GRADE"} : new String[0];
	}

	/** The parts the sky (sky/sky.frag, drawn whole) is built with in the End. */
	static String[] skyParts() {
		List<String> parts = new ArrayList<>();
		if (SKY)
			parts.add("END_SKY");
		// (the storm is drawn in the End's sky)
		if (SKY && STORM)
			parts.add("END_STORM");
		return parts.toArray(String[]::new);
	}

	/** Whether the engine draws the End's sky this frame (E3), in the place of the game's. */
	public boolean drawsSky() {
		return on && SKY;
	}

	/** The parts the laying of the light in the air over the frame by depth (sky/air_over.frag) is built with in the End. */
	static String[] airOverParts() {
		return AIR ? new String[] {"END_AIR"} : new String[0];
	}

	/** The defines the End's air is built with (sky/volumetric.frag), without the float scene's. */
	static Map<String, String> airDefines() {
		List<String> parts = new ArrayList<>(List.of("END_AIR"));
		if (STORM)
			parts.add("END_STORM");
		return defines(Map.of("AIR_WITHOUT_SUN", ""), parts.toArray(String[]::new));
	}

	/**
	 * Says how to build {@code usual}'s End variant, which is built the first time the setting is seen on, and drawn with in
	 * its place in the End while the setting is on. Nothing is built here. A pass with no part to change (every part that
	 * would switched off) is given none.
	 */
	void register(GpuProgram usual, String[] parts, Supplier<GpuProgram> end) {
		if (usual != null && parts.length > 0)
			variants.put(usual, new Variant(end));
	}

	/** The program to draw with in {@code usual}'s place this frame: its End variant where there is one and the look is on, else itself. */
	GpuProgram swap(GpuProgram usual) {
		if (!on || usual == null)
			return usual;
		Variant variant = variants.get(usual);
		return variant == null || variant.made == null ? usual : variant.made;
	}

	/**
	 * Takes the frame's settings (TerrainRenderer.apply): builds the variants the first time the setting is on (so that going
	 * through the End portal does not wait for them), and says whether the look is drawn.
	 */
	void apply(RendererSettings settings) {
		if (settings.endAtmosphere() && !built) {
			built = true;
			for (Variant variant : variants.values())
				variant.made = variant.make.get();
			if (AIR) {
				// (as the walk under a sun is built: at half size, and for the float scene with SCENE_FLOAT alone)
				String fullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, defines(Map.of())).source();
				air = device.createProgram(ProgramDesc.graphics("sky/volumetric, End", fullscreen,
					GlslPreprocessor.process("sky/volumetric.frag", shaders, airDefines()).source()));
				airScene = TerrainRenderer.SCENE_FLOAT ? device.createProgram(ProgramDesc.graphics("sky/volumetric, float scene, End", fullscreen,
					GlslPreprocessor.process("sky/volumetric.frag", shaders, TerrainRenderer.withSceneFloat(airDefines())).source())) : null;
			}
		}
		on = built && settings.endAtmosphere() && settings.end() && settings.engineLighting();
	}

	/** Whether the End's look is drawn this frame. */
	public boolean on() {
		return on;
	}

	/**
	 * The End's air, drawn in the place of the light in the air under a sun (TerrainRenderer.airWithoutSun; sky/volumetric.frag
	 * built with AIR_WITHOUT_SUN), for the float scene or not; null while the look is not drawn, or with its switch off.
	 */
	GpuProgram air(boolean scene) {
		return on ? scene ? airScene : air : null;
	}

	/** Whether any variant has been built (for the tests: none is while the setting has never been on). */
	boolean built() {
		return built;
	}

	/**
	 * What the client says of the moment, once a frame (integration.EndLook): the storm's mood, 0 brooding (the dragon dead)
	 * to 1 at its wildest (the fight); how far into the dragon fight it is, 0 to 1, eased; the game's Distortion Effects, 0 to
	 * 1; and how far the storm has turned about the island, in turns.
	 */
	public void setMoment(float mood, float fight, float distortion, float turn) {
		this.mood = mood;
		this.fight = fight;
		this.distortion = distortion;
		this.turn = turn;
	}

	/**
	 * The storm's bolt now (EndStorm): where it is in the world, how brightly it is drawn in the storm (0 to 1, 0 for none;
	 * drawn with the game's Hide Lightning Flashes on as well), and its own number for its shape, 0 to 1.
	 */
	public void setBolt(double x, double y, double z, float brightness, float seed) {
		boltX = x;
		boltY = y;
		boltZ = z;
		boltBrightness = STORM ? brightness : 0;
		boltSeed = seed;
	}

	/** Puts the End's members of the frame's block (lib/terrain_frame.glsl, read only by the End variants). */
	void putUniforms(ByteBuffer u, int cameraBlockX, int cameraBlockY, int cameraBlockZ) {
		u.putFloat(FrameUniforms.END, on ? 1 : 0).putFloat(FrameUniforms.END + 4, on ? mood : 0).putFloat(FrameUniforms.END + 8, on ? fight : 0)
			.putFloat(FrameUniforms.END + 12, on ? distortion : 0);
		u.putFloat(FrameUniforms.END_FLASH, 0).putFloat(FrameUniforms.END_FLASH + 4, 1).putFloat(FrameUniforms.END_FLASH + 8, 0).putFloat(FrameUniforms.END_FLASH + 12, 0);
		u.putFloat(FrameUniforms.END_BOLT, (float) (boltX - cameraBlockX)).putFloat(FrameUniforms.END_BOLT + 4, (float) (boltY - cameraBlockY))
			.putFloat(FrameUniforms.END_BOLT + 8, (float) (boltZ - cameraBlockZ)).putFloat(FrameUniforms.END_BOLT + 12, on ? boltBrightness : 0);
		u.putFloat(FrameUniforms.END_STORM, on ? turn : 0).putFloat(FrameUniforms.END_STORM + 4, boltSeed).putFloat(FrameUniforms.END_STORM + 8, 0)
			.putFloat(FrameUniforms.END_STORM + 12, 0);
	}

	@Override
	public void close() {
		for (Variant variant : variants.values())
			if (variant.made != null) {
				variant.made.close();
				variant.made = null;
			}
		variants.clear();
		for (GpuProgram each : new GpuProgram[] {air, airScene})
			if (each != null)
				each.close();
		air = airScene = null;
		built = false;
	}
}
