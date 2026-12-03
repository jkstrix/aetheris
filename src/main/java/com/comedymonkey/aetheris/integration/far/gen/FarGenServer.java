package com.comedymonkey.aetheris.integration.far.gen;

import java.util.function.Function;
import java.util.function.Supplier;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.FarTileSink;
import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.capture.ChunkCapture;
import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.PaletteIdentities;
import com.comedymonkey.aetheris.integration.far.capture.PaletteNames;
import com.comedymonkey.aetheris.integration.far.capture.SablePlots;
import com.comedymonkey.aetheris.integration.far.server.FarServer;
import com.comedymonkey.aetheris.integration.far.server.FarServerConfig;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Capture and generation as one running thing on a server, for whoever serves far terrain to drive: made when the
 * server has started, ticked with the server, closed as it stops. Works the same on a dedicated server and on the
 * server inside a singleplayer game. Client classes are not touched here.
 * <p>
 * One set of worker threads serves both the chunks the server has loaded ({@link #capture}) and the chunks made for
 * far terrain ({@link #request}). Tiles go to the store of their dimension.
 * <p>
 * Until the materials are there nothing is made, and requests and chunks offered are turned away: in a singleplayer
 * game the materials are the client's, read from its textures once it is in the world, and tiles made before that
 * would keep a server's plain map colours for good.
 */
public final class FarGenServer {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** Chunks that may wait for a worker: loaded chunks being captured and generated ones together. */
	private static final int WAITING_LIMIT = 64;

	private static Function<ResourceKey<Level>, FarStore> stores;
	private static Supplier<FarMaterials> materials;
	private static Supplier<PaletteNames> names;
	private static volatile ChunkCapture capture;
	private static volatile FarGeneration generation;
	/** What this server's palette entries stand for, gathered from what it captures and generates (review FS1). */
	private static final PaletteIdentities IDENTITIES = new PaletteIdentities();
	private static int ticks;
	/**
	 * Whether, when the materials change (a resource reload in a singleplayer game), the chunks loaded round the players
	 * are captured again with the new colours (open item FG1; FarServer.recaptureLoaded). On by default;
	 * {@code -Daetheris.farRecaptureOnReload=false} leaves them as they were until each is next saved. Read once.
	 */
	static final boolean RECAPTURE_ON_RELOAD = Boolean.parseBoolean(System.getProperty("aetheris.farRecaptureOnReload", "true"));

	private FarGenServer() {}

	/**
	 * Called once, as the mod is constructed, on a client and on a dedicated server alike.
	 *
	 * @param stores    a dimension's store, or null if far terrain is not kept for it. Called from the server thread and
	 *                  from workers, so it must be safe from any thread and no more than a look-up
	 * @param materials what blocks are to far terrain; asked on the server thread about once a second. Null from it means
	 *                  not ready yet. A dedicated server gives one FarMaterials over MapColours; a client gives its own
	 *                  texture materials (ClientFarCapture::materials), and a different one after a resource reload
	 * @param names     where what the palette entries of tiles made from now on stand for is kept by name (PaletteNames),
	 *                  so that the client can colour them again after its textures change; null from it for nowhere, as
	 *                  on a dedicated server, whose map colours never change
	 */
	public static void install(Function<ResourceKey<Level>, FarStore> stores, Supplier<FarMaterials> materials, Supplier<PaletteNames> names) {
		FarGenServer.stores = stores;
		FarGenServer.materials = materials;
		FarGenServer.names = names;
		NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> ticks = 0);
		NeoForge.EVENT_BUS.addListener((ServerTickEvent.Pre event) -> {
			FarGeneration running = generation;
			if (running != null)
				running.beforeTick();
		});
		NeoForge.EVENT_BUS.addListener(FarGenServer::ticked);
		NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> {
			FarServer.flushPendingCaptures();
			FarGeneration running = generation;
			ChunkCapture workers = capture;
			generation = null;
			capture = null;
			if (running != null)
				running.close();
			if (workers != null)
				workers.close();
		});
	}

	private static void ticked(ServerTickEvent.Post event) {
		if (ticks++ % 20 == 0) {
			FarMaterials now = materials.get();
			if (now != null && capture == null) {
				ChunkCapture workers = new ChunkCapture("server", workerThreads(), WAITING_LIMIT, now);
				workers.setIdentities(IDENTITIES);
				// in a singleplayer game, where the client's textures colour the tiles, what they stand for is kept by name
				workers.setNames(names.get());
				prime(now, event.getServer());
				capture = workers;
				generation = new FarGeneration(event.getServer(), workers, new FarGeneration.Output() {
					@Override
					public int kind(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
						FarStore store = stores.apply(dimension);
						// no store: said to be held, so that nothing is made for it
						return store == null ? FarTile.KIND_SEEN : store.kind(new FarTileKey(0, chunkX, chunkZ));
					}

					@Override
					public void take(ResourceKey<Level> dimension, FarTile tile, long[] identities) {
						FarStore store = stores.apply(dimension);
						if (store != null)
							store.accept(tile);
					}
				}, FarServerConfig.generationSettings());
			} else if (now != null && capture.materials() != now) {
				capture.setMaterials(now);
				// other colours make other entries; those of the colours before stay known, for the tiles made with them
				prime(now, event.getServer());
				// and the chunks round the players are made again with the new colours (FG1)
				if (RECAPTURE_ON_RELOAD)
					FarServer.recaptureLoaded();
			}
		}
		FarGeneration running = generation;
		if (running != null)
			running.afterTick();
	}

	/**
	 * What this server's palette entries stand for (review FS1): what serving tells clients that colour tiles again from
	 * their own textures. Any thread.
	 */
	public static PaletteIdentities identities() {
		return IDENTITIES;
	}

	/** Makes every entry these materials can make known, on a thread of its own: every block state is looked at once. */
	private static void prime(FarMaterials materials, MinecraftServer server) {
		Registry<Biome> biomes = server.registryAccess().registryOrThrow(Registries.BIOME);
		Thread thread = new Thread(() -> {
			try {
				IDENTITIES.prime(Block.BLOCK_STATE_REGISTRY, materials, biomes);
			} catch (RuntimeException e) {
				// what is captured is still gathered; only tiles from disk go uncoloured until then
				LOGGER.warn("Far terrain: could not list what palette entries stand for", e);
			}
		}, "Aetheris far palette");
		thread.setDaemon(true);
		thread.setPriority(Thread.NORM_PRIORITY - 1);
		thread.start();
	}

	/**
	 * Asks for a chunk nobody is near to be made into a tile and put in its dimension's store. Any thread.
	 *
	 * @return false if the request was not taken: nothing is running yet, the queue is full, or the chunk is already
	 *         waiting or in work
	 */
	public static boolean request(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
		FarGeneration running = generation;
		return running != null && running.request(dimension, chunkX, chunkZ);
	}

	/** How many chunks asked for are neither made nor given up on. Any thread. */
	public static int pending() {
		FarGeneration running = generation;
		return running == null ? 0 : running.pending();
	}

	/**
	 * Captures a chunk the server has loaded, as {@link FarTile#KIND_SEEN}. Server thread. Sable's plot chunks are
	 * turned away.
	 *
	 * @return false if nothing was done: nothing is running yet, the workers are full, the chunk's light is not worked
	 *         out, or it is not terrain
	 */
	public static boolean capture(ServerLevel level, ChunkAccess chunk, FarTileSink sink) {
		ChunkCapture workers = capture;
		return workers != null && !SablePlots.isPlot(level, chunk.getPos().x, chunk.getPos().z) && workers.capture(level, chunk, FarTile.KIND_SEEN, sink);
	}

	/** What generation is doing, or null while nothing is running. Any thread. */
	public static FarGeneration.Progress progress() {
		FarGeneration running = generation;
		return running == null ? null : running.progress();
	}

	/** What capture has cost on this server so far, or null while nothing is running. Any thread. */
	public static ChunkCapture.Stats captureStats() {
		ChunkCapture workers = capture;
		return workers == null ? null : workers.stats();
	}

	/** Whether capture would refuse another chunk right now. Server thread. */
	public static boolean captureSaturated() {
		ChunkCapture workers = capture;
		return workers != null && workers.saturated();
	}

	/** Stops generation starting new work, or lets it again. Any thread. */
	public static void setPaused(boolean paused) {
		FarGeneration running = generation;
		if (running != null)
			running.setPaused(paused);
	}

	/** A quarter of the machine's threads, at least one and at most four: world generation itself runs on the game's own. */
	private static int workerThreads() {
		return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 4));
	}
}
