package com.comedymonkey.aetheris.integration.far.capture;

import com.comedymonkey.aetheris.far.FarTile;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Colours a tile again from what its palette entries stand for.
 * <p>
 * A dedicated server has no textures, so the tiles it makes are coloured from the game's map colours
 * ({@link MapColours}). A tile's palette is colours only, and by itself cannot be coloured better later. So capture
 * can hand out, beside each tile, one number for each palette entry saying which block state and biome it stands for
 * ({@link ChunkTiles#identities}). Sent along with the tile, they let the client put its own texture colours in the
 * palette before the tile goes into its store. The tile itself, and the contract, are unchanged; a client that does
 * not get the numbers, or has no textures either, draws the map colours.
 * <p>
 * The numbers are the game's own registry numbers for the block state and the biome. A server and the clients joined
 * to it agree on those (chunks are sent with them), but they mean nothing after the connection ends, so they are for
 * sending, not for keeping.
 */
public final class TileRecolour {
	private TileRecolour() {}

	/** @param biomeId the biome's number in its registry, or -1 for a material no biome colours */
	public static long identity(int stateId, int biomeId) {
		return (long) (biomeId + 1) << 32 | stateId & 0xFFFFFFFFL;
	}

	public static int stateId(long identity) {
		return (int) identity;
	}

	public static int biomeId(long identity) {
		return (int) (identity >>> 32) - 1;
	}

	/**
	 * The same tile with its palette's colours, flags and light taken afresh from these materials.
	 *
	 * @param identities one for each palette entry, as made by {@link ChunkTiles#identities} on the other side
	 * @throws IllegalArgumentException if there is not one identity for each palette entry
	 */
	public static FarTile recolour(FarTile tile, long[] identities, FarMaterials materials, Registry<Biome> biomeRegistry) {
		return recolour(tile, identities, materials, biomeRegistry, null);
	}

	/**
	 * As {@link #recolour(FarTile, long[], FarMaterials, Registry)}, keeping what each new entry was made from in names
	 * as well (null for not), so that the tile can be coloured again once it is stored.
	 */
	public static FarTile recolour(FarTile tile, long[] identities, FarMaterials materials, Registry<Biome> biomeRegistry, PaletteNames names) {
		if (identities.length != tile.materialCount())
			throw new IllegalArgumentException(identities.length + " identities for " + tile.materialCount() + " materials");
		long[] palette = new long[identities.length];
		for (int i = 0; i < palette.length; i++) {
			BlockState state = Block.stateById(stateId(identities[i]));
			int biomeId = biomeId(identities[i]);
			Holder<Biome> biome = biomeId < 0 ? null : biomeRegistry.getHolder(biomeId).orElse(null);
			// what the sender left out or this side does not know keeps the sender's colours
			palette[i] = state.isAir() ? tile.material(i) : materials.material(state, biome);
			if (names != null && !state.isAir() && (biomeId < 0 || biome != null))
				names.record(palette[i], state, biome);
		}
		return new FarTile(tile.key(), tile.columnStarts(), tile.runs(), palette, tile.stamp(), tile.kind());
	}
}
