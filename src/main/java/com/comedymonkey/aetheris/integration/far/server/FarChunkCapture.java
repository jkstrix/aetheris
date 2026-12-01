package com.comedymonkey.aetheris.integration.far.server;

import com.comedymonkey.aetheris.far.FarTileSink;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * What the server component needs of capture (chunk to level-0 tile, in {@code integration/far/capture}): an adapter
 * from it to this interface is given to {@link FarServer#chunkCapture}.
 * <p>
 * Called on the server's thread, from inside the game's own chunk saving and loading, for full chunks only. It must
 * not stall that thread: read what it needs of the chunk there and build the tile elsewhere, or be quick. It is also
 * the place to turn away chunks that are not terrain (another mod's storage chunks far out in the world).
 */
public interface FarChunkCapture {
	/**
	 * Makes the chunk's level-0 tile and hands it to the sink, now or shortly.
	 *
	 * @return false if nothing was queued (workers full, light not ready, or capture not running)
	 */
	boolean capture(ServerLevel level, ChunkAccess chunk, FarTileSink sink);
}
