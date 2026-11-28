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
import com.comedymonkey.worldrender.gfx.api.ProgramDesc;
import com.comedymonkey.worldrender.gfx.api.SamplerDesc;
import com.comedymonkey.worldrender.gfx.api.TextureBinding;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.Attribute;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.ComponentType;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc.Conversion;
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
 * Sections outside the view are skipped. The rest go out as one indirect draw call per mesh buffer, each carrying a
 * command per section.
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
		OCCLUSION("ambient occlusion"), DISTANCE("distance from the camera");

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
	 */
	public record View(Matrix4fc viewProjection, double cameraX, double cameraY, double cameraZ, int targetWidth, int targetHeight,
		long depthHandle, long atlasHandle, long lightmapHandle, float fogRed, float fogGreen, float fogBlue, float fogAlpha, float fogStart,
		float fogEnd, boolean fogCylinder, boolean sameShadeEverywhere) {}

	/** One section to draw this pass. */
	private static final class Item {
		int block, baseVertex, indexCount;
		float x, y, z, distanceSquared;
	}

	private static final int COMMAND_BYTES = 20, DRAW_BYTES = 16, UNIFORM_BYTES = 176;
	private static final Comparator<Item> NEAREST_FIRST_BY_BUFFER =
		Comparator.<Item>comparingInt(item -> item.block).thenComparingDouble(item -> item.distanceSquared);
	private static final Comparator<Item> FARTHEST_FIRST = (a, b) -> Float.compare(b.distanceSquared, a.distanceSquared);

	private final GfxDevice device;
	private final TerrainStreamer terrain;
	private final GpuProgram forwardProgram, gbufferProgram, resolveProgram;
	private final GpuVertexLayout layout;
	private final GpuSampler atlasSampler, lightmapSampler, layerSampler;
	private final GpuBuffer uniforms;
	private GpuBuffer commands, draws, indices;
	private int capacity, indexedQuads;
	private ByteBuffer commandBytes, drawBytes;
	private final ByteBuffer uniformBytes = direct(UNIFORM_BYTES);
	private final Matrix4f inverse = new Matrix4f();

	// the G-buffer: remade when the game's frame changes size or its depth texture is replaced
	private GpuTexture albedo, normal, material, light, depthCopy, sharedDepth;
	private GpuFramebuffer gbuffer;
	private int gbufferWidth, gbufferHeight;
	private long gbufferDepthHandle = -1;

	private GpuTexture atlas, lightmap;
	private long atlasHandle = -1, lightmapHandle = -1;

	private DebugLayer debugLayer = DebugLayer.NONE;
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
		this.gbufferProgram = program(shaders, "terrain/gbuffer", "terrain/gbuffer.vert", "terrain/gbuffer.frag");
		this.resolveProgram = program(shaders, "terrain/resolve", "lib/fullscreen.vert", "terrain/resolve.frag");
		// the attributes of TerrainVertex, at the locations lib/terrain_vertex.glsl declares
		this.layout = device.createVertexLayout(new VertexLayoutDesc("terrain vertex", TerrainVertex.BYTES, List.of(
			new Attribute(0, 3, ComponentType.U16, Conversion.INTEGER, 0),
			new Attribute(1, 1, ComponentType.U16, Conversion.INTEGER, 6),
			new Attribute(2, 2, ComponentType.U16, Conversion.NORMALIZED, 8),
			new Attribute(3, 4, ComponentType.U8, Conversion.NORMALIZED, 12),
			new Attribute(4, 2, ComponentType.U8, Conversion.INTEGER, 16),
			new Attribute(5, 1, ComponentType.U8, Conversion.NORMALIZED, 18),
			new Attribute(6, 1, ComponentType.U8, Conversion.INTEGER, 19),
			new Attribute(7, 2, ComponentType.I8, Conversion.NORMALIZED, 20))));
		this.atlasSampler = device.createSampler(new SamplerDesc("terrain atlas", false, SamplerDesc.Mips.NEAREST_BLENDED));
		this.lightmapSampler = device.createSampler(new SamplerDesc("lightmap", true, SamplerDesc.Mips.NONE));
		this.layerSampler = device.createSampler(new SamplerDesc("g-buffer layer", false, SamplerDesc.Mips.NONE));
		this.uniforms = device.createBuffer(new BufferDesc("terrain/frame uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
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
	}

	public DebugLayer debugLayer() {
		return debugLayer;
	}

	public void setDebugLayer(DebugLayer layer) {
		debugLayer = layer;
	}

	/** Draws one pass of every section in view. */
	public void draw(Pass pass, View view) {
		writeUniforms(view);
		if (pass == Pass.OPAQUE)
			drawOpaque(view);
		else
			drawTranslucent(view);
	}

	private void drawOpaque(View view) {
		ensureGbuffer(view);
		// colour to "nothing here"; depth to the far plane
		device.clearColor(gbuffer, 0, 0, 0, 0, 0);
		device.clearColor(gbuffer, 4, 1, 1, 1, 1);
		gather(Pass.OPAQUE, view);
		device.pushDebugGroup("terrain g-buffer");
		if (!items.isEmpty()) {
			items.sort(NEAREST_FIRST_BY_BUFFER);
			submit(gbuffer, gbufferProgram, List.of(new TextureBinding(0, texture(view.atlasHandle(), true), atlasSampler)), DrawState.OPAQUE);
		}
		device.popDebugGroup();

		device.pushDebugGroup("terrain resolve");
		device.drawFullscreen(resolveProgram, null, List.of(new TextureBinding(0, albedo, layerSampler), new TextureBinding(1, normal, layerSampler),
			new TextureBinding(2, material, layerSampler), new TextureBinding(3, light, layerSampler), new TextureBinding(4, depthCopy, layerSampler),
			new TextureBinding(5, texture(view.lightmapHandle(), false), lightmapSampler)), uniforms);
		device.popDebugGroup();
	}

	private void drawTranslucent(View view) {
		gather(Pass.TRANSLUCENT, view);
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
			device.drawIndexedIndirect(target, program, layout, terrain.meshBuffer(block), indices, commands, (long) start * COMMAND_BYTES,
				end - start, textures, storage, uniforms, state);
			callsThisFrame++;
			start = end;
		}
		sectionsThisFrame += items.size();
	}

	private void writeUniforms(View view) {
		view.viewProjection().get(0, uniformBytes);
		view.viewProjection().invert(inverse).get(64, uniformBytes);
		uniformBytes.putFloat(128, view.fogRed()).putFloat(132, view.fogGreen()).putFloat(136, view.fogBlue()).putFloat(140, view.fogAlpha());
		uniformBytes.putFloat(144, view.fogStart()).putFloat(148, view.fogEnd()).putFloat(152, view.fogCylinder() ? 1 : 0)
			.putFloat(156, view.sameShadeEverywhere() ? 1 : 0);
		uniformBytes.putFloat(160, debugLayer.ordinal()).putFloat(164, 0).putFloat(168, 0).putFloat(172, 0);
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
		if (!gbuffer.isComplete())
			throw new IllegalStateException("the G-buffer could not be built on the game's depth buffer: " + gbuffer.status());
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
		gbuffer = null;
	}

	/** Finds the sections with geometry for this pass that are in view. */
	private void gather(Pass pass, View view) {
		pool.addAll(items);
		items.clear();
		frustum.set(view.viewProjection());
		TerrainStreamer.MeshVisitor visitor = (section, range, vertices) -> {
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
		};
		if (pass == Pass.OPAQUE)
			terrain.forEachOpaque(visitor);
		else
			terrain.forEachTranslucent(visitor);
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

	/** Sections drawn in the last finished frame, both passes together. */
	public int sectionsDrawn() {
		return sectionsDrawn;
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
		closeGbuffer();
		forwardProgram.close();
		gbufferProgram.close();
		resolveProgram.close();
		layout.close();
		atlasSampler.close();
		lightmapSampler.close();
		layerSampler.close();
		uniforms.close();
		commands.close();
		draws.close();
		indices.close();
	}
}
