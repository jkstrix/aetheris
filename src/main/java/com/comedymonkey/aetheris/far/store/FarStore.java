package com.comedymonkey.aetheris.far.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.far.store.RegionFile.Meta;

/**
 * The far terrain of one dimension of one world: takes tiles in, keeps them on disk, makes the coarser levels from
 * them, and hands any tile out. The public methods here are part of the contract
 * (docs/architecture/14-own-far-terrain.md); docs/phases/05-own-far-terrain-storage.md has the measurements.
 *
 * <h2>Where a tile is</h2>
 * A tile taken in goes into the cache at once, marked as not yet written, so that it can be asked for straight away;
 * about a second later a worker encodes it ({@link FarTileCodec}) and writes it to its region file ({@link RegionFile}),
 * after which the cache may let it go. The cache holds decoded tiles up to a budget of bytes; tiles not yet written
 * do not count as droppable, and of the rest those not asked for since they were last looked at go first.
 * {@link #has} looks in the cache and then at one bit per tile that each region file keeps in memory, so it never waits
 * and never reads.
 *
 * <h2>Order</h2>
 * Every tile taken in is given a sequence number, later for later (it is the clock in milliseconds, pushed forward when
 * tiles arrive faster than that), which is stored with it. A coarser tile made from its children carries the latest
 * sequence number among them. So a coarser tile is out of date exactly when one of its children has a later number
 * than it has, which can be told from the files alone: when the store is opened it reads every region file's slots,
 * finds the coarser tiles that are owed, and so recovers what a killed game was in the middle of. It also means only
 * the quarters whose child is newer are reduced again; the others are copied from the tile being replaced. And a
 * coarser tile handed in from outside (a server sending one) is newer than the children the store already had, so they
 * do not overwrite it, while a child that arrives later does replace its quarter.
 *
 * <h2>The coarser levels</h2>
 * Taking a tile marks its parent as owed. Several times a second a pass builds what is owed, level 1 first, each level
 * split among the workers and the next level starting when it is done, because each level is made from the one below
 * ({@link FarReducer}). The higher levels wait longer between passes (a tile of level 5 covers a thousand chunks, and
 * there is no use rebuilding it for each one that arrives), unless someone asks for a tile that is owed: that brings a
 * pass on at once for every level up to the one asked for. A made tile's kind is the least of its parts' kinds and its
 * stamp the latest of their stamps.
 *
 * <h2>Threads</h2>
 * The store has its own workers and does nothing that waits on the thread that calls it: {@link #accept} checks the
 * tile and puts it in the cache, {@link #request} answers at once from the cache or hands the read to a worker.
 * (When the only copy of what a tile would replace is on disk, even the comparison is left to a worker.) Work is in two
 * lines, reads ahead of writing and building, and the latter is cut into small batches so that a read never waits
 * behind much. Nothing on the way to a tile takes a lock shared by the whole store: the cache and the set of regions
 * are read without locking, and a region's lock is held only to look a slot up. Each worker reuses its own buffers.
 * {@link #open} and {@link #close} are the exceptions to not waiting: opening reads the slots of every region file, on
 * the workers, before it returns, so that {@link #has} is right from the first call (a tenth of a second for a
 * thousand files), and closing waits for what has not been written and forces every open file to the disk.
 * {@link #closeInBackground} does that closing on a thread of its own, for a caller that must not wait (the client's
 * thread at a change of dimension); whoever opens the directory next waits for it.
 */
public final class FarStore implements FarTileSource, FarTileSink, AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** How much decoded terrain {@link #open(Path, int)} lets the cache hold. A tile of hilly ground is about 9 KB decoded. */
	public static final long DEFAULT_CACHE_BYTES = 64L << 20;

	private static final long TICK_NANOS = 50_000_000, FLUSH_NANOS = 1_000_000_000, PASS_NANOS = 200_000_000, UNLOAD_NANOS = 10_000_000_000L;
	/** Tiles not yet written are written early when they hold this much. */
	private static final long EARLY_FLUSH_BYTES = 16L << 20;
	/** How many tiles a worker writes, or builds, before it looks whether a read is waiting. */
	private static final int WRITE_BATCH = 32, BUILD_BATCH = 8;
	/** Each worker's batch of records for one region file, reused from batch to batch. */
	private static final ThreadLocal<RegionFile.Batch> BATCH = ThreadLocal.withInitial(RegionFile.Batch::new);
	/** Above this many open region files, those not used for a while are closed. */
	private static final int OPEN_REGIONS = 128;
	/** What a cached tile costs beyond its arrays' contents: its objects, its place in the map and in the queue. */
	private static final int TILE_OVERHEAD_BYTES = 430;

	/** A tile in the cache. */
	private static final class Held {
		final FarTile tile;
		final long seq;
		final int bytes;
		/** Not on disk yet, so not to be dropped. */
		volatile boolean unwritten;
		/** Asked for since the cache last looked at it. */
		volatile boolean used;

		Held(FarTile tile, long seq, boolean unwritten) {
			this.tile = tile;
			this.seq = seq;
			this.unwritten = unwritten;
			bytes = TILE_OVERHEAD_BYTES + (FarTile.COLUMNS + 1) * 4 + tile.runCount() * 8 + tile.materialCount() * 8;
		}

		Meta meta() {
			return new Meta(seq, tile.stamp(), tile.kind());
		}
	}

	/**
	 * The region files, found by level and coordinates without locking and without making an object to look one up
	 * with: a table that is only ever added to, and swapped for a larger one when it fills.
	 */
	private static final class Regions {
		private final Path directory;
		private volatile AtomicReferenceArray<RegionFile> table = new AtomicReferenceArray<>(256);
		private int count;

		Regions(Path directory) {
			this.directory = directory;
		}

		private static int place(int level, int x, int z) {
			int hash = (x * 0x9E3779B1 ^ z * 0x85EBCA6B) + level * 0x27D4EB2F;
			return hash ^ hash >>> 15;
		}

		RegionFile get(int level, int x, int z) {
			AtomicReferenceArray<RegionFile> table = this.table;
			int mask = table.length() - 1;
			for (int at = place(level, x, z) & mask;; at = at + 1 & mask) {
				RegionFile region = table.get(at);
				if (region == null || region.x == x && region.z == z && region.level == level)
					return region;
			}
		}

		RegionFile of(FarTileKey key) {
			return get(key.level(), key.x() >> RegionFile.SHIFT, key.z() >> RegionFile.SHIFT);
		}

		synchronized RegionFile create(int level, int x, int z) {
			RegionFile region = get(level, x, z);
			if (region != null)
				return region;
			if (++count * 2 > table.length()) {
				AtomicReferenceArray<RegionFile> larger = new AtomicReferenceArray<>(table.length() * 2);
				for (int i = 0; i < table.length(); i++)
					if (table.get(i) != null)
						put(larger, table.get(i));
				table = larger;
			}
			region = new RegionFile(directory, level, x, z);
			put(table, region);
			return region;
		}

		private static void put(AtomicReferenceArray<RegionFile> table, RegionFile region) {
			int mask = table.length() - 1, at = place(region.level, region.x, region.z) & mask;
			while (table.get(at) != null)
				at = at + 1 & mask;
			table.set(at, region);
		}

		List<RegionFile> all() {
			AtomicReferenceArray<RegionFile> table = this.table;
			List<RegionFile> all = new ArrayList<>();
			for (int i = 0; i < table.length(); i++)
				if (table.get(i) != null)
					all.add(table.get(i));
			return all;
		}
	}

	/** The stores that are open, by directory, so that one directory is never open twice in one game. Guarded by its own lock. */
	private static final Map<Path, FarStore> OPEN = new HashMap<>();
	/**
	 * The stores being closed on a thread of their own ({@link #closeInBackground}), by directory, and those threads.
	 * Guarded by {@link #OPEN}'s lock, which is waited on, and told when one is done.
	 */
	private static final Map<Path, Thread> CLOSING = new HashMap<>();
	/** Whether the game is told to wait, as it ends, for stores still being closed. Guarded by {@link #OPEN}'s lock. */
	private static boolean closingHooked;

	private final Path directory;
	private final StoreDirectoryLock directoryLock;
	/** How many times this store has been opened and not closed. Guarded by {@link #OPEN}'s lock. */
	private int holders = 1;
	private final long cacheBudget;
	private final Regions regions;
	private final ConcurrentHashMap<FarTileKey, Held> cache = new ConcurrentHashMap<>(4096);
	private final AtomicLong cacheBytes = new AtomicLong(), unwrittenBytes = new AtomicLong();
	/** Every tile put in the cache, oldest first, for choosing what to drop. Holds tiles since replaced too, until it is next gone through. */
	private final ConcurrentLinkedQueue<Held> ages = new ConcurrentLinkedQueue<>();
	private final AtomicInteger agesCount = new AtomicInteger();
	private final AtomicBoolean trimming = new AtomicBoolean();
	private final ConcurrentLinkedQueue<Held> unwritten = new ConcurrentLinkedQueue<>();
	private final AtomicInteger unwrittenCount = new AtomicInteger(), flushers = new AtomicInteger();
	/** Reads under way, so that a tile asked for twice is read once. */
	private final ConcurrentHashMap<FarTileKey, CompletableFuture<FarTile>> loading = new ConcurrentHashMap<>();
	private final List<Consumer<FarTileKey>> listeners = new CopyOnWriteArrayList<>();
	/** For each level from 1, the tiles that have a child newer than they are. */
	private final List<Set<FarTileKey>> owed = new ArrayList<>();
	private final AtomicBoolean passRunning = new AtomicBoolean(), hurrying = new AtomicBoolean();
	/** The highest level someone has asked an owed tile of since the last pass began. */
	private final AtomicInteger hurriedLevel = new AtomicInteger();
	private volatile long passes;

	private final ConcurrentLinkedQueue<Runnable> urgent = new ConcurrentLinkedQueue<>(), background = new ConcurrentLinkedQueue<>();
	/** One permit for each task in the two queues, so that a worker that gets one always finds a task. */
	private final Semaphore wake = new Semaphore(0);
	/** Tasks queued or running. */
	private final AtomicInteger busy = new AtomicInteger();
	private final Thread[] workers;
	private final AtomicLong lastSeq = new AtomicLong(), nextTickNanos = new AtomicLong(System.nanoTime());
	/**
	 * The tiles numbered and not yet in the cache, by key, with their numbers (number, published). A number is given out
	 * and written here under {@link #numbering}, and taken away once its tile can be seen, so that a coarser tile being
	 * built can tell whether a child has a tile on its way with a number below its own (build).
	 */
	private final ConcurrentHashMap<FarTileKey, Long> numbered = new ConcurrentHashMap<>();
	private final Object numbering = new Object();
	/**
	 * Whether this store's dimension has only a void under its land (no sky and no ceiling: the End), so that its coarser
	 * tiles keep their islands (FarReducer's rule over a void). Set by whoever opens the store.
	 */
	private volatile boolean voidBelow;

	/** Says whether this store's dimension has only a void under its land (see voidBelow). */
	public void setVoidBelow(boolean voidBelow) {
		this.voidBelow = voidBelow;
	}

	/** For the tests alone (FarStoreTest's stress): run between a tile's being numbered and its going into the cache. */
	static volatile Runnable numberedPause;
	private volatile long lastFlushNanos = System.nanoTime(), lastPassNanos = System.nanoTime(), lastUnloadNanos = System.nanoTime();
	private final AtomicBoolean closed = new AtomicBoolean();
	private volatile boolean stopping;

	private final LongAdder written = new LongAdder(), read = new LongAdder(), built = new LongAdder(), compacted = new LongAdder();
	/** Tiles taken in that said exactly what the held tile said, so changed nothing but its stamp (review FAR13). */
	private final LongAdder unchanged = new LongAdder();

	private FarStore(Path directory, int threads, long cacheBudget, StoreDirectoryLock directoryLock) {
		this.directory = directory;
		this.directoryLock = directoryLock;
		this.cacheBudget = cacheBudget;
		regions = new Regions(directory);
		for (int level = 0; level <= FarTileKey.MAX_LEVEL; level++)
			owed.add(ConcurrentHashMap.newKeySet());
		workers = new Thread[threads];
		for (int i = 0; i < threads; i++) {
			int worker = i;
			workers[i] = new Thread(() -> work(worker), "Aetheris far store " + (i + 1));
			workers[i].setDaemon(true);
			// a little under the game's own threads: none of this is worth a dropped frame
			workers[i].setPriority(Thread.NORM_PRIORITY - 1);
		}
	}

	/**
	 * @param directory where this dimension's far terrain is kept; made if it is not there
	 * @param threads   how many threads the store may use for its own work
	 */
	public static FarStore open(Path directory, int threads) {
		return open(directory, threads, DEFAULT_CACHE_BYTES);
	}

	/**
	 * Two stores on one directory would each give the other's sectors away, so a directory that is already open in this
	 * game (a singleplayer world, where the client and the server in it may both ask) gives the store that is open, with
	 * the threads and cache it was first opened with; it closes when each opener has closed it. Nothing stops a second
	 * game opening the same directory: whoever chooses the directory must see that it does not happen.
	 *
	 * @param cacheBytes how much decoded terrain to keep in memory, in bytes; tiles waiting to be written are kept
	 *                   whatever this says
	 * @throws UncheckedIOException when the directory cannot be made or listed. What is in it never stops the store
	 *                              opening: files that are damaged or not ours are set aside
	 */
	/**
	 * @return the store, or null if another process already has this directory open for writing
	 */
	public static FarStore open(Path directory, int threads, long cacheBytes) {
		Path place = directory.toAbsolutePath().normalize();
		synchronized (OPEN) {
			// a store of this directory still being closed on its own thread is let finish first: its files are not let go yet
			boolean interrupted = false;
			while (CLOSING.containsKey(place))
				try {
					OPEN.wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			if (interrupted)
				Thread.currentThread().interrupt();
			FarStore open = OPEN.get(place);
			if (open != null) {
				open.holders++;
				return open;
			}
			StoreDirectoryLock lock = StoreDirectoryLock.tryAcquire(place);
			if (lock == null) {
				LOGGER.warn("Far terrain: another game is using {}; this one will not write its cache here", place);
				return null;
			}
			FarStore store;
			try {
				store = start(place, threads, cacheBytes, lock);
			} catch (RuntimeException e) {
				lock.close();
				throw e;
			}
			OPEN.put(place, store);
			return store;
		}
	}

	private static FarStore start(Path directory, int threads, long cacheBytes, StoreDirectoryLock lock) {
		FarStore store = new FarStore(directory, Math.max(1, threads), cacheBytes, lock);
		List<RegionFile> found = new ArrayList<>();
		try {
			Files.createDirectories(directory);
			try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
				for (Path file : files) {
					int[] region = RegionFile.parse(file.getFileName().toString());
					if (region != null)
						found.add(store.regions.create(region[0], region[1], region[2]));
				}
			}
		} catch (IOException e) {
			throw new UncheckedIOException("Could not open the far terrain in " + directory, e);
		}
		for (Thread worker : store.workers)
			worker.start();
		store.findOwed(found);
		return store;
	}

	/**
	 * Reads every region file's slots, which tells {@link #has} what there is, and marks as owed each coarser tile that
	 * is older than a child or is not there at all: what a game that was killed, or closed before its passes were done,
	 * left unmade.
	 */
	private void findOwed(List<RegionFile> found) {
		if (found.isEmpty())
			return;
		Map<RegionFile, long[]> sequences = new ConcurrentHashMap<>();
		CountDownLatch left = new CountDownLatch(found.size());
		boolean letGo = found.size() > OPEN_REGIONS;
		for (RegionFile region : found)
			submit(urgent, () -> {
				try {
					sequences.put(region, region.sequences());
					if (letGo)
						region.close(false);
				} catch (IOException | RuntimeException e) {
					LOGGER.warn("Could not read far terrain file for level {} region {}, {}; its tiles will be made again", region.level, region.x, region.z, e);
				} finally {
					left.countDown();
				}
			});
		try {
			left.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return;
		}
		long latest = 0;
		for (Map.Entry<RegionFile, long[]> entry : sequences.entrySet()) {
			RegionFile region = entry.getKey();
			long[] seqs = entry.getValue();
			for (int i = 0; i < RegionFile.TILES; i++) {
				if (seqs[i] == 0)
					continue;
				latest = Math.max(latest, seqs[i]);
				if (region.level == FarTileKey.MAX_LEVEL)
					continue;
				int x = (region.x << RegionFile.SHIFT) + (i & RegionFile.SIDE - 1) >> 1, z = (region.z << RegionFile.SHIFT) + (i >> RegionFile.SHIFT) >> 1;
				RegionFile above = regions.get(region.level + 1, x >> RegionFile.SHIFT, z >> RegionFile.SHIFT);
				long[] aboveSeqs = above == null ? null : sequences.get(above);
				if (aboveSeqs == null || aboveSeqs[(z & RegionFile.SIDE - 1) << RegionFile.SHIFT | x & RegionFile.SIDE - 1] < seqs[i])
					owed.get(region.level + 1).add(new FarTileKey(region.level + 1, x, z));
			}
		}
		lastSeq.set(latest);
	}

	// ---- the contract

	@Override
	public CompletableFuture<FarTile> request(FarTileKey key) {
		if (closed.get())
			return CompletableFuture.completedFuture(null);
		int level = key.level();
		if (level > 0 && owed.get(level).contains(key))
			hurry(level);
		Held held = cache.get(key);
		if (held != null) {
			if (!held.used)
				held.used = true;
			return CompletableFuture.completedFuture(held.tile);
		}
		if (!onDisk(key)) {
			// it may be owed only in that tiles further down are: whatever is owed below is built now, and this follows if it is due
			for (int below = level - 1; below > 0; below--)
				if (!owed.get(below).isEmpty()) {
					hurry(level);
					break;
				}
			return CompletableFuture.completedFuture(null);
		}
		CompletableFuture<FarTile> answer = loading.get(key);
		if (answer == null) {
			CompletableFuture<FarTile> mine = new CompletableFuture<>();
			answer = loading.putIfAbsent(key, mine);
			if (answer == null) {
				answer = mine;
				submit(urgent, () -> {
					try {
						Held loaded = load(key);
						if (loaded != null)
							loaded.used = true;
						mine.complete(loaded == null ? null : loaded.tile);
					} catch (Throwable e) {
						mine.complete(null);
						throw e;
					} finally {
						loading.remove(key, mine);
					}
				});
			}
		}
		// a copy, so that one asker cancelling does not cancel the others' answer
		return answer.copy();
	}

	@Override
	public AutoCloseable onChanged(Consumer<FarTileKey> listener) {
		listeners.add(listener);
		return () -> listeners.remove(listener);
	}

	/**
	 * Takes a tile of any level, if it {@link FarTile#replaces} what is held. Listeners are told on this thread, unless
	 * what is held is only on disk: then the comparison, and the telling, happen on a worker.
	 *
	 * @throws IllegalArgumentException when the tile is not as the contract says (runs out of order, a material it lacks)
	 */
	@Override
	public void accept(FarTile tile) {
		FarTileCodec.check(tile);
		if (closed.get())
			return;
		if (!offer(tile, false))
			submit(urgent, () -> offer(tile, true));
	}

	/** Whether a tile is held for this key, without loading it: for deciding what still needs to be asked for or made. */
	public boolean has(FarTileKey key) {
		return cache.containsKey(key) || onDisk(key);
	}

	/**
	 * What kind of tile is held for this key (FarTile.KIND_ROUGH and so on), or -1 for none, without loading the tile:
	 * for telling ground that is only roughly known, and still to be made real, from ground that is done. Never reads:
	 * each region keeps its tiles' kinds in memory beside which tiles it has, also once its file has been let go
	 * (review FAR5; the server's frontier asks this of thousands of chunks a tick, on the server's thread).
	 */
	public int kind(FarTileKey key) {
		Held held = cache.get(key);
		if (held != null)
			return held.tile.kind();
		RegionFile region = regions.of(key);
		return region == null ? -1 : region.kind(RegionFile.index(key));
	}

	/**
	 * The tiles held at one level with x and z within these bounds (tile coordinates at that level, both ends included),
	 * in no particular order (review FT3). Reads nothing and loads nothing: the cache, and the bit for each tile that
	 * each region file keeps in memory, as {@link #has} uses. Costs a look at each region file of the level that meets
	 * the bounds, and at each tile in the cache, so it is for occasional questions (a command, a count), not for every
	 * frame.
	 */
	public List<FarTileKey> list(int level, int minX, int minZ, int maxX, int maxZ) {
		List<FarTileKey> keys = new ArrayList<>();
		if (level < 0 || level > FarTileKey.MAX_LEVEL || minX > maxX || minZ > maxZ)
			return keys;
		Set<FarTileKey> seen = new java.util.HashSet<>();
		for (RegionFile region : regions.all()) {
			if (region.level != level)
				continue;
			int fromX = Math.max(minX, region.x << RegionFile.SHIFT), toX = Math.min(maxX, (region.x << RegionFile.SHIFT) + RegionFile.SIDE - 1);
			int fromZ = Math.max(minZ, region.z << RegionFile.SHIFT), toZ = Math.min(maxZ, (region.z << RegionFile.SHIFT) + RegionFile.SIDE - 1);
			for (int z = fromZ; z <= toZ; z++)
				for (int x = fromX; x <= toX; x++)
					if (region.has((z & RegionFile.SIDE - 1) << RegionFile.SHIFT | x & RegionFile.SIDE - 1)) {
						FarTileKey key = new FarTileKey(level, x, z);
						seen.add(key);
						keys.add(key);
					}
		}
		// tiles not yet written, which are in the cache alone
		for (FarTileKey key : cache.keySet())
			if (key.level() == level && key.x() >= minX && key.x() <= maxX && key.z() >= minZ && key.z() <= maxZ && seen.add(key))
				keys.add(key);
		return keys;
	}

	// ---- removing tiles (review FT2)

	/**
	 * Removes, at every level, the tiles that cover any of an area of blocks (both ends included). A coarser tile that
	 * reaches outside the area is removed too and made again from the tiles below it that are left, so that nothing of
	 * the area is kept in it; one wholly inside is gone. Whoever holds tiles from the store is told of each key removed,
	 * as of a change, and asks again (and is answered null). Done on the store's workers; the answer is how many tiles
	 * were removed, over all levels.
	 */
	public CompletableFuture<Integer> remove(int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ) {
		return removing(seq -> {
			int count = 0;
			for (int level = 0; level <= FarTileKey.MAX_LEVEL; level++) {
				int shift = 4 + level;
				List<FarTileKey> keys = list(level, minBlockX >> shift, minBlockZ >> shift, maxBlockX >> shift, maxBlockZ >> shift);
				count += removeKeys(keys, seq);
				if (level > 0)
					for (FarTileKey key : keys)
						if (key.blockX() < minBlockX || key.blockZ() < minBlockZ || key.blockX() + (FarTile.SIZE << level) - 1 > maxBlockX
							|| key.blockZ() + (FarTile.SIZE << level) - 1 > maxBlockZ)
							owed.get(level).add(key);
			}
			return count;
		});
	}

	/** Removes every tile: the dimension's far terrain starts again from nothing. As {@link #remove(int, int, int, int)}. */
	public CompletableFuture<Integer> removeAll() {
		return removing(seq -> {
			int count = 0;
			for (int level = 0; level <= FarTileKey.MAX_LEVEL; level++) {
				count += removeKeys(list(level, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE), seq);
				owed.get(level).clear();
			}
			return count;
		});
	}

	/**
	 * Ages out the ground not seen since a time: removes each chunk's tile (level 0) whose stamp is earlier than this, in
	 * the world's game time, and makes the coarser tiles above them again from what is left. Reads every region file's
	 * slots of level 0, but no tile. As {@link #remove(int, int, int, int)}.
	 */
	public CompletableFuture<Integer> removeOlderThan(long stamp) {
		return removing(seq -> {
			List<FarTileKey> old = new ArrayList<>();
			for (RegionFile region : regions.all()) {
				if (region.level != 0)
					continue;
				long[] stamps;
				try {
					stamps = region.stamps();
				} catch (IOException e) {
					LOGGER.warn("Could not read far terrain file for region {}, {}", region.x, region.z, e);
					continue;
				}
				for (int i = 0; i < RegionFile.TILES; i++)
					if (stamps[i] != Long.MIN_VALUE && stamps[i] < stamp) {
						FarTileKey key = new FarTileKey(0, (region.x << RegionFile.SHIFT) + (i & RegionFile.SIDE - 1), (region.z << RegionFile.SHIFT) + (i >> RegionFile.SHIFT));
						// a newer tile for it, not yet written, is not old
						Held held = cache.get(key);
						if (held == null || held.tile.stamp() < stamp)
							old.add(key);
					}
			}
			for (Map.Entry<FarTileKey, Held> entry : cache.entrySet())
				if (entry.getKey().level() == 0 && entry.getValue().tile.stamp() < stamp && !onDisk(entry.getKey()))
					old.add(entry.getKey());
			int count = removeKeys(old, seq);
			// the tiles above what was removed are made again from what is left below them
			Set<FarTileKey> above = new java.util.HashSet<>();
			for (FarTileKey key : old)
				above.add(key.parent());
			for (int level = 1; level <= FarTileKey.MAX_LEVEL && !above.isEmpty(); level++) {
				count += removeKeys(new ArrayList<>(above), seq);
				owed.get(level).addAll(above);
				Set<FarTileKey> next = new java.util.HashSet<>();
				if (level < FarTileKey.MAX_LEVEL)
					for (FarTileKey key : above)
						next.add(key.parent());
				above = next;
			}
			return count;
		});
	}

	/** What a removal does, given the sequence number it is made at; answers how many tiles it removed. */
	private interface Removal {
		int remove(long seq);
	}

	/**
	 * Runs a removal on a worker, when no pass is building coarser tiles, and keeps passes from starting until it is done:
	 * a pass under way could otherwise make a tile again from children it read before they were removed. It is offered
	 * again behind the pass's own work rather than waited for, so that a store of one worker cannot stop.
	 */
	private CompletableFuture<Integer> removing(Removal removal) {
		CompletableFuture<Integer> done = new CompletableFuture<>();
		if (closed.get()) {
			done.complete(0);
			return done;
		}
		submit(background, new Runnable() {
			@Override
			public void run() {
				if (closed.get()) {
					done.complete(0);
					return;
				}
				if (!passRunning.compareAndSet(false, true)) {
					submit(background, this);
					return;
				}
				try {
					done.complete(removal.remove(nextSeq()));
				} catch (RuntimeException e) {
					done.completeExceptionally(e);
					throw e;
				} finally {
					passRunning.set(false);
				}
				// what is owed now is built at once
				if (anythingOwed())
					hurry(FarTileKey.MAX_LEVEL);
			}
		});
		return done;
	}

	/**
	 * Removes these tiles from the cache and from their region files, unless one has been replaced since by a tile taken
	 * after {@code seq}, and tells the listeners. On a worker, with no pass running.
	 *
	 * @return how many were held
	 */
	private int removeKeys(List<FarTileKey> keys, long seq) {
		if (keys.isEmpty())
			return 0;
		Set<FarTileKey> gone = new java.util.HashSet<>();
		for (FarTileKey key : keys) {
			Held[] dropped = new Held[1];
			cache.computeIfPresent(key, (k, held) -> {
				if (held.seq > seq)
					return held;
				dropped[0] = held;
				return null;
			});
			if (dropped[0] != null) {
				cacheBytes.addAndGet(-dropped[0].bytes);
				gone.add(key);
			}
		}
		// on disk, a region at a time
		List<FarTileKey> sorted = new ArrayList<>(keys);
		sorted.sort(java.util.Comparator.comparingLong(RegionFile::id));
		int[] indexes = new int[RegionFile.TILES];
		for (int i = 0; i < sorted.size();) {
			FarTileKey first = sorted.get(i);
			long id = RegionFile.id(first);
			int count = 0, from = i;
			for (; i < sorted.size() && RegionFile.id(sorted.get(i)) == id; i++)
				if (count < indexes.length)
					indexes[count++] = RegionFile.index(sorted.get(i));
			RegionFile region = regions.of(first);
			if (region == null)
				continue;
			boolean[] had = new boolean[i - from];
			for (int k = from; k < i; k++)
				had[k - from] = region.has(RegionFile.index(sorted.get(k)));
			try {
				if (region.remove(indexes, count, seq) > 0)
					for (int k = from; k < i; k++)
						if (had[k - from] && !region.has(RegionFile.index(sorted.get(k))))
							gone.add(sorted.get(k));
			} catch (IOException e) {
				LOGGER.warn("Could not remove far terrain tiles from level {} region {}, {}", region.level, region.x, region.z, e);
			}
		}
		for (FarTileKey key : gone)
			for (Consumer<FarTileKey> listener : listeners)
				try {
					listener.accept(key);
				} catch (RuntimeException e) {
					LOGGER.error("A far terrain listener failed", e);
				}
		return gone.size();
	}

	/**
	 * Writes out everything not yet written and stops the store's threads. Coarser tiles still owed are not built first:
	 * they are found again when the store is next opened.
	 */
	@Override
	public void close() {
		synchronized (OPEN) {
			if (closed.get() || --holders > 0)
				return;
			// closed inside the lock, so that whoever opens the directory next waits for the files to be let go
			shutDown();
			OPEN.remove(directory);
		}
	}

	/**
	 * As {@link #close}, but the writing out, the forcing of every open file to the disk and the stopping of the threads
	 * are done on a thread of this store's own, and this returns at once (review FAR5: on a client joined to a server the
	 * store was closed on the client's thread at every change of dimension, in the middle of the portal crossing, up to
	 * 128 files forced one by one). Opening the same directory again waits until that is done, and so does the game as it
	 * ends.
	 */
	public void closeInBackground() {
		synchronized (OPEN) {
			if (closed.get() || --holders > 0)
				return;
			closed.set(true);
			OPEN.remove(directory);
			Thread closing = new Thread(() -> {
				try {
					shutDown();
				} finally {
					synchronized (OPEN) {
						CLOSING.remove(directory);
						OPEN.notifyAll();
					}
				}
			}, "Aetheris far store closing");
			// (not a daemon: the game does not end with tiles half written)
			closing.setDaemon(false);
			CLOSING.put(directory, closing);
			if (!closingHooked) {
				closingHooked = true;
				Runtime.getRuntime().addShutdownHook(new Thread(FarStore::awaitClosing, "Aetheris far store closing at exit"));
			}
			closing.start();
		}
	}

	/** Waits for every store being closed on its own thread. */
	static void awaitClosing() {
		for (;;) {
			Thread closing;
			synchronized (OPEN) {
				if (CLOSING.isEmpty())
					return;
				closing = CLOSING.values().iterator().next();
			}
			try {
				closing.join();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	private void shutDown() {
		closed.set(true);
		directoryLock.close();
		scheduleFlush();
		stopping = true;
		wake.release(workers.length);
		boolean interrupted = false;
		for (Thread worker : workers)
			for (;;)
				try {
					worker.join();
					break;
				} catch (InterruptedException e) {
					interrupted = true;
				}
		// whatever the last tasks left
		List<Held> left = new ArrayList<>();
		for (Held held; (held = unwritten.poll()) != null;) {
			left.add(held);
			if (left.size() == WRITE_BATCH) {
				write(left);
				left.clear();
			}
		}
		write(left);
		for (RegionFile region : regions.all())
			region.close(true);
		for (CompletableFuture<FarTile> answer : loading.values())
			answer.complete(null);
		cache.clear();
		ages.clear();
		listeners.clear();
		if (interrupted)
			Thread.currentThread().interrupt();
	}

	// ---- taking tiles in

	/** The comparison and the swap, done inside the cache's own per-key step so that two tiles for one key cannot cross. */
	private final class Offer implements BiFunction<FarTileKey, Held, Held> {
		final FarTile tile;
		final boolean readDisk;
		/** The tile as it went into the cache, or null when it was not taken. */
		Held offered;
		/**
		 * The tile as it went into the cache in place of one that said the same: only its stamp is newer. Nothing is to be
		 * written for it (beyond what was already owed), reduced or announced.
		 */
		Held refreshed;
		boolean needsDisk;

		Offer(FarTile tile, boolean readDisk) {
			this.tile = tile;
			this.readDisk = readDisk;
		}

		@Override
		public Held apply(FarTileKey key, Held held) {
			if (held != null) {
				if (!tile.replaces(held.tile))
					return held;
				if (tile.sameContentAs(held.tile)) {
					// Captured again with nothing changed (review FAR13): the newer stamp is kept, so that an older tile
					// arriving late cannot win, and nothing else happens. Its number stays the old one, so the coarser tiles
					// made from it are not taken to be out of date; it is written only if the tile it replaces was not yet.
					refreshed = new Held(tile, held.seq, held.unwritten);
					refreshed.used = held.used;
					cacheBytes.addAndGet(refreshed.bytes - held.bytes);
					return refreshed;
				}
				cacheBytes.addAndGet(-held.bytes);
			} else if (onDisk(key)) {
				if (!readDisk) {
					needsDisk = true;
					return null;
				}
				Meta stored = diskMeta(key);
				if (stored != null && !(tile.kind() > stored.kind() || tile.kind() == stored.kind() && tile.stamp() >= stored.stamp()))
					return null;
			}
			// numbered here, where tiles for one key go through one at a time: of two tiles for a key, the one that stays has the later number
			offered = new Held(tile, number(key), true);
			// (for the tests alone: a pause between a tile's numbering and its being seen, where the race was)
			Runnable pause = numberedPause;
			if (pause != null)
				pause.run();
			cacheBytes.addAndGet(offered.bytes);
			return offered;
		}
	}

	/** @return false when the tile it would replace is only on disk and {@code readDisk} was not given */
	private boolean offer(FarTile tile, boolean readDisk) {
		Offer offer = new Offer(tile, readDisk);
		cache.compute(tile.key(), offer);
		if (offer.offered != null)
			published(tile.key(), offer.offered.seq);
		if (offer.needsDisk)
			return false;
		if (offer.offered != null)
			took(offer.offered);
		else if (offer.refreshed != null)
			refreshed(offer.refreshed);
		return true;
	}

	/**
	 * A tile has just gone into the cache in place of one with the same content. It joins the cache's ages in place of
	 * that one, and the queue to be written if that one was in it (the queued entry is passed over, being replaced).
	 */
	private void refreshed(Held held) {
		unchanged.increment();
		ages.add(held);
		agesCount.incrementAndGet();
		if (held.unwritten) {
			unwrittenBytes.addAndGet(held.bytes);
			unwritten.add(held);
			unwrittenCount.incrementAndGet();
		}
	}

	/**
	 * A coarser tile made again the same as the one it replaces has just gone into the cache with its new number: it joins
	 * the cache's ages and the queue to be written, and nothing else happens (not counted among the unchanged tiles taken in).
	 */
	private void renumbered(Held held) {
		ages.add(held);
		agesCount.incrementAndGet();
		unwrittenBytes.addAndGet(held.bytes);
		unwritten.add(held);
		unwrittenCount.incrementAndGet();
	}

	/** A tile has just gone into the cache, taken in or made. */
	private void took(Held held) {
		FarTileKey key = held.tile.key();
		ages.add(held);
		agesCount.incrementAndGet();
		unwrittenBytes.addAndGet(held.bytes);
		unwritten.add(held);
		unwrittenCount.incrementAndGet();
		if (key.level() < FarTileKey.MAX_LEVEL)
			owed.get(key.level() + 1).add(key.parent());
		for (Consumer<FarTileKey> listener : listeners)
			try {
				listener.accept(key);
			} catch (RuntimeException e) {
				LOGGER.error("A far terrain listener failed", e);
			}
	}

	/** How many tiles taken in since the store opened said exactly what the held tile said, and so changed nothing. */
	public long unchangedTiles() {
		return unchanged.sum();
	}

	private long nextSeq() {
		long now = System.currentTimeMillis();
		return lastSeq.updateAndGet(last -> Math.max(last + 1, now));
	}

	/** A number for a tile about to go into the cache, written down as on its way until {@link #published}. */
	private long number(FarTileKey key) {
		synchronized (numbering) {
			long seq = nextSeq();
			numbered.put(key, seq);
			return seq;
		}
	}

	/** The tile numbered {@code seq} for this key can now be seen in the cache (or was not taken). */
	private void published(FarTileKey key, long seq) {
		numbered.remove(key, seq);
	}

	/**
	 * Whether a child may have a tile newer than the one a coarser tile numbered {@code below} was made from (its number
	 * {@code used}, or Long.MIN_VALUE for none): one on its way into the cache, or one that came in while it was being
	 * built, with a number below the coarser tile's. A tile numbered above it is newer than the coarser tile, and is taken
	 * in when the coarser tile is next built (it is owed then, as every tile taken in owes its parent). On a worker only.
	 */
	private boolean childMoved(FarTileKey child, long used, long below) {
		Long coming;
		// (read under the numbering's lock: a tile numbered before {@code below} is written down by now, one numbered after
		// is above it)
		synchronized (numbering) {
			coming = numbered.get(child);
		}
		if (coming != null && coming < below)
			return true;
		Meta now = meta(child);
		long seq = now == null ? Long.MIN_VALUE : now.seq();
		return seq != used && seq < below;
	}

	// ---- reading and writing

	private boolean onDisk(FarTileKey key) {
		RegionFile region = regions.of(key);
		return region != null && region.has(RegionFile.index(key));
	}

	private Meta diskMeta(FarTileKey key) {
		RegionFile region = regions.of(key);
		try {
			return region == null ? null : region.meta(RegionFile.index(key));
		} catch (IOException e) {
			LOGGER.warn("Could not read far terrain file for {}", key, e);
			return null;
		}
	}

	/** What is known of a tile without reading it, from the cache or its region's slots. On a worker only. */
	private Meta meta(FarTileKey key) {
		Held held = cache.get(key);
		return held != null ? held.meta() : diskMeta(key);
	}

	/** The tile from the cache, or read from disk into it. On a worker only. */
	private Held load(FarTileKey key) {
		Held held = cache.get(key);
		if (held != null)
			return held;
		RegionFile region = regions.of(key);
		if (region == null)
			return null;
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		FarTile tile;
		long[] seq = new long[1];
		try {
			tile = region.read(key, seq, scratch);
		} catch (IOException e) {
			LOGGER.warn("Could not read far terrain tile {}", key, e);
			return null;
		}
		if (tile == null)
			return null;
		read.increment();
		Held loaded = new Held(tile, seq[0], false);
		held = cache.putIfAbsent(key, loaded);
		if (held != null)
			return held;
		cacheBytes.addAndGet(loaded.bytes);
		ages.add(loaded);
		agesCount.incrementAndGet();
		trim();
		return loaded;
	}

	/**
	 * Writes tiles taken from the queue (review FAR6). Each is encoded, and they are grouped by region, so that each
	 * region's are written in one go: one claim of sectors and one write of records under the region's lock, then one
	 * write of slots, where a tile at a time was three hand-overs of the lock and two writes. Tiles replaced since they
	 * were queued are passed over: what replaced them is in the queue behind them.
	 */
	private void write(List<Held> tiles) {
		if (tiles.size() > 1)
			tiles.sort(java.util.Comparator.comparingLong(held -> RegionFile.id(held.tile.key())));
		FarTileCodec.Scratch scratch = FarTileCodec.Scratch.get();
		RegionFile.Batch batch = BATCH.get();
		List<Held> group = new ArrayList<>();
		for (int i = 0; i < tiles.size();) {
			FarTileKey first = tiles.get(i).tile.key();
			long region = RegionFile.id(first);
			batch.clear();
			group.clear();
			for (; i < tiles.size() && RegionFile.id(tiles.get(i).tile.key()) == region; i++) {
				Held held = tiles.get(i);
				FarTile tile = held.tile;
				unwrittenBytes.addAndGet(-held.bytes);
				if (cache.get(tile.key()) != held)
					continue;
				try {
					int length = FarTileCodec.encode(tile, scratch, FarTileCodec.DEFLATE_LEVEL);
					batch.add(tile.key(), scratch.packed, length, held.seq, tile.stamp(), tile.kind(), scratch.crc);
					group.add(held);
				} catch (RuntimeException e) {
					LOGGER.warn("Could not write far terrain tile {}", tile.key(), e);
					held.unwritten = false;
				}
			}
			if (group.isEmpty())
				continue;
			try {
				RegionFile file = regions.get(first.level(), first.x() >> RegionFile.SHIFT, first.z() >> RegionFile.SHIFT);
				// looked up without the table's lock first: it is there for every tile but a region's first
				if (file == null)
					file = regions.create(first.level(), first.x() >> RegionFile.SHIFT, first.z() >> RegionFile.SHIFT);
				// a tile removed or replaced while its record was written is not pointed at after it (review FT2)
				List<Held> heldNow = group;
				batch.current = at -> cache.get(heldNow.get(at).tile.key()) == heldNow.get(at);
				file.write(batch);
				written.add(group.size());
			} catch (IOException | RuntimeException e) {
				// kept in the cache for as long as there is room, and lost after that: there is nowhere else to put them
				LOGGER.warn("Could not write {} far terrain tiles of level {} region {}, {}", group.size(), first.level(), first.x() >> RegionFile.SHIFT,
					first.z() >> RegionFile.SHIFT, e);
			}
			for (Held held : group)
				held.unwritten = false;
		}
	}

	private void scheduleFlush() {
		lastFlushNanos = System.nanoTime();
		int wanted = Math.min(workers.length, (unwrittenCount.get() + WRITE_BATCH - 1) / WRITE_BATCH);
		while (flushers.get() < wanted) {
			flushers.incrementAndGet();
			submit(background, this::flushSome);
		}
	}

	private void flushSome() {
		List<Held> tiles = new ArrayList<>(WRITE_BATCH);
		for (int i = 0; i < WRITE_BATCH; i++) {
			Held held = unwritten.poll();
			if (held == null)
				break;
			unwrittenCount.decrementAndGet();
			tiles.add(held);
		}
		write(tiles);
		// back to the end of the line rather than straight on, so that reads get in between
		if (unwritten.isEmpty())
			flushers.decrementAndGet();
		else
			submit(background, this::flushSome);
	}

	/** Drops tiles from the cache until it is within its budget, and clears out of {@link #ages} the tiles since replaced. */
	private void trim() {
		int count = agesCount.get();
		boolean cluttered = count > cache.size() * 2 + 1024;
		if (cacheBytes.get() <= cacheBudget && !cluttered || !trimming.compareAndSet(false, true))
			return;
		try {
			// twice round at most: the first time round a tile that has been used is only marked as not used since
			for (int left = cluttered ? count : count * 2; left > 0 && (cluttered || cacheBytes.get() > cacheBudget); left--) {
				Held held = ages.poll();
				if (held == null)
					break;
				agesCount.decrementAndGet();
				FarTileKey key = held.tile.key();
				if (cache.get(key) != held)
					continue;
				if (cacheBytes.get() > cacheBudget && !held.unwritten && !held.used && cache.remove(key, held)) {
					cacheBytes.addAndGet(-held.bytes);
					continue;
				}
				if (cacheBytes.get() > cacheBudget)
					held.used = false;
				ages.add(held);
				agesCount.incrementAndGet();
			}
		} finally {
			trimming.set(false);
		}
	}

	// ---- the coarser levels

	/** Brings a pass on now, for every level up to this one. */
	private void hurry(int level) {
		hurriedLevel.accumulateAndGet(level, Math::max);
		if (hurrying.compareAndSet(false, true))
			submit(urgent, () -> {
				hurrying.set(false);
				startPass();
			});
	}

	private boolean anythingOwed() {
		for (int level = 1; level <= FarTileKey.MAX_LEVEL; level++)
			if (!owed.get(level).isEmpty())
				return true;
		return false;
	}

	private void startPass() {
		if (closed.get() || !passRunning.compareAndSet(false, true))
			return;
		lastPassNanos = System.nanoTime();
		long pass = ++passes;
		stage(1, hurriedLevel.getAndSet(0), pass);
	}

	/** Builds what is owed at the first level from this one that is due, and goes on to the next level when that is done. */
	private void stage(int level, int hurried, long pass) {
		for (; level <= FarTileKey.MAX_LEVEL && !closed.get(); level++) {
			// level 1 every pass, level 2 every other, and so on up to every sixteenth; a level asked for does not wait
			if (level > hurried && pass % (1 << Math.min(level - 1, 4)) != 0)
				continue;
			Set<FarTileKey> set = owed.get(level);
			List<FarTileKey> keys = new ArrayList<>();
			for (FarTileKey key : set)
				if (set.remove(key))
					keys.add(key);
			if (keys.isEmpty())
				continue;
			AtomicInteger left = new AtomicInteger((keys.size() + BUILD_BATCH - 1) / BUILD_BATCH);
			int next = level + 1;
			for (int from = 0; from < keys.size(); from += BUILD_BATCH) {
				List<FarTileKey> batch = keys.subList(from, Math.min(from + BUILD_BATCH, keys.size()));
				submit(background, () -> {
					try {
						for (FarTileKey key : batch)
							build(key);
					} finally {
						if (left.decrementAndGet() == 0)
							stage(next, hurried, pass);
					}
				});
			}
			return;
		}
		passRunning.set(false);
		if (hurriedLevel.get() > 0)
			startPass();
	}

	/**
	 * Makes a coarser tile from its children, or brings it up to date with those of them that are newer than it.
	 * <p>
	 * A coarser tile is numbered as it is made, after its children were read, and holds every child's tile numbered below
	 * it: so a child whose number is not above the coarser tile's is already in it, and is not read again. A child's tile
	 * is numbered before it can be seen, and another child's tile numbered after it can be seen first; a coarser tile made
	 * in between, numbered after both, held the second and not the first, and was taken to hold both: the first was never
	 * read into it (FarStoreTest's many threads, about one run in ten; 2026-12-04). So before it is put in the cache, every
	 * child is looked at again (childMoved), and if one has a tile numbered below the coarser tile's that it was not made
	 * from, it is made again.
	 */
	private void build(FarTileKey key) {
		if (closed.get()) {
			// not built, so still owed; the next opening finds it
			return;
		}
		try {
			// (made afresh from every child there is, once the tile held cannot be read)
			boolean afresh = false;
			for (int attempt = 0; attempt < BUILD_ATTEMPTS; attempt++) {
				if (attempt > 0)
					Thread.yield();
				Meta held = afresh ? null : meta(key);
				long heldSeq = held == null ? Long.MIN_VALUE : held.seq();
				FarTile[] children = new FarTile[4];
				long[] used = new long[4];
				long stamp = Long.MIN_VALUE;
				int kind = Byte.MAX_VALUE, childless = 0;
				boolean newer = false, keeps = false;
				for (int which = 0; which < 4; which++) {
					FarTileKey childKey = key.child(which);
					Meta child = meta(childKey);
					if (child != null && child.seq() > heldSeq) {
						Held loaded = load(childKey);
						child = loaded == null ? null : loaded.meta();
						if (loaded != null) {
							children[which] = loaded.tile;
							newer = true;
						}
					} else if (child != null)
						// already in the tile being replaced
						keeps = true;
					used[which] = child == null ? Long.MIN_VALUE : child.seq();
					if (child == null) {
						childless |= 1 << which;
						continue;
					}
					stamp = Math.max(stamp, child.stamp());
					kind = Math.min(kind, child.kind());
				}
				if (!newer)
					return;
				FarTile previous = null;
				if (held != null && (keeps || childless != 0)) {
					Held old = load(key);
					if (old == null) {
						// it cannot be read, so it is made afresh from every child there is
						afresh = true;
						continue;
					}
					previous = old.tile;
					// a quarter with no child that the old tile has something in was handed in from outside, and still counts
					for (int which = 0; which < 4; which++)
						if ((childless & 1 << which) != 0 && !quarterEmpty(previous, which)) {
							stamp = Math.max(stamp, previous.stamp());
							kind = Math.min(kind, previous.kind());
						}
				}
				FarTile tile = FarReducer.reduce(key, children, previous, stamp, (byte) kind, voidBelow);
				long seq = number(key);
				try {
					// a child with a tile numbered below this one that it was not made from: made again
					boolean moved = false;
					for (int which = 0; which < 4 && !moved; which++)
						moved = childMoved(key.child(which), used[which], seq);
					if (moved)
						continue;
					// the same as the tile it replaces (made again from children that changed nothing here, or after a reopening):
					// it goes in with its newer stamp and number, and nothing is announced or counted; it is written with its new
					// number, and owes its own parent, so that the numbers above catch up and a reopening finds nothing owed
					FarTile before = previous != null ? previous : held == null ? null : heldTile(key);
					boolean same = before != null && tile.sameContentAs(before);
					Held made = new Held(tile, seq, true);
					Held now = cache.compute(key, (k, cached) -> {
						// something newer was handed in while this was being built
						if (cached != null && cached.seq >= made.seq)
							return cached;
						cacheBytes.addAndGet(made.bytes - (cached == null ? 0 : cached.bytes));
						return made;
					});
					if (now == made) {
						if (same) {
							renumbered(made);
							if (key.level() < FarTileKey.MAX_LEVEL)
								owed.get(key.level() + 1).add(key.parent());
						} else {
							built.increment();
							took(made);
						}
					}
					return;
				} finally {
					published(key, seq);
				}
			}
			// children still changing after every attempt: whichever came in last owes this tile again, and it is built then
		} catch (RuntimeException e) {
			LOGGER.error("Could not build far terrain tile {}", key, e);
		}
	}

	/** The tile held for a key, from the cache or the disk, or null if it cannot be read. On a worker only. */
	private FarTile heldTile(FarTileKey key) {
		Held held = load(key);
		return held == null ? null : held.tile;
	}

	/** How many times a coarser tile is made again while its children change under it, before it is left to be owed again. */
	private static final int BUILD_ATTEMPTS = 16;

	private static boolean quarterEmpty(FarTile tile, int which) {
		int half = FarTile.SIZE / 2, x0 = (which & 1) * half, z0 = (which >> 1) * half;
		for (int z = z0; z < z0 + half; z++)
			if (tile.start(x0, z) != tile.end(x0 + half - 1, z))
				return false;
		return true;
	}

	// ---- the workers

	private void submit(ConcurrentLinkedQueue<Runnable> queue, Runnable task) {
		busy.incrementAndGet();
		queue.add(task);
		wake.release();
	}

	private void work(int worker) {
		// with nothing to do, one worker wakes for the housekeeping and the rest sleep on; any of them does it after a task
		long patience = worker == 0 ? TICK_NANOS : 20 * TICK_NANOS;
		for (;;) {
			boolean woken;
			try {
				woken = wake.tryAcquire(patience, TimeUnit.NANOSECONDS);
			} catch (InterruptedException e) {
				// nothing interrupts these threads on purpose; carry on
				woken = false;
			}
			if (woken) {
				Runnable task = urgent.poll();
				if (task == null)
					task = background.poll();
				if (task == null) {
					// a permit with no task is the one close() gives each worker
					if (stopping)
						return;
				} else
					try {
						task.run();
					} catch (Throwable e) {
						LOGGER.error("A far terrain task failed", e);
					} finally {
						busy.decrementAndGet();
					}
			}
			long now = System.nanoTime(), due = nextTickNanos.get();
			if (now - due >= 0 && nextTickNanos.compareAndSet(due, now + TICK_NANOS))
				try {
					tick(now);
				} catch (RuntimeException e) {
					LOGGER.error("Far terrain housekeeping failed", e);
				}
		}
	}

	/** The store's housekeeping, on whichever worker notices it is due: only ever queues work or does very little. */
	private void tick(long now) {
		if (closed.get())
			return;
		if (unwrittenCount.get() > 0 && (now - lastFlushNanos >= FLUSH_NANOS || unwrittenBytes.get() > EARLY_FLUSH_BYTES))
			scheduleFlush();
		if (now - lastPassNanos >= PASS_NANOS && anythingOwed())
			startPass();
		trim();
		if (now - lastUnloadNanos >= UNLOAD_NANOS) {
			lastUnloadNanos = now;
			List<RegionFile> open = new ArrayList<>();
			for (RegionFile region : regions.all())
				if (region.loaded())
					open.add(region);
			if (open.size() > OPEN_REGIONS)
				for (RegionFile region : open)
					region.unloadIfIdle(now - UNLOAD_NANOS);
			// a file idle for a while with much of it in holes is written again without them, on a worker (review FT1)
			for (RegionFile region : open)
				if (region.wasteful())
					submit(background, () -> {
						if (region.compactIfIdle(now - UNLOAD_NANOS))
							compacted.increment();
					});
		}
	}

	// ---- for tests and measurements

	/** Lets go of every region file that is open, as the housekeeping does with those idle when there are many. */
	void letRegionsGo() {
		for (RegionFile region : regions.all())
			region.close(false);
	}

	/** How many region files are open. */
	int regionsLoaded() {
		int loaded = 0;
		for (RegionFile region : regions.all())
			loaded += region.loaded() ? 1 : 0;
		return loaded;
	}

	/** Waits until every coarser tile owed has been built and everything has been written, and brings the cache within its budget. */
	void settle() {
		for (;;) {
			boolean owes = anythingOwed();
			if (owes)
				hurry(FarTileKey.MAX_LEVEL);
			else if (unwrittenCount.get() > 0)
				scheduleFlush();
			else if (busy.get() == 0 && !passRunning.get() && !anythingOwed() && unwrittenCount.get() == 0) {
				trim();
				return;
			}
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	long cacheBytes() {
		return cacheBytes.get();
	}

	int cachedTiles() {
		return cache.size();
	}

	long tilesWritten() {
		return written.sum();
	}

	long tilesRead() {
		return read.sum();
	}

	long tilesBuilt() {
		return built.sum();
	}

	/** How many times a region file has been compacted. */
	long regionsCompacted() {
		return compacted.sum();
	}

	/** Compacts every open region file with enough holes that nothing is using, as the housekeeping does with those idle a while. */
	void compactRegions() {
		for (RegionFile region : regions.all())
			if (region.compactIfIdle(System.nanoTime()))
				compacted.increment();
	}
}
