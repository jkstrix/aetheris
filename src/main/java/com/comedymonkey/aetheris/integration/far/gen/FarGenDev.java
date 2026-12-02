package com.comedymonkey.aetheris.integration.far.gen;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.integration.far.capture.ChunkCapture;
import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.MapColours;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * A measuring run for far terrain generation, for development: with {@code -Daetheris.farGenTest=<radius>} the
 * server (the one inside a singleplayer game, or a dedicated one) makes the tiles of every chunk within that many
 * chunks of each player, keeps none of them, and writes to the log every ten seconds how many a second it is making
 * by each way, what the server's tick is doing, and what capture costs a chunk. Those are the numbers this piece could
 * not measure without the game.
 * <p>
 * It stands alone: its own workers, its own count of what has been made, map colours. It does nothing unless the
 * property is set. The chunks it has the game generate are real and are saved in the world, so use a throwaway world.
 */
public final class FarGenDev {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final Integer RADIUS = Integer.getInteger("aetheris.farGenTest");

	private static ChunkCapture capture;
	private static FarGeneration generation;
	private static final Set<Long> made = ConcurrentHashMap.newKeySet();
	private static final AtomicLong runs = new AtomicLong(), materials = new AtomicLong();
	private static int ticks;

	private FarGenDev() {}

	/** Called once as the mod is constructed, on either side, by AetherisCommon when the property is set (by name: this class is a dev run's only). */
	public static void install() {
		if (RADIUS == null)
			return;
		NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
			capture = new ChunkCapture("gen test", Math.max(1, Runtime.getRuntime().availableProcessors() / 4), 64, new FarMaterials(MapColours.INSTANCE));
			generation = new FarGeneration(event.getServer(), capture, new FarGeneration.Output() {
				@Override
				public int kind(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
					return made.contains(key(dimension, chunkX, chunkZ)) ? FarTile.KIND_GENERATED : -1;
				}

				@Override
				public void take(ResourceKey<Level> dimension, FarTile tile, long[] identities) {
					made.add(key(dimension, tile.key().x(), tile.key().z()));
					runs.addAndGet(tile.runCount());
					materials.addAndGet(tile.materialCount());
				}
			}, FarGeneration.Settings.defaults());
			ticks = 0;
			LOGGER.info("Far generation test: every chunk within {} chunks of each player", RADIUS);
		});
		NeoForge.EVENT_BUS.addListener((ServerTickEvent.Pre event) -> {
			if (generation != null)
				generation.beforeTick();
		});
		NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> {
			if (generation == null)
				return;
			// asked again every two seconds: what the queue had no room for the last time gets in as it empties
			if (ticks++ % 40 == 0)
				for (ServerPlayer player : event.getServer().getPlayerList().getPlayers())
					ask(player);
			generation.afterTick();
			if (ticks % 200 == 0) {
				long tiles = Math.max(1, made.size());
				LOGGER.info("{}", generation.progress());
				LOGGER.info("{}; {} tiles, {} runs and {} materials a tile", capture.stats(), made.size(),
					String.format(java.util.Locale.ROOT, "%.1f", (double) runs.get() / tiles),
					String.format(java.util.Locale.ROOT, "%.1f", (double) materials.get() / tiles));
			}
		});
		NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> {
			if (generation == null)
				return;
			LOGGER.info("Far generation test ends: {}", generation.progress());
			LOGGER.info("{}", capture.stats());
			generation.close();
			capture.close();
			generation = null;
			capture = null;
			made.clear();
		});
	}

	/** Asks for the chunks around a player that have not been made, nearest rings first, until the queue is full. */
	private static void ask(ServerPlayer player) {
		ResourceKey<Level> dimension = player.serverLevel().dimension();
		ChunkPos centre = player.chunkPosition();
		for (int ring = 0; ring <= RADIUS; ring++)
			for (int dz = -ring; dz <= ring; dz++)
				for (int dx = -ring; dx <= ring; dx += Math.abs(dz) == ring ? 1 : Math.max(1, 2 * ring))
					if (!made.contains(key(dimension, centre.x + dx, centre.z + dz)) && !generation.request(dimension, centre.x + dx, centre.z + dz)
						&& generation.progress().waiting() >= FarGeneration.Settings.defaults().queueCapacity())
						return;
	}

	private static Long key(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
		return GenQueue.pack(chunkX, chunkZ) ^ (long) dimension.location().hashCode() * 0x9E3779B97F4A7C15L;
	}
}
