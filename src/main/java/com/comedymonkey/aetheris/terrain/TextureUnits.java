package com.comedymonkey.aetheris.terrain;

/**
 * The texture units of every pass the terrain renderer and its parts draw with: the one place that says at which unit
 * each of a shader's samplers is read (its {@code layout(binding = N)}), for the code that binds the textures (review
 * TR13). They were literals at each binding, some through the kept bindings (PassBindings) and some made afresh each
 * frame in another class (the lighting pass's rays' answers at 10, 12, 14, 15, 16, 23 and 24 in FrameRays, the far
 * lamps' at 17 and 18 in FarLamps, the look table's at 20 in LookTable), so a new texture for a pass had to be given a
 * unit by reading every place that binds one for it.
 * <p>
 * One class for each shader file that reads textures (with the vertex shader it is built with), and each unit named as
 * the shader names its sampler, without the {@code u}: {@code uShadowNear} is {@code SHADOW_NEAR}. The shaders keep their
 * numbers as they were written; TextureUnitsTest holds every name here to the shader's own declaration, as each pass is
 * built, and every sampler a pass declares to a name here, and that no two samplers of one pass share a unit. (The
 * shaders do not take the numbers as defines: the passes' text is held to what it was before by SceneFloatTest, to the
 * character.) The samplers of the shared libraries, which every pass that includes them declares, are named once, at the
 * top.
 * <p>
 * Units bound through the kept bindings (PassBindings.bound) are below 16, the units it keeps for each user.
 */
final class TextureUnits {
	/** The far lamps' grid and their lamps (lib/lighting.glsl, uFarGridMap and uFarLampMap; FarLamps.bind). */
	static final int FAR_GRID_MAP = 17, FAR_LAMP_MAP = 18;
	/**
	 * The look table (lib/screen_fit.glsl, uLookTable; LookTable): a unit no pass that includes that file uses for anything
	 * else, bound by every draw of such a pass.
	 */
	static final int LOOK_TABLE = 20;
	/**
	 * The game's lightmap, in the passes that light from the G-buffer and relight what was drawn over it: where their
	 * fragment shaders read it, and where lib/fullscreen.vert reads its two fixed places once (LIGHTMAP_ENDS,
	 * TerrainRenderer.LIGHTING_TRIANGLE).
	 */
	static final int LIGHTING_LIGHTMAP = 5;
	/**
	 * The Nether's heat volume (lib/nether.glsl, uNetherHeat; HeatVolume, NetherAtmosphere.bindHeat): declared only by the
	 * passes' Nether variants that read it, at a unit none of them uses for anything else.
	 */
	static final int NETHER_HEAT = 26;

	private TextureUnits() {}

	/** The lighting pass (terrain/resolve.frag): TerrainRenderer's, and the rays' answers (FrameRays.bindForLighting). */
	static final class Resolve {
		static final int ALBEDO = 0, NORMAL = 1, MATERIAL = 2, LIGHT = 3, DEPTH = 4, LIGHTMAP = LIGHTING_LIGHTMAP, SHADOW_NEAR = 6, SHADOW_WIDE = 7,
			LIGHT_SHADOWS = 8, HISTORY = 9, LIGHT_CELLS = 11;
		/** The far shadow map (lib/lighting.glsl, FAR_SHADOW_UNIT, whose own number is this one's). */
		static final int SHADOW_FAR_MAP = 13;
		/** The rays' answers (FrameRays.bindForLighting). */
		static final int TRACED_LAMPS_STEADY = 10, TRACED_SUN = 12, TRACED_MIRROR = 14, TRACED_SUN_STEADY = 15, TRACED_BOUNCE = 16, TRACED_LAMPS = 23,
			TRACED_TINT_STEADY = 24;

		private Resolve() {}
	}

	/**
	 * The blended pass (terrain/forward.frag, with terrain/forward.vert or structure/forward.vert), the terrain's and the
	 * moving structures'.
	 */
	static final class Forward {
		static final int ATLAS = 0, LIGHTMAP = 1, NORMAL_ATLAS = 2, SPECULAR_ATLAS = 3, SCENE_DEPTH = 4, TRACED_MIRROR = 5, SHADOW_NEAR = 6,
			SHADOW_WIDE = 7, LIGHT_SHADOWS = 8, HISTORY = 9, SCENE_NORMALS = 10, LIGHT_CELLS = 11, BEHIND = 12, LATE_RAYS = 13, SEE_THROUGH = 14;
		/** The far shadow map, with {@code -Daetheris.farShadowsWaterEntities} (TerrainRenderer.withFarShadows): a unit the pass reads nothing else at. */
		static final int SHADOW_FAR_MAP = 15;
		/**
		 * The ripples on the water round the camera (lib/living_water.glsl, uRippleSurface; WaterRipples), read by the terrain's
		 * pass, built with living water, at a unit no other sampler of it uses.
		 */
		static final int RIPPLE_SURFACE = 27;
		/** The foam where waterfalls land (lib/waterfall_foam.glsl, uFoamField; WaterFoam), read by the same pass, built with WATERFALL_FOAM. */
		static final int FOAM_FIELD = 28;

		private Forward() {}
	}

	/**
	 * The G-buffer's passes (terrain/gbuffer.frag), the terrain's and the moving structures'; and the shadow maps'
	 * (terrain/shadow.frag), which are given the same list and read the atlas alone.
	 */
	static final class Gbuffer {
		static final int ATLAS = 0, NORMAL_ATLAS = 1, SPECULAR_ATLAS = 2, LENT_ATLAS = 3;

		private Gbuffer() {}
	}

	/**
	 * Where the see-through surfaces are, for the late rays (trace/seethrough.frag), and the water's depth for the mirrored
	 * rays (trace/water.frag), both drawn with the blended pass's vertex shader, which reads the lightmap; the see-through
	 * pass is given the atlases alone (FrameRays).
	 */
	static final class SeeThrough {
		static final int ATLAS = 0, LIGHTMAP = 1, NORMAL_ATLAS = 2, SPECULAR_ATLAS = 3;

		private SeeThrough() {}
	}

	/** The relight of what the game and other mods drew over the terrain (foreign/light.frag; PostChain). */
	static final class Foreign {
		static final int FOREIGN = 0, FOREIGN_DEPTH = 1, ALBEDO = 2, LIGHT = 3, TERRAIN_DEPTH = 4, LIGHTMAP = LIGHTING_LIGHTMAP, SHADOW_NEAR = 6,
			SHADOW_WIDE = 7, LIGHT_SHADOWS = 8, BEFORE_HAND = 9, LIGHT_AROUND = 10, LIGHT_CELLS = 11, LATE_RAYS = 12, SCENE = 14;
		/** The far shadow map, with {@code -Daetheris.farShadowsWaterEntities} (TerrainRenderer.withFarShadows): a unit the pass reads nothing else at. */
		static final int SHADOW_FAR_MAP = 13;

		private Foreign() {}
	}

	/** What the game and other mods drew, copied apart before it is relit, with {@code -Daetheris.foreignCopy} (foreign/copy.frag). */
	static final class ForeignCopy {
		static final int FRAME = 0, FRAME_DEPTH = 1, ALBEDO = 2, TERRAIN_DEPTH = 3;

		private ForeignCopy() {}
	}

	/** The light around what others drew, gathered from the terrain's layers (foreign/light_around.frag). */
	static final class LightAround {
		static final int ALBEDO = 0, LIGHT = 1;

		private LightAround() {}
	}

	/** The light around, spread across and down (foreign/light_around.frag with ACROSS or DOWN). */
	static final class LightAroundSpread {
		static final int BLOCKS = 0;

		private LightAroundSpread() {}
	}

	/** The frame taken back into the float scene, and its finishing (foreign/take_back.frag). */
	static final class TakeBack {
		static final int FRAME = 0, SCENE = 1;
		/** Its finishing's Nether variant's (NetherAtmosphere): the G-buffer's light levels, whose mark keeps the Nether's grade off lava. */
		static final int NETHER_LIGHT = 2;
		/**
		 * Its finishing's End variant's (EndAtmosphere): the G-buffer's light levels, whose marks keep the End's grade off the End
		 * portal and gateway and off lava.
		 */
		static final int END_MARKS = 3;

		private TakeBack() {}
	}

	/** The light in the air (sky/volumetric.frag). */
	static final class Volumetric {
		static final int DEPTH = 0, TERRAIN_DEPTH = 1, TERRAIN_NORMAL = 2, TERRAIN_LIGHT = 3, LAMPS_FOR_AIR = 4, SHADOW_NEAR = 6, SHADOW_WIDE = 7,
			LIGHT_SHADOWS = 8;

		private Volumetric() {}
	}

	/** The light in the air laid over the frame by depth (sky/air_over.frag). */
	static final class AirOver {
		static final int AIR = 0, DEPTH = 1, SCENE = 2;
		/** Its Nether variant's (NetherAtmosphere): the G-buffer's light levels, whose mark says where lava is. */
		static final int LIGHT = 3;

		private AirOver() {}
	}

	/** A plain stretch, and the light in the air laid over the frame by it (util/blit.frag). */
	static final class Blit {
		static final int SOURCE = 0, SCENE = 2;

		private Blit() {}
	}

	/** The clouds (sky/clouds.frag). */
	static final class Clouds {
		static final int DEPTH = 0, CLOUD_PATTERN = 1, SCENE = 2, CLOUD_SQUARES = 3;

		private Clouds() {}
	}

	/** The greatest of the clouds' pattern in each square of cells, made once from the pattern (sky/cloud_squares.frag). */
	static final class CloudSquares {
		static final int CLOUD_PATTERN = 0;

		private CloudSquares() {}
	}

	/** The sky (sky/sky.frag), whole, where seen and filled (SkyCover). */
	static final class Sky {
		static final int SKY_COVER = 0, TERRAIN_DEPTH = 1;

		private Sky() {}
	}

	/** Where the sky is left for the terrain to cover (sky/sky_cover.frag; SkyCover). */
	static final class SkyMarks {
		static final int LAST_PYRAMID = 0;

		private SkyMarks() {}
	}

	/** The culling of sections and of instanced parts against the depth pyramid (cull/sections.comp, cull/parts.comp). */
	static final class Cull {
		static final int PYRAMID_DEPTH = 0;

		private Cull() {}
	}

	/** A level of the depth pyramid, made from the one above (cull/pyramid.comp). */
	static final class Pyramid {
		static final int SOURCE = 0;

		private Pyramid() {}
	}

	/** The motion vectors (upscale/motion.frag). */
	static final class Motion {
		static final int DEPTH = 0, TERRAIN_DEPTH = 1, ALBEDO = 2;

		private Motion() {}
	}

	/** The motion vectors' debug view (upscale/motion_view.frag). */
	static final class MotionView {
		static final int MOTION = 3;

		private MotionView() {}
	}

	/** A plain copy (util/copy.frag). */
	static final class Copy {
		static final int SOURCE = 0;

		private Copy() {}
	}

	/** The End's haze over distant islands (end/far_haze.frag; EndAtmosphere, E6): the picture as it was, and the frame's depth. */
	static final class EndFarHaze {
		/** And the G-buffer's light levels, whose marks keep it off lava and the End portal and gateway. */
		static final int PICTURE = 0, DEPTH = 1, MARKS = 2;

		private EndFarHaze() {}
	}

	/** The float scene fitted into the frame (util/fit.frag). */
	static final class Fit {
		static final int SCENE = 0;
		/** Its Nether variant's (NetherAtmosphere): the G-buffer's light levels, whose mark keeps the Nether's grade off lava. */
		static final int NETHER_LIGHT = 2;
		/**
		 * Its End variant's (EndAtmosphere): the G-buffer's light levels, whose marks keep the End's grade off the End portal and
		 * gateway and off lava.
		 */
		static final int END_MARKS = 1;
		/** Built with FINISH_LIGHT (TerrainRenderer.finishLight): bloom's glow, kept aside for ray reconstruction. */
		static final int GLOW = 3;
		/** Built with FINISH_LIGHT: where the hand is (foreign/hand_shown.frag), which the glow is kept off. */
		static final int HAND = 4;

		private Fit() {}
	}

	/** Where the hand is, for a frame whose light goes to ray reconstruction (foreign/hand_shown.frag). */
	static final class HandShown {
		static final int FRAME = 0, BEFORE_HAND = 1;

		private HandShown() {}
	}

	/** The float scene converted, fitted, undone or kept for reflections (util/scene_convert.frag). */
	static final class SceneConvert {
		static final int SCENE = 0;

		private SceneConvert() {}
	}

	/** Bloom's gathering of what is bright (bloom/bright.frag). */
	static final class BloomBright {
		static final int FRAME = 0, LIGHT = 1, ALBEDO = 2, FRAME_DEPTH = 3, TERRAIN_DEPTH = 4, BEFORE_HAND = 5, BLENDED_GLOW = 6;

		private BloomBright() {}
	}

	/** Bloom's blur, across and down (bloom/blur.frag). */
	static final class BloomBlur {
		static final int SOURCE = 0;

		private BloomBlur() {}
	}

	/** Bloom's last step (bloom/composite.frag). */
	static final class BloomComposite {
		static final int NEAR = 0, WIDE = 1, SCENE = 2;

		private BloomComposite() {}
	}

	/** The signs' text (text/prepared.frag and text/prepared.vert; PreparedText). */
	static final class SignText {
		static final int PAGE = 0, LIGHTMAP = 1;

		private SignText() {}
	}

	/** Where the sun's rays begin (trace/depth.comp; FrameRays). */
	static final class TraceDepth {
		static final int SOURCE = 0, NORMALS = 1, MATERIAL = 2, SETTLED = 3;

		private TraceDepth() {}
	}

	/** Where the mirrored rays begin (trace/mirror.comp; FrameRays). */
	static final class TraceMirror {
		static final int SOURCE = 0, NORMALS = 1, MATERIAL = 2, WATER = 3;

		private TraceMirror() {}
	}

	/** Where the late rays begin (trace/late.comp; FrameRays). */
	static final class TraceLate {
		static final int FRAME_DEPTH = 0, TERRAIN_DEPTH = 1, ALBEDO = 2, SEE_THROUGH = 3, MIRROR_WAYS = 4;

		private TraceLate() {}
	}

	/** The sun's answer steadied over time (trace/denoise.frag; trace/steady_sun.comp on the shared steadying). */
	static final class SteadySun {
		static final int TRACED = 0, DEPTH = 1, KEPT = 2, KEPT_TINT = 3;
		/** Last frame's distance picture, on the shared steadying only. */
		static final int LAST_AHEAD = 4;

		private SteadySun() {}
	}

	/** The bounced light gathered (trace/bounce.frag; trace/bounce.comp by groups, and with STEADY on the shared steadying). */
	static final class Bounce {
		static final int TRACED = 0, DEPTH = 1, KEPT = 2, NORMALS = 3;
		/** Last frame's distance picture, on the shared steadying only. */
		static final int LAST_AHEAD = 4;

		private Bounce() {}
	}

	/** The lamps' shares steadied (trace/lamps.comp, and with STEADY on the shared steadying). */
	static final class Lamps {
		static final int TRACED = 0, DEPTH = 1, KEPT = 2, NORMALS = 3, LIGHT_CELLS = 4, LIGHTMAP = 5;
		/** The ages kept and last frame's distance picture, on the shared steadying only. */
		static final int KEPT_AGE = 6, LAST_AHEAD = 7;

		private Lamps() {}
	}

	/** The distance picture the shared steadying reads next frame (trace/steady_distance.frag). */
	static final class SteadyDistance {
		static final int DEPTH = 0;

		private SteadyDistance() {}
	}

	/** A step of spreading the Nether's heat volume (nether/heat.comp; HeatVolume): the last step's result. */
	static final class NetherHeat {
		static final int PREVIOUS = 0;
		/** The seeds, where the step is drawn (nether/heat.frag: no compute, so no buffer of them). */
		static final int SEEDS = 1;

		private NetherHeat() {}
	}

	/** The ripples' step (water/ripples.comp): the last step's field. */
	static final class WaterRipples {
		static final int PREVIOUS = 0;
		/** The window's heights, where the step is drawn (water/ripples.frag: no compute, so no buffer of them). */
		static final int SURFACES = 1;

		private WaterRipples() {}
	}

	/** The step of the foam where waterfalls land (water/foam.comp): the last step's field. */
	static final class WaterFoam {
		static final int PREVIOUS = 0;
		/** The window's blocks, where the step is drawn (water/foam.frag: no compute, so no buffer of them). */
		static final int BLOCKS = 1;

		private WaterFoam() {}
	}
}
