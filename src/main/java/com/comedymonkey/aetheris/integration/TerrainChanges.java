package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.TerrainStreamer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.neoforge.event.level.ChunkEvent;

/**
 * The game's word that chunks and sections came, went or changed, passed on to the engine's terrain streamer, or to
 * MovingStructureFeed for the sections of Sable's plots. Taken out of AetherisClient (review TD12), which registers the
 * two chunk listeners; the mixins call the rest. Render thread only, except where a method says otherwise.
 */
public final class TerrainChanges {
	/** The world Sable's plot grid was last read for (MovingStructureFeed.readGrid). */
	private static ClientLevel gridLevel;

	private TerrainChanges() {}

	/** Sable's plot grid, read once for each world: nothing when it was last read for this one. */
	static void readGridFor(ClientLevel level) {
		if (level != gridLevel) {
			gridLevel = level;
			MovingStructureFeed.readGrid(level);
		}
	}

	/**
	 * The world was replaced or closed (review INT-10): the world the grid was read for is let go of. It is compared with
	 * the game's world by identity, which a new world fails as nothing does, so forgetting it changes no answer.
	 */
	static void levelChanged() {
		gridLevel = null;
	}

	/** The engine's terrain streamer, or null while the engine is off. */
	private static TerrainStreamer terrain() {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		return engine == null ? null : engine.terrain();
	}

	static void chunkLoaded(ChunkEvent.Load event) {
		TerrainStreamer terrain = terrain();
		if (terrain == null || !event.getLevel().isClientSide())
			return;
		ChunkPos pos = event.getChunk().getPos();
		// (chunks come while the world is still loading, before it is first drawn: the grid is read for it here too)
		if (event.getLevel() instanceof ClientLevel arrived)
			readGridFor(arrived);
		// one of Sable's plot chunks is not terrain: it is a moving structure's (MovingStructureFeed)
		if (MovingStructureFeed.isPlot(pos.x, pos.z))
			MovingStructureFeed.plotChunkLoaded(pos.x, pos.z, event.getChunk().getMinSection(), event.getChunk().getMaxSection());
		else
			announce(terrain, pos.x, pos.z, event.getChunk().getMinSection(), event.getChunk().getMaxSection());
	}

	static void chunkUnloaded(ChunkEvent.Unload event) {
		TerrainStreamer terrain = terrain();
		if (terrain == null || !event.getLevel().isClientSide())
			return;
		ChunkPos pos = event.getChunk().getPos();
		if (MovingStructureFeed.isPlot(pos.x, pos.z))
			return;
		for (int y = event.getChunk().getMinSection(); y < event.getChunk().getMaxSection(); y++)
			terrain.remove(SectionKey.pack(pos.x, y, pos.z));
	}

	private static void announce(TerrainStreamer terrain, int chunkX, int chunkZ, int minSection, int maxSection) {
		for (int y = minSection; y < maxSection; y++)
			terrain.markDirty(SectionKey.pack(chunkX, y, chunkZ));
	}

	/**
	 * From the mixin: the game marks a section to be built again, before its own record of sections hears of it (Sable
	 * takes those of its plots there and tells no one else). Only plot sections are taken here; the rest come through
	 * {@link #sectionChanged}.
	 */
	public static void sectionDirtied(int sectionX, int sectionY, int sectionZ) {
		if (MovingStructureFeed.isPlot(sectionX, sectionZ))
			MovingStructureFeed.plotSectionChanged(sectionX, sectionY, sectionZ);
	}

	/** From the mixin: a section's blocks or light changed. */
	public static void sectionChanged(int sectionX, int sectionY, int sectionZ) {
		com.comedymonkey.aetheris.integration.far.capture.client.ClientFarCapture.sectionChanged(sectionX, sectionY, sectionZ);
		// (the Nether's heat volume finds it again, while it is drawn: NetherHeatScan)
		NetherHeatScan.sectionChanged(sectionX, sectionY, sectionZ);
		if (MovingStructureFeed.isPlot(sectionX, sectionZ)) {
			MovingStructureFeed.plotSectionChanged(sectionX, sectionY, sectionZ);
			return;
		}
		TerrainStreamer terrain = terrain();
		if (terrain != null)
			terrain.markDirtyIfKnown(SectionKey.pack(sectionX, sectionY, sectionZ));
	}

	/**
	 * From the mixin: the game is rebuilding all its chunks (settings or resources changed, or the engine has just
	 * switched on). Every chunk loaded around the camera is announced again, which also catches chunks that loaded
	 * before the engine was on.
	 */
	public static void allChanged() {
		TerrainStreamer terrain = terrain();
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		// (before the game builds its chunks again: which of them are Sable's plots is known by then)
		MovingStructureFeed.allChanged(level);
		if (terrain == null || level == null)
			return;
		terrain.markAllDirty();
		ChunkPos centre = new ChunkPos(mc.gameRenderer.getMainCamera().getBlockPosition());
		// the server may keep a couple of chunks more than the client's own render distance
		int radius = mc.options.getEffectiveRenderDistance() + 3;
		for (int z = centre.z - radius; z <= centre.z + radius; z++)
			for (int x = centre.x - radius; x <= centre.x + radius; x++)
				if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null)
					announce(terrain, x, z, level.getMinSection(), level.getMaxSection());
	}
}
