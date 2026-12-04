package com.comedymonkey.aetheris.integration.far.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.MapColours;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * The rough pass over a void against the game's real End terrain (the built-in settings, a fixed seed; no world is
 * running): the main island where it is, the void round it empty, and the outer islands where the generator puts them,
 * as thick as it makes them, each with an underside (RoughPass.floatingTile).
 */
class RoughPassEndGameTest {
	private static final long SEED = 20261204L;
	private static NoiseBasedChunkGenerator generator;
	private static RandomState random;
	private static RoughPass pass;
	private static final FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
	private static final LevelHeightAccessor WORLD = LevelHeightAccessor.create(0, 256);

	@BeforeAll
	static void theEnd() {
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		Holder<NoiseGeneratorSettings> settings = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.END);
		generator = new NoiseBasedChunkGenerator(TheEndBiomeSource.create(vanilla.lookupOrThrow(Registries.BIOME)), settings);
		random = RandomState.create(settings.value(), vanilla.lookupOrThrow(Registries.NOISE), SEED);
		pass = RoughPass.floating(generator, random, 0, 256);
	}

	/** How many blocks of a column of a rough tile are solid. */
	private static int solid(FarTile tile, int x, int z) {
		int blocks = 0;
		for (int run = tile.start(x, z); run < tile.end(x, z); run++)
			blocks += FarTile.top(tile.run(run)) - FarTile.bottom(tile.run(run));
		return blocks;
	}

	/** How many blocks of the generator's own column are solid (before caves and features, as the rough pass is). */
	private static int realSolid(int x, int z) {
		NoiseColumn column = generator.getBaseColumn(x, z, WORLD, random);
		int blocks = 0;
		for (int y = 0; y < 256; y++)
			if (!column.getBlock(y).isAir())
				blocks++;
		return blocks;
	}

	@Test
	void theMainIslandIsThereAndTheVoidRoundItEmpty() {
		FarTile middle = pass.tile(0, 0, 5, materials);
		assertEquals(FarTile.KIND_ROUGH, middle.kind());
		assertTrue(solid(middle, 0, 0) > 20, "the main island under (0, 0): " + solid(middle, 0, 0));
		// its underside is over the void, not at the bottom of the world
		assertTrue(FarTile.bottom(middle.run(middle.end(0, 0) - 1)) > 0, "an underside");
		FarTile ring = pass.tile(500 >> 4, 0, 5, materials);
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++)
				assertEquals(0, solid(ring, x, z), "the void 500 blocks out");
	}

	@Test
	void theOuterIslandsAreWhereAndAsThickAsTheGeneratorMakesThem() {
		int both = 0, onlyReal = 0, onlyRough = 0;
		double off = 0;
		for (int i = 0; i < 400; i++) {
			// cell corners (8 blocks apart), spread over the outer islands from 1,200 to 5,000 blocks out
			int x = (150 + i * 37 % 470) * 8, z = (i * 53 % 1250 - 625) * 8;
			FarTile tile = pass.tile(x >> 4, z >> 4, 5, materials);
			int rough = solid(tile, x & 15, z & 15), real = realSolid(x, z);
			if (rough > 0 && real > 0) {
				both++;
				off += Math.abs(rough - real);
			} else if (real > 0)
				onlyReal++;
			else if (rough > 0)
				onlyRough++;
		}
		System.out.printf(java.util.Locale.ROOT, "FAR ROUGH END: islands at %d corners in both, %d only real, %d only rough; thickness off %.2f blocks on average%n",
			both, onlyReal, onlyRough, both == 0 ? 0 : off / both);
		assertTrue(both > 20, "outer islands found: " + both);
		assertTrue(onlyReal + onlyRough <= both / 5, "islands where the generator has none, or none where it has: " + onlyReal + ", " + onlyRough);
		assertTrue(off / both < 3, "thickness off " + off / both);
	}
}
