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
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The Nether's atmosphere (work list O4; docs/analysis/2026-12-03-nether-atmosphere-plan.md): hot, oppressive and
 * unwelcoming, made of light, the air, haze, smoke, heat, particles and grading alone. Everything here is drawn only in
 * the Nether, and only while the setting Nether Atmosphere is on (RendererSettings.netherAtmosphere, off by default until
 * the owner has seen it); its parts each have a switch of their own as well, so that each can be judged alone, all of
 * them on unless switched off ({@code -PdevProps=aetheris.netherDark=false} and the like). Read once.
 * <p>
 * How it leaves everything else as it was: what a part does differently is written in the shader files between
 * {@code #ifdef NETHER_...} and its {@code #else} or {@code #endif}, and a pass is built a second time with those names
 * defined (its Nether variant, {@link #register}), only when the setting is first seen on. In the Nether, with the
 * setting on, the renderer draws with the variant in the pass's place ({@link #swap}); anywhere else, and always with the
 * setting off, with the pass as it was, whose text is held to what it was before this work by
 * NetherAtmosphereTest and SceneFloatTest.
 */
public final class NetherAtmosphere implements AutoCloseable {
	/**
	 * N1, darkness and lava light ({@code -Daetheris.netherDark}): the engine's share of the lightmap's floor is taken
	 * down and warmed, and the ground glows faintly with a warm light of its own, netherrack the most, so the Nether is dim
	 * and moody but nothing goes near black (the owner, 2026-12-03: "not too dark as you can't see, netherrack does faintly
	 * glow after all"; 2026-12-04: "Netherrack should glow slightly so you should never be in the pitch black"); block light falls away faster
	 * than the game's levels; lava's light falls off faster and turns from gold to orange to red as it travels; automatic
	 * exposure does not open up past the night's exposure (integration.AutoExposure). Lava's own pixels, which light
	 * themselves, are not touched. Night Vision takes the darkness back. lib/nether.glsl, lib/lighting.glsl.
	 */
	public static final boolean DARK = part("aetheris.netherDark");
	/**
	 * N2, the heat volume ({@code -Daetheris.netherHeat}): the grid round the camera of the lava light that reaches the air
	 * and how hot it is, which the layers in the air read (HeatVolume, nether/heat.comp; integration.NetherHeatScan finds its
	 * seeds in the world). No change to the picture on its own. {@code -Daetheris.netherHeatShown=true} draws it over the
	 * terrain in false colour, the light in red and the heat in green (terrain/resolve.frag).
	 */
	public static final boolean HEAT = part("aetheris.netherHeat");
	/** Whether the heat volume is drawn over the terrain in false colour ({@code -Daetheris.netherHeatShown}, off by default). */
	static final boolean HEAT_SHOWN = Boolean.getBoolean("aetheris.netherHeatShown");
	/**
	 * N3, ash haze and lava-lit scattering ({@code -Daetheris.netherAir}): the light in the air drawn without the sun
	 * (lib/air_without_sun.glsl) with the Nether's own air (lib/nether_air.glsl): ash haze thicker low down in slow drifts,
	 * its colour going with distance to the Nether's far colour; the lava light the heat volume holds caught in it, patchy,
	 * white-gold to orange to crimson; hot air thicker. The game's fog keeps its reach and takes the far colour, tinted by the
	 * biome (integration.GameFog); lava is not faded into it but glows through the fog at its own brightness, out to where
	 * it is drawn (lib/terrain_frame.glsl, applyFog). Nothing is laid over lava (sky/air_over.frag's Nether variant). Read with the setting Light in the Air, as the walk under a sun is.
	 */
	public static final boolean AIR = part("aetheris.netherAir");
	/**
	 * N4, smoke and lava-fall landmarks ({@code -Daetheris.netherSmoke}; with the air, N3, and the heat volume, N2): plumes
	 * of dark grey-brown smoke rising where the air is hot, lit orange from below, darkening what is behind them, never
	 * across lava's own surface; and each fall taller than eight blocks within the render distance (integration.NetherFalls
	 * lists the nearest {@link #FALLS}) a column of light in the air with lit smoke over it, laid over the fog: a smeared
	 * orange pillar through the gloom (lib/nether_air.glsl).
	 */
	public static final boolean SMOKE = part("aetheris.netherSmoke");
	/** How many falls are given as landmarks at most (uNetherFalls), the nearest. */
	public static final int FALLS = 16;
	/**
	 * N5, heat distortion ({@code -Daetheris.netherShimmer}; with the heat volume, N2): the shimmer over lava driven by the
	 * heat volume as well, so what is seen through hot air wavers from any angle (the far shore across a lake, the rock
	 * beside a fall, a cavern over a lava river), built on the shimmer that is there and kept to terrain.Bending's regions,
	 * which reach up over the hot air in the Nether (TerrainRenderer.findBending). Lava itself never moves, and nothing is
	 * drawn from a lava pixel into a neighbour (terrain/resolve.frag). The Overworld's shimmer is as it was.
	 */
	public static final boolean SHIMMER = part("aetheris.netherShimmer");
	/**
	 * N6, particles ({@code -Daetheris.netherParticles}): embers rising in the hot air over lava, sparse ash falling
	 * everywhere, heavy smoke at the foot of tall falls and over lakes; the game's own particle types, client only, within
	 * 32 blocks of the player, a few a tick (integration.NetherParticles). The biomes' own particles are as the game makes them.
	 */
	public static final boolean PARTICLES = part("aetheris.netherParticles");
	/**
	 * N7, the Nether's grade ({@code -Daetheris.netherGrade}): with the look, the blacks pulled towards maroon and
	 * purple-black, the mid-tones a little less saturated, the highlights kept warm and the brightest left alone; laid on
	 * where the float scene is made the finished picture (util/fit.frag, foreign/take_back.frag's finishing), after which
	 * nothing reads it back as light, so it needs no undoing in the look's table (lib/nether.glsl). Never on lava. Needs the
	 * float scene holding light (the default); without it, it is not laid on.
	 */
	public static final boolean GRADE = part("aetheris.netherGrade");
	/**
	 * The layered atmosphere ({@code -Daetheris.netherLayered}, on: the owner, 2026-12-04, having seen it, "That's much better",
	 * "Yes, make default"; {@code =false} gives the Nether's air as it was before; the owner's brief of
	 * 2026-12-04: "the atmosphere currently behaves like a uniform orange fog volume ... the goal is making the environment
	 * feel hostile"). In the Nether's air (lib/nether_air.glsl): the ash a thin charcoal and deep maroon, darker and greyer
	 * with distance into purple-black; lava's light in the air gathered close round the lava, so caverns away from it stay
	 * dark; smoke lying under the roof and in a layer over lava seas, lit from below; and the air laid over distant lava
	 * too, so a lava sea no longer stands out of the haze with a hard edge. Lava then darkens with distance, through the
	 * air and the fog, but always keeps a faint glow (the owner: "Dark with distance but lava should still glow faint through
	 * the fog, but the light getting fainter as it gets further away"); near the eye nothing lies over it, and lava's own
	 * surface and colours are as they are.
	 */
	public static final boolean LAYERED = part("aetheris.netherLayered");
	/** How far up over lava, and to each side, the regions that may be bent reach in the Nether with the heat shimmer, in blocks. */
	static final float BEND_UP = 12, BEND_ASIDE = 3;

	/**
	 * The Nether's far colour (N3): dark maroon to purple-black, as the brief has it far off, where the game's own fog there
	 * is a saturated red ("no bright cartoon-red fog"). The game's fog takes it in the Nether (integration.GameFog).
	 */
	static final float[] FAR = {0.075f, 0.018f, 0.030f};
	/**
	 * How much of the biome's own fog colour, brought to the far colour's brightness, tints it (decision 1: lava's light in
	 * the brief's colours in every biome, each biome tinting only the far colour and the ash).
	 */
	static final float FAR_TINT = 0.5f;

	/** The Nether's far colour, tinted by the game's own fog colour there (the biome's): red, green and blue. */
	public static float[] farColour(float red, float green, float blue) {
		float far = 0.299f * FAR[0] + 0.587f * FAR[1] + 0.114f * FAR[2];
		float own = Math.max(0.299f * red + 0.587f * green + 0.114f * blue, 1.0e-4f);
		float scale = far / own;
		return new float[] {FAR[0] + (red * scale - FAR[0]) * FAR_TINT, FAR[1] + (green * scale - FAR[1]) * FAR_TINT, FAR[2] + (blue * scale - FAR[2]) * FAR_TINT};
	}

	/** The defines of every Nether variant: the frame block's Nether members, and lib/nether.glsl. */
	static final String NETHER = "NETHER";

	private static boolean part(String name) {
		return Boolean.parseBoolean(System.getProperty(name, "true"));
	}

	/** A pass's Nether variant: how to build it, and the program once built. */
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
	/** The heat volume (N2), made with the variants; null before, or with its switch off. */
	private HeatVolume heat;
	/** The Nether's air (N3), for the frame and for the float scene, made with the variants; null before, or with its switch off. */
	private GpuProgram air, airScene;
	/** The falls given as landmarks (N4), nearest first: x, y, z of each one's foot in the world, and its height; and how many. */
	private final double[] falls = new double[FALLS * 4];
	private int fallCount;
	/** Whether the variants have been built: the first time the setting was seen on. */
	private boolean built;
	/** Whether the Nether's look is drawn this frame: the setting on, in the Nether, with the engine's lighting. */
	private boolean on;
	/** How much of the darkness there is (uNether.y): 1, less as Night Vision takes it back. */
	private float dark;

	NetherAtmosphere(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
	}

	/**
	 * The defines of a pass's Nether variant: its own, with NETHER and each of {@code parts} (the NETHER_... names) added.
	 */
	public static Map<String, String> defines(Map<String, String> usual, String... parts) {
		Map<String, String> more = new HashMap<>(usual);
		more.put(NETHER, "");
		for (String part : parts)
			more.put(part, "");
		return Map.copyOf(more);
	}

	/** The parts the relight of what others drew over the terrain (foreign/light.frag) is built with in the Nether. */
	static String[] lightingParts() {
		List<String> parts = new ArrayList<>();
		if (DARK)
			parts.add("NETHER_DARK");
		return parts.toArray(String[]::new);
	}

	/** The parts the lighting pass (terrain/resolve.frag) is built with in the Nether. */
	static String[] resolveParts() {
		return resolveParts(com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL46);
	}

	/**
	 * As {@link #resolveParts()}, for a device of this kind. On a device for OpenGL 4.1 without the heat volume and the
	 * shimmer that reads it: the volume is made by a compute shader, which 4.1 has not got, so it holds nothing there, and
	 * its texture would be the lighting pass's seventeenth where a Mac allows sixteen. (When the heat has a form for 4.1,
	 * stage 4 batch D, the pass must first be brought under the limit: TextureLimit41Test.)
	 */
	static String[] resolveParts(com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile profile) {
		boolean heat = HEAT && profile != com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
		List<String> parts = new ArrayList<>(List.of(lightingParts()));
		if (heat)
			parts.add("NETHER_HEAT");
		if (AIR)
			parts.add("NETHER_AIR");
		if (heat && SHIMMER)
			parts.add("NETHER_SHIMMER");
		// (lava fades a little into the fog with distance, keeping a faint glow)
		if (AIR && LAYERED)
			parts.add("NETHER_LAYERED");
		return parts.toArray(String[]::new);
	}

	/** The parts the passes that make the float scene the finished picture (util/fit.frag, foreign/take_back.frag's finishing) are built with in the Nether. */
	static String[] gradeParts() {
		return GRADE ? new String[] {"NETHER_GRADE"} : new String[0];
	}

	/** The parts the laying of the light in the air over the frame by depth (sky/air_over.frag) is built with in the Nether. */
	static String[] airOverParts() {
		return !AIR ? new String[0] : LAYERED ? new String[] {"NETHER_AIR", "NETHER_LAYERED"} : new String[] {"NETHER_AIR"};
	}

	/** The defines the Nether's air is built with (sky/volumetric.frag), without the float scene's. */
	static Map<String, String> airDefines() {
		List<String> parts = new ArrayList<>(List.of("NETHER_AIR"));
		if (HEAT)
			parts.add("NETHER_HEAT");
		// (the smoke rises where the heat volume says the air is hot)
		if (HEAT && SMOKE)
			parts.add("NETHER_SMOKE");
		if (LAYERED)
			parts.add("NETHER_LAYERED");
		return defines(Map.of("AIR_WITHOUT_SUN", ""), parts.toArray(String[]::new));
	}

	/**
	 * Says how to build {@code usual}'s Nether variant, which is built the first time the setting is seen on, and drawn
	 * with in its place in the Nether while the setting is on. Nothing is built here. A pass with no part to change (every
	 * part that would switched off) is given none.
	 */
	void register(GpuProgram usual, String[] parts, Supplier<GpuProgram> nether) {
		if (usual != null && parts.length > 0)
			variants.put(usual, new Variant(nether));
	}

	/** The program to draw with in {@code usual}'s place this frame: its Nether variant where there is one and the look is on, else itself. */
	GpuProgram swap(GpuProgram usual) {
		if (!on || usual == null)
			return usual;
		Variant variant = variants.get(usual);
		return variant == null || variant.made == null ? usual : variant.made;
	}

	/**
	 * Takes the frame's settings (TerrainRenderer.apply): builds the variants the first time the setting is on (so that going
	 * through a portal does not wait for them), and says whether the look is drawn.
	 */
	void apply(RendererSettings settings) {
		if (settings.netherAtmosphere() && !built) {
			built = true;
			for (Variant variant : variants.values())
				variant.made = variant.make.get();
			if (HEAT)
				heat = new HeatVolume(device, shaders);
			if (AIR) {
				// (as the walk under a sun is built: at half size, and for the float scene with SCENE_FLOAT alone)
				String fullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, defines(Map.of())).source();
				air = device.createProgram(ProgramDesc.graphics("sky/volumetric, Nether", fullscreen,
					GlslPreprocessor.process("sky/volumetric.frag", shaders, airDefines()).source()));
				airScene = TerrainRenderer.SCENE_FLOAT ? device.createProgram(ProgramDesc.graphics("sky/volumetric, float scene, Nether", fullscreen,
					GlslPreprocessor.process("sky/volumetric.frag", shaders, TerrainRenderer.withSceneFloat(airDefines())).source())) : null;
			}
		}
		on = built && settings.netherAtmosphere() && settings.nether() && settings.engineLighting();
		dark = DARK ? 1 - settings.nightVision() : 0;
	}

	/** Whether the Nether's look is drawn this frame. */
	public boolean on() {
		return on;
	}

	/** Whether the heat shimmer is driven by the heat volume this frame (N5): the regions that may be bent then reach over the hot air. */
	boolean shimmers() {
		return on && SHIMMER && heat != null;
	}

	/**
	 * The heat volume, for the client to give its seeds and window to (integration.NetherHeatScan): only while the look is
	 * drawn; null otherwise, or with its switch off.
	 */
	public HeatVolume heat() {
		return on ? heat : null;
	}

	/**
	 * The Nether's air, drawn in the place of the light in the air under a sun, which is not drawn without one
	 * (TerrainRenderer.airWithoutSun; sky/volumetric.frag built with AIR_WITHOUT_SUN), for the float scene or not; null while
	 * the look is not drawn, or with its switch off.
	 */
	GpuProgram air(boolean scene) {
		return on ? scene ? airScene : air : null;
	}

	/**
	 * The tall falls to show as landmarks (N4), from integration.NetherFalls: x, y, z of the middle of each one's foot in the
	 * world, and its height, four numbers each, nearest first; at most {@link #FALLS} are taken.
	 */
	public void setFalls(double[] given, int count) {
		fallCount = SMOKE && HEAT ? Math.min(count, FALLS) : 0;
		System.arraycopy(given, 0, falls, 0, fallCount * 4);
	}

	/** Before the frame's lighting: the heat volume's steps, while something changed in it has yet to settle. */
	void prepare() {
		if (on && heat != null)
			heat.spread();
	}

	/** Binds the heat volume for a pass whose Nether variant reads it (lib/nether.glsl's uNetherHeat), where there is one. */
	void bindHeat(List<TextureBinding> textures) {
		TextureBinding binding = on && heat != null ? heat.binding(TextureUnits.NETHER_HEAT) : null;
		if (binding != null)
			textures.add(binding);
	}

	/** Whether any variant has been built (for the tests: none is while the setting has never been on). */
	boolean built() {
		return built;
	}

	/** Puts the Nether's members of the frame's block (lib/terrain_frame.glsl, read only by the Nether variants). */
	void putUniforms(ByteBuffer u, int cameraBlockX, int cameraBlockY, int cameraBlockZ) {
		boolean volume = on && heat != null && heat.ready();
		int shown = on ? fallCount : 0;
		u.putFloat(FrameUniforms.NETHER, on ? 1 : 0).putFloat(FrameUniforms.NETHER + 4, on ? dark : 0).putFloat(FrameUniforms.NETHER + 8, volume ? 1 : 0)
			.putFloat(FrameUniforms.NETHER + 12, shown);
		for (int i = 0; i < shown; i++)
			u.putFloat(FrameUniforms.NETHER_FALLS + i * 16, (float) (falls[i * 4] - cameraBlockX)).putFloat(FrameUniforms.NETHER_FALLS + i * 16 + 4, (float) (falls[i * 4 + 1] - cameraBlockY))
				.putFloat(FrameUniforms.NETHER_FALLS + i * 16 + 8, (float) (falls[i * 4 + 2] - cameraBlockZ)).putFloat(FrameUniforms.NETHER_FALLS + i * 16 + 12, (float) falls[i * 4 + 3]);
		u.putFloat(FrameUniforms.NETHER_VOLUME, volume ? heat.originX(cameraBlockX) : 0).putFloat(FrameUniforms.NETHER_VOLUME + 4, volume ? heat.originY(cameraBlockY) : 0)
			.putFloat(FrameUniforms.NETHER_VOLUME + 8, volume ? heat.originZ(cameraBlockZ) : 0).putFloat(FrameUniforms.NETHER_VOLUME + 12, volume && HEAT_SHOWN ? 1 : 0);
	}

	@Override
	public void close() {
		for (Variant variant : variants.values())
			if (variant.made != null) {
				variant.made.close();
				variant.made = null;
			}
		variants.clear();
		if (heat != null) {
			heat.close();
			heat = null;
		}
		for (GpuProgram each : new GpuProgram[] {air, airScene})
			if (each != null)
				each.close();
		air = airScene = null;
		built = false;
	}
}
