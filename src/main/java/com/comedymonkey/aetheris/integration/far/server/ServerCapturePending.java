package com.comedymonkey.aetheris.integration.far.server;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

import com.comedymonkey.aetheris.integration.far.capture.DirtyChunks;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * The chunks the server is to capture later, on its own thread: those saved since they were last captured, which wait
 * for a quiet moment, and those it wanted to capture but could not (workers full, light not ready, capture not running
 * yet), which are offered again on the next ticks. All of them are flushed before the workers stop.
 *
 * <h2>The quiet period (review FG5)</h2>
 * The game saves a chunk that has changed about every ten seconds while it goes on changing, and a chunk someone is
 * building in, or with crops or water in it, can change for minutes; capturing it at every save made and stored a tile
 * that the next save replaced. So a saved chunk is captured once it has gone {@link #QUIET_TICKS} without being saved
 * again (longer than the game's own interval, so that a chunk still changing keeps being put off), and at the latest
 * {@link #LONGEST_TICKS} after the first save, as the client's capture does with its {@link DirtyChunks}. A chunk
 * unloaded while it waits is captured there and then, from the chunk the game is letting go of (the game saves it
 * just before), so a change is never lost to the wait.
 * <p>
 * The game is reached through {@link Captures}, so that this runs in tests without one; the chunk the game hands over
 * is only passed along, so its type is a parameter ({@code ChunkAccess} in the game).
 */
final class ServerCapturePending<C> {
	/** A saved chunk waits this long without being saved again before it is captured; the game saves a changing chunk every 10 s. */
	static final int QUIET_TICKS = 600;
	/** The longest a saved chunk that keeps being saved waits. */
	static final int LONGEST_TICKS = 6000;
	/** Captures refused for the moment are offered again at once on the next tick, and given this long at most. */
	private static final int RETRY_LONGEST_TICKS = 200;
	private static final int CHUNKS_A_TICK = 6;
	/**
	 * Waiting chunks looked at in a tick, at least: those found unloaded are let go of at once and not counted against
	 * {@link #CHUNKS_A_TICK}, so a pregeneration's many chunks that were let go of meanwhile clear quickly.
	 */
	private static final int LOOKS_A_TICK = 256;
	/** Unloaded chunks whose capture was refused, kept to be offered again; beyond this the oldest is given up. */
	private static final int UNLOADED_KEPT = 256;

	/** What {@link FarServer} gives this helper: the game. */
	interface Captures<C> {
		/** The chunk as it is now if it is loaded and full, or null. */
		C loaded(ResourceKey<Level> dimension, long chunk);

		/**
		 * Captures a full chunk.
		 *
		 * @param onlyIfMissing only if the store has no tile for it, or only a rough one
		 * @return false if it was refused for the moment (workers full, light not ready, nothing running) and should be
		 *         offered again; true if it was taken or is not to be captured at all
		 */
		boolean capture(ResourceKey<Level> dimension, long chunk, C loaded, boolean onlyIfMissing);

		/** Whether capture would refuse another chunk right now. */
		boolean saturated();
	}

	private record Unloaded<C>(ResourceKey<Level> dimension, long chunk, C loaded) {}

	/** Saved chunks waiting for their quiet period, by dimension. */
	private final Map<ResourceKey<Level>, DirtyChunks> saved = new HashMap<>();
	/** Chunks whose capture was refused, by dimension. */
	private final Map<ResourceKey<Level>, DirtyChunks> refused = new HashMap<>();
	private final ArrayDeque<Unloaded<C>> unloaded = new ArrayDeque<>();
	private final LongArrayList again = new LongArrayList();
	private long tick;
	/**
	 * The chunk whose unloading was heard last, until the next save, load or tick. The game says a chunk is being
	 * unloaded and then saves it (ChunkMap.scheduleUnload: ChunkEvent.Unload, then save), so the save that follows an
	 * unload is of a chunk already gone: waiting for its quiet period would only fill {@link #saved} with chunks that
	 * are no longer there, one for every chunk a pregeneration lets go of.
	 */
	private ResourceKey<Level> justUnloadedDimension;
	private long justUnloaded;

	void clear() {
		saved.clear();
		refused.clear();
		unloaded.clear();
		again.clear();
		justUnloadedDimension = null;
	}

	/** A chunk has been loaded: a save heard after this is not of a chunk that was let go of. */
	void loaded() {
		justUnloadedDimension = null;
	}

	/** A chunk whose capture was refused: offered again on the next ticks. */
	void mark(ResourceKey<Level> dimension, long chunk) {
		refused.computeIfAbsent(dimension, k -> new DirtyChunks(0, RETRY_LONGEST_TICKS)).mark(chunk, tick);
	}

	/** The game has saved a chunk: it is captured once it has been left alone for a while. */
	void saved(ResourceKey<Level> dimension, long chunk) {
		boolean goneAlready = dimension.equals(justUnloadedDimension) && chunk == justUnloaded;
		justUnloadedDimension = null;
		if (goneAlready)
			return;
		saved.computeIfAbsent(dimension, k -> new DirtyChunks(QUIET_TICKS, LONGEST_TICKS)).mark(chunk, tick);
	}

	/** A chunk is being unloaded: if it is waiting here, it is captured now, from the chunk being let go of. */
	void unloaded(Captures<C> captures, ResourceKey<Level> dimension, long chunk, C loaded) {
		justUnloadedDimension = dimension;
		justUnloaded = chunk;
		DirtyChunks waiting = saved.get(dimension), retry = refused.get(dimension);
		boolean wanted = waiting != null && waiting.remove(chunk);
		wanted |= retry != null && retry.remove(chunk);
		if (wanted && !captures.capture(dimension, chunk, loaded, false)) {
			if (unloaded.size() >= UNLOADED_KEPT)
				unloaded.poll();
			unloaded.add(new Unloaded<>(dimension, chunk, loaded));
		}
	}

	/** Server thread, once a tick: captures what is due. */
	void tick(Captures<C> captures) {
		tick++;
		justUnloadedDimension = null;
		retryUnloaded(captures);
		drain(captures, refused, tick, CHUNKS_A_TICK);
		drain(captures, saved, tick, CHUNKS_A_TICK);
	}

	/** Before capture workers close: offers every waiting chunk, quiet or not, until nothing more can be queued. */
	void flush(Captures<C> captures) {
		for (int round = 0; round < 10_000 && size() > 0; round++) {
			int before = size();
			retryUnloaded(captures);
			// far enough ahead that every chunk is due, however recently it was saved
			drain(captures, refused, tick + LONGEST_TICKS, Integer.MAX_VALUE);
			drain(captures, saved, tick + LONGEST_TICKS, Integer.MAX_VALUE);
			if (size() >= before)
				break;
			tick++;
		}
	}

	private void retryUnloaded(Captures<C> captures) {
		for (int n = unloaded.size(); n > 0 && !captures.saturated(); n--) {
			Unloaded<C> chunk = unloaded.poll();
			if (!captures.capture(chunk.dimension, chunk.chunk, chunk.loaded, false))
				unloaded.add(chunk);
		}
	}

	private void drain(Captures<C> captures, Map<ResourceKey<Level>, DirtyChunks> waiting, long at, int most) {
		if (waiting.isEmpty())
			return;
		for (var entry : waiting.entrySet()) {
			ResourceKey<Level> dimension = entry.getKey();
			DirtyChunks chunks = entry.getValue();
			if (chunks.size() == 0)
				continue;
			again.clear();
			int looksAllowed = Math.max(most, LOOKS_A_TICK);
			int[] looks = {0}, offered = {0};
			chunks.drain(at, Integer.MAX_VALUE, packed -> {
				if (looks[0]++ >= looksAllowed)
					return false;
				C loaded = captures.loaded(dimension, packed);
				// unloaded meanwhile without this hearing of it, or the dimension is gone: nothing to capture. Let go of
				// even while capture is saturated, which is when they pile up (a pregeneration keeps the workers full)
				if (loaded == null)
					return true;
				if (offered[0] >= most || captures.saturated())
					return false;
				offered[0]++;
				if (!captures.capture(dimension, packed, loaded, false) && !captures.saturated())
					again.add(packed);
				return true;
			});
			for (int i = 0; i < again.size(); i++)
				mark(dimension, again.getLong(i));
		}
		saved.entrySet().removeIf(e -> e.getValue().size() == 0);
		refused.entrySet().removeIf(e -> e.getValue().size() == 0);
	}

	/** Captures a chunk now; if that is refused, it is offered again on the next ticks. */
	boolean offer(Captures<C> captures, ResourceKey<Level> dimension, long chunk, C loaded, boolean onlyIfMissing) {
		if (!captures.capture(dimension, chunk, loaded, onlyIfMissing)) {
			mark(dimension, chunk);
			return false;
		}
		return true;
	}

	int size() {
		int total = unloaded.size();
		for (DirtyChunks chunks : saved.values())
			total += chunks.size();
		for (DirtyChunks chunks : refused.values())
			total += chunks.size();
		return total;
	}
}
