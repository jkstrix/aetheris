package com.comedymonkey.aetheris.compat.sable;

import java.util.UUID;

import org.joml.Quaterniondc;
import org.joml.Vector2i;
import org.joml.Vector3dc;

import com.comedymonkey.aetheris.integration.terrain.McTerrainSource;
import com.comedymonkey.aetheris.scene.PlotGrid;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.scene.StructurePlacement;
import com.comedymonkey.aetheris.terrain.MovingStructures;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * Sable's sub-levels (the moving structures under Create Aeronautics, Simulated and the like) given to the engine as
 * moving structures (terrain.MovingStructures), so that it draws them with the terrain, lights them and has them cast
 * shadows (docs/phases/13-create-and-sub-levels.md).
 * <p>
 * A sub-level's blocks are real chunks of the client's world, in a plot of Sable's grid far out from the world's origin
 * (scene.PlotGrid). Each section of the plot that has blocks is meshed as a terrain section is, by the engine's own
 * mesher (integration.terrain.McTerrainSource: the plot's chunks are copied on the render thread and meshed on a worker),
 * and is a part of the structure; the structure is placed each frame where Sable draws it, by its render pose. Its sky
 * light is taken down as Sable's own shaders take it down (its plot's light knows nothing of the world around it).
 * <p>
 * While this draws sub-levels the game's own meshes of plot sections are built without their terrain, as every other
 * section's are while the engine draws (mixin.SectionCompilerMixin), and Sable has nothing of their blocks to draw; it
 * still draws their block entities and whatever else it draws. A sub-level of a single block Sable draws block by block
 * on its own: that one is not drawn here, and only casts shadows.
 * <p>
 * Written against Sable 2.0.6. This is the one class of the engine that names Sable's sub-level classes; it is reached
 * only when Sable is installed, and only from integration.MovingStructureFeed, which gives up on it should it fail to
 * link against the Sable installed.
 */
public final class SableStructures {
	private static final McTerrainSource SOURCE = new McTerrainSource();
	/** No more sections are copied for meshing than this in one frame (a new airship comes over some frames). */
	private static final int SNAPSHOTS_PER_FRAME = 48;
	/** Plot sections whose blocks or light have changed since the last frame (the game says so on the render thread). */
	private static final LongOpenHashSet changed = new LongOpenHashSet();
	/** For each sub-level, the sections of its plot already meshed, or found to have nothing to mesh. */
	private static final Long2ObjectOpenHashMap<LongOpenHashSet> settled = new Long2ObjectOpenHashMap<>();
	private static final double[] placement = new double[12];

	private SableStructures() {}

	/** Sable's grid of plots in this world, or null if the world has none. */
	public static PlotGrid grid(ClientLevel level) {
		SubLevelContainer container = SubLevelContainer.getContainer(level);
		if (container == null)
			return null;
		Vector2i origin = container.getOrigin();
		return new PlotGrid(origin.x, origin.y, container.getLogPlotSize(), container.getLogSideLength());
	}

	/** A section of a plot has changed: it is meshed again. */
	public static void sectionChanged(int x, int y, int z) {
		changed.add(SectionKey.pack(x, y, z));
	}

	/** A chunk of a plot has arrived: each of its sections is meshed again (they may have been waiting for it). */
	public static void chunkLoaded(int chunkX, int chunkZ, int minSection, int maxSection) {
		for (int y = minSection; y < maxSection; y++)
			changed.add(SectionKey.pack(chunkX, y, chunkZ));
	}

	/** Everything is meshed again (the game reloaded its models or settings). */
	public static void allChanged() {
		settled.clear();
	}

	/** The world was left: nothing is kept. */
	public static void forget() {
		settled.clear();
		changed.clear();
	}

	/**
	 * Tells the structures of every sub-level there is this frame, with its sections to mesh and where it is. Between
	 * MovingStructures.beginUpdate and endUpdate, on the render thread.
	 */
	public static void update(ClientLevel level, MovingStructures structures) {
		ClientSubLevelContainer container = SubLevelContainer.getContainer(level);
		LongOpenHashSet marks = changed.isEmpty() ? null : new LongOpenHashSet(changed);
		changed.clear();
		// (with no sub-level there is nothing to tell and nothing to keep: no set and no batch of copies is made for it, every
		// frame, which is what this does in nearly every world)
		if (container == null || container.getAllSubLevels().isEmpty()) {
			settled.clear();
			return;
		}
		LongOpenHashSet seen = new LongOpenHashSet();
		int budget = SNAPSHOTS_PER_FRAME;
		SOURCE.beginBatch();
		try {
			for (ClientSubLevel subLevel : container.getAllSubLevels()) {
				if (subLevel.isRemoved())
					continue;
				BoundingBox3ic bounds = subLevel.getPlot().getBoundingBox();
				if (bounds == null || bounds.equals(BoundingBox3i.EMPTY))
					continue;
				long id = idOf(subLevel);
				seen.add(id);
				// (a sub-level of one block Sable draws itself, block by block, whatever the engine does with sections)
				structures.structure(id, !VanillaSubLevelRenderDispatcher.isSingleBlock(subLevel));
				LongOpenHashSet done = settled.computeIfAbsent(id, unused -> new LongOpenHashSet());
				int lowX = bounds.minX() >> 4, lowY = bounds.minY() >> 4, lowZ = bounds.minZ() >> 4, highX = bounds.maxX() >> 4, highY = bounds.maxY() >> 4,
					highZ = bounds.maxZ() >> 4;
				// the parts of sections the plot no longer reaches go (the structure has shrunk)
				for (long key : structures.partKeys(id)) {
					int x = SectionKey.x(key), y = SectionKey.y(key), z = SectionKey.z(key);
					if (x < lowX || x > highX || y < lowY || y > highY || z < lowZ || z > highZ) {
						structures.dropPart(id, x, y, z);
						done.remove(key);
					}
				}
				for (int x = lowX; x <= highX; x++)
					for (int z = lowZ; z <= highZ; z++)
						for (int y = lowY; y <= highY; y++) {
							long key = SectionKey.pack(x, y, z);
							if (done.contains(key) && (marks == null || !marks.contains(key)))
								continue;
							if (budget == 0)
								continue;
							budget--;
							TerrainStreamer.Source.Snapshot snapshot = SOURCE.snapshot(key);
							switch (snapshot.state()) {
								case READY -> {
									structures.meshPart(id, x, y, z, snapshot.job());
									done.add(key);
								}
								case EMPTY -> {
									structures.dropPart(id, x, y, z);
									done.add(key);
								}
								// (a neighbouring chunk of the plot has not come yet: asked again next frame)
								case WAITING -> done.remove(key);
							}
						}
				// Where Sable draws it this frame: its render pose (a shared object, read at once), which Sable's own drawing
				// of its sections and block entities uses too.
				Pose3dc pose = subLevel.renderPose();
				Vector3dc position = pose.position(), pivot = pose.rotationPoint(), scale = pose.scale();
				Quaterniondc turn = pose.orientation();
				StructurePlacement.ofPose(position.x(), position.y(), position.z(), turn.x(), turn.y(), turn.z(), turn.w(), pivot.x(), pivot.y(), pivot.z(),
					scale.x(), scale.y(), scale.z(), placement);
				structures.place(id, placement, Math.max(0, Math.min(15, subLevel.getLatestSkyLightScale())) / 15f);
			}
		} finally {
			SOURCE.endBatch();
		}
		settled.keySet().removeIf(id -> !seen.contains(id));
	}

	/**
	 * Visits the block entities of every sub-level whose place is within {@code reach} blocks of the camera, each with its
	 * sub-level's placement (scene.StructurePlacement), for the ray tracer's block entity shapes
	 * (integration.BlockEntityCapture): they are in plot chunks twenty million blocks out, where nothing near the camera
	 * looks. While a sub-level's are visited the game's block entity renderers are told the camera is where it is in that
	 * sub-level's plot, as Sable tells them while it draws them (its BlockEntityRenderDispatcherExtension), so that a
	 * renderer that draws only near the camera draws there as it does on the screen; afterwards they are told nothing again.
	 */
	public static void forEachBlockEntity(ClientLevel level, double cameraX, double cameraY, double cameraZ, float reach,
		com.comedymonkey.aetheris.integration.MovingStructureFeed.BlockEntityVisitor visitor) {
		ClientSubLevelContainer container = SubLevelContainer.getContainer(level);
		if (container == null)
			return;
		net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher dispatcher = net.minecraft.client.Minecraft.getInstance().getBlockEntityRenderDispatcher();
		double[] here = new double[3], camera = new double[3];
		double limit = (double) reach * reach;
		try {
			for (ClientSubLevel subLevel : container.getAllSubLevels()) {
				BoundingBox3ic bounds = subLevel.getPlot().getBoundingBox();
				if (subLevel.isRemoved() || bounds == null || bounds.equals(BoundingBox3i.EMPTY))
					continue;
				Pose3dc pose = subLevel.renderPose();
				Vector3dc position = pose.position(), pivot = pose.rotationPoint(), scale = pose.scale();
				Quaterniondc turn = pose.orientation();
				double[] placed = StructurePlacement.ofPose(position.x(), position.y(), position.z(), turn.x(), turn.y(), turn.z(), turn.w(), pivot.x(), pivot.y(),
					pivot.z(), scale.x(), scale.y(), scale.z(), new double[12]);
				// (a plot wholly out of reach has none of its block entities in it: the box of every block of its chunks, as it is
				// placed, is farther than the reach, with a block to spare)
				if (!StructurePlacement.boxMayReach(placed, (bounds.minX() >> 4) * 16, level.getMinBuildHeight(), (bounds.minZ() >> 4) * 16, ((bounds.maxX() >> 4) + 1) * 16,
					level.getMaxBuildHeight(), ((bounds.maxZ() >> 4) + 1) * 16, cameraX, cameraY, cameraZ, reach + 1))
					continue;
				StructurePlacement.unapply(placed, cameraX, cameraY, cameraZ, camera);
				((dev.ryanhcode.sable.mixinterface.BlockEntityRenderDispatcherExtension) dispatcher)
					.sable$setCameraPosition(new net.minecraft.world.phys.Vec3(camera[0], camera[1], camera[2]));
				for (int chunkX = bounds.minX() >> 4; chunkX <= bounds.maxX() >> 4; chunkX++)
					for (int chunkZ = bounds.minZ() >> 4; chunkZ <= bounds.maxZ() >> 4; chunkZ++) {
						net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
						if (chunk == null)
							continue;
						for (net.minecraft.world.level.block.entity.BlockEntity entity : chunk.getBlockEntities().values()) {
							if (entity.isRemoved())
								continue;
							net.minecraft.core.BlockPos at = entity.getBlockPos();
							StructurePlacement.apply(placed, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5, here);
							double dx = here[0] - cameraX, dy = here[1] - cameraY, dz = here[2] - cameraZ;
							if (dx * dx + dy * dy + dz * dz <= limit)
								visitor.accept(entity, placed);
						}
					}
			}
		} finally {
			((dev.ryanhcode.sable.mixinterface.BlockEntityRenderDispatcherExtension) dispatcher).sable$setCameraPosition(null);
		}
	}

	/** The number a sub-level is known by from frame to frame: from its own unique id, which Sable keeps for it. */
	private static long idOf(ClientSubLevel subLevel) {
		UUID unique = subLevel.getUniqueId();
		long id = unique == null ? System.identityHashCode(subLevel) : unique.getMostSignificantBits() * 31 ^ unique.getLeastSignificantBits();
		// (the top bit is kept clear: Create's contraptions are known by numbers with it set)
		return id & Long.MAX_VALUE;
	}
}
