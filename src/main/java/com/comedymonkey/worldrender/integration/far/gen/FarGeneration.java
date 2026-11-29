package com.comedymonkey.worldrender.integration.far.gen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.integration.far.capture.ChunkCapture;
import com.comedymonkey.worldrender.integration.far.capture.SablePlots;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Makes far terrain for chunks no player is near, on a server (a dedicated one, or the one inside a singleplayer
 * game). Asked for chunks with {@link #request}; makes each one's level-0 tile by the cheapest way that gives the
 * truth, and hands it to the {@link Output}.
 *
 * <h2>The ways, in the order tried</h2>
 * <ol>
 * <li><b>The chunk is loaded.</b> It is captured as it stands. Costs the server thread one copy.</li>
 * <li><b>The chunk is saved.</b> Its saved data is read from its region file through the game's own chunk storage,
 * which answers on the game's file thread, and a worker builds the tile from the data. The chunk is not loaded into
 * the world: no world generation runs, no entities load, no mod's chunk events fire, and the server thread does
 * nothing but ask. Only chunks saved by this version of the game with their light worked out are taken this way.</li>
 * <li><b>The chunk does not exist, or its saved data cannot be used as it is.</b> The game is asked for it: a chunk
 * ticket holds it at the status at which its light is done, the game's own chunk system generates it (or converts an
 * old one) on its own threads with every mod's world generation in place, it is captured, and the ticket is let go.
 * The chunk is not taken on to a full, ticking chunk, so no entities load and no chunk-load event fires. It is real,
 * though: the game saves it, and the world on disk grows.</li>
 * </ol>
 * Nothing here runs world generation itself or reads the world from another thread.
 *
 * <h2>Holding twenty ticks a second</h2>
 * The server thread's own share is {@link #afterTick}, which stops when it has used its time for the tick
 * ({@link Settings#tickNanos}). How many chunks the game may be generating for far terrain at once is set by a
 * {@link TickGovernor} from the length of the server's ticks: it rises while ticks are short and falls, to nothing
 * if need be, when they are long. Reads of saved chunks are limited in number, not by ticks: they cost the server
 * thread nothing.
 * <p>
 * Every list here has a limit. Requests beyond the queue's capacity are refused; the requester asks again later.
 *
 * <h2>Threads</h2>
 * {@link #request}, {@link #pending}, {@link #progress} and {@link #setPaused} may be called from any thread. {@link #beforeTick},
 * {@link #afterTick} and {@link #close} are for the server thread.
 */
public final class FarGeneration implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");
	/** -Dworldrender.farGenLog=true writes {@link #progress} and the capture's costs to the log every ten seconds. */
	private static final boolean LOG = Boolean.getBoolean("worldrender.farGenLog");

	/** Holds a chunk while far terrain waits for the game to generate it. No time limit: always let go by hand. */
	private static final TicketType<ChunkPos> TICKET = TicketType.create("worldrender_far", Comparator.comparingLong(ChunkPos::toLong));
	/**
	 * A ticket is added as a distance below a full chunk's level. The status wanted is short of full, so the distance
	 * is less than nothing: the same sum the game does for its own tickets, giving the level of a chunk with its light.
	 */
	private static final int TICKET_DISTANCE = ChunkLevel.byStatus(FullChunkStatus.FULL) - ChunkLevel.byStatus(ChunkStatus.LIGHT);

	/** Where tiles go, and what is already there. Both may be called from any thread. */
	public interface Output {
		/** Whether this chunk's tile is already held, so that nothing need be done for it. */
		boolean has(ResourceKey<Level> dimension, int chunkX, int chunkZ);

		/**
		 * @param identities what each palette entry stands for (see TileRecolour), for sending on to clients with the tile
		 */
		void take(ResourceKey<Level> dimension, FarTile tile, long[] identities);
	}

	/**
	 * @param queueCapacity  how many requested chunks may wait
	 * @param reads          how many saved chunks may be being read at once
	 * @param generating     the most chunks the game may be generating for far terrain at once
	 * @param tickNanos      the most time {@link #afterTick} may take of one tick
	 * @param generate       whether chunks that do not exist may be generated; if not, only loaded and saved chunks are made
	 * @param furthestChunks requests further than this from every player are dropped
	 * @param timeoutTicks   how long the game is given to generate a chunk before far terrain gives up on it
	 * @param rough          whether a chunk that does not exist gets a rough tile at once (RoughPass), made on far terrain's
	 *                       own threads; with {@code generate} as well, the real chunk is asked of the game afterwards and
	 *                       replaces it. With {@code generate} off the world's save does not grow and the tiles stay rough
	 */
	public record Settings(int queueCapacity, int reads, int generating, long tickNanos, boolean generate, int furthestChunks, int timeoutTicks,
		boolean rough) {
		public static Settings defaults() {
			return new Settings(4096, 512, Math.max(2, Runtime.getRuntime().availableProcessors() / 2), 1_500_000, true, 1024, 1200, true);
		}
	}

	/**
	 * What generation has done and is doing.
	 *
	 * @param waiting         chunks asked for and not started
	 * @param reading         saved chunks being read
	 * @param generating      chunks the game is generating for far terrain now
	 * @param generatingLimit how many it may be generating at once at the moment
	 * @param loaded          tiles made from chunks that were loaded
	 * @param saved           tiles made from saved chunks without loading them
	 * @param generated       tiles made from chunks the game generated (or converted) for far terrain
	 * @param had             requests dropped because the tile was already held
	 * @param failed          chunks given up on
	 * @param perSecond       tiles made a second, over about the last ten seconds
	 * @param tickMillis      the server's running average tick
	 * @param paused          whether {@link #setPaused} has stopped new work
	 * @param rough           rough tiles made
	 * @param roughPerSecond  rough tiles made a second, over about the last ten seconds
	 * @param toRefine        chunks that have a rough tile and wait for the game to generate the real chunk
	 */
	public record Progress(int waiting, int reading, int generating, int generatingLimit, long loaded, long saved, long generated, long had, long failed,
		double perSecond, double tickMillis, boolean paused, long rough, double roughPerSecond, int toRefine) {
		@Override
		public String toString() {
			return String.format(java.util.Locale.ROOT,
				"far generation: %d waiting, %d reading, %d generating (limit %d), %d rough waiting to be made real, made %d rough + %d loaded + %d saved "
					+ "+ %d generated, %d already held, %d failed, rough %.1f a second, real %.1f a second, tick %.1f ms%s",
				waiting, reading, generating, generatingLimit, toRefine, rough, loaded, saved, generated, had, failed, roughPerSecond, perSecond, tickMillis,
				paused ? ", paused" : "");
		}
	}

	private record Wanted(int dimension, long chunk) {}

	private record Read(Wanted wanted, CompoundTag saved) {}

	private record Generating(Wanted wanted, ServerLevel level, ChunkPos pos, CompletableFuture<ChunkResult<ChunkAccess>> chunk, int startedTick) {}

	private final MinecraftServer server;
	private final ChunkCapture capture;
	private final Output output;
	private final Settings settings;
	private final GenQueue queue;
	private final TickGovernor governor;
	private final List<ResourceKey<Level>> dimensions = new ArrayList<>();

	// filled by other threads, emptied by the server thread
	private final ConcurrentLinkedQueue<Read> arrived = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<Wanted> unusable = new ConcurrentLinkedQueue<>();
	private final AtomicInteger reading = new AtomicInteger();
	// the server thread's own
	private final ArrayDeque<Read> held = new ArrayDeque<>();
	private final ArrayDeque<Wanted> toGenerate = new ArrayDeque<>();
	private final List<Generating> generating = new ArrayList<>();
	private final long[] polled = new long[64];
	private final int[] polledDimensions = new int[64];
	/** Rough tiles are made here: far terrain's own threads, half the machine's, below the game's in priority. */
	private final java.util.concurrent.ThreadPoolExecutor roughWorkers;
	private final AtomicInteger roughWaiting = new AtomicInteger();
	private final AtomicLong rough = new AtomicLong();
	/** Each world's rough pass, or empty for a world that has none; looked up on the server thread. */
	private final java.util.IdentityHashMap<ServerLevel, Optional<RoughPass>> roughPasses = new java.util.IdentityHashMap<>();
	private volatile int toRefine;
	private volatile double roughPerSecond;
	private long rateRough;
	/** Rough tiles waiting for a worker before no more saved chunks are looked for, and chunks waiting to be made real before more are dropped. */
	private static final int ROUGH_WAITING = 1024, REFINE_WAITING = 65536;
	private long tickStarted;
	private long previousTickStarted;
	private double lateMillis;
	private int ticks;

	private final AtomicLong loaded = new AtomicLong(), saved = new AtomicLong(), generated = new AtomicLong(), had = new AtomicLong(),
		failed = new AtomicLong();
	private volatile boolean paused;
	private volatile int generatingNow;
	private volatile double perSecond;
	private long rateSince = System.nanoTime(), rateMade;

	/**
	 * @param capture builds the tiles; shared with whatever else captures chunks on this server, or its own
	 */
	public FarGeneration(MinecraftServer server, ChunkCapture capture, Output output, Settings settings) {
		this.server = server;
		this.capture = capture;
		this.output = output;
		this.settings = settings;
		this.queue = new GenQueue(settings.queueCapacity());
		this.governor = new TickGovernor(settings.generating(), 50);
		AtomicInteger number = new AtomicInteger();
		int threads = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
		// the queue has no bound of its own: roughWaiting is the bound, checked before more is taken on
		this.roughWorkers = new java.util.concurrent.ThreadPoolExecutor(threads, threads, 30, java.util.concurrent.TimeUnit.SECONDS,
			new java.util.concurrent.LinkedBlockingQueue<>(), task -> {
				Thread thread = new Thread(task, "WorldRender far rough " + number.incrementAndGet());
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY - 2);
				return thread;
			});
		this.roughWorkers.allowCoreThreadTimeOut(true);
	}

	/**
	 * Asks for a chunk's tile to be made. Any thread; does not wait.
	 *
	 * @return false if the request was not taken: the queue is full, or the chunk is already waiting or in work. Chunks
	 *         whose tile is already held are taken and dropped later, when their turn comes
	 */
	public boolean request(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
		return queue.add(dimension(dimension), chunkX, chunkZ);
	}

	/** How many chunks have been asked for and are neither made nor given up on: waiting, or in work. Any thread. */
	public int pending() {
		return queue.size() + queue.working();
	}

	/** Stops new work being started (work in hand is finished), or lets it start again. Any thread. */
	public void setPaused(boolean paused) {
		this.paused = paused;
	}

	public Progress progress() {
		return new Progress(queue.size(), reading.get(), generatingNow, governor.limit(), loaded.get(), saved.get(), generated.get(), had.get(), failed.get(),
			perSecond, governor.averageMillis(), paused, rough.get(), roughPerSecond, toRefine);
	}

	private int dimension(ResourceKey<Level> key) {
		synchronized (dimensions) {
			int index = dimensions.indexOf(key);
			if (index < 0) {
				index = dimensions.size();
				dimensions.add(key);
			}
			return index;
		}
	}

	private ResourceKey<Level> dimension(int index) {
		synchronized (dimensions) {
			return dimensions.get(index);
		}
	}

	/** The server is about to run a tick (ServerTickEvent.Pre): notes the time, so that the tick's length is known. */
	public void beforeTick() {
		long now = System.nanoTime();
		// How late this tick is starting. The game does much of the work of generating a chunk on the server thread
		// between ticks, not inside them, so a server can be falling seconds behind while each tick, measured from its
		// start to its end, looks short. (Measured so: with the tick alone watched, the first run in a real world left
		// the server 32 seconds behind.) A tick that begins more than a twentieth of a second after the last one began
		// is late by the difference, and the lateness is counted as part of its length.
		lateMillis = previousTickStarted != 0 ? Math.max(0, (now - previousTickStarted) / 1e6 - 50) : 0;
		previousTickStarted = now;
		tickStarted = now;
	}

	/**
	 * The server has run a tick (ServerTickEvent.Post). Does far terrain's work on the server thread for this tick:
	 * captures the chunks the game has finished generating, passes saved chunks that have been read to the workers, and
	 * starts new reads and new generation as far as the limits allow.
	 */
	public void afterTick() {
		long now = System.nanoTime();
		// without beforeTick the game's own smoothed figure is used: slower to notice, but right
		double took = tickStarted != 0 ? (now - tickStarted) / 1e6 + lateMillis : server.getCurrentSmoothedTickTime();
		tickStarted = 0;
		governor.tick(took, generating.size());
		long until = now + settings.tickNanos();
		ticks++;
		if (ticks % 20 == 1)
			players();
		finishGenerating(until);
		passOn(until);
		if (!paused) {
			startGenerating(until);
			startReading(until);
		}
		generatingNow = generating.size();
		toRefine = toGenerate.size();
		if (ticks % 200 == 0)
			rate();
	}

	/** Where the players are, for the order chunks are made in; and requests left far behind are dropped. */
	private void players() {
		int count;
		synchronized (dimensions) {
			count = dimensions.size();
		}
		LongArrayList[] around = new LongArrayList[count];
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			int dimension = dimension(player.serverLevel().dimension());
			if (dimension >= count)
				continue;
			if (around[dimension] == null)
				around[dimension] = new LongArrayList();
			ChunkPos at = player.chunkPosition();
			around[dimension].add(GenQueue.pack(at.x, at.z));
		}
		for (int dimension = 0; dimension < count; dimension++)
			queue.setCentres(dimension, around[dimension] == null ? new long[0] : around[dimension].toLongArray());
		queue.prune(settings.furthestChunks());
	}

	private void finishGenerating(long until) {
		for (int i = generating.size() - 1; i >= 0 && System.nanoTime() < until; i--) {
			Generating work = generating.get(i);
			if (!work.chunk.isDone()) {
				if (ticks - work.startedTick > settings.timeoutTicks())
					giveUp(i, work);
				continue;
			}
			ChunkResult<ChunkAccess> result = work.chunk.isCompletedExceptionally() ? null : work.chunk.getNow(null);
			ChunkAccess chunk = result == null ? null : result.orElse(null);
			if (chunk == null) {
				giveUp(i, work);
				continue;
			}
			// the workers are full: the ticket keeps the chunk until next tick
			if (capture.saturated())
				break;
			if (capture.capture(work.level, chunk, FarTile.KIND_GENERATED, taker(work.wanted, generated))) {
				release(work);
				generating.remove(i);
			} else {
				giveUp(i, work);
			}
		}
	}

	private void giveUp(int index, Generating work) {
		release(work);
		generating.remove(index);
		queue.done(work.wanted.dimension, work.wanted.chunk);
		failed.incrementAndGet();
	}

	private void release(Generating work) {
		work.level.getChunkSource().removeRegionTicket(TICKET, work.pos, TICKET_DISTANCE, work.pos);
	}

	/** Saved chunks that have been read go to the workers; chunks with nothing usable saved go on to be generated. */
	private void passOn(long until) {
		Wanted bad;
		while ((bad = unusable.poll()) != null)
			generateOrDrop(bad);
		while (System.nanoTime() < until) {
			Read read = held.isEmpty() ? arrived.poll() : held.poll();
			if (read == null)
				break;
			if (read.saved == null) {
				reading.decrementAndGet();
				generateOrDrop(read.wanted);
				continue;
			}
			ServerLevel level = server.getLevel(dimension(read.wanted.dimension));
			if (level == null) {
				reading.decrementAndGet();
				queue.done(read.wanted.dimension, read.wanted.chunk);
				continue;
			}
			Wanted wanted = read.wanted;
			boolean taken = capture.captureSaved(read.saved, GenQueue.x(wanted.chunk), GenQueue.z(wanted.chunk), level.getMinSection(),
				level.getSectionsCount(), level.dimensionType().hasSkyLight(), level.registryAccess().registryOrThrow(Registries.BIOME), level.getGameTime(),
				FarTile.KIND_GENERATED, taker(wanted, saved), () -> unusable.add(wanted));
			if (!taken) {
				// the workers are full: kept for next tick, still counted as being read so that no more reads start
				held.addFirst(read);
				break;
			}
			reading.decrementAndGet();
		}
	}

	/**
	 * A chunk that does not exist. It gets a rough tile at once, made on a worker from the terrain noise, and is then put
	 * in line for the game to generate the real chunk; where the world has no rough pass it only goes in line.
	 */
	private void generateOrDrop(Wanted wanted) {
		ResourceKey<Level> key = dimension(wanted.dimension);
		ServerLevel level = settings.rough() ? server.getLevel(key) : null;
		RoughPass pass = level == null ? null : roughPasses.computeIfAbsent(level, of -> Optional.ofNullable(RoughPass.of(of))).orElse(null);
		if (pass == null) {
			if (settings.generate())
				toGenerate.add(wanted);
			else
				queue.done(wanted.dimension, wanted.chunk);
			return;
		}
		long stamp = level.getGameTime();
		int x = GenQueue.x(wanted.chunk), z = GenQueue.z(wanted.chunk);
		roughWaiting.incrementAndGet();
		roughWorkers.execute(() -> {
			try {
				output.take(key, pass.tile(x, z, stamp, capture.materials()), null);
				rough.incrementAndGet();
			} catch (RuntimeException e) {
				if (failed.incrementAndGet() <= 5)
					LOGGER.warn("A rough far terrain tile could not be made", e);
			} finally {
				roughWaiting.decrementAndGet();
				// the request is answered; making the chunk real is far terrain's own business from here
				queue.done(wanted.dimension, wanted.chunk);
			}
		});
		// more waiting than this and the furthest are let go: they keep their rough tiles
		if (settings.generate() && toGenerate.size() < REFINE_WAITING)
			toGenerate.add(wanted);
	}

	private void startGenerating(long until) {
		int allowed = governor.allowed();
		while (generating.size() < allowed && !toGenerate.isEmpty() && System.nanoTime() < until) {
			Wanted wanted = toGenerate.poll();
			ServerLevel level = server.getLevel(dimension(wanted.dimension));
			if (level == null) {
				queue.done(wanted.dimension, wanted.chunk);
				continue;
			}
			ChunkPos pos = new ChunkPos(GenQueue.x(wanted.chunk), GenQueue.z(wanted.chunk));
			ServerChunkCache chunks = level.getChunkSource();
			chunks.addRegionTicket(TICKET, pos, TICKET_DISTANCE, pos);
			generating.add(new Generating(wanted, level, pos, chunks.getChunkFuture(pos.x, pos.z, ChunkStatus.LIGHT, true), ticks));
		}
	}

	private void startReading(long until) {
		// no more is read than can soon be generated: in a new world every read comes back empty at once
		while (reading.get() < settings.reads() && (settings.rough() ? roughWaiting.get() < ROUGH_WAITING : toGenerate.size() < settings.generating() * 2)
			&& !capture.saturated() && System.nanoTime() < until) {
			int count = queue.poll(polled, polledDimensions, settings.reads() - reading.get());
			if (count == 0)
				return;
			for (int i = 0; i < count; i++)
				start(new Wanted(polledDimensions[i], polled[i]));
		}
	}

	private void start(Wanted wanted) {
		ResourceKey<Level> key = dimension(wanted.dimension);
		ServerLevel level = server.getLevel(key);
		int x = GenQueue.x(wanted.chunk), z = GenQueue.z(wanted.chunk);
		if (level == null || SablePlots.isPlot(level, x, z)) {
			queue.done(wanted.dimension, wanted.chunk);
			return;
		}
		if (output.has(key, x, z)) {
			had.incrementAndGet();
			queue.done(wanted.dimension, wanted.chunk);
			return;
		}
		LevelChunk live = level.getChunkSource().getChunkNow(x, z);
		if (live != null) {
			// a chunk that is loaded but cannot be captured now is left to whoever captures the server's loaded chunks
			if (!capture.capture(level, live, FarTile.KIND_GENERATED, taker(wanted, loaded)))
				queue.done(wanted.dimension, wanted.chunk);
			return;
		}
		reading.incrementAndGet();
		CompletableFuture<Optional<CompoundTag>> read;
		try {
			read = level.getChunkSource().chunkMap.read(new ChunkPos(x, z));
		} catch (RuntimeException e) {
			arrived.add(new Read(wanted, null));
			return;
		}
		// answered on the game's file thread, which must not be kept: the answer is only put where the server thread finds it
		read.whenComplete((found, error) -> arrived.add(new Read(wanted, error == null && found != null ? found.orElse(null) : null)));
	}

	private ChunkCapture.Taker taker(Wanted wanted, AtomicLong counter) {
		ResourceKey<Level> key = dimension(wanted.dimension);
		return new ChunkCapture.Taker() {
			@Override
			public void take(FarTile tile, long[] identities) {
				try {
					output.take(key, tile, identities);
					counter.incrementAndGet();
				} finally {
					queue.done(wanted.dimension, wanted.chunk);
				}
			}

			@Override
			public void failed() {
				failed.incrementAndGet();
				queue.done(wanted.dimension, wanted.chunk);
			}
		};
	}

	private void rate() {
		long now = System.nanoTime();
		long made = loaded.get() + saved.get() + generated.get();
		perSecond = (made - rateMade) * 1e9 / Math.max(1, now - rateSince);
		long roughNow = rough.get();
		roughPerSecond = (roughNow - rateRough) * 1e9 / Math.max(1, now - rateSince);
		rateRough = roughNow;
		rateSince = now;
		rateMade = made;
		if (LOG) {
			LOGGER.info("{}", progress());
			LOGGER.info("{}", capture.stats());
		}
	}

	/** Lets go of every chunk held and forgets every request. Server thread, while the server's worlds are still open. */
	@Override
	public void close() {
		for (Generating work : generating)
			release(work);
		generating.clear();
		roughWorkers.shutdownNow();
		roughPasses.clear();
		toGenerate.clear();
		held.clear();
		arrived.clear();
		unusable.clear();
		queue.clear();
	}
}
