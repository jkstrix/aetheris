package com.comedymonkey.aetheris.compat.create;

import java.util.ArrayDeque;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.integration.terrain.McTerrainSource;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.scene.StructurePlacement;
import com.comedymonkey.aetheris.terrain.MovingStructures;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.contraptions.render.ClientContraption;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * Create's contraptions (a windmill's sails, a bearing's or a piston's load, a minecart contraption, a train) given to
 * the engine as moving structures (terrain.MovingStructures), so that they cast shadows, from the sun's maps and by
 * ray tracing, and are mirrored (docs/phases/13-create-and-sub-levels.md).
 * <p>
 * They are not drawn by the engine where they are seen: Create draws a contraption itself, through Flywheel while a
 * Flywheel backend is on (ContraptionVisual; with the engine's own backend that drawing goes into the engine's G-buffer
 * and is lit there, compat.flywheel), and block by block otherwise. The engine's mesh of one only stands where Create's
 * drawing of it is: its blocks as Create draws them (ClientContraption.RenderedBlocks, in a world of the contraption's own),
 * placed as ContraptionVisual places its own drawing (the entity's place between ticks, then the contraption's own turns,
 * applyLocalTransforms).
 * <p>
 * A contraption's blocks change only when it is built or changed, and Create counts those changes (structureVersion);
 * its parts are meshed again only then, on the render thread (Create's world for a contraption is not to be read from
 * another), a few milliseconds' worth a frame.
 * <p>
 * Written against Create 6.0.10. The one class of the engine (with ContraptionBlocks) that names Create's; reached only
 * when Create is installed, from integration.MovingStructureFeed, which gives up on it should it fail to link.
 */
public final class CreateStructures {
	/** Contraptions are known by numbers with the top bit set (Sable's sub-levels have it clear), and the entity's own id. */
	private static final long CONTRAPTION = Long.MIN_VALUE;
	/** How long one frame may spend meshing contraptions' parts. */
	private static final long MESH_BUDGET_NANOS = 2_000_000;

	/** What has been done for each contraption: the version of its blocks meshed, and its parts still to mesh. */
	private static final class State {
		int version = Integer.MIN_VALUE;
		final ArrayDeque<int[]> waiting = new ArrayDeque<>();
	}

	private static final Long2ObjectOpenHashMap<State> states = new Long2ObjectOpenHashMap<>();
	/** The contraptions told of in this frame's update. */
	private static final LongOpenHashSet seen = new LongOpenHashSet();
	private static final double[] placement = new double[12];
	private static final float[] columns = new float[16];

	private CreateStructures() {}

	/** The world was left: nothing is kept. */
	public static void forget() {
		states.clear();
	}

	/** Everything is meshed again (the game reloaded its models). */
	public static void allChanged() {
		for (State state : states.values())
			state.version = Integer.MIN_VALUE;
	}

	/**
	 * Tells the structures of every contraption there is this frame, with their parts to mesh and where they are. Between
	 * MovingStructures.beginUpdate and endUpdate, on the render thread.
	 *
	 * @param entities every entity the game draws this frame (ClientLevel.entitiesForRendering), as the integration code
	 *                 lists them once a frame for all that look through them, in the game's order
	 */
	public static void update(Iterable<? extends Entity> entities, MovingStructures structures, float partialTick) {
		// (one set kept from frame to frame, and nothing to take out when nothing was kept: in a world with no contraption
		// this makes nothing at all each frame)
		seen.clear();
		long deadline = System.nanoTime() + MESH_BUDGET_NANOS;
		boolean meshedOne = false;
		for (Entity entity : entities) {
			if (!(entity instanceof AbstractContraptionEntity contraptionEntity) || !contraptionEntity.isAliveOrStale())
				continue;
			Contraption contraption = contraptionEntity.getContraption();
			if (contraption == null)
				continue;
			long id = CONTRAPTION | entity.getId() & 0xFFFFFFFFL;
			seen.add(id);
			structures.structure(id, false);
			ClientContraption client = contraption.getOrCreateClientContraptionLazy();
			ClientContraption.RenderedBlocks blocks = client.getRenderedBlocks();
			State state = states.computeIfAbsent(id, unused -> new State());
			if (state.version != client.structureVersion()) {
				state.version = client.structureVersion();
				// every part the contraption's blocks reach is meshed again, and those they no longer reach go
				LongOpenHashSet parts = new LongOpenHashSet();
				for (BlockPos pos : blocks.positions())
					parts.add(SectionKey.pack(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
				for (long key : structures.partKeys(id))
					if (!parts.contains(key))
						structures.dropPart(id, SectionKey.x(key), SectionKey.y(key), SectionKey.z(key));
				state.waiting.clear();
				for (long key : parts)
					state.waiting.add(new int[] {SectionKey.x(key), SectionKey.y(key), SectionKey.z(key)});
			}
			// (at least one part a frame, however long it takes, so that a large contraption always comes in the end)
			while (!state.waiting.isEmpty() && (!meshedOne || System.nanoTime() < deadline)) {
				int[] part = state.waiting.pollFirst();
				ContraptionBlocks region = new ContraptionBlocks(client.getRenderLevel(), blocks.lookup());
				SectionMesh mesh = McTerrainSource.meshBlocks(region, part[0] * 16, part[1] * 16, part[2] * 16);
				structures.setPart(id, part[0], part[1], part[2], mesh);
				meshedOne = true;
			}
			// Where Create draws it this frame (ContraptionVisual.setEmbeddingMatrices): the entity's place between ticks, or
			// where it is when the last one is not known, then the contraption's own turns about it.
			double x, y, z;
			if (contraptionEntity.isPrevPosInvalid()) {
				x = entity.getX();
				y = entity.getY();
				z = entity.getZ();
			} else {
				x = Mth.lerp(partialTick, entity.xo, entity.getX());
				y = Mth.lerp(partialTick, entity.yo, entity.getY());
				z = Mth.lerp(partialTick, entity.zo, entity.getZ());
			}
			PoseStack turns = new PoseStack();
			contraptionEntity.applyLocalTransforms(turns, partialTick);
			Matrix4f matrix = turns.last().pose();
			matrix.get(columns);
			StructurePlacement.ofMatrix(columns, x, y, z, placement);
			structures.place(id, placement, 1);
		}
		if (!states.isEmpty())
			states.keySet().removeIf(id -> !seen.contains(id));
	}
}
