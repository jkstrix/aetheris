package com.comedymonkey.aetheris.integration.far.capture;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileSink;

import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Turns chunks into far terrain tiles on its own threads. The same class serves a client and a server.
 * <p>
 * The thread that owns a chunk calls {@link #capture}, which copies what is needed of the chunk there and then (tens
 * of microseconds) and returns; a worker builds the tile from the copy and hands it on. A chunk's saved data, read
 * from a region file, goes straight to a worker ({@link #captureSaved}).
 * <p>
 * Nothing here grows without limit. At most a fixed number of chunks wait or are being built at once; while that many
 * are, the capture methods refuse (they return false and do nothing), and the caller keeps the chunk on its own list
 * and asks again later. The copies are reused, so a steady stream of chunks makes no garbage of its own beyond the
 * game's copies of the block containers and the tiles themselves.
 */
public final class ChunkCapture implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** -Daetheris.farCaptureLog=true writes a line of {@link Stats} to the log every 512 chunks captured. */
	private static final boolean LOG = Boolean.getBoolean("aetheris.farCaptureLog");

	/** Takes a finished tile, on a worker thread. */
	public interface Taker {
		/**
		 * @param identities what each palette entry stands for, for a side with textures to colour the tile again
		 *                   ({@link TileRecolour}); in the palette's order
		 */
		void take(FarTile tile, long[] identities);

		/** The chunk could not be made into a tile (it is counted and logged); nothing more will come for it. */
		default void failed() {}
	}

	/** What the service has done since it was made. Times are totals in nanoseconds. */
	public record Stats(long chunks, long copyNanos, long buildNanos, long runs, long runsBeforeReducing, long refused, long failed, int waiting) {
		/** Microseconds a chunk on the thread that owns the chunk. */
		public double copyMicros() {
			return chunks == 0 ? 0 : copyNanos / 1000.0 / chunks;
		}

		/** Microseconds a chunk on a worker. */
		public double buildMicros() {
			return chunks == 0 ? 0 : buildNanos / 1000.0 / chunks;
		}

		@Override
		public String toString() {
			return String.format(java.util.Locale.ROOT,
				"far capture: %d chunks, %.1f us copy + %.1f us build a chunk, %.1f runs a chunk (%.1f before reducing), %d refused, %d failed, %d waiting",
				chunks, copyMicros(), buildMicros(), chunks == 0 ? 0 : (double) runs / chunks, chunks == 0 ? 0 : (double) runsBeforeReducing / chunks, refused,
				failed, waiting);
		}
	}

	private final ThreadPoolExecutor workers;
	private final int limit;
	private final AtomicInteger waiting = new AtomicInteger();
	private final ArrayBlockingQueue<ChunkSnapshot> spare;
	private final ThreadLocal<ChunkTiles.Scratch> scratch = ThreadLocal.withInitial(ChunkTiles.Scratch::new);
	private volatile FarMaterials materials;
	/** Where what each palette entry was made from is gathered, for clients to colour tiles again; null for nowhere. */
	private volatile PaletteIdentities identities;
	/** Where what each palette entry was made from is kept by name, to colour stored tiles again later; null for nowhere. */
	private volatile PaletteNames names;
	private final LongAdder chunks = new LongAdder(), copyNanos = new LongAdder(), buildNanos = new LongAdder(), runs = new LongAdder(),
		rawRuns = new LongAdder(), refused = new LongAdder(), failed = new LongAdder();

	/**
	 * @param name      for the threads' names
	 * @param threads   how many worker threads
	 * @param limit     how many chunks may wait or be in work at once before capture refuses
	 * @param materials what blocks are to far terrain
	 */
	public ChunkCapture(String name, int threads, int limit, FarMaterials materials) {
		this.limit = limit;
		this.materials = materials;
		this.spare = new ArrayBlockingQueue<>(limit);
		AtomicInteger number = new AtomicInteger();
		// The queue itself has no bound; the count in waiting is the bound, checked before anything is put in.
		workers = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
			Thread thread = new Thread(task, "Aetheris far " + name + " " + number.incrementAndGet());
			thread.setDaemon(true);
			// below the game's own threads: far terrain can always wait
			thread.setPriority(Thread.NORM_PRIORITY - 2);
			return thread;
		});
		workers.allowCoreThreadTimeOut(true);
	}

	public FarMaterials materials() {
		return materials;
	}

	/** Changes what blocks are to far terrain, for chunks captured from now on: the textures were reloaded. */
	/** Gathers, from every tile built from now on, what its palette entries were made from (review FS1). */
	public void setIdentities(PaletteIdentities identities) {
		this.identities = identities;
	}

	/** Where what palette entries were made from is kept by name, or null for nowhere. */
	public PaletteNames names() {
		return names;
	}

	/** Keeps, from every tile built from now on, what its palette entries were made from by name (PaletteNames). */
	public void setNames(PaletteNames names) {
		this.names = names;
	}

	public void setMaterials(FarMaterials materials) {
		this.materials = materials;
	}

	/** Whether a capture asked for now would be refused. */
	public boolean saturated() {
		return waiting.get() >= limit;
	}

	/** How many chunks wait or are in work. */
	public int waiting() {
		return waiting.get();
	}

	/**
	 * Captures a chunk that is in the world. Must be called on the thread that owns the chunk.
	 *
	 * @param kind FarTile.KIND_*
	 * @return false if nothing was done: too many chunks are waiting, or the chunk's light is not worked out yet
	 */
	public boolean capture(Level level, ChunkAccess chunk, byte kind, FarTileSink sink) {
		return capture(level, chunk, kind, sink, null);
	}

	/** As {@link #capture(Level, ChunkAccess, byte, FarTileSink)}, handing on what the palette stands for as well. */
	public boolean capture(Level level, ChunkAccess chunk, byte kind, Taker taker) {
		return capture(level, chunk, kind, null, taker);
	}

	private boolean capture(Level level, ChunkAccess chunk, byte kind, FarTileSink sink, Taker taker) {
		if (!reserve())
			return false;
		long start = System.nanoTime();
		ChunkSnapshot snapshot = snapshot();
		boolean filled;
		try {
			filled = snapshot.fill(level, chunk, level.getGameTime(), kind);
		} catch (RuntimeException e) {
			release(snapshot);
			throw e;
		}
		if (!filled) {
			release(snapshot);
			return false;
		}
		copyNanos.add(System.nanoTime() - start);
		workers.execute(() -> build(snapshot, sink, taker));
		return true;
	}

	/**
	 * Captures a chunk from its saved data, without the chunk being in the world. May be called from any thread.
	 *
	 * @param saved       the chunk as read from its region file; not changed
	 * @param minSection  the world's lowest section's y, and how many sections it has
	 * @param stamp       the world's game time
	 * @param unusable    run, on a worker, if the saved chunk cannot be used as it is (see {@link ChunkSnapshot#fillSaved})
	 * @return false if nothing was done because too many chunks are waiting
	 */
	public boolean captureSaved(CompoundTag saved, int chunkX, int chunkZ, int minSection, int sectionCount, boolean hasSky, Registry<Biome> biomeRegistry,
		long stamp, byte kind, Taker taker, Runnable unusable) {
		if (!reserve())
			return false;
		workers.execute(() -> {
			ChunkSnapshot snapshot = snapshot();
			boolean filled = false;
			try {
				filled = snapshot.fillSaved(saved, chunkX, chunkZ, minSection, sectionCount, hasSky, biomeRegistry, stamp, kind);
			} catch (RuntimeException e) {
				// saved data that cannot be read is the game's to deal with, like any other chunk it cannot use
				failed(e);
			}
			if (filled) {
				build(snapshot, null, taker);
			} else {
				release(snapshot);
				unusable.run();
			}
		});
		return true;
	}

	private boolean reserve() {
		if (waiting.incrementAndGet() > limit) {
			waiting.decrementAndGet();
			refused.increment();
			return false;
		}
		return true;
	}

	private ChunkSnapshot snapshot() {
		ChunkSnapshot snapshot = spare.poll();
		return snapshot == null ? new ChunkSnapshot() : snapshot;
	}

	private void release(ChunkSnapshot snapshot) {
		snapshot.clear();
		spare.offer(snapshot);
		waiting.decrementAndGet();
	}

	private void build(ChunkSnapshot snapshot, FarTileSink sink, Taker taker) {
		try {
			long start = System.nanoTime();
			FarMaterials materials = this.materials;
			ChunkTiles.Scratch scratch = this.scratch.get();
			FarTile tile = ChunkTiles.build(snapshot, materials, scratch);
			PaletteIdentities gathered = this.identities;
			long[] identities = taker == null && gathered == null ? null : ChunkTiles.identities(scratch, materials, snapshot.biomeRegistry);
			if (gathered != null)
				gathered.record(tile, identities);
			PaletteNames named = this.names;
			if (named != null)
				named.record(tile, scratch.builder.lastPaletteKeys(), materials);
			buildNanos.add(System.nanoTime() - start);
			runs.add(scratch.builder.lastRunCount());
			rawRuns.add(scratch.builder.lastRawRunCount());
			chunks.increment();
			if (LOG && chunks.sum() % 512 == 0)
				LOGGER.info("{}", stats());
			if (taker != null)
				taker.take(tile, identities);
			else
				sink.accept(tile);
		} catch (RuntimeException e) {
			failed(e);
			if (taker != null)
				taker.failed();
		} finally {
			release(snapshot);
		}
	}

	private void failed(RuntimeException e) {
		failed.increment();
		// one chunk that cannot be read must not fill the log
		if (failed.sum() <= 5)
			LOGGER.warn("A chunk could not be captured for far terrain", e);
	}

	public Stats stats() {
		return new Stats(chunks.sum(), copyNanos.sum(), buildNanos.sum(), runs.sum(), rawRuns.sum(), refused.sum(), failed.sum(), waiting.get());
	}

	/** Stops the workers. Chunks still waiting are dropped. */
	@Override
	public void close() {
		workers.shutdownNow();
	}
}
