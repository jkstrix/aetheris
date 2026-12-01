package com.comedymonkey.aetheris.integration.far.server;

import java.util.HashMap;
import java.util.Map;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.integration.far.capture.DirtyChunks;
import com.comedymonkey.aetheris.integration.far.capture.SablePlots;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Chunks the server wanted to capture but could not (workers full, light not ready, capture not running yet): offered
 * again on later ticks and flushed before workers stop.
 */
final class ServerCapturePending {
	/** Saved chunks are retried soon; no debounce like the client's building noise. */
	private static final int QUIET_TICKS = 0, LONGEST_TICKS = 200;
	private static final int CHUNKS_A_TICK = 6;

	private final Map<ResourceKey<Level>, DirtyChunks> dirty = new HashMap<>();
	private final LongArrayList again = new LongArrayList();
	private long tick;

	void clear() {
		dirty.clear();
		again.clear();
	}

	void mark(ResourceKey<Level> dimension, long chunk) {
		dirty.computeIfAbsent(dimension, k -> new DirtyChunks(QUIET_TICKS, LONGEST_TICKS)).mark(chunk, tick);
	}

	/** Server thread: retry some pending captures. */
	void tick(FarChunkCapture capture, Captures captures) {
		tick++;
		if (capture == null || dirty.isEmpty())
			return;
		for (var entry : dirty.entrySet()) {
			ResourceKey<Level> dimension = entry.getKey();
			DirtyChunks pending = entry.getValue();
			if (pending.size() == 0)
				continue;
			again.clear();
			pending.drain(tick, CHUNKS_A_TICK, packed -> {
				if (captures.saturated())
					return false;
				ServerLevel level = captures.level(dimension);
				if (level == null)
					return true;
				ChunkAccess chunk = level.getChunkSource().getChunk(ChunkPos.getX(packed), ChunkPos.getZ(packed), ChunkStatus.FULL, false);
				if (chunk == null)
					return true;
				if (!tryCapture(capture, captures, level, chunk, false) && !captures.saturated())
					again.add(packed);
				return true;
			});
			for (int i = 0; i < again.size(); i++)
				pending.mark(again.getLong(i), tick);
		}
		dirty.entrySet().removeIf(e -> e.getValue().size() == 0);
	}

	/** Before capture workers close: offer every pending chunk until nothing more can be queued. */
	void flush(FarChunkCapture capture, Captures captures) {
		if (capture == null)
			return;
		for (int round = 0; round < 10_000 && !dirty.isEmpty(); round++) {
			int before = size();
			for (var entry : dirty.entrySet()) {
				ResourceKey<Level> dimension = entry.getKey();
				DirtyChunks pending = entry.getValue();
				pending.drain(tick, Integer.MAX_VALUE, packed -> {
					if (captures.saturated())
						return false;
					ServerLevel level = captures.level(dimension);
					if (level == null)
						return true;
					ChunkAccess chunk = level.getChunkSource().getChunk(ChunkPos.getX(packed), ChunkPos.getZ(packed), ChunkStatus.FULL, false);
					if (chunk == null)
						return true;
					if (!tryCapture(capture, captures, level, chunk, false) && !captures.saturated())
						mark(dimension, packed);
					return true;
				});
			}
			dirty.entrySet().removeIf(e -> e.getValue().size() == 0);
			if (size() >= before)
				break;
			tick++;
		}
	}

	int size() {
		int total = 0;
		for (DirtyChunks pending : dirty.values())
			total += pending.size();
		return total;
	}

	private static boolean tryCapture(FarChunkCapture capture, Captures captures, ServerLevel level, ChunkAccess chunk, boolean onlyIfMissing) {
		if (SablePlots.isPlot(level, chunk.getPos().x, chunk.getPos().z))
			return true;
		FarTileSink sink = captures.sink(level);
		if (sink == null)
			return false;
		if (onlyIfMissing && captures.kind(level, chunk.getPos().x, chunk.getPos().z) >= FarTile.KIND_GENERATED)
			return true;
		return capture.capture(level, chunk, sink);
	}

	boolean offer(FarChunkCapture capture, Captures captures, ServerLevel level, ChunkAccess chunk, boolean onlyIfMissing) {
		if (!tryCapture(capture, captures, level, chunk, onlyIfMissing)) {
			mark(level.dimension(), chunk.getPos().toLong());
			return false;
		}
		return true;
	}

	/** What {@link FarServer} gives this helper. */
	interface Captures {
		ServerLevel level(ResourceKey<Level> dimension);

		FarTileSink sink(ServerLevel level);

		byte kind(ServerLevel level, int chunkX, int chunkZ);

		boolean saturated();
	}

}