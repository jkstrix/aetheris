package com.comedymonkey.aetheris.integration.far.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.LongUnaryOperator;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarTileCodec;
import com.comedymonkey.aetheris.integration.far.FarFrontier;
import com.comedymonkey.aetheris.integration.far.net.FarPayloads;
import com.comedymonkey.aetheris.integration.far.net.FarProtocol;
import com.comedymonkey.aetheris.integration.far.net.TilePacker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serves far terrain to the players of one server: takes their requests, decides what each may have, reads and
 * encodes tiles away from the server's thread, and sends them within each player's limits.
 * <p>
 * It knows players only as an id, a place and somewhere to send messages, and dimensions only as something to read
 * tiles from, so all of it runs in tests without a game. {@link FarServer} joins it to the real one.
 *
 * <h2>Threads</h2>
 * <ul>
 * <li>The server's thread calls {@link #join}, {@link #leave}, {@link #position} and {@link #tick}. Each costs a few
 * field writes a player; none reads a tile or waits for anything.</li>
 * <li>Network threads call {@link #hello}, {@link #request} and {@link #cancel}. They check and file what was asked
 * and return.</li>
 * <li>One pump, run on {@code pumpExecutor} and never by two threads at once, starts reads and sends what is ready.</li>
 * <li>Reads complete wherever the store completes them; filtering and encoding then run on {@code encodeExecutor}.
 * Two players who want the same tile at the same moment share one read and one encoding.</li>
 * <li>A store's thread calls {@link #changed}.</li>
 * </ul>
 * A player's state is guarded by its own lock, held only for a few operations on small collections.
 *
 * <h2>What bounds what</h2>
 * Every collection a player can fill has a ceiling from {@link FarServerLimits}: the queue, the subscriptions (and
 * the changed-tile set, which is a part of them), the chunks waiting to be generated, the reads under way, the bytes
 * of tiles read but not yet sent. Messages are read at a limited rate. Each answer, a tile or not, is charged to the player's byte allowance,
 * so asking for tiles the client says it already has cannot be used to make the server read its disk for nothing.
 *
 * <h2>Fairness</h2>
 * The pump gives each player one read in turn and goes round again until nobody can take another, starting each
 * round one player further on. A player with a full queue therefore gets no more reads than one with a single
 * request, and the allowance and the in-flight ceiling are per player.
 */
public final class FarServing implements AutoCloseable {
	/** Where one dimension's tiles are read from: the store, or a stand-in for it in tests. */
	public interface Tiles {
		/** As FarTileSource.request: answers later, with null when there is no such tile. */
		CompletableFuture<FarTile> request(FarTileKey key);

		/**
		 * As FarStore.kind: the kind of tile held (FarTile.KIND_*), or -1 for none, without loading it. A rough tile is held
		 * but still to be made real, so generation does not count it as there (review FS8).
		 */
		int kind(FarTileKey key);

		/** Whether a tile of any kind is held, without loading it. */
		default boolean has(FarTileKey key) {
			return kind(key) >= 0;
		}
	}

	/** What makes terrain nobody has visited; its tiles arrive through the store like any others. */
	public interface Generator {
		/** @return false when it can take no more just now */
		boolean request(Dimension dimension, int chunkX, int chunkZ);

		/** How many chunks it has been given and not finished. */
		int pending();
	}

	/** One dimension as serving sees it. Compared by identity. */
	public static final class Dimension {
		private final String id;
		private final Tiles tiles;
		private final boolean strip;
		private final EncodedTileCache cache;
		/** Tiles being read and encoded now, by packed key. Only the pump puts; the encoding thread that finishes one takes it out. */
		private final Map<Long, CompletableFuture<EncodedTileCache.Entry>> encoding = new ConcurrentHashMap<>();

		/**
		 * @param id    "namespace:path", as it is told to clients
		 * @param strip whether underground runs are taken out of what is sent from here
		 */
		public Dimension(String id, Tiles tiles, boolean strip, long cacheBytes) {
			this.id = id;
			this.tiles = tiles;
			this.strip = strip;
			this.cache = new EncodedTileCache(cacheBytes);
		}

		public String id() {
			return id;
		}

		public EncodedTileCache cache() {
			return cache;
		}
	}

	/**
	 * What an answer that sends no tile is charged to the player's allowance, in bytes. Such an answer may have cost a
	 * read of the store, so it must not be free; at the default allowance this is five hundred a second.
	 */
	static final int UNSENT_COST = 1024;
	/** Once this many bytes of a player's tiles are ready and unsent, no more are read for them until some have gone. */
	private static final int READY_LIMIT = 2 * FarProtocol.MAX_BODY;
	/** Between ticks, tiles are sent only once there are this many bytes of them: enough to be worth a message. */
	private static final int SEND_THRESHOLD = FarProtocol.MAX_BODY / 2;
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris/FarServing");
	/** A subscription is dropped when its tile is this much further away than a request for it would be allowed. */
	private static final int PRUNE_SLACK = 64;
	private static final int TICKS_PER_SECOND = 20;
	private static final Session[] NOBODY = {};
	/** The most palette entries one player is told of in a session; a server's materials make a few thousand at most. */
	private static final int MOST_TOLD = 1 << 16;
	/** How many chunks the walks round players look at a tick over all players, and at most in one player's go. */
	private static final int WALK_LOOKS_A_TICK = 4096, WALK_LOOKS_A_GO = 512;
	/** After a walk reaches its end, how many ticks pass before it starts again. */
	private static final int WALK_REST_TICKS = 200;

	/** Replaced whole when the server's config is reloaded ({@link #limits(FarServerLimits)}); read afresh by each step. */
	private volatile FarServerLimits limits;
	private final UUID world;
	private final Executor pumpExecutor, encodeExecutor;
	private final Map<UUID, Session> byPlayer = new ConcurrentHashMap<>();
	/** The same sessions as an array, replaced whole when a player comes or goes, so walking it allocates nothing. */
	private volatile Session[] sessions = NOBODY;
	private volatile Generator generator;
	/** What a palette entry stands for (TileRecolour.identity), or 0 when it is not known; null for nothing to tell. */
	private volatile LongUnaryOperator identities;
	private final AtomicInteger pumpWanted = new AtomicInteger();
	private volatile boolean flushWanted;
	private final AtomicInteger failures = new AtomicInteger();
	/** What may still be sent this second over all players, when there is a limit to that; topped up on the tick. */
	private final AtomicLong totalBudget = new AtomicLong();
	private final List<CustomPacketPayload> outgoing = new ArrayList<>();
	private int pumpStart, sendStart, generationStart, walkStart;
	/** The walk round every player, for the radius it was made for. Server thread. */
	private long[] walkRing;
	private int walkRingRadius;
	private long ticks;

	private final LongAdder bytesSent = new LongAdder(), tilesSent = new LongAdder(), statusesSent = new LongAdder(),
		refused = new LongAdder(), floodDropped = new LongAdder(), reads = new LongAdder(), generationAsked = new LongAdder(),
		messagesSent = new LongAdder();

	/**
	 * @param world          the world's id, told to clients
	 * @param pumpExecutor   runs the pump; one thread, or anything that runs tasks one after another
	 * @param encodeExecutor runs filtering and encoding; a small pool
	 */
	public FarServing(FarServerLimits limits, UUID world, Executor pumpExecutor, Executor encodeExecutor) {
		this.limits = limits;
		this.world = world;
		this.pumpExecutor = pumpExecutor;
		this.encodeExecutor = encodeExecutor;
		totalBudget.set(limits.totalBytesPerSecond());
	}

	public void generator(Generator generator) {
		this.generator = generator;
	}

	/**
	 * Where what the palette entries of tiles stand for is looked up, for clients that colour tiles again from their own
	 * textures (review FS1); null to tell them nothing. Looked up under a player's lock, so it must not wait.
	 */
	public void identities(LongUnaryOperator identities) {
		this.identities = identities;
	}

	// ---- the server's thread

	/**
	 * A player has joined.
	 *
	 * @param out       sends a message to that player; called from the pump and from network threads
	 * @param dimension where the player is, or null when that dimension is not served
	 */
	public synchronized void join(UUID player, Consumer<CustomPacketPayload> out, Dimension dimension, int blockX, int blockZ) {
		leave(player);
		Session session = new Session(out, limits);
		session.dimension = dimension;
		session.blockX = blockX;
		session.blockZ = blockZ;
		byPlayer.put(player, session);
		Session[] before = sessions, after = new Session[before.length + 1];
		System.arraycopy(before, 0, after, 0, before.length);
		after[before.length] = session;
		sessions = after;
	}

	/** A player has left: everything held for them is dropped, and reads under way for them come to nothing. */
	public synchronized void leave(UUID player) {
		Session session = byPlayer.remove(player);
		if (session == null)
			return;
		synchronized (session) {
			session.reset();
		}
		Session[] before = sessions, after = new Session[before.length - 1];
		for (int i = 0, o = 0; i < before.length; i++)
			if (before[i] != session)
				after[o++] = before[i];
		sessions = after;
	}

	/**
	 * Whether a player may have terrain generated for them (review FS5: the permission node, or the operator level the
	 * config names). Server thread, when they join and about once a second after. Taken away, it takes their waiting
	 * chunks with it at once; given, it counts from their client's next hello, whose welcome then says so.
	 */
	public void mayGenerate(UUID player, boolean may) {
		Session session = byPlayer.get(player);
		if (session == null)
			return;
		synchronized (session) {
			session.mayGenerate = may;
			if (!may) {
				session.wantsGeneration = false;
				session.generation.clear();
			}
		}
	}

	/**
	 * Where a player is now; called every tick. A player found in another dimension loses their session at once: what
	 * was queued belonged to the old dimension, and nothing more is sent until their client says hello again and is
	 * told where the server takes it to be.
	 */
	public void position(UUID player, Dimension dimension, int blockX, int blockZ) {
		Session session = byPlayer.get(player);
		if (session == null)
			return;
		synchronized (session) {
			if (session.dimension != dimension) {
				session.dimension = dimension;
				session.reset();
			}
			session.blockX = blockX;
			session.blockZ = blockZ;
		}
	}

	/** Once a server tick: tops up allowances, drops what players have left behind, releases changes, feeds generation. */
	public void tick() {
		ticks++;
		Session[] all = sessions;
		int perTick = Math.max(1, limits.bytesPerSecond() / TICKS_PER_SECOND);
		boolean push = ticks % Math.max(1, limits.pushIntervalTicks()) == 0;
		int total = limits.totalBytesPerSecond();
		if (total > 0)
			totalBudget.getAndUpdate(left -> Math.min(total, left + Math.max(1, total / TICKS_PER_SECOND)));
		for (int i = 0; i < all.length; i++) {
			Session session = all[i];
			synchronized (session) {
				session.budget = Math.min(limits.bytesPerSecond(), session.budget + perTick);
				session.requestCredit = Math.min(limits.requestsPerSecond() * TICKS_PER_SECOND, session.requestCredit + limits.requestsPerSecond());
				if (session.session == 0)
					continue;
				// spread over the second, so that a full server does not prune everybody in the same tick
				if ((ticks + i) % TICKS_PER_SECOND == 0)
					prune(session);
				if (push)
					releaseChanges(session);
			}
		}
		feedGeneration(all);
		flush();
	}

	/**
	 * Drops what the player has moved out of range of, so that walking away ends a subscription as surely as cancelling.
	 * A client that asked to be told is sent {@link FarProtocol#STATUS_PRUNED} for each, with the statuses of the next
	 * flush, so that it knows to ask again when it comes back (review FS6).
	 */
	private void prune(Session session) {
		long reach = (long) limits.maxDistance() + PRUNE_SLACK;
		for (LongIterator keys = session.subscribed.iterator(); keys.hasNext();) {
			long key = keys.nextLong();
			if (FarProtocol.distance(key, session.blockX, session.blockZ) > reach) {
				keys.remove();
				session.queue.remove(key);
				session.dirty.remove(key);
				if (session.knowsPruned) {
					session.statusKeys.add(key);
					session.statusCodes.add(FarProtocol.STATUS_PRUNED);
				}
			}
		}
		long generationReach = reach + ((long) FarTile.SIZE << Math.max(0, limits.generationLevel()));
		for (LongIterator chunks = session.generation.iterator(); chunks.hasNext();)
			if (FarProtocol.distance(chunks.nextLong(), session.blockX, session.blockZ) > generationReach)
				chunks.remove();
	}

	/**
	 * Queues the subscribed tiles that changed since the last time. Gathering them first is the debounce: a tile that
	 * changes every tick is sent once an interval, not twenty times a second.
	 */
	private void releaseChanges(Session session) {
		for (LongIterator keys = session.dirty.iterator(); keys.hasNext() && session.queue.size() < limits.maxQueue();) {
			session.queue.put(keys.nextLong(), FarProtocol.HAVE_NOTHING);
			keys.remove();
		}
	}

	/**
	 * Hands chunks to the generator, up to what it may hold at once: first what players asked for tile by tile, one
	 * player at a time in turn; then what an operator asked for (generate); then, where the server is set to, the
	 * ground round players (walk). Players' own requests and the walk only with generation switched on; an operator's
	 * whatever it says.
	 */
	private void feedGeneration(Session[] all) {
		Generator generator = this.generator;
		if (generator == null)
			return;
		int room = limits.generationInFlight() - generator.pending();
		boolean players = limits.generation() && all.length > 0;
		if (players)
			room = feedPlayers(all, generator, room);
		room = feedJobs(generator, room);
		if (players)
			walk(all, generator, room);
	}

	/** Players' requests, as feedGeneration says. @return the room left; nought when the generator is full */
	private int feedPlayers(Session[] all, Generator generator, int room) {
		boolean any = true;
		while (room > 0 && any) {
			any = false;
			for (int i = 0; i < all.length && room > 0; i++) {
				Session session = all[(generationStart + i) % all.length];
				long chunk;
				Dimension dimension;
				int sessionId;
				synchronized (session) {
					if (session.session == 0 || session.generation.isEmpty())
						continue;
					chunk = session.generation.removeFirstLong();
					dimension = session.dimension;
					sessionId = session.session;
				}
				any = true;
				int chunkX = FarProtocol.x(chunk), chunkZ = FarProtocol.z(chunk);
				// somebody else's request, or the player walking there, may have made it meanwhile; a rough tile is still to be made real
				if (dimension.tiles.kind(new FarTileKey(0, chunkX, chunkZ)) >= FarTile.KIND_GENERATED)
					continue;
				if (generator.request(dimension, chunkX, chunkZ)) {
					generationAsked.increment();
					room--;
				} else {
					synchronized (session) {
						if (session.session == sessionId)
							session.generation.addAndMoveToFirst(chunk);
					}
					generationStart++;
					return 0;
				}
			}
		}
		generationStart++;
		return room;
	}

	/**
	 * With room left over from what players asked for tile by tile, walks outward from each player whose client asked
	 * for generation, nearest chunks first, out to {@link FarServerLimits#generationRadius}, and hands the generator
	 * each chunk the store has no tile for or only a rough one (review FS2). This is what singleplayer's frontier does
	 * round its player; on a server only fine tiles, up to generationLevel, set generation going by being asked for, so
	 * without it far terrain stopped where players had been, coarse tiles included, since they are made from the chunks.
	 * The players take turns, a chunk each, and the looking is bounded a tick; a walk starts again when its player has
	 * moved four chunks from where it started, and rests for a while when it reaches the end, so that what failed or
	 * was turned away gets another go. Server thread.
	 */
	private void walk(Session[] all, Generator generator, int room) {
		int radius = limits.generationRadius();
		if (radius <= 0 || room <= 0)
			return;
		if (walkRing == null || walkRingRadius != radius) {
			walkRing = FarFrontier.ring(radius);
			walkRingRadius = radius;
		}
		long[] ring = walkRing;
		int looks = WALK_LOOKS_A_TICK;
		boolean any = true;
		while (room > 0 && looks > 0 && any) {
			any = false;
			for (int i = 0; i < all.length && room > 0 && looks > 0; i++) {
				Session session = all[(walkStart + i) % all.length];
				Dimension dimension;
				int centreX, centreZ, at, sessionId;
				synchronized (session) {
					if (session.session == 0 || !session.wantsGeneration || session.dimension == null)
						continue;
					int chunkX = session.blockX >> 4, chunkZ = session.blockZ >> 4;
					if (session.walkRing != ring || Math.abs(chunkX - session.walkX) >= 4 || Math.abs(chunkZ - session.walkZ) >= 4) {
						session.walkRing = ring;
						session.walkX = chunkX;
						session.walkZ = chunkZ;
						session.walkAt = 0;
						session.walkRestUntil = 0;
					}
					if (session.walkAt >= ring.length) {
						if (session.walkRestUntil == 0)
							session.walkRestUntil = ticks + WALK_REST_TICKS;
						if (ticks < session.walkRestUntil)
							continue;
						session.walkAt = 0;
						session.walkRestUntil = 0;
					}
					dimension = session.dimension;
					centreX = session.walkX;
					centreZ = session.walkZ;
					at = session.walkAt;
					sessionId = session.session;
				}
				any = true;
				// looked at outside the lock: a question to the store's memory each
				int end = Math.min(ring.length, at + Math.min(looks, WALK_LOOKS_A_GO)), chunkX = 0, chunkZ = 0;
				boolean found = false;
				for (; at < end; at++) {
					looks--;
					chunkX = centreX + (int) (ring[at] >> 32);
					chunkZ = centreZ + (int) ring[at];
					if (dimension.tiles.kind(new FarTileKey(0, chunkX, chunkZ)) < FarTile.KIND_GENERATED) {
						found = true;
						break;
					}
				}
				boolean taken = found && generator.request(dimension, chunkX, chunkZ);
				synchronized (session) {
					// (unless the walk was begun again meanwhile)
					if (session.session == sessionId && session.walkRing == ring && session.walkX == centreX && session.walkZ == centreZ)
						session.walkAt = found && !taken ? at : found ? at + 1 : at;
				}
				if (taken) {
					generationAsked.increment();
					room--;
				} else if (found) {
					// the generator is full: this chunk is offered first next time
					walkStart++;
					return;
				}
			}
		}
		walkStart++;
	}

	// ---- an operator's requests to generate (FarCommands' "generate"; the owner's decision of 2026-12-02, FS9)

	/** The most an operator may ask for at once, in chunks from the centre: a square of 1,025 chunks a side. */
	public static final int MOST_GENERATION_RADIUS = 512;

	/** One request to generate: the chunks round a centre out to a radius, nearest first, and how far it has got. */
	private static final class GenerationJob {
		final Dimension dimension;
		final int centreX, centreZ, radius;
		final long[] ring;
		final Consumer<String> told;
		int at, asked;

		GenerationJob(Dimension dimension, int centreX, int centreZ, int radius, Consumer<String> told) {
			this.dimension = dimension;
			this.centreX = centreX;
			this.centreZ = centreZ;
			this.radius = radius;
			this.ring = FarFrontier.ring(radius);
			this.told = told;
		}

		String describe() {
			return String.format(java.util.Locale.ROOT, "%s round chunk %d, %d out to %d chunks: %d of %d chunks looked at, %d sent to be generated", dimension.id(),
				centreX, centreZ, radius, at, ring.length, asked);
		}
	}

	/** The operator's requests, oldest first; done one after another. Server thread. */
	private final List<GenerationJob> jobs = new ArrayList<>();

	/**
	 * Has every chunk round a centre out to a radius generated that the store holds no generated or seen tile for,
	 * nearest first, beside what players ask for and within the same limits, whether or not generation for players is
	 * switched on. Server thread.
	 *
	 * @param told what is said when it is done
	 * @return how many chunks it will look at
	 */
	public int generate(Dimension dimension, int centreX, int centreZ, int radius, Consumer<String> told) {
		GenerationJob job = new GenerationJob(dimension, centreX, centreZ, Math.max(0, Math.min(radius, MOST_GENERATION_RADIUS)), told);
		jobs.add(job);
		return job.ring.length;
	}

	/** One line about each operator's request still under way, the one being done first. Server thread. */
	public List<String> generationJobs() {
		List<String> lines = new ArrayList<>();
		for (GenerationJob job : jobs)
			lines.add(job.describe());
		return lines;
	}

	/** Gives up every operator's request; what was sent already is still generated. Server thread. @return how many */
	public int stopGeneration() {
		int stopped = jobs.size();
		jobs.clear();
		return stopped;
	}

	/** The operator's requests, as feedGeneration says. @return the room left; nought when the generator is full */
	private int feedJobs(Generator generator, int room) {
		int looks = WALK_LOOKS_A_TICK;
		while (room > 0 && looks > 0 && !jobs.isEmpty()) {
			GenerationJob job = jobs.get(0);
			boolean found = false;
			int chunkX = 0, chunkZ = 0;
			for (; job.at < job.ring.length && looks > 0; job.at++) {
				looks--;
				chunkX = job.centreX + (int) (job.ring[job.at] >> 32);
				chunkZ = job.centreZ + (int) job.ring[job.at];
				if (job.dimension.tiles.kind(new FarTileKey(0, chunkX, chunkZ)) < FarTile.KIND_GENERATED) {
					found = true;
					break;
				}
			}
			if (found) {
				if (!generator.request(job.dimension, chunkX, chunkZ))
					return 0;
				generationAsked.increment();
				job.asked++;
				job.at++;
				room--;
			} else if (job.at >= job.ring.length) {
				jobs.remove(0);
				job.told.accept("Far terrain generation done: " + job.describe());
			}
		}
		return room;
	}

	// ---- network threads

	/** A client's hello: settles the version, starts a new session and says so. */
	public void hello(UUID player, FarPayloads.Hello hello) {
		Session session = byPlayer.get(player);
		if (session == null)
			return;
		FarPayloads.Welcome welcome;
		synchronized (session) {
			if (!session.takeRequestCredit()) {
				floodDropped.increment();
				return;
			}
			welcome = welcome(session, hello);
		}
		session.out.accept(welcome);
	}

	/** Starts a new session for a hello, under the session's lock, and says what it is: the hello's answer. */
	private FarPayloads.Welcome welcome(Session session, FarPayloads.Hello hello) {
		FarServerLimits limits = this.limits;
		session.reset();
		session.hello = hello;
		int version = Math.min(hello.newestVersion(), FarProtocol.VERSION);
		if (version < Math.max(hello.oldestVersion(), FarProtocol.OLDEST_VERSION))
			version = 0;
		Dimension dimension = session.dimension;
		boolean serving = version != 0 && limits.enabled() && dimension != null;
		if (serving) {
			// never 0, which means "no session", even after four thousand million hellos
			session.session = ++session.sessionCounter != 0 ? session.sessionCounter : ++session.sessionCounter;
			session.wantsGeneration = (hello.flags() & FarProtocol.HELLO_WANTS_GENERATION) != 0 && session.mayGenerate;
			session.knowsPruned = (hello.flags() & FarProtocol.HELLO_KNOWS_PRUNED) != 0;
			session.takesMaterials = (hello.flags() & FarProtocol.HELLO_TAKES_MATERIALS) != 0;
		}
		boolean generates = serving && limits.generation() && generator != null && session.mayGenerate;
		int flags = (serving ? FarProtocol.FLAG_SERVING : 0) | (generates ? FarProtocol.FLAG_GENERATES : 0)
			| (serving && dimension.strip ? FarProtocol.FLAG_STRIPS_UNDERGROUND : 0);
		return new FarPayloads.Welcome(version, session.session, world, dimension != null ? dimension.id : "", limits.maxDistance(),
			limits.maxQueue(), limits.maxSubscriptions(), limits.requestsPerSecond(), limits.bytesPerSecond(),
			generates ? limits.generationLevel() : -1, flags);
	}

	/**
	 * New limits, from a reload of the server's config while it runs (review FS4). Everything serving does from here on
	 * keeps to them: allowances are topped up to the new figures on the next tick, and every check reads them afresh. A
	 * client was told some of them in its welcome and keeps to what it was told, so if any of those changed, each player
	 * in a session is welcomed again as if their client had said hello again: a new session with what they were told
	 * put right, which this mod's client takes like the answer to a second hello, asking again for everything it had
	 * asked for. What was queued for the old session is dropped with it, so no ceiling is left over its new figure.
	 * Server thread.
	 */
	public void limits(FarServerLimits next) {
		FarServerLimits before = limits;
		limits = next;
		int total = next.totalBytesPerSecond();
		if (total > 0)
			totalBudget.getAndUpdate(left -> Math.min(total, left));
		if (sameAsTold(before, next))
			return;
		for (Session session : sessions) {
			FarPayloads.Welcome welcome = null;
			synchronized (session) {
				if (session.session != 0 && session.hello != null)
					welcome = welcome(session, session.hello);
			}
			if (welcome != null)
				session.out.accept(welcome);
		}
	}

	/** Whether two sets of limits tell a client the same in its welcome. */
	static boolean sameAsTold(FarServerLimits a, FarServerLimits b) {
		return a.enabled() == b.enabled() && a.maxDistance() == b.maxDistance() && a.maxQueue() == b.maxQueue()
			&& a.maxSubscriptions() == b.maxSubscriptions() && a.requestsPerSecond() == b.requestsPerSecond()
			&& a.bytesPerSecond() == b.bytesPerSecond() && a.generation() == b.generation() && a.generationLevel() == b.generationLevel();
	}

	/**
	 * A client's request. Each key is checked against where the server knows the player to be; the request names no
	 * dimension, because the session it belongs to is tied to the one the player is in, so there is no way to ask for
	 * another. What cannot be taken is answered at once; the rest waits its turn.
	 */
	public void request(UUID player, FarPayloads.Request request) {
		Session session = byPlayer.get(player);
		if (session == null)
			return;
		FarPayloads.Status answer = null;
		synchronized (session) {
			// a message for a session that is over is the client not having heard yet, not an offence
			if (session.session == 0 || request.session() != session.session)
				return;
			if (!session.takeRequestCredit()) {
				floodDropped.increment();
				return;
			}
			long[] refusedKeys = null;
			byte[] refusedStatuses = null;
			int refusals = 0;
			int count = Math.min(request.count(), FarProtocol.MAX_KEYS);
			for (int i = 0; i < count; i++) {
				long key = request.keys()[i];
				byte status = -1;
				if (!FarProtocol.valid(key) || FarProtocol.distance(key, session.blockX, session.blockZ) > limits.maxDistance())
					status = FarProtocol.STATUS_REFUSED;
				else if (session.queue.containsKey(key))
					session.queue.put(key, request.haves()[i]);
				else if (session.queue.size() >= limits.maxQueue()
					|| !session.subscribed.contains(key) && session.subscribed.size() >= limits.maxSubscriptions())
					status = FarProtocol.STATUS_BUSY;
				else {
					session.subscribed.add(key);
					session.dirty.remove(key);
					session.queue.put(key, request.haves()[i]);
				}
				if (status >= 0) {
					if (refusedKeys == null) {
						refusedKeys = new long[count - i];
						refusedStatuses = new byte[count - i];
					}
					refusedKeys[refusals] = key;
					refusedStatuses[refusals++] = status;
				}
			}
			if (refusals > 0) {
				answer = new FarPayloads.Status(session.session, refusedKeys, refusedStatuses, refusals);
				session.budget -= answer.bytes();
				refused.add(refusals);
			}
		}
		if (answer != null)
			session.out.accept(answer);
		requestPump();
	}

	/** A client withdraws keys, or with none named, all of them. */
	public void cancel(UUID player, FarPayloads.Cancel cancel) {
		Session session = byPlayer.get(player);
		if (session == null)
			return;
		synchronized (session) {
			if (session.session == 0 || cancel.session() != session.session)
				return;
			if (!session.takeRequestCredit()) {
				floodDropped.increment();
				return;
			}
			if (cancel.count() == 0) {
				session.queue.clear();
				session.subscribed.clear();
				session.dirty.clear();
				session.generation.clear();
				return;
			}
			int count = Math.min(cancel.count(), FarProtocol.MAX_KEYS);
			for (int i = 0; i < count; i++) {
				long key = cancel.keys()[i];
				session.queue.remove(key);
				session.subscribed.remove(key);
				session.dirty.remove(key);
				if (!session.generation.isEmpty() && FarProtocol.valid(key))
					forgetGeneration(session, key);
			}
		}
	}

	/** Takes out of a player's generation queue the chunks that were only wanted for one tile. */
	private static void forgetGeneration(Session session, long key) {
		int level = FarProtocol.level(key);
		long x = FarProtocol.x(key), z = FarProtocol.z(key);
		for (LongIterator chunks = session.generation.iterator(); chunks.hasNext();) {
			long chunk = chunks.nextLong();
			if (FarProtocol.x(chunk) >> level == x && FarProtocol.z(chunk) >> level == z)
				chunks.remove();
		}
	}

	// ---- a store's thread

	/** A tile of a dimension has new content: its cached bytes are stale, and whoever subscribes to it is owed it. */
	public void changed(Dimension dimension, FarTileKey key) {
		if (!FarProtocol.packs(key))
			return;
		long packed = FarProtocol.pack(key);
		dimension.cache.changed(packed);
		Session[] all = sessions;
		for (Session session : all)
			synchronized (session) {
				// one still queued will be read afresh when its turn comes
				if (session.session != 0 && session.dimension == dimension && session.subscribed.contains(packed)
					&& !session.queue.containsKey(packed))
					session.dirty.add(packed);
			}
	}

	// ---- the pump

	private void requestPump() {
		if (pumpWanted.getAndIncrement() == 0)
			pumpExecutor.execute(this::runPump);
	}

	/** Sends everything that is ready now, whatever its size. For the tick, and for tests, which have no tick. */
	void flush() {
		flushWanted = true;
		requestPump();
	}

	/** Runs the pump, and again for as long as somebody asked for it while it ran, so no request for it is ever lost. */
	private void runPump() {
		do {
			pumpWanted.set(1);
			try {
				pump();
			} catch (RuntimeException e) {
				LOGGER.error("Far terrain serving failed for a moment", e);
			}
		} while (pumpWanted.decrementAndGet() != 0);
	}

	private void pump() {
		Session[] all = sessions;
		if (all.length == 0)
			return;
		boolean flush = flushWanted;
		if (flush)
			flushWanted = false;
		boolean progressed = true;
		while (progressed) {
			progressed = false;
			for (int i = 0; i < all.length; i++)
				progressed |= startOne(all[(pumpStart + i) % all.length]);
		}
		pumpStart = (pumpStart + 1) % all.length;
		if (limits.totalBytesPerSecond() <= 0) {
			for (Session session : all)
				sendReady(session, flush, Integer.MAX_VALUE);
			return;
		}
		// Shared out a message at a time, so that the allowance over all players is not spent on whoever comes first. The
		// next go begins with the player after the last one sent to, wherever the pump starts.
		for (boolean sent = true; sent;) {
			sent = false;
			int start = sendStart % all.length;
			for (int i = 0; i < all.length; i++) {
				int at = (start + i) % all.length;
				if (sendReady(all[at], flush, 1)) {
					sent = true;
					sendStart = at + 1;
				}
			}
		}
	}

	/** Starts the read for a player's next request, if they have one and may have it now. */
	private boolean startOne(Session session) {
		long key, have;
		int sessionId;
		Dimension dimension;
		synchronized (session) {
			if (session.session == 0 || session.budget <= 0 || session.queue.isEmpty() || session.inFlight >= limits.maxInFlight()
				|| session.packer.bytes() >= READY_LIMIT)
				return false;
			key = session.queue.firstLongKey();
			have = session.queue.removeFirstLong();
			session.inFlight++;
			sessionId = session.session;
			dimension = session.dimension;
		}
		EncodedTileCache.Entry cached = dimension.cache.get(key);
		if (cached != null) {
			finish(session, sessionId, dimension, key, have, cached);
			return true;
		}
		// Players near each other ask for the same tile, and a change is owed to everyone subscribed at the same moment:
		// whoever asks while a tile is being read and encoded shares that one piece of work.
		CompletableFuture<EncodedTileCache.Entry> shared = dimension.encoding.get(key);
		if (shared == null) {
			CompletableFuture<EncodedTileCache.Entry> mine = shared = new CompletableFuture<>();
			dimension.encoding.put(key, mine);
			long seenChanges = dimension.cache.changes();
			CompletableFuture<FarTile> read;
			try {
				read = dimension.tiles.request(FarProtocol.unpack(key));
			} catch (RuntimeException e) {
				read = CompletableFuture.failedFuture(e);
			}
			reads.increment();
			read.whenCompleteAsync((tile, error) -> {
				EncodedTileCache.Entry entry = encode(dimension, key, seenChanges, tile, error);
				// out of the map before it is answered, so that nobody joins work whose answer has already gone out
				dimension.encoding.remove(key, mine);
				mine.complete(entry);
			}, encodeExecutor);
		}
		shared.thenAccept(entry -> finish(session, sessionId, dimension, key, have, entry));
		return true;
	}

	/** On an encoding thread: a tile just read as the bytes to send; null when there is no such tile or it cannot be had. */
	private EncodedTileCache.Entry encode(Dimension dimension, long key, long seenChanges, FarTile tile, Throwable error) {
		try {
			if (error != null) {
				// a store that has broken fails every read; one line in a thousand says so without filling the log
				if (failures.getAndIncrement() % 1000 == 0)
					LOGGER.warn("Far terrain: reading a tile failed ({} failures so far)", failures.get(), error);
				return null;
			}
			if (tile == null)
				return null;
			FarTile sent = dimension.strip ? UndergroundFilter.strip(tile, limits.undergroundDepth()) : tile;
			long[] palette = new long[sent.materialCount()];
			for (int i = 0; i < palette.length; i++)
				palette[i] = sent.material(i);
			EncodedTileCache.Entry entry = new EncodedTileCache.Entry(FarTileCodec.encode(sent), tile.kind(), tile.stamp(), palette);
			dimension.cache.put(key, entry, seenChanges);
			return entry;
		} catch (RuntimeException e) {
			if (failures.getAndIncrement() % 1000 == 0)
				LOGGER.warn("Far terrain: encoding a tile failed ({} failures so far)", failures.get(), e);
			return null;
		}
	}

	/**
	 * There is no such tile, or only a rough one. If its terrain may be generated, queues the chunks under it that the
	 * store lacks or knows only roughly (review FS8: a rough tile counted as held, so ground the rough pass had guessed
	 * at was never made real for a player who asked for it). Generation is by chunk, so only fine tiles can ask for it:
	 * a tile of the coarsest level covers sixty-five thousand chunks.
	 *
	 * @return the status for a key no tile is sent for: whether its terrain will be generated
	 */
	private byte generate(Session session, int sessionId, Dimension dimension, long key) {
		int level = FarProtocol.level(key);
		if (!limits.generation() || generator == null || level > limits.generationLevel())
			return FarProtocol.STATUS_NOT_AVAILABLE;
		synchronized (session) {
			if (session.session != sessionId || !session.wantsGeneration)
				return FarProtocol.STATUS_NOT_AVAILABLE;
		}
		int span = 1 << level, firstX = FarProtocol.x(key) << level, firstZ = FarProtocol.z(key) << level;
		boolean anyMissing = false, anyQueued = false;
		for (int dz = 0; dz < span; dz++)
			for (int dx = 0; dx < span; dx++) {
				FarTileKey chunk = new FarTileKey(0, firstX + dx, firstZ + dz);
				if (!FarProtocol.packs(chunk) || dimension.tiles.kind(chunk) >= FarTile.KIND_GENERATED)
					continue;
				anyMissing = true;
				long packed = FarProtocol.pack(chunk);
				synchronized (session) {
					if (session.session != sessionId)
						return FarProtocol.STATUS_NOT_AVAILABLE;
					if (session.generation.contains(packed) || session.generation.size() < limits.generationQueue() && session.generation.add(packed))
						anyQueued = true;
				}
			}
		// with every chunk present the store is still putting the coarser tile together; it announces it when done
		return !anyMissing ? FarProtocol.STATUS_NOT_AVAILABLE : anyQueued ? FarProtocol.STATUS_WILL_GENERATE : FarProtocol.STATUS_BUSY;
	}

	/**
	 * Files the outcome of one request with its player, unless their session ended while it was being worked on.
	 *
	 * @param entry the tile as bytes, or null when there is none to send
	 */
	private void finish(Session session, int sessionId, Dimension dimension, long key, long have, EncodedTileCache.Entry entry) {
		byte status = -1;
		if (entry == null)
			status = generate(session, sessionId, dimension, key);
		else {
			if (entry.kind() == FarTile.KIND_ROUGH)
				// sent (or said to be unchanged) as it is, and what it only guesses at is made real if the player asked for
				// that: being subscribed, they are sent the real tile when it is made
				generate(session, sessionId, dimension, key);
			if (!FarProtocol.newer(entry.kind(), entry.stamp(), have))
				status = FarProtocol.STATUS_UNCHANGED;
			else if (entry.bytes().length > FarProtocol.MAX_TILE_BYTES)
				status = FarProtocol.STATUS_TOO_LARGE;
		}
		synchronized (session) {
			session.inFlight--;
			if (session.session != sessionId)
				return;
			if (status < 0) {
				if (session.takesMaterials)
					tell(session, entry.palette());
				session.packer.add(entry.bytes());
				tilesSent.increment();
			} else {
				if (status >= FarProtocol.STATUS_BUSY)
					session.subscribed.remove(key);
				session.statusKeys.add(key);
				session.statusCodes.add(status);
				session.budget -= UNSENT_COST;
			}
		}
		requestPump();
	}

	/**
	 * Notes, under the player's lock, what the entries of a tile about to go to them stand for, those they have not been
	 * told this session and the server knows: they go out ahead of the next message of tiles.
	 */
	private void tell(Session session, long[] palette) {
		LongUnaryOperator identities = this.identities;
		if (identities == null || palette == null)
			return;
		for (long entry : palette) {
			if (session.told.contains(entry) || session.told.size() >= MOST_TOLD)
				continue;
			long identity = identities.applyAsLong(entry);
			// not known yet: asked again with the next tile that has it
			if (identity == 0)
				continue;
			session.told.add(entry);
			session.toTellEntries.add(entry);
			session.toTellIdentities.add(identity);
		}
	}

	/** Under the player's lock: what they are to be told of entries, as messages ahead of the tiles that have them. */
	private void tellMaterials(Session session) {
		for (int from = 0; from < session.toTellEntries.size(); from += FarProtocol.MAX_KEYS) {
			int count = Math.min(FarProtocol.MAX_KEYS, session.toTellEntries.size() - from);
			long[] entries = new long[count], identities = new long[count];
			session.toTellEntries.getElements(from, entries, 0, count);
			session.toTellIdentities.getElements(from, identities, 0, count);
			FarPayloads.Materials message = new FarPayloads.Materials(session.session, entries, identities, count);
			session.budget -= message.bytes();
			outgoing.add(message);
		}
		session.toTellEntries.clear();
		session.toTellIdentities.clear();
	}

	/**
	 * Sends a player's statuses and as many of their ready tiles as their allowance covers. Only the pump calls this.
	 * <p>
	 * Tiles are small, a few hundred bytes each, and a message for every one would spend more on packets than on
	 * terrain. So what is ready waits for the tick ({@code flush}), which is at most a twentieth of a second away,
	 * unless there is already enough to make a message worth sending by itself.
	 *
	 * @param most how many messages of tiles to send at most
	 * @return whether a message of tiles was sent
	 */
	private boolean sendReady(Session session, boolean flush, int most) {
		outgoing.clear();
		boolean capped = limits.totalBytesPerSecond() > 0;
		int sent = 0;
		synchronized (session) {
			if (session.session == 0)
				return false;
			if (flush || session.statusKeys.size() >= FarProtocol.MAX_KEYS) {
				for (int from = 0; from < session.statusKeys.size(); from += FarProtocol.MAX_KEYS) {
					int count = Math.min(FarProtocol.MAX_KEYS, session.statusKeys.size() - from);
					long[] keys = new long[count];
					byte[] statuses = new byte[count];
					session.statusKeys.getElements(from, keys, 0, count);
					session.statusCodes.getElements(from, statuses, 0, count);
					outgoing.add(new FarPayloads.Status(session.session, keys, statuses, count));
					statusesSent.add(count);
				}
				session.statusKeys.clear();
				session.statusCodes.clear();
			}
			while (sent < most && session.budget > 0 && (!capped || totalBudget.get() > 0) && (flush || session.packer.bytes() >= SEND_THRESHOLD)) {
				CustomPacketPayload message = session.packer.next(session.session);
				if (message == null)
					break;
				// what the entries of the tiles stand for goes ahead of them, so a client has it when they arrive
				if (!session.toTellEntries.isEmpty())
					tellMaterials(session);
				int bytes = TilePacker.bytes(message);
				session.budget -= bytes;
				if (capped)
					totalBudget.addAndGet(-bytes);
				sent++;
				bytesSent.add(bytes);
				messagesSent.increment();
				outgoing.add(message);
			}
		}
		// outside the lock: sending hands the message to the connection, which is not ours to hold a lock across
		for (int i = 0; i < outgoing.size(); i++)
			session.out.accept(outgoing.get(i));
		if (!outgoing.isEmpty())
			// room has been made for more reads
			pumpWanted.incrementAndGet();
		return sent > 0;
	}

	// ---- looking in

	/** One line for a log or a debug screen. */
	public String stats() {
		Session[] all = sessions;
		int queued = 0, subscribed = 0, generation = 0;
		for (Session session : all)
			synchronized (session) {
				queued += session.queue.size();
				subscribed += session.subscribed.size();
				generation += session.generation.size();
			}
		return all.length + " players, " + queued + " queued, " + subscribed + " subscribed, " + generation + " chunks to generate ("
			+ generationAsked.sum() + " asked), " + tilesSent.sum() + " tiles and " + bytesSent.sum() / 1024 + " KiB sent in " + messagesSent.sum() + " messages, " + reads.sum()
			+ " reads, " + statusesSent.sum() + " statuses, " + refused.sum() + " refused, " + floodDropped.sum() + " dropped as flood";
	}

	/** For tests: how many keys a player has waiting, is subscribed to, and has chunks queued for generation. */
	int[] counts(UUID player) {
		Session session = byPlayer.get(player);
		if (session == null)
			return null;
		synchronized (session) {
			return new int[] { session.queue.size(), session.subscribed.size(), session.generation.size(), session.dirty.size(),
				session.inFlight + session.packer.size() };
		}
	}

	@Override
	public synchronized void close() {
		for (UUID player : List.copyOf(byPlayer.keySet()))
			leave(player);
	}

	/** Everything held for one player. Guarded by its own lock. */
	private static final class Session {
		final Consumer<CustomPacketPayload> out;
		Dimension dimension;
		int blockX, blockZ;
		/** 0 until the client has said hello, and again whenever the player changes dimension. */
		int session;
		int sessionCounter;
		boolean wantsGeneration;
		/** The walk outward from the player ({@link #walk}): the ring walked, the chunk it began at, how far along it is, and its rest. */
		long[] walkRing;
		int walkX, walkZ, walkAt;
		long walkRestUntil;
		/** Whether the player may have terrain generated for them; kept across sessions, and set by the server. */
		boolean mayGenerate = true;
		/** The hello that began this session, for welcoming the player again when the limits change. */
		FarPayloads.Hello hello;
		/** Whether the client asked to be told what palette entries stand for, and the entries it has been told this session. */
		boolean takesMaterials;
		final LongOpenHashSet told = new LongOpenHashSet();
		/** Entries to tell it of, with what they stand for, ahead of the next message of tiles. */
		final LongArrayList toTellEntries = new LongArrayList(), toTellIdentities = new LongArrayList();
		/** Whether the client said it understands STATUS_PRUNED. */
		boolean knowsPruned;
		/** Keys waiting to be read, in the order asked, each with what the client said it holds. */
		final Long2LongLinkedOpenHashMap queue = new Long2LongLinkedOpenHashMap();
		final LongOpenHashSet subscribed = new LongOpenHashSet();
		/** Subscribed keys the store has announced since the last release. */
		final LongOpenHashSet dirty = new LongOpenHashSet();
		/** Chunks (as level-0 keys) waiting to be handed to the generator. */
		final LongLinkedOpenHashSet generation = new LongLinkedOpenHashSet();
		final TilePacker packer = new TilePacker();
		final LongArrayList statusKeys = new LongArrayList();
		final ByteArrayList statusCodes = new ByteArrayList();
		/** Reads started and not yet filed; these outlive a reset, and each still comes back to be counted off. */
		int inFlight;
		long budget;
		/** In twentieths of a message, so that a rate below twenty a second still adds up tick by tick. */
		int requestCredit;

		Session(Consumer<CustomPacketPayload> out, FarServerLimits limits) {
			this.out = out;
			this.budget = limits.bytesPerSecond();
			this.requestCredit = limits.requestsPerSecond() * TICKS_PER_SECOND;
		}

		boolean takeRequestCredit() {
			if (requestCredit < TICKS_PER_SECOND)
				return false;
			requestCredit -= TICKS_PER_SECOND;
			return true;
		}

		void reset() {
			session = 0;
			wantsGeneration = false;
			takesMaterials = false;
			told.clear();
			toTellEntries.clear();
			toTellIdentities.clear();
			walkRing = null;
			knowsPruned = false;
			queue.clear();
			subscribed.clear();
			dirty.clear();
			generation.clear();
			packer.clear();
			statusKeys.clear();
			statusCodes.clear();
		}
	}
}
