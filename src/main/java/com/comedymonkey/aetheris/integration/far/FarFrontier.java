package com.comedymonkey.aetheris.integration.far;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.store.FarStore;
import com.comedymonkey.aetheris.integration.far.gen.FarGenServer;
import com.comedymonkey.aetheris.integration.far.server.FarServer;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * In singleplayer, asks for the ground round the player that nobody has visited to be made, out to as far as the
 * player's far terrain reaches.
 * <p>
 * On a server with players connecting over a network, it is their requests for tiles that set generation going
 * (FarServing). In singleplayer the client reads the store of its own server directly and sends no requests, so
 * without this the store would only ever hold chunks the game had loaded for its own reasons, and far terrain would
 * stop where the player had been.
 * <p>
 * It walks outward from the player, nearest chunks first, a few hundred a tick, asking generation for each chunk the
 * store has no tile for or only a rough one, and never keeps more waiting than generation can take. Generation itself decides how fast the
 * chunks are made, by how long the server's ticks are taking.
 */
public final class FarFrontier {
	/** How many chunks may be waiting on generation because of this at once. */
	private static final int WAITING = 2048;
	/** How many chunks are looked at a tick. Looking is a question to the store's memory and nothing more. */
	private static final int LOOKED_AT_A_TICK = 4096;
	/** After a walk reaches the end, how many ticks pass before the next: what failed or was refused gets another go. */
	private static final int REST_TICKS = 200;

	private static volatile int reachChunks;

	private static long[] ring = new long[0];
	private static int ringReach = -1, at, restUntil, ticks;
	private static int centreX = Integer.MIN_VALUE, centreZ;
	private static ResourceKey<Level> centreDimension;

	private FarFrontier() {}

	/** To be called once, from the mod's common entry class. */
	public static void install() {
		NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> tick(event.getServer()));
	}

	/**
	 * How far out the player's far terrain reaches, in chunks; 0 for none (and so for no generation on this account).
	 * Set by the client's side, from the player's setting. Any thread.
	 */
	public static void reach(int chunks) {
		reachChunks = Math.max(0, Math.min(chunks, 256));
	}

	private static void tick(MinecraftServer server) {
		ticks++;
		int reach = reachChunks;
		if (reach <= 0 || !server.isSingleplayer() || server.getPlayerList().getPlayers().isEmpty())
			return;
		ServerPlayer player = server.getPlayerList().getPlayers().get(0);
		ResourceKey<Level> dimension = player.serverLevel().dimension();
		FarStore store = FarServer.store(dimension);
		if (store == null)
			return;
		int x = player.chunkPosition().x, z = player.chunkPosition().z;
		// begun again when the player has gone somewhere else: what is nearest has changed
		if (dimension != centreDimension || Math.abs(x - centreX) >= 4 || Math.abs(z - centreZ) >= 4 || reach != ringReach) {
			if (reach != ringReach) {
				ring = ring(reach);
				ringReach = reach;
			}
			centreDimension = dimension;
			centreX = x;
			centreZ = z;
			at = 0;
			restUntil = 0;
		}
		if (at >= ring.length) {
			if (restUntil == 0)
				restUntil = ticks + REST_TICKS;
			if (ticks < restUntil)
				return;
			at = 0;
			restUntil = 0;
		}
		for (int looked = 0; looked < LOOKED_AT_A_TICK && at < ring.length; looked++) {
			int chunkX = centreX + (int) (ring[at] >> 32), chunkZ = centreZ + (int) ring[at];
			// (a chunk known only roughly is asked for as well: generation makes the real chunk of it and no second rough tile)
			if (store.kind(new FarTileKey(0, chunkX, chunkZ)) < FarTile.KIND_GENERATED) {
				// (whether this one was taken or was already waiting cannot be told apart, so the count is what holds the walk back)
				if (FarGenServer.pending() >= WAITING)
					return;
				FarGenServer.request(dimension, chunkX, chunkZ);
			}
			at++;
		}
	}

	/**
	 * Every chunk within reach, as an offset from the centre (x in the high half, z in the low), nearest first. Serving
	 * walks the same rings round players on a server (FarServing, review FS2).
	 */
	public static long[] ring(int reach) {
		long[] offsets = new long[(2 * reach + 1) * (2 * reach + 1)];
		int count = 0;
		for (int z = -reach; z <= reach; z++)
			for (int x = -reach; x <= reach; x++)
				if (x * x + z * z <= reach * reach)
					// the distance above the offset, so that sorting the numbers sorts by distance
					offsets[count++] = (long) (x * x + z * z) << 40 | (long) (x + 512) << 20 | (z + 512);
		java.util.Arrays.sort(offsets, 0, count);
		long[] ring = new long[count];
		for (int i = 0; i < count; i++) {
			long x = (offsets[i] >> 20 & 0xFFFFF) - 512, z = (offsets[i] & 0xFFFFF) - 512;
			ring[i] = x << 32 | z & 0xFFFFFFFFL;
		}
		return ring;
	}
}
