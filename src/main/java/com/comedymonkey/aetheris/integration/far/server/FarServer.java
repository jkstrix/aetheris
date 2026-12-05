package com.comedymonkey.aetheris.integration.far.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.capture.SablePlots;
import com.comedymonkey.aetheris.integration.far.gen.FarGenServer;
import com.comedymonkey.aetheris.integration.far.net.FarPayloads;
import com.comedymonkey.aetheris.integration.far.net.FarProtocol;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;

/**
 * Far terrain on a running server, dedicated or the one inside a singleplayer game: one store for each dimension in
 * the world's save folder, chunks captured into them as the game saves and loads them, and {@link FarServing} joined
 * to the game's players, ticks and network.
 * <p>
 * This class and everything it reaches is loaded on a dedicated server and must not name a client class.
 * <p>
 * One exists from the server's start to its stop. Everything in the game's events is done on the server's thread and
 * is small: a map lookup a player a tick, a hand-off a chunk. Reading, encoding and sending happen on this class's
 * own threads.
 */
public final class FarServer {
	static final Logger LOGGER = LoggerFactory.getLogger("Aetheris/FarServer");

	private static volatile FarServer current;
	private static volatile FarGenerationDriver generationDriver;
	private static volatile FarChunkCapture chunkCapture;
	/** Set when the config has been reloaded, and cleared by the server's thread when it has passed the new limits on. */
	private static volatile boolean configReloaded;

	private final MinecraftServer server;
	private final FarServerLimits limits;
	private final int storeThreads;
	private final long storeCacheBytes;
	private final FarServing serving;
	private final ExecutorService pump, encoders;
	private final Map<ResourceKey<Level>, Open> dimensions = new ConcurrentHashMap<>();
	private final Map<FarServing.Dimension, ResourceKey<Level>> keys = new ConcurrentHashMap<>();
	private final Set<ResourceKey<Level>> failed = ConcurrentHashMap.newKeySet();
	private final ServerCapturePending<ChunkAccess> pending = new ServerCapturePending<>();
	private int captureFailures;

	/**
	 * Whether a player's requests may generate terrain (review FS5). With no permissions mod, a player may if they have
	 * the operator level the config names (0, everyone, unless the owner changes it); a permissions mod can decide
	 * otherwise for this node. Asked on the server's thread when a player joins and once a second after.
	 */
	public static final PermissionNode<Boolean> GENERATE = new PermissionNode<>(FarProtocol.MOD_ID, "far.generate", PermissionTypes.BOOLEAN,
		(player, id, context) -> player != null && player.hasPermissions(FarServerConfig.GENERATION_PERMISSION_LEVEL.get()));

	/** One dimension's store, with what serving knows it as and the listening that ties the two. */
	private record Open(FarStore store, FarServing.Dimension dimension, AutoCloseable listening) {}

	/** To be called once, from the mod's common entry class. */
	public static void install(IEventBus modBus) {
		modBus.addListener(FarPayloads::register);
		modBus.addListener(FarServer::onConfigReloaded);
		NeoForge.EVENT_BUS.addListener((PermissionGatherEvent.Nodes event) -> event.addNodes(GENERATE));
		NeoForge.EVENT_BUS.addListener(FarServer::onAboutToStart);
		NeoForge.EVENT_BUS.addListener(FarCommands::register);
		NeoForge.EVENT_BUS.addListener(FarServer::onStopped);
		NeoForge.EVENT_BUS.addListener(FarServer::onTick);
		NeoForge.EVENT_BUS.addListener(FarServer::onLoggedIn);
		NeoForge.EVENT_BUS.addListener(FarServer::onLoggedOut);
		NeoForge.EVENT_BUS.addListener(FarServer::onChunkSaved);
		NeoForge.EVENT_BUS.addListener(FarServer::onChunkLoaded);
		NeoForge.EVENT_BUS.addListener(FarServer::onChunkUnloaded);
		NeoForge.EVENT_BUS.addListener(FarServer::onLevelUnloaded);
	}

	/** What generates unvisited terrain, or null for none. May be set at any time; best before a server starts. */
	public static void generationDriver(FarGenerationDriver driver) {
		generationDriver = driver;
		FarServer running = current;
		if (running != null)
			running.serving.generator(driver != null ? running.new Generation() : null);
	}

	/** What turns a chunk into a tile, or null for none (then stores fill only from generation). */
	public static void chunkCapture(FarChunkCapture capture) {
		chunkCapture = capture;
	}

	/**
	 * The store of one dimension of the server running in this process, or null: no server is running, far terrain is
	 * off, or nothing has happened in that dimension yet (it is opened by the first player or chunk there, so ask
	 * again next tick). Safe from any thread.
	 * <p>
	 * This is the singleplayer short cut: the game's own client reads the integrated server's store directly instead
	 * of having megabytes sent to it through a connection to itself. What it gets is everything, underground included;
	 * the player owns the world. The store is the server's: never close it, and stop using it when the world closes.
	 * It is also where generation hands its tiles in.
	 */
	/**
	 * Captures again, a few chunks a tick as refused captures are offered again, every full chunk within the view
	 * distance of each player (open item FG1): in a singleplayer game the tiles are coloured from the client's textures,
	 * and after a resource pack has changed them those of the chunks round the player are made again with the new
	 * colours, where before they kept the old ones until each chunk was next saved. Tiles of chunks no one is near keep
	 * theirs: a tile holds colours, not what they were made from. Server thread.
	 */
	public static void recaptureLoaded() {
		FarServer running = current;
		if (running == null || chunkCapture == null || !running.limits.enabled())
			return;
		int reach = running.server.getPlayerList().getViewDistance() + 1;
		for (ServerPlayer player : running.server.getPlayerList().getPlayers()) {
			ServerLevel level = player.serverLevel();
			if (!FarServerLimits.keeps(level.dimensionType().hasSkyLight(), level.dimension() == net.minecraft.world.level.Level.END) || running.open(level) == null)
				continue;
			ChunkPos at = player.chunkPosition();
			for (int z = -reach; z <= reach; z++)
				for (int x = -reach; x <= reach; x++)
					running.pending.mark(level.dimension(), ChunkPos.asLong(at.x + x, at.z + z));
		}
	}

	/** Server thread, before capture workers stop: retry every chunk that was refused. */
	public static void flushPendingCaptures() {
		FarServer running = current;
		FarChunkCapture capture = chunkCapture;
		if (running == null || capture == null)
			return;
		running.pending.flush(running.captures);
	}

	public static FarStore store(ResourceKey<Level> dimension) {
		FarServer running = current;
		Open open = running != null ? running.dimensions.get(dimension) : null;
		return open != null ? open.store : null;
	}

	/**
	 * The store of a level of the server running here, opened if nothing has opened it yet; null when no server is
	 * running, far terrain is off or not kept for the level, or it cannot be opened. Server thread: for the commands.
	 */
	static FarStore storeOf(ServerLevel level) {
		FarServer running = current;
		Open open = running != null && running.limits.enabled() ? running.open(level) : null;
		return open != null ? open.store : null;
	}

	/**
	 * Asks for the chunks round a centre to be generated (FarServing.generate), for the commands; -1 when no server is
	 * running, far terrain is off or not kept for the level. Server thread.
	 */
	static int generate(ServerLevel level, int chunkX, int chunkZ, int radius, java.util.function.Consumer<String> told) {
		FarServer running = current;
		Open open = running != null && running.limits.enabled() ? running.open(level) : null;
		return open != null ? running.serving.generate(open.dimension, chunkX, chunkZ, radius, told) : -1;
	}

	/** The operator's requests to generate still under way, one line each; none when no server is running. Server thread. */
	static java.util.List<String> generationJobs() {
		FarServer running = current;
		return running != null ? running.serving.generationJobs() : java.util.List.of();
	}

	/** Gives up the operator's requests to generate. Server thread. @return how many */
	static int stopGeneration() {
		FarServer running = current;
		return running != null ? running.serving.stopGeneration() : 0;
	}

	/** One line about serving for a log or a debug screen, or null when no server is running here. */
	public static String stats() {
		FarServer running = current;
		return running != null ? running.serving.stats() : null;
	}

	private FarServer(MinecraftServer server) {
		this.server = server;
		this.limits = FarServerConfig.limits();
		this.storeThreads = FarServerConfig.STORE_THREADS.get();
		this.storeCacheBytes = FarServerConfig.storeCacheBytes();
		Path root = server.getWorldPath(LevelResource.ROOT);
		this.pump = Executors.newSingleThreadExecutor(runnable -> thread(runnable, "Aetheris far serve"));
		AtomicInteger number = new AtomicInteger();
		this.encoders = Executors.newFixedThreadPool(FarServerConfig.SERVE_THREADS.get(),
			runnable -> thread(runnable, "Aetheris far encode " + number.incrementAndGet()));
		this.serving = new FarServing(limits, worldId(root), pump, encoders);
		if (generationDriver != null)
			serving.generator(new Generation());
		serving.identities(FarGenServer.identities()::identity);
	}

	private static Thread thread(Runnable runnable, String name) {
		Thread thread = new Thread(runnable, name);
		thread.setDaemon(true);
		// below the game's own threads: far terrain waits for the server, never the reverse
		thread.setPriority(Thread.NORM_PRIORITY - 1);
		return thread;
	}

	/**
	 * The world's own id: made the first time a server with the mod runs the world, and kept in its save folder. It is
	 * what clients file their cache of this world under, so it must outlast restarts and changes of address. A file
	 * that cannot be read or written costs only that: an id that lasts until the server stops.
	 */
	private static UUID worldId(Path root) {
		Path file = root.resolve(FarProtocol.MOD_ID).resolve("world-id.txt");
		try {
			if (Files.isRegularFile(file))
				return UUID.fromString(Files.readString(file, StandardCharsets.UTF_8).strip());
		} catch (IOException | IllegalArgumentException e) {
			LOGGER.warn("Far terrain: could not read the world's id from {}; making a new one", file, e);
		}
		UUID id = UUID.randomUUID();
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, id + System.lineSeparator(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOGGER.warn("Far terrain: could not keep the world's id in {}; clients will not find their cache again after a restart", file, e);
		}
		return id;
	}

	/**
	 * The store of a level, opened the first time it is wanted; null when far terrain is off, is not kept for the level (a
	 * dimension with no sky: FarServerLimits.keeps), or it cannot be opened. With none, nothing of the level is captured,
	 * stored or served.
	 */
	private Open open(ServerLevel level) {
		ResourceKey<Level> key = level.dimension();
		Open open = dimensions.get(key);
		if (open != null || !limits.enabled() || failed.contains(key) || !FarServerLimits.keeps(level.dimensionType().hasSkyLight(), level.dimension() == net.minecraft.world.level.Level.END))
			return open;
		return dimensions.computeIfAbsent(key, dimension -> {
			Path folder = DimensionType.getStorageFolder(dimension, server.getWorldPath(LevelResource.ROOT)).resolve(FarProtocol.MOD_ID).resolve("far");
			try {
				FarStore store = FarStore.open(folder, storeThreads, storeCacheBytes);
				if (store == null) {
					failed.add(dimension);
					return null;
				}
				// (islands over a void keep their shape at the coarser levels: FarReducer)
				store.setVoidBelow(!level.dimensionType().hasSkyLight() && !level.dimensionType().hasCeiling());
				// with no sky there is no "open to the sky" to keep, and the filter would leave only a roof
				boolean strip = !limits.sendUnderground() && level.dimensionType().hasSkyLight();
				FarServing.Dimension served = new FarServing.Dimension(dimension.location().toString(), new FarServing.Tiles() {
					@Override
					public CompletableFuture<FarTile> request(FarTileKey tile) {
						return store.request(tile);
					}

					@Override
					public int kind(FarTileKey tile) {
						return store.kind(tile);
					}
				}, strip, limits.cacheBytes());
				keys.put(served, dimension);
				return new Open(store, served, store.onChanged(tile -> serving.changed(served, tile)));
			} catch (RuntimeException e) {
				failed.add(dimension);
				LOGGER.error("Far terrain: could not open the store for {} in {}", dimension.location(), folder, e);
				return null;
			}
		});
	}

	private void close(ResourceKey<Level> dimension) {
		Open open = dimensions.remove(dimension);
		if (open == null)
			return;
		keys.remove(open.dimension);
		try {
			open.listening.close();
			open.store.close();
		} catch (Exception e) {
			LOGGER.error("Far terrain: closing the store for {} failed", dimension.location(), e);
		}
	}

	private final ServerCapturePending.Captures<ChunkAccess> captures = new ServerCapturePending.Captures<>() {
		@Override
		public ChunkAccess loaded(ResourceKey<Level> dimension, long chunk) {
			ServerLevel level = server.getLevel(dimension);
			return level == null ? null : level.getChunkSource().getChunk(ChunkPos.getX(chunk), ChunkPos.getZ(chunk), ChunkStatus.FULL, false);
		}

		@Override
		public boolean capture(ResourceKey<Level> dimension, long chunk, ChunkAccess loaded, boolean onlyIfMissing) {
			FarChunkCapture capture = chunkCapture;
			ServerLevel level = server.getLevel(dimension);
			// a dimension that has gone: nothing to capture it into
			if (level == null)
				return true;
			int chunkX = ChunkPos.getX(chunk), chunkZ = ChunkPos.getZ(chunk);
			if (SablePlots.isPlot(level, chunkX, chunkZ))
				return true;
			Open open = open(level);
			if (capture == null || open == null)
				return false;
			if (onlyIfMissing && open.store.kind(new FarTileKey(0, chunkX, chunkZ)) >= FarTile.KIND_GENERATED)
				return true;
			return capture.capture(level, loaded, open.store);
		}

		@Override
		public boolean saturated() {
			return FarGenServer.captureSaturated();
		}
	};

	private void stop() {
		pending.clear();
		FarPayloads.serverReceiver = null;
		serving.close();
		pump.shutdown();
		encoders.shutdown();
		try {
			// what is being encoded still reads the stores; let it finish before they close
			encoders.awaitTermination(5, TimeUnit.SECONDS);
			pump.awaitTermination(5, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		LOGGER.info("Far terrain served: {}", serving.stats());
		for (ResourceKey<Level> dimension : Set.copyOf(dimensions.keySet()))
			close(dimension);
	}

	/** On a network thread: a message from a player's client. */
	private void receive(ServerPlayer player, CustomPacketPayload message) {
		UUID id = player.getUUID();
		if (message instanceof FarPayloads.Request request)
			serving.request(id, request);
		else if (message instanceof FarPayloads.Cancel cancel)
			serving.cancel(id, cancel);
		else if (message instanceof FarPayloads.Hello hello)
			serving.hello(id, hello);
	}

	/** Serving's generator, in the game's terms. */
	private final class Generation implements FarServing.Generator {
		@Override
		public boolean request(FarServing.Dimension dimension, int chunkX, int chunkZ) {
			FarGenerationDriver driver = generationDriver;
			ResourceKey<Level> key = keys.get(dimension);
			// a dimension that has closed: say yes and let the chunk be forgotten
			return driver == null || key == null || driver.request(key, chunkX, chunkZ);
		}

		@Override
		public int pending() {
			FarGenerationDriver driver = generationDriver;
			return driver != null ? driver.pending() : Integer.MAX_VALUE;
		}
	}

	// ---- the game's events, all on the server's thread

	private static void onAboutToStart(ServerAboutToStartEvent event) {
		FarServer started = new FarServer(event.getServer());
		current = started;
		FarPayloads.serverReceiver = started::receive;
		LOGGER.info("Far terrain {} (reach {} blocks, {} KiB/s a player, underground {})", started.limits.enabled() ? "on" : "off",
			started.limits.maxDistance(), started.limits.bytesPerSecond() / 1024, started.limits.sendUnderground() ? "sent" : "not sent");
	}

	/**
	 * NeoForge has reloaded a config file that was changed while the game runs, on a thread of its own: if it is ours,
	 * serving takes the new limits on the server's next tick (review FS4).
	 */
	private static void onConfigReloaded(ModConfigEvent.Reloading event) {
		if (event.getConfig().getSpec() == FarServerConfig.SPEC)
			configReloaded = true;
	}

	private static void onStopped(ServerStoppedEvent event) {
		FarServer running = current;
		if (running == null)
			return;
		current = null;
		running.stop();
	}

	private static void onTick(ServerTickEvent.Post event) {
		FarServer running = current;
		if (running == null || !running.limits.enabled())
			return;
		if (configReloaded) {
			configReloaded = false;
			FarServerLimits live = running.limits.reloaded(FarServerConfig.limits());
			running.serving.limits(live);
			LOGGER.info("Far terrain: the server's settings were reloaded (reach {} blocks, {} KiB/s a player)", live.maxDistance(), live.bytesPerSecond() / 1024);
		}
		boolean permissions = running.server.getTickCount() % 20 == 0;
		for (ServerPlayer player : running.server.getPlayerList().getPlayers()) {
			Open open = running.open(player.serverLevel());
			running.serving.position(player.getUUID(), open != null ? open.dimension : null, player.getBlockX(), player.getBlockZ());
			if (permissions)
				running.serving.mayGenerate(player.getUUID(), mayGenerate(player));
		}
		running.serving.tick();
		if (chunkCapture != null)
			running.pending.tick(running.captures);
	}

	private static void onLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
		FarServer running = current;
		if (running == null || !(event.getEntity() instanceof ServerPlayer player))
			return;
		// the connection outlives the player object, which is replaced when the player respawns
		ServerGamePacketListenerImpl connection = player.connection;
		Open open = running.open(player.serverLevel());
		running.serving.join(player.getUUID(), message -> send(connection, message), open != null ? open.dimension : null, player.getBlockX(),
			player.getBlockZ());
		running.serving.mayGenerate(player.getUUID(), mayGenerate(player));
	}

	private static boolean mayGenerate(ServerPlayer player) {
		try {
			return PermissionAPI.getPermission(player, GENERATE);
		} catch (RuntimeException e) {
			// a permissions mod that fails, or a node it never heard of: the owner's level decides, as with none
			return player.hasPermissions(FarServerConfig.GENERATION_PERMISSION_LEVEL.get());
		}
	}

	private static void send(ServerGamePacketListenerImpl connection, CustomPacketPayload message) {
		try {
			connection.send(message);
		} catch (RuntimeException e) {
			// the player has gone, or their client never had the channel: either way there is nobody to tell
			LOGGER.debug("Far terrain: a message could not be sent", e);
		}
	}

	private static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		FarServer running = current;
		if (running != null)
			running.serving.leave(event.getEntity().getUUID());
	}

	/**
	 * A chunk the game has saved: it has changed since it was last saved, and is captured once it has been left alone a
	 * while (FG5). The save the game makes of a chunk it is unloading comes after the unload, and is not waited on.
	 */
	private static void onChunkSaved(ChunkDataEvent.Save event) {
		capture(event.getLevel(), event.getChunk(), false);
	}

	/** A chunk the game is letting go of: if it is waiting for its quiet period, it is captured now, before it is gone. */
	private static void onChunkUnloaded(ChunkEvent.Unload event) {
		FarServer running = current;
		if (running == null || chunkCapture == null || !(event.getLevel() instanceof ServerLevel level))
			return;
		try {
			running.pending.unloaded(running.captures, level.dimension(), event.getChunk().getPos().toLong(), event.getChunk());
		} catch (RuntimeException e) {
			// never let far terrain break the unloading of a chunk
			if (running.captureFailures++ % 1000 == 0)
				LOGGER.error("Far terrain: capturing chunk {} as it unloaded failed ({} failures so far)", event.getChunk().getPos(), running.captureFailures, e);
		}
	}

	/** A chunk loaded from disk that the store has never seen, or knows only roughly: worlds that existed before the mod fill in as they are visited. */
	private static void onChunkLoaded(ChunkEvent.Load event) {
		FarServer running = current;
		if (running != null && event.getLevel() instanceof ServerLevel)
			running.pending.loaded();
		capture(event.getLevel(), event.getChunk(), true);
	}

	/**
	 * @param loading whether the chunk is being loaded (captured now, if the store lacks it) rather than saved (captured
	 *                once it has gone quiet)
	 */
	private static void capture(LevelAccessor level, ChunkAccess chunk, boolean loading) {
		FarServer running = current;
		FarChunkCapture capture = chunkCapture;
		if (running == null || !(level instanceof ServerLevel serverLevel) || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.FULL))
			return;
		// (not even marked to be captured later, in a dimension whose far terrain is not kept: it would be tried again for ever)
		if (!FarServerLimits.keeps(serverLevel.dimensionType().hasSkyLight(), serverLevel.dimension() == net.minecraft.world.level.Level.END))
			return;
		if (capture == null) {
			running.pending.mark(serverLevel.dimension(), chunk.getPos().toLong());
			return;
		}
		if (running.open(serverLevel) == null)
			return;
		long pos = chunk.getPos().toLong();
		if (!loading) {
			running.pending.saved(serverLevel.dimension(), pos);
			return;
		}
		try {
			running.pending.offer(running.captures, serverLevel.dimension(), pos, chunk, true);
		} catch (RuntimeException e) {
			// never let far terrain break the saving of a chunk; and never fill the log with one fault
			if (running.captureFailures++ % 1000 == 0)
				LOGGER.error("Far terrain: capturing chunk {} failed ({} failures so far)", chunk.getPos(), running.captureFailures, e);
			running.pending.mark(serverLevel.dimension(), chunk.getPos().toLong());
		}
	}

	private static void onLevelUnloaded(LevelEvent.Unload event) {
		FarServer running = current;
		if (running != null && event.getLevel() instanceof ServerLevel level)
			running.close(level.dimension());
	}
}
