package com.comedymonkey.worldrender.integration.terrain;

import java.util.List;
import java.util.function.Supplier;

import com.comedymonkey.worldrender.mesh.QuadWriter;
import com.comedymonkey.worldrender.mesh.SectionMesh;
import com.comedymonkey.worldrender.mesh.TerrainVertex;
import com.comedymonkey.worldrender.scene.SectionKey;
import com.comedymonkey.worldrender.terrain.TerrainStreamer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * The client's world, as the terrain streamer sees it: which sections are ready to mesh, and how to mesh one.
 * <p>
 * Meshing a section follows what Minecraft's own section compiler does, block for block, so the result contains what
 * vanilla's would: every block model with its mod-supplied model data and render layers, every fluid including mods'
 * own fluid renderers, and geometry mods add through NeoForge's section geometry event. The differences are where the
 * vertices go ({@link QuadSink}) and that directional shade is left out ({@link UnshadedRegion}). Block entities and
 * the visibility graph are not handled here: Minecraft's compiler still does those.
 * <p>
 * As in vanilla, the section's blocks are copied on the render thread and meshed on a worker.
 */
public final class McTerrainSource implements TerrainStreamer.Source {
	/** Per worker thread: the two passes' writers, reused from section to section. */
	private static final ThreadLocal<QuadWriter[]> WRITERS = ThreadLocal.withInitial(() -> new QuadWriter[] {new QuadWriter(4096), new QuadWriter(512)});

	/** The game's copies of chunks, shared by the snapshots of one batch; null between batches. */
	private RenderRegionCache batch;

	@Override
	public void beginBatch() {
		batch = new RenderRegionCache();
	}

	@Override
	public void endBatch() {
		batch = null;
	}

	@Override
	public Snapshot snapshot(long section) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		if (level == null)
			return Snapshot.EMPTY;
		SectionPos pos = SectionPos.of(SectionKey.x(section), SectionKey.y(section), SectionKey.z(section));
		// a mesh reads its neighbours (hidden faces, ambient occlusion, fluid heights), so all eight must be there
		for (int dz = -1; dz <= 1; dz++)
			for (int dx = -1; dx <= 1; dx++)
				if (level.getChunkSource().getChunk(pos.x() + dx, pos.z() + dz, ChunkStatus.FULL, false) == null)
					return Snapshot.WAITING;
		// mods' extra section geometry is asked for here, on the render thread, as vanilla does
		List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra = ClientHooks.gatherAdditionalRenderers(pos.origin(), level);
		// a section with no blocks of its own is still built when a mod has geometry to add to it, as the game does
		// (one cache for a frame's batch, as the game has: the sections of a column all need the same nine chunks' copies)
		RenderRegionCache regions = batch != null ? batch : new RenderRegionCache();
		RenderChunkRegion region = regions.createRegion(level, pos, extra.isEmpty());
		if (region == null)
			return Snapshot.EMPTY;
		BlockRenderDispatcher blocks = mc.getBlockRenderer();
		Supplier<SectionMesh> job = () -> mesh(pos, region, extra, blocks);
		return new Snapshot(State.READY, job);
	}

	private static SectionMesh mesh(SectionPos pos, RenderChunkRegion region, List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra,
		BlockRenderDispatcher blocks) {
		long start = System.nanoTime();
		QuadWriter[] writers = WRITERS.get();
		// a section that failed part-way on this thread left its quads in the writers; they are not this section's
		writers[0].reset();
		writers[1].reset();
		QuadSink opaque = new QuadSink(writers[0]), translucent = new QuadSink(writers[1]);
		UnshadedRegion unshaded = new UnshadedRegion(region);
		BlockPos origin = pos.origin();
		PoseStack pose = new PoseStack();
		RandomSource random = RandomSource.create();
		ShoreDistance shore = null;
		float[] lights = new float[0];
		int lightCount = 0;
		ModelBlockRenderer.enableCaching();
		try {
			for (BlockPos at : BlockPos.betweenClosed(origin, origin.offset(15, 15, 15))) {
				BlockState state = region.getBlockState(at);
				FluidState fluid = state.getFluidState();
				// A block that gives light is recorded as a light source. Of a light-giving fluid itself (lava; not a lantern
				// or a sea pickle that merely stands in water) only the surface
				// counts, and of that one block in four: a lake of lava is otherwise thousands of lights, and would crowd out
				// every torch near it.
				int emission = state.getLightEmission(region, at);
				if (emission > 0 && state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock && ((at.getX() & 1) != 0 || (at.getZ() & 1) != 0 || !region.getFluidState(at.above()).isEmpty()))
					emission = 0;
				if (emission > 0 && lightCount < MAX_LIGHTS_PER_SECTION) {
					if ((lightCount + 1) * SectionMesh.LIGHT_FLOATS > lights.length)
						lights = java.util.Arrays.copyOf(lights, Math.max(8, lightCount * 2) * SectionMesh.LIGHT_FLOATS);
					int base = lightCount++ * SectionMesh.LIGHT_FLOATS;
					float[] colour = lightColour(state);
					lights[base] = SectionPos.sectionRelative(at.getX()) + 0.5f;
					lights[base + 1] = SectionPos.sectionRelative(at.getY()) + 0.5f;
					lights[base + 2] = SectionPos.sectionRelative(at.getZ()) + 0.5f;
					lights[base + 3] = emission;
					lights[base + 4] = colour[0];
					lights[base + 5] = colour[1];
					lights[base + 6] = colour[2];
				}
				if (!fluid.isEmpty()) {
					QuadSink sink = sinkFor(ItemBlockRenderTypes.getRenderLayer(fluid), opaque, translucent, TerrainVertex.FLAG_FLUID);
					// water's vertices carry how far they are from the shore, for the waves
					if (fluid.is(net.minecraft.tags.FluidTags.WATER)) {
						if (shore == null)
							shore = new ShoreDistance(region, origin);
						sink.shore(shore);
					}
					blocks.renderLiquid(at, unshaded, sink, state, fluid);
					sink.shore(null);
				}
				if (state.getRenderShape() == RenderShape.MODEL) {
					BakedModel model = blocks.getBlockModel(state);
					ModelData data = model.getModelData(unshaded, at, state, region.getModelData(at));
					random.setSeed(state.getSeed(at));
					for (RenderType layer : model.getRenderTypes(state, random, data)) {
						QuadSink sink = sinkFor(layer, opaque, translucent, 0);
						pose.pushPose();
						pose.translate(SectionPos.sectionRelative(at.getX()), SectionPos.sectionRelative(at.getY()), SectionPos.sectionRelative(at.getZ()));
						blocks.renderBatched(state, at, unshaded, pose, sink, true, random, data, layer);
						pose.popPose();
						sink.finishPending();
					}
				}
			}
			// mods' extra geometry draws against the plain region, so it keeps whatever shading its renderer applies
			// Each layer a mod asks for gets a sink of its own, with that layer's marks: a mod's renderer may take two
			// layers' consumers first and write to them afterwards, and one shared sink would mark the first's quads as
			// the second's.
			if (!extra.isEmpty()) {
				java.util.Map<RenderType, QuadSink> own = new java.util.IdentityHashMap<>();
				ClientHooks.addAdditionalGeometry(extra, layer -> (VertexConsumer) own.computeIfAbsent(layer, wanted -> {
					boolean blended = wanted == RenderType.translucent() || wanted == RenderType.tripwire();
					QuadSink sink = new QuadSink(writers[blended ? 1 : 0]);
					sink.flags(blended ? 0 : flagsFor(wanted));
					return sink;
				}), region, pose);
				own.values().forEach(QuadSink::finishPending);
			}
			opaque.finishPending();
			translucent.finishPending();
		} finally {
			ModelBlockRenderer.clearCache();
		}
		return new SectionMesh(writers[0].take(), writers[1].take(), System.nanoTime() - start,
			lightCount == 0 ? null : java.util.Arrays.copyOf(lights, lightCount * SectionMesh.LIGHT_FLOATS));
	}

	/** A section with more light sources than this has the rest left out (they still light by the game's light levels). */
	private static final int MAX_LIGHTS_PER_SECTION = 64;
	private static final float[] PLAIN = {1, 1, 1}, SOUL = {0.45f, 0.8f, 1.15f}, RED = {1.15f, 0.3f, 0.25f}, FIRE = {1.1f, 0.8f, 0.55f},
		COOL = {0.8f, 0.95f, 1.15f}, PURPLE = {0.85f, 0.6f, 1.2f}, GREEN = {0.6f, 1.1f, 0.6f};

	/**
	 * A light-giving block's colour, relative to plain torchlight (which the game's own lightmap already tints warm).
	 * The game has no colour for a light, so this goes by the block's name; anything not recognised is plain.
	 */
	public static float[] lightColour(BlockState state) {
		String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		if (name.contains("soul"))
			return SOUL;
		if (name.contains("redstone"))
			return RED;
		if (name.contains("sea_lantern") || name.contains("conduit") || name.contains("beacon") || name.contains("end_rod") || name.contains("sea_pickle"))
			return COOL;
		if (name.contains("amethyst") || name.contains("portal") || name.contains("crying_obsidian") || name.contains("respawn_anchor"))
			return PURPLE;
		if (name.contains("verdant") || name.contains("glow_lichen") || name.contains("sculk"))
			return GREEN;
		if (name.contains("fire") || name.contains("lava") || name.contains("magma") || name.contains("furnace") || name.contains("smoker"))
			return FIRE;
		return PLAIN;
	}

	/** Which pass a Minecraft render layer's geometry goes to, with the sink set to mark it as that layer needs. */
	private static QuadSink sinkFor(RenderType layer, QuadSink opaque, QuadSink translucent, int extraFlags) {
		if (layer == RenderType.translucent() || layer == RenderType.tripwire()) {
			translucent.flags(extraFlags);
			return translucent;
		}
		opaque.flags(extraFlags | flagsFor(layer));
		return opaque;
	}

	/** The marks a solid layer's vertices carry. */
	private static int flagsFor(RenderType layer) {
		if (layer == RenderType.cutoutMipped())
			return TerrainVertex.FLAG_CUTOUT;
		if (layer == RenderType.cutout())
			return TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_NO_MIPS;
		return 0;
	}
}
