package com.comedymonkey.aetheris.integration.far.capture;

import java.util.Set;

import javax.annotation.Nullable;

import com.comedymonkey.aetheris.far.FarTile;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a server's palette entries stand for, so that a client can colour the server's tiles again from its own
 * textures (review FS1; see {@link TileRecolour}).
 * <p>
 * A tile keeps only colours, and the store keeps only tiles, so a tile read from disk cannot say which blocks its
 * palette was made from. But a palette entry is made from a block and a biome by the server's own materials, and a
 * coarser tile's entries are its children's (the reducer makes no new materials), so the server can answer for an
 * entry instead of for a tile: this keeps, for each entry it has seen, the identities (block state and biome, as the
 * game's registry numbers that a server and its clients share) it has seen it made from.
 * <p>
 * Several blocks can make one entry where the colours are coarse (a dedicated server's map colours give stone,
 * andesite and cobblestone one grey), and the tile cannot tell which it was. Each entry therefore names the identity
 * it has been seen made from most, by the number of runs in the tiles captured: in practice the block that is most of
 * the ground. Before anything is captured, {@link #prime} has every entry the materials can make known, each block's
 * own, with the commonest natural blocks put first; a tile read from disk from an earlier run is then answered too.
 * <p>
 * Safe from any thread. Bounded: at most {@link #MOST_ENTRIES} entries, and {@link #MOST_EACH} identities for each.
 * Registry numbers mean nothing after the server stops, so nothing here is kept.
 */
public final class PaletteIdentities {
	static final int MOST_ENTRIES = 1 << 16, MOST_EACH = 8;

	/** Blocks put first when entries are primed: those most of the natural ground is made of. */
	private static final Set<Block> COMMON = Set.of(Blocks.STONE, Blocks.DEEPSLATE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.SAND, Blocks.RED_SAND,
		Blocks.GRAVEL, Blocks.WATER, Blocks.LAVA, Blocks.SNOW_BLOCK, Blocks.SNOW, Blocks.ICE, Blocks.PACKED_ICE, Blocks.SANDSTONE, Blocks.TERRACOTTA,
		Blocks.CLAY, Blocks.MUD, Blocks.PODZOL, Blocks.MYCELIUM, Blocks.MOSS_BLOCK, Blocks.OAK_LEAVES, Blocks.SPRUCE_LEAVES, Blocks.BIRCH_LEAVES,
		Blocks.JUNGLE_LEAVES, Blocks.ACACIA_LEAVES, Blocks.DARK_OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.CHERRY_LEAVES, Blocks.OAK_LOG,
		Blocks.SPRUCE_LOG, Blocks.BIRCH_LOG, Blocks.NETHERRACK, Blocks.END_STONE);

	/** The identities one entry has been seen made from, with how often, and the one seen most. */
	private static final class Seen {
		final long[] identities = new long[MOST_EACH], weights = new long[MOST_EACH];
		int count;
		long leader;
		long leaderWeight = -1;

		void add(long identity, long weight) {
			int at = 0;
			while (at < count && identities[at] != identity)
				at++;
			if (at == count) {
				if (count == MOST_EACH)
					return;
				identities[count++] = identity;
			}
			weights[at] += weight;
			// strictly more: of two seen as often, the one named first stays, so the answer does not flicker
			if (weights[at] > leaderWeight || identities[at] == leader) {
				leader = identity;
				leaderWeight = weights[at];
			}
		}
	}

	private final Long2ObjectOpenHashMap<Seen> byEntry = new Long2ObjectOpenHashMap<>();

	/**
	 * A tile just built, with what each of its palette entries was made from ({@link ChunkTiles#identities}).
	 *
	 * @param identities one for each palette entry, in the palette's order
	 */
	public void record(FarTile tile, long[] identities) {
		int materials = tile.materialCount();
		if (identities == null || identities.length != materials)
			return;
		int[] runs = new int[materials];
		for (int i = 0; i < tile.runCount(); i++)
			runs[FarTile.materialOf(tile.run(i))]++;
		synchronized (this) {
			for (int i = 0; i < materials; i++)
				if (identities[i] != 0)
					add(tile.material(i), identities[i], runs[i]);
		}
	}

	/** One entry and what it is made from, seen this often. */
	public synchronized void add(long entry, long identity, long weight) {
		Seen seen = byEntry.get(entry);
		if (seen == null) {
			if (byEntry.size() >= MOST_ENTRIES)
				return;
			byEntry.put(entry, seen = new Seen());
		}
		seen.add(identity, weight);
	}

	/** What an entry stands for (TileRecolour.identity), or 0 for an entry this has not seen. */
	public synchronized long identity(long entry) {
		Seen seen = byEntry.get(entry);
		return seen == null ? 0 : seen.leader;
	}

	public synchronized int size() {
		return byEntry.size();
	}

	/**
	 * Makes known every entry these materials can make, each with the block it is made from, before any is captured: so
	 * that a tile from disk, which may have been captured in an earlier run, is answered too. Blocks most of the natural
	 * ground is made of are put first; what is captured counts for more. Takes a while (every block state is looked at
	 * once): not for the server's thread.
	 *
	 * @param biomes the game's biomes, for the materials a biome colours; null leaves those out
	 */
	public void prime(Iterable<BlockState> states, FarMaterials materials, @Nullable Registry<Biome> biomes) {
		java.util.List<Holder.Reference<Biome>> every = biomes == null ? java.util.List.of() : biomes.holders().toList();
		for (BlockState state : states) {
			int token = materials.token(state);
			if (token == 0)
				continue;
			int material = TileBuilder.materialOf(token);
			BlockState from = materials.state(material);
			int stateId = Block.getId(from);
			long weight = COMMON.contains(from.getBlock()) ? 1 : 0;
			if ((token & TileBuilder.TINTED) == 0)
				add(materials.material(material, -1), TileRecolour.identity(stateId, -1), weight);
			else if (biomes != null)
				for (Holder.Reference<Biome> biome : every)
					add(materials.material(material, materials.biomeIndex(biome)), TileRecolour.identity(stateId, biomes.getId(biome.value())), weight);
		}
	}
}
