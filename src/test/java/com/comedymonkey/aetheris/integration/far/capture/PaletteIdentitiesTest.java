package com.comedymonkey.aetheris.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a server's palette entries stand for (review FS1): gathered from the tiles it builds, primed from every block
 * before anything is built, and answered by entry.
 */
class PaletteIdentitiesTest {
	private static final long GREY = FarTile.material(0x707070, 0x707070, 0, 0), GREEN = FarTile.material(0x40A040, 0x806040, 0, 0);
	private static final long STONE = TileRecolour.identity(1, -1), ANDESITE = TileRecolour.identity(6, -1), GRASS = TileRecolour.identity(9, 3);

	/** A tile whose columns have one run each: {@code greyColumns} of the first material and the rest of the second. */
	private static FarTile tile(long first, long second, int firstColumns) {
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS];
		for (int i = 0; i < FarTile.COLUMNS; i++) {
			starts[i] = i;
			runs[i] = FarTile.run(60, 64, i < firstColumns ? 0 : 1, 15, 0);
		}
		starts[FarTile.COLUMNS] = FarTile.COLUMNS;
		return new FarTile(new FarTileKey(0, 0, 0), starts, runs, new long[] { first, second }, 1, FarTile.KIND_SEEN);
	}

	@Test
	void anEntryNamesWhatItWasMadeFromAndNothingForAnEntryNotSeen() {
		PaletteIdentities identities = new PaletteIdentities();
		identities.record(tile(GREY, GREEN, 100), new long[] { STONE, GRASS });
		assertEquals(STONE, identities.identity(GREY));
		assertEquals(GRASS, identities.identity(GREEN));
		assertEquals(0, identities.identity(FarTile.material(0x123456, 0x123456, 0, 0)));
	}

	/** Two blocks with one entry (map colours give stone and andesite one grey): the one that is more of the ground wins. */
	@Test
	void ofSeveralBlocksWithOneEntryTheOneSeenInMoreRunsIsNamed() {
		PaletteIdentities identities = new PaletteIdentities();
		// andesite seen first, in a few runs; then stone in many
		identities.record(tile(GREY, GREEN, 10), new long[] { ANDESITE, GRASS });
		assertEquals(ANDESITE, identities.identity(GREY));
		identities.record(tile(GREY, GREEN, 200), new long[] { STONE, GRASS });
		assertEquals(STONE, identities.identity(GREY));
		// seen as often: the one named first stays, so the answer does not flicker
		PaletteIdentities even = new PaletteIdentities();
		even.add(GREY, STONE, 5);
		even.add(GREY, ANDESITE, 5);
		assertEquals(STONE, even.identity(GREY));
	}

	@Test
	void whatIsKeptIsBounded() {
		PaletteIdentities identities = new PaletteIdentities();
		for (int i = 1; i <= PaletteIdentities.MOST_EACH + 4; i++)
			identities.add(GREY, TileRecolour.identity(i, -1), i == PaletteIdentities.MOST_EACH + 4 ? 1000 : 1);
		// beyond the eighth block for one entry none is taken, however often it is seen: the first of the eight stays
		assertEquals(TileRecolour.identity(1, -1), identities.identity(GREY));
		identities.record(tile(GREY, GREEN, 1), new long[] { STONE });
		assertEquals(0, identities.identity(GREEN), "identities that do not fit the palette are not taken");
	}

	/**
	 * Primed from every block, with the map colours a dedicated server has: each entry is known before anything is
	 * captured, and where blocks share an entry the commonest natural one is named (granite has dirt's map colour).
	 */
	@Test
	void primingNamesEveryEntryAndPutsTheCommonestBlocksFirst() {
		FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
		PaletteIdentities identities = new PaletteIdentities();
		identities.prime(Block.BLOCK_STATE_REGISTRY, materials, null);
		assertTrue(identities.size() > 50, identities.size() + " entries");
		assertEquals(TileRecolour.identity(Block.getId(Blocks.STONE.defaultBlockState()), -1), identities.identity(entry(materials, Blocks.STONE.defaultBlockState())));
		assertEquals(TileRecolour.identity(Block.getId(Blocks.DIRT.defaultBlockState()), -1), identities.identity(entry(materials, Blocks.GRANITE.defaultBlockState())),
			"granite's entry is dirt's");
		assertEquals(TileRecolour.identity(Block.getId(Blocks.OBSIDIAN.defaultBlockState()), -1), identities.identity(entry(materials, Blocks.OBSIDIAN.defaultBlockState())));
	}

	private static long entry(FarMaterials materials, BlockState state) {
		return materials.material(TileBuilder.materialOf(materials.token(state)), -1);
	}
}
