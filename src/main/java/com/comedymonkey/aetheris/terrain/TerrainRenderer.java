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
	private static final class Item {
		int block, baseVertex, indexCount;
		float x, y, z, distanceSquared;
	}

	private static final int COMMAND_BYTES = 20, DRAW_BYTES = 16;
	/** The share of its lamps' light below which a lamp is faint at a pixel, at the setting "Not for Faint Lamps" (gfx.vk.LampKeeping's FAINT_SHARE). */
	private static final float FAINT_LAMPS_SHARE = 0.02f;
	/**
	 * The culling pass for one face of one light's shadow pictures, whose lists are filled again for each (the passes before
	 * it are the view's two and the sun's two maps: CulledLists).
	 */
	private static final int LIGHT_LIST = 4;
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
	private static final Comparator<Item> FARTHEST_FIRST = (a, b) -> Float.compare(b.distanceSquared, a.distanceSquared);

	private final GfxDevice device;
	private final TerrainStreamer terrain;
	private final GpuProgram forwardProgram, gbufferProgram, gbufferPlainProgram, resolveProgram, cullProgram, pyramidProgram, traceDepthProgram, traceMirrorProgram, traceWaterProgram, traceDenoiseProgram, traceBounceProgram, shadowProgram, foreignCopyProgram,
		foreignLightProgram, copyProgram, skyProgram, cloudsProgram, volumetricProgram, blitProgram;
	// with rays: the late rays' starts (trace/late.comp), where the water and glass are (trace/seethrough.frag), and the
	// sun's traced maps made into depth textures (trace/sunmap.frag)
	private final GpuProgram traceLateProgram, seeThroughProgram, sunMapProgram;
	// with rays and light sources: the lamps' traced shadows steadied over time, and their reach kept aside for the light
	// in the air, in one pass (trace/lamps.comp)
	private final GpuProgram traceLampsProgram;
	// bloom: the glow is spread over three pictures of a quarter of the frame's size (GbufferTargets.bloom)
	private GpuProgram bloomBrightProgram, bloomCompositeProgram, bloomAcrossProgram, bloomDownProgram;
	/** Whether the engine draws the sky this frame (it does not in a dimension with a sky of its own, or under a blocked sky). */
	private boolean skyDrawn;
	private final GpuVertexLayout layout;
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
	private final ArrayList<TextureBinding> pyramidList = new ArrayList<>(), atlasList = new ArrayList<>(), sourceList = new ArrayList<>(),
		textureList = new ArrayList<>();
	/**
	 * Texture bindings as last made, sixteen texture units to each user of them. A pass binds the same textures frame
	 * after frame until one is remade, so a binding is kept and made anew only when its texture or sampler differs.
	 */
	private static final int FOR_RESOLVE = 0, FOR_FORWARD = 1, FOR_FOREIGN = 2, FOR_GBUFFER = 3, FOR_CULL = 4, FOR_SHAFTS = 5, FOR_BLIT = 6,
		FOR_CLOUD_DEPTH = 7, FOR_CLOUDS = 8, FOR_FRAME_COPY = 9, FOR_PYRAMID = 10, FOR_MOTION = 11;
	private final TextureBinding[] keptBindings = new TextureBinding[12 * 16];
	private com.comedymonkey.aetheris.gfx.api.GpuFence readbackFence;
	private int culledFirstPass, culledSecondPass;
	/** The most mesh buffers culling allows for; 64 of them is 4 GB of mesh. */
	private static final int MAX_BLOCKS = 64;
	/** Whether the meshes are in more buffers than that, as last said in the log. */
	private boolean tooManyBlocks;

	/** The G-buffer and the other textures of the frame's size: remade when the game's frame changes size or its depth texture is replaced. */
	private final GbufferTargets targets;
	// what the game and mods drew over the terrain, copied aside to be relit; and the game's own colour texture
	private GpuTexture foreignColor, foreignDepth, frameColor;
	private GpuFramebuffer foreignTarget;
	private long frameColorHandle = -1;
	/** The frame's own colour with the blended terrain's glow beside it, for the blended pass; and the game's colour texture it was made over. */
	private GpuFramebuffer blendedTarget;
	private long blendedTargetColour;
	/** Whether the picture before the hand (GbufferTargets.handBefore) was kept this frame. */
	private boolean handBeforeKept;
	/** Whether the picture kept for reflections (GbufferTargets.history) holds last frame's, seen from previousViewProjection. */
	private boolean historyValid;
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
	/**
	 * The view without its jitter and the camera's place, as the main view of last frame had them (motionPrevious) and as
	 * this frame's has them (motionLast, which becomes the previous at the next frame); whether last frame had a main
	 * view at all; whether this frame's has been taken yet; and this frame's view itself, for the pass that makes the
	 * vectors once the world is drawn.
	 */
	private final Matrix4f motionPrevious = new Matrix4f(), motionLast = new Matrix4f();
	private double motionPreviousX, motionPreviousY, motionPreviousZ, motionLastX, motionLastY, motionLastZ;
	private boolean motionKnown, motionLastKnown, motionTaken, motionMade, motionValid;
	private View motionView;
	// the sun's shadows by ray tracing, when one is set: see setSunTracer
	private SunTracer sunTracer;
	private GpuTexture tracedLight;
	private final float[] tracerLights = new float[63 * 4];
	private GpuTexture tracerAtlas, tracedMirror, waterDepth, waterDepthBuffer;
	private GpuFramebuffer waterDepthTarget;
	/**
	 * The traced sun's shadow steadied over time: two pictures, this frame's made from the last's, turn about; and beside
	 * each, in the same target, the colour stained glass gave the sun's light, steadied with it (trace/denoise.frag).
	 */
	private final GpuTexture[] steadySun = new GpuTexture[2], steadyTint = new GpuTexture[2];
	private final GpuFramebuffer[] steadySunTarget = new GpuFramebuffer[2];
	private int steadyTurn;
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
	private final ByteBuffer lampsRegionBytes = direct(8 * Integer.BYTES);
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
	private boolean tracerFailed;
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
	private final float[] mapViews = new float[32];
	/**
	 * Each stored section's shape (TerrainStreamer.shapeOf): a section stored again with the same shape changes no shadow
	 * picture, which sections stored again for a change of light alone did, again and again (review LMP3).
	 */
	private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap shapes = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
	private final Matrix4f mapView = new Matrix4f();
	private final float[] skyTerms = new float[20];
	private float skyTermsSunX = Float.NaN, skyTermsSunY, skyTermsSunZ, skyTermsCover;
	private final FarTerrainRenderer far;
	/** Whether the far shadow map may be read this frame; and whether far terrain was answered by rays last frame (farTraced). */
	private boolean farShadowActive, farTracedLast;
	private final Matrix4f farShadowBuilding = new Matrix4f();
	/** Given to far terrain to call before it draws into the far shadow map: puts that picture's matrix in the frame's numbers. */
	private final java.util.function.Consumer<Matrix4fc> farShadowStep = building -> {
		farShadowBuilding.set(building);
		writeUniforms(this.lastView, 0);
	};
	private final Matrix4f previousViewProjection = new Matrix4f();
	private double previousX, previousY, previousZ;

	// the block atlas's normal and specular maps: remade when the game rebuilds its atlas
	private GpuTexture normalAtlas, specularAtlas;
	private long pbrVersion = -1;
	private int pbrNormals, pbrSpeculars, pbrTextures;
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

	private static final int CLEAR = 0, CULL_FIRST = 1, DRAW_FIRST = 2, PYRAMID = 3, CULL_SECOND = 4, DRAW_SECOND = 5, RESOLVE = 6, BLENDED = 7,
		SHADOW = 8, FOREIGN = 9, SKY = 10, CLOUDS = 11, SHAFTS = 12, FAR = 13, FAR_SHADOW = 14, FAR_UPLOAD = 15, HISTORY = 16, MOTION = 17, LAMP_SHADOWS = 18,
		STRUCTURES = 19;

	/** The sun's shadow maps. */
	private final SunShadowMaps shadows;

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
	/** Whether what the game and other mods drew over the terrain has been relit this frame (not counting the hand). */
	private boolean foreignRelit;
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
		if (next.shadowSize() != last.shadowSize())
			shadows.close();
		// (the defaults ask of far terrain what it has from the start, so it need not be told them)
		if (!next.sameFar(last))
			far.want(next.farSource(), next.farOn(), next.farWorld(), next.farNearChunks(), next.farReach(), next.farDetail());
		if (next.tracedFarTerrain() != last.tracedFarTerrain())
			far.setTracer(next.tracedFarTerrain() ? sunTracer : null);
		// Places are otherwise given out only when the lights are chosen again, which waits for a light to change or the
		// camera to move: until then lights went on reading pictures they were no longer to have, or had none.
		if (next.shadowedLights() != last.shadowedLights())
			lights.assignPlaces(next);
	}

	/** The settings the renderer is drawing with: the last given to {@link #apply}, or the defaults. */
	public RendererSettings settings() {
		return settings;
	}

	public TerrainRenderer(GfxDevice device, TerrainStreamer terrain, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.terrain = terrain;
		this.targets = new GbufferTargets(device);
		this.shadows = new SunShadowMaps(device);
		this.lights = new ChosenLights(device, terrain);
		this.forwardProgram = program(shaders, "terrain/forward", "terrain/forward.vert", "terrain/forward.frag");
		this.gbufferProgram = device.createProgram(ProgramDesc.graphics("terrain/gbuffer",
			GlslPreprocessor.process("terrain/gbuffer.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/gbuffer.frag", shaders, Map.of()).source()));
		// the same, built without discard, for the quads no fragment of which is to be thrown away: the depth test can then
		// be made before the fragment shader runs (CulledLists)
		this.gbufferPlainProgram = device.createProgram(ProgramDesc.graphics("terrain/gbuffer, plain",
			GlslPreprocessor.process("terrain/gbuffer.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/gbuffer.frag", shaders, Map.of("NO_DISCARD", "")).source()));
		// (the pass that lights the G-buffer is the one that reads the far shadow map: lib/lighting.glsl)
		this.resolveProgram = device.createProgram(ProgramDesc.graphics("terrain/resolve", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("terrain/resolve.frag", shaders, Map.of("FAR_SHADOWS", "")).source()));
		this.foreignCopyProgram = FOREIGN_COPY ? program(shaders, "foreign/copy", "lib/fullscreen.vert", "foreign/copy.frag") : null;
		this.foreignLightProgram = device.createProgram(ProgramDesc.graphics("foreign/light",
			GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("foreign/light.frag", shaders, FOREIGN_COPY ? Map.of("FOREIGN_COPY", "") : Map.of()).source()));
		this.copyProgram = program(shaders, "util/copy", "lib/fullscreen.vert", "util/copy.frag");
		this.skyProgram = program(shaders, "sky/sky", "lib/fullscreen.vert", "sky/sky.frag");
		this.cloudsProgram = program(shaders, "sky/clouds", "lib/fullscreen.vert", "sky/clouds.frag");
		this.volumetricProgram = program(shaders, "sky/volumetric", "lib/fullscreen.vert", "sky/volumetric.frag");
		this.blitProgram = program(shaders, "util/blit", "lib/fullscreen.vert", "util/blit.frag");
		this.bloomBrightProgram = program(shaders, "bloom/bright", "lib/fullscreen.vert", "bloom/bright.frag");
		this.bloomCompositeProgram = program(shaders, "bloom/composite", "lib/fullscreen.vert", "bloom/composite.frag");
		this.bloomAcrossProgram = device.createProgram(ProgramDesc.graphics("bloom/blur across", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("bloom/blur.frag", shaders, Map.of("HORIZONTAL", "")).source()));
		this.bloomDownProgram = program(shaders, "bloom/blur down", "lib/fullscreen.vert", "bloom/blur.frag");
		this.cullProgram = device.createProgram(ProgramDesc.compute("cull/sections",
			GlslPreprocessor.process("cull/sections.comp", shaders, CulledLists.defines()).source()));
		this.traceBounceProgram = program(shaders, "trace/bounce", "lib/fullscreen.vert", "trace/bounce.frag");
		this.traceDenoiseProgram = program(shaders, "trace/denoise", "lib/fullscreen.vert", "trace/denoise.frag");
		this.traceLampsProgram = device.createProgram(ProgramDesc.compute("trace/lamps", GlslPreprocessor.process("trace/lamps.comp", shaders, Map.of()).source()));
		this.traceMirrorProgram = device.createProgram(ProgramDesc.compute("trace/mirror",
			GlslPreprocessor.process("trace/mirror.comp", shaders, Map.of()).source()));
		this.traceWaterProgram = program(shaders, "trace/water", "terrain/forward.vert", "trace/water.frag");
		this.traceDepthProgram = device.createProgram(ProgramDesc.compute("trace/depth",
			GlslPreprocessor.process("trace/depth.comp", shaders, Map.of()).source()));
		this.pyramidProgram = device.createProgram(ProgramDesc.compute("cull/pyramid",
			GlslPreprocessor.process("cull/pyramid.comp", shaders, Map.of()).source()));
		this.shadowProgram = device.createProgram(ProgramDesc.graphics("terrain/shadow",
			GlslPreprocessor.process("terrain/shadow.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/shadow.frag", shaders, Map.of()).source()));
		this.motionProgram = program(shaders, "upscale/motion", "lib/fullscreen.vert", "upscale/motion.frag");
		this.preparedText = new PreparedText(device, shaders);
		this.motionViewProgram = program(shaders, "upscale/motion view", "lib/fullscreen.vert", "upscale/motion_view.frag");
		this.traceLateProgram = device.createProgram(ProgramDesc.compute("trace/late", GlslPreprocessor.process("trace/late.comp", shaders, Map.of()).source()));
		this.seeThroughProgram = program(shaders, "trace/see-through", "terrain/forward.vert", "trace/seethrough.frag");
		this.sunMapProgram = device.createProgram(ProgramDesc.graphics("trace/sun map", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("trace/sunmap.frag", shaders, Map.of("MAP_SIZE", Integer.toString(SunTracer.SUN_MAP_SIZE), "MAP_DEPTH", Float.toString(2 * SunShadowMaps.SHADOW_DEPTH)))
				.source()));
		terrain.setOpaqueListener(new TerrainStreamer.OpaqueListener() {
			@Override
			public void stored(long section, GeometryArena.Range range, int vertices, long shape) {
				// (a section stored again without having been released is one chunk section still, not two)
				if (table.slotOf(section) < 0)
					far.nearChunk(SectionKey.x(section), SectionKey.z(section), 1);
				table.put(section, range.block(), (int) (range.offset() / TerrainVertex.BYTES), vertices / 4 * 6, terrain.opaquePlainVertices(section) / 4,
					terrain.opaqueGroupEnds(section));
				// (stored again with the same shape, only its light changed: the shadow pictures it is in are still right)
				boolean known = shapes.containsKey(section);
				if (shapes.put(section, shape) != shape || !known)
					solidChanged(section);
				reserveIndices(vertices / 4);
				if (sunTracer != null)
					tellTracer(sunTracer, section, range, vertices);
			}

			@Override
			public void released(long section) {
				if (table.slotOf(section) >= 0)
					far.nearChunk(SectionKey.x(section), SectionKey.z(section), -1);
				table.remove(section);
				shapes.remove(section);
				solidChanged(section);
				if (sunTracer != null)
					sunTracer.sectionReleased(section);
			}

			@Override
			public void storedBlendedOnly(long section) {
				if (sunTracer != null)
					sunTracer.sectionStored(section, null, 0, 0, 0, terrain.blendedQuads(section), terrain.blendedVertices(section));
			}

			@Override
			public void releasedBlendedOnly(long section) {
				if (sunTracer != null)
					sunTracer.sectionReleased(section);
			}
		});
		// the attributes of TerrainVertex, at the locations lib/terrain_vertex.glsl declares
		this.layout = device.createVertexLayout(new VertexLayoutDesc("terrain vertex", TerrainVertex.BYTES, List.of(
			new Attribute(0, 3, ComponentType.U16, Conversion.INTEGER, 0),
			new Attribute(1, 1, ComponentType.U16, Conversion.INTEGER, 6),
			new Attribute(2, 2, ComponentType.U16, Conversion.NORMALIZED, 8),
			new Attribute(3, 4, ComponentType.U8, Conversion.NORMALIZED, 12),
			new Attribute(4, 2, ComponentType.U8, Conversion.INTEGER, 16),
			new Attribute(5, 1, ComponentType.U8, Conversion.NORMALIZED, 18),
			new Attribute(6, 1, ComponentType.U8, Conversion.INTEGER, 19),
			new Attribute(7, 2, ComponentType.I8, Conversion.NORMALIZED, 20),
			new Attribute(8, 1, ComponentType.U8, Conversion.NORMALIZED, 22),
			new Attribute(9, 2, ComponentType.U16, Conversion.NORMALIZED, 24))));
		this.structures = new MovingStructures(device, layout, shaders);
		this.partOcclusion = new PartOcclusion(device, shaders);
		this.atlasSampler = device.createSampler(new SamplerDesc("terrain atlas", false, SamplerDesc.Mips.NEAREST_BLENDED));
		this.lightmapSampler = device.createSampler(new SamplerDesc("lightmap", true, SamplerDesc.Mips.NONE));
		this.layerSampler = device.createSampler(new SamplerDesc("g-buffer layer", false, SamplerDesc.Mips.NONE));
		this.shadowSampler = device.createSampler(new SamplerDesc("shadow map", true, SamplerDesc.Mips.NONE, true));
		this.block = new FrameUniforms(device);
		this.uniforms = block.buffer;
		this.farLamps = new FarLamps(device);
		this.timings = new StageTimings(device, "clear", "cull 1", "draw 1", "pyramid", "cull 2", "draw 2", "resolve", "blended", "shadow", "foreign", "sky", "clouds", "shafts", "far", "far shadow", "far upload", "history", "motion",
			"lamp shadows", "structures");
		this.far = new FarTerrainRenderer(device, shaders);
		reserve(4096);
		reserveIndices(16384);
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
		TextureBinding kept = keptBindings[user * 16 + unit];
		if (kept == null || kept.texture() != texture || kept.sampler() != sampler)
			kept = keptBindings[user * 16 + unit] = new TextureBinding(unit, texture, sampler);
		return kept;
	}

	/** The list a pass's textures are put in: one list, emptied here, so a pass must have drawn with it before the next asks. */
	private ArrayList<TextureBinding> textures() {
		textureList.clear();
		return textureList;
	}

	/** The game is about to draw a frame's world: the counts for the overlay start again. */
	public void beginFrame() {
		structures.beginFrame();
		sectionsDrawn = sectionsThisFrame;
		drawCalls = callsThisFrame;
		trianglesDrawn = trianglesThisFrame;
		shadows.frameEnded();
		lights.frameEnded();
		foreignRelit = false;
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
		// a frame in which the world was not drawn at all (a menu over a loading screen) breaks the chain: the next view
		// has no "last frame" to be measured against
		if (!motionTaken)
			motionLastKnown = false;
		motionTaken = false;
		motionMade = false;
		motionValid = false;
		motionView = null;
		frameExposure = Float.NaN;
	}

	/**
	 * This frame's motion vectors, or null when none were made this frame: RGBA16F at the frame's size; red and green
	 * how far the pixel's surface was from where it is now, as a share of the frame's width and height (last frame's
	 * place minus this frame's, neither with its jitter), blue 1 where the engine drew the surface itself or there is
	 * only sky and 0 where the game or another mod drew it (the camera's motion only), alpha 1 where the surface was on
	 * the screen last frame.
	 */
	public GpuTexture motionVectors() {
		return motionValid ? motion : null;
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
		if (!motionTaken || !motionKnown)
			return false;
		current.set(motionLast);
		previous.set(motionPrevious);
		moved[0] = motionLastX - motionPreviousX;
		moved[1] = motionLastY - motionPreviousY;
		moved[2] = motionLastZ - motionPreviousZ;
		return true;
	}

	/**
	 * This frame's main view, the one the motion vectors are measured for (the first solid pass's), for motion blur
	 * (blur.MotionBlur), which measures its own streaks from it; null before it is drawn in this frame.
	 */
	public View mainView() {
		return motionTaken ? motionView : null;
	}

	/**
	 * Takes this frame's main view for the motion vectors, at the first solid pass of the frame: last frame's view
	 * without its jitter becomes the one measured against, and this frame's is kept for the next.
	 */
	private void takeMotionView(View view) {
		if (motionTaken)
			return;
		motionTaken = true;
		motionKnown = motionLastKnown;
		motionPrevious.set(motionLast);
		motionPreviousX = motionLastX;
		motionPreviousY = motionLastY;
		motionPreviousZ = motionLastZ;
		motionLast.set(steady(view));
		motionLastX = view.cameraX();
		motionLastY = view.cameraY();
		motionLastZ = view.cameraZ();
		motionLastKnown = true;
		motionView = view;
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
		View view = motionView;
		if (motionMade || view == null || !targets.fits(view))
			return;
		motionMade = true;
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
			read.add(bound(FOR_MOTION, 0, targets.sharedDepth, layerSampler));
			read.add(bound(FOR_MOTION, 1, targets.depthCopy, layerSampler));
			read.add(bound(FOR_MOTION, 2, targets.albedo, layerSampler));
			device.drawFullscreen(motionProgram, motionTarget, read, uniforms);
			device.popDebugGroup();
			timings.end(MOTION);
			motionValid = true;
			if (debugLayer == DebugLayer.MOTION) {
				List<TextureBinding> shown = textures();
				shown.add(bound(FOR_MOTION, 3, motion, layerSampler));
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
		motionValid = false;
		if (motion == null)
			return;
		motionTarget.close();
		motion.close();
		motion = null;
	}

	public void setDebugLayer(DebugLayer layer) {
		debugLayer = layer;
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
		return foreignRelit;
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
			device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
			device.clearDepth(target, 1);
			drawCulled(2 + i, target, shadowProgram, shadowProgram, atlasTexture);
			structures.drawShadow(target, atlasTexture, uniforms, matrix, view.cameraX(), view.cameraY(), view.cameraZ());
		});
		timings.end(SHADOW);
	}

	/** Whether anything will read drawn shadow map {@code i} this frame, once the frame's rays have been asked for (SunShadowMaps.drawnMapRead). */
	private boolean drawnMapRead(int i) {
		return SunShadowMaps.drawnMapRead(tracedLight != null && tracedMapsMade, far.drawing(), farTraced(),
			() -> SunShadowMaps.reachesBeyond(shadows.matrix(i), far.coverBlocks() - SunShadowMaps.DRAWN_MAP_MARGIN));
	}

	/**
	 * Whether far terrain was in this frame's rays (docs/phases/14-far-terrain-in-the-ray-scene.md): there are traced
	 * answers, far terrain is given to the tracer and is drawn. terrain/resolve.frag then takes the traced answer for far
	 * terrain's pixels too (uEntityShadow.x), and reads neither the drawn sun's maps nor far terrain's own.
	 */
	private boolean farTraced() {
		return tracedLight != null && far.inRays() && far.drawing();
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
		// The block atlas was stitched again (a resource reload, a change of packs). The game keeps its texture's name and
		// gives it new storage, so neither the handle nor the size read when it was imported says so: it is imported again,
		// and the tracer's copy of it taken again at the next trace, or rays would test cutout quads against the old layout
		// at the new meshes' places (review TR2).
		atlasHandle = -1;
		tracerAtlas = null;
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
				structures.takeMovedBoxes(this::solidChangedBox);
				shadows.update(view, settings);
			}
			if (pass == Pass.OPAQUE) {
				lastView = view;
				// (a new frame: the blended sections are gathered afresh for it)
				blendedGathered = false;
				foreignRelit = false;
				lateRays = null;
				takeMotionView(view);
				lights.choose(view, settings, sunTracer != null && !tracerFailed);
				// every other light within the setting's distance, as a far lamp (docs/phases/16-far-lamps.md)
				boolean farLampsWanted = settings.lightSources() && settings.engineLighting() && settings.lampDistance() > ChosenLights.LIGHT_RANGE && !Boolean.getBoolean("aetheris.farLampsOff");
				lights.tellFarLamps(farLamps, farLampsWanted, settings.lampDistance(), view);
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
		boolean mapsAfterRays = sunTracer != null && !tracerFailed;
		if (sections) {
			ensureCullBuffers();
			readCounts();
			device.writeBuffer(counts, 0, countsZero);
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
			pyramidList.add(bound(FOR_CULL, 0, targets.pyramid, layerSampler));
			atlasList.clear();
			atlasList.add(bound(FOR_GBUFFER, 0, texture(view.atlasHandle(), true), atlasSampler));
			atlasList.add(bound(FOR_GBUFFER, 1, normalAtlas, atlasSampler));
			atlasList.add(bound(FOR_GBUFFER, 2, specularAtlas, atlasSampler));
			List<TextureBinding> pyramidTexture = pyramidList, atlasTexture = atlasList;
			int groups = (table.slotCount() + 63) / 64;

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
				sourceList.add(level == 0 ? bound(FOR_PYRAMID, 0, targets.sharedDepth, layerSampler) : pyramidList.get(0));
				int width = Math.max(1, targets.pyramid.width() >> level), height = Math.max(1, targets.pyramid.height() >> level);
				device.dispatchCompute(pyramidProgram, List.of(), sourceList, targets.pyramidTargets.get(level), uniforms, (width + 7) / 8, (height + 7) / 8, 1);
			}
			timings.end(PYRAMID);
			device.popDebugGroup();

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
			drawFar(view);
			if (shadows.active() && !mapsAfterRays)
				drawShadowMaps(view, cullBuffers, pyramidTexture, atlasTexture, groups, false);
			timings.begin(SHADOW);
			lights.drawShadows(view, settings, (target, x, y, size, face) -> {
				cullMatrix.set(face);
				cullByMatrix = true;
				writeUniforms(view, LIGHT_LIST, -1);
				cullByMatrix = false;
				device.writeBuffer(counts, (long) CulledLists.countAt(LIGHT_LIST, 0, 0, 0, blockCapacity) * Integer.BYTES, listZero);
				device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
				device.setRegion(target, x, y, size, size);
				device.clearDepth(target, 1);
				drawCulled(LIGHT_LIST, target, shadowProgram, shadowProgram, atlasTexture);
				structures.drawShadow(target, atlasTexture, uniforms, face, view.cameraX(), view.cameraY(), view.cameraZ());
			});
			timings.end(SHADOW);
		} else {
			drawFar(view);
		}
		// (each timed as a part of the whole frame while it is being told: diag.WholeFrame)
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.STRUCTURES_AND_GUEST);
		drawStructuresAndGuest(view, sections);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.STRUCTURES_AND_GUEST);
		findBending(view);
		// (the frame's numbers are written first: the tracer takes the view's matrix and the camera's place from them, and
		// what stands in them before this is whatever pass came last, a shadow map's or a light's among them)
		if (sunTracer != null)
			writeUniforms(view, 0);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
		traceSun(view);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.RAYS);
		farTracedLast = farTraced();
		if (sections && shadows.active() && mapsAfterRays)
			drawShadowMaps(view, cullBuffers, pyramidList, atlasList, (table.slotCount() + 63) / 64, true);
		writeUniforms(view, 0);

		device.pushDebugGroup("terrain resolve");
		timings.begin(RESOLVE);
		List<TextureBinding> layers = textures();
		layers.add(bound(FOR_RESOLVE, 0, targets.albedo, layerSampler));
		layers.add(bound(FOR_RESOLVE, 1, targets.normal, layerSampler));
		layers.add(bound(FOR_RESOLVE, 2, targets.material, layerSampler));
		layers.add(bound(FOR_RESOLVE, 3, targets.light, layerSampler));
		layers.add(bound(FOR_RESOLVE, 4, targets.depthCopy, layerSampler));
		layers.add(bound(FOR_RESOLVE, 5, texture(view.lightmapHandle(), false), lightmapSampler));
		if (shadows.active()) {
			layers.add(bound(FOR_RESOLVE, 6, shadows.depth(0), shadowSampler));
			layers.add(bound(FOR_RESOLVE, 7, shadows.depth(1), shadowSampler));
		}
		if (lights.lightShadows != null)
			layers.add(bound(FOR_RESOLVE, 8, lights.lightShadows, shadowSampler));
		layers.add(bound(FOR_RESOLVE, 9, targets.history, layerSampler));
		if (lights.lightCells != null)
			layers.add(bound(FOR_RESOLVE, 11, lights.lightCells, layerSampler));
		farLamps.bind(layers, layerSampler);
		// (solid terrain reads the drawn maps where it has no traced answer, as before: far terrain among it, when far terrain
		// is not in the rays' world; when it is, nothing reads the far map in a frame with traced answers)
		if (farShadowActive)
			layers.add(bound(FOR_RESOLVE, 13, far.shadowTexture(), shadowSampler));
		if (tracedLight != null) {
			layers.add(new TextureBinding(12, tracedLight, layerSampler));
			layers.add(new TextureBinding(15, steadySun[steadyTurn], layerSampler));
			layers.add(new TextureBinding(24, steadyTint[steadyTurn], layerSampler));
			// (each lamp's colour through glass, where the tracer keeps them)
			GpuTexture lampColours = sunTracer != null ? sunTracer.lampColourImage() : null;
			if (lampColours != null)
				layers.add(new TextureBinding(23, lampColours, layerSampler));
			if (bounceTraced)
				layers.add(new TextureBinding(16, gatheredBounce[steadyTurn], layerSampler));
			if (lampsSteadied)
				layers.add(new TextureBinding(10, steadyLamps[steadyTurn], layerSampler));
		}
		if (tracedMirror != null)
			layers.add(new TextureBinding(14, tracedMirror, layerSampler));
		device.drawFullscreen(resolveProgram, null, layers, uniforms);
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
			atlases.add(bound(FOR_GBUFFER, 0, texture(view.atlasHandle(), true), atlasSampler));
			atlases.add(bound(FOR_GBUFFER, 1, normalAtlas, atlasSampler));
			atlases.add(bound(FOR_GBUFFER, 2, specularAtlas, atlasSampler));
			device.pushDebugGroup("moving structures");
			structures.drawGbuffer(targets.gbuffer, atlases, uniforms, steady(view), view.cameraX(), view.cameraY(), view.cameraZ());
			device.popDebugGroup();
		}
		if (gbufferGuest != null) {
			device.pushDebugGroup("foreign geometry into the g-buffer");
			partOcclusion.frame(pyramidBuilt ? targets.pyramid : null, layerSampler);
			gbufferGuest.drawIntoGbuffer(new GbufferGuest.Frame(device, targets.gbuffer, normalAtlas, specularAtlas, atlasSampler, view, settings.engineLighting(), sunTracer, partOcclusion));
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
				terrain.forEachBending((section, marks) -> {
					double x = SectionKey.x(section) * 16.0 - cameraX, y = SectionKey.y(section) * 16.0 - cameraY, z = SectionKey.z(section) * 16.0 - cameraZ;
					for (int kind = 0; kind < 2; kind++)
						if (Bending.has(marks, kind * 6))
							bending.add(kind == 0 ? Bending.PORTAL : Bending.HEAT, matrix, (float) (x + marks[kind * 6]), (float) (y + marks[kind * 6 + 1]),
								(float) (z + marks[kind * 6 + 2]), (float) (x + marks[kind * 6 + 3]), (float) (y + marks[kind * 6 + 4]), (float) (z + marks[kind * 6 + 5]));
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
		far.updateShadow(shadows.active() && !farTracedLast, view.lightX(), view.lightY(), view.lightZ(), indices, uniforms, farShadowStep);
		device.popDebugGroup();
		farShadowActive = shadows.active() && !farTracedLast && far.shadowReady();
		timings.end(FAR_SHADOW);
	}

	/**
	 * Draws what one culling pass chose: one call per ring, kind of quad and mesh buffer, each reading how many commands it
	 * has from the GPU. The rings are drawn nearest first; within each, the quads no fragment of which may be thrown away
	 * first, with {@code plainProgram}, and the rest after them with {@code program} (CulledLists). Each section is in one
	 * ring, and its quads are split between the two kinds' commands, so every quad is drawn once.
	 */
	private void drawCulled(int pass, GpuFramebuffer target, GpuProgram plainProgram, GpuProgram program, List<TextureBinding> textures) {
		List<BufferBinding> storage = tableStorage;
		for (int ring = 0; ring < CulledLists.ringsOf(pass); ring++)
			for (int kind = 0; kind < CulledLists.KINDS; kind++)
				for (int block = 0; block < table.blockCount(); block++) {
					int sections = table.sectionsInBlock(block);
					if (sections == 0)
						continue;
					long first = CulledLists.commandAt(ring, kind, block, blockCapacity, listCapacity);
					long count = CulledLists.countAt(pass, ring, kind, block, blockCapacity);
					device.drawIndexedIndirectCount(target, kind == 0 ? plainProgram : program, layout, terrain.meshBuffer(block), indices, culledCommands,
						first * COMMAND_BYTES, counts, count * Integer.BYTES, (int) Math.min((long) sections * CulledLists.PER_SECTION, listCapacity),
						textures, storage, uniforms, DrawState.OPAQUE);
					callsThisFrame++;
				}
	}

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
		if (tracer == sunTracer)
			return;
		// The solid meshes move into memory the new tracer can read where they lie, or back into the device's own, before
		// the old tracer is closed: the meshes may be in its memory.
		terrain.setMeshBufferSource(tracer == null ? null : tracer.meshBuffers());
		// (far terrain lets go of what it gave the old tracer while that is still open)
		far.setTracer(null);
		if (sunTracer != null)
			sunTracer.close();
		sunTracer = tracer;
		// (moving structures are given to a new tracer whole; a closed one has let go of them itself)
		structures.setTracer(tracer);
		// (far terrain is given to it patch by patch, from far terrain's workers)
		far.setTracer(settings.tracedFarTerrain() ? tracer : null);
		tracedLight = null;
		tracerAtlas = null;
		tracerFailed = false;
		lateRays = null;
		tracedMapsMade = false;
		// (no rays, nothing to steady: the lamps' pictures go, and the rays' other pictures; with a new tracer they are made
		// again when first wanted)
		closeSteadyLamps();
		closeTracedTargets();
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
		return sunTracer;
	}

	/** This frame's rays: the frame's depth is drawn where the tracer reads it, and the tracer is asked. */
	private void traceSun(View view) {
		tracedLight = null;
		tracedMirror = null;
		bounceTraced = false;
		tracedMapsMade = false;
		lampsHalf = -1;
		// (what the lamps' steadying made last frame is there to build on only if it was made last frame)
		boolean lampsLastFrame = lampsSteadied;
		lampsSteadied = false;
		lampsNowhere = false;
		airLampsMade = false;
		if (sunTracer == null || tracerFailed) {
			// (no rays will be sent until a tracer is set again, which makes them afresh: nothing is to be steadied)
			closeTracedTargets();
			return;
		}
		if (!shadows.active() || !settings.engineLighting() || layerShown() || targets.gbuffer == null)
			return;
		try {
			GpuTexture image = sunTracer.depthImage(targets.width, targets.height);
			if (image == null)
				return;
			ensureTracedTargets();
			// (stored by a compute shader, not drawn: shaders/trace/depth.comp says why)
			device.dispatchCompute(traceDepthProgram, List.of(),
				List.of(new TextureBinding(0, targets.depthCopy, layerSampler), new TextureBinding(1, targets.normal, layerSampler), new TextureBinding(2, targets.material, layerSampler)),
				List.of(new ImageBinding(0, image, 0)), uniforms,
				(sunTracer.imageExtent(image)[0] + 7) / 8, (sunTracer.imageExtent(image)[1] + 7) / 8, 1);
			// the block atlas, for rays to read where quads have holes: sent when it is first seen and when it is made again
			GpuTexture blocks = texture(view.atlasHandle(), true);
			if (blocks != tracerAtlas || blocks.width() != tracerAtlasWidth || blocks.height() != tracerAtlasHeight) {
				tracerAtlas = blocks;
				tracerAtlasWidth = blocks.width();
				tracerAtlasHeight = blocks.height();
				ByteBuffer pixels = direct(blocks.width() * blocks.height() * 4);
				device.readTexture(blocks, 0, pixels);
				sunTracer.setAtlas(pixels, blocks.width(), blocks.height());
			}
			int lit = Math.min(lights.lightCount, 63);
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
				gatherTranslucent(view);
				if (mirroring && !items.isEmpty()) {
					int sections = sectionsThisFrame, calls = callsThisFrame;
					submit(waterDepthTarget, traceWaterProgram, List.of(), DrawState.OPAQUE);
					// (not counted among the sections drawn: they are drawn for the picture later)
					sectionsThisFrame = sections;
					callsThisFrame = calls;
				}
				// (the pass's number tells the shader whether mirrored rays are wanted, or the image only cleared for bounced light)
				writePass(mirroring ? 1 : 0);
				device.dispatchCompute(traceMirrorProgram, List.of(),
					List.of(new TextureBinding(0, targets.depthCopy, layerSampler), new TextureBinding(1, targets.normal, layerSampler), new TextureBinding(2, targets.material, layerSampler),
						new TextureBinding(3, waterDepth, layerSampler)),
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
			GpuBuffer maps = sunTracer.sunMaps(mapViews, 2 * SunShadowMaps.SHADOW_DEPTH);
			sunTracer.setBentLight(settings.tracedRefraction());
			// (half the lamps at each pixel where so set, the half changing every frame: the lighting pass and the lamps'
			// steadying are told which, uRayShares and the lamps' region)
			int half = settings.tracedLampRays() >= 2 ? rayTurns++ & 1 : -1;
			sunTracer.setRayShares(half < 0 ? 0 : 1 + half, settings.tracedBounceRays());
			sunTracer.setFaintLamps(settings.tracedFaintLamps() >= 2 ? FAINT_LAMPS_SHARE : 0);
			tracedLight = sunTracer.trace(view.cameraX(), view.cameraY(), view.cameraZ(), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK + 4), block.bytes.getInt(FrameUniforms.CAMERA_BLOCK + 8), block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION),
				block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION + 4), block.bytes.getFloat(FrameUniforms.CAMERA_FRACTION + 8), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION + 4), block.bytes.getFloat(FrameUniforms.SUN_DIRECTION + 8), tracerLights, lit,
				mirror != null ? mirrorLight : null);
			if (tracedLight != null && maps != null)
				makeTracedMaps(maps);
			lampsHalf = tracedLight != null ? half : -1;
			tracedMirror = tracedLight != null && mirroring ? mirror : null;
			bounceTraced = tracedLight != null && mirror != null && bouncing;
			if (tracedLight != null) {
				// the sun's answer and the colour glass gave it, steadied over time (shaders/trace/denoise.frag)
				steadyTurn ^= 1;
				device.drawFullscreen(traceDenoiseProgram, steadySunTarget[steadyTurn], List.of(new TextureBinding(0, tracedLight, layerSampler),
					new TextureBinding(1, targets.depthCopy, layerSampler), new TextureBinding(2, steadySun[steadyTurn ^ 1], lightmapSampler),
					new TextureBinding(3, steadyTint[steadyTurn ^ 1], lightmapSampler)), uniforms);
				// (the bounced light's pictures are held only while it is gathered; switched on again, it starts from none, as
				// after a change of the frame's size)
				if (!bouncing)
					closeBounce();
				if (bounceTraced) {
					ensureBounce();
					device.drawFullscreen(traceBounceProgram, gatheredBounceTarget[steadyTurn], List.of(new TextureBinding(0, mirror, layerSampler),
						new TextureBinding(1, targets.depthCopy, layerSampler), new TextureBinding(2, gatheredBounce[steadyTurn ^ 1], lightmapSampler),
						new TextureBinding(3, targets.normal, layerSampler)), uniforms);
				}
				// the lamps' answers, while they are still in the tracer's image: steadied for the lighting pass, and kept aside
				// for the light in the air, which is drawn after the late rays have taken the image over
				if (lights.lightCount > 0) {
					timings.begin(LAMP_SHADOWS);
					steadyLampShadows(view, lampsLastFrame);
					timings.end(LAMP_SHADOWS);
				}
			}
		} catch (RuntimeException e) {
			// the shadow maps are still there: traced shadows stop, and the picture goes on with the maps
			tracerFailed = true;
			tracedLight = null;
			tracedMirror = null;
			org.slf4j.LoggerFactory.getLogger("Aetheris").error("Traced shadows failed and are off until switched on again; the shadow maps are used", e);
		}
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
	private void steadyLampShadows(View view, boolean lastFrame) {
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
		writeLamps();
		List<ImageBinding> images = air ? List.of(new ImageBinding(0, steadyLamps[steadyTurn], 0), new ImageBinding(1, airLamps, 0))
			: List.of(new ImageBinding(0, steadyLamps[steadyTurn], 0));
		device.dispatchCompute(traceLampsProgram, List.of(new BufferBinding(0, lampsRegion)), List.of(new TextureBinding(0, tracedLight, layerSampler),
			new TextureBinding(1, targets.depthCopy, layerSampler), new TextureBinding(2, steadyLamps[steadyTurn ^ 1], lightmapSampler),
			new TextureBinding(3, targets.normal, layerSampler), new TextureBinding(4, lights.lightCells, layerSampler),
			new TextureBinding(5, texture(view.lightmapHandle(), false), lightmapSampler)), images, uniforms,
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
			steadySun[i] = targets.layer("traced sun, steadied " + i, TextureFormat.R32F);
			// (ten bits a colour: steadied a little at a time, eight bits would stop short of the colour by a few steps)
			steadyTint[i] = targets.layer("traced sun's colour, steadied " + i, TextureFormat.RGB10_A2);
			steadySunTarget[i] = device.createFramebuffer(new FramebufferDesc("traced sun, steadied " + i, List.of(steadySun[i], steadyTint[i]), null));
			device.clearColor(steadySunTarget[i], 0, 1, 0, 0, 0);
			device.clearColor(steadySunTarget[i], 1, 1, 1, 1, 1);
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
		if (gatheredBounce[0] == null)
			return;
		for (int i = 0; i < 2; i++) {
			gatheredBounceTarget[i].close();
			gatheredBounce[i].close();
			gatheredBounceTarget[i] = null;
			gatheredBounce[i] = null;
		}
	}

	/** Lets go of every picture only the rays' passes use (with the G-buffer, and when there are no rays to send). */
	private void closeTracedTargets() {
		closeBounce();
		if (steadySun[0] == null)
			return;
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
			steadyLampsHeld[i] = LampReach.none();
		}
	}

	/** Sends the lamps' four numbers alone (uLamps); everything else in the block stays as {@link #writeUniforms} last sent it. */
	private void writeLamps() {
		putLamps(block.bytes, FrameUniforms.LAMPS);
		block.sendMember(FrameUniforms.LAMPS);
	}

	private void putLamps(ByteBuffer into, int at) {
		// (z: 1 with this frame's steadied picture bound, 2 when no pixel has a steadied share and nothing is to be read)
		into.putFloat(at, settings.eyeBlockLight()).putFloat(at + 4, settings.eyeSkyLight()).putFloat(at + 8, lampsSteadied ? 1 : lampsNowhere ? 2 : 0)
			.putFloat(at + 12, lampsKept ? 1 : 0);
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
			writePass(i);
			device.drawFullscreenDepth(sunMapProgram, tracedMapTargets[i], List.of(), List.of(new BufferBinding(0, traced)), uniforms);
		}
		tracedMapsMade = true;
	}

	/**
	 * The sun's map to read in place of drawn map {@code i}: with rays, the one traced this frame (for the passes that
	 * read the world from the sun's side, and what has no traced answer of its own); otherwise the drawn one.
	 */
	private GpuTexture sunMap(int i) {
		return tracedMapsMade ? tracedMaps[i] : shadows.depth(i);
	}

	/**
	 * The late rays (SunTracer.traceLate), sent where the game draws its blended terrain, by when it has drawn the
	 * entities, block entities and whatever other mods draw over the terrain: from each of those pixels, and from each
	 * pixel whose nearest thing is water or glass, a ray towards the sun, its start stored by shaders/trace/late.comp. The
	 * water and glass are drawn first, depth only, to say where they are (shaders/trace/seethrough.frag), into the
	 * picture the mirrored rays' water was drawn into earlier in the frame, which has been read by now.
	 *
	 * @return whether rays were sent, and their answers are to be read
	 */
	private boolean traceLate(View view) {
		lateRays = null;
		if (sunTracer == null || tracedLight == null || tracerFailed || layerShown() || !targets.fits(view))
			return false;
		gatherTranslucent(view);
		lateGathered = true;
		boolean foreign = settings.relightForeign() && settings.engineLighting();
		boolean structuresSeeThrough = structures.anyBlended();
		if (!foreign && items.isEmpty() && !structuresSeeThrough)
			return false;
		GpuTexture image = sunTracer.lateImage();
		if (image == null)
			return false;
		device.pushDebugGroup("late rays");
		try {
			device.clearColor(waterDepthTarget, 0, 1, 0, 0, 0);
			if (!items.isEmpty() || structuresSeeThrough) {
				device.clearDepth(waterDepthTarget, 1);
				int sections = sectionsThisFrame, calls = callsThisFrame;
				submit(waterDepthTarget, seeThroughProgram, List.of(new TextureBinding(0, texture(view.atlasHandle(), true), atlasSampler)), DrawState.OPAQUE);
				// (not counted among the sections drawn: they are drawn for the picture next)
				sectionsThisFrame = sections;
				callsThisFrame = calls;
				// and the glass and water of moving structures, which are drawn with the terrain's (MovingStructures)
				structures.drawSeeThrough(waterDepthTarget, List.of(new TextureBinding(0, texture(view.atlasHandle(), true), atlasSampler)), uniforms, steady(view),
					view.cameraX(), view.cameraY(), view.cameraZ());
			}
			// (the pass's number tells the shader whether what others drew is to be given rays: only while it is relit; and it
			// says in the tracer's buffer whether it stored any start, or in one of the renderer's own for a tracer with none)
			writePass(foreign ? 1 : 0);
			GpuBuffer groups = sunTracer.lateGroups();
			if (groups == null) {
				if (lateGroupsUnused == null)
					lateGroupsUnused = device.createBuffer(new BufferDesc("late rays' groups, for a tracer that keeps none", 256, BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
				groups = lateGroupsUnused;
			}
			device.dispatchCompute(traceLateProgram, List.of(new BufferBinding(0, groups)),
				List.of(new TextureBinding(0, targets.sharedDepth, layerSampler), new TextureBinding(1, targets.depthCopy, layerSampler), new TextureBinding(2, targets.albedo, layerSampler),
					new TextureBinding(3, waterDepth, layerSampler)),
				List.of(new ImageBinding(0, image, 0)), uniforms, (sunTracer.imageExtent(image)[0] + 7) / 8, (sunTracer.imageExtent(image)[1] + 7) / 8, 1);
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
	 * Draws the light in the air over the solid world, the clouds, and the water and glass: shafts where the sun's light
	 * gets past terrain and clouds, and dark air where it does not. It asks the sun's shadow maps: with rays, the sun's
	 * maps traced by rays (sunMap), in which block entities and moving structures stand as the terrain does; entities are
	 * in neither and do not block it. Only while there are shadow maps to ask.
	 * <p>
	 * With light sources in use, the lamps' light caught in the same air too (docs/phases/14): a glow round each lamp,
	 * stopped by terrain as far as can be told without asking at every step. What the pass is given for that: the
	 * terrain's own depth, normals and light levels at the end of each line of sight, the rays' answers there as kept aside (with
	 * rays), and the lamps' shadow pictures (without rays; with them the pictures may not be drawn at all).
	 */
	private void drawVolumetric(View view) {
		if (settings.volumetric() <= 0 || !shadows.active() || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		timings.begin(SHAFTS);
		device.pushDebugGroup("light in the air");
		List<TextureBinding> asked = textures();
		asked.add(bound(FOR_SHAFTS, 0, targets.sharedDepth, layerSampler));
		// (with rays, the sun's maps traced by rays: the air is lit as the rays find the sun reaches it)
		asked.add(bound(FOR_SHAFTS, 6, sunMap(0), shadowSampler));
		asked.add(bound(FOR_SHAFTS, 7, sunMap(1), shadowSampler));
		if (lights.lightCount > 0) {
			asked.add(bound(FOR_SHAFTS, 1, targets.depthCopy, layerSampler));
			asked.add(bound(FOR_SHAFTS, 2, targets.normal, layerSampler));
			asked.add(bound(FOR_SHAFTS, 3, targets.light, layerSampler));
			// (the rays' answers as kept aside for the air: the tracer's image holds the late rays' by now)
			if (tracedLight != null && airLampsMade)
				asked.add(bound(FOR_SHAFTS, 4, airLamps, layerSampler));
			else if (lights.lightShadows != null)
				asked.add(bound(FOR_SHAFTS, 8, lights.lightShadows, shadowSampler));
		}
		device.drawFullscreen(volumetricProgram, targets.shaftsTarget, asked, uniforms);
		// laid over the frame, smoothed between its pixels (the lightmap's sampler is the one that blends neighbours)
		List<TextureBinding> laid = textures();
		laid.add(bound(FOR_BLIT, 0, targets.shafts, lightmapSampler));
		device.drawFullscreenBlended(blitProgram, null, laid, uniforms);
		device.popDebugGroup();
		timings.end(SHAFTS);
	}

	private boolean cloudsActive(View view) {
		return settings.clouds() && settings.engineLighting() && !Float.isNaN(view.cloudHeight());
	}

	/**
	 * Draws the clouds over the finished solid world and over loaded water and glass, blended on top. The depth copy is the
	 * game's frame after blended terrain, so a cloud is kept only where it is nearer than whatever has been drawn at the
	 * pixel, and nearer water still wins where it is in front (B14).
	 */
	private void drawClouds(View view) {
		if (!cloudsActive(view) || layerShown() || !targets.fits(view))
			return;
		timings.begin(CLOUDS);
		device.pushDebugGroup("clouds");
		// The clouds read the frame's depth to be hidden by what is nearer: everything drawn so far, the terrain, far terrain,
		// the blended terrain, entities and whatever other mods drew. They are drawn into a framebuffer of the frame's colour
		// alone, so that depth is attached to nothing being drawn into and is read as it lies. (They were drawn into the
		// game's own framebuffer, which has it attached, and so read a copy of it made each frame: review TR8.)
		List<TextureBinding> read = textures();
		read.add(bound(FOR_CLOUDS, 0, targets.sharedDepth, layerSampler));
		device.drawFullscreenBlended(cloudsProgram, frameColourTarget(view), read, uniforms);
		device.popDebugGroup();
		timings.end(CLOUDS);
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
		// (the sky binds no texture, so no texture unit is saved)
		GfxDevice.StateScope scope = device.preserveState(0);
		try {
			skyDrawn = true;
			writeUniforms(view, 0);
			timings.begin(SKY);
			device.pushDebugGroup("sky");
			device.drawFullscreen(skyProgram, null, List.of(), uniforms);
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
			frameTarget = device.createFramebuffer(new FramebufferDesc("the frame's colour", List.of(frameColor(view)), null));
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
	}

	private GpuTexture frameColor(View view) {
		if (frameColor == null || frameColorHandle != view.colorHandle()) {
			frameColor = device.importTexture("game colour", view.colorHandle());
			frameColorHandle = view.colorHandle();
		}
		return frameColor;
	}

	/**
	 * Keeps the picture as it stands now, with the solid world relit, the blended terrain drawn and the light in the air
	 * laid over both, for the next frame's reflections to read; and the view it was drawn from, so a point can be found
	 * in it again.
	 */
	/**
	 * Bloom: what gives off light glows beyond its own outline. Drawn last, over everything, and after the picture has
	 * been kept for the next frame's reflections (which would otherwise bloom a second time).
	 */
	private void drawBloom(View view) {
		if (settings.bloom() <= 0 || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		device.pushDebugGroup("bloom");
		device.drawFullscreen(bloomBrightProgram, targets.bloomTarget[0], List.of(new TextureBinding(0, frameColor(view), layerSampler), new TextureBinding(1, targets.light, layerSampler),
			new TextureBinding(2, targets.albedo, layerSampler), new TextureBinding(3, targets.sharedDepth, layerSampler), new TextureBinding(4, targets.depthCopy, layerSampler),
			new TextureBinding(5, targets.handBefore, layerSampler), new TextureBinding(6, targets.blendedGlow, layerSampler)), uniforms);
		// spread a little: across into the spare, down into "near"
		device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(0, targets.bloom[0], lightmapSampler)), uniforms);
		device.drawFullscreen(bloomDownProgram, targets.bloomTarget[0], List.of(new TextureBinding(0, targets.bloom[2], lightmapSampler)), uniforms);
		// and a lot: three times more, from "near" into "wide"
		device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(0, targets.bloom[0], lightmapSampler)), uniforms);
		device.drawFullscreen(bloomDownProgram, targets.bloomTarget[1], List.of(new TextureBinding(0, targets.bloom[2], lightmapSampler)), uniforms);
		for (int more = 0; more < 2; more++) {
			device.drawFullscreen(bloomAcrossProgram, targets.bloomTarget[2], List.of(new TextureBinding(0, targets.bloom[1], lightmapSampler)), uniforms);
			device.drawFullscreen(bloomDownProgram, targets.bloomTarget[1], List.of(new TextureBinding(0, targets.bloom[2], lightmapSampler)), uniforms);
		}
		device.drawFullscreenBlended(bloomCompositeProgram, null, List.of(new TextureBinding(0, targets.bloom[0], lightmapSampler), new TextureBinding(1, targets.bloom[1], lightmapSampler)),
			uniforms);
		device.popDebugGroup();
	}

	/**
	 * Keeps the picture as it stands, to know the hand by: call just before the game draws the hand, and
	 * {@link #relightHand} after it has.
	 */
	public void beforeHand() {
		handBeforeKept = false;
		View view = lastView;
		if (view == null || !settings.relightForeign() || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			device.drawFullscreen(copyProgram, targets.handBeforeTarget, List.of(new TextureBinding(0, frameColor(view), layerSampler)), uniforms);
			handBeforeKept = true;
		} finally {
			scope.close();
		}
	}

	private void keepHistory(View view) {
		historyValid = false;
		if (!settings.reflections() || !settings.engineLighting() || layerShown() && debugLayer != DebugLayer.REFLECTIONS || !targets.fits(view))
			return;
		timings.begin(HISTORY);
		List<TextureBinding> frame = textures();
		frame.add(bound(FOR_FRAME_COPY, 0, frameColor(view), layerSampler));
		device.drawFullscreen(copyProgram, targets.historyTarget, frame, uniforms);
		timings.end(HISTORY);
		// (without its jitter: a point is found again in the kept picture where it was, not where that frame's shift put it)
		previousViewProjection.set(steady(view));
		previousX = view.cameraX();
		previousY = view.cameraY();
		previousZ = view.cameraZ();
		historyValid = true;
	}

	/**
	 * Relights what the game and other mods have drawn over the terrain since it was lit: entities, block entities,
	 * anything drawn with a shader of its own. Run where the game is about to draw its blended terrain, which is after
	 * all of those. Nothing about how they are drawn is changed; their pixels are found by depth and rewritten.
	 */
	/** The view of the frame's last solid pass, for the hand, which is drawn after the world. */
	private View lastView;
	/** While the hand is being relit: the block and sky light where the player stands, 0 to 240. Otherwise -1. */
	private float handBlockLight = -1, handSkyLight;

	/**
	 * Relights the player's hand, which the game draws after the world and after clearing the frame's depth.
	 *
	 * @param blockLight the block light where the player stands, 0 to 15
	 * @param skyLight   the sky light there, 0 to 15
	 */
	public void relightHand(int blockLight, int skyLight) {
		if (lastView == null || !handBeforeKept)
			return;
		handBeforeKept = false;
		GfxDevice.StateScope scope = device.preserveState();
		try {
			handBlockLight = blockLight * 16;
			handSkyLight = skyLight * 16;
			writeUniforms(lastView, 0);
			relightForeign(lastView, false);
			// a light carried glows, and its glow is spread as the glow of the world was (which is done by now)
			if (settings.heldReach() > 0 && settings.heldSides() != 0)
				drawBloom(lastView);
		} finally {
			handBlockLight = -1;
			scope.close();
		}
	}

	private void relightForeign(View view) {
		relightForeign(view, true);
	}

	/** -Daetheris.relightCopy=true relights by way of a copy, as it used to be done (see relightForeign). */
	private static final boolean FOREIGN_COPY = Boolean.getBoolean("aetheris.relightCopy");

	/** The copy's textures, made only when the copy is used; two more the size of the frame. */
	private void ensureForeignCopy() {
		if (foreignTarget != null)
			return;
		foreignColor = targets.layer("foreign colour", TextureFormat.RGBA8);
		foreignDepth = targets.layer("foreign depth", TextureFormat.R32F);
		foreignTarget = device.createFramebuffer(new FramebufferDesc("foreign copy", List.of(foreignColor, foreignDepth), null));
	}

	private void relightForeign(View view, boolean timed) {
		if (!settings.relightForeign() || !settings.engineLighting() || layerShown() || !targets.fits(view))
			return;
		frameColor(view);
		if (timed)
			timings.begin(FOREIGN);
		device.pushDebugGroup("relight foreign geometry");
		List<TextureBinding> textures = textures();
		if (FOREIGN_COPY) {
			// the old way, kept for a driver that will not let a pass read the pixel it writes: copy the pixels aside first
			ensureForeignCopy();
			device.clearColor(foreignTarget, 0, 0, 0, 0, 0);
			device.clearColor(foreignTarget, 1, 1, 0, 0, 0);
			device.drawFullscreen(foreignCopyProgram, foreignTarget, List.of(new TextureBinding(0, frameColor, layerSampler),
				new TextureBinding(1, targets.sharedDepth, layerSampler), new TextureBinding(2, targets.albedo, layerSampler), new TextureBinding(3, targets.depthCopy, layerSampler)),
				uniforms);
			textures.add(bound(FOR_FOREIGN, 0, foreignColor, layerSampler));
			textures.add(bound(FOR_FOREIGN, 1, foreignDepth, layerSampler));
			textures.add(bound(FOR_FOREIGN, 2, targets.albedo, layerSampler));
			textures.add(bound(FOR_FOREIGN, 3, targets.light, layerSampler));
			textures.add(bound(FOR_FOREIGN, 5, texture(view.lightmapHandle(), false), lightmapSampler));
		} else {
			// One pass, over the frame itself: each pixel reads its own colour and depth from the frame and, if someone
			// other than the engine drew it, writes it back relit. (There used to be a pass before this one that copied
			// those pixels into two more frame-sized textures, only so that this one could read them.)
			device.readOwnPixels();
			textures.add(bound(FOR_FOREIGN, 0, frameColor, layerSampler));
			textures.add(bound(FOR_FOREIGN, 1, targets.sharedDepth, layerSampler));
			textures.add(bound(FOR_FOREIGN, 2, targets.albedo, layerSampler));
			textures.add(bound(FOR_FOREIGN, 3, targets.light, layerSampler));
			textures.add(bound(FOR_FOREIGN, 4, targets.depthCopy, layerSampler));
			textures.add(bound(FOR_FOREIGN, 9, targets.handBefore, layerSampler));
			textures.add(bound(FOR_FOREIGN, 5, texture(view.lightmapHandle(), false), lightmapSampler));
		}
		if (shadows.active()) {
			// (with rays, the sun's maps traced by rays, for the hand and what has no late ray of its own)
			textures.add(bound(FOR_FOREIGN, 6, sunMap(0), shadowSampler));
			textures.add(bound(FOR_FOREIGN, 7, sunMap(1), shadowSampler));
		}
		if (lights.lightShadows != null)
			textures.add(bound(FOR_FOREIGN, 8, lights.lightShadows, shadowSampler));
		if (lights.lightCells != null)
			textures.add(bound(FOR_FOREIGN, 11, lights.lightCells, layerSampler));
		farLamps.bind(textures, layerSampler);
		if (lateRays != null)
			textures.add(bound(FOR_FOREIGN, 12, lateRays, layerSampler));
		device.drawFullscreen(foreignLightProgram, null, textures, uniforms);
		device.popDebugGroup();
		if (timed) {
			timings.end(FOREIGN);
			foreignRelit = true;
		}
	}

	private void drawTranslucent(View view) {
		// With rays, what was drawn after the frame's own rays were sent is given rays of its own, before anything that
		// reads their answers; the frame's numbers say so.
		if (sunTracer != null) {
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.LATE_RAYS);
			traceLate(view);
			com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.LATE_RAYS);
			writeUniforms(view, 0);
		}
		relightForeign(view);
		// Glowing text the engine draws (the signs': PreparedText), after the relighting, which leaves it as the game draws
		// it, and before the water and glass, through which it is seen
		if (afterRelight != null)
			afterRelight.run();
		timings.begin(BLENDED);
		try {
			// Which blended sections are in view is found out first: with none (no water or glass to be seen), the copy
			// below has no reader, and it is a copy of the whole frame. It used to be made every frame, and before this
			// stage's timing began, so that its cost was in no stage's figure.
			// (the late rays have gathered them already, when they were sent)
			if (!lateGathered)
				gatherTranslucent(view);
			lateGathered = false;
			if (!items.isEmpty() || structures.anyBlended()) {
				// water bends the view of what is behind it, so it needs that picture to read while it is itself being drawn
				if (targets.fits(view)) {
					List<TextureBinding> frame = textures();
					frame.add(bound(FOR_FRAME_COPY, 0, frameColor(view), layerSampler));
					device.drawFullscreen(copyProgram, targets.behindWaterTarget, frame, uniforms);
				}
				// (the blended pass reads last frame's picture for its reflections; this frame's is kept once it has)
				drawTranslucentSections(view);
			}
		} finally {
			timings.end(BLENDED);
		}
		drawClouds(view);
		// The light in the air is laid over everything, the water and glass included, so it comes after them. (It came
		// before them at first, and near water, which it never reached, did not match far water, which it did.)
		drawVolumetric(view);
		keepHistory(view);
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.BLOOM);
		drawBloom(view);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.BLOOM);
	}

	/** Draws the blended sections that {@link #gatherTranslucent} found, farthest first. */
	private void drawTranslucentSections(View view) {
		items.sort(FARTHEST_FIRST);
		device.pushDebugGroup("terrain translucent");
		List<TextureBinding> textures = textures();
		textures.add(bound(FOR_FORWARD, 0, texture(view.atlasHandle(), true), atlasSampler));
		textures.add(bound(FOR_FORWARD, 1, texture(view.lightmapHandle(), false), lightmapSampler));
		textures.add(bound(FOR_FORWARD, 2, normalAtlas, atlasSampler));
		textures.add(bound(FOR_FORWARD, 3, specularAtlas, atlasSampler));
		if (shadows.active()) {
			// (with rays, the sun's maps traced by rays, for a surface behind the nearest one at a pixel)
			textures.add(bound(FOR_FORWARD, 6, sunMap(0), shadowSampler));
			textures.add(bound(FOR_FORWARD, 7, sunMap(1), shadowSampler));
		}
		if (lateRays != null) {
			textures.add(bound(FOR_FORWARD, 13, lateRays, layerSampler));
			textures.add(bound(FOR_FORWARD, 14, waterDepth, layerSampler));
		}
		if (lights.lightShadows != null)
			textures.add(bound(FOR_FORWARD, 8, lights.lightShadows, shadowSampler));
		if (targets.gbuffer != null) {
			// (the solid terrain's depth says by itself where there is solid terrain: the layer is cleared to "none")
			textures.add(bound(FOR_FORWARD, 4, targets.depthCopy, layerSampler));
			textures.add(bound(FOR_FORWARD, 9, targets.history, layerSampler));
			textures.add(bound(FOR_FORWARD, 12, targets.behindWater, lightmapSampler));
		}
		if (lights.lightCells != null)
			textures.add(bound(FOR_FORWARD, 11, lights.lightCells, layerSampler));
		farLamps.bind(textures, layerSampler);
		if (tracedMirror != null)
			textures.add(new TextureBinding(5, tracedMirror, layerSampler));
		// drawn into the frame's own colour with the glow beside it (lighting off, or no G-buffer: into the frame alone)
		GpuFramebuffer target = null;
		if (settings.engineLighting() && targets.fits(view)) {
			if (blendedTarget == null || blendedTargetColour != view.colorHandle()) {
				if (blendedTarget != null)
					blendedTarget.close();
				blendedTarget = device.createFramebuffer(new FramebufferDesc("blended terrain and its glow", List.of(frameColor(view), targets.blendedGlow), targets.sharedDepth));
				blendedTargetColour = view.colorHandle();
			}
			device.clearColor(blendedTarget, 1, 0, 0, 0, 0);
			target = blendedTarget;
		}
		submit(target, forwardProgram, textures, DrawState.TRANSLUCENT);
		// the blended quads of moving structures after the terrain's, ordered among themselves (the two are ordered by
		// layer, as the terrain's and the game's are)
		structures.drawBlended(target, textures, uniforms, steady(view), view.cameraX(), view.cameraY(), view.cameraZ());
		device.popDebugGroup();
	}

	/** Issues the gathered sections, in their order, as indirect draws: consecutive sections in one mesh buffer share a call. */
	private void submit(GpuFramebuffer target, GpuProgram program, List<TextureBinding> textures, DrawState state) {
		reserve(items.size());
		for (int i = 0; i < items.size(); i++) {
			Item item = items.get(i);
			int at = i * COMMAND_BYTES;
			commandBytes.putInt(at, item.indexCount);
			commandBytes.putInt(at + 4, 1);
			commandBytes.putInt(at + 8, 0);
			commandBytes.putInt(at + 12, item.baseVertex);
			// the draw's own number, by which the vertex shader finds its section's position
			commandBytes.putInt(at + 16, i);
			at = i * DRAW_BYTES;
			drawBytes.putFloat(at, item.x);
			drawBytes.putFloat(at + 4, item.y);
			drawBytes.putFloat(at + 8, item.z);
			drawBytes.putFloat(at + 12, 0);
		}
		// (both buffers are written to by position only, so each stands at its start; its limit says how much to send)
		device.writeBuffer(commands, 0, commandBytes.limit(items.size() * COMMAND_BYTES));
		device.writeBuffer(draws, 0, drawBytes.limit(items.size() * DRAW_BYTES));
		commandBytes.clear();
		drawBytes.clear();
		List<BufferBinding> storage = drawStorage;
		int start = 0;
		while (start < items.size()) {
			int block = items.get(start).block, end = start + 1;
			while (end < items.size() && items.get(end).block == block)
				end++;
			device.drawIndexedIndirect(target, program, layout, terrain.blendedMeshBuffer(block), indices, commands, (long) start * COMMAND_BYTES,
				end - start, textures, storage, uniforms, state);
			callsThisFrame++;
			start = end;
		}
		sectionsThisFrame += items.size();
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
			.putFloat(FrameUniforms.PYRAMID + 8, targets.pyramidLevels).putFloat(FrameUniforms.PYRAMID + 12, handBlockLight >= 0 ? 1 + 2 * (settings.heldReach() > 0 ? settings.heldSides() : 0) + Math.min(settings.heldReach(), 15) / 16 : 0);
		if (handBlockLight >= 0)
			u.putFloat(FrameUniforms.SUN_DIRECTION + 12, handBlockLight).putFloat(FrameUniforms.SUN_COLOR + 12, handSkyLight);
		// How much of a day this is, by the game's own light from the sky and not by the sun's strength: at dawn the game's
		// light is at its day level well before the sun is up to strength, and exposure that waited for the sun left the
		// morning a quarter brighter than vanilla.
		float day = view.daylight();
		boolean cloudy = cloudsActive(view);
		u.putFloat(FrameUniforms.CLOUDS, cloudy ? view.cloudHeight() : 0).putFloat(FrameUniforms.CLOUDS + 4, view.cloudDrift()).putFloat(FrameUniforms.CLOUDS + 8, cloudy ? 1 : 0).putFloat(FrameUniforms.CLOUDS + 12, view.cloudCover());
		u.putFloat(FrameUniforms.SKY, view.sunX()).putFloat(FrameUniforms.SKY + 4, view.sunY()).putFloat(FrameUniforms.SKY + 8, view.sunZ()).putFloat(FrameUniforms.SKY + 12, view.stars());
		u.putFloat(FrameUniforms.SKY_MORE, view.moonPhase()).putFloat(FrameUniforms.SKY_MORE + 4, skyDrawn ? 1 : 0).putFloat(FrameUniforms.SKY_MORE + 8, view.aurora()).putFloat(FrameUniforms.SKY_MORE + 12, view.eclipse());
		frameExposure = exposure(day) * settings.glareAdapt() * exposureGain;
		u.putFloat(FrameUniforms.TIME, view.seconds()).putFloat(FrameUniforms.TIME + 4, settings.waterRipples()).putFloat(FrameUniforms.TIME + 8, frameExposure)
			.putFloat(FrameUniforms.TIME + 12, 1 - (1 - SKY_FILL_DAY) * day);
		u.putFloat(FrameUniforms.SKY_COLOR, view.skyRed()).putFloat(FrameUniforms.SKY_COLOR + 4, view.skyGreen()).putFloat(FrameUniforms.SKY_COLOR + 8, view.skyBlue()).putFloat(FrameUniforms.SKY_COLOR + 12, 0);
		// the light sources, each relative to the camera; a carried light goes last, just below the eye
		lights.putUniforms(u, view, settings);
		u.putFloat(FrameUniforms.DEPTH_SCALE, view.depthScale()).putFloat(FrameUniforms.DEPTH_SCALE + 4, view.depthOffset()).putFloat(FrameUniforms.DEPTH_SCALE + 8, settings.volumetric()).putFloat(FrameUniforms.DEPTH_SCALE + 12, lateRays != null ? 1 : 0);
		// (uEntityShadow.x: far terrain was in this frame's rays, so its pixels too read the traced answer)
		u.putFloat(FrameUniforms.ENTITY_SHADOW, farTraced() ? 1 : 0);
		u.putFloat(FrameUniforms.ENTITY_SHADOW + 4, tracedLight != null ? 1 : 0).putFloat(FrameUniforms.ENTITY_SHADOW + 8, tracedMirror != null ? 1 : 0).putFloat(FrameUniforms.ENTITY_SHADOW + 12, bounceTraced ? settings.tracedBounce() : 0);
		u.putFloat(FrameUniforms.RAY_SHARES, tracedLight != null && lampsHalf >= 0 ? 2 : 1).putFloat(FrameUniforms.RAY_SHARES + 4, Math.max(lampsHalf, 0)).putFloat(FrameUniforms.RAY_SHARES + 8, 0)
			.putFloat(FrameUniforms.RAY_SHARES + 12, 0);
		previousViewProjection.get(FrameUniforms.PREVIOUS_VIEW_PROJECTION, u);
		for (int i = 0; i < 4; i++)
			u.putFloat(FrameUniforms.BEND_HEAT + i * 4, bendHeat[i]).putFloat(FrameUniforms.BEND_PORTAL + i * 4, bendPortal[i]);
		u.putFloat(FrameUniforms.REFLECTION, (float) (view.cameraX() - previousX)).putFloat(FrameUniforms.REFLECTION + 4, (float) (view.cameraY() - previousY))
			.putFloat(FrameUniforms.REFLECTION + 8, (float) (view.cameraZ() - previousZ)).putFloat(FrameUniforms.REFLECTION + 12, historyValid && settings.reflections() && settings.engineLighting() ? 1 : 0);
		putLamps(u, FrameUniforms.LAMPS);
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
		u.putFloat(FrameUniforms.JITTER, view.jitterX()).putFloat(FrameUniforms.JITTER + 4, view.jitterY()).putFloat(FrameUniforms.JITTER + 8, view.jitterPhase())
			.putFloat(FrameUniforms.JITTER + 12, view.jitterPhases());
		// last frame's main view without its jitter, and how far the camera has moved since (worked out in doubles, so a
		// camera far from the world's origin loses nothing)
		motionPrevious.get(FrameUniforms.MOTION_PREVIOUS, u);
		u.putFloat(FrameUniforms.MOTION_FRAME, (float) (view.cameraX() - motionPreviousX)).putFloat(FrameUniforms.MOTION_FRAME + 4, (float) (view.cameraY() - motionPreviousY))
			.putFloat(FrameUniforms.MOTION_FRAME + 8, (float) (view.cameraZ() - motionPreviousZ)).putFloat(FrameUniforms.MOTION_FRAME + 12, motionKnown ? 1 : 0);
		// the far lamps (all noughts while there are none, and the shaders then do exactly as before there were any)
		farLamps.putUniforms(u, FrameUniforms.FAR_LAMPS, view.cameraX(), view.cameraY(), view.cameraZ());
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
		handBeforeKept = false;
		historyValid = false;
		frameColor = null;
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
		if (foreignTarget != null) {
			foreignTarget.close();
			foreignColor.close();
			foreignDepth.close();
			foreignTarget = null;
		}
		if (blendedTarget != null)
			blendedTarget.close();
		blendedTarget = null;
		closeTracedTargets();
		closeSteadyLamps();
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
		frustum.set(seen);
		gatherX = view.cameraX();
		gatherY = view.cameraY();
		gatherZ = view.cameraZ();
		terrain.forEachTranslucent(gatherVisitor);
		gatheredMatrix.set(seen);
		blendedGathered = true;
	}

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
		commands = device.createBuffer(new BufferDesc("terrain/draw commands", (long) capacity * COMMAND_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		draws = device.createBuffer(new BufferDesc("terrain/draw positions", (long) capacity * DRAW_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		drawStorage = List.of(new BufferBinding(1, draws));
		commandBytes = direct(capacity * COMMAND_BYTES);
		drawBytes = direct(capacity * DRAW_BYTES);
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
		if (foreignCopyProgram != null)
			foreignCopyProgram.close();
		copyProgram.close();
		preparedText.close();
		skyProgram.close();
		cloudsProgram.close();
		volumetricProgram.close();
		blitProgram.close();
		bloomBrightProgram.close();
		bloomCompositeProgram.close();
		bloomAcrossProgram.close();
		bloomDownProgram.close();
		foreignLightProgram.close();
		cullProgram.close();
		pyramidProgram.close();
		traceDepthProgram.close();
		traceMirrorProgram.close();
		traceDenoiseProgram.close();
		traceLampsProgram.close();
		if (lampsRegion != null)
			lampsRegion.close();
		traceBounceProgram.close();
		traceWaterProgram.close();
		traceLateProgram.close();
		if (lateGroupsUnused != null)
			lateGroupsUnused.close();
		seeThroughProgram.close();
		sunMapProgram.close();
		for (int i = 0; i < 2; i++)
			if (tracedMaps[i] != null) {
				tracedMapTargets[i].close();
				tracedMaps[i].close();
			}
		forwardProgram.close();
		gbufferProgram.close();
		gbufferPlainProgram.close();
		resolveProgram.close();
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
