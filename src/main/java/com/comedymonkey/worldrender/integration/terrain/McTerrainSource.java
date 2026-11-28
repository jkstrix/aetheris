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
		RenderChunkRegion region = new RenderRegionCache().createRegion(level, pos);
		if (region == null)
			return Snapshot.EMPTY;
		// mods' extra section geometry is asked for here, on the render thread, as vanilla does
		List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra = ClientHooks.gatherAdditionalRenderers(pos.origin(), level);
		BlockRenderDispatcher blocks = mc.getBlockRenderer();
		Supplier<SectionMesh> job = () -> mesh(pos, region, extra, blocks);
		return new Snapshot(State.READY, job);
	}

	private static SectionMesh mesh(SectionPos pos, RenderChunkRegion region, List<AddSectionGeometryEvent.AdditionalSectionRenderer> extra,
		BlockRenderDispatcher blocks) {
		long start = System.nanoTime();
		QuadWriter[] writers = WRITERS.get();
		QuadSink opaque = new QuadSink(writers[0]), translucent = new QuadSink(writers[1]);
		UnshadedRegion unshaded = new UnshadedRegion(region);
		BlockPos origin = pos.origin();
		PoseStack pose = new PoseStack();
		RandomSource random = RandomSource.create();
		ModelBlockRenderer.enableCaching();
		try {
			for (BlockPos at : BlockPos.betweenClosed(origin, origin.offset(15, 15, 15))) {
				BlockState state = region.getBlockState(at);
				FluidState fluid = state.getFluidState();
				if (!fluid.isEmpty()) {
					QuadSink sink = sinkFor(ItemBlockRenderTypes.getRenderLayer(fluid), opaque, translucent, TerrainVertex.FLAG_FLUID);
					blocks.renderLiquid(at, unshaded, sink, state, fluid);
					sink.finishPending();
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
			ClientHooks.addAdditionalGeometry(extra, layer -> (VertexConsumer) sinkFor(layer, opaque, translucent, 0), region, pose);
			opaque.finishPending();
			translucent.finishPending();
		} finally {
			ModelBlockRenderer.clearCache();
		}
		return new SectionMesh(writers[0].take(), writers[1].take(), System.nanoTime() - start);
	}

	/** Which pass a Minecraft render layer's geometry goes to, with the sink set to mark it as that layer needs. */
	private static QuadSink sinkFor(RenderType layer, QuadSink opaque, QuadSink translucent, int extraFlags) {
		if (layer == RenderType.translucent() || layer == RenderType.tripwire()) {
			translucent.flags(extraFlags);
			return translucent;
		}
		int flags = extraFlags;
		if (layer == RenderType.cutoutMipped())
			flags |= TerrainVertex.FLAG_CUTOUT;
		else if (layer == RenderType.cutout())
			flags |= TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_NO_MIPS;
		opaque.flags(flags);
		return opaque;
	}
}
