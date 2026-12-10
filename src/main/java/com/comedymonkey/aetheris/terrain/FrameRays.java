package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The frame's rays, while there is a tracer (SunTracer): the tracer itself, and what the terrain renderer sends it and
 * takes from it in a frame. The frame's own rays, handed over ({@link #trace}): the frame's depth drawn where the tracer
 * reads it, the mirrored rays' starts, the sun's maps traced from the drawn maps' views; and taken back ({@link #finish}):
 * the answers steadied over time (the sun's, the bounced light's, and the lamps', by {@link #steadyLampShadows}), with
 * whatever the renderer has between the two that does not read them; and the late rays ({@link #traceLate}), sent where
 * the game draws its blended terrain, for what was drawn over the terrain and for the nearest water and glass.
 * <p>
 * What a frame's rays made is read through this class by the passes that come after them: whether there are answers at
 * all ({@link #tracedLight}), the textures to bind ({@link #bindForLighting}, {@link #sunMap}, {@link #lateRays}), and
 * their numbers in the frame's block ({@link #putUniforms}). The pictures only the rays use are made the first frame they
 * are wanted, at the G-buffer's size, and let go of with the G-buffer and when there is no tracer ({@link #closeTargets}).
 */
final class FrameRays {
	/** The share of its lamps' light below which a lamp is faint at a pixel, asked in turn at the setting "Faint in Turn" (trace.LampKeeping's FAINT_SHARE). */
	static final float FAINT_LAMPS_SHARE = 0.02f;

	/** What the rays ask of the renderer. */
	interface Frame {
		/** Finds the blended sections in view (or keeps those found already this frame for the view); whether there are any. */
		boolean gatherBlended(TerrainRenderer.View view);

		/** Draws the blended sections found, into a target, not counted among the sections the frame drew. */
		void drawBlendedUncounted(GpuFramebuffer target, GpuProgram program, List<TextureBinding> textures);

		/** The game's texture behind a handle: the block atlas, or the lightmap. */
		GpuTexture texture(long handle, boolean isAtlas);

		/** The pack's normal and specular maps, laid out as the block atlas is. */
		GpuTexture normalAtlas();

		GpuTexture specularAtlas();

		/** The view-projection without this frame's jitter. */
		Matrix4fc steady(TerrainRenderer.View view);
	}

	private final GfxDevice device;
	private final GbufferTargets targets;
	private final FrameUniforms block;
	private final GpuBuffer uniforms;
	private final ChosenLights lights;
	private final SunShadowMaps shadows;
	private final MovingStructures structures;
	private final StageTimings timings;
	private final GpuSampler atlasSampler, layerSampler, lightmapSampler;
	private final Frame frame;
	// The rays' passes: the frame's depth where the tracer reads it (trace/depth.comp), the mirrored rays' starts
	// (trace/mirror.comp) and water's surface for them (trace/water.frag), the sun's answer and the bounced light steadied
	// over time (trace/denoise.frag, trace/bounce.frag, or trace/bounce.comp with BOUNCE_TILE); with light sources, the
	// lamps' traced shadows steadied over time and their reach kept aside for the light in the air, in one pass
	// (trace/lamps.comp); the late rays' starts (trace/late.comp) and where the water and glass are for them
	// (trace/seethrough.frag); and the sun's traced maps made into depth textures (trace/sunmap.frag).
	private GpuProgram traceBounceProgram, traceDenoiseProgram, traceMirrorProgram, traceWaterProgram, traceDepthProgram,
		traceLateProgram, seeThroughProgram, sunMapProgram;
	/**
	 * The lamps' pass (trace/lamps.comp) as it is used now: built with STEADY on the shared steadying, from the file as it
	 * was before it otherwise. Each made the first time it is wanted and kept, so switching the denoiser back and forth
	 * compiles nothing again.
	 */
	private GpuProgram traceLampsProgram, traceLampsPlainProgram, traceLampsSharedProgram;
	/**
	 * The sun's, the bounced light's and the lamps' separate passes built with RAW, which keep nothing from frame to frame,
	 * used while DLSS Ray Reconstruction denoises in their place (RawRays); made the first time it runs, and kept. Whether
	 * they are used this frame, decided as it begins.
	 */
	private GpuProgram rawDenoiseProgram, rawBounceProgram, rawLampsProgram, rawMirrorProgram;
	private boolean raw;
	private final GlslPreprocessor.SourceLoader shaders;
	/** The bounced light gathered by groups (trace/bounce.comp), made only with BOUNCE_TILE; null otherwise. */
	private GpuProgram traceBounceTileProgram;
	/**
	 * The shared steadying's passes, while a signal is steadied on it ({@link #shared}), null otherwise: the sun's
	 * (trace/steady_sun.comp, SHARED_SUN), the bounced light's (trace/bounce.comp with STEADY, SHARED_BOUNCE), and the
	 * distance picture next frame's steadying reads (trace/steady_distance.frag), used only where the sun's pass does not
	 * write that picture itself (without SHARED_SUN).
	 */
	private GpuProgram steadySunProgram, steadyBounceProgram, steadyDistanceProgram;
	/** The shared steadying's passes once made (each the first time the setting wants it), kept while the setting is off. */
	private GpuProgram madeSteadySun, madeSteadyBounce, madeSteadyDistance;
	/**
	 * Whether the pictures and passes are for the shared steadying now ({@link SharedSteadying}): set as the renderer is
	 * made and whenever the setting changes, at the start of a frame ({@link #frameBegun}).
	 */
	private boolean shared;
	/**
	 * The distance pictures: how far ahead of the camera each pixel's surface was, made in each frame's steadying for the
	 * next frame's, which reads what was kept only where last frame's surface was this one. With the sun on the shared
	 * steadying (SHARED_SUN) its pass writes this turn's beside its own pictures, from the distances it works out anyway,
	 * and the passes after it read the other turn's, last frame's: two that turn about with the sun's (about 66 MB at
	 * 3840x2160). Otherwise one, drawn by trace/steady_distance.frag once every pass has read last frame's (about 33 MB).
	 * Made with the rays' other pictures while the shared steadying is used.
	 */
	private final GpuTexture[] lastAhead = new GpuTexture[2];
	private final GpuFramebuffer[] lastAheadTarget = new GpuFramebuffer[2];
	/** Whether the sun's steadied picture in the other turn, and the distance picture, were made last frame, for the shared steadying to build on. */
	private boolean sunKept;
	/**
	 * Whether the bounced light was gathered this frame (into this turn's picture), and whether it was last frame (so the
	 * other turn's is there for the shared steadying to build on).
	 */
	private boolean bounceGathered, bounceKept;
	/** The tracer, when one is set (setTracer), and whether it has failed (traced shadows are then off until one is set again). */
	private SunTracer sunTracer;
	private boolean tracerFailed;
	private GpuTexture tracedLight;
	private final float[] tracerLights = new float[63 * 4];
	private GpuTexture tracerAtlas, tracedMirror, waterDepth, waterDepthBuffer;
	private GpuFramebuffer waterDepthTarget;
	/**
	 * Which way the nearest see-through surface at each pixel mirrors, where it is given a mirrored late ray
	 * (GlassMirrors; shaders/trace/seethrough.frag's second picture), drawn beside the see-through depth in a
	 * target of its own that shares that depth's pictures. Made the first frame it is wanted (about 33 MB at 3840x2160),
	 * and let go of with the rays' other pictures.
	 */
	private GpuTexture mirrorWays;
	private GpuFramebuffer mirrorWaysTarget;
	/**
	 * The traced sun's shadow steadied over time: two pictures, this frame's made from the last's, turn about; and beside
	 * each, in the same target, the colour stained glass gave the sun's light, steadied with it (trace/denoise.frag).
	 */
	private final GpuTexture[] steadySun = new GpuTexture[2], steadyTint = new GpuTexture[2];
	private final GpuFramebuffer[] steadySunTarget = new GpuFramebuffer[2];
	private int steadyTurn;
	/**
	 * Whether the sun's edge ray is left out where its shadow was settled last frame (review RT-A5): the start of a pixel's
	 * rays (trace/depth.comp) is marked where last frame's steadying (trace/denoise.frag) found every answer within two
	 * pixels of where it was agreeing on wholly lit or wholly dark, and the tracer then sends the ray to the middle of the
	 * sun's disc alone. The same picture standing still; a shadow moving onto settled ground has its edge's outer part found a
	 * frame or two late. On by default; {@code -Daetheris.settledSunRays=false} sends the edge ray everywhere as before. Read
	 * once. And whether the steadied picture the starts would read was made last frame, at this size.
	 */
	static final boolean SETTLED_SUN_RAYS = Boolean.parseBoolean(System.getProperty("aetheris.settledSunRays", "true"));
	/**
	 * For measuring only, never for playing (batch 14, 14.0): the tracer is told of no lamps, so the frame's rays send no
	 * lamp ray at all, and what the lamps' rays cost is the difference from a run without it. The lamps then light as if
	 * nothing stood in their way, or not at all where their steadied share is read, so the picture is wrong while it is on.
	 * Off by default; {@code -Daetheris.devNoLampRays=true}, or the dev remote's {@code prop aetheris.devNoLampRays true},
	 * turns it on. Read every frame.
	 */
	static boolean noLampRays() {
		return Boolean.getBoolean("aetheris.devNoLampRays");
	}
	private boolean sunSteadied;
	/**
	 * Whether bounced light is gathered by groups of 16 by 16 pixels that read their patches once into shared memory
	 * (trace/bounce.comp; review RT-A11), where trace/bounce.frag reads 75 texels at every pixel. The same arithmetic in
	 * the same order, but not proven the same to the bit: the fragment pass takes its place on the screen from the
	 * full-screen triangle's interpolation where the compute pass works it out from the pixel, the driver turns a fragment's
	 * output into half floats where the compute pass's store does, and the compiler may fuse the sums differently in the
	 * two stages; any of these can move the last bit of a pixel now and then. So off by default until stills taken with it
	 * on and off match exactly; {@code -Daetheris.bounceTile=true} turns it on. Read once.
	 */
	static final boolean BOUNCE_TILE = Boolean.getBoolean("aetheris.bounceTile");
	/**
	 * The shared steadying (batch 14, item 10; lib/steady.glsl): the traced answers steadied over time on one set of
	 * rules, where each pass had its own. Last frame's place is found through the motion matrices, so the answers are
	 * steadied with screen reflections off too (the old passes kept nothing then); what was kept is read only where last
	 * frame's surface was this one (a distance picture made in each frame, lastAhead), so nothing trails behind
	 * an edge that moved; and each pixel counts the frames it has been steadied for, taking all of this frame's answer at
	 * first and its signal's own rate once it has a past. The picture changes, most in motion, so off by default: the
	 * setting Denoiser ({@link SharedSteadying}) switches it, at any frame. With it on each signal is built on it, each of
	 * which can be kept on its old pass by its own switch: the sun's shadow and colour
	 * ({@code -Daetheris.sharedSteadying.sun=false}, SHARED_SUN), the bounced light
	 * ({@code -Daetheris.sharedSteadying.bounce=false}, SHARED_BOUNCE), and the lamps' shadows
	 * ({@code -Daetheris.sharedSteadying.lamps=false}, SHARED_LAMPS). Those three read once.
	 */
	/**
	 * Whether the sun's shadow and colour are steadied on the shared steadying (trace/steady_sun.comp, item 10a) in place of
	 * trace/denoise.frag: on the shared steadying, unless {@code -Daetheris.sharedSteadying.sun=false}. Its shadow is then
	 * kept with the pixel's age beside it, two half floats where it was one float; what the lighting and next frame's
	 * starts read of the two pictures is as it was. Read once.
	 */
	static final boolean SHARED_SUN = Boolean.parseBoolean(System.getProperty("aetheris.sharedSteadying.sun", "true"));

	private boolean steadySunShared() {
		return shared && SHARED_SUN;
	}
	/**
	 * Whether the bounced light is steadied on the shared steadying (trace/bounce.comp built with STEADY, item 10b) in
	 * place of trace/bounce.frag's rules: what was kept read only on the same surface (no glow left behind an edge that
	 * moved), the pixel's age in alpha, and what was kept held to this frame's light round the pixel, its mean and one and
	 * a half times its spread. Gathered by groups whatever BOUNCE_TILE says. On the shared steadying, unless
	 * {@code -Daetheris.sharedSteadying.bounce=false}. Read once.
	 */
	static final boolean SHARED_BOUNCE = Boolean.parseBoolean(System.getProperty("aetheris.sharedSteadying.bounce", "true"));

	private boolean steadyBounceShared() {
		return shared && SHARED_BOUNCE;
	}
	/**
	 * Whether the lamps' shadows are steadied on the shared steadying (trace/lamps.comp built with STEADY, item 10c) in
	 * place of their own keeping: this frame's share and its bounds as before (the bounds from the 5 by 5, LMP18), but what
	 * was kept found through the motion matrices alone and read only where last frame's surface was this one, so the pools
	 * of lamplight at a pillar's edge do not take the pillar's shadow in motion; and each pixel's age kept in a picture of
	 * its own (steadyLampAge, eight bits a pixel, two that turn about: about 16 MB at 3840x2160), taking 1 / age of this
	 * frame's share, never less than 0.15. The steadied picture the lighting reads is as it was. On the shared steadying,
	 * unless {@code -Daetheris.sharedSteadying.lamps=false}. Read once.
	 */
	static final boolean SHARED_LAMPS = Boolean.parseBoolean(System.getProperty("aetheris.sharedSteadying.lamps", "true"));

	private boolean steadyLampsShared() {
		return shared && SHARED_LAMPS;
	}
	/** Bounced light gathered over time, likewise two pictures turn about; and how strong it is (0 for none). */
	private final GpuTexture[] gatheredBounce = new GpuTexture[2];
	private final GpuFramebuffer[] gatheredBounceTarget = new GpuFramebuffer[2];
	private boolean bounceTraced;
	/**
	 * The lamps' traced shadows steadied over time (shaders/trace/lamps.comp): for each pixel lit by lamps that rays are
	 * asked about, the share of their direct light that arrives, in red, green and blue. Two pictures that turn about with
	 * the sun's (steadyTurn), made when first wanted (rays on, light sources in use) and let go of with the G-buffer.
	 * Whether this frame's has been made, for the lighting pass to read; and whether the one made in the frame before is
	 * in the other picture, for this frame's to build on.
	 */
	private final GpuTexture[] steadyLamps = new GpuTexture[2];
	private final GpuFramebuffer[] steadyLampsTarget = new GpuFramebuffer[2];
	/**
	 * On the shared steadying (SHARED_LAMPS), how many frames each pixel of the steadied pictures has been steadied for,
	 * beside each of them: made and let go of with them, null otherwise. Never cleared (a whole number is never no number,
	 * and the pass reads an age only as far as lamps lit the texel, which a cleared steadied picture says none did).
	 */
	private final GpuTexture[] steadyLampAge = new GpuTexture[2];
	private boolean lampsSteadied, lampsKept;
	/**
	 * Whether this frame's lamps (those rays are asked about) can light no pixel of the screen at all (LampReach): the
	 * pass is not run, and the lighting pass is told that no pixel has a steadied share, without reading any.
	 */
	private boolean lampsNowhere;
	/** Where the lamps can light anything this frame, worked out on the CPU (the pass runs only there). */
	private final LampReach lampReach = new LampReach();
	/**
	 * For each of the two steadied pictures, the rectangle outside which it holds nothing (LampReach's form): the pass puts
	 * back to nothing what it held outside this frame's rectangle before writing anything else.
	 */
	private final int[][] steadyLampsHeld = {LampReach.none(), LampReach.none()};
	/** The pass's rectangles (trace/lamps.comp's LampsRegion), and those numbers as they are sent. */
	private GpuBuffer lampsRegion;
	private final ByteBuffer lampsRegionBytes = ByteBuffer.allocateDirect(8 * Integer.BYTES).order(ByteOrder.nativeOrder());
	/**
	 * The lamps' reach as the light in the air reads it (shaders/trace/lamps.comp), at the light in the air's size: kept
	 * aside after the frame's rays, since by the time the light in the air is drawn the late rays have taken the tracer's
	 * image over. Made when first wanted (rays, light sources and the light in the air in use); whether made this frame.
	 */
	private GpuTexture airLamps;
	private boolean airLampsMade;
	/**
	 * This frame's half of the lamps (RendererSettings.tracedLampRays; docs/phases/15-cost-of-the-frames-rays.md), 0 or 1,
	 * or -1 where every lamp was asked about (or nothing was traced); and the frames counted for the turn.
	 */
	private int lampsHalf = -1, rayTurns;
	private final float[] mirrorLight = new float[11];
	private int tracerAtlasWidth, tracerAtlasHeight;
	/**
	 * The late rays' answers, when they were sent this frame (SunTracer.traceLate): the sun as rays found it for what the
	 * game and other mods drew over the terrain, and for the nearest water or glass at each pixel, read by the passes that
	 * light those. Null when none were sent this frame.
	 */
	private GpuTexture lateRays;
	/** Whether the late rays' sending this frame gathered the blended sections in view already, for the blended pass to use. */
	private boolean lateGathered;
	/** Where trace/late.comp says it stored starts, for a tracer that keeps no such buffer (SunTracer.lateGroups); made when first needed. */
	private GpuBuffer lateGroupsUnused;
	/**
	 * The sun's maps as the tracer traced them this frame (SunTracer.sunMaps), made into depth textures the shadow-map code
	 * reads as it reads the drawn maps, and read in their place by what reads the world from the sun's side: the light in
	 * the air, the hand, and whatever has no traced answer of its own on the screen. Read only while tracedMapsMade says
	 * this frame's are in them.
	 */
	private final GpuTexture[] tracedMaps = new GpuTexture[2];
	private final GpuFramebuffer[] tracedMapTargets = new GpuFramebuffer[2];
	private boolean tracedMapsMade;
	/**
	 * Whether the sun's maps are traced only when they can have changed (review RT-A3): they were traced every frame, two
	 * maps of 1024 by 1024 texels, a ray each, and filled into their depth textures, whether or not anything had changed.
	 * With it, a frame whose maps would be the last made, texel for texel, keeps those: the same maps' views (so the same
	 * light, maps' size and grid), the camera at the very same place, and nothing those rays can meet changed since,
	 * terrain, moving structures, block entities, parts, far terrain or the textures' holes, nor a structure left waiting to
	 * be built (SunTracer.sceneChanges; the entities, which those rays pass, aside). The camera must stand quite still, as
	 * far terrain's clear circle and the rays' starts are measured from it: it saves the maps' rays and fills on the frames
	 * between the sun's ticks while the camera and the scene stand still, and nothing while either moves. Off by default
	 * ({@code -Daetheris.sunMapsWhenChanged=true} to have it), the maps traced every frame as before: whether every way
	 * the scene changes is counted is reasoned from the code, not seen. Read once.
	 */
	static final boolean SUN_MAPS_WHEN_CHANGED = Boolean.parseBoolean(System.getProperty("aetheris.sunMapsWhenChanged", "false"));
	/**
	 * What the traced maps now in their textures were traced from (SUN_MAPS_WHEN_CHANGED): the maps' views, the camera, the
	 * light, and the tracer's count of the scene's changes; and the same for the maps asked for this frame, until they are
	 * made. Whether the textures hold maps so known, and whether this frame keeps them.
	 */
	private final float[] madeViews = new float[32], askedViews = new float[32];
	private final double[] madeCamera = new double[3], askedCamera = new double[3];
	private final float[] madeLight = new float[3], askedLight = new float[3];
	private long madeScene, askedScene = -1;
	private boolean madeKnown, mapsKept;
	/**
	 * What {@link #trace} leaves {@link #finish} to do once OpenGL has waited for the rays (review VK5): whether there is
	 * anything to do at all (the rays answered), the buffer the sun's maps were traced into (null for none), the mirror
	 * image when bounced light was traced from it, whether bounced light is wanted at all, and whether the lamps' steadied
	 * picture was made the frame before.
	 */
	private boolean finishOwed;
	private GpuBuffer mapsToMake;
	private GpuTexture bounceSource;
	private boolean bounceWanted, lampsLastFrame;
	private final float[] mapViews = new float[32];
	private final Matrix4f mapView = new Matrix4f();

	FrameRays(GfxDevice device, GlslPreprocessor.SourceLoader shaders, GbufferTargets targets, FrameUniforms block, ChosenLights lights, SunShadowMaps shadows,
		MovingStructures structures, StageTimings timings, GpuSampler atlasSampler, GpuSampler layerSampler, GpuSampler lightmapSampler, Frame frame) {
		this.device = device;
		this.targets = targets;
		this.block = block;
		this.uniforms = block.buffer;
		this.lights = lights;
		this.shadows = shadows;
		this.structures = structures;
		this.timings = timings;
		this.atlasSampler = atlasSampler;
		this.layerSampler = layerSampler;
		this.lightmapSampler = lightmapSampler;
		this.frame = frame;
		this.shaders = shaders;
		shared = SharedSteadying.on() && !RawRays.on();
	}

	/** Whether the rays' passes have been made: they are made with the first tracer, and never by a game that has none. */
	private boolean passesMade;

	/**
	 * Makes the rays' passes, in the order and with the text they were made in when every game made them at its start: a
	 * game without a tracer (Aetheris - OpenGL, or a card that cannot trace) compiles none of them.
	 */
	private void makePasses() {
		passesMade = true;
		traceBounceProgram = program(shaders, "trace/bounce", "lib/fullscreen.vert", "trace/bounce.frag");
		traceBounceTileProgram = BOUNCE_TILE
			? device.createProgram(ProgramDesc.compute("trace/bounce, by groups", GlslPreprocessor.process("trace/bounce.comp", shaders, Map.of()).source()))
			: null;
		traceDenoiseProgram = program(shaders, "trace/denoise", "lib/fullscreen.vert", "trace/denoise.frag");
		useSteadying(shared);
		traceMirrorProgram = device.createProgram(ProgramDesc.compute("trace/mirror",
			GlslPreprocessor.process("trace/mirror.comp", shaders, Map.of()).source()));
		// (the terrain's blended vertex shader as the terrain builds it, living water and all: with its flow written into the
		// water's material, the shader without it took the flow for the distance from the shore, and moved the surface the
		// mirrors start from otherwise than the water drawn)
		traceWaterProgram = terrainVertexProgram(shaders, "trace/water", "trace/water.frag");
		traceDepthProgram = device.createProgram(ProgramDesc.compute("trace/depth",
			GlslPreprocessor.process("trace/depth.comp", shaders, Map.of()).source()));
		traceLateProgram = device.createProgram(ProgramDesc.compute("trace/late", GlslPreprocessor.process("trace/late.comp", shaders, Map.of()).source()));
		seeThroughProgram = terrainVertexProgram(shaders, "trace/see-through", "trace/seethrough.frag");
		sunMapProgram = device.createProgram(ProgramDesc.graphics("trace/sun map", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("trace/sunmap.frag", shaders, Map.of("MAP_SIZE", Integer.toString(SunTracer.SUN_MAP_SIZE), "MAP_DEPTH", Float.toString(2 * SunShadowMaps.SHADOW_DEPTH)))
				.source()));
		choosePasses();
	}

	/** The passes that go with ray reconstruction's raw answers, made when first wanted, and the lamps' pass for the separate steadying. */
	private void choosePasses() {
		if (raw && rawDenoiseProgram == null) {
			Map<String, String> defines = Map.of("RAW", "");
			rawDenoiseProgram = program(shaders, "trace/denoise, raw", "lib/fullscreen.vert", "trace/denoise.frag", defines);
			rawBounceProgram = program(shaders, "trace/bounce, raw", "lib/fullscreen.vert", "trace/bounce.frag", defines);
			rawLampsProgram = device.createProgram(ProgramDesc.compute("trace/lamps, raw", GlslPreprocessor.process("trace/lamps.comp", shaders, defines).source()));
			// (the mirrored rays' starts, each smooth block's ray spread by its roughness for ray reconstruction to average)
			rawMirrorProgram = device.createProgram(ProgramDesc.compute("trace/mirror, raw", GlslPreprocessor.process("trace/mirror.comp", shaders, defines).source()));
		}
		// (the separate steadying's lamps pass, or the same built with RAW)
		if (!shared)
			traceLampsProgram = raw ? rawLampsProgram : traceLampsPlainProgram;
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment) {
		return program(shaders, name, vertex, fragment, Map.of());
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment, Map<String, String> defines) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process(vertex, shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, defines).source()));
	}

	/** A program drawn with the terrain's blended vertex shader (terrain/forward.vert), built as TerrainRenderer builds it. */
	private GpuProgram terrainVertexProgram(GlslPreprocessor.SourceLoader shaders, String name, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process("terrain/forward.vert", shaders, TerrainRenderer.withLivingWater(Map.of())).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/** The tracer, or null for none. */
	SunTracer tracer() {
		return sunTracer;
	}

	/** Whether there is a tracer that has not failed: rays will be asked for this frame. */
	boolean usable() {
		return sunTracer != null && !tracerFailed;
	}

	/**
	 * Whether this frame's rays may be taken back some way after they are handed over (SunTracer.answersLater): the
	 * renderer then gives OpenGL, between {@link #trace} and {@link #finish}, work that does not depend on them.
	 */
	boolean answersLater() {
		return usable() && sunTracer.answersLater();
	}

	/**
	 * Sets, or with null takes away, the tracer, closing the one there was: nothing of the old tracer's is read again, and
	 * the pictures only the rays use go (with a new tracer they are made again when first wanted).
	 */
	void setTracer(SunTracer tracer) {
		if (sunTracer != null)
			sunTracer.close();
		sunTracer = tracer;
		if (tracer != null && !passesMade)
			makePasses();
		tracedLight = null;
		tracerAtlas = null;
		tracerFailed = false;
		lateRays = null;
		tracedMapsMade = false;
		madeKnown = false;
		mapsKept = false;
		finishOwed = false;
		mapsToMake = null;
		bounceSource = null;
		// (no rays, nothing to steady: the lamps' pictures go, and the rays' other pictures; with a new tracer they are made
		// again when first wanted)
		closeSteadyLamps();
		closeTracedTargets();
	}

	/**
	 * The block atlas was stitched again: the tracer's copy of it is taken again at the next trace, or rays would test
	 * cutout quads against the old layout at the new meshes' places (review TR2).
	 */
	void atlasRemade() {
		tracerAtlas = null;
	}

	/** A new frame: no late rays have been sent in it. */
	void frameBegun() {
		lateRays = null;
		// (the setting Denoiser changed: the steadied pictures are made again for the other steadying, from no past)
		// (and while ray reconstruction denoises in the engine's place, the separate steadying, which passes the raw answers
		// through: RawRays)
		raw = RawRays.on();
		boolean wanted = SharedSteadying.on() && !raw;
		if (wanted != shared) {
			closeTargets();
			if (passesMade)
				useSteadying(wanted);
			else
				shared = wanted;
		}
		if (passesMade)
			choosePasses();
	}

	/** Whether the rays are steadied on the shared steadying now. */
	boolean sharedSteadying() {
		return shared;
	}

	/**
	 * The passes for one steadying or the other, each made the first time it is wanted (the pictures, sized for it, are
	 * made as the next frame's rays need them).
	 */
	private void useSteadying(boolean on) {
		shared = on;
		boolean sun = steadySunShared(), bounce = steadyBounceShared(), lamps = steadyLampsShared();
		if (sun && madeSteadySun == null)
			madeSteadySun = device.createProgram(ProgramDesc.compute("trace/steady sun", GlslPreprocessor.process("trace/steady_sun.comp", shaders, Map.of()).source()));
		if (bounce && madeSteadyBounce == null)
			madeSteadyBounce = device.createProgram(ProgramDesc.compute("trace/steady bounce", GlslPreprocessor.process("trace/bounce.comp", shaders, Map.of("STEADY", "")).source()));
		boolean distance = !sun && (bounce || lamps);
		if (distance && madeSteadyDistance == null)
			madeSteadyDistance = program(shaders, "trace/steady distance", "lib/fullscreen.vert", "trace/steady_distance.frag");
		steadySunProgram = sun ? madeSteadySun : null;
		steadyBounceProgram = bounce ? madeSteadyBounce : null;
		steadyDistanceProgram = distance ? madeSteadyDistance : null;
		// (on the shared steadying, built with STEADY; otherwise from the file as it was before it)
		if (lamps && traceLampsSharedProgram == null)
			traceLampsSharedProgram = device.createProgram(ProgramDesc.compute("trace/lamps, steadied on the shared steadying",
				GlslPreprocessor.process("trace/lamps.comp", shaders, Map.of("STEADY", "")).source()));
		if (!lamps && traceLampsPlainProgram == null)
			traceLampsPlainProgram = device.createProgram(ProgramDesc.compute("trace/lamps", GlslPreprocessor.process("trace/lamps.comp", shaders, Map.of()).source()));
		traceLampsProgram = lamps ? traceLampsSharedProgram : traceLampsPlainProgram;
	}

	/** This frame's answer for the sun's light on solid terrain, or null when no rays were sent this frame (or they failed). */
	GpuTexture tracedLight() {
		return tracedLight;
	}

	/** This frame's mirrored rays' answers, or null when none were sent. */
	GpuTexture tracedMirror() {
		return tracedMirror;
	}

	/** Whether bounced light was traced and gathered this frame. */
	boolean bounceTraced() {
		return bounceTraced;
	}

	/**
	 * Whether this frame has traced answers and the sun's maps traced by rays: known as soon as the rays are handed over
	 * ({@link #trace}), the maps being made from what they traced once OpenGL has waited for them ({@link #finish}).
	 */
	boolean answered() {
		return tracedLight != null && (tracedMapsMade || mapsToMake != null || mapsKept);
	}

	/** The late rays' answers this frame, or null when none were sent. */
	GpuTexture lateRays() {
		return lateRays;
	}

	/** Water's surface as the mirrored and late rays drew it (made with the rays' other pictures). */
	GpuTexture waterDepth() {
		return waterDepth;
	}

	/** Whether the lamps' reach was kept aside for the light in the air this frame, and where. */
	boolean airLampsMade() {
		return airLampsMade;
	}

	GpuTexture airLamps() {
		return airLamps;
	}

	/**
	 * Whether the late rays' sending this frame gathered the blended sections in view already, for the blended pass to use;
	 * asked once, by the blended pass, and not again until the late rays are next sent.
	 */
	boolean takeLateGathered() {
		boolean gathered = lateGathered;
		lateGathered = false;
		return gathered;
	}

	/**
	 * This frame's rays, handed over: the frame's depth is drawn where the tracer reads it, the mirrored rays' starts
	 * where it reads them, and the tracer is asked. What they answer is not read here: {@link #finish} waits for it and
	 * makes from it what the lighting pass reads. Whether there are answers, and which (tracedLight, tracedMirror,
	 * bounceTraced, answered), is known from here on; the textures are read only after {@link #finish}.
	 */
	void trace(TerrainRenderer.View view, RendererSettings settings, boolean layerShown) {
		tracedLight = null;
		tracedMirror = null;
		bounceTraced = false;
		tracedMapsMade = false;
		mapsKept = false;
		finishOwed = false;
		mapsToMake = null;
		bounceSource = null;
		lampsHalf = -1;
		// (what the lamps' steadying made last frame is there to build on only if it was made last frame)
		lampsLastFrame = lampsSteadied;
		// (and whether what the shared steadying kept of the sun, and of the bounced light, is last frame's, to build on)
		sunKept = sunSteadied;
		bounceKept = bounceGathered;
		bounceGathered = false;
		// (likewise the sun's: what it said is read where the starts are stored, review RT-A5)
		boolean sunLastFrame = sunSteadied && SETTLED_SUN_RAYS;
		sunSteadied = false;
		lampsSteadied = false;
		lampsNowhere = false;
		airLampsMade = false;
		if (sunTracer == null || tracerFailed) {
			// (no rays will be sent until a tracer is set again, which makes them afresh: nothing is to be steadied)
			closeTracedTargets();
			return;
		}
		if (!shadows.active() || !settings.engineLighting() || layerShown || targets.gbuffer == null)
			return;
		try {
			GpuTexture image = sunTracer.depthImage(targets.width, targets.height);
			if (image == null)
				return;
			ensureTracedTargets();
			// (stored by a compute shader, not drawn: shaders/trace/depth.comp says why; with last frame's steadied sun, which
			// says where the sun's edge ray may be left out, the pass's number telling it whether that may be read)
			block.sendPass(sunLastFrame ? 1 : 0);
			device.dispatchCompute(traceDepthProgram, List.of(),
				List.of(new TextureBinding(TextureUnits.TraceDepth.SOURCE, targets.depthCopy, layerSampler),
					new TextureBinding(TextureUnits.TraceDepth.NORMALS, targets.normal, layerSampler),
					new TextureBinding(TextureUnits.TraceDepth.MATERIAL, targets.material, layerSampler),
					new TextureBinding(TextureUnits.TraceDepth.SETTLED, steadyTint[steadyTurn], layerSampler)),
				List.of(new ImageBinding(0, image, 0)), uniforms,
				(sunTracer.imageExtent(image)[0] + 7) / 8, (sunTracer.imageExtent(image)[1] + 7) / 8, 1);
			// the block atlas, for rays to read where quads have holes: sent when it is first seen and when it is made again
			GpuTexture blocks = frame.texture(view.atlasHandle(), true);
			if (blocks != tracerAtlas || blocks.width() != tracerAtlasWidth || blocks.height() != tracerAtlasHeight) {
				tracerAtlas = blocks;
				tracerAtlasWidth = blocks.width();
				tracerAtlasHeight = blocks.height();
				ByteBuffer pixels = ByteBuffer.allocateDirect(blocks.width() * blocks.height() * 4).order(ByteOrder.nativeOrder());
				device.readTexture(blocks, 0, pixels);
				// (with where its textures lie, for the tracer's opacity micromaps where they are in use: AtlasRegions)
				sunTracer.setAtlas(pixels, blocks.width(), blocks.height(), AtlasRegions.forAtlas(blocks.width(), blocks.height()));
			}
			// (none at all while measuring without them: noLampRays)
			int lit = noLampRays() ? 0 : Math.min(lights.lightCount, 63);
			for (int i = 0; i < lit; i++) {
				tracerLights[i * 4] = (float) (lights.lightPlace[i * 3] - view.cameraX());
				tracerLights[i * 4 + 1] = (float) (lights.lightPlace[i * 3 + 1] - view.cameraY());
				tracerLights[i * 4 + 2] = (float) (lights.lightPlace[i * 3 + 2] - view.cameraZ());
				// A light from outside whose maker asked that terrain not stop it is given no reach, and is sent no ray: no pass
				// reads its answer (the lighting pass, the lamps' steadying and the light in the air all take it as reaching
				// everywhere), and its rays were the frame's for nothing. (docs/phases/15-cost-of-the-frames-rays.md)
				tracerLights[i * 4 + 3] = AddedLights.shadowless(lights.lightLook[i * 4 + 3]) ? 0 : lights.lightLook[i * 4];
			}
			// Mirrored rays, for still water and smooth blocks. Water is not in the G-buffer, so its surface is drawn first,
			// depth only, to say where those rays begin.
			boolean mirroring = settings.tracedReflections() && settings.reflections(), bouncing = settings.tracedBounce() > 0;
			GpuTexture mirror = mirroring || bouncing ? sunTracer.mirrorImage() : null;
			if (mirror != null) {
				device.clearColor(waterDepthTarget, 0, 1, 0, 0, 0);
				device.clearDepth(waterDepthTarget, 1);
				boolean blended = frame.gatherBlended(view);
				// (not counted among the sections drawn: they are drawn for the picture later)
				if (mirroring && blended)
					frame.drawBlendedUncounted(waterDepthTarget, traceWaterProgram, List.of());
				// (the pass's number tells the shader whether mirrored rays are wanted, or the image only cleared for bounced light)
				block.sendPass(mirroring ? 1 : 0);
				device.dispatchCompute(raw ? rawMirrorProgram : traceMirrorProgram, List.of(),
					List.of(new TextureBinding(TextureUnits.TraceMirror.SOURCE, targets.depthCopy, layerSampler),
						new TextureBinding(TextureUnits.TraceMirror.NORMALS, targets.normal, layerSampler),
						new TextureBinding(TextureUnits.TraceMirror.MATERIAL, targets.material, layerSampler),
						new TextureBinding(TextureUnits.TraceMirror.WATER, waterDepth, layerSampler)),
					List.of(new ImageBinding(0, mirror, 0)), uniforms, (sunTracer.imageExtent(mirror)[0] + 7) / 8, (sunTracer.imageExtent(mirror)[1] + 7) / 8, 1);
				for (int i = 0; i < 3; i++) {
					mirrorLight[i] = block.bytes.getFloat(FrameUniforms.SUN_COLOR + i * 4);
					mirrorLight[3 + i] = block.bytes.getFloat(FrameUniforms.SKY_COLOR + i * 4);
					mirrorLight[6 + i] = block.bytes.getFloat(FrameUniforms.FOG_COLOR + i * 4);
				}
				mirrorLight[9] = view.daylight();
				mirrorLight[10] = (mirroring ? 1 : 0) + (bouncing ? 2 : 0);
			}
			// the sun's maps, traced with this frame's rays from the drawn maps' own views, for what reads them
			for (int i = 0; i < 2; i++)
				shadows.matrix(i).invert(mapView).get(mapViews, i * 16);
			// (or, where nothing they show can have changed, those made last kept: SUN_MAPS_WHEN_CHANGED)
			boolean keep = keepMaps(view);
			GpuBuffer maps = keep ? null : sunTracer.sunMaps(mapViews, 2 * SunShadowMaps.SHADOW_DEPTH);
			sunTracer.setBentLight(settings.tracedRefraction());
			// (half the lamps at each pixel where so set, the half changing every frame: the lighting pass and the lamps'
			// steadying are told which, uRayShares and the lamps' region)
			int half = settings.tracedLampRays() >= 2 ? rayTurns++ & 1 : -1;
			sunTracer.setRayShares(half < 0 ? 0 : 1 + half, settings.tracedBounceRays());
			sunTracer.setFaintLamps(settings.tracedFaintLamps() >= 2 ? FAINT_LAMPS_SHARE : 0);
			// (lava met by a mirrored ray drawn as it is seen straight, with TerrainRenderer.LAVA_IN_MIRRORS: its time and the look)
			sunTracer.setLava(block.bytes.getFloat(FrameUniforms.TIME), TerrainRenderer.LAVA_IN_MIRRORS ? block.bytes.getFloat(FrameUniforms.LOOK) : -1);
			// (the lights each cell of the grid lists, which alone the lighting reads there: review LMP4)
			lights.tellTracer(sunTracer, view);
			tracedLight = sunTracer.trace(view.cameraX(), view.cameraY(), view.cameraZ(), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK + 4), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK + 8), block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION),
				block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION + 4), block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION + 8), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION + 4), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION + 8), tracerLights, lit,
				mirror != null ? mirrorLight : null);
			lampsHalf = tracedLight != null ? half : -1;
			tracedMirror = tracedLight != null && mirroring ? mirror : null;
			bounceTraced = tracedLight != null && mirror != null && bouncing;
			// (the rest once OpenGL has waited for the rays: finish)
			finishOwed = tracedLight != null;
			mapsToMake = tracedLight != null ? maps : null;
			mapsKept = tracedLight != null && keep;
			bounceSource = bounceTraced ? mirror : null;
			bounceWanted = bouncing;
		} catch (RuntimeException e) {
			failed(e);
		}
	}

	/**
	 * This frame's rays, taken back: OpenGL waits for them (SunTracer.awaitRays), and what the passes after read is made
	 * from what they answered: the sun's traced maps, the sun's answer and the colour glass gave it steadied over time,
	 * the bounced light gathered, and the lamps' shadows steadied. To be called after every {@link #trace}, in the same
	 * frame, before anything reads what the rays made; what OpenGL was given between the two neither reads what they
	 * answer nor writes what they read (TerrainRenderer.drawOpaque). With nothing handed over, it does nothing.
	 */
	void finish(TerrainRenderer.View view, RendererSettings settings) {
		boolean owed = finishOwed;
		GpuBuffer maps = mapsToMake;
		boolean kept = mapsKept;
		GpuTexture bounced = bounceSource;
		finishOwed = false;
		mapsToMake = null;
		mapsKept = false;
		bounceSource = null;
		if (sunTracer == null)
			return;
		try {
			// (always: a tracer that failed after handing the rays over is still owed the wait)
			sunTracer.awaitRays();
			if (!owed || tracedLight == null || tracerFailed)
				return;
			if (maps != null) {
				makeTracedMaps(maps);
				madeTraced();
			} else if (kept) {
				// (last made, and what they show unchanged: SUN_MAPS_WHEN_CHANGED)
				tracedMapsMade = true;
			}
			// the sun's answer and the colour glass gave it, steadied over time (shaders/trace/denoise.frag, or
			// shaders/trace/steady_sun.comp on the shared steadying)
			steadyTurn ^= 1;
			// (on the shared steadying, the passes' number saying whether what each kept was made last frame: lib/steady.glsl)
			if (steadySunShared() || steadyDistanceProgram != null)
				block.sendPass((sunKept ? 1 : 0) | (bounceKept ? 2 : 0));
			timings.begin(TerrainRenderer.SUN_STEADY);
			if (steadySunProgram != null) {
				// on the shared steadying (SHARED_SUN), writing this turn's distance picture too
				device.dispatchCompute(steadySunProgram, List.of(), List.of(new TextureBinding(TextureUnits.SteadySun.TRACED, tracedLight, layerSampler),
					new TextureBinding(TextureUnits.SteadySun.DEPTH, targets.depthCopy, layerSampler),
					new TextureBinding(TextureUnits.SteadySun.KEPT, steadySun[steadyTurn ^ 1], layerSampler),
					new TextureBinding(TextureUnits.SteadySun.KEPT_TINT, steadyTint[steadyTurn ^ 1], layerSampler),
					new TextureBinding(TextureUnits.SteadySun.LAST_AHEAD, lastAhead(), layerSampler)), List.of(new ImageBinding(0, steadySun[steadyTurn], 0), new ImageBinding(1, steadyTint[steadyTurn], 0),
						new ImageBinding(2, lastAhead[steadyTurn], 0)),
					uniforms, (steadySun[steadyTurn].width() + 15) / 16, (steadySun[steadyTurn].height() + 15) / 16, 1);
			} else
				device.drawFullscreen(raw ? rawDenoiseProgram : traceDenoiseProgram, steadySunTarget[steadyTurn], List.of(new TextureBinding(TextureUnits.SteadySun.TRACED, tracedLight, layerSampler),
					new TextureBinding(TextureUnits.SteadySun.DEPTH, targets.depthCopy, layerSampler),
					new TextureBinding(TextureUnits.SteadySun.KEPT, steadySun[steadyTurn ^ 1], lightmapSampler),
					new TextureBinding(TextureUnits.SteadySun.KEPT_TINT, steadyTint[steadyTurn ^ 1], lightmapSampler)), uniforms);
			timings.end(TerrainRenderer.SUN_STEADY);
			sunSteadied = true;
			// (the bounced light's pictures are held only while it is gathered; switched on again, it starts from none, as
			// after a change of the frame's size)
			if (!bounceWanted)
				closeBounce();
			if (bounced != null) {
				ensureBounce();
				timings.begin(TerrainRenderer.BOUNCE_GATHER);
				List<TextureBinding> bounceTextures = List.of(new TextureBinding(TextureUnits.Bounce.TRACED, bounced, layerSampler),
					new TextureBinding(TextureUnits.Bounce.DEPTH, targets.depthCopy, layerSampler),
					new TextureBinding(TextureUnits.Bounce.KEPT, gatheredBounce[steadyTurn ^ 1], lightmapSampler),
					new TextureBinding(TextureUnits.Bounce.NORMALS, targets.normal, layerSampler));
				// (on the shared steadying, SHARED_BOUNCE; by groups that share their reads, with BOUNCE_TILE; or a pixel at
				// a time, as before)
				if (steadyBounceProgram != null) {
					List<TextureBinding> steadied = new java.util.ArrayList<>(bounceTextures);
					steadied.add(new TextureBinding(TextureUnits.Bounce.LAST_AHEAD, lastAhead(), layerSampler));
					device.dispatchCompute(steadyBounceProgram, List.of(), steadied, List.of(new ImageBinding(0, gatheredBounce[steadyTurn], 0)), uniforms,
						(gatheredBounce[steadyTurn].width() + 15) / 16, (gatheredBounce[steadyTurn].height() + 15) / 16, 1);
				} else if (traceBounceTileProgram != null && !raw)
					device.dispatchCompute(traceBounceTileProgram, List.of(), bounceTextures, List.of(new ImageBinding(0, gatheredBounce[steadyTurn], 0)), uniforms,
						(gatheredBounce[steadyTurn].width() + 15) / 16, (gatheredBounce[steadyTurn].height() + 15) / 16, 1);
				else
					device.drawFullscreen(raw ? rawBounceProgram : traceBounceProgram, gatheredBounceTarget[steadyTurn], bounceTextures, uniforms);
				timings.end(TerrainRenderer.BOUNCE_GATHER);
				bounceGathered = true;
			}
			// the lamps' answers, while they are still in the tracer's image: steadied for the lighting pass, and kept aside
			// for the light in the air, which is drawn after the late rays have taken the image over
			if (lights.lightCount > 0) {
				timings.begin(TerrainRenderer.LAMP_SHADOWS);
				steadyLampShadows(view, settings, lampsLastFrame);
				timings.end(TerrainRenderer.LAMP_SHADOWS);
			}
			// the distance picture next frame's shared steadying reads, once this frame's passes have read last frame's (the
			// lamps' last of them, SHARED_LAMPS); with SHARED_SUN the sun's pass wrote it, into this turn's
			if (steadyDistanceProgram != null) {
				timings.begin(TerrainRenderer.STEADY_DISTANCE);
				device.drawFullscreen(steadyDistanceProgram, lastAheadTarget[0], List.of(new TextureBinding(TextureUnits.SteadyDistance.DEPTH, targets.depthCopy, layerSampler)), uniforms);
				timings.end(TerrainRenderer.STEADY_DISTANCE);
			}
		} catch (RuntimeException e) {
			failed(e);
		}
	}

	/**
	 * Last frame's distance picture, which this frame's steadying passes read: the other turn's where the sun's pass writes
	 * this turn's (SHARED_SUN), the one drawn at the end of last frame otherwise.
	 */
	private GpuTexture lastAhead() {
		return steadySunShared() ? lastAhead[steadyTurn ^ 1] : lastAhead[0];
	}

	/** The rays failed: traced shadows stop until a tracer is set again, and the picture goes on with the shadow maps, which are still there. */
	private void failed(RuntimeException e) {
		tracerFailed = true;
		tracedLight = null;
		tracedMirror = null;
		finishOwed = false;
		mapsToMake = null;
		mapsKept = false;
		madeKnown = false;
		bounceSource = null;
		org.slf4j.LoggerFactory.getLogger("Aetheris").error("Traced shadows failed and are off until switched on again; the shadow maps are used", e);
	}

	/**
	 * The lamps' traced shadows steadied over time, made from this frame's rays into the picture of this turn, building on
	 * the other turn's when that was made last frame; and the lamps' answers kept aside for the light in the air, at its
	 * size, while they are still in the tracer's image (the late rays store their starts and answers in that same image,
	 * trace/late.comp, before the light in the air is drawn). One pass for both, shaders/trace/lamps.comp. Only while light
	 * sources are in use and sorted into the grid (the lamps rays are asked about are among them; the carried light is not
	 * asked about), and the air's only while the light in the air is drawn.
	 * <p>
	 * Only where the lamps rays are asked about can light anything: the rectangle of the screen their spheres of reach
	 * cover (LampReach). Where they cover none of it the pass is not run, and the lighting pass is told that no pixel has
	 * a steadied share (which is what the whole picture would have held). Otherwise the pass's groups are sent over that
	 * rectangle, and over what this turn's picture held outside it from the last time it was made, put back to nothing:
	 * the picture then holds outside the rectangle the nothing the pass would have written there, and the lighting pass
	 * and the next frame's pass read it as before.
	 *
	 * @param lastFrame whether the other turn's picture was made last frame
	 */
	private void steadyLampShadows(TerrainRenderer.View view, RendererSettings settings, boolean lastFrame) {
		// (there is always a grid while there are lamps: it is made with the first of them)
		if (lights.lightCells == null)
			return;
		lampReach.begin(targets.width, targets.height);
		// the matrix the G-buffer was drawn with, jitter and all, which the pass works its places out with (uInverseViewProjection)
		Matrix4fc matrix = view.viewProjection();
		int traced = Math.min(lights.lightCount, 63);
		for (int i = 0; i < traced; i++)
			if (!AddedLights.shadowless(lights.lightLook[i * 4 + 3]))
				lampReach.add(matrix, (float) (lights.lightPlace[i * 3] - view.cameraX()), (float) (lights.lightPlace[i * 3 + 1] - view.cameraY()),
					(float) (lights.lightPlace[i * 3 + 2] - view.cameraZ()), lights.lightLook[i * 4]);
		int[] region = lampReach.region();
		if (LampReach.isEmpty(region)) {
			lampsNowhere = true;
			return;
		}
		if (steadyLamps[0] == null) {
			for (int i = 0; i < 2; i++) {
				// (the share in red, green and blue, ten bits each, and whether it holds in alpha: lib/lighting.glsl)
				steadyLamps[i] = targets.layer("lamp shadows, steadied " + i, TextureFormat.RGB10_A2);
				steadyLampsTarget[i] = device.createFramebuffer(new FramebufferDesc("lamp shadows, steadied " + i, List.of(steadyLamps[i]), null));
				device.clearColor(steadyLampsTarget[i], 0, 0, 0, 0, 0);
				steadyLampsHeld[i] = LampReach.none();
				// (and each pixel's age beside it, on the shared steadying: SHARED_LAMPS)
				if (steadyLampsShared())
					steadyLampAge[i] = targets.layer("lamp shadows' age " + i, TextureFormat.R8UI);
			}
			lastFrame = false;
		}
		boolean air = settings.volumetric() > 0;
		if (air && airLamps == null)
			airLamps = device.createTexture(TextureDesc.of("g-buffer/lamps' reach for the air", Math.max(1, targets.width / 2), Math.max(1, targets.height / 2),
				TextureFormat.RG32UI, MemoryCategory.FRAME));
		if (lampsRegion == null)
			lampsRegion = device.createBuffer(new BufferDesc("lamp shadows' region", lampsRegionBytes.capacity(), BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		int[] area = LampReach.join(region, steadyLampsHeld[steadyTurn]);
		lampsRegionBytes.putInt(0, region[0]).putInt(4, region[1]).putInt(8, region[2]).putInt(12, region[3]);
		// (and which half of the lamps each pixel's rays asked about, 0 for all of them: trace/lamps.comp's uArea.w)
		lampsRegionBytes.putInt(16, area[0]).putInt(20, area[1]).putInt(24, air ? 1 : 0).putInt(28, lampsHalf < 0 ? 0 : 1 + lampsHalf);
		device.writeBuffer(lampsRegion, 0, lampsRegionBytes);
		device.pushDebugGroup("lamp shadows, steadied");
		lampsKept = lastFrame;
		writeLamps(settings);
		List<ImageBinding> images = air ? List.of(new ImageBinding(0, steadyLamps[steadyTurn], 0), new ImageBinding(1, airLamps, 0))
			: List.of(new ImageBinding(0, steadyLamps[steadyTurn], 0));
		List<TextureBinding> textures = List.of(new TextureBinding(TextureUnits.Lamps.TRACED, tracedLight, layerSampler),
			new TextureBinding(TextureUnits.Lamps.DEPTH, targets.depthCopy, layerSampler),
			new TextureBinding(TextureUnits.Lamps.KEPT, steadyLamps[steadyTurn ^ 1], lightmapSampler),
			new TextureBinding(TextureUnits.Lamps.NORMALS, targets.normal, layerSampler), new TextureBinding(TextureUnits.Lamps.LIGHT_CELLS, lights.lightCells, layerSampler),
			new TextureBinding(TextureUnits.Lamps.LIGHTMAP, frame.texture(view.lightmapHandle(), false), lightmapSampler));
		if (steadyLampsShared()) {
			// (on the shared steadying: the ages kept and last frame's distance picture, read texel by texel; this turn's ages)
			textures = new java.util.ArrayList<>(textures);
			textures.add(new TextureBinding(TextureUnits.Lamps.KEPT_AGE, steadyLampAge[steadyTurn ^ 1], layerSampler));
			textures.add(new TextureBinding(TextureUnits.Lamps.LAST_AHEAD, lastAhead(), layerSampler));
			images = new java.util.ArrayList<>(images);
			images.add(new ImageBinding(2, steadyLampAge[steadyTurn], 0));
		}
		device.dispatchCompute(traceLampsProgram, List.of(new BufferBinding(0, lampsRegion)), textures, images, uniforms,
			LampReach.groups(area[0], area[2]), LampReach.groups(area[1], area[3]), 1);
		device.popDebugGroup();
		steadyLampsHeld[steadyTurn] = region;
		lampsSteadied = true;
		airLampsMade = air;
	}

	/**
	 * Makes the pictures only the rays' passes use, the first frame rays are sent at the G-buffer's size: the sun's answer
	 * and its colour steadied over time, and water's surface for the mirrored and late rays. With rays off, or failed, they
	 * are never made, which at 3840x2160 is about 190 MB not taken. The bounced light's are made apart (ensureBounce).
	 */
	private void ensureTracedTargets() {
		if (steadySun[0] != null)
			return;
		for (int i = 0; i < 2; i++) {
			// (on the shared steadying, the shadow and the pixel's age: SHARED_SUN)
			steadySun[i] = targets.layer("traced sun, steadied " + i, steadySunShared() ? TextureFormat.RG16F : TextureFormat.R32F);
			// (ten bits a colour: steadied a little at a time, eight bits would stop short of the colour by a few steps)
			steadyTint[i] = targets.layer("traced sun's colour, steadied " + i, TextureFormat.RGB10_A2);
			steadySunTarget[i] = device.createFramebuffer(new FramebufferDesc("traced sun, steadied " + i, List.of(steadySun[i], steadyTint[i]), null));
			device.clearColor(steadySunTarget[i], 0, 1, 0, 0, 0);
			device.clearColor(steadySunTarget[i], 1, 1, 1, 1, 1);
		}
		for (int i = 0; i < (steadySunShared() ? 2 : steadyDistanceProgram != null ? 1 : 0); i++) {
			lastAhead[i] = targets.layer("steadying's distance picture " + i, TextureFormat.R32F);
			lastAheadTarget[i] = device.createFramebuffer(new FramebufferDesc("steadying's distance picture " + i, List.of(lastAhead[i]), null));
			device.clearColor(lastAheadTarget[i], 0, -1, 0, 0, 0);
		}
		waterDepth = targets.layer("water's surface", TextureFormat.R32F);
		waterDepthBuffer = targets.layer("water's surface, depth", TextureFormat.DEPTH32F);
		waterDepthTarget = device.createFramebuffer(new FramebufferDesc("water's surface", List.of(waterDepth), waterDepthBuffer));
	}

	/**
	 * Makes the bounced light's two pictures the first frame it is gathered (about 127 MB at 3840x2160), cleared to no
	 * light as they were when they were made with the G-buffer.
	 */
	private void ensureBounce() {
		if (gatheredBounce[0] != null)
			return;
		for (int i = 0; i < 2; i++) {
			gatheredBounce[i] = targets.layer("bounced light " + i, TextureFormat.RGBA16F);
			gatheredBounceTarget[i] = device.createFramebuffer(new FramebufferDesc("bounced light " + i, List.of(gatheredBounce[i]), null));
			device.clearColor(gatheredBounceTarget[i], 0, 0, 0, 0, 0);
		}
	}

	/** Lets go of the bounced light's pictures (when it is not gathered, with the rays' other pictures, and with the G-buffer). */
	private void closeBounce() {
		bounceGathered = false;
		bounceKept = false;
		if (gatheredBounce[0] == null)
			return;
		for (int i = 0; i < 2; i++) {
			gatheredBounceTarget[i].close();
			gatheredBounce[i].close();
			gatheredBounceTarget[i] = null;
			gatheredBounce[i] = null;
		}
	}

	/**
	 * Makes the picture of which way the nearest see-through surface mirrors, and the target it is drawn into beside the
	 * see-through depth, the first frame mirrored late rays are wanted; after the rays' other pictures (ensureTracedTargets).
	 */
	private void ensureMirrorWays() {
		if (mirrorWays != null)
			return;
		mirrorWays = targets.layer("see-through surface's mirrored way", TextureFormat.R32F);
		mirrorWaysTarget = device.createFramebuffer(new FramebufferDesc("see-through surface and its mirrored way", List.of(waterDepth, mirrorWays), waterDepthBuffer));
	}

	/** Lets go of every picture only the rays' passes use (with the G-buffer, and when there are no rays to send). */
	private void closeTracedTargets() {
		closeBounce();
		sunSteadied = false;
		if (mirrorWays != null) {
			mirrorWaysTarget.close();
			mirrorWays.close();
			mirrorWaysTarget = null;
			mirrorWays = null;
		}
		sunKept = false;
		if (steadySun[0] == null)
			return;
		for (int i = 0; i < 2; i++)
			if (lastAhead[i] != null) {
				lastAheadTarget[i].close();
				lastAhead[i].close();
				lastAheadTarget[i] = null;
				lastAhead[i] = null;
			}
		for (int i = 0; i < 2; i++) {
			steadySunTarget[i].close();
			steadySun[i].close();
			steadyTint[i].close();
			steadySunTarget[i] = null;
			steadySun[i] = null;
			steadyTint[i] = null;
		}
		waterDepthTarget.close();
		waterDepth.close();
		waterDepthBuffer.close();
		waterDepthTarget = null;
		waterDepth = null;
		waterDepthBuffer = null;
	}

	/** Lets go of the lamps' steadied pictures (with the G-buffer, and when there are no rays to steady). */
	private void closeSteadyLamps() {
		lampsSteadied = false;
		lampsNowhere = false;
		airLampsMade = false;
		if (airLamps != null) {
			airLamps.close();
			airLamps = null;
		}
		if (steadyLamps[0] == null)
			return;
		for (int i = 0; i < 2; i++) {
			steadyLampsTarget[i].close();
			steadyLamps[i].close();
			steadyLampsTarget[i] = null;
			steadyLamps[i] = null;
			if (steadyLampAge[i] != null) {
				steadyLampAge[i].close();
				steadyLampAge[i] = null;
			}
			steadyLampsHeld[i] = LampReach.none();
		}
	}

	/** Sends the lamps' four numbers alone (uLamps); everything else in the block stays as {@link #writeUniforms} last sent it. */
	private void writeLamps(RendererSettings settings) {
		putLamps(block.bytes, FrameUniforms.LAMPS, settings);
		block.sendMember(FrameUniforms.LAMPS);
	}

	private void putLamps(ByteBuffer into, int at, RendererSettings settings) {
		// (z: 1 with this frame's steadied picture bound, 2 when no pixel has a steadied share and nothing is to be read)
		into.putFloat(at, settings.eyeBlockLight()).putFloat(at + 4, settings.eyeSkyLight()).putFloat(at + 8, lampsSteadied ? 1 : lampsNowhere ? 2 : 0)
			.putFloat(at + 12, lampsKept ? 1 : 0);
	}

	/**
	 * Whether this frame keeps the traced maps made last (SUN_MAPS_WHEN_CHANGED): they are known, and were traced from the
	 * very maps' views, camera and light of this frame, with the scene as it is now by the tracer's count. Otherwise what
	 * this frame's maps are traced from is written down, for when they are made (madeTraced).
	 */
	private boolean keepMaps(TerrainRenderer.View view) {
		askedScene = SUN_MAPS_WHEN_CHANGED ? sunTracer.sceneChanges() : -1;
		if (askedScene < 0)
			return false;
		askedCamera[0] = view.cameraX();
		askedCamera[1] = view.cameraY();
		askedCamera[2] = view.cameraZ();
		for (int i = 0; i < 3; i++)
			askedLight[i] = block.bytes.getFloat(FrameUniforms.SUN_DIRECTION + i * 4);
		boolean same = madeKnown && tracedMaps[0] != null && askedScene == madeScene && java.util.Arrays.equals(mapViews, madeViews)
			&& java.util.Arrays.equals(askedCamera, madeCamera) && java.util.Arrays.equals(askedLight, madeLight);
		System.arraycopy(mapViews, 0, askedViews, 0, mapViews.length);
		return same;
	}

	/** The traced maps were made from what this frame asked for: written down as what they show (SUN_MAPS_WHEN_CHANGED). */
	private void madeTraced() {
		madeKnown = askedScene >= 0;
		if (!madeKnown)
			return;
		System.arraycopy(askedViews, 0, madeViews, 0, askedViews.length);
		System.arraycopy(askedCamera, 0, madeCamera, 0, 3);
		System.arraycopy(askedLight, 0, madeLight, 0, 3);
		madeScene = askedScene;
	}

	/**
	 * Fills the depth textures of the sun's traced maps from what the tracer traced (shaders/trace/sunmap.frag), recorded
	 * a little farther from the sun as the drawn maps are.
	 */
	private void makeTracedMaps(GpuBuffer traced) {
		for (int i = 0; i < 2; i++) {
			if (tracedMaps[i] == null) {
				tracedMaps[i] = device.createTexture(TextureDesc.of("traced sun map " + i, SunTracer.SUN_MAP_SIZE, SunTracer.SUN_MAP_SIZE, TextureFormat.DEPTH32F,
					MemoryCategory.FRAME));
				tracedMapTargets[i] = device.createFramebuffer(new FramebufferDesc("traced sun map " + i, List.of(), tracedMaps[i]));
				if (!tracedMapTargets[i].isComplete())
					throw new IllegalStateException("a traced sun map could not be built: " + tracedMapTargets[i].status());
			}
			// (which map rides in the culling pass's number)
			block.sendPass(i);
			device.drawFullscreenDepth(sunMapProgram, tracedMapTargets[i], List.of(), List.of(new BufferBinding(0, traced)), uniforms);
		}
		tracedMapsMade = true;
	}

	/**
	 * The sun's map to read in place of drawn map {@code i}: with rays, the one traced this frame (for the passes that
	 * read the world from the sun's side, and what has no traced answer of its own); otherwise the drawn one.
	 */
	GpuTexture sunMap(int i) {
		return tracedMapsMade ? tracedMaps[i] : shadows.depth(i);
	}

	/**
	 * The late rays (SunTracer.traceLate), sent where the game draws its blended terrain, by when it has drawn the
	 * entities, block entities and whatever other mods draw over the terrain: from each of those pixels, and from each
	 * pixel whose nearest thing is water or glass, a ray towards the sun, its start stored by shaders/trace/late.comp. The
	 * water and glass are drawn first, depth only, to say where they are (shaders/trace/seethrough.frag), into the
	 * picture the mirrored rays' water was drawn into earlier in the frame, which has been read by now. While this frame's
	 * rays mirrored (traced reflections), the nearest smooth see-through surface other than water at each pixel (stained
	 * glass, ice) is given a mirrored ray of its own with them (GlassMirrors): the way it mirrors is drawn
	 * beside the depth, and carried with the start.
	 *
	 * @return whether rays were sent, and their answers are to be read
	 */
	boolean traceLate(TerrainRenderer.View view, RendererSettings settings, boolean layerShown) {
		lateRays = null;
		if (sunTracer == null || tracedLight == null || tracerFailed || layerShown || !targets.fits(view))
			return false;
		boolean blended = frame.gatherBlended(view);
		lateGathered = true;
		boolean foreign = settings.relightForeign() && settings.engineLighting();
		boolean structuresSeeThrough = structures.anyBlended();
		if (!foreign && !blended && !structuresSeeThrough)
			return false;
		GpuTexture image = sunTracer.lateImage();
		if (image == null)
			return false;
		device.pushDebugGroup("late rays");
		try {
			// (with mirrored late rays, the target that has the picture of the ways beside the depth: nothing until drawn)
			boolean mirrors = GlassMirrors.on() && tracedMirror != null && (blended || structuresSeeThrough);
			if (mirrors)
				ensureMirrorWays();
			GpuFramebuffer seeThrough = mirrors ? mirrorWaysTarget : waterDepthTarget;
			device.clearColor(seeThrough, 0, 1, 0, 0, 0);
			if (mirrors)
				device.clearColor(seeThrough, 1, 0, 0, 0, 0);
			if (blended || structuresSeeThrough) {
				device.clearDepth(seeThrough, 1);
				// (the block atlas, for what forward.frag cuts out; and the pack's normal and specular maps, for the ways)
				List<TextureBinding> atlases = List.of(new TextureBinding(TextureUnits.SeeThrough.ATLAS, frame.texture(view.atlasHandle(), true), atlasSampler),
					new TextureBinding(TextureUnits.SeeThrough.NORMAL_ATLAS, frame.normalAtlas(), atlasSampler),
					new TextureBinding(TextureUnits.SeeThrough.SPECULAR_ATLAS, frame.specularAtlas(), atlasSampler));
				// (not counted among the sections drawn: they are drawn for the picture next)
				frame.drawBlendedUncounted(seeThrough, seeThroughProgram, atlases);
				// and the glass and water of moving structures, which are drawn with the terrain's (MovingStructures)
				structures.drawSeeThrough(seeThrough, atlases, uniforms, frame.steady(view), view.cameraX(), view.cameraY(), view.cameraZ());
			}
			// (the pass's number tells the shader whether what others drew is to be given rays: only while it is relit; and
			// whether the see-through surfaces are given mirrored rays. It says in the tracer's buffer whether it stored any
			// start, or in one of the renderer's own for a tracer with none)
			block.sendPass((foreign ? 1 : 0) | (mirrors ? 2 : 0));
			GpuBuffer groups = sunTracer.lateGroups();
			if (groups == null) {
				if (lateGroupsUnused == null)
					lateGroupsUnused = device.createBuffer(new BufferDesc("late rays' groups, for a tracer that keeps none", 256, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
				groups = lateGroupsUnused;
			}
			device.dispatchCompute(traceLateProgram, List.of(new BufferBinding(0, groups)),
				List.of(new TextureBinding(TextureUnits.TraceLate.FRAME_DEPTH, targets.sharedDepth, layerSampler),
					new TextureBinding(TextureUnits.TraceLate.TERRAIN_DEPTH, targets.depthCopy, layerSampler), new TextureBinding(TextureUnits.TraceLate.ALBEDO, targets.albedo, layerSampler),
					new TextureBinding(TextureUnits.TraceLate.SEE_THROUGH, waterDepth, layerSampler),
					new TextureBinding(TextureUnits.TraceLate.MIRROR_WAYS, mirrors ? mirrorWays : waterDepth, layerSampler)),
				List.of(new ImageBinding(0, image, 0)), uniforms, (sunTracer.imageExtent(image)[0] + 7) / 8, (sunTracer.imageExtent(image)[1] + 7) / 8, 1);
			sunTracer.setLateMirrors(mirrors);
			lateRays = sunTracer.traceLate();
		} catch (RuntimeException e) {
			// the shadow maps are still there: traced shadows stop, and the picture goes on with the maps
			tracerFailed = true;
			lateRays = null;
			org.slf4j.LoggerFactory.getLogger("Aetheris").error("Traced shadows failed and are off until switched on again; the shadow maps are used", e);
		} finally {
			device.popDebugGroup();
		}
		return lateRays != null;
	}


	/**
	 * Binds what the lighting pass reads of this frame's rays: the sun's answer and its colour steadied, each lamp's colour
	 * through glass, the bounced light gathered, the lamps' shares steadied, and the mirrored rays' answers, each where it
	 * was made this frame.
	 */
	void bindForLighting(List<TextureBinding> layers) {
		if (tracedLight != null) {
			layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_SUN, tracedLight, layerSampler));
			layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_SUN_STEADY, steadySun[steadyTurn], layerSampler));
			layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_TINT_STEADY, steadyTint[steadyTurn], layerSampler));
			// (each lamp's colour through glass, where the tracer keeps them)
			GpuTexture lampColours = sunTracer != null ? sunTracer.lampColourImage() : null;
			if (lampColours != null)
				layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_LAMPS, lampColours, layerSampler));
			if (bounceTraced)
				layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_BOUNCE, gatheredBounce[steadyTurn], layerSampler));
			if (lampsSteadied)
				layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_LAMPS_STEADY, steadyLamps[steadyTurn], layerSampler));
		}
		if (tracedMirror != null)
			layers.add(new TextureBinding(TextureUnits.Resolve.TRACED_MIRROR, tracedMirror, layerSampler));
	}

	/**
	 * Puts what this frame's rays made in the frame's block: uEntityShadow (whether far terrain was in the rays, whether the
	 * sun, the mirrors and the bounced light were traced), uRayShares and uLamps.
	 *
	 * @param farTraced whether far terrain was in this frame's rays, so that its pixels too read the traced answer
	 */
	void putUniforms(ByteBuffer u, RendererSettings settings, boolean farTraced) {
		u.putFloat(FrameUniforms.ENTITY_SHADOW, farTraced ? 1 : 0);
		u.putFloat(FrameUniforms.ENTITY_SHADOW + 4, tracedLight != null ? 1 : 0).putFloat(FrameUniforms.ENTITY_SHADOW + 8, tracedMirror == null ? 0 : raw ? 2 : 1)
			.putFloat(FrameUniforms.ENTITY_SHADOW + 12, bounceTraced ? settings.tracedBounce() : 0);
		u.putFloat(FrameUniforms.RAY_SHARES, tracedLight != null && lampsHalf >= 0 ? 2 : 1).putFloat(FrameUniforms.RAY_SHARES + 4, Math.max(lampsHalf, 0))
			.putFloat(FrameUniforms.RAY_SHARES + 12, 0);
		// (RAY_SHARES + 8 is far water's opacity, which the renderer writes: TerrainRenderer.setWaterOpacity)
		putLamps(u, FrameUniforms.LAMPS, settings);
	}

	/** Lets go of every picture only the rays use, the lamps' among them (with the G-buffer). */
	void closeTargets() {
		closeTracedTargets();
		closeSteadyLamps();
	}

	/** Closes the tracer, the rays' passes and what they made (with the renderer, after the tracer has been taken away). */
	void close() {
		for (GpuProgram made : new GpuProgram[] {traceDepthProgram, traceMirrorProgram, traceDenoiseProgram, traceBounceProgram, traceBounceTileProgram, traceWaterProgram,
			traceLateProgram, seeThroughProgram, sunMapProgram, traceLampsPlainProgram, traceLampsSharedProgram, madeSteadySun, madeSteadyBounce, madeSteadyDistance, rawDenoiseProgram,
			rawBounceProgram, rawLampsProgram, rawMirrorProgram})
			if (made != null)
				made.close();
		if (lampsRegion != null)
			lampsRegion.close();
		if (lateGroupsUnused != null)
			lateGroupsUnused.close();
		for (int i = 0; i < 2; i++)
			if (tracedMaps[i] != null) {
				tracedMapTargets[i].close();
				tracedMaps[i].close();
			}
	}
}
