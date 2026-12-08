package com.comedymonkey.aetheris.terrain;

import com.comedymonkey.aetheris.far.FarTileSource;

/**
 * Everything the player's settings, and the few things the game says about the moment, tell the terrain renderer: given
 * to it whole, once a frame, before its first pass ({@link TerrainRenderer#apply}). The renderer reads its settings from
 * the record it was last given and from nowhere else, so a setting is written down in the config (integration's
 * AetherisConfig, which also makes this record from the config), here, and on the settings screen; there is no setter
 * and no field of the renderer's to keep in step with them (review INT-14).
 * <p>
 * The record holds each value as the renderer uses it: the constructor holds every number to the range the renderer
 * allows, as the renderer's setters used to. Two records that are equal therefore leave the renderer exactly as it was,
 * and the renderer acts only on a record that differs from the last.
 *
 * @param engineLighting     whether solid terrain is lit by the engine (sun, materials, parallax) or shaded exactly as
 *                           the game shades it
 * @param shadows            whether blocks cast shadows (they do only while the engine's lighting is on and there is a
 *                           sun or moon)
 * @param shadowDistance     how far from the camera shadows reach, in blocks
 * @param shadowSize         each shadow map's width and height in texels
 * @param relightForeign     whether entities and whatever else is drawn over the terrain are relit to match it (only
 *                           while the engine's lighting is on)
 * @param waterRipples       how strongly water ripples, 1 for the standard amount and 0 for still water
 * @param reflections        whether smooth surfaces and water mirror what the screen shows of the world (only while the
 *                           engine's lighting is on)
 * @param motionVectors      whether motion vectors are made each frame (stage U2); the motion debug layer makes them
 *                           whatever this says
 * @param clouds             whether the engine draws clouds and their shadows (only while its lighting is on, and where
 *                           the dimension has clouds)
 * @param farSource          where far terrain's tiles come from, or null for none (far.render.FarTerrainRenderer)
 * @param farOn              whether far terrain is wanted at all
 * @param farWorld           a number that is different for a different world or dimension
 * @param farNearChunks      how far the game's own terrain reaches, in chunks
 * @param farReach           how far out far terrain is drawn, in chunks
 * @param farDetail          how far from the camera far terrain's columns are one block wide; each coarser level of
 *                           detail reaches twice as far as the one before
 * @param glareAdapt         how far the eye has closed against glare: the whole picture is made this much less bright,
 *                           1 for not at all, down to about 0.7 looking straight at a high sun
 * @param volumetric         how strong the light in the air is, 1 for the standard amount and 0 for none
 * @param look               how much of the look there is (shaders/lib/look.glsl): 0 for the neutral picture to 1
 * @param bloom              how strong bloom is: 1 for the standard amount, 0 for none
 * @param tracedReflections  whether still water and smooth blocks mirror what rays find, while there is a tracer (and
 *                           reflections are on)
 * @param tracedFarTerrain   whether far terrain is in the rays' world while there is a tracer
 *                           (docs/phases/14-far-terrain-in-the-ray-scene.md): it then casts the sun's and moon's traced
 *                           shadows on everything, its own pixels take the traced answer, and traced reflections mirror
 *                           it. Off, far terrain keeps its own shadow map exactly as without it.
 * @param tracedBounce       how strong light that has bounced once is, while there is a tracer: 1 for as the rays find
 *                           it, 0 for none
 * @param tracedRefraction   whether light through glass is bent, while there is a tracer (SunTracer.setBentLight)
 * @param tracedLampRays     how many of the frame's rays are sent while there is a tracer
 *                           (docs/phases/15-cost-of-the-frames-rays.md): 1, every lamp in reach is asked about at every
 *                           pixel, every frame; 2, each pixel asks about half of them, the half changing every frame,
 *                           and the other half's answers are taken from the pixels beside it
 * @param tracedBounceRays   one pixel in this many, 1 to 4, is sent a bounced ray each frame, chosen afresh each frame,
 *                           and the bounced light is gathered from those
 * @param tracedFaintLamps   whether lamps too faint at a pixel to matter are asked about while there is a tracer (open
 *                           item RT28, docs/phases/15-culling-the-lights.md): 1, every lamp in reach, as the picture was
 *                           approved; 2, a lamp giving a rough surface less than a fiftieth of its lamps' light is
 *                           asked at one pixel of each two by two a frame, in turn, and the others take its answer from
 *                           that one (review LMP6; SunTracer.setFaintLamps)
 * @param underwater         whether the camera is under water, for the water's own colouring of what is seen through it
 *                           (shaders/lib/look.glsl)
 * @param underwaterDepth    how far below the water's surface the camera is, in blocks (0 when it is not under water)
 * @param underwaterCovered  whether that surface has something lying on it (ice)
 * @param eyeBlockLight      the game's block light where the eye is, 0 to 15, or -1 when it is not known: for the light
 *                           lamps give the air (shaders/sky/volumetric.frag), whether the game's light here agrees that a
 *                           lamp out of view could be lighting the air round the eye
 * @param eyeSkyLight        the sky light there, likewise
 * @param lightSources       whether light-giving blocks are lit as lights with a place and a direction, or only by the
 *                           game's light levels
 * @param lampDistance       how far from the camera lights are lit, in blocks (the setting Lamp Distance;
 *                           docs/phases/16-far-lamps.md). The 63 chosen near the camera are lit as they always were; every
 *                           other light within this distance is a far lamp, lit without rays (terrain.FarLamps). At
 *                           LIGHT_RANGE (48) there are none, exactly as before there were far lamps.
 * @param shadowedLights     how many of the nearest light sources cast shadows, 0 to 8
 * @param heldReach          a light the player is carrying, which lights what is round the camera: how far it reaches, in
 *                           blocks (the light level the carried thing would give as a block); 0 for none. The game's light
 *                           levels know nothing of it.
 * @param heldRed            its colour, with heldGreen and heldBlue
 * @param heldSides          which side of the screen a carried light is held on, for its glow: 0 for neither, 1 for the
 *                           right, 2 for the left, 3 for both (the hand and what it holds are told apart from the other
 *                           hand's only by where they are); and, four times as much added, which side a carried light
 *                           that burns is held on (a torch), for its flame
 * @param reliefDepth        how deep textures' relief is drawn, 1 for the standard quarter of a block and 0 for none
 * @param reliefShadows      whether relief shades itself
 * @param netherAtmosphere   whether the setting Nether Atmosphere is on (terrain.NetherAtmosphere): the Nether's own look,
 *                           drawn only in the Nether; off, everything is drawn as it was before it
 * @param nether             whether the dimension being drawn is the Nether
 * @param nightVision        how far Night Vision lights the dark, 0 for not at all to 1, as the game scales its own effect
 *                           (flickering in its last seconds): it takes back the Nether's darkness as it lifts the game's
 * @param endAtmosphere      whether the setting End Atmosphere is on (terrain.EndAtmosphere): the End's own look, drawn only
 *                           in the End; off, everything is drawn as it was before it
 * @param end                whether the dimension being drawn is the End
 * @param textureLights      whether the setting Glowing Textures Give Light is on: the light a texture's glowing parts lend
 *                           the rest of it is drawn (material.TextureGlow, terrain/gbuffer.frag). The lights such blocks
 *                           cast are recorded with the terrain's own (integration.terrain.TextureLights)
 */
public record RendererSettings(boolean engineLighting, boolean shadows, float shadowDistance, int shadowSize, boolean relightForeign, float waterRipples,
	boolean reflections, boolean motionVectors, boolean clouds, FarTileSource farSource, boolean farOn, int farWorld, int farNearChunks, int farReach,
	int farDetail, float glareAdapt, float volumetric, float look, float bloom, boolean tracedReflections, boolean tracedFarTerrain, float tracedBounce,
	boolean tracedRefraction, int tracedLampRays, int tracedBounceRays, int tracedFaintLamps, boolean underwater, float underwaterDepth,
	boolean underwaterCovered, int eyeBlockLight, int eyeSkyLight, boolean lightSources, double lampDistance, int shadowedLights, float heldReach,
	float heldRed, float heldGreen, float heldBlue, int heldSides, float reliefDepth, boolean reliefShadows, boolean netherAtmosphere, boolean nether,
	float nightVision, boolean endAtmosphere, boolean end, boolean textureLights) {
	/** The farthest the setting Lamp Distance goes, in blocks (docs/phases/16-far-lamps.md). */
	static final double MOST_LAMP_DISTANCE = 256;

	/**
	 * What the renderer has before it is given any settings: what it had from the start before there was a record, so a
	 * renderer that is never given one (as in the tests) draws as it always did. Far terrain's are what
	 * far.render.FarTerrainRenderer has from the start (nothing wanted, its first reach and detail), so that asking them of
	 * it would change nothing.
	 */
	public static final RendererSettings DEFAULTS = new RendererSettings(true, true, 96, 4096, true, 1, true, false, true, null, false, 0, 0, 96, 384, 1, 1, 1, 1,
		true, true, 1, true, 1, 1, 1, false, 0, false, -1, -1, true, ChosenLights.LIGHT_RANGE, 4, 0, 1, 1, 1, 0, 1, true, false, false, 0, false, false, false);

	/** Holds each number to the range the renderer allows, as its setters did. */
	public RendererSettings {
		look = Math.max(0, Math.min(1, look));
		bloom = Math.max(0, bloom);
		tracedBounce = Math.max(0, tracedBounce);
		tracedLampRays = Math.max(1, Math.min(2, tracedLampRays));
		tracedBounceRays = Math.max(1, Math.min(4, tracedBounceRays));
		tracedFaintLamps = Math.max(1, Math.min(2, tracedFaintLamps));
		underwaterDepth = underwater ? Math.max(0, underwaterDepth) : 0;
		underwaterCovered = underwater && underwaterCovered;
		eyeBlockLight = eyeBlockLight < 0 ? -1 : Math.min(eyeBlockLight, 15);
		eyeSkyLight = eyeSkyLight < 0 ? -1 : Math.min(eyeSkyLight, 15);
		lampDistance = Math.max(ChosenLights.LIGHT_RANGE, Math.min(lampDistance, MOST_LAMP_DISTANCE));
		shadowedLights = Math.max(0, Math.min(ChosenLights.MAX_SHADOWED_LIGHTS, shadowedLights));
		heldSides = Math.max(0, Math.min(15, heldSides));
		nightVision = Math.max(0, Math.min(1, nightVision));
	}

	/** Whether far terrain is wanted as {@code other} wants it: the same source, world, distances and detail. */
	boolean sameFar(RendererSettings other) {
		return farSource == other.farSource && farOn == other.farOn && farWorld == other.farWorld && farNearChunks == other.farNearChunks
			&& farReach == other.farReach && farDetail == other.farDetail && end == other.end;
	}
}
