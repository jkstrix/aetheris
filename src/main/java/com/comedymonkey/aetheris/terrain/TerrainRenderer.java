package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.far.render.FarTerrainRenderer;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc.Attribute;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc.ComponentType;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc.Conversion;
import com.comedymonkey.aetheris.gfx.buffers.GeometryArena;
import com.comedymonkey.aetheris.material.AtlasFill;
import com.comedymonkey.aetheris.material.AtlasImage;
import com.comedymonkey.aetheris.material.PbrAtlases;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * Draws the terrain the {@link TerrainStreamer} keeps on the GPU.
 * <p>
 * Solid and cutout terrain goes through the engine's G-buffer (docs/architecture/01-pipeline.md, section 3): it is drawn
 * into a set of layers that say what each surface is (colour, normal, material, light, depth), sharing the game's depth
 * buffer so everything the game draws afterwards is hidden by it and hides it correctly. A full-screen pass then turns
 * the layers into the picture, in the game's frame. That pass applies the game's own shading for now, so the picture
 * matches vanilla; the engine's lighting will replace it without the terrain pass changing.
 * <p>
 * Blended terrain (water, glass) is drawn straight into the game's frame, farthest first, because a pixel of it shows
 * more than one surface.
 * <p>
 * Which solid sections to draw is decided on the GPU ({@code cull/sections.comp}): a compute shader goes through the
 * list of sections ({@link SectionTable}), drops those outside the view or hidden behind terrain already drawn, and
 * writes the draw commands itself, so the CPU's work no longer grows with the number of sections. It runs twice a frame
 * around the building of a depth pyramid, so a section coming into view is drawn in that same frame
 * (docs/architecture/09-performance-strategy.md, section 3). Blended sections, which are few and must be drawn in
 * order, are still chosen and sorted on the CPU.
 * <p>
 * The renderer is the frame's coordinator: it runs the passes in their order, at the hooks the game gives it, and its
 * parts keep their own state (review TD12, TR13): the G-buffer and the other targets of the frame's size
 * ({@link GbufferTargets}), the frame's numbers every pass reads ({@link FrameUniforms}), the sun's shadow maps
 * ({@link SunShadowMaps}), the light sources chosen and their shadow pictures ({@link ChosenLights}), the tracer and the
 * frame's rays ({@link FrameRays}), the relight of what others drew, the picture kept for reflections and bloom
 * ({@link PostChain}), and the texture bindings kept from frame to frame ({@link PassBindings}). The player's settings
 * come whole, once a frame ({@link RendererSettings}, {@link #apply}).
 */
public final class TerrainRenderer implements AutoCloseable {
	public enum Pass {
		/** Solid and cutout geometry, through the G-buffer. */
		OPAQUE,
		/** Blended geometry, farthest first, straight into the frame. */
		TRANSLUCENT
	}

	/** Which G-buffer layer to show in place of the finished picture, for checking the layers by eye. */
	public enum DebugLayer {
		NONE("finished picture"), ALBEDO("base colour"), NORMAL("surface direction"), LIGHT("block light (red) and sky light (green)"),
		OCCLUSION("ambient occlusion"), DISTANCE("distance from the camera"), ROUGHNESS("roughness (white is rough)"),
		REFLECTANCE("reflectance (gold marks metals)"), EMISSION("light given off"), SUNLIGHT("how much of the sun's light arrives"),
		LIGHT_SHADOWS("light sources' shadows (white: lit by the nearest shadowed light; black: in its shadow; grey: out of its reach)"),
		REFLECTIONS("where a mirror would find something on the screen to show (white: found; black: not, and the stand-in is used)"),
		/**
		 * Not a layer of the G-buffer: the motion vectors (stage U2), drawn in place of the world once it is drawn, with the
		 * hand and the interface over them as usual. While this is shown they are made, whatever the setting says.
		 */
		MOTION("motion vectors: how far each pixel's surface has moved on the screen since last frame (grey: not at all; more or less red: across; more or less "
			+ "green: up; darker: drawn by the game or another mod, which get the camera's motion only; magenta: not on the screen last frame)");

		private final String description;

		DebugLayer(String description) {
			this.description = description;
		}

		public String description() {
			return description;
		}

		public DebugLayer next() {
			return values()[(ordinal() + 1) % values().length];
		}
	}

	/**
	 * What the game says about the frame being drawn.
	 *
	 * @param viewProjection      from camera-relative world position to clip space, as the game itself uses this frame
	 * @param targetWidth         the size of the game's frame
	 * @param depthHandle         the game's depth texture, as a texture identifier in the graphics API
	 * @param colorHandle         the game's colour texture, likewise
	 * @param atlasHandle         the block texture atlas, likewise
	 * @param lightmapHandle      the game's lightmap texture, likewise
	 * @param fogCylinder         the game's "cylinder" fog shape; otherwise distance in every direction
	 * @param sameShadeEverywhere the dimension lights every face alike (the Nether)
	 * @param lightX              the direction towards the sun, or towards the moon when the sun is down
	 * @param lightRed            that light's colour and strength, already dimmed for weather; zero where there is no sky
	 * @param skyRed              the colour of the sky overhead, as the game has it
	 * @param depthScale          the third and fourth numbers of the third column of the game's projection, with which a
	 *                            stored depth is turned back into a distance in front of the camera
	 * @param sunX                the direction towards the sun, wherever it is, above the horizon or below
	 * @param stars               how far the stars are out, as the game has it (0 by day to a half at night)
	 * @param moonPhase           0 (full) to 7
	 * @param eclipse             0 for none; 1 to 2 for an eclipse of the sun from its start to its end, 3 to 4 for one of the
	 *                            moon
	 * @param cloudHeight         how far above the camera the underside of the clouds is, in blocks; NaN where there are none
	 * @param cloudDrift          how far the clouds have drifted east, in blocks (wrapped, to stay precise)
	 * @param cloudCover          how much of the sky is cloud, 0 to 1
	 * @param aurora              how strong the northern lights are, 0 for none
	 * @param daylight            how far the game's own light from the sky is from its night level (0) to its day level (1)
	 * @param seconds             the game's own time in seconds, starting again every 180: what moving effects are timed by,
	 *                            so that a paused game or a recording made frame by frame shows them where they should be
	 * @param jitterX             the sub-pixel shift the game's projection carries this frame (stage U1 of
	 *                            docs/architecture/13-upscaling-and-frame-generation.md), across and up, in clip space for
	 *                            each unit of w; 0 when the world is not shifted. {@code viewProjection} includes it.
	 * @param jitterPhase         which phase of the shift's sequence this frame is, and how many it has (0 when not shifted)
	 */
	public record View(Matrix4fc viewProjection, double cameraX, double cameraY, double cameraZ, int targetWidth, int targetHeight,
		long depthHandle, long colorHandle, long atlasHandle, long lightmapHandle, float fogRed, float fogGreen, float fogBlue, float fogAlpha, float fogStart,
		float fogEnd, boolean fogCylinder, boolean sameShadeEverywhere, float lightX, float lightY, float lightZ, float lightRed,
		float lightGreen, float lightBlue, float seconds, float skyRed, float skyGreen, float skyBlue, float daylight, float depthScale, float depthOffset, float sunX, float sunY, float sunZ, float stars, float moonPhase, float aurora, float cloudHeight, float cloudDrift, float cloudCover, float eclipse,
		float jitterX, float jitterY, float jitterPhase, float jitterPhases) {
		/** A view whose projection carries no jitter. */
		public View(Matrix4fc viewProjection, double cameraX, double cameraY, double cameraZ, int targetWidth, int targetHeight,
			long depthHandle, long colorHandle, long atlasHandle, long lightmapHandle, float fogRed, float fogGreen, float fogBlue, float fogAlpha, float fogStart,
			float fogEnd, boolean fogCylinder, boolean sameShadeEverywhere, float lightX, float lightY, float lightZ, float lightRed,
			float lightGreen, float lightBlue, float seconds, float skyRed, float skyGreen, float skyBlue, float daylight, float depthScale, float depthOffset, float sunX, float sunY, float sunZ, float stars, float moonPhase, float aurora, float cloudHeight, float cloudDrift, float cloudCover, float eclipse) {
			this(viewProjection, cameraX, cameraY, cameraZ, targetWidth, targetHeight, depthHandle, colorHandle, atlasHandle, lightmapHandle, fogRed, fogGreen, fogBlue, fogAlpha,
				fogStart, fogEnd, fogCylinder, sameShadeEverywhere, lightX, lightY, lightZ, lightRed, lightGreen, lightBlue, seconds, skyRed, skyGreen, skyBlue, daylight,
				depthScale, depthOffset, sunX, sunY, sunZ, stars, moonPhase, aurora, cloudHeight, cloudDrift, cloudCover, eclipse, 0, 0, 0, 0);
		}

		/** Whether the projection carries a sub-pixel shift this frame. */
		public boolean jittered() {
			return jitterX != 0 || jitterY != 0;
		}
	}

	/** One section to draw this pass. */
	static final class Item {
		int block, baseVertex, indexCount;
		float x, y, z, distanceSquared;
	}

	/**
	 * Whether a solid block's roughness is widened where its normal map turns within a pixel (review SH20; terrain/gbuffer.frag,
	 * the variant that throws no fragment away), so that the highlights of polished blocks with a resource pack's normal maps
	 * do not glitter at a distance. Nothing changes without a normal map (vanilla's textures, the built-in pack). A few
	 * operations a fragment. On by default; {@code -Daetheris.normalRoughness=false} writes the roughness as the specular map
	 * gives it, as before. Read once.
	 */
	static final boolean NORMAL_ROUGHNESS = Boolean.parseBoolean(System.getProperty("aetheris.normalRoughness", "true"));
	/**
	 * Whether the lighting pass leaves the light from all round undarkened on an outline pixel (review SH2; terrain/resolve.frag,
	 * built with OUTLINE_AMBIENT): the way a face points is worked out there from the positions of neighbouring pixels on two
	 * surfaces, which points nowhere meaningful, and the light from all round was darkened for the surface's tilt from it, by
	 * up to two thirds, a dark pixel along the outlines of things wherever that light matters (shade, night, caves). Every
	 * other pixel is lit to the bit as before; where a face's direction cannot be had at all it is taken to face the eye, as
	 * the relighting pass does. A changed look, for the owner to see: off by default; {@code -Daetheris.outlineAmbient=true}
	 * turns it on. Two screen differences of depth and a test a pixel. Read once.
	 */
	static final boolean OUTLINE_AMBIENT = Boolean.parseBoolean(System.getProperty("aetheris.outlineAmbient", "false"));
	/**
	 * Whether the lighting pass rebuilds where each surface is from its distance ahead, not from its depth (review SH3). The
	 * G-buffer's depth layer holds gl_FragCoord.z as a 32-bit float, and with the game's near plane of 0.05 blocks a depth
	 * is about 1 - 0.05/d, where floats are 2^-24 apart: the distance can be told only to about d squared x 1.2e-6 blocks,
	 * 0.3 at 500 blocks, 1.2 at 1000, 4.8 at 2000, and undoing the view loses as much again. Far cliffs then have runs of
	 * pixels at one depth, and what is looked up from the place (the far shadow map, whose texels are under a block; the
	 * clouds' shadows; the mist's height; the way a face points, where SH2's outline test does not take over) is that
	 * coarse, and crawls as the camera turns. With it, the layer is two floats: the depth as before, which every other
	 * reader and every test against the game's depth reads as it did, and beside it the distance ahead, 1/gl_FragCoord.w,
	 * exact at any range, which the G-buffer's shaders always write (terrain/gbuffer.frag, far/terrain.frag, Flywheel's
	 * flywheel/gbuffer.frag; a one-float layer drops it). The lighting pass (terrain/resolve.frag, LINEAR_DISTANCE) then
	 * takes the place at that distance on the line of sight through the pixel (lib/terrain_frame.glsl, placeAtDistance).
	 * The effect is suspected, not seen; it changes where the far places are, a little, so the picture: off by default,
	 * {@code -Daetheris.linearDistance=true} turns it on, at 4 more bytes a pixel (33 MB at 3840x2160). Off, the layer is
	 * one float as before and the second number the shaders write goes nowhere. Read once.
	 */
	static final boolean LINEAR_DISTANCE = Boolean.parseBoolean(System.getProperty("aetheris.linearDistance", "false"));
	/**
	 * Whether the blended pass's search of the screen for what a surface mirrors (lib/reflection.glsl; water where no ray
	 * answered, glass, ice and the like where none was sent) takes the mirrored line to meet the terrain only within a thin
	 * slab behind what the screen shows, a fixed half a block and a little more far off, and only where the terrain faces
	 * it, trusting what it met less the farther the line went. The slab grew with the search's steps, to some thirteen
	 * blocks far out, and the line was taken to meet whatever nearer thing stood in front of it: rectangles of the wrong
	 * parts of the scene in smooth glass. The lighting pass's search (smooth solid blocks, far water) is as it was. On by
	 * default; {@code -Daetheris.tightReflections=false} builds the blended pass with the search as it was. Read once.
	 */
	static final boolean TIGHT_REFLECTIONS = Boolean.parseBoolean(System.getProperty("aetheris.tightReflections", "true"));

	/**
	 * What the light in the air under the sun is built with (sky/volumetric.frag): its haze from the sky's colour, as set.
	 */
	static Map<String, String> airDefines() {
		Map<String, String> defines = new java.util.HashMap<>();
		if (HAZE_FROM_SKY)
			defines.put("HAZE_FROM_SKY", "");
		return Map.copyOf(defines);
	}

	/**
	 * With living water (lib/living_water.glsl; integration.terrain.LivingWater): for the terrain's blended pass, its vertex
	 * shader and its fragment shader alike (the moving structures' pass has no flow, and its vertex shader none of what this
	 * reads). Nothing it reads is written while its switches are off, and the water is then drawn as it was.
	 */
	static Map<String, String> withLivingWater(Map<String, String> defines) {
		Map<String, String> with = new java.util.HashMap<>(defines);
		with.put("LIVING_WATER", "");
		// (and with waterfalls' foam, lib/waterfall_foam.glsl, which reads nothing while its field is off: WaterFoam)
		with.put("WATERFALL_FOAM", "");
		if (WATER_TEXELS)
			with.put("WATER_TEXELS", "");
		return Map.copyOf(with);
	}

	/**
	 * Whether water's moving patterns (the swell's lean, the ripples, the flow, the rings, the light on its bed) are worked
	 * out for each texel of the world, a sixteenth of a block, and not for each pixel of the screen (terrain/forward.frag,
	 * WATER_TEXELS), so that they move in squares the size of the game's own textures'. The owner, 2026-12-07: "The current
	 * moving textures and waves on water don't read as voxels, they are too smooth", "They need to read as minecraft
	 * texture resolution". On; {@code -Daetheris.waterTexels=false} turns it off, and the water is then as smooth as it
	 * was. Read once.
	 */
	static final boolean WATER_TEXELS = Boolean.parseBoolean(System.getProperty("aetheris.waterTexels", "true"));

	/** The defines terrain/forward.frag is built with, for the terrain's blended pass and the moving structures' alike. */
	static Map<String, String> forwardDefines() {
		return withFarShadows(TIGHT_REFLECTIONS ? Map.of() : Map.of("SEARCH_AS_BEFORE", ""), TextureUnits.Forward.SHADOW_FAR_MAP);
	}

	/**
	 * Whether the lighting pass reads the far shadow map within the drawn sun's maps too, and not only beyond the wide one
	 * (open item FR2; lib/lighting.glsl sunArrives, FAR_SHADOWS_NEAR): a far mountain then shades the ground near the
	 * camera. Only what stands more than {@link #FAR_SHADOWS_NEAR_LIFT} blocks from a point towards the sun shades it by
	 * the far map, so that far terrain's coarse copy of the game's terrain does not shade that terrain a second time. It
	 * matters only where the sun's light is taken from shadow maps: with far terrain in the rays' world (Traced Far
	 * Terrain) rays already answer for far mountains. A change of picture, and four more readings of the far map at every
	 * lit pixel within the wide map; off by default: {@code -Daetheris.farShadowsNear=true} turns it on. Read once.
	 */
	static final boolean FAR_SHADOWS_NEAR = Boolean.parseBoolean(System.getProperty("aetheris.farShadowsNear", "false"));
	/** How far towards the sun, in blocks, what shades a point within the drawn maps by the far map must stand ({@code -Daetheris.farShadowsNearLift}). */
	static final int FAR_SHADOWS_NEAR_LIFT = Integer.getInteger("aetheris.farShadowsNearLift", 32);

	/**
	 * Whether lava on the move (falls, streams) is drawn moving (integration.terrain.LavaFalls marks it; lib/lava.glsl,
	 * lavaFallSurface, lavaFlowSurface). Part of the look; on by default since the owner saw it (2026-12-03: "Looks good",
	 * "Yes, all on"). {@code -Daetheris.lavaFall=false} turns it off, and the passes are then built without LAVA_FALL and
	 * are what they were to the character (SceneFloatTest). Read once.
	 */
	public static final boolean LAVA_FALL = Boolean.parseBoolean(System.getProperty("aetheris.lavaFall", "true"));
	/**
	 * Whether lava that a traced mirrored ray meets (a polished floor or still water showing lava, on the screen or off it)
	 * is drawn as it is seen straight, in its own light and with the look's pattern (vk/traced_light.comp, lavaMet), rather
	 * than lit as ground is, by its light level, which showed it as dull orange. On by default since the owner saw it
	 * (2026-12-03); {@code -Daetheris.lavaInMirrors=false} turns it off. Read once.
	 */
	public static final boolean LAVA_IN_MIRRORS = Boolean.parseBoolean(System.getProperty("aetheris.lavaInMirrors", "true"));

	/**
	 * The defines lib/fullscreen.vert is built with for the passes that light from the G-buffer and relight what was drawn
	 * over it (terrain/resolve.frag, foreign/light.frag, which define LIGHTMAP_ENDS themselves): it works out the game's
	 * lightmap at its two fixed places once, from the lightmap at the unit they read it at (TextureUnits.LIGHTING_LIGHTMAP;
	 * review SH6).
	 */
	static final Map<String, String> LIGHTING_TRIANGLE = Map.of("LIGHTMAP_ENDS", Integer.toString(TextureUnits.LIGHTING_LIGHTMAP));

	/** The defines terrain/resolve.frag is built with: it reads the far shadow map (and within the drawn maps too with FAR_SHADOWS_NEAR). */
	static Map<String, String> resolveDefines() {
		Map<String, String> defines = new java.util.HashMap<>();
		defines.put("FAR_SHADOWS", "");
		if (FAR_SHADOWS_NEAR)
			defines.put("FAR_SHADOWS_NEAR", Integer.toString(Math.max(1, FAR_SHADOWS_NEAR_LIFT)));
		// (SH2: the light from all round left undarkened on outline pixels)
		if (OUTLINE_AMBIENT)
			defines.put("OUTLINE_AMBIENT", "");
		if (LAVA_FALL)
			defines.put("LAVA_FALL", "");
		// (SH3: places rebuilt from the distance ahead)
		if (LINEAR_DISTANCE)
			defines.put("LINEAR_DISTANCE", "");
		return Map.copyOf(defines);
	}
	/**
	 * The defines terrain/gbuffer.frag is built with, for the terrain: these, LAVA_FALL with {@link #LAVA_FALL}, and
	 * TEXTURE_LIGHTS, the light a texture's glowing parts lend the rest of it (the setting Glowing Textures Give Light),
	 * which reads nothing and changes nothing while the frame's block says the setting is off (uRayShares.w).
	 */
	static Map<String, String> gbufferDefines(Map<String, String> these) {
		Map<String, String> defines = new java.util.HashMap<>(these);
		if (LAVA_FALL)
			defines.put("LAVA_FALL", "");
		defines.put("TEXTURE_LIGHTS", "");
		defines.put(TEXTURE_GLOW_BLOOM, "");
		return Map.copyOf(defines);
	}

	/**
	 * What terrain/gbuffer.frag and bloom/bright.frag are both built with: a point of the terrain that glows only because a
	 * resource pack's specular map says so (glowing ores, a vein of lava painted into a rock) is marked in the G-buffer,
	 * and bloom spreads half as much of its light. The owner, 2026-12-08, of the glowing ores: "I would lower the bloom on
	 * emissive textures"; asked which, texture glow only, always, by half. Lamps, flames, lava and portals bloom as before.
	 */
	static final String TEXTURE_GLOW_BLOOM = "TEXTURE_GLOW_BLOOM";
	private static final int COMMAND_BYTES = 20, DRAW_BYTES = 16;
	/**
	 * The culling pass for one face of one light's shadow pictures, whose lists are filled again for each (the passes before
	 * it are the view's two and the sun's two maps: CulledLists).
	 */
	private static final int LIGHT_LIST = CulledLists.LIGHT_PASS;
	/** How bright the picture is made before it is fitted to the screen: under a full sun, and with no sun at all. */
	private static final float EXPOSURE_DAY = 0.62f, EXPOSURE_NIGHT = 1.0f;
	/**
	 * How much light from all round a place open to the sky gets under a full sun, as a multiple of the sky's share of
	 * the game's light. More than 1 because it stands for two things: the sky itself, and sunlight bounced off the ground
	 * and walls round about, which the engine does not work out yet. It was a half, then 0.85; both times the project
	 * owner found daylight shade too dark ("there should be enough light bouncing around"). Sunlit to shaded is now
	 * about three to one. Under cover the game's sky light falls, and this light with it.
	 */
	private static final float SKY_FILL_DAY = 0.9f;
	/**
	 * Whether the passes that write the picture (the lighting pass, water and glass, the light in the air, bloom) add a
	 * grain of half a step of the eight-bit screen at their last line, as the sky always has (review SH16;
	 * lib/screen_grain.glsl): bands are gone from night haze, deep water, lamps' glow and bloom's skirts, and no
	 * pixel moves by more than half a step. A hash a pixel in each. On by default; {@code -Daetheris.screenGrain=false} adds
	 * none, as before. Read once.
	 */
	static final boolean SCREEN_GRAIN = Boolean.parseBoolean(System.getProperty("aetheris.screenGrain", "true"));
	/**
	 * Whether the edges of the clouds' shadows on the ground (and in the light in the air, and on water) are softened over a
	 * width in blocks, some ten under a high sun and more under a low one, in place of a fixed share of the clouds' pattern,
	 * which is a block or two where the pattern changes fast (lib/clouds.glsl, cloudShadow; the owner's request of
	 * 2026-12-02). The middle of each shadow and where it lies are as they were. No more readings of the pattern: how fast
	 * it changes comes from the same hashes, for a few more operations wherever a cloud's shadow is asked for. On by default;
	 * {@code -Daetheris.softCloudShadows=false} gives the edges as before. Read once; told to the shaders by a 2 in place
	 * of the 1 that says there are clouds.
	 */
	static final boolean SOFT_CLOUD_SHADOWS = Boolean.parseBoolean(System.getProperty("aetheris.softCloudShadows", "true"));
	/**
	 * Whether the engine's passes keep the finished picture in a target of their own in sixteen-bit floats (the float
	 * scene, GbufferTargets.scene) and fit it to the game's eight-bit frame once, with the screen's grain, at the end of
	 * the engine's blended stage (review SH15, stage 1; util/fit.frag). The picture is the same finished colour as before,
	 * fitted to the screen in each pass as before; only it is no longer cut to eight bits between the passes: the sky and
	 * the lighting pass write the frame as before and the float scene beside it, without the grain; the relight writes
	 * what it relights into both, and takes back into the float scene what the game drew into the frame alone and is not
	 * relit (a creature's round shadow, a block's cracks, a sky the game draws; lib/scene_take_back.glsl), as a pass of
	 * its own does after the glowing text and while the relight is switched off; and from there the water and glass, the
	 * clouds, the light in the air and bloom draw into the float scene alone, and the copies kept for next frame's
	 * reflections and for water to look through are taken from it. Smooth bright gradients mirrored in water no longer
	 * step, and the haze, deep water and bloom's skirts no longer band. Every pass that writes into the float scene is
	 * built a second time with SCENE_FLOAT, in which it adds no grain of its own (lib/screen_grain.glsl: the grain is
	 * added once, by the fit, always, the sky needing it) and holds what it writes to the range the eight-bit frame held
	 * it to. A frame takes the float scene only with the engine's lighting on, no layer of the G-buffer shown, the targets
	 * made for the frame, and for the frame's main view (not another view of the world drawn in the frame, nor a panoramic
	 * screenshot); any other frame is drawn exactly as before, and so is the hand, which is drawn after the fit. What it
	 * costs: one more target of the frame's size at eight bytes a pixel; the light in the air, what is behind the water and
	 * the copy kept for reflections at twice their size; the second target the sky, the lighting pass and the relight
	 * write; and the fit, one pass over the frame. Off by default; {@code -Daetheris.sceneFloat=true} turns it on; with it
	 * off nothing of it is made or built and every frame is drawn as before. It stays off with the relight by way of a
	 * copy ({@code -Daetheris.relightCopy=true}, PostChain), which relights from a copy it cannot write the float scene
	 * from. Stage 2 (SCENE_LIGHT), on by default, turns it on as well. Read once.
	 */
	static final boolean SCENE_FLOAT = (Boolean.parseBoolean(System.getProperty("aetheris.sceneFloat", "false"))
		|| Boolean.parseBoolean(System.getProperty("aetheris.sceneLight", "true")))
		&& !Boolean.getBoolean("aetheris.relightCopy");
	/**
	 * Whether the float scene holds light, not finished colour (review SH15, stage 2; lib/screen_fit.glsl): every pass that
	 * writes it still works out its finished colour with its maths unchanged, and keeps the light that colour stands for
	 * (the fit undone: the look's grade, then the curve), and beside it, where the colour is white already, the light that
	 * was above what the screen can show (lamps, lava, the sun: lib/screen_fit.glsl, sceneLight); every pass that reads it
	 * fits it to the screen first (the fit at the end of the blended stage, util/fit.frag; the copy water looks through;
	 * the taking back of what the game drew, which compares the frame with the float scene fitted). The light in the air
	 * and the clouds lay their colour over the picture by reading their own pixel of the float scene, fitting it, laying
	 * the colour over in finished colour as the frame's blending did, and keeping that undone, so their look is as it was.
	 * Bloom gathers what glows as light, as bright as it is, and adds its glow to the light of the float scene
	 * (bloom/bright.frag, bloom/composite.frag; its strength in light is a first choice, for the owner to tune). The
	 * picture kept for next frame's reflections is the finished picture with only the curve undone (what the reflections
	 * undid of it themselves before, lib/reflection.glsl, fromScreen), with the light above beside it, so what is reflected
	 * looks as it did but for lamps, lava and the sun, which are reflected as bright as they are; it is read as it is. Water
	 * is drawn whole in its own shader and is as it was. Glass and ice, whose layers the card blends over each other and
	 * over the picture, are blended in light: the one change of look this stage cannot avoid, beside the ones it is for
	 * (bloom, and the brightest things reflected) ({@code -Daetheris.sceneLightGlass=false} blends them in finished colour
	 * as before: SCENE_LIGHT_GLASS). By day with the look on, a white the grade did not make (the sun's glare, the tops of
	 * clouds, snow the game draws) comes back from the float scene with a little less blue, the grade being unable to make
	 * it (lib/screen_fit.glsl, lookUngrade). What it
	 * costs: the fit and its undoing at every pass that writes or reads the float scene (a few dozen operations a pixel);
	 * the clouds, the light in the air and bloom's last step read their own pixel. Implies the float scene (SCENE_FLOAT),
	 * whose switch it turns on. On by default since the owner saw it (2026-12-03: "a much more natural bloom and feel");
	 * {@code -Daetheris.sceneLight=false} turns it off, and with -Daetheris.sceneFloat unset the picture is then exactly as
	 * it was before SH15. With it off nothing of it
	 * is built, and the float scene is stage 1's. Read once.
	 */
	static final boolean SCENE_LIGHT = SCENE_FLOAT && Boolean.parseBoolean(System.getProperty("aetheris.sceneLight", "true"));
	/**
	 * With the float scene holding light (SCENE_LIGHT): whether glass and ice are blended over the picture in light, as the
	 * card blends them (true, the default), or in finished colour as before (false: {@code -Daetheris.sceneLightGlass=false}).
	 * In finished colour, the float scene is fitted to the screen where the copy water looks through is taken
	 * (util/scene_convert.frag), the blended pass draws into it as stage 1's does, and it is turned back to light after it;
	 * what was brighter than the screen's white is lost where glass or water is drawn. One more pass over the frame in a
	 * frame with glass or water in view. Read once.
	 */
	static final boolean SCENE_LIGHT_GLASS = SCENE_LIGHT && Boolean.parseBoolean(System.getProperty("aetheris.sceneLightGlass", "true"));

	/**
	 * Whether the float scene is on (SCENE_FLOAT), for what brings the picture up to the window's size once the world is
	 * drawn (integration.Upscaling, integration.DlssUpscaling): with it, the temporal upscaler, DLSS and motion blur work on
	 * the float scene, not on the game's eight-bit frame (finishedScene).
	 */
	public static boolean sceneFloatOn() {
		return SCENE_FLOAT;
	}

	/** A pass's defines with SCENE_FLOAT added: those of the variant the float scene draws with (SCENE_FLOAT). */
	/** The lighting pass's defines with NOTHING_BENDS added: those of its variant that bends nothing (resolveStraightProgram). */
	static Map<String, String> withNothingBent(Map<String, String> defines) {
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("NOTHING_BENDS", "");
		return Map.copyOf(more);
	}

	/** The lighting pass's defines with NO_HEAT_BENDS added: those of its variant in which no heat bends (resolveNoHeatProgram). */
	static Map<String, String> withNoHeatBent(Map<String, String> defines) {
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("NO_HEAT_BENDS", "");
		return Map.copyOf(more);
	}

	static Map<String, String> withSceneFloat(Map<String, String> defines) {
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("SCENE_FLOAT", "");
		return Map.copyOf(more);
	}

	/**
	 * A pass's defines with SCENE_FLOAT and SCENE_LIGHT added: those of its variant for the float scene holding light
	 * (SCENE_LIGHT). With {@code -Daetheris.lookTable=false}, LOOK_UNGRADE_EXACT as well: the look's grade undone by the
	 * sums at every pixel, not by the table (LookTable).
	 */
	static Map<String, String> withSceneLight(Map<String, String> defines) {
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("SCENE_FLOAT", "");
		more.put("SCENE_LIGHT", "");
		if (!LookTable.ASKED)
			more.put("LOOK_UNGRADE_EXACT", "");
		return Map.copyOf(more);
	}

	/** The sky's defines (sky/sky.frag, here and in SkyCover): these, with SEA_EDGE_FOG while {@link #SEA_EDGE_FOG} is on. */
	static Map<String, String> skyDefines(Map<String, String> defines) {
		return skyDefines(defines, SEA_EDGE_FOG);
	}

	static Map<String, String> skyDefines(Map<String, String> defines, boolean seaEdgeFog) {
		if (!seaEdgeFog)
			return defines;
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("SEA_EDGE_FOG", "");
		return Map.copyOf(more);
	}

	/** A pass's defines for the float scene as this run has it: holding light (SCENE_LIGHT) or finished colour (SCENE_FLOAT). */
	static Map<String, String> withScene(Map<String, String> defines) {
		return SCENE_LIGHT ? withSceneLight(defines) : withSceneFloat(defines);
	}

	/**
	 * The blended pass's defines for the float scene as this run has it (the terrain's and the moving structures'): with the
	 * float scene holding light and glass blended in finished colour (SCENE_LIGHT_GLASS off), SCENE_GLASS_FINISHED as well,
	 * which draws into the float scene in finished colour as stage 1's pass does while still reading the reflections' copy
	 * as it is kept in that stage.
	 */
	static Map<String, String> forwardSceneDefines(Map<String, String> defines) {
		return forwardSceneDefines(defines, com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL46);
	}

	/** As {@link #forwardSceneDefines(Map)}, for a device of this kind (see {@link #forwardSceneLightDefines}). */
	static Map<String, String> forwardSceneDefines(Map<String, String> defines, com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile profile) {
		if (!SCENE_LIGHT)
			return withScene(defines);
		if (SCENE_LIGHT_GLASS)
			return forwardSceneLightDefines(defines, profile);
		Map<String, String> more = new java.util.HashMap<>(forwardSceneLightDefines(defines, profile));
		more.put("SCENE_GLASS_FINISHED", "");
		return Map.copyOf(more);
	}

	/**
	 * The blended pass's defines for the float scene holding light. On a device for OpenGL 4.1 with LOOK_UNGRADE_EXACT:
	 * a Mac lets one stage read 16 textures, this pass reads 16 before the look's table, and so there it undoes the look's
	 * grade by the sums the table was filled from (as every pass does with {@code -Daetheris.lookTable=false}).
	 */
	static Map<String, String> forwardSceneLightDefines(Map<String, String> defines, com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile profile) {
		Map<String, String> more = new java.util.HashMap<>(withSceneLight(defines));
		if (profile == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41)
			more.put("LOOK_UNGRADE_EXACT", "");
		return Map.copyOf(more);
	}
	/** The order the blended pass draws in, farthest first: what farthestOrder gives, without moving the items (TerrainTest). */
	static final Comparator<Item> FARTHEST_FIRST = (a, b) -> Float.compare(b.distanceSquared, a.distanceSquared);

	private final GfxDevice device;
	private final TerrainStreamer terrain;
	private final GpuProgram forwardProgram, gbufferProgram, gbufferPlainProgram, resolveProgram, cullProgram, pyramidProgram, shadowProgram, skyProgram,
		cloudsProgram, volumetricProgram, blitProgram;
	/**
	 * The shadow pictures' program for the quads no fragment of which is thrown away (the first kind of drawCulled and
	 * drawListed): terrain/shadow.frag built without its discard and its read of the atlas, the depth it writes the same.
	 */
	private final GpuProgram shadowPlainProgram;
	/**
	 * The half-size light in the air laid over the frame with regard to depth (review SH17; sky/air_over.frag), in place of
	 * the plain stretch: each of the four half-size pixels round a full-size one counts as the stretch counts it, only as far
	 * as the depth it was worked out from is near the pixel's own, so the haze of far hills no longer leaks a pixel or two
	 * onto the outline of a near tree or roof (nor the near thing's lack of it onto the hills). The same picture away from
	 * such outlines. Nine texel reads a full-size pixel in place of one blended read: about 0.03 to 0.08 ms at 3840x2160.
	 * Measured in batch 12 at no cost to be seen; on by default (the owner's decision of 2026-12-02);
	 * {@code -Daetheris.airByDepth=false} stretches it as before. Read once.
	 */
	static final boolean AIR_BY_DEPTH = Boolean.parseBoolean(System.getProperty("aetheris.airByDepth", "true"));
	/**
	 * Whether the haze over far terrain takes the colour of the sky behind it and a depth in blocks (review SH19;
	 * sky/volumetric.frag built with HAZE_FROM_SKY). The haze was the fog's one colour in every direction, so a far ridge
	 * faded towards a colour that was not that of the sky it stood against; beyond 200 blocks it now goes over, by 800, to
	 * the sky's own colour along that heading, as the sky pass draws it with the look's, bright towards the sun and blue
	 * away from it. And its depth was a share of far terrain's reach, so a mountain was hazier at a short reach than at a
	 * long one; it is now 691 blocks, the share the default reach of 96 chunks gave, so at that reach it is as it was. The
	 * sky's sums once a half-size pixel beyond 200 blocks (two scatterings), some 0.02 to 0.05 ms at 3840x2160 with far
	 * terrain in view. A changed look of distance, for the owner: off by default; {@code -Daetheris.hazeFromSky=true}
	 * turns it on. Read once.
	 */
	static final boolean HAZE_FROM_SKY = Boolean.parseBoolean(System.getProperty("aetheris.hazeFromSky", "false"));
	/**
	 * Whether the sea fades into fog where the drawing of it stops (the owner, 2026-12-03: "That's where the rendering
	 * stops, at the end of rendering distance underwater should fog"). Two parts: far terrain gives the sea's surface to
	 * the empty columns of its tiles round which the sea lies (far.render.FarMesher, Holes in the sea), which were pale
	 * flat oblongs of sky on the sea; and sky/sky.frag, built with SEA_EDGE_FOG, colours the sky seen from under water as
	 * the water colours whatever is seen through it (lookWater), but for the window on the sky straight overhead, so that
	 * where the world drawn ends under water it ends in the water's own fog and not in the bright sky. Asked for by the
	 * owner: on by default; {@code -Daetheris.seaEdgeFog=false} gives the picture as before (FarMesher reads the same
	 * switch). Read once.
	 */
	public static final boolean SEA_EDGE_FOG = Boolean.parseBoolean(System.getProperty("aetheris.seaEdgeFog", "true"));
	/** The most boxes of things the relighting of what others drew treats apart (setEntityBoxes; uEntityBoxes's room). */
	public static final int MOST_ENTITY_BOXES = 32;
	/** How many numbers a box takes in setEntityBoxes. */
	public static final int ENTITY_BOX_NUMBERS = 8;
	/** The boxes given last (setEntityBoxes), where they are in the world, and how many. */
	private final double[] entityBoxes = new double[MOST_ENTITY_BOXES * ENTITY_BOX_NUMBERS];
	private int entityBoxCount;
	private final GpuProgram airOverProgram;
	/**
	 * The passes that draw into the float scene, built with SCENE_FLOAT (see there): the blended pass, the lighting pass,
	 * the sky, the clouds and the light in the air. Null while the switch is off.
	 */
	private final GpuProgram forwardSceneProgram, resolveSceneProgram, skySceneProgram, cloudsSceneProgram, volumetricSceneProgram;
	/**
	 * The lighting pass built without its bending of the picture (NOTHING_BENDS: the heat over lava, and what is seen beside
	 * a portal), and the same for the float scene; on the device for OpenGL 4.1 only, null elsewhere. Drawn with in a frame
	 * in which nothing can bend ({@link #findBending} found both regions empty), where the usual pass would bend nothing
	 * either: the picture is the same to the bit. Why it is built at all: a Mac's driver spends the time of that part of
	 * the shader on every pixel whether or not the pixel takes it (measured on an Apple M5, 1708x960, plain ground filling
	 * the screen: 56 frames a second with it, 79 without).
	 */
	private final GpuProgram resolveStraightProgram, resolveSceneStraightProgram;
	/**
	 * And built without the heat's bending alone (NO_HEAT_BENDS), for a frame in which no heat can bend but a portal may:
	 * which is every frame without lava in view while the look is on and a texture's specular map gives light, since the
	 * portals' region is then the whole screen (Bending). Likewise on OpenGL 4.1 only, and the same picture to the bit.
	 */
	private final GpuProgram resolveNoHeatProgram, resolveSceneNoHeatProgram;
	/** The float scene fitted to the game's frame, with the screen's grain (util/fit.frag); null while the switch is off. */
	private final GpuProgram fitProgram;
	/**
	 * With the float scene holding light (SCENE_LIGHT): the light in the air laid over it reading its own pixel, with regard
	 * to depth and stretched (sky/air_over.frag, util/blit.frag, built with SCENE_LIGHT); null otherwise.
	 */
	private final GpuProgram airOverSceneProgram, blitSceneProgram;
	/** Whether the game is taking a panoramic screenshot, drawing the world six times over (setPanoramic): no frame of it takes the float scene. */
	private boolean panoramic;
	/**
	 * Whether this frame's solid pass drew into the float scene (sceneFloat), which its blended pass then goes on in; and
	 * the frame's colour with the float scene beside it as a framebuffer of the engine's (frameSceneTarget), with the
	 * game's colour texture and the float scene it was made over.
	 */
	private boolean sceneSolid;
	/**
	 * The view whose float scene was fitted to the game's frame this frame (SCENE_FLOAT), which what brings the picture up
	 * to the window's size may then take the picture from (finishedScene); null in a frame without.
	 */
	private View sceneFitted;
	/**
	 * Whether DLSS Ray Reconstruction is expected to bring this frame's world up (integration.Upscaling says so as the frame
	 * starts): its light is then kept for it ({@link #keepsLight}).
	 */
	private boolean reconstructionExpected;
	/**
	 * The view whose light was kept for DLSS Ray Reconstruction this frame, bloom's glow aside (RR plan step 3,
	 * docs/analysis/2026-12-03-dlss-ray-reconstruction.md): with the float scene holding light (SCENE_LIGHT), rays traced and
	 * ray reconstruction expected, bloom gathers and spreads its glow as ever but keeps it aside (GbufferTargets.glow) in
	 * place of adding it to the float scene, and the float scene is fitted to the game's frame without it, so that what the
	 * game draws over the frame after is taken back as ever; once the world is drawn the float scene is given as light
	 * ({@link #finishedScene}), what the game drew taken back into it, for ray reconstruction to read with its HDR flag
	 * before the glow and the fit, which are then laid on what it made at the window's size ({@link #finishLight}). The
	 * game's particles and hand go through it with the rest, as they went through DLSS (rr_guides.frag tells it of them as
	 * what the game drew). Null in a frame without.
	 */
	private View lightKept;
	private GpuFramebuffer frameSceneTarget;
	private long frameSceneColour;
	private GpuTexture frameSceneScene;
	/** Whether the engine draws the sky this frame (it does not in a dimension with a sky of its own, or under a blocked sky). */
	private boolean skyDrawn;
	/** The sky shaded only where it can be seen (review SH11; off unless -Daetheris.skyWhereSeen=true). */
	private final SkyCover skyCover;
	private final GpuVertexLayout layout;
	/**
	 * Whether the clouds' walk by cells reads the clouds' pattern of drifts at each cell from a texture made once (review
	 * SH10; sky/cloud_pattern.frag, sky/clouds.frag) in place of working it out at each cell, eight hashes. The pattern does
	 * not change with time and repeats every 256 cells, so a texture of 256 by 256 cells holds it whole, made by the same sum:
	 * the same clouds. The far clouds' smooth readings, the thickness of a cloud at a place, and the clouds' shadows are as
	 * they were. A texel read a cell walked in place of two noise readings; 256 KB, made the first time clouds are drawn.
	 * On by default; {@code -Daetheris.cloudPattern=false} works the pattern out at each cell as before. Read once.
	 */
	static final boolean CLOUD_PATTERN = Boolean.parseBoolean(System.getProperty("aetheris.cloudPattern", "true"));
	/**
	 * Whether the clouds' walk by cells passes through a square of 4 by 4 cells with no cloud without reading each cell's
	 * drifts (sky/cloud_squares.frag, sky/clouds.frag): the greatest of the pattern in each square is made once from the
	 * pattern's texture, and where even that is under the frame's threshold no cell of the square is cloud, as each cell's
	 * own test would find. The walk still goes cell by cell by the same sums, so it meets the next cloud at the same place
	 * and by the same face: the same clouds. 16 KB more, with CLOUD_PATTERN only. On by default;
	 * {@code -Daetheris.cloudSquares=false} reads every cell as before, for timing it both ways. Read once.
	 */
	static final boolean CLOUD_SQUARES = CLOUD_PATTERN && Boolean.parseBoolean(System.getProperty("aetheris.cloudSquares", "true"));
	/** The clouds' pass as it was, working out the pattern at each cell (when CLOUD_PATTERN is off; else null), and the passes that make the textures. */
	private final GpuProgram cloudsHashedProgram, cloudPatternProgram, cloudSquaresProgram;
	/** The clouds' pattern of drifts at each cell (CLOUD_PATTERN), and the framebuffer it is made in, once; null until then. */
	private GpuTexture cloudPattern;
	private GpuFramebuffer cloudPatternTarget;
	/** The greatest of the pattern in each square of cells (CLOUD_SQUARES), and the framebuffer it is made in, once; null until then. */
	private GpuTexture cloudSquares;
	private GpuFramebuffer cloudSquaresTarget;
	private final GpuSampler atlasSampler, lightmapSampler, layerSampler, shadowSampler;
	/** The frame's numbers (lib/terrain_frame.glsl's TerrainFrame), and the buffer they are sent in, bound to every pass. */
	private final FrameUniforms block;
	private final GpuBuffer uniforms;
	private GpuBuffer commands, draws, indices;
	private List<BufferBinding> drawStorage;
	private int capacity, indexedQuads;
	private ByteBuffer commandBytes, drawBytes;
	private final Matrix4f inverse = new Matrix4f();
	private final org.joml.Vector4f planeScratch = new org.joml.Vector4f();

	// GPU culling: the list of sections, what the culling shader writes, and the depth pyramid it tests against
	private final SectionTable table = new SectionTable(4096);
	private GpuBuffer tableBuffer, visibility, counts, culledCommands, countsReadback;
	/** How many slots and how many mesh buffers the culling buffers were made for, and how many commands each list has room for. */
	private int slotCapacity, blockCapacity, listCapacity;
	/** Noughts, never written to: as many as all the counts take, and as many as one pass's lists' counts, to empty them with. */
	private ByteBuffer countsZero, listZero;
	// What the culling passes are given, kept from frame to frame: the same buffers and textures until one is remade.
	private List<BufferBinding> cullBuffers, tableStorage;
	private final ArrayList<TextureBinding> pyramidList = new ArrayList<>(), atlasList = new ArrayList<>(), sourceList = new ArrayList<>();
	/** The texture bindings the passes are given, kept from frame to frame, and the one list each pass puts its textures in. */
	private final PassBindings bindings = new PassBindings();
	private com.comedymonkey.aetheris.gfx.api.GpuFence readbackFence;
	private int culledFirstPass, culledSecondPass;
	/** The most mesh buffers culling allows for; 64 of them is 4 GB of mesh. */
	private static final int MAX_BLOCKS = 64;
	/** Whether the meshes are in more buffers than that, as last said in the log. */
	private boolean tooManyBlocks;

	/** The G-buffer and the other textures of the frame's size: remade when the game's frame changes size or its depth texture is replaced. */
	private final GbufferTargets targets;
	// what the game and mods drew over the terrain, copied aside to be relit; and the game's own colour texture
	/** The frame's own colour with the blended terrain's glow beside it, for the blended pass; and the game's colour texture it was made over. */
	private GpuFramebuffer blendedTarget;
	private long blendedTargetColour;
	/**
	 * Whether the engine's still patterns of grain (far terrain's dissolve between levels of detail and at its end, where the
	 * relief's walk begins, where the light in the air's steps begin, the relight's turned spread) move from frame to frame
	 * with the jitter's phase while the world is shifted for a temporal filter, DLSS or the engine's own (review SH18;
	 * lib/pixel_number.glsl): the filter then makes of each its average, the dissolves cross-fades, the shafts and the relief
	 * without their grain. Nothing changes with no temporal filter on. Free. On by default (the owner's decision of
	 * 2026-12-02, to report anything strange: a flicker on far terrain's dissolve under DLSS is what to look for);
	 * {@code -Daetheris.movingGrains=false} keeps the grains still as before. Read once.
	 */
	static final boolean MOVING_GRAINS = Boolean.parseBoolean(System.getProperty("aetheris.movingGrains", "true"));
	/**
	 * Motion vectors (stage U2 of docs/architecture/13-upscaling-and-frame-generation.md): for every pixel, where its
	 * surface was on the screen last frame (upscale/motion.frag). Made at the frame's size once the world is drawn, while
	 * they are wanted; the texture is made when first wanted and let go of when no longer.
	 */
	private GpuTexture motion;
	private GpuFramebuffer motionTarget;
	private final GpuProgram motionProgram, motionViewProgram;
	/** The frame's own colour as a framebuffer of the engine's, for drawing the motion vectors' debug view over it. */
	private GpuFramebuffer frameTarget;
	private long frameTargetColour;
	/** The views the motion vectors are measured between, and how far this frame has gone with them. */
	private final MotionViews motionViews = new MotionViews();
	/**
	 * Each stored section's shape (TerrainStreamer.shapeOf): a section stored again with the same shape changes no shadow
	 * picture, which sections stored again for a change of light alone did, again and again (review LMP3).
	 */
	private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap shapes = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
	private final float[] skyTerms = new float[20];
	private float skyTermsSunX = Float.NaN, skyTermsSunY, skyTermsSunZ, skyTermsCover;
	/**
	 * Whether the blended pass (the game's water, glass, ice; terrain/forward.frag) and the relight of what the game and
	 * other mods draw over the terrain (creatures, block entities; foreign/light.frag) read the far shadow map as the
	 * lighting pass does (open item FR3): beyond the wide map, far mountains then shade near water and creatures as they
	 * shade the ground and far water beside them, where those took the sky light's stand-in. It matters only where the
	 * sun's light comes from shadow maps (with traced answers those passes take rays). A change of picture; at most four
	 * readings of the far map at such a pixel beyond the wide map, and one texture bound more to each pass. Off by default:
	 * {@code -Daetheris.farShadowsWaterEntities=true} turns it on. Read once.
	 */
	static final boolean FAR_SHADOWS_WATER_ENTITIES = Boolean.parseBoolean(System.getProperty("aetheris.farShadowsWaterEntities", "false"));

	/**
	 * A pass's defines, with those that make lib/lighting.glsl read the far shadow map at {@code unit} (the pass's
	 * SHADOW_FAR_MAP in TextureUnits: a unit it reads nothing else at) added when
	 * {@link #FAR_SHADOWS_WATER_ENTITIES} is on; as they are otherwise.
	 */
	static Map<String, String> withFarShadows(Map<String, String> defines, int unit) {
		if (!FAR_SHADOWS_WATER_ENTITIES)
			return defines;
		Map<String, String> more = new java.util.HashMap<>(defines);
		more.put("FAR_SHADOWS", "");
		more.put("FAR_SHADOW_UNIT", Integer.toString(unit));
		// and within the drawn maps too, as the lighting pass is built, when -Daetheris.farShadowsNear is on (open item FR2;
		// its switch is read again here, so that each change can be taken back without the other)
		if (Boolean.parseBoolean(System.getProperty("aetheris.farShadowsNear", "false")))
			more.put("FAR_SHADOWS_NEAR", Integer.toString(Math.max(1, Integer.getInteger("aetheris.farShadowsNearLift", 32))));
		return more;
	}

	private final FarTerrainRenderer far;
	/**
	 * How see-through far water is drawn (terrain/resolve.frag, farWater): the average opacity of the game's water texture
	 * as the resource packs give it (setWaterOpacity), which near water reads texel by texel. Until it is known, that of
	 * the mod's own water texture, whose alpha is 180 throughout. Far water used the constant 0.7 (left from review SH22).
	 * {@code -Daetheris.farWaterFromTexture=false} draws it with 0.7 again. Read once.
	 */
	private static final boolean WATER_OPACITY_FROM_TEXTURE = Boolean.parseBoolean(System.getProperty("aetheris.farWaterFromTexture", "true"));
	private float waterOpacity = 180f / 255f;

	/** Sets the water texture's average opacity, 0 to 1, for far water; a number outside that (not known yet) is passed over. */
	public void setWaterOpacity(float opacity) {
		if (opacity > 0 && opacity <= 1)
			waterOpacity = opacity;
	}

	/** Whether the far shadow map may be read this frame; and whether far terrain was answered by rays last frame (farTraced). */
	private boolean farShadowActive, farTracedLast;
	private final Matrix4f farShadowBuilding = new Matrix4f();
	/** Given to far terrain to call before it draws into the far shadow map: puts that picture's matrix in the frame's numbers. */
	private final java.util.function.Consumer<Matrix4fc> farShadowStep = building -> {
		farShadowBuilding.set(building);
		writeUniforms(this.lastView, 0);
	};

	// the block atlas's normal and specular maps: remade when the game rebuilds its atlas
	private GpuTexture normalAtlas, specularAtlas;
	/** The light each texture's glowing parts lend the rest of it (PbrAtlases.lent), and whether any lends any. */
	private GpuTexture lentAtlas;
	private boolean texturesLend;
	private long pbrVersion = -1;
	private int pbrNormals, pbrSpeculars, pbrTextures;
	/**
	 * Whether a quad whose texture lies wholly where the normal atlas, or the specular atlas, holds only its fill is drawn
	 * without reading that atlas, the fill put in instead (material.AtlasFill, marked in its record as it is meshed;
	 * terrain/gbuffer.frag, terrain/forward.frag, trace/seethrough.frag): the same numbers, without the reading. On by
	 * default; {@code -Daetheris.atlasFillRead=true} reads both atlases for every quad as before, for timing it both ways.
	 * Read once; told to the shaders by the build of the atlases bound, or by a build no mark can name.
	 */
	static final boolean ATLAS_FILL_UNREAD = !Boolean.parseBoolean(System.getProperty("aetheris.atlasFillRead", "false"));

	/** The build of the normal and specular atlases bound, as quads' marks name it (uSkyColor.w), or one no mark names. */
	private float atlasFillBuild() {
		long mask = (1L << AtlasFill.VERSION_BITS) - 1;
		return ATLAS_FILL_UNREAD && pbrVersion >= 0 ? pbrVersion & mask : mask + 1;
	}
	/** Whether a texture's specular map gives off light anywhere (PbrAtlases.anyGlow): see Bending. */
	private boolean specularGlows;
	/**
	 * Where on the screen the heat over lava and the portals may bend the picture this frame (terrain/resolve.frag's
	 * uBendHeat and uBendPortal), found once the G-buffer is drawn: see Bending, and findBending.
	 */
	private final Bending bending = new Bending();
	private int[] bendHeat = {1, 1, 0, 0}, bendPortal = {1, 1, 0, 0};

	private GpuTexture atlas, lightmap;
	private long atlasHandle = -1, lightmapHandle = -1;

	static final int CLEAR = 0, CULL_FIRST = 1, DRAW_FIRST = 2, PYRAMID = 3, CULL_SECOND = 4, DRAW_SECOND = 5, RESOLVE = 6, BLENDED = 7,
		SHADOW = 8, FOREIGN = 9, SKY = 10, CLOUDS = 11, SHAFTS = 12, FAR = 13, FAR_SHADOW = 14, FAR_UPLOAD = 15, HISTORY = 16, MOTION = 17, LAMP_SHADOWS = 18,
		STRUCTURES = 19, SUN_STEADY = 20, BOUNCE_GATHER = 21, STEADY_DISTANCE = 22;

	/** The sun's shadow maps. */
	private final SunShadowMaps shadows;
	/** The frame's rays, while there is a tracer: the tracer, what it is sent and what it answers. */
	private final FrameRays rays;
	/** What the rays ask of the renderer: the blended sections in view, drawn where they ask, and the game's textures. */
	private final FrameRays.Frame raysFrame = new FrameRays.Frame() {
		@Override
		public boolean gatherBlended(View view) {
			gatherTranslucent(view);
			return !items.isEmpty();
		}

		@Override
		public void drawBlendedUncounted(GpuFramebuffer target, GpuProgram program, List<TextureBinding> textures) {
			int sections = sectionsThisFrame, calls = callsThisFrame;
			submit(target, program, textures, DrawState.OPAQUE, true);
			sectionsThisFrame = sections;
			callsThisFrame = calls;
		}

		@Override
		public GpuTexture texture(long handle, boolean isAtlas) {
			return TerrainRenderer.this.texture(handle, isAtlas);
		}

		@Override
		public Matrix4fc steady(View view) {
			return TerrainRenderer.this.steady(view);
		}

		@Override
		public GpuTexture normalAtlas() {
			return normalAtlas;
		}

		@Override
		public GpuTexture specularAtlas() {
			return specularAtlas;
		}
	};

	private final StageTimings timings;
	/** Sable's sub-levels and Create's contraptions, drawn with the terrain in every pass (docs/phases/13-create-and-sub-levels.md). */
	private final MovingStructures structures;
	/** What another renderer draws into the G-buffer before it is lit (Flywheel, through the engine's backend); null for nothing. */
	private GbufferGuest gbufferGuest;
	/**
	 * Which of the guest's instanced parts are drawn: their entries sent, and those in view tested against this frame's
	 * depth pyramid (docs/phases/15-flywheel-parts-out-of-sight.md). Holds nothing on the GPU until the guest gives it some.
	 */
	private final PartOcclusion partOcclusion;

	private DebugLayer debugLayer = DebugLayer.NONE;

	/** The light sources the lighting pass is given, and their shadow pictures. */
	private final ChosenLights lights;
	/** The far lamps (docs/phases/16-far-lamps.md): every light within lampDistance that is not among those chosen. */
	private final FarLamps farLamps;
	/** What is done to the picture once the world is lit: the relight of what others drew, the picture kept for reflections, bloom. */
	private final PostChain post;
	/**
	 * The Nether's atmosphere (work list O4): the passes' Nether variants, drawn in their places in the Nether while the setting
	 * Nether Atmosphere is on, and what they are given. Nothing of it is built while the setting has never been on.
	 */
	private final NetherAtmosphere nether;
	/** The ripples on the water round the camera (batch 3 of the water's work: WaterRipples). */
	private final WaterRipples ripples;
	/** The foam where waterfalls land, drawn on the water (Waterfall Foam: WaterFoam). */
	private final WaterFoam foam;
	/**
	 * The End's atmosphere (work list O6): the passes' End variants, drawn in their places in the End while the setting End
	 * Atmosphere is on, and what they are given. Nothing of it is built while the setting has never been on.
	 */
	private final EndAtmosphere end;
	/** The look's grade undone by a table, where the float scene holds light (LookTable); one that binds nothing otherwise. */
	private final LookTable lookTable;
	/** While a light's shadow picture is culled for: the culling pass keeps what is inside this matrix's bounds. */
	private final Matrix4f cullMatrix = new Matrix4f();
	private boolean cullByMatrix;

	/**
	 * Automatic exposure's change to the exposure, as a multiple (integration.AutoExposure, docs/phases/13-automatic-exposure.md).
	 * 1 while it is off; a product with 1 is exactly the number it was, so the exposure is then exactly what the rule and
	 * the glare make it.
	 */
	private float exposureGain = 1;
	/** The exposure this frame's passes were given, for the exposure meter to take out again; NaN until the frame's first pass. */
	private float frameExposure = Float.NaN;
	private final List<Item> items = new ArrayList<>(), pool = new ArrayList<>();
	private final FrustumIntersection frustum = new FrustumIntersection();
	/** The camera of the view blended sections are being gathered for. */
	private double gatherX, gatherY, gatherZ;
	private final TerrainStreamer.MeshVisitor gatherVisitor = this::gather;
	private int sectionsDrawn, drawCalls;
	private long trianglesDrawn;
	private int sectionsThisFrame, callsThisFrame;
	private long trianglesThisFrame;

	/** The signs' text, laid out once and drawn from the engine's buffers (integration.SignTexts). */
	private final PreparedText preparedText;
	/** Run once the engine has relit what the game drew over the terrain, in the blended pass; null for nothing. */
	private Runnable afterRelight;
	/** The player's settings, as last given (apply). */
	private RendererSettings settings = RendererSettings.DEFAULTS;

	/** The signs' text, laid out once and drawn from the engine's buffers (integration.SignTexts). */
	public PreparedText preparedText() {
		return preparedText;
	}

	/**
	 * Sets what is run once the engine has relit what the game drew over the terrain (whether or not it relit anything this
	 * frame), and before it draws its water, glass and clouds: integration.SignTexts draws glowing text there. Null for
	 * nothing.
	 */
	public void setAfterRelight(Runnable run) {
		afterRelight = run;
	}

	/**
	 * Takes the settings for this frame, before its first pass. A record equal to the last changes nothing; otherwise the
	 * renderer reads the new one from now on, and does at once what a change of some of them asks for: a shadow map of
	 * another size is made again, far terrain is told what is wanted of it and whether it is in the rays' world, and the
	 * light sources' places in the shadow texture are given out again for another number of them.
	 */
	public void apply(RendererSettings next) {
		RendererSettings last = settings;
		if (next.equals(last))
			return;
		settings = next;
		// (the Nether's atmosphere: its passes built the first time the setting is on, and whether it is drawn)
		nether.apply(next);
		// (and the End's, likewise)
		end.apply(next);
		if (next.shadowSize() != last.shadowSize())
			shadows.close();
		// (the defaults ask of far terrain what it has from the start, so it need not be told them)
		if (!next.sameFar(last))
			far.want(next.farSource(), next.farOn(), next.farWorld(), next.farNearChunks(), next.farReach(), next.farDetail(), next.end());
		if (next.tracedFarTerrain() != last.tracedFarTerrain())
			far.setTracer(next.tracedFarTerrain() ? rays.tracer() : null);
		// Places are otherwise given out only when the lights are chosen again, which waits for a light to change or the
		// camera to move: until then lights went on reading pictures they were no longer to have, or had none.
		if (next.shadowedLights() != last.shadowedLights())
			lights.assignPlaces(next);
	}

	/** The settings the renderer is drawing with: the last given to {@link #apply}, or the defaults. */
	public RendererSettings settings() {
		return settings;
	}

	/** The Nether's atmosphere (work list O4), for what the client finds in the world for it (its heat volume's seeds). */
	/** The ripples on the water round the camera, which the client gives the water's heights and pokes (integration.terrain.WaterContact). */
	public WaterRipples waterRipples() {
		return ripples;
	}

	/** The foam where waterfalls land, which the client gives the water's heights and where foam is made (integration.terrain.WaterfallSpray). */
	public WaterFoam waterFoam() {
		return foam;
	}

	public NetherAtmosphere netherAtmosphere() {
		return nether;
	}

	/** The End's atmosphere (work list O6), for what the client gives it of the moment (the storm, the flashes, the fight). */
	public EndAtmosphere endAtmosphere() {
		return end;
	}

	public TerrainRenderer(GfxDevice device, TerrainStreamer terrain, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.terrain = terrain;
		this.targets = new GbufferTargets(device);
		this.shadows = new SunShadowMaps(device);
		this.lights = new ChosenLights(device, terrain);
		this.nether = new NetherAtmosphere(device, shaders);
		this.ripples = new WaterRipples(device, shaders);
		this.foam = new WaterFoam(device, shaders);
		this.end = new EndAtmosphere(device, shaders);
		this.forwardProgram = device.createProgram(ProgramDesc.graphics("terrain/forward", GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(Map.of())).source(),
			GlslPreprocessor.process("terrain/forward.frag", shaders, withLivingWater(forwardDefines())).source()));
		// (each pass that lights surfaces built again for the End with its atmosphere, the first time the setting is on:
		// EndAtmosphere; the water and glass of the blended pass with the rest, so they are lit as the ground is)
		String[] endLighting = EndAtmosphere.lightingParts();
		// (and for the Nether with its atmosphere, so that glass and water there have its darkness floor and netherrack's
		// glow as the ground has, not the game's own floor: the owner, 2026-12-04)
		String[] netherLighting = NetherAtmosphere.lightingParts();
		nether.register(forwardProgram, netherLighting, () -> device.createProgram(ProgramDesc.graphics("terrain/forward, Nether",
			GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(NetherAtmosphere.defines(Map.of()))).source(),
			GlslPreprocessor.process("terrain/forward.frag", shaders, NetherAtmosphere.defines(withLivingWater(forwardDefines()), netherLighting)).source())));
		end.register(forwardProgram, endLighting, () -> device.createProgram(ProgramDesc.graphics("terrain/forward, End",
			GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(EndAtmosphere.defines(Map.of()))).source(),
			GlslPreprocessor.process("terrain/forward.frag", shaders, EndAtmosphere.defines(withLivingWater(forwardDefines()), endLighting)).source())));
		this.gbufferProgram = device.createProgram(ProgramDesc.graphics("terrain/gbuffer",
			GlslPreprocessor.process("terrain/gbuffer.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/gbuffer.frag", shaders, gbufferDefines(Map.of())).source()));
		// the same, built without discard, for the quads no fragment of which is to be thrown away: the depth test can then
		// be made before the fragment shader runs (CulledLists)
		this.gbufferPlainProgram = device.createProgram(ProgramDesc.graphics("terrain/gbuffer, plain",
			GlslPreprocessor.process("terrain/gbuffer.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/gbuffer.frag", shaders,
				gbufferDefines(NORMAL_ROUGHNESS ? Map.of("NO_DISCARD", "") : Map.of("NO_DISCARD", "", "ROUGHNESS_AS_GIVEN", ""))).source()));
		// (the pass that lights the G-buffer is the one that reads the far shadow map: lib/lighting.glsl)
		this.resolveProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve", GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
			GlslPreprocessor.process("terrain/resolve.frag", shaders, resolveDefines()).source()));
		// (and in the Nether with its atmosphere, built the first time the setting is on: NetherAtmosphere)
		String[] resolveNether = NetherAtmosphere.resolveParts(device.profile());
		nether.register(resolveProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, Nether",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
			GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(resolveDefines(), resolveNether)).source())));
		// (and in the End with its atmosphere: EndAtmosphere)
		String[] resolveEnd = EndAtmosphere.resolveParts();
		end.register(resolveProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, End",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
			GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(resolveDefines(), resolveEnd)).source())));
		// (and the three again without the bending, for OpenGL 4.1: resolveStraightProgram)
		boolean straight = device.profile() == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
		if (straight) {
			this.resolveStraightProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve, nothing bent",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, withNothingBent(resolveDefines())).source()));
			nether.register(resolveStraightProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, nothing bent, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(withNothingBent(resolveDefines()), resolveNether)).source())));
			end.register(resolveStraightProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, nothing bent, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(withNothingBent(resolveDefines()), resolveEnd)).source())));
		} else {
			this.resolveStraightProgram = null;
		}
		if (straight) {
			this.resolveNoHeatProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve, no heat bent",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, withNoHeatBent(resolveDefines())).source()));
			nether.register(resolveNoHeatProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, no heat bent, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(withNoHeatBent(resolveDefines()), resolveNether)).source())));
			end.register(resolveNoHeatProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, no heat bent, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(withNoHeatBent(resolveDefines()), resolveEnd)).source())));
		} else {
			this.resolveNoHeatProgram = null;
		}
		this.skyProgram = device.createProgram(ProgramDesc.graphics("sky/sky", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("sky/sky.frag", shaders, skyDefines(Map.of())).source()));
		// (and the End's sky, in the End with its atmosphere, drawn whole: EndAtmosphere)
		String[] skyEnd = EndAtmosphere.skyParts();
		end.register(skyProgram, skyEnd, () -> device.createProgram(ProgramDesc.graphics("sky/sky, End",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source(),
			GlslPreprocessor.process("sky/sky.frag", shaders, EndAtmosphere.defines(skyDefines(Map.of()), skyEnd)).source())));
		this.cloudsProgram = device.createProgram(ProgramDesc.graphics("sky/clouds", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("sky/clouds.frag", shaders, cloudDefines()).source()));
		this.volumetricProgram = device.createProgram(ProgramDesc.graphics("sky/volumetric", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("sky/volumetric.frag", shaders, airDefines()).source()));
		this.blitProgram = program(shaders, "util/blit", "lib/fullscreen.vert", "util/blit.frag");
		this.airOverProgram = program(shaders, "sky/air over", "lib/fullscreen.vert", "sky/air_over.frag");
		this.cloudPatternProgram = CLOUD_PATTERN ? program(shaders, "sky/cloud pattern", "lib/fullscreen.vert", "sky/cloud_pattern.frag") : null;
		this.cloudSquaresProgram = CLOUD_SQUARES ? program(shaders, "sky/cloud squares", "lib/fullscreen.vert", "sky/cloud_squares.frag") : null;
		this.cloudsHashedProgram = CLOUD_PATTERN ? null : device.createProgram(ProgramDesc.graphics("sky/clouds, hashed",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(), GlslPreprocessor.process("sky/clouds.frag", shaders, Map.of("CLOUDS_HASHED", "")).source()));
		this.cullProgram = device.createProgram(ProgramDesc.compute("cull/sections",
			GlslPreprocessor.process("cull/sections.comp", shaders, CulledLists.defines()).source()));
		this.pyramidProgram = device.createProgram(ProgramDesc.compute("cull/pyramid",
			GlslPreprocessor.process("cull/pyramid.comp", shaders, Map.of()).source()));
		this.shadowProgram = device.createProgram(ProgramDesc.graphics("terrain/shadow",
			GlslPreprocessor.process("terrain/shadow.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/shadow.frag", shaders, Map.of()).source()));
		// the same, built without discard, for the quads with no holes (none has FLAG_CUTOUT, so the shader above throws
		// none of their fragments away): no atlas read, and the map's depth can be tested before it runs
		this.shadowPlainProgram = device.createProgram(ProgramDesc.graphics("terrain/shadow, plain",
			GlslPreprocessor.process("terrain/shadow.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/shadow.frag", shaders, Map.of("NO_DISCARD", "")).source()));
		if (SCENE_FLOAT) {
			// (each built as the one above it is, with SCENE_FLOAT added)
			String fullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source();
			// (and with SCENE_LIGHT too where the float scene holds light, but the light in the air at half size, which is
			// laid over the float scene by a pass of its own)
			this.forwardSceneProgram = device.createProgram(ProgramDesc.graphics("terrain/forward, float scene",
				GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(Map.of())).source(),
				GlslPreprocessor.process("terrain/forward.frag", shaders, forwardSceneDefines(withLivingWater(forwardDefines()), device.profile())).source()));
			this.resolveSceneProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, withScene(resolveDefines())).source()));
			nether.register(resolveSceneProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(withScene(resolveDefines()), resolveNether)).source())));
			nether.register(forwardSceneProgram, netherLighting, () -> device.createProgram(ProgramDesc.graphics("terrain/forward, float scene, Nether",
				GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(NetherAtmosphere.defines(Map.of()))).source(),
				GlslPreprocessor.process("terrain/forward.frag", shaders, NetherAtmosphere.defines(forwardSceneDefines(withLivingWater(forwardDefines()), device.profile()), netherLighting)).source())));
			end.register(forwardSceneProgram, endLighting, () -> device.createProgram(ProgramDesc.graphics("terrain/forward, float scene, End",
				GlslPreprocessor.process("terrain/forward.vert", shaders, withLivingWater(EndAtmosphere.defines(Map.of()))).source(),
				GlslPreprocessor.process("terrain/forward.frag", shaders, EndAtmosphere.defines(forwardSceneDefines(withLivingWater(forwardDefines()), device.profile()), endLighting)).source())));
			end.register(resolveSceneProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
				GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(withScene(resolveDefines()), resolveEnd)).source())));
			if (straight) {
				this.resolveSceneStraightProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, nothing bent",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, withNothingBent(withScene(resolveDefines()))).source()));
				nether.register(resolveSceneStraightProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, nothing bent, Nether",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(withNothingBent(withScene(resolveDefines())), resolveNether)).source())));
				end.register(resolveSceneStraightProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, nothing bent, End",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(withNothingBent(withScene(resolveDefines())), resolveEnd)).source())));
			} else {
				this.resolveSceneStraightProgram = null;
			}
			if (straight) {
				this.resolveSceneNoHeatProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, no heat bent",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, LIGHTING_TRIANGLE).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, withNoHeatBent(withScene(resolveDefines()))).source()));
				nether.register(resolveSceneNoHeatProgram, resolveNether, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, no heat bent, Nether",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, NetherAtmosphere.defines(withNoHeatBent(withScene(resolveDefines())), resolveNether)).source())));
				end.register(resolveSceneNoHeatProgram, resolveEnd, () -> device.createProgram(ProgramDesc.graphics("terrain/resolve, float scene, no heat bent, End",
					GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(LIGHTING_TRIANGLE)).source(),
					GlslPreprocessor.process("terrain/resolve.frag", shaders, EndAtmosphere.defines(withNoHeatBent(withScene(resolveDefines())), resolveEnd)).source())));
			} else {
				this.resolveSceneNoHeatProgram = null;
			}
			this.skySceneProgram = device.createProgram(ProgramDesc.graphics("sky/sky, float scene", fullscreen,
				GlslPreprocessor.process("sky/sky.frag", shaders, withScene(skyDefines(Map.of()))).source()));
			end.register(skySceneProgram, skyEnd, () -> device.createProgram(ProgramDesc.graphics("sky/sky, float scene, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("sky/sky.frag", shaders, EndAtmosphere.defines(withScene(skyDefines(Map.of())), skyEnd)).source())));
			this.cloudsSceneProgram = device.createProgram(ProgramDesc.graphics("sky/clouds, float scene", fullscreen,
				GlslPreprocessor.process("sky/clouds.frag", shaders, withScene(CLOUD_PATTERN ? cloudDefines() : Map.of("CLOUDS_HASHED", ""))).source()));
			this.volumetricSceneProgram = device.createProgram(ProgramDesc.graphics("sky/volumetric, float scene", fullscreen,
				GlslPreprocessor.process("sky/volumetric.frag", shaders, withSceneFloat(airDefines())).source()));
			this.fitProgram = device.createProgram(ProgramDesc.graphics("util/fit", fullscreen, GlslPreprocessor.process("util/fit.frag", shaders, withScene(Map.of())).source()));
			// (in the Nether with its atmosphere, with its grade, where the float scene holds light: NetherAtmosphere.GRADE)
			String[] gradeNether = SCENE_LIGHT ? NetherAtmosphere.gradeParts() : new String[0];
			nether.register(fitProgram, gradeNether, () -> device.createProgram(ProgramDesc.graphics("util/fit, Nether",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("util/fit.frag", shaders, NetherAtmosphere.defines(withScene(Map.of()), gradeNether)).source())));
			// (and the End's grade, laid on here in the End with its atmosphere, where the float scene holds light: EndAtmosphere)
			String[] fitEnd = SCENE_LIGHT ? EndAtmosphere.gradeParts() : new String[0];
			end.register(fitProgram, fitEnd, () -> device.createProgram(ProgramDesc.graphics("util/fit, End",
				GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source(),
				GlslPreprocessor.process("util/fit.frag", shaders, EndAtmosphere.defines(withScene(Map.of()), fitEnd)).source())));
		} else {
			this.forwardSceneProgram = this.resolveSceneProgram = this.skySceneProgram = this.cloudsSceneProgram = this.volumetricSceneProgram = this.fitProgram = null;
			this.resolveSceneStraightProgram = this.resolveSceneNoHeatProgram = null;
		}
		if (SCENE_LIGHT) {
			String fullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source();
			this.airOverSceneProgram = device.createProgram(ProgramDesc.graphics("sky/air over, float scene", fullscreen,
				GlslPreprocessor.process("sky/air_over.frag", shaders, withSceneLight(Map.of())).source()));
			this.blitSceneProgram = device.createProgram(ProgramDesc.graphics("util/blit, float scene", fullscreen,
				GlslPreprocessor.process("util/blit.frag", shaders, withSceneLight(Map.of())).source()));
		} else {
			this.airOverSceneProgram = this.blitSceneProgram = null;
		}
		// (the light in the air laid over by depth, built again for the Nether with its atmosphere, which lays nothing on lava)
		String[] airOverNether = NetherAtmosphere.airOverParts();
		String netherFullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, NetherAtmosphere.defines(Map.of())).source();
		nether.register(airOverProgram, airOverNether, () -> device.createProgram(ProgramDesc.graphics("sky/air over, Nether", netherFullscreen,
			GlslPreprocessor.process("sky/air_over.frag", shaders, NetherAtmosphere.defines(Map.of(), airOverNether)).source())));
		nether.register(airOverSceneProgram, airOverNether, () -> device.createProgram(ProgramDesc.graphics("sky/air over, float scene, Nether", netherFullscreen,
			GlslPreprocessor.process("sky/air_over.frag", shaders, NetherAtmosphere.defines(withSceneLight(Map.of()), airOverNether)).source())));
		// (and for the End with its atmosphere, which lays nothing on the End portal or gateway near by)
		String[] airOverEnd = EndAtmosphere.airOverParts();
		String endFullscreen = GlslPreprocessor.process("lib/fullscreen.vert", shaders, EndAtmosphere.defines(Map.of())).source();
		end.register(airOverProgram, airOverEnd, () -> device.createProgram(ProgramDesc.graphics("sky/air over, End", endFullscreen,
			GlslPreprocessor.process("sky/air_over.frag", shaders, EndAtmosphere.defines(Map.of(), airOverEnd)).source())));
		end.register(airOverSceneProgram, airOverEnd, () -> device.createProgram(ProgramDesc.graphics("sky/air over, float scene, End", endFullscreen,
			GlslPreprocessor.process("sky/air_over.frag", shaders, EndAtmosphere.defines(withSceneLight(Map.of()), airOverEnd)).source())));
		this.motionProgram = program(shaders, "upscale/motion", "lib/fullscreen.vert", "upscale/motion.frag");
		this.preparedText = new PreparedText(device, shaders);
		this.motionViewProgram = program(shaders, "upscale/motion view", "lib/fullscreen.vert", "upscale/motion_view.frag");
		terrain.setOpaqueListener(new TerrainStreamer.OpaqueListener() {
			@Override
			public void stored(long section, GeometryArena.Range range, int vertices, long shape) {
				// (a section stored again without having been released is one chunk section still, not two)
				if (table.slotOf(section) < 0)
					far.nearChunk(SectionKey.x(section), SectionKey.z(section), 1);
				table.put(section, range.block(), (int) (range.offset() / TerrainVertex.BYTES), vertices / 4 * 6, terrain.opaquePlainVertices(section) / 4,
					terrain.opaqueGroupEnds(section));
				writeSlots(section, range);
				if (listedOnCpu)
					listedRegions.put(section, table.slotOf(section));
				// (stored again with the same shape, only its light changed: the shadow pictures it is in are still right)
				boolean known = shapes.containsKey(section);
				if (shapes.put(section, shape) != shape || !known)
					solidChanged(section);
				reserveIndices(vertices / 4);
				if (rays.tracer() != null)
					tellTracer(rays.tracer(), section, range, vertices);
			}

			@Override
			public void released(long section) {
				if (table.slotOf(section) >= 0)
					far.nearChunk(SectionKey.x(section), SectionKey.z(section), -1);
				table.remove(section);
				listedRegions.remove(section);
				shapes.remove(section);
				solidChanged(section);
				if (rays.tracer() != null)
					rays.tracer().sectionReleased(section);
			}

			@Override
			public void storedBlendedOnly(long section) {
				if (rays.tracer() != null)
					rays.tracer().sectionStored(section, null, 0, 0, 0, terrain.blendedQuads(section), terrain.blendedVertices(section));
			}

			@Override
			public void releasedBlendedOnly(long section) {
				if (rays.tracer() != null)
					rays.tracer().sectionReleased(section);
			}
		});
		// the attributes of TerrainVertex, at the locations lib/terrain_vertex.glsl declares (each quad's record is read by the
		// shaders from a buffer of its own: TerrainVertex.RECORDS_BINDING)
		this.layout = device.createVertexLayout(new VertexLayoutDesc("terrain vertex", TerrainVertex.BYTES, List.of(
			new Attribute(0, 3, ComponentType.U16, Conversion.INTEGER, 0),
			new Attribute(1, 1, ComponentType.U16, Conversion.INTEGER, 6),
			new Attribute(2, 2, ComponentType.U16, Conversion.NORMALIZED, 8),
			new Attribute(3, 4, ComponentType.U8, Conversion.NORMALIZED, 12),
			new Attribute(4, 2, ComponentType.U8, Conversion.INTEGER, 16),
			new Attribute(5, 1, ComponentType.U8, Conversion.NORMALIZED, 18),
			new Attribute(6, 1, ComponentType.U8, Conversion.INTEGER, 19))));
		this.structures = new MovingStructures(device, layout, shaders);
		this.partOcclusion = new PartOcclusion(device, shaders);
		this.atlasSampler = device.createSampler(new SamplerDesc("terrain atlas", false, SamplerDesc.Mips.NEAREST_BLENDED));
		this.lightmapSampler = device.createSampler(new SamplerDesc("lightmap", true, SamplerDesc.Mips.NONE));
		this.layerSampler = device.createSampler(new SamplerDesc("g-buffer layer", false, SamplerDesc.Mips.NONE));
		this.shadowSampler = device.createSampler(new SamplerDesc("shadow map", true, SamplerDesc.Mips.NONE, true));
		this.block = new FrameUniforms(device);
		this.uniforms = block.buffer;
		this.lookTable = LookTable.make(device, shaders, uniforms);
		this.skyCover = new SkyCover(device, shaders, lookTable);
		this.farLamps = new FarLamps(device);
		this.timings = new StageTimings(device, "clear", "cull 1", "draw 1", "pyramid", "cull 2", "draw 2", "resolve", "blended", "shadow", "foreign", "sky", "clouds", "shafts", "far", "far shadow", "far upload", "history", "motion",
			"lamp shadows", "structures", "sun steady", "bounce gather", "steady distance");
		this.far = new FarTerrainRenderer(device, shaders);
		this.listedOnCpu = device.profile() == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
		this.rays = new FrameRays(device, shaders, targets, block, lights, shadows, structures, timings, atlasSampler, layerSampler, lightmapSampler, raysFrame);
		this.post = new PostChain(device, shaders, targets, bindings, block, lights, rays, shadows, farLamps, timings, layerSampler, lightmapSampler, shadowSampler,
			raysFrame, lookTable, nether, end);
		reserve(4096);
		reserveIndices(16384);
	}

	/** The clouds' pass's defines with the pattern read from its texture (CLOUD_PATTERN): with CLOUD_SQUARES as that switch is. */
	static Map<String, String> cloudDefines() {
		return CLOUD_SQUARES ? Map.of("CLOUD_SQUARES", "") : Map.of();
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process(vertex, shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/**
	 * A section's solid geometry has come, gone or changed: the shadow pictures it can be seen in are out of date, and
	 * only those. (One number for the whole world used to go up here, and every picture was drawn again for it: both of
	 * the sun's maps and each light's six, in every frame in which a section arrived at the edge of the loaded world,
	 * hundreds of blocks outside all of them.)
	 */
	private void solidChanged(long section) {
		// a section's geometry may reach a little outside it, and a block more is allowed for rounding
		double lowX = SectionKey.x(section) * 16.0 + TerrainVertex.POSITION_MIN - 1, lowY = SectionKey.y(section) * 16.0 + TerrainVertex.POSITION_MIN - 1,
			lowZ = SectionKey.z(section) * 16.0 + TerrainVertex.POSITION_MIN - 1;
		double size = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN + 2;
		solidChangedBox(lowX, lowY, lowZ, lowX + size, lowY + size, lowZ + size);
	}

	/**
	 * Solid geometry within a box of the world has come, gone, changed or moved (a section, or a moving structure that
	 * was there or has come there): the shadow pictures the box can be seen in are out of date, and only those.
	 */
	private void solidChangedBox(double lowX, double lowY, double lowZ, double highX, double highY, double highZ) {
		double sizeX = highX - lowX, sizeY = highY - lowY, sizeZ = highZ - lowZ;
		float half = (float) (Math.max(sizeX, Math.max(sizeY, sizeZ)) / 2);
		shadows.solidChanged(lowX + sizeX / 2, lowY + sizeY / 2, lowZ + sizeZ / 2, half);
		lights.solidChanged(lowX, lowY, lowZ, sizeX, sizeY, sizeZ);
	}

	/** The binding of a texture to a unit for one user of bindings (FOR_...), the same object as last time when nothing differs. */
	private TextureBinding bound(int user, int unit, GpuTexture texture, GpuSampler sampler) {
		return bindings.bound(user, unit, texture, sampler);
	}

	/** The list a pass's textures are put in: one list, emptied here, so a pass must have drawn with it before the next asks. */
	private ArrayList<TextureBinding> textures() {
		return bindings.textures();
	}

	/** The game is about to draw a frame's world: the counts for the overlay start again. */
	public void beginFrame() {
		structures.beginFrame();
		sectionsDrawn = sectionsThisFrame;
		drawCalls = callsThisFrame;
		trianglesDrawn = trianglesThisFrame;
		shadows.frameEnded();
		lights.frameEnded();
		post.frameBegun();
		sectionsThisFrame = callsThisFrame = 0;
		trianglesThisFrame = 0;
		timings.endFrame();
	}

	/** How long each stage of the terrain pass takes. */
	public StageTimings timings() {
		return timings;
	}

	public DebugLayer debugLayer() {
		return debugLayer;
	}

	/**
	 * Whether a layer of the G-buffer is shown in place of the finished picture, which switches off what would be drawn
	 * over it. The motion vectors' view is not such a layer: it is drawn over the finished picture.
	 */
	private boolean layerShown() {
		return debugLayer != DebugLayer.NONE && debugLayer != DebugLayer.MOTION;
	}

	/**
	 * A frame of the game starts (once for each frame, however many times the world is drawn in it). The first solid
	 * pass after this is the frame's main view, from which the motion vectors are measured.
	 */
	public void frameStarted() {
		motionViews.frameStarted();
		frameExposure = Float.NaN;
		sceneFitted = null;
		lightKept = null;
		lookTable.frameStarted();
	}

	/**
	 * This frame's motion vectors, or null when none were made this frame: RGBA16F at the frame's size; red and green
	 * how far the pixel's surface was from where it is now, as a share of the frame's width and height (last frame's
	 * place minus this frame's, neither with its jitter), blue 1 where the engine drew the surface itself or there is
	 * only sky and 0 where the game or another mod drew it (the camera's motion only), alpha 1 where the surface was on
	 * the screen last frame.
	 */
	public GpuTexture motionVectors() {
		return motionViews.valid() ? motion : null;
	}

	/**
	 * This frame's main view without its jitter, the last frame's, and how far the camera moved from the one to the other:
	 * the two views the motion vectors are measured between, for frame generation to be told the same
	 * (integration.FrameGenerating). Read only.
	 *
	 * @param moved filled with this frame's camera place less the last frame's
	 * @return false, filling nothing, when this frame's main view has not been drawn yet or the last frame had none
	 */
	public boolean frameViews(Matrix4f current, Matrix4f previous, double[] moved) {
		return motionViews.frameViews(current, previous, moved);
	}

	/**
	 * This frame's main view, the one the motion vectors are measured for (the first solid pass's), for motion blur
	 * (blur.MotionBlur), which measures its own streaks from it; null before it is drawn in this frame.
	 */
	public View mainView() {
		return motionViews.mainView();
	}

	/**
	 * Takes this frame's main view for the motion vectors, at the first solid pass of the frame: last frame's view
	 * without its jitter becomes the one measured against, and this frame's is kept for the next.
	 */
	private void takeMotionView(View view) {
		if (!motionViews.taken())
			motionViews.take(view, steady(view));
	}

	/**
	 * The game has drawn the world (everything but the hand and the interface): makes this frame's motion vectors if
	 * they are wanted, from the frame's depth, and draws their debug view over the picture if it is chosen. Once a frame,
	 * for the frame's main view.
	 */
	public void levelDrawn() {
		boolean wanted = settings.motionVectors() || debugLayer == DebugLayer.MOTION;
		if (!wanted) {
			closeMotion();
			return;
		}
		View view = motionViews.mainView();
		if (motionViews.made() || view == null || !targets.fits(view))
			return;
		motionViews.making();
		if (motion == null) {
			motion = targets.layer("motion vectors", TextureFormat.RGBA16F);
			motionTarget = device.createFramebuffer(new FramebufferDesc("motion vectors", List.of(motion), null));
		}
		GfxDevice.StateScope scope = device.preserveState();
		try {
			writeUniforms(view, 0);
			timings.begin(MOTION);
			device.pushDebugGroup("motion vectors");
			List<TextureBinding> read = textures();
			read.add(bound(PassBindings.FOR_MOTION, TextureUnits.Motion.DEPTH, targets.sharedDepth, layerSampler));
			read.add(bound(PassBindings.FOR_MOTION, TextureUnits.Motion.TERRAIN_DEPTH, targets.depthCopy, layerSampler));
			read.add(bound(PassBindings.FOR_MOTION, TextureUnits.Motion.ALBEDO, targets.albedo, layerSampler));
			device.drawFullscreen(motionProgram, motionTarget, read, uniforms);
			device.popDebugGroup();
			timings.end(MOTION);
			motionViews.madeWhole();
			if (debugLayer == DebugLayer.MOTION) {
				List<TextureBinding> shown = textures();
				shown.add(bound(PassBindings.FOR_MOTION, TextureUnits.MotionView.MOTION, motion, layerSampler));
				device.drawFullscreen(motionViewProgram, frameColourTarget(view), shown, uniforms);
			}
		} finally {
			scope.close();
		}
	}

	/** The GPU time the motion vectors' pass takes, smoothed, in milliseconds (while the stages are being timed). */
	public double motionGpuMillis() {
		return timings.gpuMillis(MOTION);
	}

	private void closeMotion() {
		motionViews.lost();
		if (motion == null)
			return;
		motionTarget.close();
		motion.close();
		motion = null;
	}

	public void setDebugLayer(DebugLayer layer) {
		debugLayer = layer;
	}

	/** Says, before each pass, whether the game is taking a panoramic screenshot (no frame of which takes the float scene). */
	public void setPanoramic(boolean panoramic) {
		this.panoramic = panoramic;
	}

	/**
	 * Whether this pass of the frame draws into the float scene (SCENE_FLOAT): with the switch on, the engine's lighting on,
	 * no layer of the G-buffer shown, the targets made for this view, and for the frame's main view, the one its first
	 * solid pass drew (by the game's frame it draws into: another view of the world drawn in the frame, such as Veil's
	 * perspective renderer, draws into a depth and a colour of its own), and not while a panoramic screenshot is taken.
	 */
	private boolean sceneFloat(View view) {
		View main = motionViews.mainView();
		return SCENE_FLOAT && settings.engineLighting() && !layerShown() && !panoramic && main != null && view.depthHandle() == main.depthHandle()
			&& view.colorHandle() == main.colorHandle() && targets.fits(view);
	}

	public boolean engineLighting() {
		return settings.engineLighting();
	}

	/** @param gain automatic exposure's change to the exposure, as a multiple; 1 for none */
	public void setExposureGain(float gain) {
		exposureGain = gain;
	}

	/** The exposure this frame's passes were drawn with; NaN when none of the engine's passes has run this frame. */
	public float frameExposure() {
		return frameExposure;
	}

	/** For the tests: the far lamps' grid built at once on the render thread, not on a thread of its own. */
	void setFarLampsExecutor(java.util.concurrent.Executor executor) {
		farLamps.setExecutor(executor);
	}

	/** The far lamps, for the tests. */
	FarLamps farLamps() {
		return farLamps;
	}

	/** For the dev remote's report: how many of the light sources are far lamps, and the far lamps' grid. */
	public String describeFarLamps() {
		return farLamps.describe();
	}

	/** How many of a light's six shadow pictures were drawn in the last finished frame. */
	public int lightShadowRedraws() {
		return lights.redraws();
	}

	/**
	 * Creatures that give light (a glow squid), as light sources: {@link AddedLights#NUMBERS} numbers each, as
	 * {@link AddedLights} writes them, chosen among with all the other lights. Null for none. Told only when they are to
	 * change: the lights are chosen again each time.
	 */
	public void setCreatureLights(double[] lights) {
		this.lights.setCreatureLights(lights);
	}

	/**
	 * The things the relighting of what others drew (foreign/light.frag) is to treat apart this frame, nearest the camera
	 * first: {@link #ENTITY_BOX_NUMBERS} numbers each, the lowest corner of its box in the world (x, y, z), what it is
	 * (lib/terrain_frame.glsl's ENTITY_BOX_*, added together), the highest corner, and the game's light levels it is drawn in
	 * (block light times 16, sky light added). At most {@link #MOST_ENTITY_BOXES} are kept. Render thread only; given each
	 * frame (integration.EntityLightBoxes), and kept until given again.
	 */
	public void setEntityBoxes(double[] boxes, int count) {
		entityBoxCount = Math.max(0, Math.min(count, MOST_ENTITY_BOXES));
		System.arraycopy(boxes, 0, entityBoxes, 0, entityBoxCount * ENTITY_BOX_NUMBERS);
	}

	/** Puts the boxes given last (setEntityBoxes) in the frame's block, relative to the camera (uEntityBoxCount, uEntityBoxes). */
	private void putEntityBoxes(ByteBuffer u, View view) {
		u.putFloat(FrameUniforms.ENTITY_BOX_COUNT, entityBoxCount);
		for (int i = 0; i < entityBoxCount; i++) {
			int at = i * ENTITY_BOX_NUMBERS, low = FrameUniforms.ENTITY_BOXES + i * 32, high = low + 16;
			u.putFloat(low, (float) (entityBoxes[at] - view.cameraX())).putFloat(low + 4, (float) (entityBoxes[at + 1] - view.cameraY()))
				.putFloat(low + 8, (float) (entityBoxes[at + 2] - view.cameraZ())).putFloat(low + 12, (float) entityBoxes[at + 3]);
			u.putFloat(high, (float) (entityBoxes[at + 4] - view.cameraX())).putFloat(high + 4, (float) (entityBoxes[at + 5] - view.cameraY()))
				.putFloat(high + 8, (float) (entityBoxes[at + 6] - view.cameraZ())).putFloat(high + 12, (float) entityBoxes[at + 7]);
		}
	}

	/**
	 * Light sources that are not blocks of the terrain, from outside the engine: seven numbers each, where the light is in
	 * the world (x, y, z), how far it reaches in blocks, and its colour relative to plain torchlight (red, green, blue).
	 * They are chosen among with the terrain's own. Null or empty for none.
	 */
	public void setExtraLights(double[] lights) {
		this.lights.setExtraLights(lights);
	}

	/**
	 * Light sources from outside the engine that the game's light levels know nothing of (another mod's dynamic lights):
	 * {@link AddedLights#NUMBERS} numbers each, as {@link AddedLights} writes them. Their light is added to what a surface
	 * receives, where the terrain's own lights only give the game's light a direction. They are chosen among with the
	 * terrain's own and the other lights from outside, nearest first. The array is kept as it is, not copied; null or
	 * empty for none.
	 */
	public void setAddedLights(double[] lights) {
		this.lights.setAddedLights(lights);
	}

	/**
	 * Whether one of the lights given to {@link #setAddedLights}, by its place in that list, is among those the lighting
	 * pass was given at the last choosing (it may not be: too far off, or crowded out by nearer lights, or light sources
	 * switched off).
	 */
	public boolean addedLightInUse(int index) {
		// (among the 63, or lit as a far lamp: docs/phases/16-far-lamps.md)
		return lights.addedInUse(index) || farLamps.addedInUse(index);
	}

	/**
	 * Whether what the game and other mods drew over the terrain this frame (entities, block entities and the like, not
	 * the hand) has been relit by the engine, with the light sources it was given among the light.
	 */
	public boolean foreignRelit() {
		return post.foreignRelit();
	}

	/** How many light sources the lighting pass was given in the last frame. */
	public int lightsInUse() {
		return lights.lightCount;
	}

	/** How many times a shadow map was drawn in the last finished frame: 0 when neither had changed, 2 at most. */
	public int shadowRedraws() {
		return shadows.redraws();
	}

	/**
	 * Draws the terrain's depth as the sun sees it, into each shadow map whose picture is out of date (SunShadowMaps). The
	 * culling shader chooses the sections, by the map's own bounds.
	 *
	 * @param onlyRead with rays: only the maps something will still read this frame (drawnMapRead). A map left out keeps
	 *                 its old picture and stays out of date, and is drawn the first frame something reads it again.
	 */
	private void drawShadowMaps(View view, List<BufferBinding> cullBuffers, List<TextureBinding> pyramidTexture, List<TextureBinding> atlasTexture,
		int groups, boolean onlyRead) {
		timings.begin(SHADOW);
		shadows.draw(view, settings, onlyRead ? this::drawnMapRead : any -> true, (i, target, matrix) -> {
			writeUniforms(view, 2 + i, i);
			if (listedOnCpu) {
				// (OpenGL 4.1: the sections within the map's bounds are listed here, as the solid pass's are)
				device.clearDepth(target, 1);
				drawListed(view, matrix, target, shadowPlainProgram, shadowProgram, atlasTexture);
			} else {
				device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
				device.clearDepth(target, 1);
				drawCulled(2 + i, target, shadowPlainProgram, shadowProgram, atlasTexture);
			}
			structures.drawShadow(target, atlasTexture, uniforms, matrix, view.cameraX(), view.cameraY(), view.cameraZ());
		});
		timings.end(SHADOW);
	}

	/**
	 * Draws the light sources' shadow pictures that are out of date (ChosenLights.drawShadows): for each face, the culling
	 * shader chooses the sections by the face's own bounds, and the terrain and the moving structures are drawn depth only.
	 * After the terrain's culling passes, which leave the depth pyramid and the atlases in pyramidList and atlasList.
	 */
	private void drawLampShadows(View view, int groups) {
		List<TextureBinding> pyramidTexture = pyramidList, atlasTexture = atlasList;
		timings.begin(SHADOW);
		lights.drawShadows(view, settings, (target, x, y, size, face) -> {
			cullMatrix.set(face);
			cullByMatrix = true;
			writeUniforms(view, LIGHT_LIST, -1);
			cullByMatrix = false;
			if (listedOnCpu) {
				// (OpenGL 4.1: the sections within the face's bounds are listed here)
				device.setRegion(target, x, y, size, size);
				device.clearDepth(target, 1);
				drawListed(view, face, target, shadowPlainProgram, shadowProgram, atlasTexture);
			} else {
				device.writeBuffer(counts, (long) CulledLists.countAt(LIGHT_LIST, 0, 0, 0, blockCapacity) * Integer.BYTES, listZero);
				device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
				device.setRegion(target, x, y, size, size);
				device.clearDepth(target, 1);
				drawCulled(LIGHT_LIST, target, shadowPlainProgram, shadowProgram, atlasTexture);
			}
			structures.drawShadow(target, atlasTexture, uniforms, face, view.cameraX(), view.cameraY(), view.cameraZ());
		});
		timings.end(SHADOW);
	}

	/** Whether anything will read drawn shadow map {@code i} this frame, once the frame's rays have been asked for (SunShadowMaps.drawnMapRead). */
	private boolean drawnMapRead(int i) {
		return SunShadowMaps.drawnMapRead(rays.answered(), far.drawing(), farTraced(),
			() -> SunShadowMaps.reachesBeyond(shadows.matrix(i), far.coverBlocks() - SunShadowMaps.DRAWN_MAP_MARGIN));
	}

	/**
	 * Whether far terrain was in this frame's rays (docs/phases/14-far-terrain-in-the-ray-scene.md): there are traced
	 * answers, far terrain is given to the tracer and is drawn. terrain/resolve.frag then takes the traced answer for far
	 * terrain's pixels too (uEntityShadow.x), and reads neither the drawn sun's maps nor far terrain's own.
	 */
	private boolean farTraced() {
		return rays.tracedLight() != null && far.inRays() && far.drawing();
	}

	/**
	 * Takes the block atlas's normal and specular maps, if they are newer than the ones in use. Called each frame; does
	 * nothing unless the game has rebuilt its atlas.
	 */
	public void setPbrAtlases(PbrAtlases atlases) {
		if (atlases.version() == pbrVersion)
			return;
		pbrVersion = atlases.version();
		pbrTextures = atlases.textures();
		pbrNormals = atlases.normals();
		pbrSpeculars = atlases.speculars();
		specularGlows = atlases.anyGlow();
		closePbrAtlases();
		normalAtlas = upload("normal atlas", atlases.normal());
		specularAtlas = upload("specular atlas", atlases.specular());
		lentAtlas = upload("lent light atlas", atlases.lent());
		texturesLend = atlases.anyLent();
		// The block atlas was stitched again (a resource reload, a change of packs). The game keeps its texture's name and
		// gives it new storage, so neither the handle nor the size read when it was imported says so: it is imported again,
		// and the tracer's copy of it taken again at the next trace, or rays would test cutout quads against the old layout
		// at the new meshes' places (review TR2).
		atlasHandle = -1;
		rays.atlasRemade();
	}

	private GpuTexture upload(String name, AtlasImage image) {
		GpuTexture texture = device.createTexture(new TextureDesc(name, image.width(), image.height(), TextureFormat.RGBA8, image.levelCount(),
			MemoryCategory.TEXTURE));
		for (int level = 0; level < image.levelCount(); level++)
			device.writeTexture(texture, level, image.level(level));
		return texture;
	}

	private void closePbrAtlases() {
		if (normalAtlas != null) {
			normalAtlas.close();
			specularAtlas.close();
			lentAtlas.close();
			normalAtlas = null;
		}
	}

	/** How many of the atlas's textures have a normal map and a specular map, as "n normal, s specular of t". */
	public String pbrCoverage() {
		return pbrNormals + " normal and " + pbrSpeculars + " specular maps for " + pbrTextures + " textures";
	}

	/** Draws one pass of every section in view. */
	public void draw(Pass pass, View view) {
		if (normalAtlas == null)
			setPbrAtlases(PbrAtlases.none());
		// one save and restore of graphics state for the whole pass, not one for each of its many calls
		GfxDevice.StateScope scope = device.preserveState();
		try {
			// the blended pass comes after the solid one in the same frame, and reads the shadow maps that one drew
			// (a moving structure that has moved makes the pictures it was in, and those it is in now, out of date)
			if (pass == Pass.OPAQUE) {
				com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.SUN_MAPS_BOOKS);
				structures.takeMovedBoxes(this::solidChangedBox);
				shadows.update(view, settings);
				com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.SUN_MAPS_BOOKS);
			}
			if (pass == Pass.OPAQUE) {
				lastView = view;
				// (a new frame: the blended sections are gathered afresh for it)
				blendedGathered = false;
				post.frameBegun();
				rays.frameBegun();
				takeMotionView(view);
				com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.CHOOSING_LIGHTS);
				lights.choose(view, settings, rays.usable());
				com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.CHOOSING_LIGHTS);
				// every other light within the setting's distance, as a far lamp (docs/phases/16-far-lamps.md)
				boolean farLampsWanted = settings.lightSources() && settings.engineLighting() && settings.lampDistance() > ChosenLights.LIGHT_RANGE && !Boolean.getBoolean("aetheris.farLampsOff");
				com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS);
				lights.tellFarLamps(farLamps, farLampsWanted, settings.lampDistance(), view);
				com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.FAR_LAMPS);
			}
			// (the solid pass sends the frame's numbers itself, once it knows how many sections and buffers there are)
			if (pass == Pass.OPAQUE) {
				drawOpaque(view);
			} else {
				writeUniforms(view, 0);
				drawTranslucent(view);
			}
		} finally {
			scope.close();
		}
	}

	private void drawOpaque(View view) {
		ensureGbuffer(view);
		// Colour to "nothing here", and the depth layer to "nothing here" too (1, the far end of the view). The other
		// layers are read only where colour says the engine's terrain is, and every such pixel was written this frame, so
		// they need no clearing. Depth did not either, while everything that read it asked colour first; but reflections
		// ask at every step of every mirroring pixel, and asking depth alone halves what each step reads.
		timings.begin(CLEAR);
		device.clearColor(targets.gbuffer, 0, 0, 0, 0, 0);
		device.clearColor(targets.gbuffer, 4, 1, 0, 0, 0);
		timings.end(CLEAR);

		// far terrain's housekeeping: meshes the workers have finished go to the GPU, within the frame's allowance
		timings.begin(FAR_UPLOAD);
		far.frame(view.cameraX(), view.cameraY(), view.cameraZ());
		timings.end(FAR_UPLOAD);

		boolean sections = table.slotCount() > 0 && table.blockCount() <= MAX_BLOCKS;
		if (table.blockCount() > MAX_BLOCKS != tooManyBlocks) {
			// (no solid terrain is drawn beyond the limit: said once each way, where it was said nowhere)
			tooManyBlocks = !tooManyBlocks;
			if (tooManyBlocks)
				org.slf4j.LoggerFactory.getLogger("Aetheris").warn("The terrain's meshes fill {} buffers, more than culling allows for ({}, {} GB): solid terrain is not drawn until they fit",
					table.blockCount(), MAX_BLOCKS, MAX_BLOCKS / 16);
			else
				org.slf4j.LoggerFactory.getLogger("Aetheris").info("The terrain's meshes fit culling's buffers again ({} of {}): solid terrain is drawn", table.blockCount(), MAX_BLOCKS);
		}
		// With a tracer the sun's drawn maps wait until the frame's rays have been asked for, and are drawn then only where
		// something will still read them (drawnMapRead); without one they are drawn where and when they always were.
		boolean mapsAfterRays = rays.usable();
		// With a tracer that lets OpenGL take the rays back some way after handing them over (review VK5), the lamps'
		// shadow pictures and the sun's drawn maps are drawn between the two, while Vulkan traces; otherwise in their old
		// places (see below, where the rays are handed over).
		boolean whileTracing = rays.answersLater();
		if (sections) {
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.CULL_BUFFERS);
			ensureCullBuffers();
			readCounts();
			device.writeBuffer(counts, 0, countsZero);
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.CULL_BUFFERS);
		} else {
			// nothing will be drawn into a shadow map this frame, so none may be read
			shadows.deactivate();
		}
		// The frame's numbers, sent whole here and once more before the lighting pass, by when the shadow pictures drawn in
		// between have changed some. A whole sending was made before every culling pass and every level of the pyramid as
		// well, eighteen a frame, most of them differing from the one before in the pass's number alone: that number is now
		// sent by itself (writePass).
		writeUniforms(view, 0);
		if (sections) {
			pyramidList.clear();
			pyramidList.add(bound(PassBindings.FOR_CULL, TextureUnits.Cull.PYRAMID_DEPTH, targets.pyramid, layerSampler));
			atlasList.clear();
			atlasList.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.ATLAS, texture(view.atlasHandle(), true), atlasSampler));
			atlasList.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.NORMAL_ATLAS, normalAtlas, atlasSampler));
			atlasList.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.SPECULAR_ATLAS, specularAtlas, atlasSampler));
			atlasList.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.LENT_ATLAS, lentAtlas, atlasSampler));
			List<TextureBinding> pyramidTexture = pyramidList, atlasTexture = atlasList;
			int groups = (table.slotCount() + 63) / 64;

			if (listedOnCpu) {
				// (OpenGL 4.1: no culling on the GPU, no pyramid; the sections in view are listed here: drawListed)
				device.pushDebugGroup("terrain g-buffer, listed on the CPU");
				timings.begin(DRAW_FIRST);
				drawListed(view, steady(view), targets.gbuffer, gbufferPlainProgram, gbufferProgram, atlasTexture);
				timings.end(DRAW_FIRST);
				device.popDebugGroup();
			} else {
			// what was visible last frame
			device.pushDebugGroup("terrain g-buffer, first pass");
			timings.begin(CULL_FIRST);
			device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
			timings.end(CULL_FIRST);
			timings.begin(DRAW_FIRST);
			drawCulled(0, targets.gbuffer, gbufferPlainProgram, gbufferProgram, atlasTexture);
			timings.end(DRAW_FIRST);
			device.popDebugGroup();

			// the depth pyramid, from what that drew
			device.pushDebugGroup("depth pyramid");
			timings.begin(PYRAMID);
			for (int level = 0; level < targets.pyramidLevels; level++) {
				// each level is made from the one above; the first from the frame's depth
				writePass(Math.max(0, level - 1));
				sourceList.clear();
				sourceList.add(level == 0 ? bound(PassBindings.FOR_PYRAMID, TextureUnits.Pyramid.SOURCE, targets.sharedDepth, layerSampler) : pyramidList.get(0));
				int width = Math.max(1, targets.pyramid.width() >> level), height = Math.max(1, targets.pyramid.height() >> level);
				device.dispatchCompute(pyramidProgram, List.of(), sourceList, targets.pyramidTargets.get(level), uniforms, (width + 7) / 8, (height + 7) / 8, 1);
			}
			timings.end(PYRAMID);
			device.popDebugGroup();
			skyCover.pyramidBuilt(targets.pyramid, steady(view));

			// whatever has come into view since
			device.pushDebugGroup("terrain g-buffer, second pass");
			timings.begin(CULL_SECOND);
			writePass(1);
			device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
			timings.end(CULL_SECOND);
			timings.begin(DRAW_SECOND);
			drawCulled(1, targets.gbuffer, gbufferPlainProgram, gbufferProgram, atlasTexture);
			timings.end(DRAW_SECOND);
			device.popDebugGroup();
			requestCounts();
			}
			drawFar(view);
			if (shadows.active() && !mapsAfterRays)
				drawShadowMaps(view, cullBuffers, pyramidTexture, atlasTexture, groups, false);
			if (!whileTracing) {
				com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.LAMP_SHADOWS);
				drawLampShadows(view, groups);
				com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.LAMP_SHADOWS);
			}
		} else {
			drawFar(view);
		}
		// (each timed as a part of the whole frame while it is being told: diag.WholeFrame)
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.STRUCTURES_AND_GUEST);
		drawStructuresAndGuest(view, sections);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.STRUCTURES_AND_GUEST);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.BENDING);
		findBending(view);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.BENDING);
		// (the frame's numbers are written first: the tracer takes the view's matrix and the camera's place from them, and
		// what stands in them before this is whatever pass came last, a shadow map's or a light's among them)
		if (rays.tracer() != null)
			writeUniforms(view, 0);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
		rays.trace(view, settings, layerShown());
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
		// Between handing the rays over and taking them back (review VK5), what OpenGL has to do that neither reads what the
		// rays answer (the rays' image, the mirror image, the lamps' colours, the sun's traced maps) nor writes what they
		// read (the rays' starts, the mirror's starts, the terrain's meshes in the arena), for the GPU to do while Vulkan
		// traces:
		// - the lamps' shadow pictures: the terrain and the moving structures drawn depth only into the lamps' shadow
		//   texture, which only the lighting pass, the blended pass and the light in the air read, all after the rays are
		//   taken back. They read the arena's meshes as the rays do; neither writes them. Nothing they draw depends on the
		//   G-buffer's moving structures or Flywheel's parts, which they now come after; the frame's numbers they draw with
		//   are worked out afresh for each picture (writeUniforms) from what neither the structures, the bending nor the
		//   rays change.
		// - the sun's drawn maps where something will still read them: they read the arena's meshes and write the maps'
		//   own depth textures, which the rays never read. Which are drawn (drawnMapRead) rests on whether the rays answered
		//   and the sun's maps are to be made from them, both known once the rays are handed over (FrameRays.answered).
		// Left where they were: far terrain's shadow map (drawn with the frame's numbers as the solid pass left them, and not
		// drawn at all while far terrain is in the rays), and everything of the blended pass (the late rays' see-through
		// surfaces are drawn with the moving structures where the game has placed them by then).
		// The rays' own passes then read the frame's numbers as they were written for the rays; those they read (the view,
		// the lights, the far lamps) are written again the same, now that the lamps' pictures are drawn, as they were when
		// the pictures were drawn before the rays.
		try {
			if (whileTracing) {
				if (sections) {
					com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.LAMP_SHADOWS);
					drawLampShadows(view, (table.slotCount() + 63) / 64);
					com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.LAMP_SHADOWS);
				}
				if (sections && shadows.active() && mapsAfterRays)
					drawShadowMaps(view, cullBuffers, pyramidList, atlasList, (table.slotCount() + 63) / 64, true);
				writeUniforms(view, 0);
			}
		} finally {
			// (always, once handed over: OpenGL must wait for the rays before anything reads them, or writes the meshes)
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
			rays.finish(view, settings);
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
		}
		farTracedLast = farTraced();
		if (!whileTracing && sections && shadows.active() && mapsAfterRays)
			drawShadowMaps(view, cullBuffers, pyramidList, atlasList, (table.slotCount() + 63) / 64, true);
		// (in the Nether with its atmosphere: the heat volume's steps, while a change has yet to settle, before its window is
		// put in the frame's numbers)
		nether.prepare();
		writeUniforms(view, 0);

		device.pushDebugGroup("terrain resolve");
		timings.begin(RESOLVE);
		List<TextureBinding> layers = textures();
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.ALBEDO, targets.albedo, layerSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.NORMAL, targets.normal, layerSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.MATERIAL, targets.material, layerSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.LIGHT, targets.light, layerSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.DEPTH, targets.depthCopy, layerSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.LIGHTMAP, texture(view.lightmapHandle(), false), lightmapSampler));
		if (shadows.active()) {
			layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.SHADOW_NEAR, shadows.depth(0), shadowSampler));
			layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.SHADOW_WIDE, shadows.depth(1), shadowSampler));
		}
		if (lights.lightShadows != null)
			layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.LIGHT_SHADOWS, lights.lightShadows, shadowSampler));
		layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.HISTORY, targets.history, layerSampler));
		if (lights.lightCells != null)
			layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.LIGHT_CELLS, lights.lightCells, layerSampler));
		farLamps.bind(layers, layerSampler);
		// (solid terrain reads the drawn maps where it has no traced answer, as before: far terrain among it, when far terrain
		// is not in the rays' world; when it is, nothing reads the far map in a frame with traced answers)
		if (farShadowActive)
			layers.add(bound(PassBindings.FOR_RESOLVE, TextureUnits.Resolve.SHADOW_FAR_MAP, far.shadowTexture(), shadowSampler));
		rays.bindForLighting(layers);
		// (and the Nether's heat volume, for the lighting pass's Nether variant, where it is drawn)
		nether.bindHeat(layers);
		// into the frame and the float scene together, where the frame takes it (SCENE_FLOAT): the frame is as it was, and
		// the float scene what it was cut from
		boolean scene = sceneSolid = sceneFloat(view);
		GpuFramebuffer target = scene ? frameSceneTarget(view) : null;
		// (on OpenGL 4.1, in a frame in which nothing can bend, by the pass built without the bending, and in one in which no
		// heat can, by the pass built without the heat's: resolveStraightProgram, resolveNoHeatProgram)
		boolean noHeat = resolveStraightProgram != null && bendHeat[0] > bendHeat[2], straight = noHeat && bendPortal[0] > bendPortal[2];
		device.drawFullscreen(end.swap(nether.swap(scene ? straight ? resolveSceneStraightProgram : noHeat ? resolveSceneNoHeatProgram : resolveSceneProgram : straight ? resolveStraightProgram : noHeat ? resolveNoHeatProgram : resolveProgram)), target, scene ? lookTable.with(layers) : layers, uniforms);
		// (and the sky where it was left for the terrain to cover and the terrain did not: SkyCover)
		skyCover.fill(targets.depthCopy, uniforms, layerSampler, target, scene);
		timings.end(RESOLVE);
		device.popDebugGroup();
	}

	/**
	 * Moving structures (Sable's sub-levels; MovingStructures) into the G-buffer, and then whatever another renderer
	 * draws there itself (Flywheel's geometry, through the engine's backend: GbufferGuest), after the terrain and before
	 * the frame is lit, so that the sun's rays are sent from them and the lighting pass lights them as it lights the
	 * terrain. The frame's numbers are sent whole first: the shadow pictures drawn since the terrain was have left their own.
	 *
	 * @param pyramidBuilt whether the depth pyramid was built this frame (from what the terrain's first pass drew), which the
	 *                     guest's parts in view are then tested against
	 */
	private void drawStructuresAndGuest(View view, boolean pyramidBuilt) {
		if (structures.structureCount() == 0 && gbufferGuest == null)
			return;
		timings.begin(STRUCTURES);
		// The frame's numbers and the atlases are for the structures' own programs: a guest draws with its own, and with no
		// structure in the world (a guest there all the same, Flywheel in the G-buffer) none of it is sent or bound, as when
		// there is no guest either (docs/phases/15-idle-cost-of-moving-structures.md).
		if (structures.structureCount() > 0) {
			writeUniforms(view, 0);
			List<TextureBinding> atlases = textures();
			atlases.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.ATLAS, texture(view.atlasHandle(), true), atlasSampler));
			atlases.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.NORMAL_ATLAS, normalAtlas, atlasSampler));
			atlases.add(bound(PassBindings.FOR_GBUFFER, TextureUnits.Gbuffer.SPECULAR_ATLAS, specularAtlas, atlasSampler));
			device.pushDebugGroup("moving structures");
			structures.drawGbuffer(targets.gbuffer, atlases, uniforms, steady(view), view.cameraX(), view.cameraY(), view.cameraZ());
			device.popDebugGroup();
		}
		if (gbufferGuest != null) {
			device.pushDebugGroup("foreign geometry into the g-buffer");
			partOcclusion.frame(pyramidBuilt ? targets.pyramid : null, layerSampler);
			gbufferGuest.drawIntoGbuffer(new GbufferGuest.Frame(device, targets.gbuffer, normalAtlas, specularAtlas, atlasSampler, view, settings.engineLighting(), rays.tracer(), partOcclusion));
			device.popDebugGroup();
		}
		timings.end(STRUCTURES);
	}

	/**
	 * Finds where on the screen the heat over lava and the portals may bend the picture this frame (Bending), from the
	 * quads drawn into the G-buffer that can leave the marks the lighting pass looks for: the terrain's, the moving
	 * structures', and far terrain's that may be lava. Outside those regions the pass does not look, and the picture is
	 * exactly what it was when it looked everywhere. {@code -Daetheris.bendEverywhere=true} (or the dev remote's "prop")
	 * makes both regions the whole screen, as before, to compare.
	 */
	private void findBending(View view) {
		bending.begin(targets.width, targets.height);
		// (with no look the pass bends nothing, and reads neither region)
		if (settings.look() > 0) {
			if (Boolean.getBoolean("aetheris.bendEverywhere")) {
				bending.everywhere();
			} else {
				if (specularGlows)
					bending.portalEverywhere();
				// the matrix the G-buffer was drawn with, jitter and all
				Matrix4fc matrix = view.viewProjection();
				double cameraX = view.cameraX(), cameraY = view.cameraY(), cameraZ = view.cameraZ();
				// (in the Nether with its heat shimmer, the heat's regions reach up over the hot air and a little to each side,
				// where the heat volume bends what is seen: NetherAtmosphere.SHIMMER)
				float up = nether.shimmers() ? NetherAtmosphere.BEND_UP : 0, aside = nether.shimmers() ? NetherAtmosphere.BEND_ASIDE : 0;
				terrain.forEachBending((section, marks) -> {
					double x = SectionKey.x(section) * 16.0 - cameraX, y = SectionKey.y(section) * 16.0 - cameraY, z = SectionKey.z(section) * 16.0 - cameraZ;
					for (int kind = 0; kind < 2; kind++)
						if (Bending.has(marks, kind * 6)) {
							float wider = kind == 0 ? 0 : aside, higher = kind == 0 ? 0 : up;
							bending.add(kind == 0 ? Bending.PORTAL : Bending.HEAT, matrix, (float) (x + marks[kind * 6]) - wider, (float) (y + marks[kind * 6 + 1]),
								(float) (z + marks[kind * 6 + 2]) - wider, (float) (x + marks[kind * 6 + 3]) + wider, (float) (y + marks[kind * 6 + 4]) + higher,
								(float) (z + marks[kind * 6 + 5]) + wider);
						}
				});
				structures.forEachBending((kinds, lowX, lowY, lowZ, highX, highY, highZ) -> bending.add(kinds, matrix, (float) (lowX - cameraX), (float) (lowY - cameraY),
					(float) (lowZ - cameraZ), (float) (highX - cameraX), (float) (highY - cameraY), (float) (highZ - cameraZ)));
				far.forEachHottest((lowX, lowY, lowZ, highX, highY, highZ) -> bending.add(Bending.HEAT, matrix, (float) (lowX - cameraX), (float) (lowY - cameraY),
					(float) (lowZ - cameraZ), (float) (highX - cameraX), (float) (highY - cameraY), (float) (highZ - cameraZ)));
			}
		}
		bendHeat = bending.heat();
		bendPortal = bending.portal();
	}

	/** Where the picture may be bent this frame, in words, for the overlay. */
	public String describeBending() {
		return settings.look() > 0 ? bending.describe() : "off (no look)";
	}

	/** Sable's sub-levels and Create's contraptions, for the integration code that knows them to keep up to date. */
	public MovingStructures structures() {
		return structures;
	}

	/** Sets, or with null takes away, what draws into the G-buffer besides the terrain (see {@link GbufferGuest}). */
	public void setGbufferGuest(GbufferGuest guest) {
		if (guest == gbufferGuest)
			return;
		if (gbufferGuest != null)
			gbufferGuest.close();
		gbufferGuest = guest;
	}

	/**
	 * Draws far terrain into the G-buffer, after the game's own terrain so that what that hides costs nothing, and brings
	 * the far shadow map a step nearer to up to date. (Far terrain's own occlusion test, in two passes about the depth
	 * pyramid, was taken out: FarTerrainRenderer.draw says why.)
	 */
	private void drawFar(View view) {
		timings.begin(FAR);
		if (far.drawing()) {
			reserveIndices(far.mostQuads());
			// (the frame's numbers are as the solid pass sent them; all that has changed since is the culling pass's
			// number, which far terrain's shaders do not read)
			device.pushDebugGroup("far terrain");
			// (far terrain takes the matrix only to choose by; its shaders draw with the frame's own, jitter and all)
			trianglesThisFrame += far.draw(targets.gbuffer, steady(view), indices, uniforms);
			callsThisFrame += far.drawCalls();
			device.popDebugGroup();
		}
		timings.end(FAR);
		timings.begin(FAR_SHADOW);
		device.pushDebugGroup("far shadow map");
		// (not while far terrain is answered by rays, as it was last frame: nothing reads the far map then (farTraced). It is
		// begun again the first frame without, and the wide map and the sky light stand in for it while it is drawn.)
		// (not for the End's flashes, whose light is the sun's for a moment from a place that changes with every bolt: their
		// shadows are the drawn maps' and the rays', and far terrain's map is not drawn again for each: EndAtmosphere)
		far.updateShadow(shadows.active() && !farTracedLast && !end.flashing(), view.lightX(), view.lightY(), view.lightZ(), indices, uniforms, farShadowStep);
		device.popDebugGroup();
		farShadowActive = shadows.active() && !farTracedLast && !end.flashing() && far.shadowReady();
		post.farShadowMap(FAR_SHADOWS_WATER_ENTITIES && farShadowActive ? far.shadowTexture() : null);
		timings.end(FAR_SHADOW);
	}

	/**
	 * Draws what one culling pass chose: one call per ring, kind of quad and mesh buffer, each reading how many commands it
	 * has from the GPU. The rings are drawn nearest first; within each, the quads no fragment of which may be thrown away
	 * first, with {@code plainProgram}, and the rest after them with {@code program} (CulledLists). Each section is in one
	 * ring, and its quads are split between the two kinds' commands, so every quad is drawn once.
	 */
	private void drawCulled(int pass, GpuFramebuffer target, GpuProgram plainProgram, GpuProgram program, List<TextureBinding> textures) {
		// One draw of runs for each ring and kind, a run for each mesh buffer: what they share is bound once, not once a
		// buffer (docs/reviews/2026-12-03-cpu-at-32-chunks.md). Drawn in the same order as one draw a buffer was.
		for (int ring = 0; ring < CulledLists.ringsOf(pass); ring++)
			for (int kind = 0; kind < CulledLists.KINDS; kind++) {
				culledRuns.clear();
				for (int block = 0; block < table.blockCount(); block++) {
					int sections = table.sectionsInBlock(block);
					if (sections == 0)
						continue;
					// (with the records of the quads in that mesh buffer, which the vertex shaders read: lib/terrain_vertex.glsl)
					long first = CulledLists.commandAt(ring, kind, block, blockCapacity, listCapacity);
					long count = CulledLists.countAt(pass, ring, kind, block, blockCapacity);
					culledRuns.add(new GfxDevice.IndirectRun(terrain.meshBuffer(block), new BufferBinding(TerrainVertex.RECORDS_BINDING, terrain.meshRecords(block)),
						first * COMMAND_BYTES, (int) Math.min((long) sections * CulledLists.PER_SECTION, listCapacity), count * Integer.BYTES));
					callsThisFrame++;
				}
				if (!culledRuns.isEmpty())
					device.drawIndexedIndirectRuns(target, kind == 0 ? plainProgram : program, layout, indices, culledCommands, counts, textures, tableStorage,
						uniforms, DrawState.OPAQUE, culledRuns);
			}
	}

	/**
	 * Whether the solid sections in view are listed on the CPU and not culled on the GPU: on the device for OpenGL 4.1 (a
	 * Mac's), which has no compute shaders and no draw whose count is left on the GPU. The 4.6 device's path is untouched.
	 */
	private final boolean listedOnCpu;
	private final FrustumIntersection listedFrustum = new FrustumIntersection();
	private GpuBuffer listedCommands;
	private ByteBuffer listedBytes;
	private int[] listedSlots = new int[0], listedInBlock = new int[0], listedStart = new int[0];
	private final List<GfxDevice.IndirectRun> listedRuns = new ArrayList<>();

	/**
	 * A solid pass for a device that lists on the CPU (listedOnCpu), the frame's own or a shadow picture's: every section
	 * of the table whose box is within {@code bounds} (the pass's matrix, about the camera)
	 * is drawn whole, its quads no fragment of which may be thrown away with {@code plainProgram} and the rest with
	 * {@code program}, as drawCulled draws them, one run of commands for each mesh buffer. What the GPU's culling adds to
	 * this (sections hidden behind others left out, quads facing away left out, nearest drawn first) saves time and draws
	 * the same picture; none of it is done here yet.
	 */
	private void drawListed(View view, org.joml.Matrix4fc bounds, GpuFramebuffer target, GpuProgram plainProgram, GpuProgram program, List<TextureBinding> textures) {
		int slots = table.slotCount(), blocks = table.blockCount();
		if (slots == 0 || blocks == 0)
			return;
		// (a slice has not its buffer's byte order until it is given it)
		ByteBuffer data = table.bytes(0, slots).order(java.nio.ByteOrder.nativeOrder());
		listedFrustum.set(bounds);
		if (listedSlots.length < slots)
			listedSlots = new int[slots];
		if (listedInBlock.length < blocks) {
			listedInBlock = new int[blocks];
			listedStart = new int[blocks];
		}
		java.util.Arrays.fill(listedInBlock, 0, blocks, 0);
		// (only the sections of regions whose box is within the bounds are looked at; their slots are marked and walked in
		// order, so the sections listed and their order are those of a walk of every slot)
		listedX = view.cameraX();
		listedY = view.cameraY();
		listedZ = view.cameraZ();
		listedMarks.clear();
		listedRegions.forEachIn(listedRegionTest, listedMarker);
		int listed = 0;
		for (int slot = listedMarks.nextSetBit(0); slot >= 0 && slot < slots; slot = listedMarks.nextSetBit(slot + 1)) {
			int at = slot * SectionTable.SLOT_BYTES;
			if (data.getInt(at + 12) == 0)
				continue;
			if (!sectionWithin(listedFrustum, data.getInt(at), data.getInt(at + 4), data.getInt(at + 8), view.cameraX(), view.cameraY(), view.cameraZ()))
				continue;
			listedSlots[listed++] = slot;
			listedInBlock[data.getInt(at + 16)]++;
		}
		if (listed == 0)
			return;
		// the commands: the first kind's for every mesh buffer in turn, then the second kind's the same way
		int bytes = listed * 2 * COMMAND_BYTES;
		if (listedCommands == null || listedCommands.sizeBytes() < bytes) {
			if (listedCommands != null)
				listedCommands.close();
			int room = Math.max(bytes, 1024 * COMMAND_BYTES) * 2;
			listedCommands = device.createBuffer(new BufferDesc("terrain/listed commands", room, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			listedBytes = direct(room);
		}
		for (int block = 0, start = 0; block < blocks; block++) {
			listedStart[block] = start;
			start += listedInBlock[block];
			listedInBlock[block] = 0;
		}
		for (int i = 0; i < listed; i++) {
			int slot = listedSlots[i], at = slot * SectionTable.SLOT_BYTES, block = data.getInt(at + 16);
			int baseVertex = data.getInt(at + 20), indexCount = data.getInt(at + 24), plain = data.getInt(at + 28) * 6;
			int place = listedStart[block] + listedInBlock[block]++;
			listedBytes.putInt(place * COMMAND_BYTES, plain).putInt(place * COMMAND_BYTES + 4, 1).putInt(place * COMMAND_BYTES + 8, 0)
				.putInt(place * COMMAND_BYTES + 12, baseVertex).putInt(place * COMMAND_BYTES + 16, slot);
			int rest = (listed + place) * COMMAND_BYTES;
			listedBytes.putInt(rest, indexCount - plain).putInt(rest + 4, 1).putInt(rest + 8, plain).putInt(rest + 12, baseVertex).putInt(rest + 16, slot);
		}
		device.writeBuffer(listedCommands, 0, listedBytes.slice(0, bytes));
		for (int kind = 0; kind < 2; kind++) {
			listedRuns.clear();
			for (int block = 0; block < blocks; block++)
				if (listedInBlock[block] > 0) {
					// (with the slots of the sections whose quads are in that mesh buffer, which the vertex shaders read: writeSlots)
					GpuBuffer slotsBeside = terrain.meshSlots(block);
					listedRuns.add(new GfxDevice.IndirectRun(terrain.meshBuffer(block), new BufferBinding(TerrainVertex.RECORDS_BINDING, terrain.meshRecords(block)),
						(long) (kind * listed + listedStart[block]) * COMMAND_BYTES, listedInBlock[block], 0,
						slotsBeside == null ? null : new BufferBinding(TerrainVertex.SLOTS_BINDING, slotsBeside)));
					// (one call for the run: Gl41Device.drawIndexedIndirectRuns)
					callsThisFrame++;
				}
			device.drawIndexedIndirectRuns(target, kind == 0 ? plainProgram : program, layout, indices, listedCommands, null, textures, tableStorage, uniforms,
				DrawState.OPAQUE, listedRuns);
		}
	}

	/**
	 * On OpenGL 4.1, each section in the table with its slot, in regions of SectionRegions.SIDE sections a side, so that
	 * drawListed can pass over a whole region outside a pass's bounds without testing its sections.
	 */
	private final SectionRegions<Integer> listedRegions = new SectionRegions<>();
	/** The slots drawListed takes from the regions it looks at, walked in order. */
	private final java.util.BitSet listedMarks = new java.util.BitSet();
	private double listedX, listedY, listedZ;
	private final SectionRegions.Visitor<Integer> listedMarker = (section, slot) -> listedMarks.set(slot);
	/**
	 * Whether a region, given the section coordinates of its lowest corner, may hold a section drawListed would list: its
	 * box from its lowest section's lowest corner to its highest section's highest, each widened as a section's own box
	 * is, as the blended regions' (regionInView). Each corner is worked out as that section's own is, so the box holds
	 * every one of its sections' boxes to the last bit, and a section whose box is let through is in a region let through.
	 */
	private final SectionRegions.RegionTest listedRegionTest = (sectionX, sectionY, sectionZ) -> regionWithin(listedFrustum, sectionX, sectionY, sectionZ, listedX,
		listedY, listedZ);

	/** Whether a section's box, its geometry's reach about it, is within the bounds: drawListed's test of each section. */
	static boolean sectionWithin(org.joml.FrustumIntersection bounds, int sectionX, int sectionY, int sectionZ, double cameraX, double cameraY, double cameraZ) {
		float x = (float) (sectionX * 16.0 - cameraX), y = (float) (sectionY * 16.0 - cameraY), z = (float) (sectionZ * 16.0 - cameraZ);
		return bounds.testAab(x + TerrainVertex.POSITION_MIN, y + TerrainVertex.POSITION_MIN, z + TerrainVertex.POSITION_MIN, x + TerrainVertex.POSITION_MAX,
			y + TerrainVertex.POSITION_MAX, z + TerrainVertex.POSITION_MAX);
	}

	/** Whether the region whose lowest section is this may hold a section {@link #sectionWithin} lets through (listedRegionTest). */
	static boolean regionWithin(org.joml.FrustumIntersection bounds, int sectionX, int sectionY, int sectionZ, double cameraX, double cameraY, double cameraZ) {
		int last = SectionRegions.SIDE - 1;
		return bounds.testAab((float) (sectionX * 16.0 - cameraX) + TerrainVertex.POSITION_MIN, (float) (sectionY * 16.0 - cameraY) + TerrainVertex.POSITION_MIN,
			(float) (sectionZ * 16.0 - cameraZ) + TerrainVertex.POSITION_MIN, (float) ((sectionX + last) * 16.0 - cameraX) + TerrainVertex.POSITION_MAX,
			(float) ((sectionY + last) * 16.0 - cameraY) + TerrainVertex.POSITION_MAX, (float) ((sectionZ + last) * 16.0 - cameraZ) + TerrainVertex.POSITION_MAX);
	}

	private ByteBuffer slotBytes;

	/**
	 * On OpenGL 4.1, where the solid mesh buffers have the slots beside them (TerrainStreamer.meshSlots): the slot a section
	 * has just been given in the table, written for each quad of its range. A section keeps its slot while it has a mesh,
	 * and a mesh stays where it was put, so the slots are right until the range is given to another section, which writes
	 * its own. The vertex shaders of drawListed read them in the place of each draw's base instance (lib/terrain_vertex.glsl).
	 */
	private void writeSlots(long section, GeometryArena.Range range) {
		GpuBuffer slots = terrain.meshSlots(range.block());
		int quads = (int) (range.bytes() / TerrainVertex.QUAD_VERTEX_BYTES), slot = table.slotOf(section);
		if (slots == null || quads == 0 || slot < 0)
			return;
		if (slotBytes == null || slotBytes.capacity() < quads * Integer.BYTES)
			slotBytes = direct(Math.max(quads, 4096) * Integer.BYTES);
		for (int quad = 0; quad < quads; quad++)
			slotBytes.putInt(quad * Integer.BYTES, slot);
		device.writeBuffer(slots, range.offset() / TerrainVertex.QUAD_VERTEX_BYTES * Integer.BYTES, slotBytes.slice(0, quads * Integer.BYTES));
	}

	/** The runs of one draw of the culled solid sections (drawCulled), kept from one to the next. */
	private final List<GfxDevice.IndirectRun> culledRuns = new ArrayList<>();

	/**
	 * Makes the GPU's side of culling fit the section table, and sends it the slots that changed. When the table or the
	 * number of mesh buffers outgrows the buffers they are remade; every section then counts as not seen before, so the
	 * second pass draws them all once.
	 */
	private void ensureCullBuffers() {
		int blocks = Math.min(MAX_BLOCKS, Math.max(4, Integer.highestOneBit(Math.max(1, table.blockCount() - 1)) * 2));
		// (made smaller too once far fewer mesh buffers are in use, as after leaving a large world: CulledLists.roomFor)
		if (tableBuffer == null || table.capacity() != slotCapacity || CulledLists.roomFor(blockCapacity, blocks) != blockCapacity) {
			closeCullBuffers();
			slotCapacity = table.capacity();
			blockCapacity = blocks;
			tableBuffer = device.createBuffer(new BufferDesc("terrain/section table", (long) slotCapacity * SectionTable.SLOT_BYTES,
				BufferUsage.DYNAMIC, MemoryCategory.MESH));
			visibility = device.createBuffer(new BufferDesc("terrain/section visibility", (long) slotCapacity * Integer.BYTES, BufferUsage.DYNAMIC,
				MemoryCategory.MESH));
			device.writeBuffer(visibility, 0, direct(slotCapacity * Integer.BYTES));
			counts = device.createBuffer(new BufferDesc("terrain/command counts", (long) CulledLists.countsLength(blockCapacity) * Integer.BYTES,
				BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			countsReadback = device.createBuffer(new BufferDesc("terrain/command counts read-back", 2L * Integer.BYTES,
				BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.FRAME));
			tableStorage = List.of(new BufferBinding(2, tableBuffer));
			countsZero = direct(CulledLists.countsLength(blockCapacity) * Integer.BYTES);
			listZero = direct(CulledLists.countsOfPass(blockCapacity) * Integer.BYTES);
			table.markAllDirty();
		}
		// The lists have room for the sections of the mesh buffer that holds most, and are made again larger when one holds
		// more (only these: the lists are filled afresh by every culling pass, so nothing in them is lost).
		// (and smaller once the most any buffer holds has fallen to a quarter of what they have room for)
		int lists = CulledLists.listCapacity(table.mostSectionsInBlock());
		if (culledCommands == null || CulledLists.roomFor(listCapacity, lists) != listCapacity) {
			if (culledCommands != null)
				culledCommands.close();
			listCapacity = lists;
			culledCommands = device.createBuffer(new BufferDesc("terrain/culled commands", CulledLists.commandsLength(blockCapacity, listCapacity) * COMMAND_BYTES,
				BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
			cullBuffers = List.of(new BufferBinding(2, tableBuffer), new BufferBinding(3, visibility), new BufferBinding(4, counts),
				new BufferBinding(5, culledCommands));
		}
		if (table.isDirty()) {
			// (the changed slots in runs, not one range from the lowest changed to the highest: review TR12)
			int[] runs = table.dirtyRuns();
			for (int r = 0; r < runs.length; r += 2)
				device.writeBuffer(tableBuffer, (long) runs[r] * SectionTable.SLOT_BYTES, table.bytes(runs[r], runs[r + 1]));
			table.clearDirty();
		}
	}

	/** Asks for this frame's command counts, for the overlay. They are read a frame or more later, without waiting. */
	private void requestCounts() {
		if (readbackFence != null)
			return;
		// (the numbers of sections the view's two passes drew, which lie side by side)
		device.copyBuffer(counts, (long) CulledLists.sectionsDrawnAt(0, blockCapacity) * Integer.BYTES, countsReadback, 0, 2L * Integer.BYTES);
		readbackFence = device.createFence();
	}

	private void readCounts() {
		if (readbackFence == null || !readbackFence.isSignaled())
			return;
		readbackFence.close();
		readbackFence = null;
		ByteBuffer read = countsReadback.mapped();
		culledFirstPass = read.getInt(0);
		culledSecondPass = read.getInt(Integer.BYTES);
	}

	private void closeCullBuffers() {
		if (listedCommands != null) {
			listedCommands.close();
			listedCommands = null;
		}
		if (readbackFence != null) {
			readbackFence.close();
			readbackFence = null;
		}
		if (tableBuffer == null)
			return;
		tableBuffer.close();
		visibility.close();
		counts.close();
		if (culledCommands != null)
			culledCommands.close();
		countsReadback.close();
		tableBuffer = null;
		culledCommands = null;
	}

	/**
	 * Sets, or with null takes away, the tracer that says where the sun reaches solid terrain. With one set, the
	 * lighting pass reads its answer in place of the shadow maps for solid terrain; with none, everything is as it was
	 * before there was such a thing. The renderer closes a tracer it is given, when it is given another or is itself closed.
	 */
	public void setSunTracer(SunTracer tracer) {
		if (tracer == rays.tracer())
			return;
		// The solid meshes move into memory the new tracer can read where they lie, or back into the device's own, before
		// the old tracer is closed: the meshes may be in its memory.
		terrain.setMeshBufferSource(tracer == null ? null : tracer.meshBuffers());
		// (far terrain lets go of what it gave the old tracer while that is still open)
		far.setTracer(null);
		rays.setTracer(tracer);
		// (moving structures are given to a new tracer whole; a closed one has let go of them itself)
		structures.setTracer(tracer);
		// (far terrain is given to it patch by patch, from far terrain's workers)
		far.setTracer(settings.tracedFarTerrain() ? tracer : null);
		// the meshes already stored are told of at once: the tracer reads them where they now lie, with nothing read back
		if (tracer != null) {
			terrain.forEachOpaque((section, range, vertices) -> tellTracer(tracer, section, range, vertices));
			terrain.forEachTranslucent((section, range, vertices) -> {
				if (table.slotOf(section) < 0)
					tracer.sectionStored(section, null, 0, 0, 0, terrain.blendedQuads(section), terrain.blendedVertices(section));
			});
		}
	}

	/** Tells a tracer of a section's solid mesh where it lies, with its blended quads. */
	private void tellTracer(SunTracer tracer, long section, GeometryArena.Range range, int vertices) {
		int solid = terrain.opaqueSolidVertices(section);
		tracer.sectionStored(section, terrain.meshBuffer(range.block()), range.offset(), solid, vertices - solid, terrain.blendedQuads(section),
			terrain.blendedVertices(section));
	}

	/**
	 * Whether mirrored rays are sent while there is a tracer: traced reflections and reflections both on. What is to be
	 * seen in them (creatures, the player) is then given to the tracer even where it casts no traced shadow.
	 */
	public boolean mirrorsByRays() {
		return settings.tracedReflections() && settings.reflections();
	}

	/** Whether far terrain is given to a tracer now (RendererSettings.tracedFarTerrain, with a tracer set). */
	public boolean farTerrainInRays() {
		return far.inRays();
	}

	public SunTracer sunTracer() {
		return rays.tracer();
	}

	/**
	 * Draws the light in the air over the solid world, the clouds, and the water and glass: shafts where the sun's light
	 * gets past terrain and clouds, and dark air where it does not. It asks the sun's shadow maps: with rays, the sun's
	 * maps traced by rays (sunMap), in which block entities and moving structures stand as the terrain does; entities are
	 * in neither and do not block it. Only while there are shadow maps to ask.
	 * <p>
	 * With light sources in use, the lamps' light caught in the same air too (docs/phases/14): a glow round each lamp,
	 * stopped by terrain as far as can be told without asking at every step. What the pass is given for that: the
	 * terrain's own depth, normals and light levels at the end of each line of sight, the rays' answers there as kept aside (with
	 * rays), and the lamps' shadow pictures (without rays; with them the pictures may not be drawn at all).
	 * <p>
	 * In a dimension without a sun, where the dimension has an air of its own (airWithoutSun), that is drawn in the same
	 * place, at the same size and laid over the same way, reading no shadow map; and the terrain's own depth, normals and
	 * light levels are given it whether or not there are lamps (its marks say where lava is).
	 */
	private void drawVolumetric(View view, boolean scene) {
		GpuProgram sunless = airWithoutSun(scene);
		if (settings.volumetric() <= 0 || !shadows.active() && sunless == null || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		timings.begin(SHAFTS);
		device.pushDebugGroup("light in the air");
		List<TextureBinding> asked = textures();
		asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.DEPTH, targets.sharedDepth, layerSampler));
		// (with rays, the sun's maps traced by rays: the air is lit as the rays find the sun reaches it)
		// (and in the End, while a flash of its storm is the sun's light, for the air it lights: EndAtmosphere)
		if (sunless == null || shadows.active()) {
			asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.SHADOW_NEAR, rays.sunMap(0), shadowSampler));
			asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.SHADOW_WIDE, rays.sunMap(1), shadowSampler));
		}
		if (sunless != null) {
			// (what the dimension's own air reads besides: the Nether's heat volume)
			nether.bindHeat(asked);
		}
		if (lights.lightCount > 0 || sunless != null) {
			asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.TERRAIN_DEPTH, targets.depthCopy, layerSampler));
			asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.TERRAIN_NORMAL, targets.normal, layerSampler));
			asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.TERRAIN_LIGHT, targets.light, layerSampler));
			// (the rays' answers as kept aside for the air: the tracer's image holds the late rays' by now)
			if (rays.tracedLight() != null && rays.airLampsMade())
				asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.LAMPS_FOR_AIR, rays.airLamps(), layerSampler));
			else if (lights.lightShadows != null)
				asked.add(bound(PassBindings.FOR_SHAFTS, TextureUnits.Volumetric.LIGHT_SHADOWS, lights.lightShadows, shadowSampler));
		}
		device.drawFullscreen(sunless != null ? sunless : scene ? volumetricSceneProgram : volumetricProgram, targets.shaftsTarget, asked, uniforms);
		// laid over the frame, smoothed between its pixels (the lightmap's sampler is the one that blends neighbours); or with
		// regard to depth (AIR_BY_DEPTH), each pixel read whole, with the depth the pass read
		// (over the float scene in its place, where that is the picture: SCENE_FLOAT; where it holds light, SCENE_LIGHT, each
		// pixel of it read and drawn by the pass itself, which lays the light in the air over it in finished colour)
		GpuFramebuffer over = scene ? targets.sceneTarget : null;
		boolean light = scene && SCENE_LIGHT;
		List<TextureBinding> laid = textures();
		if (light) {
			// (the same unit as Blit.SCENE: the list is the stretch's too)
			laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.SCENE, targets.scene, layerSampler));
			device.readOwnPixels();
		}
		if (AIR_BY_DEPTH) {
			laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.AIR, targets.shafts, layerSampler));
			laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.DEPTH, targets.sharedDepth, layerSampler));
			// (in the Nether with its atmosphere, the G-buffer's light levels too, whose mark keeps the air off lava)
			// (and in the End with its atmosphere, whose mark keeps the air off the End portal and gateway near by)
			if (nether.on() || end.on())
				laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.AirOver.LIGHT, targets.light, layerSampler));
			if (light)
				device.drawFullscreen(end.swap(nether.swap(airOverSceneProgram)), over, lookTable.with(laid), uniforms);
			else
				device.drawFullscreenBlended(end.swap(nether.swap(airOverProgram)), over, laid, uniforms);
		} else {
			laid.add(bound(PassBindings.FOR_BLIT, TextureUnits.Blit.SOURCE, targets.shafts, lightmapSampler));
			if (light)
				device.drawFullscreen(blitSceneProgram, over, lookTable.with(laid), uniforms);
			else
				device.drawFullscreenBlended(blitProgram, over, laid, uniforms);
		}
		device.popDebugGroup();
		timings.end(SHAFTS);
	}

	/**
	 * The light in the air of a dimension without a sun, where the dimension has an air of its own: sky/volumetric.frag built
	 * with AIR_WITHOUT_SUN and the dimension's own file (lib/air_without_sun.glsl), drawn in the place of the walk under a
	 * sun, which is not drawn without one (drawVolumetric). The Nether's, while its atmosphere is drawn
	 * (NetherAtmosphere.air); the End's, while its atmosphere is drawn (EndAtmosphere.air), whatever the sun's maps are doing:
	 * the storm's flashes borrow them (E5), and the End's air is drawn through a flash as between flashes. Built as the walk
	 * under a sun is, for the float scene or not ({@code scene}). Null under a sun, and where the dimension has none, as
	 * everywhere before.
	 */
	private GpuProgram airWithoutSun(boolean scene) {
		GpuProgram endAir = end.air(scene);
		if (endAir != null)
			return endAir;
		return shadows.active() ? null : nether.air(scene);
	}

	/**
	 * In the End with its atmosphere, the haze over distant islands (EndAtmosphere, E6; end/far_haze.frag): the picture as it
	 * is after the blended pass copied into what is behind the water (read by the water alone, and done with by now), and
	 * drawn again from the copy into itself, blurred, bent and shimmering by distance. Nothing otherwise.
	 */
	private void drawEndFarHaze(View view, boolean scene) {
		GpuProgram haze = end.farHaze(scene);
		if (haze == null || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		device.pushDebugGroup("the End's haze over distant islands");
		post.copyFrame(scene ? targets.scene : targets.frameColor(view), targets.behindWaterTarget);
		List<TextureBinding> read = List.of(new TextureBinding(TextureUnits.EndFarHaze.PICTURE, targets.behindWater, layerSampler),
			new TextureBinding(TextureUnits.EndFarHaze.DEPTH, targets.sharedDepth, layerSampler),
			new TextureBinding(TextureUnits.EndFarHaze.MARKS, targets.light, layerSampler));
		device.drawFullscreen(haze, scene ? targets.sceneTarget : frameColourTarget(view), read, uniforms);
		device.popDebugGroup();
	}

	private boolean cloudsActive(View view) {
		return settings.clouds() && settings.engineLighting() && !Float.isNaN(view.cloudHeight());
	}

	/**
	 * Draws the clouds over the finished solid world and over loaded water and glass, blended on top. The depth copy is the
	 * game's frame after blended terrain, so a cloud is kept only where it is nearer than whatever has been drawn at the
	 * pixel, and nearer water still wins where it is in front (B14).
	 */
	private void drawClouds(View view, boolean scene) {
		if (!cloudsActive(view) || layerShown() || !targets.fits(view))
			return;
		timings.begin(CLOUDS);
		device.pushDebugGroup("clouds");
		// The clouds read the frame's depth to be hidden by what is nearer: everything drawn so far, the terrain, far terrain,
		// the blended terrain, entities and whatever other mods drew. They are drawn into a framebuffer of the frame's colour
		// alone, so that depth is attached to nothing being drawn into and is read as it lies. (They were drawn into the
		// game's own framebuffer, which has it attached, and so read a copy of it made each frame: review TR8.)
		if (CLOUD_PATTERN && cloudPattern == null) {
			// (made once: the pattern never changes)
			cloudPattern = device.createTexture(TextureDesc.of("clouds' pattern", 256, 256, TextureFormat.R32F, MemoryCategory.ATMOSPHERE));
			cloudPatternTarget = device.createFramebuffer(new FramebufferDesc("clouds' pattern", List.of(cloudPattern), null));
			device.drawFullscreen(cloudPatternProgram, cloudPatternTarget, List.of(), uniforms);
		}
		if (CLOUD_SQUARES && cloudSquares == null) {
			// (made once from the pattern, after it)
			cloudSquares = device.createTexture(TextureDesc.of("clouds' squares", 64, 64, TextureFormat.R32F, MemoryCategory.ATMOSPHERE));
			cloudSquaresTarget = device.createFramebuffer(new FramebufferDesc("clouds' squares", List.of(cloudSquares), null));
			device.drawFullscreen(cloudSquaresProgram, cloudSquaresTarget, List.of(new TextureBinding(TextureUnits.CloudSquares.CLOUD_PATTERN, cloudPattern, layerSampler)),
				uniforms);
		}
		GpuFramebuffer into = scene ? targets.sceneTarget : frameColourTarget(view);
		// Only the part of the screen whose lines of sight reach the layer within the clouds' end is drawn: everywhere else
		// the shader writes nothing (CloudBounds). Null for all of it; none, and the pass is not run.
		int[] within = CloudBounds.WHOLE_FRAME ? null : CloudBounds.region(view.viewProjection(), view.cloudHeight(), into.width(), into.height());
		if (within != null && within.length == 0) {
			device.popDebugGroup();
			timings.end(CLOUDS);
			return;
		}
		List<TextureBinding> read = textures();
		read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.DEPTH, targets.sharedDepth, layerSampler));
		if (CLOUD_PATTERN)
			read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.CLOUD_PATTERN, cloudPattern, layerSampler));
		if (CLOUD_SQUARES)
			read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.CLOUD_SQUARES, cloudSquares, layerSampler));
		// (into the float scene in the frame's place, where that is the picture: SCENE_FLOAT; where it holds light, SCENE_LIGHT,
		// each pixel of it read and drawn by the pass itself, which lays the cloud over it in finished colour)
		if (scene && SCENE_LIGHT) {
			read.add(bound(PassBindings.FOR_CLOUDS, TextureUnits.Clouds.SCENE, targets.scene, layerSampler));
			device.readOwnPixels();
			drawFullscreenWithin(cloudsSceneProgram, into, lookTable.with(read), false, within);
		} else if (scene)
			drawFullscreenWithin(cloudsSceneProgram, into, lookTable.with(read), true, within);
		else
			drawFullscreenWithin(CLOUD_PATTERN ? cloudsProgram : cloudsHashedProgram, into, read, true, within);
		device.popDebugGroup();
		timings.end(CLOUDS);
	}

	/** A full-screen pass with the frame's uniforms, blended or not, run only within these pixels (null: all of them). */
	private void drawFullscreenWithin(GpuProgram program, GpuFramebuffer into, List<TextureBinding> textures, boolean blend, int[] within) {
		if (within != null)
			device.drawFullscreenWithin(program, into, textures, uniforms, blend, within[0], within[1], within[2], within[3]);
		else if (blend)
			device.drawFullscreenBlended(program, into, textures, uniforms);
		else
			device.drawFullscreen(program, into, textures, uniforms);
	}

	/** How bright the picture is made before it is fitted to the screen, by how far the game's daylight is up (0 to 1). */
	public static float exposure(float daylight) {
		return EXPOSURE_NIGHT + (EXPOSURE_DAY - EXPOSURE_NIGHT) * daylight;
	}

	/**
	 * Draws the engine's sky over the whole of the frame being drawn into. Called where the game would draw its own sky,
	 * before any terrain.
	 */
	public void drawSky(View view) {
		// (the sky binds no texture, so no texture unit is saved; shaded only where seen, it binds one: SkyCover; and in the
		// float scene holding light the look's table, at a unit no scope saves: LookTable)
		GfxDevice.StateScope scope = device.preserveState(SkyCover.ON ? 1 : 0);
		try {
			// (the End's sky, in the End with its atmosphere, leaves reflections the colours they had there before: EndAtmosphere)
			boolean endSky = end.drawsSky();
			skyDrawn = !endSky;
			writeUniforms(view, 0);
			timings.begin(SKY);
			device.pushDebugGroup("sky");
			// (into the frame and the float scene together, where the frame will take it: the sky comes before the frame's
			// first solid pass, so it is the frame's main view if nothing of the world has been drawn in the frame yet)
			boolean scene = SCENE_FLOAT && settings.engineLighting() && !layerShown() && !panoramic && !motionViews.taken() && targets.fits(view);
			if (endSky)
				// (drawn whole: SkyCover's own passes are the normal sky's)
				device.drawFullscreen(end.swap(scene ? skySceneProgram : skyProgram), scene ? frameSceneTarget(view) : null, scene ? lookTable.with(List.of()) : List.of(), uniforms);
			else
				skyCover.drawSky(scene ? skySceneProgram : skyProgram, targets.pyramid, uniforms, layerSampler, scene ? frameSceneTarget(view) : null, scene);
			device.popDebugGroup();
			timings.end(SKY);
		} finally {
			scope.close();
		}
	}

	/** Told each frame the game draws its own sky instead: reflections then use the game's sky colours, not the engine's sky. */
	public void skyNotDrawn() {
		skyDrawn = false;
	}

	/** What far terrain drew last frame, on one short line (FarTerrainRenderer.describeDrawn). */
	public String describeFarDrawn() {
		return far.describeDrawn();
	}

	/** Whether far terrain is being drawn, and so whether the game's fog should stand back to let it be seen. */
	public boolean drawsFarTerrain() {
		return far.drawing();
	}

	/** How far out far terrain reaches, in blocks. */
	public float farReachBlocks() {
		return far.reachBlocks();
	}

	/** Far terrain's state in words, for the overlay and the logs. */
	public String describeFarTerrain() {
		return far.describe();
	}

	/** The colours stored far terrain is given have changed: every far patch is meshed again (FarTerrainRenderer.everyTileChanged). Any thread. */
	public void farEveryTileChanged() {
		far.everyTileChanged();
	}

	/** Far terrain work and resident mesh, for development benchmarks. */
	public FarTerrainRenderer.Settlement farTerrainSettlement() {
		return far.settlement();
	}

	/** The game's own colour texture, looked up again only when the game has replaced it. */
	/**
	 * A framebuffer of the frame's colour alone, with no depth attached: drawn into by what reads the frame's depth as a
	 * texture while it draws (the clouds, the motion vectors' view), which it may, the depth being attached to nothing
	 * being drawn into.
	 */
	private GpuFramebuffer frameColourTarget(View view) {
		if (frameTarget == null || frameTargetColour != view.colorHandle()) {
			if (frameTarget != null)
				frameTarget.close();
			frameTarget = device.createFramebuffer(new FramebufferDesc("the frame's colour", List.of(targets.frameColor(view)), null));
			frameTargetColour = view.colorHandle();
		}
		return frameTarget;
	}

	/** Lets go of frameColourTarget's framebuffer (it is made again when next wanted, over the game's texture then). */
	private void closeFrameTarget() {
		if (frameTarget != null) {
			frameTarget.close();
			frameTarget = null;
		}
		if (frameSceneTarget != null) {
			frameSceneTarget.close();
			frameSceneTarget = null;
		}
	}

	/**
	 * A framebuffer of the frame's colour with the float scene beside it (SCENE_FLOAT), and no depth: drawn into by the
	 * passes that write both together (the sky, the lighting pass, the relight).
	 */
	private GpuFramebuffer frameSceneTarget(View view) {
		if (frameSceneTarget == null || frameSceneColour != view.colorHandle() || frameSceneScene != targets.scene) {
			if (frameSceneTarget != null)
				frameSceneTarget.close();
			frameSceneTarget = device.createFramebuffer(new FramebufferDesc("the frame's colour and the float scene", List.of(targets.frameColor(view), targets.scene), null));
			frameSceneColour = view.colorHandle();
			frameSceneScene = targets.scene;
		}
		return frameSceneTarget;
	}

	/**
	 * Keeps the picture as it stands, to know the hand by: call just before the game draws the hand, and
	 * {@link #relightHand} after it has.
	 */
	public void beforeHand() {
		post.beforeHand(lastView, settings, layerShown());
	}

	/** The view of the frame's last solid pass, for the hand, which is drawn after the world. */
	private View lastView;

	/**
	 * Relights the player's hand, which the game draws after the world and after clearing the frame's depth.
	 *
	 * @param blockLight the block light where the player stands, 0 to 15
	 * @param skyLight   the sky light there, 0 to 15
	 */
	public void relightHand(int blockLight, int skyLight) {
		relightHand(blockLight, skyLight, null);
	}

	/**
	 * @param handDepth the depth the hands were drawn into, where it may not be the frame's own (with Veil, its first-person
	 *                  framebuffer's), or null for the frame's
	 */
	public void relightHand(int blockLight, int skyLight, GpuTexture handDepth) {
		if (lastView == null || !post.takeHandBefore())
			return;
		post.handDepth = handDepth;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			post.handLight(blockLight, skyLight);
			writeUniforms(lastView, 0);
			// (where the world's glow is kept aside for ray reconstruction, and added after the hand: where the hand is, to keep
			// it off; the owner: "Flame bloom appearing through user model")
			if (lightKept != null)
				post.markHand(lastView);
			post.relightForeign(lastView, settings, layerShown(), false, null);
			// a light carried glows, and its glow is spread as the glow of the world was (which is done by now)
			if (settings.heldReach() > 0 && settings.heldSides() != 0)
				post.drawBloom(lastView, settings, layerShown(), false);
		} finally {
			post.handDepth = null;
			post.handDone();
			scope.close();
		}
	}

	private void drawTranslucent(View view) {
		// With rays, what was drawn after the frame's own rays were sent is given rays of its own, before anything that
		// reads their answers; the frame's numbers say so.
		if (rays.tracer() != null) {
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.LATE_RAYS);
			rays.traceLate(view, settings, layerShown());
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.LATE_RAYS);
			writeUniforms(view, 0);
		}
		// Where this frame takes the float scene (SCENE_FLOAT; its solid pass drew into it), the relight writes the frame and
		// the float scene together and takes back into the float scene what was drawn into the frame alone; with the relight
		// switched off, only that.
		boolean scene = sceneSolid && sceneFloat(view);
		if (scene && !settings.relightForeign())
			post.takeBack(view);
		else
			post.relightForeign(view, settings, layerShown(), true, scene ? frameSceneTarget(view) : null);
		// Glowing text the engine draws (the signs': PreparedText), after the relighting, which leaves it as the game draws
		// it, and before the water and glass, through which it is seen (into the frame, and taken back into the float scene
		// where there is one, in a frame with such text)
		if (afterRelight != null) {
			boolean text = scene && preparedText.pending(PreparedText.Batch.GLOWING);
			afterRelight.run();
			if (text)
				post.takeBack(view);
		}
		// (where the frame takes the float scene, from here to the end of the stage the engine's passes draw into it alone,
		// and it is fitted to the frame at the end)
		timings.begin(BLENDED);
		try {
			// Which blended sections are in view is found out first: with none (no water or glass to be seen), the copy
			// below has no reader, and it is a copy of the whole frame. It used to be made every frame, and before this
			// stage's timing began, so that its cost was in no stage's figure.
			// (the late rays have gathered them already, when they were sent)
			if (!rays.takeLateGathered())
				gatherTranslucent(view);
			if (!items.isEmpty() || structures.anyBlended()) {
				// water bends the view of what is behind it, so it needs that picture to read while it is itself being drawn
				// (where the float scene holds light, SCENE_LIGHT, the copy is fitted to the screen as it is taken, so the water
				// reads it as before; and with glass blended in finished colour, SCENE_LIGHT_GLASS off, the float scene too, which
				// the blended pass then draws into as stage 1's does, and which is turned back to light after it)
				if (targets.fits(view)) {
					if (scene && SCENE_LIGHT)
						post.copyFitted(!SCENE_LIGHT_GLASS);
					else
						post.copyFrame(scene ? targets.scene : targets.frameColor(view), targets.behindWaterTarget);
				}
				// (the blended pass reads last frame's picture for its reflections; this frame's is kept once it has)
				drawTranslucentSections(view, scene);
				if (scene && SCENE_LIGHT && !SCENE_LIGHT_GLASS && targets.fits(view))
					post.unfitScene();
			}
		} finally {
			timings.end(BLENDED);
		}
		drawClouds(view, scene);
		// (in the End with its atmosphere, the haze over distant islands, under the air: EndAtmosphere, E6)
		drawEndFarHaze(view, scene);
		// The light in the air is laid over everything, the water and glass included, so it comes after them. (It came
		// before them at first, and near water, which it never reached, did not match far water, which it did.)
		drawVolumetric(view, scene);
		post.keepHistory(view, settings, layerShown() && debugLayer != DebugLayer.REFLECTIONS, scene);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.BLOOM);
		// (with ray reconstruction to come, its glow kept aside: lightKept)
		if (post.drawBloom(view, settings, layerShown(), scene, scene && SCENE_LIGHT && reconstructionExpected && rays.tracer() != null))
			lightKept = view;
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.BLOOM);
		if (scene) {
			// the float scene fitted to the frame, once, with the screen's grain: from here on everything reads the frame as before
			device.pushDebugGroup("the float scene fitted to the frame");
			List<TextureBinding> picture = textures();
			picture.add(bound(PassBindings.FOR_FIT, TextureUnits.Fit.SCENE, targets.scene, layerSampler));
			// (in the Nether with its atmosphere, the G-buffer's light levels too, whose mark keeps its grade off lava)
			if (nether.on())
				picture.add(bound(PassBindings.FOR_FIT, TextureUnits.Fit.NETHER_LIGHT, targets.light, layerSampler));
			// (and in the End with its atmosphere, whose marks keep the End's grade off the End portal and gateway and off lava:
			// EndAtmosphere)
			if (end.on())
				picture.add(bound(PassBindings.FOR_FIT, TextureUnits.Fit.END_MARKS, targets.light, layerSampler));
			device.drawFullscreen(end.swap(nether.swap(fitProgram)), frameColourTarget(view), lookTable.with(picture), uniforms);
			device.popDebugGroup();
			sceneFitted = view;
		}
	}

	/**
	 * Once the world is drawn (the hand too), and before it is brought up to the window's size: the float scene as the
	 * finished picture of the world, at the render size, for the temporal upscaler, DLSS and motion blur to work on in place
	 * of the game's eight-bit frame (review SH15; SCENE_FLOAT). What the game and other mods drew into the frame since the
	 * float scene was fitted to it (particles, the weather, Veil's lights, the hand, the outlines of glowing creatures) is
	 * taken back into the float scene first, where the frame is no longer the float scene so fitted (foreign/take_back.frag;
	 * lib/scene_take_back.glsl). Where the float scene holds light (SCENE_LIGHT), the same pass fits the rest of it to the
	 * screen, so that what is returned is the finished picture all the same (it is not read as light again this frame).
	 * Only in a frame whose float scene was fitted to the frame named, with the targets still made for it; null in any
	 * other, and always with the switch off, when nothing is done. In a frame that kept its light for DLSS Ray Reconstruction
	 * ({@link #keepsLight}), what is returned is the light, with what the game drew taken back into it as light, without
	 * bloom's glow and not fitted: {@link #finishLight} finishes it, or what ray reconstruction made of it.
	 *
	 * @param colourHandle the colour the world was drawn into, at the render size, as a texture identifier in the graphics
	 *                     API
	 */
	/**
	 * What DLSS Ray Reconstruction is told of this frame's surfaces (integration.DlssUpscaling): the G-buffer's albedo,
	 * normal and material layers, with the matrix from clip space to the world round the camera without the jitter. Only
	 * while rays are traced, with the targets made for this frame's view; null otherwise, and ray reconstruction is then
	 * not run (there is nothing traced for it to denoise).
	 */
	public com.comedymonkey.aetheris.upscale.Upscaler.Surfaces reconstructionSurfaces() {
		View view = lastView;
		if (view == null || rays.tracer() == null || !targets.fits(view))
			return null;
		Matrix4f viewProjection = new Matrix4f(steady(view));
		float[] inverse = new float[16];
		new Matrix4f(viewProjection).invert().get(inverse);
		Matrix4f turn = cameraTurn(viewProjection);
		float[] worldToView = new float[16], viewToClip = new float[16];
		turn.get(worldToView);
		// (the projection is what is left of the whole once the turn is taken out: the turn's inverse is its transpose)
		new Matrix4f(viewProjection).mul(new Matrix4f(turn).transpose()).get(viewToClip);
		// (and the mirrored rays' answers with how far each went, and the see-through depth under which none is given: RR plan step 5)
		return new com.comedymonkey.aetheris.upscale.Upscaler.Surfaces(targets.albedo, targets.normal, targets.material, inverse, worldToView, viewToClip,
			rays.tracedMirror(), rays.tracedMirror() != null ? rays.waterDepth() : null);
	}

	/**
	 * The camera's turn, from the world round the camera to view space, out of a whole view-projection with the camera at
	 * the origin: a perspective projection's last row is (0, 0, -1, 0), so the view-projection's last row is the camera's
	 * forward way turned about, and its first two rows lie along the view's x and y (the game's view bobbing tilts them a
	 * little: they are made square to each other here, and what the bobbing does is left in the projection).
	 */
	static Matrix4f cameraTurn(Matrix4fc viewProjection) {
		org.joml.Vector4f r0 = viewProjection.getRow(0, new org.joml.Vector4f()), r3 = viewProjection.getRow(3, new org.joml.Vector4f());
		org.joml.Vector3f z = new org.joml.Vector3f(-r3.x, -r3.y, -r3.z).normalize();
		org.joml.Vector3f x = new org.joml.Vector3f(r0.x, r0.y, r0.z);
		x.sub(new org.joml.Vector3f(z).mul(x.dot(z))).normalize();
		org.joml.Vector3f y = new org.joml.Vector3f(z).cross(x);
		return new Matrix4f().setRow(0, new org.joml.Vector4f(x, 0)).setRow(1, new org.joml.Vector4f(y, 0)).setRow(2, new org.joml.Vector4f(z, 0))
			.setRow(3, new org.joml.Vector4f(0, 0, 0, 1));
	}

	/**
	 * Whether DLSS Ray Reconstruction is expected to bring this frame's world up: said by integration.Upscaling as each frame
	 * starts, before the world is drawn; its light is then kept for it where it can be ({@link #keepsLight}).
	 */
	public void expectReconstruction(boolean expected) {
		reconstructionExpected = expected;
	}

	/**
	 * Whether the float scene {@link #finishedScene} gave this frame is light kept for DLSS Ray Reconstruction (lightKept),
	 * still to be finished by {@link #finishLight}.
	 */
	public boolean keepsLight() {
		return lightKept != null && lightKept == sceneFitted && targets.fits(lightKept);
	}

	/**
	 * Finishes, in place, a picture of the world's light made from the float scene this frame kept as light
	 * ({@link #keepsLight}): bloom's glow added and the light fitted to the screen (PostChain.finishLight). The picture is
	 * what DLSS Ray Reconstruction made at the window's size, or, with {@code picture} null, the float scene itself at the
	 * render size, in a frame that kept its light and was then not brought up by ray reconstruction. Nothing is done in a
	 * frame that did not keep its light.
	 *
	 * @param target the framebuffer whose one colour is {@code picture}; ignored with {@code picture} null
	 */
	public void finishLight(GpuTexture picture, GpuFramebuffer target) {
		if (!keepsLight())
			return;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			writeUniforms(lightKept, 0);
			post.finishLight(picture != null ? picture : targets.scene, picture != null ? target : targets.sceneTarget);
		} finally {
			scope.close();
		}
	}

	/**
	 * Whether the float scene holds light (SCENE_LIGHT), for integration.DlssUpscaling: ray reconstruction is then made with
	 * its HDR flag, and given the float scene's light (keepsLight).
	 */
	public static boolean sceneLightOn() {
		return SCENE_LIGHT;
	}

	public GpuTexture finishedScene(long colourHandle) {
		View view = sceneFitted;
		if (!SCENE_FLOAT || view == null || view.colorHandle() != colourHandle || targets.scene == null || !targets.fits(view))
			return null;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			// (the frame's numbers as the float scene's passes read them: the hand's relighting has put its own in some)
			writeUniforms(view, 0);
			if (SCENE_LIGHT && lightKept == view)
				post.takeBack(view);
			else if (SCENE_LIGHT)
				post.finishScene(view);
			else
				post.takeBack(view);
		} finally {
			scope.close();
		}
		return targets.scene;
	}

	/**
	 * Draws the blended sections that {@link #gatherTranslucent} found, farthest first (submit's order without byBuffer).
	 *
	 * @param scene whether they are drawn into the float scene in place of the game's frame (SCENE_FLOAT)
	 */
	private void drawTranslucentSections(View view, boolean scene) {
		device.pushDebugGroup("terrain translucent");
		// (the ripples on the water: this frame's steps, while something set going has yet to die away)
		ripples.step(view.seconds());
		// (and the foam where waterfalls land, while there is any)
		foam.step(view.seconds());
		List<TextureBinding> textures = textures();
		textures.add(ripples.binding(TextureUnits.Forward.RIPPLE_SURFACE));
		textures.add(foam.binding(TextureUnits.Forward.FOAM_FIELD));
		textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.ATLAS, texture(view.atlasHandle(), true), atlasSampler));
		textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.LIGHTMAP, texture(view.lightmapHandle(), false), lightmapSampler));
		textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.NORMAL_ATLAS, normalAtlas, atlasSampler));
		textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SPECULAR_ATLAS, specularAtlas, atlasSampler));
		if (shadows.active()) {
			// (with rays, the sun's maps traced by rays, for a surface behind the nearest one at a pixel)
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SHADOW_NEAR, rays.sunMap(0), shadowSampler));
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SHADOW_WIDE, rays.sunMap(1), shadowSampler));
		}
		if (rays.lateRays() != null) {
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.LATE_RAYS, rays.lateRays(), layerSampler));
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SEE_THROUGH, rays.waterDepth(), layerSampler));
		}
		if (lights.lightShadows != null)
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.LIGHT_SHADOWS, lights.lightShadows, shadowSampler));
		if (targets.gbuffer != null) {
			// (the solid terrain's depth says by itself where there is solid terrain: the layer is cleared to "none")
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SCENE_DEPTH, targets.depthCopy, layerSampler));
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.HISTORY, targets.history, layerSampler));
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.BEHIND, targets.behindWater, lightmapSampler));
			// (and its normals, for the screen's search: lib/reflection.glsl)
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SCENE_NORMALS, targets.normal, layerSampler));
		}
		if (lights.lightCells != null)
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.LIGHT_CELLS, lights.lightCells, layerSampler));
		farLamps.bind(textures, layerSampler);
		if (FAR_SHADOWS_WATER_ENTITIES && farShadowActive)
			textures.add(bound(PassBindings.FOR_FORWARD, TextureUnits.Forward.SHADOW_FAR_MAP, far.shadowTexture(), shadowSampler));
		if (rays.tracedMirror() != null)
			textures.add(new TextureBinding(TextureUnits.Forward.TRACED_MIRROR, rays.tracedMirror(), layerSampler));
		// drawn into the frame's own colour with the glow beside it (lighting off, or no G-buffer: into the frame alone)
		GpuFramebuffer target = null;
		if (scene) {
			// (the float scene's own framebuffer of it, the glow and the game's depth)
			device.clearColor(targets.sceneBlendedTarget, 1, 0, 0, 0, 0);
			target = targets.sceneBlendedTarget;
		} else if (settings.engineLighting() && targets.fits(view)) {
			if (blendedTarget == null || blendedTargetColour != view.colorHandle()) {
				if (blendedTarget != null)
					blendedTarget.close();
				blendedTarget = device.createFramebuffer(new FramebufferDesc("blended terrain and its glow", List.of(targets.frameColor(view), targets.blendedGlow), targets.sharedDepth));
				blendedTargetColour = view.colorHandle();
			}
			device.clearColor(blendedTarget, 1, 0, 0, 0, 0);
			target = blendedTarget;
		}
		submit(target, end.swap(nether.swap(scene ? forwardSceneProgram : forwardProgram)), scene ? lookTable.with(textures) : textures, DrawState.TRANSLUCENT, false);
		// the blended quads of moving structures after the terrain's, ordered among themselves (the two are ordered by
		// layer, as the terrain's and the game's are; with the table where theirs is built for the float scene, as the terrain's)
		structures.drawBlended(target, scene ? lookTable.with(textures) : textures, uniforms, steady(view), view.cameraX(), view.cameraY(), view.cameraZ(), scene);
		device.popDebugGroup();
	}

	/**
	 * Issues the gathered sections as indirect draws, one draw of runs with a run for each stretch of sections in one mesh
	 * buffer.
	 *
	 * <p>What is sent is sent once for each gathering (review TR4: with rays the same list went up three times a frame, for
	 * the water's depth for the mirrored rays, the see-through surfaces for the late rays and the picture). The sections'
	 * positions go up once, in the order they were gathered in, and each draw command finds its section's position by the
	 * section's place in that order (its first instance, gl_BaseInstance, read by lib/terrain_vertex.glsl as before). The
	 * commands go up once for each order asked for, the order by buffer in the first half of the commands buffer and
	 * farthest first in the second, so that a pass that asks for an order already sent for this gathering sends nothing.
	 *
	 * @param byBuffer whether the sections may be drawn in any order, and are drawn a mesh buffer at a time (a run for each
	 *                 buffer), in their order within each; otherwise farthest first, a run for each stretch of consecutive
	 *                 sections in one buffer. Drawn in the order they are gathered in, the blended arena's buffers come
	 *                 interleaved and nearly every section was a draw of its own, binding everything again
	 *                 (docs/reviews/2026-12-03-cpu-at-32-chunks.md)
	 */
	private void submit(GpuFramebuffer target, GpuProgram program, List<TextureBinding> textures, DrawState state, boolean byBuffer) {
		int count = items.size();
		reserve(count);
		if (sentPositions != gatherSerial) {
			for (int i = 0; i < count; i++) {
				Item item = items.get(i);
				int at = i * DRAW_BYTES;
				drawBytes.putFloat(at, item.x);
				drawBytes.putFloat(at + 4, item.y);
				drawBytes.putFloat(at + 8, item.z);
				drawBytes.putFloat(at + 12, 0);
			}
			// (written to by position only, so it stands at its start; its limit says how much to send)
			device.writeBuffer(draws, 0, drawBytes.limit(count * DRAW_BYTES));
			drawBytes.clear();
			sentPositions = gatherSerial;
		}
		int half = byBuffer ? 0 : 1;
		int[] order = submitOrders[half];
		if (sentOrders[half] != gatherSerial) {
			order = submitOrder(count, byBuffer);
			for (int i = 0; i < count; i++) {
				Item item = items.get(order[i]);
				int at = i * COMMAND_BYTES;
				commandBytes.putInt(at, item.indexCount);
				commandBytes.putInt(at + 4, 1);
				commandBytes.putInt(at + 8, 0);
				commandBytes.putInt(at + 12, item.baseVertex);
				// the draw's own number, by which the vertex shader finds its section's position: its place in the gathering
				commandBytes.putInt(at + 16, order[i]);
			}
			device.writeBuffer(commands, (long) half * capacity * COMMAND_BYTES, commandBytes.limit(count * COMMAND_BYTES));
			commandBytes.clear();
			sentOrders[half] = gatherSerial;
		}
		submitRuns.clear();
		int start = 0;
		while (start < count) {
			int block = items.get(order[start]).block, end = start + 1;
			while (end < count && items.get(order[end]).block == block)
				end++;
			// (with the records of the quads in that mesh buffer, which the vertex shaders read: lib/terrain_vertex.glsl)
			submitRuns.add(new GfxDevice.IndirectRun(terrain.blendedMeshBuffer(block), new BufferBinding(TerrainVertex.RECORDS_BINDING, terrain.blendedMeshRecords(block)),
				((long) half * capacity + start) * COMMAND_BYTES, end - start, 0));
			callsThisFrame++;
			start = end;
		}
		if (!submitRuns.isEmpty())
			device.drawIndexedIndirectRuns(target, program, layout, indices, commands, null, textures, drawStorage, uniforms, state, submitRuns);
		sectionsThisFrame += count;
	}

	/** The runs of one submit, kept from one to the next. */
	private final List<GfxDevice.IndirectRun> submitRuns = new ArrayList<>();
	/**
	 * The two orders submit draws the items in (by buffer, then farthest first), each kept for the gathering it was made
	 * for, and the count of items in each mesh buffer for putting them in it.
	 */
	private final int[][] submitOrders = {new int[0], new int[0]};
	private int[] submitBlockCounts = new int[0];
	private long[] farthestKeys = new long[0];
	/**
	 * Which gathering of the blended sections (gatherSerial) the positions in draws were sent for, and the commands in each
	 * half of commands (by buffer, farthest first); -1 for none, as after the buffers are made again.
	 */
	private int sentPositions = -1;
	private final int[] sentOrders = {-1, -1};
	/** Counts the gatherings of the blended sections: one more each time items is filled afresh (gatherTranslucent). */
	private int gatherSerial;

	/**
	 * The order to draw the first {@code count} items in: farthest first, or (byBuffer) a mesh buffer at a time, in the
	 * order of the buffers' numbers, keeping the items' own order within each buffer. Farthest first is the order a stable
	 * sort by distance gives (the items' own order where two are as far), as the blended pass's sort of the list itself
	 * gave before (FARTHEST_FIRST), now made without moving the items, in whose order the positions are sent.
	 */
	private int[] submitOrder(int count, boolean byBuffer) {
		int half = byBuffer ? 0 : 1;
		if (submitOrders[half].length < count)
			submitOrders[half] = new int[Math.max(count, submitOrders[half].length * 2)];
		int[] order = submitOrders[half];
		if (!byBuffer) {
			if (farthestKeys.length < count)
				farthestKeys = new long[Math.max(count, farthestKeys.length * 2)];
			farthestOrder(items, count, farthestKeys, order);
			return order;
		}
		int blocks = 0;
		for (int i = 0; i < count; i++)
			blocks = Math.max(blocks, items.get(i).block + 1);
		if (submitBlockCounts.length < blocks + 1)
			submitBlockCounts = new int[blocks + 1];
		int[] starts = submitBlockCounts;
		java.util.Arrays.fill(starts, 0, blocks + 1, 0);
		for (int i = 0; i < count; i++)
			starts[items.get(i).block + 1]++;
		for (int b = 0; b < blocks; b++)
			starts[b + 1] += starts[b];
		for (int i = 0; i < count; i++)
			order[starts[items.get(i).block]++] = i;
		return order;
	}

	/**
	 * The first {@code count} items' places farthest first, into order: the order a stable sort of the list by
	 * FARTHEST_FIRST leaves them in (where two are as far, in their own order), made by sorting keys, the distance's bits
	 * turned over above the place. A distance is never negative, so its bits sort as it does.
	 */
	static void farthestOrder(List<Item> items, int count, long[] keys, int[] order) {
		for (int i = 0; i < count; i++)
			keys[i] = (long) (Integer.MAX_VALUE - Float.floatToIntBits(items.get(i).distanceSquared)) << 32 | i;
		java.util.Arrays.sort(keys, 0, count);
		for (int i = 0; i < count; i++)
			order[i] = (int) keys[i];
	}

	/** The view-projection without its jitter, as last worked out, and the view it was worked out for. */
	private final Matrix4f steadyScratch = new Matrix4f();
	private View steadyFor;

	/**
	 * The view-projection without this frame's sub-pixel jitter. What must not move with the jitter measures against
	 * this: culling by the view's bounds (CPU and GPU), the view that the picture kept for reflections was seen from,
	 * and (stage U2) last frame's view for motion vectors. What draws into the frame, and what finds a surface again
	 * from the depth it was drawn at, uses the view as drawn, jitter and all (see the phase note,
	 * docs/phases/11-upscaling.md). With no jitter this is the view's own matrix, the very object, so every number is
	 * as it was before there was jitter.
	 */
	Matrix4fc steady(View view) {
		if (!view.jittered())
			return view.viewProjection();
		if (steadyFor != view) {
			// the jitter is a translation in clip space in front of the whole projection: the same translation the other
			// way takes it out again
			steadyScratch.set(view.viewProjection()).translateLocal(-view.jitterX(), -view.jitterY(), 0);
			steadyFor = view;
		}
		return steadyScratch;
	}

	/** @param pass which culling pass is about to run, or which pyramid level is about to be read */
	private void writeUniforms(View view, int pass) {
		writeUniforms(view, pass, -1);
	}

	/** @param shadowPass which shadow map is about to be culled for and drawn, or -1 for the view itself */
	private void writeUniforms(View view, int pass, int shadowPass) {
		ByteBuffer u = block.bytes;
		view.viewProjection().get(FrameUniforms.VIEW_PROJECTION, u);
		view.viewProjection().invert(inverse).get(FrameUniforms.INVERSE_VIEW_PROJECTION, u);
		u.putFloat(FrameUniforms.FOG_COLOR, view.fogRed()).putFloat(FrameUniforms.FOG_COLOR + 4, view.fogGreen()).putFloat(FrameUniforms.FOG_COLOR + 8, view.fogBlue()).putFloat(FrameUniforms.FOG_COLOR + 12, view.fogAlpha());
		u.putFloat(FrameUniforms.FOG_PARAMS, view.fogStart()).putFloat(FrameUniforms.FOG_PARAMS + 4, view.fogEnd()).putFloat(FrameUniforms.FOG_PARAMS + 8, view.fogCylinder() ? 1 : 0)
			.putFloat(FrameUniforms.FOG_PARAMS + 12, view.sameShadeEverywhere() ? 1 : 0);
		// (with no normal map in the whole atlas, as with no resource pack that has them, no texture has relief: none is
		// asked for, and the shader does not go looking in every texel for a height that is not there)
		// (the motion vectors' view is drawn over the finished picture: to the shaders the picture is shown as it is)
		u.putFloat(FrameUniforms.DEBUG, layerShown() ? debugLayer.ordinal() : 0).putFloat(FrameUniforms.DEBUG + 4, settings.engineLighting() ? 1 : 0).putFloat(FrameUniforms.DEBUG + 8, pbrNormals == 0 ? 0 : settings.reliefDepth())
			.putFloat(FrameUniforms.DEBUG + 12, settings.reliefShadows() ? 1 : 0);
		u.putFloat(FrameUniforms.SUN_DIRECTION, view.lightX()).putFloat(FrameUniforms.SUN_DIRECTION + 4, view.lightY()).putFloat(FrameUniforms.SUN_DIRECTION + 8, view.lightZ()).putFloat(FrameUniforms.SUN_DIRECTION + 12, 0);
		u.putFloat(FrameUniforms.SUN_COLOR, view.lightRed()).putFloat(FrameUniforms.SUN_COLOR + 4, view.lightGreen()).putFloat(FrameUniforms.SUN_COLOR + 8, view.lightBlue()).putFloat(FrameUniforms.SUN_COLOR + 12, 0);
		double blockX = Math.floor(view.cameraX()), blockY = Math.floor(view.cameraY()), blockZ = Math.floor(view.cameraZ());
		u.putInt(FrameUniforms.CAMERA_BLOCK, (int) blockX).putInt(FrameUniforms.CAMERA_BLOCK + 4, (int) blockY).putInt(FrameUniforms.CAMERA_BLOCK + 8, (int) blockZ).putInt(FrameUniforms.CAMERA_BLOCK + 12, 0);
		u.putFloat(FrameUniforms.CAMERA_FRACTION, (float) (view.cameraX() - blockX)).putFloat(FrameUniforms.CAMERA_FRACTION + 4, (float) (view.cameraY() - blockY))
			.putFloat(FrameUniforms.CAMERA_FRACTION + 8, (float) (view.cameraZ() - blockZ)).putFloat(FrameUniforms.CAMERA_FRACTION + 12, 0);
		for (int plane = 0; plane < 6; plane++) {
			// a shadow map's culling pass keeps what is inside the map's own bounds; the view's, what is inside the view
			// without its jitter, as the game's own culling does
			(cullByMatrix ? cullMatrix : shadowPass >= 0 ? shadows.matrix(shadowPass) : steady(view)).frustumPlane(plane, planeScratch);
			u.putFloat(FrameUniforms.FRUSTUM + plane * 16, planeScratch.x).putFloat(FrameUniforms.FRUSTUM + 4 + plane * 16, planeScratch.y)
				.putFloat(FrameUniforms.FRUSTUM + 8 + plane * 16, planeScratch.z).putFloat(FrameUniforms.FRUSTUM + 12 + plane * 16, planeScratch.w);
		}
		u.putInt(FrameUniforms.CULL, table.slotCount()).putInt(FrameUniforms.CULL + 4, blockCapacity).putInt(FrameUniforms.CULL + 8, listCapacity).putInt(FrameUniforms.CULL + 12, pass);
		u.putFloat(FrameUniforms.PYRAMID, targets.pyramid == null ? 1 : targets.pyramid.width()).putFloat(FrameUniforms.PYRAMID + 4, targets.pyramid == null ? 1 : targets.pyramid.height())
			.putFloat(FrameUniforms.PYRAMID + 8, targets.pyramidLevels);
		// (the hand's light while it is relit, over the sun's fourth numbers; and the picture kept for reflections)
		post.putUniforms(u, view, settings, SCENE_LIGHT && sceneFloat(view));
		// How much of a day this is, by the game's own light from the sky and not by the sun's strength: at dawn the game's
		// light is at its day level well before the sun is up to strength, and exposure that waited for the sun left the
		// morning a quarter brighter than vanilla.
		float day = view.daylight();
		boolean cloudy = cloudsActive(view);
		u.putFloat(FrameUniforms.CLOUDS, cloudy ? view.cloudHeight() : 0).putFloat(FrameUniforms.CLOUDS + 4, view.cloudDrift()).putFloat(FrameUniforms.CLOUDS + 8, cloudy ? (SOFT_CLOUD_SHADOWS ? 2 : 1) : 0).putFloat(FrameUniforms.CLOUDS + 12, view.cloudCover());
		u.putFloat(FrameUniforms.SKY, view.sunX()).putFloat(FrameUniforms.SKY + 4, view.sunY()).putFloat(FrameUniforms.SKY + 8, view.sunZ()).putFloat(FrameUniforms.SKY + 12, view.stars());
		u.putFloat(FrameUniforms.SKY_MORE, view.moonPhase()).putFloat(FrameUniforms.SKY_MORE + 4, skyDrawn ? 1 : 0).putFloat(FrameUniforms.SKY_MORE + 8, view.aurora()).putFloat(FrameUniforms.SKY_MORE + 12, view.eclipse());
		frameExposure = exposure(day) * settings.glareAdapt() * exposureGain;
		u.putFloat(FrameUniforms.TIME, view.seconds()).putFloat(FrameUniforms.TIME + 4, settings.waterRipples()).putFloat(FrameUniforms.TIME + 8, frameExposure)
			.putFloat(FrameUniforms.TIME + 12, 1 - (1 - SKY_FILL_DAY) * day);
		u.putFloat(FrameUniforms.SKY_COLOR, view.skyRed()).putFloat(FrameUniforms.SKY_COLOR + 4, view.skyGreen()).putFloat(FrameUniforms.SKY_COLOR + 8, view.skyBlue())
			.putFloat(FrameUniforms.SKY_COLOR + 12, atlasFillBuild());
		// the light sources, each relative to the camera; a carried light goes last, just below the eye
		lights.putUniforms(u, view, settings);
		u.putFloat(FrameUniforms.DEPTH_SCALE, view.depthScale()).putFloat(FrameUniforms.DEPTH_SCALE + 4, view.depthOffset()).putFloat(FrameUniforms.DEPTH_SCALE + 8, settings.volumetric()).putFloat(FrameUniforms.DEPTH_SCALE + 12, rays.lateRays() != null ? 1 : 0);
		rays.putUniforms(u, settings, farTraced());
		u.putFloat(FrameUniforms.RAY_SHARES + 8, WATER_OPACITY_FROM_TEXTURE ? waterOpacity : 0);
		// (and whether the light a texture's glowing parts lend the rest of it is drawn: the setting Glowing Textures Give
		// Light, while some texture lends any; terrain/gbuffer.frag)
		u.putFloat(FrameUniforms.RAY_SHARES + 12, settings.textureLights() && settings.engineLighting() && texturesLend ? 1 : 0);
		for (int i = 0; i < 4; i++)
			u.putFloat(FrameUniforms.BEND_HEAT + i * 4, bendHeat[i]).putFloat(FrameUniforms.BEND_PORTAL + i * 4, bendPortal[i]);
		shadows.putUniforms(u, settings);
		u.putFloat(FrameUniforms.SHADOW_FAR, farShadowActive ? 1 : 0).putFloat(FrameUniforms.SHADOW_FAR + 4, 1f / far.shadowSize()).putFloat(FrameUniforms.SHADOW_FAR + 8, far.shadowTexelBlocks()).putFloat(FrameUniforms.SHADOW_FAR + 12, settings.bloom());
		boolean farDrawn = far.drawing();
		u.putFloat(FrameUniforms.FAR, far.coverBlocks()).putFloat(FrameUniforms.FAR + 4, farDrawn ? far.reachBlocks() : 0).putFloat(FrameUniforms.FAR + 8, far.dissolveBlocks()).putFloat(FrameUniforms.FAR + 12, far.bandShare());
		(farShadowActive ? far.shadowMatrix() : farShadowBuilding).get(FrameUniforms.SHADOW_FAR_MATRIX, u);
		farShadowBuilding.get(FrameUniforms.SHADOW_FAR_BUILDING, u);
		// the sky's sums that every pixel shares (five four-part numbers at the block's end)
		if (view.sunX() != skyTermsSunX || view.sunY() != skyTermsSunY || view.sunZ() != skyTermsSunZ || view.cloudCover() != skyTermsCover) {
			skyTermsSunX = view.sunX();
			skyTermsSunY = view.sunY();
			skyTermsSunZ = view.sunZ();
			skyTermsCover = view.cloudCover();
			SkyModel.frameTerms(skyTermsSunX, skyTermsSunY, skyTermsSunZ, skyTermsCover, skyTerms);
		}
		for (int i = 0; i < skyTerms.length; i++)
			u.putFloat(FrameUniforms.SKY_SUN_IN + i * 4, skyTerms[i]);
		u.putFloat(FrameUniforms.LOOK, settings.look()).putFloat(FrameUniforms.LOOK + 4, settings.underwater() ? 1 : 0).putFloat(FrameUniforms.LOOK + 8, settings.underwaterDepth())
			.putFloat(FrameUniforms.LOOK + 12, settings.underwaterCovered() ? 1 : 0);
		// whether the passes that write the picture add the screen's grain (review SH16), in the camera's block's spare fourth
		u.putInt(FrameUniforms.CAMERA_BLOCK + 12, SCREEN_GRAIN ? 1 : 0);
		u.putFloat(FrameUniforms.JITTER, view.jitterX()).putFloat(FrameUniforms.JITTER + 4, view.jitterY()).putFloat(FrameUniforms.JITTER + 8, view.jitterPhase())
			.putFloat(FrameUniforms.JITTER + 12, view.jitterPhases());
		// whether the still patterns of grain move with the jitter's phase while the world is shifted (review SH18), in the
		// camera's fraction's spare fourth
		u.putFloat(FrameUniforms.CAMERA_FRACTION + 12, MOVING_GRAINS ? 1 : 0);
		// last frame's main view without its jitter, and how far the camera has moved since (worked out in doubles, so a
		// camera far from the world's origin loses nothing)
		motionViews.putPrevious(u, FrameUniforms.MOTION_PREVIOUS, FrameUniforms.MOTION_FRAME, view.cameraX(), view.cameraY(), view.cameraZ());
		// the far lamps (all noughts while there are none, and the shaders then do exactly as before there were any)
		farLamps.putUniforms(u, FrameUniforms.FAR_LAMPS, view.cameraX(), view.cameraY(), view.cameraZ());
		// what every pixel worked out alike from the numbers above, worked out once from them (review SH6)
		FrameTerms.put(u);
		// and each light taken apart once from its numbers above, for the lighting passes (review SH9, LMP14)
		LampRecords.put(u);
		// and the boxes of the things the relighting of what others drew treats apart, where they are now
		putEntityBoxes(u, view);
		// and the Nether's atmosphere's, read only by its passes (noughts while it is not drawn)
		nether.putUniforms(u, (int) blockX, (int) blockY, (int) blockZ);
		// and the End's, read only by its passes (noughts while it is not drawn)
		end.putUniforms(u, (int) blockX, (int) blockY, (int) blockZ);
		block.send(pass);
	}

	/**
	 * Sends the culling pass's number alone (uCull.w): which culling pass is about to run, or which level the depth
	 * pyramid is about to be built from. Everything else in the block stays as {@link #writeUniforms} last sent it.
	 */
	private void writePass(int pass) {
		block.sendPass(pass);
	}

	/**
	 * Makes the G-buffer fit the game's frame. The game replaces its depth texture when the window is resized (and a
	 * video export may resize it at any moment), so the layers and the framebuffer that ties them to that depth texture
	 * are remade whenever its size or identity changes.
	 */
	private void ensureGbuffer(View view) {
		if (targets.fits(view))
			return;
		closeGbuffer();
		targets.make(view);
		// (a new float scene holds nothing yet: what the sky and the lighting pass leave unwritten in it this frame is taken
		// back from the frame by the relight, which must not find whatever the new texture's memory held)
		if (targets.scene != null)
			device.clearColor(targets.sceneTarget, 0, 0, 0, 0, 0);
		post.targetsRemade();
	}

	/**
	 * The game has remade its frame's textures. They may have the size and even the identifiers of the old ones, so
	 * {@link #ensureGbuffer} cannot tell by comparing: it is told to start again.
	 */
	public void targetRemade() {
		targets.remade();
	}

	/** Lets go of the G-buffer, and of everything of the frame's size that the parts made at its size. */
	private void closeGbuffer() {
		if (targets.gbuffer == null)
			return;
		// (the motion vectors are the frame's size too, and the frame's colour framebuffer is over the game's old texture)
		closeMotion();
		closeFrameTarget();
		post.closeTargets();
		if (blendedTarget != null)
			blendedTarget.close();
		blendedTarget = null;
		rays.closeTargets();
		targets.close();
	}

	/**
	 * Finds the sections with blended geometry that are in view; or keeps those found already this frame for the same view
	 * (with rays they were gathered for the mirrored rays' water and again for the late rays, and the overlay counted their
	 * triangles twice: review TR4). Blended meshes are stored and sorted again only in the streamer's frame, before any
	 * pass, so what was found stands for the frame.
	 */
	private void gatherTranslucent(View view) {
		Matrix4fc seen = steady(view);
		if (blendedGathered && gatheredMatrix.equals(seen) && gatherX == view.cameraX() && gatherY == view.cameraY() && gatherZ == view.cameraZ())
			return;
		pool.addAll(items);
		items.clear();
		gatherSerial++;
		frustum.set(seen);
		gatherX = view.cameraX();
		gatherY = view.cameraY();
		gatherZ = view.cameraZ();
		// (only the sections of regions whose box is in view are looked at: review of the CPU at 32 chunks, change C)
		terrain.forEachTranslucentIn(regionInView, gatherVisitor);
		gatheredMatrix.set(seen);
		blendedGathered = true;
	}

	/**
	 * Whether a region of blended sections (TerrainStreamer.forEachTranslucentIn), given the section coordinates of its
	 * lowest corner, may be in the view being gathered for: its box, from its lowest section's lowest corner to its highest
	 * section's highest, each widened as a section's own box is (gather), so that every section gather would take is in a
	 * region this lets through.
	 */
	private final SectionRegions.RegionTest regionInView = (sectionX, sectionY, sectionZ) -> {
		float x = (float) (sectionX * 16.0 - gatherX), y = (float) (sectionY * 16.0 - gatherY), z = (float) (sectionZ * 16.0 - gatherZ);
		float last = (TerrainStreamer.BLENDED_REGION_SIDE - 1) * 16f;
		return frustum.testAab(x + TerrainVertex.POSITION_MIN, y + TerrainVertex.POSITION_MIN, z + TerrainVertex.POSITION_MIN,
			x + last + TerrainVertex.POSITION_MAX, y + last + TerrainVertex.POSITION_MAX, z + last + TerrainVertex.POSITION_MAX);
	};

	/** The view the blended sections in items were gathered for this frame (gatherTranslucent); not set until they are. */
	private final Matrix4f gatheredMatrix = new Matrix4f();
	private boolean blendedGathered;

	/** Takes one section with blended geometry for drawing, if it is in the view being gathered for. */
	private void gather(long section, GeometryArena.Range range, int vertices) {
		float x = (float) (SectionKey.x(section) * 16.0 - gatherX);
		float y = (float) (SectionKey.y(section) * 16.0 - gatherY);
		float z = (float) (SectionKey.z(section) * 16.0 - gatherZ);
		// a section's geometry may reach a little outside it
		if (!frustum.testAab(x + TerrainVertex.POSITION_MIN, y + TerrainVertex.POSITION_MIN, z + TerrainVertex.POSITION_MIN,
			x + TerrainVertex.POSITION_MAX, y + TerrainVertex.POSITION_MAX, z + TerrainVertex.POSITION_MAX))
			return;
		Item item = pool.isEmpty() ? new Item() : pool.remove(pool.size() - 1);
		item.block = range.block();
		item.baseVertex = (int) (range.offset() / TerrainVertex.BYTES);
		item.indexCount = vertices / 4 * 6;
		item.x = x;
		item.y = y;
		item.z = z;
		float cx = x + 8, cy = y + 8, cz = z + 8;
		item.distanceSquared = cx * cx + cy * cy + cz * cz;
		items.add(item);
		trianglesThisFrame += vertices / 2;
		if (vertices / 4 > indexedQuads)
			reserveIndices(vertices / 4);
	}

	/** The game's texture behind a handle, looked up again only when the game has replaced it. */
	private GpuTexture texture(long handle, boolean isAtlas) {
		if (isAtlas) {
			if (handle != atlasHandle) {
				atlas = device.importTexture("block atlas", handle);
				atlasHandle = handle;
			}
			return atlas;
		}
		if (handle != lightmapHandle) {
			lightmap = device.importTexture("lightmap", handle);
			lightmapHandle = handle;
		}
		return lightmap;
	}

	/** Makes room for this many draws in one pass. */
	private void reserve(int count) {
		if (count <= capacity)
			return;
		if (commands != null) {
			commands.close();
			draws.close();
		}
		capacity = Math.max(count, capacity * 2);
		// (the commands in two halves, one for each order the blended sections are drawn in: submit)
		commands = device.createBuffer(new BufferDesc("terrain/draw commands", 2L * capacity * COMMAND_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		draws = device.createBuffer(new BufferDesc("terrain/draw positions", (long) capacity * DRAW_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		drawStorage = List.of(new BufferBinding(1, draws));
		commandBytes = direct(capacity * COMMAND_BYTES);
		drawBytes = direct(capacity * DRAW_BYTES);
		// (what was sent went with the old buffers)
		sentPositions = -1;
		sentOrders[0] = sentOrders[1] = -1;
	}

	/**
	 * Every section's quads use the same pattern of indices (two triangles per four vertices), so one index buffer
	 * serves them all; it only has to be long enough for the section with the most quads.
	 */
	private void reserveIndices(int quads) {
		if (quads <= indexedQuads)
			return;
		if (indices != null)
			indices.close();
		indexedQuads = Math.max(quads, indexedQuads * 2);
		ByteBuffer pattern = direct(indexedQuads * 6 * Integer.BYTES);
		for (int quad = 0; quad < indexedQuads; quad++) {
			int first = quad * 4, at = quad * 6 * Integer.BYTES;
			pattern.putInt(at, first).putInt(at + 4, first + 1).putInt(at + 8, first + 2);
			pattern.putInt(at + 12, first + 2).putInt(at + 16, first + 3).putInt(at + 20, first);
		}
		indices = device.createBuffer(new BufferDesc("terrain/quad indices", pattern.capacity(), BufferUsage.DYNAMIC, MemoryCategory.MESH));
		device.writeBuffer(indices, 0, pattern);
	}

	private static ByteBuffer direct(int bytes) {
		return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
	}

	/** Blended sections drawn in the last finished frame. */
	public int sectionsDrawn() {
		return sectionsDrawn;
	}

	/** Sections with solid geometry that culling has to consider. */
	public int solidSections() {
		return table.sectionCount();
	}

	/** Solid sections the first culling pass drew (those visible the frame before), as last read back from the GPU. */
	public int solidDrawnFirstPass() {
		return culledFirstPass;
	}

	/** Solid sections the second culling pass added (those that had just come into view), as last read back. */
	public int solidDrawnSecondPass() {
		return culledSecondPass;
	}

	/** Draw calls issued in the last finished frame. */
	public int drawCalls() {
		return drawCalls;
	}

	/** Triangles submitted in the last finished frame. */
	public long trianglesDrawn() {
		return trianglesDrawn;
	}

	@Override
	public void close() {
		setGbufferGuest(null);
		setSunTracer(null);
		terrain.setOpaqueListener(null);
		far.close();
		farLamps.close();
		timings.close();
		closePbrAtlases();
		closeGbuffer();
		shadows.close();
		lights.close();
		closeCullBuffers();
		closeMotion();
		closeFrameTarget();
		motionProgram.close();
		motionViewProgram.close();
		shadowProgram.close();
		shadowPlainProgram.close();
		post.close();
		nether.close();
		ripples.close();
		foam.close();
		end.close();
		preparedText.close();
		skyProgram.close();
		skyCover.close();
		cloudsProgram.close();
		if (cloudsHashedProgram != null)
			cloudsHashedProgram.close();
		if (cloudPatternProgram != null)
			cloudPatternProgram.close();
		if (cloudPatternTarget != null)
			cloudPatternTarget.close();
		if (cloudPattern != null)
			cloudPattern.close();
		if (cloudSquaresProgram != null)
			cloudSquaresProgram.close();
		if (cloudSquaresTarget != null)
			cloudSquaresTarget.close();
		if (cloudSquares != null)
			cloudSquares.close();
		volumetricProgram.close();
		blitProgram.close();
		airOverProgram.close();
		cullProgram.close();
		pyramidProgram.close();
		rays.close();
		forwardProgram.close();
		gbufferProgram.close();
		gbufferPlainProgram.close();
		resolveProgram.close();
		if (resolveStraightProgram != null)
			resolveStraightProgram.close();
		if (resolveSceneStraightProgram != null)
			resolveSceneStraightProgram.close();
		if (resolveNoHeatProgram != null)
			resolveNoHeatProgram.close();
		if (resolveSceneNoHeatProgram != null)
			resolveSceneNoHeatProgram.close();
		if (SCENE_FLOAT) {
			forwardSceneProgram.close();
			resolveSceneProgram.close();
			skySceneProgram.close();
			cloudsSceneProgram.close();
			volumetricSceneProgram.close();
			fitProgram.close();
		}
		if (SCENE_LIGHT) {
			airOverSceneProgram.close();
			blitSceneProgram.close();
		}
		lookTable.close();
		structures.close();
		partOcclusion.close();
		layout.close();
		atlasSampler.close();
		lightmapSampler.close();
		layerSampler.close();
		shadowSampler.close();
		block.close();
		commands.close();
		draws.close();
		indices.close();
	}
}
