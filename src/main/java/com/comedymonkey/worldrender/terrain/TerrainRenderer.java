package com.comedymonkey.worldrender.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import com.comedymonkey.worldrender.diag.StageTimings;
import com.comedymonkey.worldrender.gfx.api.BufferBinding;
import com.comedymonkey.worldrender.gfx.api.BufferDesc;
import com.comedymonkey.worldrender.gfx.api.BufferUsage;
import com.comedymonkey.worldrender.gfx.api.DrawState;
import com.comedymonkey.worldrender.gfx.api.FramebufferDesc;
import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.api.GpuBuffer;
import com.comedymonkey.worldrender.gfx.api.GpuFramebuffer;
import com.comedymonkey.worldrender.gfx.api.GpuProgram;
import com.comedymonkey.worldrender.gfx.api.GpuSampler;
import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.GpuVertexLayout;
import com.comedymonkey.worldrender.gfx.api.ImageBinding;
import com.comedymonkey.worldrender.gfx.api.ProgramDesc;
import com.comedymonkey.worldrender.gfx.api.SamplerDesc;
import com.comedymonkey.worldrender.gfx.api.TextureBinding;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.Attribute;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.ComponentType;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.Conversion;
import com.comedymonkey.worldrender.material.AtlasImage;
import com.comedymonkey.worldrender.material.PbrAtlases;
import com.comedymonkey.worldrender.memory.MemoryCategory;
import com.comedymonkey.worldrender.mesh.TerrainVertex;
import com.comedymonkey.worldrender.scene.SectionKey;
import com.comedymonkey.worldrender.shader.GlslPreprocessor;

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
		REFLECTANCE("reflectance (gold marks metals)"), EMISSION("light given off"), SUNLIGHT("how much of the sun's light arrives");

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
	 * @param atlasHandle         the block texture atlas, likewise
	 * @param lightmapHandle      the game's lightmap texture, likewise
	 * @param fogCylinder         the game's "cylinder" fog shape; otherwise distance in every direction
	 * @param sameShadeEverywhere the dimension lights every face alike (the Nether)
	 * @param lightX              the direction towards the sun, or towards the moon when the sun is down
	 * @param lightRed            that light's colour and strength, already dimmed for weather; zero where there is no sky
	 */
	public record View(Matrix4fc viewProjection, double cameraX, double cameraY, double cameraZ, int targetWidth, int targetHeight,
		long depthHandle, long atlasHandle, long lightmapHandle, float fogRed, float fogGreen, float fogBlue, float fogAlpha, float fogStart,
		float fogEnd, boolean fogCylinder, boolean sameShadeEverywhere, float lightX, float lightY, float lightZ, float lightRed,
		float lightGreen, float lightBlue) {}

	/** One section to draw this pass. */
	private static final class Item {
		int block, baseVertex, indexCount;
		float x, y, z, distanceSquared;
	}

	private static final int COMMAND_BYTES = 20, DRAW_BYTES = 16, UNIFORM_BYTES = 448;
	/** Lists of draw commands the culling shader fills for each mesh buffer: the two passes of the view, and the shadow map. */
	private static final int LISTS = 3;
	/** How far either side of the camera, along the sun's direction, the shadow map reaches for things that cast shadows. */
	private static final float SHADOW_DEPTH = 256;
	/** The size of the cells, in blocks, whose corners the shadow map's grid is laid out from. */
	private static final double SHADOW_ANCHOR = 64;
	/** How far the shadow map's grid is turned from the world's axes: 37 degrees, no simple fraction of a right angle. */
	private static final float SHADOW_TURN_COS = (float) Math.cos(Math.toRadians(37)), SHADOW_TURN_SIN = (float) Math.sin(Math.toRadians(37));
	private static final Comparator<Item> FARTHEST_FIRST = (a, b) -> Float.compare(b.distanceSquared, a.distanceSquared);

	private final GfxDevice device;
	private final TerrainStreamer terrain;
	private final GpuProgram forwardProgram, gbufferProgram, resolveProgram, cullProgram, pyramidProgram, shadowProgram;
	private final GpuVertexLayout layout;
	private final GpuSampler atlasSampler, lightmapSampler, layerSampler, shadowSampler;
	private final GpuBuffer uniforms;
	private GpuBuffer commands, draws, indices;
	private int capacity, indexedQuads;
	private ByteBuffer commandBytes, drawBytes;
	private final ByteBuffer uniformBytes = direct(UNIFORM_BYTES);
	private final Matrix4f inverse = new Matrix4f();
	private final org.joml.Vector4f planeScratch = new org.joml.Vector4f();

	// GPU culling: the list of sections, what the culling shader writes, and the depth pyramid it tests against
	private final SectionTable table = new SectionTable(4096);
	private GpuBuffer tableBuffer, visibility, counts, culledCommands, countsReadback;
	/** How many slots and how many mesh buffers the culling buffers were made for. */
	private int slotCapacity, blockCapacity;
	private final ByteBuffer countBytes = direct(LISTS * MAX_BLOCKS * Integer.BYTES);
	private GpuTexture pyramid;
	private int pyramidLevels;
	private com.comedymonkey.worldrender.gfx.api.GpuFence readbackFence;
	private int readbackLists;
	private int culledFirstPass, culledSecondPass;
	/** The most mesh buffers culling allows for; 64 of them is 4 GB of mesh. */
	private static final int MAX_BLOCKS = 64;

	// the G-buffer: remade when the game's frame changes size or its depth texture is replaced
	private GpuTexture albedo, normal, material, light, depthCopy, sharedDepth;
	private GpuFramebuffer gbuffer;
	private int gbufferWidth, gbufferHeight;
	private long gbufferDepthHandle = -1;

	// the block atlas's normal and specular maps: remade when the game rebuilds its atlas
	private GpuTexture normalAtlas, specularAtlas;
	private long pbrVersion = -1;
	private int pbrNormals, pbrSpeculars, pbrTextures;

	private GpuTexture atlas, lightmap;
	private long atlasHandle = -1, lightmapHandle = -1;

	private static final int CLEAR = 0, CULL_FIRST = 1, DRAW_FIRST = 2, PYRAMID = 3, CULL_SECOND = 4, DRAW_SECOND = 5, RESOLVE = 6, BLENDED = 7,
		SHADOW = 8;

	// the shadow map: the terrain's depth as the sun sees it, around the camera. Made when shadows are first wanted
	private GpuTexture shadowMap;
	private GpuFramebuffer shadowTarget;
	private boolean shadowsWanted = true;
	private int shadowSize = 4096;
	private float shadowDistance = 96;
	/** From camera-relative world position to the shadow map; and whether this frame has a shadow map at all. */
	private final Matrix4f shadowMatrix = new Matrix4f();
	private boolean shadowActive;
	private final StageTimings timings;

	private DebugLayer debugLayer = DebugLayer.NONE;
	/** Whether solid terrain is lit by the engine (sun, materials, parallax) or shaded exactly as the game shades it. */
	private boolean engineLighting = true;
	/** How deep textures' relief is drawn, 1 for the standard quarter of a block and 0 for none; and whether it shades itself. */
	private float reliefDepth = 1;
	private boolean reliefShadows = true;
	private final List<Item> items = new ArrayList<>(), pool = new ArrayList<>();
	private final FrustumIntersection frustum = new FrustumIntersection();
	private int sectionsDrawn, drawCalls;
	private long trianglesDrawn;
	private int sectionsThisFrame, callsThisFrame;
	private long trianglesThisFrame;

	public TerrainRenderer(GfxDevice device, TerrainStreamer terrain, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.terrain = terrain;
		this.forwardProgram = program(shaders, "terrain/forward", "terrain/forward.vert", "terrain/forward.frag");
		this.gbufferProgram = device.createProgram(ProgramDesc.graphics("terrain/gbuffer",
			GlslPreprocessor.process("terrain/gbuffer.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/gbuffer.frag", shaders, Map.of()).source()));
		this.resolveProgram = program(shaders, "terrain/resolve", "lib/fullscreen.vert", "terrain/resolve.frag");
		this.cullProgram = device.createProgram(ProgramDesc.compute("cull/sections",
			GlslPreprocessor.process("cull/sections.comp", shaders, Map.of()).source()));
		this.pyramidProgram = device.createProgram(ProgramDesc.compute("cull/pyramid",
			GlslPreprocessor.process("cull/pyramid.comp", shaders, Map.of()).source()));
		this.shadowProgram = device.createProgram(ProgramDesc.graphics("terrain/shadow",
			GlslPreprocessor.process("terrain/shadow.vert", shaders, Map.of("SECTION_TABLE", "")).source(),
			GlslPreprocessor.process("terrain/shadow.frag", shaders, Map.of()).source()));
		terrain.setOpaqueListener(new TerrainStreamer.OpaqueListener() {
			@Override
			public void stored(long section, GeometryArena.Range range, int vertices) {
				table.put(section, range.block(), (int) (range.offset() / TerrainVertex.BYTES), vertices / 4 * 6);
				reserveIndices(vertices / 4);
			}

			@Override
			public void released(long section) {
				table.remove(section);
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
		this.atlasSampler = device.createSampler(new SamplerDesc("terrain atlas", false, SamplerDesc.Mips.NEAREST_BLENDED));
		this.lightmapSampler = device.createSampler(new SamplerDesc("lightmap", true, SamplerDesc.Mips.NONE));
		this.layerSampler = device.createSampler(new SamplerDesc("g-buffer layer", false, SamplerDesc.Mips.NONE));
		this.shadowSampler = device.createSampler(new SamplerDesc("shadow map", true, SamplerDesc.Mips.NONE, true));
		this.uniforms = device.createBuffer(new BufferDesc("terrain/frame uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		this.timings = new StageTimings(device, "clear", "cull 1", "draw 1", "pyramid", "cull 2", "draw 2", "resolve", "blended", "shadow");
		reserve(4096);
		reserveIndices(16384);
	}

	private GpuProgram program(GlslPreprocessor.SourceLoader shaders, String name, String vertex, String fragment) {
		return device.createProgram(ProgramDesc.graphics(name, GlslPreprocessor.process(vertex, shaders, Map.of()).source(),
			GlslPreprocessor.process(fragment, shaders, Map.of()).source()));
	}

	/** The game is about to draw a frame's world: the counts for the overlay start again. */
	public void beginFrame() {
		sectionsDrawn = sectionsThisFrame;
		drawCalls = callsThisFrame;
		trianglesDrawn = trianglesThisFrame;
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

	public void setDebugLayer(DebugLayer layer) {
		debugLayer = layer;
	}

	public boolean engineLighting() {
		return engineLighting;
	}

	public void setEngineLighting(boolean on) {
		engineLighting = on;
	}

	public void setRelief(float depth, boolean shadows) {
		reliefDepth = depth;
		reliefShadows = shadows;
	}

	/**
	 * @param on       whether blocks cast shadows (they do only while the engine's lighting is on and there is a sun or moon)
	 * @param distance how far from the camera shadows reach, in blocks
	 * @param size     the shadow map's width and height in texels
	 */
	public void setShadows(boolean on, float distance, int size) {
		shadowsWanted = on;
		shadowDistance = distance;
		if (size != shadowSize) {
			shadowSize = size;
			closeShadowMap();
		}
	}

	private void closeShadowMap() {
		if (shadowMap == null)
			return;
		shadowTarget.close();
		shadowMap.close();
		shadowMap = null;
	}

	/**
	 * Works out how the sun sees the world this frame: looking along its light at a square of ground centred on the
	 * camera. The square moves in whole texels of the shadow map, so shadows do not shimmer as the camera moves.
	 */
	private void updateShadow(View view) {
		float lx = view.lightX(), ly = view.lightY(), lz = view.lightZ();
		// across the map: square to the light and to the world's north-south line, which the sun never lies along
		float length = (float) Math.sqrt(lx * lx + ly * ly);
		shadowActive = shadowsWanted && engineLighting && length > 1.0e-4f && view.lightRed() + view.lightGreen() + view.lightBlue() > 0;
		if (!shadowActive)
			return;
		float ax = -ly / length, ay = lx / length, az = 0;
		// up the map: square to both
		float bx = ly * az - lz * ay, by = lz * ax - lx * az, bz = lx * ay - ly * ax;
		// Then both are turned about the light's direction. Left as they were, the map's rows and columns run along the
		// world's own axes as the sun sees them, so the shadow of a block's edge lies exactly along a row of texels, and as
		// the sun moves the whole edge jumps from one row to the next at once. Turned, the edge crosses the rows at a
		// slant, the steps are spread along it, and the filter that softens the edge hides them.
		float rx = ax * SHADOW_TURN_COS + bx * SHADOW_TURN_SIN, ry = ay * SHADOW_TURN_COS + by * SHADOW_TURN_SIN, rz = az * SHADOW_TURN_COS + bz * SHADOW_TURN_SIN;
		float ux = bx * SHADOW_TURN_COS - ax * SHADOW_TURN_SIN, uy = by * SHADOW_TURN_COS - ay * SHADOW_TURN_SIN, uz = bz * SHADOW_TURN_COS - az * SHADOW_TURN_SIN;
		double texel = 2.0 * shadowDistance / shadowSize;
		// The map's grid of texels is laid out from a fixed point near the camera, not from the world's origin. As the sun
		// moves the grid turns about that point, and anything far from it sees the grid slide past: laid out from the
		// origin, a thousand blocks away, it slid a hundred texels a second and every shadow's edge shook. The point
		// changes only when the camera crosses into another 64-block cell, where the grid shifts once.
		double anchorX = Math.floor(view.cameraX() / SHADOW_ANCHOR) * SHADOW_ANCHOR, anchorY = Math.floor(view.cameraY() / SHADOW_ANCHOR) * SHADOW_ANCHOR,
			anchorZ = Math.floor(view.cameraZ() / SHADOW_ANCHOR) * SHADOW_ANCHOR;
		double fromX = view.cameraX() - anchorX, fromY = view.cameraY() - anchorY, fromZ = view.cameraZ() - anchorZ;
		double across = fromX * rx + fromY * ry + fromZ * rz;
		double up = fromX * ux + fromY * uy + fromZ * uz;
		float shiftX = (float) (across - Math.floor(across / texel) * texel), shiftY = (float) (up - Math.floor(up / texel) * texel);
		float r = shadowDistance;
		// depth grows away from the sun
		shadowMatrix.set(rx / r, ux / r, -lx / SHADOW_DEPTH, 0, ry / r, uy / r, -ly / SHADOW_DEPTH, 0, rz / r, uz / r, -lz / SHADOW_DEPTH, 0,
			shiftX / r, shiftY / r, 0, 1);
	}

	/** Draws the terrain's depth as the sun sees it. The culling shader chooses the sections, by the map's own bounds. */
	private void drawShadowMap(View view, List<BufferBinding> cullBuffers, List<TextureBinding> pyramidTexture, List<TextureBinding> atlasTexture,
		int groups) {
		if (shadowMap == null) {
			shadowMap = device.createTexture(TextureDesc.of("shadow map", shadowSize, shadowSize, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
			shadowTarget = device.createFramebuffer(new FramebufferDesc("shadow map", List.of(), shadowMap));
			if (!shadowTarget.isComplete())
				throw new IllegalStateException("the shadow map could not be built: " + shadowTarget.status());
		}
		device.pushDebugGroup("shadow map");
		timings.begin(SHADOW);
		writeUniforms(view, 2);
		device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
		device.clearDepth(shadowTarget, 1);
		drawCulled(2, shadowTarget, shadowProgram, atlasTexture);
		timings.end(SHADOW);
		device.popDebugGroup();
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
		closePbrAtlases();
		normalAtlas = upload("normal atlas", atlases.normal());
		specularAtlas = upload("specular atlas", atlases.specular());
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
			updateShadow(view);
			writeUniforms(view, 0);
			if (pass == Pass.OPAQUE)
				drawOpaque(view);
			else
				drawTranslucent(view);
		} finally {
			scope.close();
		}
	}

	private void drawOpaque(View view) {
		ensureGbuffer(view);
		// colour to "nothing here". The other layers are read only where colour says the engine's terrain is, and every
		// such pixel was written this frame, so they need no clearing
		timings.begin(CLEAR);
		device.clearColor(gbuffer, 0, 0, 0, 0, 0);
		timings.end(CLEAR);

		if (table.slotCount() > 0 && table.blockCount() <= MAX_BLOCKS) {
			ensureCullBuffers();
			readCounts();
			countBytes.clear();
			for (int i = 0; i < LISTS * blockCapacity * Integer.BYTES; i++)
				countBytes.put(i, (byte) 0);
			device.writeBuffer(counts, 0, countBytes.slice(0, LISTS * blockCapacity * Integer.BYTES));
			List<BufferBinding> cullBuffers = List.of(new BufferBinding(2, tableBuffer), new BufferBinding(3, visibility),
				new BufferBinding(4, counts), new BufferBinding(5, culledCommands));
			List<TextureBinding> pyramidTexture = List.of(new TextureBinding(0, pyramid, layerSampler));
			List<TextureBinding> atlasTexture = List.of(new TextureBinding(0, texture(view.atlasHandle(), true), atlasSampler),
				new TextureBinding(1, normalAtlas, atlasSampler), new TextureBinding(2, specularAtlas, atlasSampler));
			int groups = (table.slotCount() + 63) / 64;

			// what was visible last frame
			device.pushDebugGroup("terrain g-buffer, first pass");
			timings.begin(CULL_FIRST);
			writeUniforms(view, 0);
			device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
			timings.end(CULL_FIRST);
			timings.begin(DRAW_FIRST);
			drawCulled(0, gbuffer, gbufferProgram, atlasTexture);
			timings.end(DRAW_FIRST);
			device.popDebugGroup();

			// the depth pyramid, from what that drew
			device.pushDebugGroup("depth pyramid");
			timings.begin(PYRAMID);
			for (int level = 0; level < pyramidLevels; level++) {
				// each level is made from the one above; the first from the frame's depth
				writeUniforms(view, Math.max(0, level - 1));
				GpuTexture source = level == 0 ? sharedDepth : pyramid;
				int width = Math.max(1, pyramid.width() >> level), height = Math.max(1, pyramid.height() >> level);
				device.dispatchCompute(pyramidProgram, List.of(), List.of(new TextureBinding(0, source, layerSampler)),
					List.of(new ImageBinding(0, pyramid, level)), uniforms, (width + 7) / 8, (height + 7) / 8, 1);
			}
			timings.end(PYRAMID);
			device.popDebugGroup();

			// whatever has come into view since
			device.pushDebugGroup("terrain g-buffer, second pass");
			timings.begin(CULL_SECOND);
			writeUniforms(view, 1);
			device.dispatchCompute(cullProgram, cullBuffers, pyramidTexture, List.of(), uniforms, groups, 1, 1);
			timings.end(CULL_SECOND);
			timings.begin(DRAW_SECOND);
			drawCulled(1, gbuffer, gbufferProgram, atlasTexture);
			timings.end(DRAW_SECOND);
			device.popDebugGroup();
			requestCounts();
			if (shadowActive)
				drawShadowMap(view, cullBuffers, pyramidTexture, atlasTexture, groups);
			writeUniforms(view, 0);
		} else {
			// nothing was drawn into a shadow map this frame, so none may be read
			shadowActive = false;
			writeUniforms(view, 0);
		}

		device.pushDebugGroup("terrain resolve");
		timings.begin(RESOLVE);
		List<TextureBinding> layers = new ArrayList<>(List.of(new TextureBinding(0, albedo, layerSampler), new TextureBinding(1, normal, layerSampler),
			new TextureBinding(2, material, layerSampler), new TextureBinding(3, light, layerSampler), new TextureBinding(4, depthCopy, layerSampler),
			new TextureBinding(5, texture(view.lightmapHandle(), false), lightmapSampler)));
		if (shadowActive)
			layers.add(new TextureBinding(6, shadowMap, shadowSampler));
		device.drawFullscreen(resolveProgram, null, layers, uniforms);
		timings.end(RESOLVE);
		device.popDebugGroup();
	}

	/** Draws what one culling pass chose: one call per mesh buffer, each reading how many commands it has from the GPU. */
	private void drawCulled(int pass, GpuFramebuffer target, GpuProgram program, List<TextureBinding> textures) {
		List<BufferBinding> storage = List.of(new BufferBinding(2, tableBuffer));
		for (int block = 0; block < table.blockCount(); block++) {
			int sections = table.sectionsInBlock(block);
			if (sections == 0)
				continue;
			long list = (long) pass * blockCapacity + block;
			device.drawIndexedIndirectCount(target, program, layout, terrain.meshBuffer(block), indices, culledCommands,
				list * slotCapacity * COMMAND_BYTES, counts, list * Integer.BYTES, Math.min(sections, slotCapacity), textures, storage, uniforms,
				DrawState.OPAQUE);
			callsThisFrame++;
		}
	}

	/**
	 * Makes the GPU's side of culling fit the section table, and sends it the slots that changed. When the table or the
	 * number of mesh buffers outgrows the buffers they are remade; every section then counts as not seen before, so the
	 * second pass draws them all once.
	 */
	private void ensureCullBuffers() {
		int blocks = Math.max(4, Integer.highestOneBit(Math.max(1, table.blockCount() - 1)) * 2);
		if (tableBuffer == null || table.capacity() != slotCapacity || blocks > blockCapacity) {
			closeCullBuffers();
			slotCapacity = table.capacity();
			blockCapacity = Math.min(MAX_BLOCKS, blocks);
			tableBuffer = device.createBuffer(new BufferDesc("terrain/section table", (long) slotCapacity * SectionTable.SLOT_BYTES,
				BufferUsage.DYNAMIC, MemoryCategory.MESH));
			visibility = device.createBuffer(new BufferDesc("terrain/section visibility", (long) slotCapacity * Integer.BYTES, BufferUsage.DYNAMIC,
				MemoryCategory.MESH));
			device.writeBuffer(visibility, 0, direct(slotCapacity * Integer.BYTES));
			counts = device.createBuffer(new BufferDesc("terrain/command counts", (long) LISTS * blockCapacity * Integer.BYTES, BufferUsage.DYNAMIC,
				MemoryCategory.FRAME));
			culledCommands = device.createBuffer(new BufferDesc("terrain/culled commands", (long) LISTS * blockCapacity * slotCapacity * COMMAND_BYTES,
				BufferUsage.GPU_ONLY, MemoryCategory.FRAME));
			countsReadback = device.createBuffer(new BufferDesc("terrain/command counts read-back", 2L * blockCapacity * Integer.BYTES,
				BufferUsage.CPU_READ_PERSISTENT, MemoryCategory.FRAME));
			table.markAllDirty();
		}
		if (table.isDirty()) {
			device.writeBuffer(tableBuffer, table.dirtyOffset(), table.dirtyBytes());
			table.clearDirty();
		}
	}

	/** Asks for this frame's command counts, for the overlay. They are read a frame or more later, without waiting. */
	private void requestCounts() {
		if (readbackFence != null)
			return;
		device.copyBuffer(counts, 0, countsReadback, 0, 2L * blockCapacity * Integer.BYTES);
		readbackFence = device.createFence();
		readbackLists = blockCapacity;
	}

	private void readCounts() {
		if (readbackFence == null || !readbackFence.isSignaled())
			return;
		readbackFence.close();
		readbackFence = null;
		ByteBuffer read = countsReadback.mapped();
		int first = 0, second = 0;
		for (int block = 0; block < readbackLists; block++) {
			first += read.getInt(block * Integer.BYTES);
			second += read.getInt((readbackLists + block) * Integer.BYTES);
		}
		culledFirstPass = first;
		culledSecondPass = second;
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
		culledCommands.close();
		countsReadback.close();
		tableBuffer = null;
	}

	private void drawTranslucent(View view) {
		timings.begin(BLENDED);
		try {
			drawTranslucentSections(view);
		} finally {
			timings.end(BLENDED);
		}
	}

	private void drawTranslucentSections(View view) {
		gatherTranslucent(view);
		if (items.isEmpty())
			return;
		items.sort(FARTHEST_FIRST);
		device.pushDebugGroup("terrain translucent");
		submit(null, forwardProgram, List.of(new TextureBinding(0, texture(view.atlasHandle(), true), atlasSampler),
			new TextureBinding(1, texture(view.lightmapHandle(), false), lightmapSampler)), DrawState.TRANSLUCENT);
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
		device.writeBuffer(commands, 0, commandBytes.slice(0, items.size() * COMMAND_BYTES));
		device.writeBuffer(draws, 0, drawBytes.slice(0, items.size() * DRAW_BYTES));
		List<BufferBinding> storage = List.of(new BufferBinding(1, draws));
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

	/** @param pass which culling pass is about to run, or which pyramid level is about to be read */
	private void writeUniforms(View view, int pass) {
		view.viewProjection().get(0, uniformBytes);
		view.viewProjection().invert(inverse).get(64, uniformBytes);
		uniformBytes.putFloat(128, view.fogRed()).putFloat(132, view.fogGreen()).putFloat(136, view.fogBlue()).putFloat(140, view.fogAlpha());
		uniformBytes.putFloat(144, view.fogStart()).putFloat(148, view.fogEnd()).putFloat(152, view.fogCylinder() ? 1 : 0)
			.putFloat(156, view.sameShadeEverywhere() ? 1 : 0);
		uniformBytes.putFloat(160, debugLayer.ordinal()).putFloat(164, engineLighting ? 1 : 0).putFloat(168, reliefDepth).putFloat(172, reliefShadows ? 1 : 0);
		uniformBytes.putFloat(336, view.lightX()).putFloat(340, view.lightY()).putFloat(344, view.lightZ()).putFloat(348, 0);
		uniformBytes.putFloat(352, view.lightRed()).putFloat(356, view.lightGreen()).putFloat(360, view.lightBlue()).putFloat(364, 0);
		double blockX = Math.floor(view.cameraX()), blockY = Math.floor(view.cameraY()), blockZ = Math.floor(view.cameraZ());
		uniformBytes.putInt(176, (int) blockX).putInt(180, (int) blockY).putInt(184, (int) blockZ).putInt(188, 0);
		uniformBytes.putFloat(192, (float) (view.cameraX() - blockX)).putFloat(196, (float) (view.cameraY() - blockY))
			.putFloat(200, (float) (view.cameraZ() - blockZ)).putFloat(204, 0);
		for (int plane = 0; plane < 6; plane++) {
			// the shadow map's culling pass keeps what is inside the map's own bounds
			(pass == 2 ? shadowMatrix : view.viewProjection()).frustumPlane(plane, planeScratch);
			uniformBytes.putFloat(208 + plane * 16, planeScratch.x).putFloat(212 + plane * 16, planeScratch.y)
				.putFloat(216 + plane * 16, planeScratch.z).putFloat(220 + plane * 16, planeScratch.w);
		}
		uniformBytes.putInt(304, table.slotCount()).putInt(308, blockCapacity).putInt(312, slotCapacity).putInt(316, pass);
		uniformBytes.putFloat(320, pyramid == null ? 1 : pyramid.width()).putFloat(324, pyramid == null ? 1 : pyramid.height())
			.putFloat(328, pyramidLevels).putFloat(332, 0);
		shadowMatrix.get(368, uniformBytes);
		uniformBytes.putFloat(432, shadowSize).putFloat(436, shadowDistance).putFloat(440, shadowActive ? 1 : 0).putFloat(444, 0);
		device.writeBuffer(uniforms, 0, uniformBytes.slice(0, UNIFORM_BYTES));
	}

	/**
	 * Makes the G-buffer fit the game's frame. The game replaces its depth texture when the window is resized (and a
	 * video export may resize it at any moment), so the layers and the framebuffer that ties them to that depth texture
	 * are remade whenever its size or identity changes.
	 */
	private void ensureGbuffer(View view) {
		if (gbuffer != null && view.targetWidth() == gbufferWidth && view.targetHeight() == gbufferHeight && view.depthHandle() == gbufferDepthHandle)
			return;
		closeGbuffer();
		gbufferWidth = view.targetWidth();
		gbufferHeight = view.targetHeight();
		gbufferDepthHandle = view.depthHandle();
		albedo = layer("albedo", TextureFormat.RGBA8);
		normal = layer("normal", TextureFormat.RGB10_A2);
		material = layer("material", TextureFormat.RGBA8);
		light = layer("light", TextureFormat.RGBA8);
		depthCopy = layer("depth", TextureFormat.R32F);
		sharedDepth = device.importTexture("game depth", view.depthHandle());
		gbuffer = device.createFramebuffer(new FramebufferDesc("g-buffer", List.of(albedo, normal, material, light, depthCopy), sharedDepth));
		// the depth pyramid: half the frame's size at its largest, halving down to a single texel
		int width = Math.max(1, gbufferWidth / 2), height = Math.max(1, gbufferHeight / 2);
		pyramidLevels = 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
		pyramid = device.createTexture(new TextureDesc("depth pyramid", width, height, TextureFormat.R32F, pyramidLevels, MemoryCategory.FRAME));
		if (!gbuffer.isComplete())
			throw new IllegalStateException("the G-buffer could not be built on the game's depth buffer: " + gbuffer.status());
	}

	/**
	 * The game has remade its frame's textures. They may have the size and even the identifiers of the old ones, so
	 * {@link #ensureGbuffer} cannot tell by comparing: it is told to start again.
	 */
	public void targetRemade() {
		gbufferDepthHandle = -1;
	}

	private GpuTexture layer(String name, TextureFormat format) {
		return device.createTexture(TextureDesc.of("g-buffer/" + name, gbufferWidth, gbufferHeight, format, MemoryCategory.FRAME));
	}

	private void closeGbuffer() {
		if (gbuffer == null)
			return;
		gbuffer.close();
		albedo.close();
		normal.close();
		material.close();
		light.close();
		depthCopy.close();
		sharedDepth.close();
		pyramid.close();
		gbuffer = null;
	}

	/** Finds the sections with blended geometry that are in view. */
	private void gatherTranslucent(View view) {
		pool.addAll(items);
		items.clear();
		frustum.set(view.viewProjection());
		terrain.forEachTranslucent((section, range, vertices) -> {
			float x = (float) (SectionKey.x(section) * 16.0 - view.cameraX());
			float y = (float) (SectionKey.y(section) * 16.0 - view.cameraY());
			float z = (float) (SectionKey.z(section) * 16.0 - view.cameraZ());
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
		});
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
		terrain.setOpaqueListener(null);
		timings.close();
		closePbrAtlases();
		closeGbuffer();
		closeShadowMap();
		closeCullBuffers();
		shadowProgram.close();
		cullProgram.close();
		pyramidProgram.close();
		forwardProgram.close();
		gbufferProgram.close();
		resolveProgram.close();
		layout.close();
		atlasSampler.close();
		lightmapSampler.close();
		layerSampler.close();
		shadowSampler.close();
		uniforms.close();
		commands.close();
		draws.close();
		indices.close();
	}
}
