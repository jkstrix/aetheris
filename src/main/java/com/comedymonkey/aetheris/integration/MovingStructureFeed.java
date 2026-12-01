package com.comedymonkey.aetheris.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.scene.PlotGrid;
import com.comedymonkey.aetheris.terrain.MovingStructures;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.fml.ModList;

/**
 * Where Sable's sub-levels and Create's contraptions reach the engine's moving structures (terrain.MovingStructures;
 * docs/phases/13-create-and-sub-levels.md). The classes that name those mods' own (compat.sable.SableStructures,
 * compat.create.CreateStructures) are reached only from here, only when the mod is installed, and each call into them is
 * guarded: should one fail to link against the version installed, or throw, it is given up on for the session and that
 * mod's structures are left to its own drawing, as they were before the engine drew them.
 * <p>
 * Sable's plot chunks are kept from the engine's terrain here too: they are not terrain, wherever they are drawn. And
 * whether the game's own meshes of them are built without their blocks (mixin.SectionCompilerMixin), so that only the
 * engine draws them, is decided here: only while the engine draws sub-levels.
 */
public final class MovingStructureFeed {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final boolean SABLE = isLoaded("sable"), CREATE = isLoaded("create"), FLYWHEEL = isLoaded("flywheel");
	private static boolean sableBroken, createBroken;
	/** Sable's grid of plots in the world being drawn, for the game's chunk builders to ask of; null without one. */
	private static volatile PlotGrid plotGrid;
	/**
	 * Whether the engine draws sub-levels (and so the game's meshes of plot sections are built without their blocks, as
	 * every other section's are while the engine draws): the setting is on and Sable is there and has not failed.
	 * Changed only on the client's tick, with the game's chunks rebuilt at once, so the game's meshes and this agree.
	 */
	private static volatile boolean subLevelsByEngine = SABLE && settingOn();
	/** The Flywheel setting as last applied (Flywheel chooses its backend again only when the chunks are rebuilt). */
	private static boolean flywheelApplied = flywheelSetting();

	private MovingStructureFeed() {}

	private static boolean isLoaded(String mod) {
		return ModList.get() != null && ModList.get().isLoaded(mod);
	}

	private static boolean settingOn() {
		return AetherisConfig.SPEC.isLoaded() ? AetherisConfig.MOVING_STRUCTURES.get() : true;
	}

	private static boolean flywheelSetting() {
		return AetherisConfig.SPEC.isLoaded() ? AetherisConfig.FLYWHEEL_BACKEND.get() : true;
	}

	/** Whether a chunk is one of Sable's plot chunks: not terrain, whatever draws it. Any thread. */
	public static boolean isPlot(int chunkX, int chunkZ) {
		PlotGrid grid = plotGrid;
		return grid != null && grid.contains(chunkX, chunkZ);
	}

	/**
	 * Whether the game's mesh of a section is to be built without its blocks, because the engine draws them: any section
	 * while the engine draws terrain, but a section of one of Sable's plots only while the engine draws sub-levels too.
	 * Asked on the game's chunk-building threads.
	 */
	public static boolean hollows(int chunkX, int chunkZ) {
		if (!AetherisClient.drawsTerrain())
			return false;
		return subLevelsByEngine || !isPlot(chunkX, chunkZ);
	}

	/** The world's plot grid is read again (a new world, or the game's chunks are being rebuilt). Render thread. */
	public static void readGrid(ClientLevel level) {
		PlotGrid grid = null;
		if (SABLE && !sableBroken && level != null) {
			try {
				grid = com.comedymonkey.aetheris.compat.sable.SableStructures.grid(level);
			} catch (LinkageError | RuntimeException e) {
				giveUpSable(e);
			}
		}
		plotGrid = grid;
	}

	/**
	 * Once a client tick: when the moving structures setting or the Flywheel one has been switched, or Sable has been
	 * given up on, the game's chunks are rebuilt, so that the game's meshes of plot sections are built as the new choice
	 * needs (and Sable, which rebuilds its sub-levels with them, draws them again or stops), and Flywheel chooses its
	 * backend again.
	 */
	static void tick(Minecraft mc) {
		boolean subLevels = SABLE && !sableBroken && settingOn();
		boolean flywheel = flywheelSetting();
		boolean rebuild = subLevels != subLevelsByEngine || FLYWHEEL && flywheel != flywheelApplied;
		subLevelsByEngine = subLevels;
		flywheelApplied = flywheel;
		if (rebuild && mc.level != null && AetherisClient.drawsTerrain())
			mc.levelRenderer.allChanged();
	}

	/**
	 * Tells the renderer's moving structures what there is this frame: every sub-level and contraption, with what is to
	 * be meshed and where each is. At the solid pass, before the renderer draws.
	 */
	static void update(Minecraft mc, TerrainRenderer renderer, float partialTick, double cameraX, double cameraY, double cameraZ) {
		MovingStructures structures = renderer.structures();
		if (!settingOn() || !SABLE && !CREATE || mc.level == null) {
			if (structures.structureCount() > 0)
				structures.clear();
			return;
		}
		ClientLevel level = mc.level;
		structures.beginUpdate();
		try {
			if (SABLE && !sableBroken && subLevelsByEngine) {
				try {
					com.comedymonkey.aetheris.compat.sable.SableStructures.update(level, structures);
				} catch (LinkageError | RuntimeException e) {
					giveUpSable(e);
				}
			}
			if (CREATE && !createBroken) {
				try {
					com.comedymonkey.aetheris.compat.create.CreateStructures.update(FrameEntities.of(level), structures, partialTick);
				} catch (LinkageError | RuntimeException e) {
					createBroken = true;
					LOGGER.warn("Create's contraptions could not be read ({}); they cast no shadows of their own this session, and Create draws them as before", e.toString(), e);
				}
			}
		} finally {
			structures.endUpdate(cameraX, cameraY, cameraZ);
		}
	}

	/** The CPU time of telling the renderer of the structures and of Flywheel each frame, smoothed, in nanoseconds. */
	private static double preparingNanos;

	/** How long telling the renderer of the structures and of Flywheel took this frame (AetherisClient times the two). */
	static void prepared(long nanos) {
		preparingNanos += (nanos - preparingNanos) * 0.05;
	}

	/**
	 * What there is of moving structures and of Flywheel this frame, and what preparing them costs, as a line for the
	 * report (docs/phases/15-idle-cost-of-moving-structures.md says what to read in it).
	 */
	static String describe(TerrainRenderer renderer) {
		return String.format(java.util.Locale.ROOT, "moving structures: setting %s, Sable %s, Create %s; %s; told of in %.1f us CPU a frame; %s",
			settingOn() ? "on" : "off", !SABLE ? "absent" : sableBroken ? "given up on" : "there", !CREATE ? "absent" : createBroken ? "given up on" : "there",
			renderer.structures().structureCount() > 0 ? renderer.structures().describe() : "none", preparingNanos / 1000, FlywheelFeed.describe());
	}

	/** Told of a block entity of a moving structure, with that structure's placement (scene.StructurePlacement). */
	@FunctionalInterface
	public interface BlockEntityVisitor {
		void accept(net.minecraft.world.level.block.entity.BlockEntity entity, double[] placement);
	}

	/**
	 * Visits the block entities of Sable's sub-levels within {@code reach} of the camera, while the engine draws
	 * sub-levels, for the ray tracer (BlockEntityCapture). Create's contraptions' block entities are drawn by Create's
	 * entity renderer, and come to the tracer with the entities (EntityCapture); nothing is visited for them here.
	 */
	static void forEachSubLevelBlockEntity(ClientLevel level, double cameraX, double cameraY, double cameraZ, float reach, BlockEntityVisitor visitor) {
		if (!SABLE || sableBroken || !subLevelsByEngine || level == null)
			return;
		sableCall(() -> com.comedymonkey.aetheris.compat.sable.SableStructures.forEachBlockEntity(level, cameraX, cameraY, cameraZ, reach, visitor));
	}

	private static void giveUpSable(Throwable e) {
		if (sableBroken)
			return;
		sableBroken = true;
		LOGGER.warn("Sable's sub-levels could not be read ({}); Sable draws them itself from the next tick on, as before", e.toString(), e);
	}

	/** A section of one of Sable's plots has changed. */
	static void plotSectionChanged(int x, int y, int z) {
		if (SABLE && !sableBroken)
			sableCall(() -> com.comedymonkey.aetheris.compat.sable.SableStructures.sectionChanged(x, y, z));
	}

	/** A chunk of one of Sable's plots has arrived. */
	static void plotChunkLoaded(int chunkX, int chunkZ, int minSection, int maxSection) {
		if (SABLE && !sableBroken)
			sableCall(() -> com.comedymonkey.aetheris.compat.sable.SableStructures.chunkLoaded(chunkX, chunkZ, minSection, maxSection));
	}

	/** The game is rebuilding all its chunks: every structure is meshed again. */
	static void allChanged(ClientLevel level) {
		readGrid(level);
		if (SABLE && !sableBroken)
			sableCall(() -> com.comedymonkey.aetheris.compat.sable.SableStructures.allChanged());
		if (CREATE && !createBroken) {
			try {
				com.comedymonkey.aetheris.compat.create.CreateStructures.allChanged();
			} catch (LinkageError e) {
				createBroken = true;
			}
		}
	}

	/** The client's world was replaced or closed. */
	static void levelChanged(ClientLevel level) {
		readGrid(level);
		if (SABLE && !sableBroken)
			sableCall(() -> com.comedymonkey.aetheris.compat.sable.SableStructures.forget());
		if (CREATE && !createBroken) {
			try {
				com.comedymonkey.aetheris.compat.create.CreateStructures.forget();
			} catch (LinkageError e) {
				createBroken = true;
			}
		}
	}

	private static void sableCall(Runnable call) {
		try {
			call.run();
		} catch (LinkageError | RuntimeException e) {
			giveUpSable(e);
		}
	}
}
