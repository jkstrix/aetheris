package com.comedymonkey.aetheris.integration.far.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarTileCodec;
import com.comedymonkey.aetheris.integration.far.net.FarPayloads;
import com.comedymonkey.aetheris.integration.far.net.FarProtocol;
import com.comedymonkey.aetheris.integration.far.net.FarTesting;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * What serving costs, measured without a game: run with the environment variable AETHERIS_MEASURE=1. Nothing is
 * asserted. The numbers are of made-up tiles (a surface run and three dark runs below it in every column) on the
 * machine it runs on, with the store a map in memory; docs/phases/05-own-far-terrain-server.md records one run.
 * What they leave out is everything the game adds: the real store's disk, the connection, the other end.
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class FarServingMeasurements {
	private static final int PLAYERS = 50;

	/** A store that is a map and counts its reads, with none of the record-keeping the tests' one does. */
	private static FarServing.Dimension dimension(Map<FarTileKey, FarTile> held, AtomicLong reads, long cacheBytes) {
		return new FarServing.Dimension("minecraft:overworld", new FarServing.Tiles() {
			@Override
			public CompletableFuture<FarTile> request(FarTileKey key) {
				reads.incrementAndGet();
				return CompletableFuture.completedFuture(held.get(key));
			}

			@Override
			public int kind(FarTileKey key) {
				FarTile tile = held.get(key);
				return tile == null ? -1 : tile.kind();
			}
		}, true, cacheBytes);
	}

	@Test
	void measure() throws Exception {
		Map<FarTileKey, FarTile> held = new ConcurrentHashMap<>();
		List<FarTile> tiles = new ArrayList<>();
		for (int z = -32; z < 32; z++)
			for (int x = -32; x < 32; x++) {
				FarTile tile = FarTesting.tile(new FarTileKey(0, x, z), 1, FarTile.KIND_SEEN, 3, x * 7919L + z);
				tiles.add(tile);
				held.put(tile.key(), tile);
			}

		// ---- the work done for one tile on an encoding thread
		long bytes = 0, kept = 0;
		for (int warm = 0; warm < 3; warm++) {
			long start = System.nanoTime();
			for (FarTile tile : tiles)
				kept += UndergroundFilter.strip(tile, 16).runCount();
			long strip = System.nanoTime() - start;
			start = System.nanoTime();
			bytes = 0;
			for (FarTile tile : tiles)
				bytes += FarTileCodec.encode(tile).length;
			long encode = System.nanoTime() - start;
			start = System.nanoTime();
			long stripped = 0;
			for (FarTile tile : tiles)
				stripped += FarTileCodec.encode(UndergroundFilter.strip(tile, 16)).length;
			long both = System.nanoTime() - start;
			if (warm == 2)
				System.out.printf("one tile (4 runs a column): strip underground %.1f us (%d runs kept), encode %.1f us (%d bytes), both %.1f us (%d bytes)%n",
					strip / 1e3 / tiles.size(), kept / 3 / tiles.size(), encode / 1e3 / tiles.size(), bytes / tiles.size(), both / 1e3 / tiles.size(),
					stripped / tiles.size());
		}

		// ---- the whole path: fifty players each asking for all 4096 tiles, real threads, every message written to a buffer
		for (boolean cached : new boolean[] { false, true }) {
			FarServerLimits limits = new FarServerLimits(true, 100_000, Integer.MAX_VALUE / 2, 1024, 8192, 8, 100, false, 0, 16, 1, 40, false, 16,
				cached ? 64L << 20 : 0, 0, 0);
			ExecutorService pump = Executors.newSingleThreadExecutor(), encoders = Executors.newFixedThreadPool(2);
			FarServing serving = new FarServing(limits, UUID.randomUUID(), pump, encoders);
			AtomicLong reads = new AtomicLong();
			FarServing.Dimension overworld = dimension(held, reads, limits.cacheBytes());
			AtomicLong sentTiles = new AtomicLong(), sentBytes = new AtomicLong(), messages = new AtomicLong();
			List<UUID> players = new ArrayList<>();
			int[] sessions = new int[PLAYERS];
			for (int p = 0; p < PLAYERS; p++) {
				UUID player = UUID.randomUUID();
				players.add(player);
				int index = p;
				serving.join(player, message -> {
					if (message instanceof FarPayloads.Welcome welcome) {
						sessions[index] = welcome.session();
						return;
					}
					// what the connection would do with it: write it into a pooled buffer
					ByteBuf buffer = PooledByteBufAllocator.DEFAULT.buffer();
					write(new FriendlyByteBuf(buffer), message);
					sentBytes.addAndGet(buffer.readableBytes());
					buffer.release();
					messages.incrementAndGet();
					if (message instanceof FarPayloads.Tiles whole)
						sentTiles.addAndGet(whole.count());
				}, overworld, 0, 0);
				serving.hello(player, new FarPayloads.Hello(1, 1, 0));
			}
			long start = System.nanoTime();
			long wanted = (long) PLAYERS * tiles.size();
			int[] next = new int[PLAYERS];
			long tickNanos = 0, ticks = 0;
			while (sentTiles.get() < wanted) {
				// each player asks for the next thousand when its queue is empty, as a client would
				for (int p = 0; p < PLAYERS; p++) {
					if (next[p] >= tiles.size() || serving.counts(players.get(p))[0] > 0)
						continue;
					int count = Math.min(1024, tiles.size() - next[p]);
					long[] keys = new long[count], haves = new long[count];
					for (int i = 0; i < count; i++) {
						keys[i] = FarProtocol.pack(tiles.get(next[p] + i).key());
						haves[i] = FarProtocol.HAVE_NOTHING;
					}
					serving.request(players.get(p), new FarPayloads.Request(sessions[p], keys, haves, count));
					next[p] += count;
				}
				long tickStart = System.nanoTime();
				serving.tick();
				tickNanos += System.nanoTime() - tickStart;
				ticks++;
				Thread.sleep(1);
			}
			double seconds = (System.nanoTime() - start) / 1e9;
			System.out.printf("%d players x %d tiles, encoded-tile cache %s: %.0f tiles/s, %.1f MiB/s, %d messages, %d store reads; tick() %.1f us average%n",
				PLAYERS, tiles.size(), cached ? "on" : "off", wanted / seconds, sentBytes.get() / seconds / (1 << 20), messages.get(), reads.get(),
				tickNanos / 1e3 / ticks);

			// ---- what the server thread and a store thread pay with fifty players each subscribed to 4096 tiles
			long tickStart = System.nanoTime();
			for (int i = 0; i < 2000; i++)
				serving.tick();
			double idleTick = (System.nanoTime() - tickStart) / 1e3 / 2000;
			long changeStart = System.nanoTime();
			for (int round = 0; round < 10; round++)
				for (FarTile tile : tiles)
					serving.changed(overworld, tile.key());
			double changed = (System.nanoTime() - changeStart) / 1e3 / (10.0 * tiles.size());
			System.out.printf("   idle tick() with %d subscriptions: %.1f us (includes the once-a-second prune); one changed(): %.2f us%n",
				PLAYERS * tiles.size(), idleTick, changed);
			serving.close();
			pump.shutdown();
			encoders.shutdown();
			encoders.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	private static void write(FriendlyByteBuf out, CustomPacketPayload message) {
		if (message instanceof FarPayloads.Tiles tiles)
			FarPayloads.Tiles.CODEC.encode(out, tiles);
		else if (message instanceof FarPayloads.Part part)
			FarPayloads.Part.CODEC.encode(out, part);
		else if (message instanceof FarPayloads.Status status)
			FarPayloads.Status.CODEC.encode(out, status);
		else
			throw new IllegalArgumentException(message.getClass().getName());
	}
}
