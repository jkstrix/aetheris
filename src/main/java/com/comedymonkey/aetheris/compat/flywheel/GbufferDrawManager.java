package com.comedymonkey.aetheris.compat.flywheel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4fc;

import com.comedymonkey.aetheris.terrain.PartCulling;
import com.comedymonkey.aetheris.terrain.ShapeCapture;
import com.mojang.datafixers.util.Pair;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.material.DepthTest;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.backend.Samplers;
import dev.engine_room.flywheel.backend.compile.ContextShader;
import dev.engine_room.flywheel.backend.compile.InstancingPrograms;
import dev.engine_room.flywheel.backend.compile.PipelineCompiler;
import dev.engine_room.flywheel.backend.engine.AbstractInstancer;
import dev.engine_room.flywheel.backend.engine.CommonCrumbling;
import dev.engine_room.flywheel.backend.engine.DrawManager;
import dev.engine_room.flywheel.backend.engine.GroupKey;
import dev.engine_room.flywheel.backend.engine.InstanceHandleImpl;
import dev.engine_room.flywheel.backend.engine.InstancerKey;
import dev.engine_room.flywheel.backend.engine.LightStorage;
import dev.engine_room.flywheel.backend.engine.MaterialRenderState;
import dev.engine_room.flywheel.backend.engine.MeshPool;
import dev.engine_room.flywheel.backend.engine.TextureBinder;
import dev.engine_room.flywheel.backend.engine.embed.Environment;
import dev.engine_room.flywheel.backend.engine.embed.EnvironmentStorage;
import dev.engine_room.flywheel.backend.engine.indirect.OitFramebuffer;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDrawManager;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedLight;
import dev.engine_room.flywheel.backend.engine.uniform.Uniforms;
import dev.engine_room.flywheel.backend.gl.TextureBuffer;
import dev.engine_room.flywheel.backend.gl.array.GlVertexArray;
import dev.engine_room.flywheel.backend.gl.shader.GlProgram;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.model.QuadIndexSequence;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.ResourceLocation;

/**
 * Flywheel's instancing draw manager (InstancedDrawManager, Flywheel 1.0.6) with its draws in two parts. Those whose
 * material is opaque and is drawn and depth-tested as solid things are (most of what Flywheel draws: Create's machines and
 * contraptions) are drawn into the engine's G-buffer, before the frame is lit, with the engine's own programs
 * (GbufferPrograms) and the engine's material maps; the rest (blended, glowing, see-through) are drawn where and as
 * Flywheel draws them, into the frame with Flywheel's own programs, and are relit with whatever else other mods draw.
 * Its instancers, mesh pool, light and instance buffers are Flywheel's own classes, used as Flywheel's manager uses them.
 * <p>
 * In a frame with no G-buffer pass (the engine not drawing this view, or this frame) every draw goes the second way, so
 * nothing Flywheel draws is ever left out.
 */
final class GbufferDrawManager extends DrawManager<InstancedInstancer<?>> {
	private static boolean captureFullLogged;
	private static final Comparator<InstancedDraw> DRAW_COMPARATOR = Comparator.comparingInt(InstancedDraw::bias)
		.thenComparingInt(InstancedDraw::indexOfMeshInModel)
		.thenComparing(InstancedDraw::material, MaterialRenderState.COMPARATOR);
	private static final ResourceLocation BLOCK_ATLAS = InventoryMenu.BLOCK_ATLAS;

	private final List<InstancedDraw> allDraws = new ArrayList<>();
	private boolean needSort;
	/** Drawn into the G-buffer; drawn into the frame as Flywheel draws them; and drawn by order-independent blending. */
	private final List<InstancedDraw> gbufferDraws = new ArrayList<>(), forwardDraws = new ArrayList<>(), oitDraws = new ArrayList<>();
	private final InstancingPrograms programs;
	private final MeshPool meshPool;
	private final GlVertexArray vao;
	private final TextureBuffer instanceTexture;
	private final InstancedLight light;
	private final OitFramebuffer oitFramebuffer;
	/** Whether this frame's draws have been made ready (instancers' buffers written, meshes and light sent). */
	private boolean prepared;

	GbufferDrawManager(InstancingPrograms programs) {
		programs.acquire();
		this.programs = programs;
		this.meshPool = new MeshPool();
		this.vao = GlVertexArray.create();
		this.instanceTexture = new TextureBuffer();
		this.light = new InstancedLight();
		this.meshPool.bind(this.vao);
		this.oitFramebuffer = new OitFramebuffer(programs.oitPrograms());
	}

	/** Whether a material is one the G-buffer can hold: opaque, writing colour and depth, tested as solid things are. */
	static boolean intoGbuffer(Material material) {
		return material.transparency() == Transparency.OPAQUE && material.writeMask() == WriteMask.COLOR_DEPTH
			&& (material.depthTest() == DepthTest.LEQUAL || material.depthTest() == DepthTest.LESS);
	}

	@Override
	public void render(LightStorage lightStorage, EnvironmentStorage environmentStorage) {
		// (Flywheel's engine calls this; the engine's own does not: see prepare, drawGbuffer and drawForward)
		try {
			prepare(lightStorage);
			drawForward(true);
		} catch (LinkageError e) {
			AetherisBackend.linkFailed("drawing", e);
		}
	}

	/**
	 * This frame's draws made ready, once a frame, as Flywheel's manager makes them ready before it draws: new
	 * instancers set up, empty ones let go of, changed instances written to their buffers, the draws put in order, the
	 * meshes and the light sent.
	 */
	void prepare(LightStorage lightStorage) {
		super.render(lightStorage, null);
		this.instancers.values().removeIf(instancer -> {
			if (instancer.instanceCount() == 0) {
				instancer.delete();
				return true;
			}
			instancer.updateBuffer();
			return false;
		});
		this.needSort |= this.allDraws.removeIf(InstancedDraw::deleted);
		this.infos.keySet().removeIf(InstancedDraw::deleted);
		if (this.needSort) {
			this.allDraws.sort(DRAW_COMPARATOR);
			this.gbufferDraws.clear();
			this.forwardDraws.clear();
			this.oitDraws.clear();
			for (InstancedDraw draw : this.allDraws) {
				if (draw.material().transparency() == Transparency.ORDER_INDEPENDENT)
					this.oitDraws.add(draw);
				else if (intoGbuffer(draw.material()))
					this.gbufferDraws.add(draw);
				else
					this.forwardDraws.add(draw);
			}
			this.needSort = false;
		}
		this.meshPool.flush();
		this.light.flush(lightStorage);
		prepared = true;
	}

	/** Whether there is anything at all to draw into the G-buffer. */
	boolean anyForGbuffer() {
		return !gbufferDraws.isEmpty();
	}

	/**
	 * Whether this frame's preparing could leave anything to draw into the G-buffer, asked before it (and after Flywheel's
	 * work for the frame is finished, which is what makes new instancers). Draws are made only for instancers waiting to
	 * be set up, and every draw already made that the G-buffer can hold is in {@link #gbufferDraws} from the end of the
	 * preparing that made it (the draws are sorted there and then); preparing otherwise only takes draws away. So with
	 * none of either, the G-buffer will have nothing of Flywheel's this frame.
	 */
	boolean mayDrawIntoGbuffer() {
		return !gbufferDraws.isEmpty() || !initializationQueue.isEmpty();
	}

	/**
	 * Lists this frame's instances that go into the G-buffer (terrain.PartCulling): for each listed instancer, those in
	 * view, and, when it is to be written down for the tracer this frame, first those within {@code reach} of the camera.
	 * Called after Flywheel's work for the frame is finished (nothing changes the instances after it this frame) and before
	 * the preparing, which the lists are kept for: an instancer that is to be set up there is in {@link #instancers} already,
	 * and is listed with the rest.
	 * <p>
	 * An instancer is written down only when what was written down of it before is no longer right
	 * (docs/phases/15-flywheel-parts-out-of-sight.md, second part): an instance of it within the reach moves by itself
	 * (turns, scrolls), an instance has changed since (Flywheel's own marks: added, moved, removed, its numbers changed), the
	 * instances within the reach are not those of last time, or what came back of one of its draws is not held (never
	 * written down, let go of, or written down from another origin). Otherwise its draws are kept from before. An instancer
	 * not listed is written down whole every frame the capture can be, as before.
	 *
	 * @param viewProjection the matrix Flywheel draws with (its uniforms' flw_viewProjection), from places relative to its
	 *                       render origin to clip space
	 * @param reach          how far from the camera parts are for the tracer; below zero for none
	 * @param capture        where parts are written down, or null for nowhere
	 */
	void cull(Matrix4fc viewProjection, float cameraX, float cameraY, float cameraZ, float reach, ShapeCapture capture, int originX, int originY, int originZ) {
		lists.begin(viewProjection, cameraX, cameraY, cameraZ, capture == null ? -1 : reach);
		listed.clear();
		recording = capture != null && reach >= 0 && capture.canRecord();
		int whole = 0;
		for (InstancedInstancer<?> instancer : instancers.values()) {
			if (!(instancer instanceof CullingInstancer<?> culling) || !culling.intoGbuffer())
				continue;
			int count = culling.instanceCount();
			if (count == 0)
				continue;
			if (!culling.listed()) {
				whole += count;
				continue;
			}
			culling.refreshBounds();
			listed.put(culling, lists.add(culling.spheres(), culling.moving(), count, (inReach, reached, anyMoving) -> {
				if (!recording)
					return false;
				if (!anyMoving && !culling.materialMoves() && culling.capturedStill(inReach, reached) && allHeld(culling, capture, originX, originY, originZ))
					return false;
				culling.captured(inReach, reached);
				return true;
			}));
		}
		wholeInstances = whole;
		capturingWhole = recording;
	}

	/** Whether what came back of every G-buffer draw of an instancer, drawn from this origin, is held by the capture. */
	private static boolean allHeld(CullingInstancer<?> instancer, ShapeCapture capture, int originX, int originY, int originZ) {
		for (InstancedDraw draw : instancer.draws())
			if (intoGbuffer(draw.material()) && !draw.mesh().isInvalid() && !capture.holds(draw, originX, originY, originZ))
				return false;
		return true;
	}

	/** Whether this frame's listing found the capture able to write down (no result on its way back). */
	boolean recording() {
		return recording;
	}

	/**
	 * This frame's plan for the tracer when nothing is drawn into the G-buffer: every G-buffer draw of each listed instancer
	 * with anything within the reach is kept from before (none is written down: one that was to be would have entries, and
	 * the G-buffer pass would not have been left out). The draws are those the last preparing left, which are this frame's:
	 * an instancer that is new would be written down, and one emptied has nothing within the reach. A plan that is the last
	 * one again does nothing (ShapeCapture.endFrame).
	 */
	void planKept(ShapeCapture capture, int originX, int originY, int originZ) {
		if (!recording || !capture.beginFrame(originX, originY, originZ))
			return;
		for (InstancedDraw draw : gbufferDraws) {
			DrawInfo info = infos.get(draw);
			PartCulling.Listed list = info == null ? null : listed.get(info.instancer());
			if (list != null && list.inReach() > 0 && !draw.mesh().isInvalid())
				capture.keep(draw);
		}
		capture.endFrame();
	}

	/** This frame's lists, to be sent to the GPU before the drawing. */
	PartCulling.Lists lists() {
		return lists;
	}

	/**
	 * Whether this frame's lists leave nothing at all to draw into the G-buffer or to write down: no instance in view or
	 * in reach, and no instancer drawn whole.
	 */
	boolean nothingListed() {
		return lists.size() == 0 && wholeInstances == 0;
	}

	/** How many instancers, G-buffer draws and other draws there are, and what this frame drew, in words, for the report. */
	String describe() {
		String instances = String.format(java.util.Locale.ROOT, "; instances into the G-buffer: %,d, of them %,d in view", lists.instances() + wholeInstances,
			lists.inView() + wholeInstances);
		String whole = wholeInstances == 0 ? "" : String.format(java.util.Locale.ROOT, " (%,d of a kind drawn whole)", wholeInstances);
		String traced = String.format(java.util.Locale.ROOT, ", %,d within the tracer's reach, %,d written down for it this frame", lists.inReach() + wholeInstances,
			lists.captured() + (capturingWhole ? wholeInstances : 0));
		return instancers.size() + " instancers, " + gbufferDraws.size() + " draws into the G-buffer, " + (forwardDraws.size() + oitDraws.size())
			+ " drawn as Flywheel draws them" + instances + whole + traced;
	}

	private final PartCulling.Lists lists = new PartCulling.Lists();
	/** This frame's place in the lists of each listed instancer; one not in it is drawn and written down whole. */
	private final java.util.IdentityHashMap<InstancedInstancer<?>, PartCulling.Listed> listed = new java.util.IdentityHashMap<>();
	/** Instances of instancers drawn whole this frame (not listed), and whether they are written down too. */
	private int wholeInstances;
	private boolean capturingWhole;
	/** Whether this frame's capture can write down (decided at the listing). */
	private boolean recording;

	/**
	 * The G-buffer's draws, with the engine's programs, into whatever framebuffer is bound (the engine binds its G-buffer
	 * around this: GfxDevice.drawForeign, with this frame's entries bound for the vertex shader). Flywheel's uniforms must be
	 * up to date for this frame, and {@link #cull} done. A listed instancer's draws draw its entries (those for the tracer
	 * first, then those in view; the vertex shader leaves out what is neither drawn nor written down); one with no entries
	 * is not drawn at all. An instancer not listed is drawn whole, as Flywheel draws it.
	 *
	 * @param capture where to write the places the vertices end up, or null not to
	 */
	void drawGbuffer(float sunX, float sunY, float sunZ, boolean engineLit, ShapeCapture capture) {
		if (gbufferDraws.isEmpty())
			return;
		Uniforms.bindAll();
		this.vao.bindForDraw();
		TextureBinder.bindLightAndOverlay();
		this.light.bind();
		for (InstancedDraw drawCall : gbufferDraws) {
			DrawInfo info = infos.get(drawCall);
			// (every draw is made with its information in initialize; one without would have nothing to draw it by)
			if (info == null || drawCall.mesh().isInvalid())
				continue;
			PartCulling.Listed list = listed.get(info.instancer());
			int count = list == null ? info.instancer().instanceCount() : list.count();
			int vertices = drawCall.mesh().vertexCount();
			// this frame's plan for the tracer: an instancer not listed is written down whole, as before; a listed one with
			// anything within the reach is written down (its first entries) or kept from before
			int forTracer = 0, base = -1;
			if (capture != null) {
				if (list == null) {
					forTracer = count;
					base = capture.reserve(drawCall, vertices, count, info.triangles());
				} else if (list.captured() > 0) {
					forTracer = list.captured();
					base = capture.reserve(drawCall, vertices, forTracer, info.triangles());
					// (no room left this frame: the tracer keeps what it has of it, and it is written down when there is room)
					if (base < 0) {
						if (!captureFullLogged) {
							captureFullLogged = true;
							org.slf4j.LoggerFactory.getLogger("Aetheris").warn("No room to capture more Flywheel parts for the ray tracer this frame; the rest wait. Logged once.");
						}
						capture.keep(drawCall);
						if (info.instancer() instanceof CullingInstancer<?> culling)
							culling.notCaptured();
					}
				} else if (list.inReach() > 0) {
					capture.keep(drawCall);
				}
			}
			if (count == 0)
				continue;
			Material material = drawCall.material();
			GroupKey<?> groupKey = drawCall.groupKey;
			Environment environment = groupKey.environment();
			GlProgram program = GbufferPrograms.get(groupKey.instanceType(), environment.contextShader(), material);
			if (program == null)
				continue;
			program.bind();
			environment.setupDraw(program);
			InstancedDrawManager.uploadMaterialUniform(program, material);
			program.setUInt("_flw_baseVertex", drawCall.mesh().baseVertex());
			program.setVec4("_aetheris_sun", sunX, sunY, sunZ, engineLit ? 1 : 0);
			program.setUInt("_aetheris_blockAtlas", BLOCK_ATLAS.equals(material.texture()) ? 1 : 0);
			program.setUInt("_aetheris_list", list == null ? 0 : list.base() + 1);
			program.setUInt("_aetheris_listCaptured", base < 0 ? 0 : forTracer);
			program.setUInt("_aetheris_captureBase", Math.max(base, 0));
			program.setUInt("_aetheris_captureVertices", base < 0 ? 0 : vertices);
			program.setUInt("_aetheris_captureLimit", capture == null ? 0 : capture.limit());
			MaterialRenderState.setup(material);
			Samplers.INSTANCE_BUFFER.makeActive();
			// (InstancedDraw.render, with this frame's count in place of the instancer's whole count)
			info.instancer().bind(this.instanceTexture);
			drawCall.mesh().draw(count);
		}
		MaterialRenderState.reset();
		TextureBinder.resetLightAndOverlay();
	}

	/**
	 * What is kept of each draw beside what Flywheel's InstancedDraw keeps to itself: its instancer, and its mesh's
	 * triangles as indices of the mesh's vertices (null for a mesh of quads, four vertices each in order, which is
	 * Flywheel's QuadIndexSequence and nearly every mesh there is).
	 */
	private record DrawInfo(InstancedInstancer<?> instancer, int[] triangles) {}

	private final java.util.IdentityHashMap<InstancedDraw, DrawInfo> infos = new java.util.IdentityHashMap<>();

	/** A mesh's triangles as its index sequence fills them in, or null for a mesh of quads. */
	private static int[] triangles(dev.engine_room.flywheel.api.model.Mesh mesh) {
		if (mesh.indexSequence() == QuadIndexSequence.INSTANCE || mesh.indexCount() <= 0)
			return null;
		long at = org.lwjgl.system.MemoryUtil.nmemAlloc(mesh.indexCount() * 4L);
		try {
			mesh.indexSequence().fill(at, mesh.indexCount());
			int[] indices = new int[mesh.indexCount()];
			for (int i = 0; i < indices.length; i++)
				indices[i] = org.lwjgl.system.MemoryUtil.memGetInt(at + i * 4L);
			return indices;
		} finally {
			org.lwjgl.system.MemoryUtil.nmemFree(at);
		}
	}

	/**
	 * The draws that go into the frame, with Flywheel's own programs, as its manager draws them: the blended and other
	 * not-solid ones, the order-independent ones, and, when the G-buffer was not drawn into this frame, the solid ones too.
	 */
	void drawForward(boolean withSolid) {
		if (!prepared)
			return;
		prepared = false;
		boolean any = !forwardDraws.isEmpty() || !oitDraws.isEmpty() || withSolid && !gbufferDraws.isEmpty();
		if (!any)
			return;
		Uniforms.bindAll();
		this.vao.bindForDraw();
		TextureBinder.bindLightAndOverlay();
		this.light.bind();
		if (withSolid)
			submit(gbufferDraws);
		submit(forwardDraws);
		if (!this.oitDraws.isEmpty()) {
			this.oitFramebuffer.prepare();
			this.oitFramebuffer.depthRange();
			submitOit(PipelineCompiler.OitMode.DEPTH_RANGE);
			this.oitFramebuffer.renderTransmittance();
			submitOit(PipelineCompiler.OitMode.GENERATE_COEFFICIENTS);
			this.oitFramebuffer.renderDepthFromTransmittance();
			this.vao.bindForDraw();
			this.oitFramebuffer.accumulate();
			submitOit(PipelineCompiler.OitMode.EVALUATE);
			this.oitFramebuffer.composite();
		}
		MaterialRenderState.reset();
		TextureBinder.resetLightAndOverlay();
	}

	private void submit(List<InstancedDraw> draws) {
		for (InstancedDraw drawCall : draws) {
			Material material = drawCall.material();
			GroupKey<?> groupKey = drawCall.groupKey;
			Environment environment = groupKey.environment();
			GlProgram program = this.programs.get(groupKey.instanceType(), environment.contextShader(), material, PipelineCompiler.OitMode.OFF);
			program.bind();
			environment.setupDraw(program);
			InstancedDrawManager.uploadMaterialUniform(program, material);
			program.setUInt("_flw_baseVertex", drawCall.mesh().baseVertex());
			MaterialRenderState.setup(material);
			Samplers.INSTANCE_BUFFER.makeActive();
			drawCall.render(this.instanceTexture);
		}
	}

	private void submitOit(PipelineCompiler.OitMode mode) {
		for (InstancedDraw drawCall : this.oitDraws) {
			Material material = drawCall.material();
			GroupKey<?> groupKey = drawCall.groupKey;
			Environment environment = groupKey.environment();
			GlProgram program = this.programs.get(groupKey.instanceType(), environment.contextShader(), material, mode);
			program.bind();
			environment.setupDraw(program);
			InstancedDrawManager.uploadMaterialUniform(program, material);
			program.setUInt("_flw_baseVertex", drawCall.mesh().baseVertex());
			MaterialRenderState.setupOit(material);
			Samplers.INSTANCE_BUFFER.makeActive();
			drawCall.render(this.instanceTexture);
		}
	}

	@Override
	public void delete() {
		this.instancers.values().forEach(InstancedInstancer::delete);
		this.allDraws.forEach(InstancedDraw::delete);
		this.allDraws.clear();
		this.infos.clear();
		this.listed.clear();
		this.gbufferDraws.clear();
		this.forwardDraws.clear();
		this.oitDraws.clear();
		this.meshPool.delete();
		this.instanceTexture.delete();
		this.programs.release();
		this.vao.delete();
		this.light.delete();
		this.oitFramebuffer.delete();
		super.delete();
	}

	@Override
	protected <I extends Instance> InstancedInstancer<I> create(InstancerKey<I> key) {
		// (Flywheel's instancer, keeping the sphere of each instance beside it for the lists: CullingInstancer; Flywheel's
		// own, until Flywheel chooses again, when that does not fit the Flywheel installed)
		try {
			return new CullingInstancer<>(key, new AbstractInstancer.Recreate<>(key, this));
		} catch (LinkageError e) {
			AetherisBackend.linkFailed("making an instancer", e);
			return new InstancedInstancer<>(key, new AbstractInstancer.Recreate<>(key, this));
		}
	}

	@Override
	protected <I extends Instance> void initialize(InstancerKey<I> key, InstancedInstancer<?> instancer) {
		try {
			initializeDraws(key, instancer);
		} catch (LinkageError e) {
			AetherisBackend.linkFailed("setting up an instancer", e);
		}
	}

	private <I extends Instance> void initializeDraws(InstancerKey<I> key, InstancedInstancer<?> instancer) {
		instancer.init();
		List<Model.ConfiguredMesh> meshes = key.model().meshes();
		for (int i = 0; i < meshes.size(); i++) {
			Model.ConfiguredMesh entry = meshes.get(i);
			MeshPool.PooledMesh mesh = this.meshPool.alloc(entry.mesh());
			GroupKey<?> groupKey = new GroupKey<>(key.type(), key.environment());
			InstancedDraw instancedDraw = new InstancedDraw(instancer, mesh, groupKey, entry.material(), key.bias(), i);
			this.allDraws.add(instancedDraw);
			this.infos.put(instancedDraw, new DrawInfo(instancer, triangles(entry.mesh())));
			this.needSort = true;
			instancer.addDrawCall(instancedDraw);
		}
	}

	@Override
	public void renderCrumbling(List<Engine.CrumblingBlock> crumblingBlocks) {
		try {
			drawCrumbling(crumblingBlocks);
		} catch (LinkageError e) {
			AetherisBackend.linkFailed("drawing the cracks of blocks being broken", e);
		}
	}

	private void drawCrumbling(List<Engine.CrumblingBlock> crumblingBlocks) {
		Map<GroupKey<?>, ? extends Int2ObjectMap<? extends List<? extends Pair<? extends InstancedInstancer<?>, InstanceHandleImpl<?>>>>> byType = doCrumblingSort(
			crumblingBlocks, handle -> handle instanceof InstancedInstancer<?> instancer ? instancer : null);
		if (byType.isEmpty())
			return;
		SimpleMaterial.Builder crumblingMaterial = SimpleMaterial.builder();
		Uniforms.bindAll();
		this.vao.bindForDraw();
		TextureBinder.bindLightAndOverlay();
		for (var groupEntry : byType.entrySet()) {
			GroupKey<?> shader = groupEntry.getKey();
			for (var progressEntry : groupEntry.getValue().int2ObjectEntrySet()) {
				Samplers.CRUMBLING.makeActive();
				TextureBinder.bind(ModelBakery.BREAKING_LOCATIONS.get(progressEntry.getIntKey()));
				for (Pair<? extends InstancedInstancer<?>, InstanceHandleImpl<?>> pair : progressEntry.getValue()) {
					InstancedInstancer<?> instancer = pair.getFirst();
					int index = pair.getSecond().index;
					for (InstancedDraw draw : instancer.draws()) {
						CommonCrumbling.applyCrumblingProperties(crumblingMaterial, draw.material());
						GlProgram program = this.programs.get(shader.instanceType(), ContextShader.CRUMBLING, crumblingMaterial, PipelineCompiler.OitMode.OFF);
						program.bind();
						program.setInt("_flw_baseInstance", index);
						InstancedDrawManager.uploadMaterialUniform(program, crumblingMaterial);
						MaterialRenderState.setup(crumblingMaterial);
						Samplers.INSTANCE_BUFFER.makeActive();
						draw.renderOne(this.instanceTexture);
					}
				}
			}
		}
		MaterialRenderState.reset();
		TextureBinder.resetLightAndOverlay();
	}

	@Override
	public void triggerFallback() {
		// the engine's programs are given up on until the next resource reload; Flywheel chooses its backend again
		GbufferPrograms.broken();
		Minecraft.getInstance().levelRenderer.allChanged();
	}

	@Override
	public MeshPool meshPool() {
		return this.meshPool;
	}
}
