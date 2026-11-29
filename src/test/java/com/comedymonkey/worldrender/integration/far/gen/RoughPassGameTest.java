package com.comedymonkey.worldrender.integration.far.gen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.far.FarTile;
import com.comedymonkey.worldrender.integration.far.capture.FarMaterials;
import com.comedymonkey.worldrender.integration.far.capture.MapColours;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * The rough pass against the game's real overworld terrain noise (the game's built-in settings, a fixed seed; no world
 * is running): that it agrees with the generator's own answer for the height of the ground, that many threads at
 * once give what one gives, and how fast it is.
 */
class RoughPassGameTest {
	private static final long SEED = 20261129L;
	private static NoiseBasedChunkGenerator generator;
	private static RandomState random;
	private static RoughPass pass;
	private static final FarMaterials materials = new FarMaterials(MapColours.INSTANCE);

	@BeforeAll
	static void overworld() {
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		Holder<NoiseGeneratorSettings> settings = vanilla.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		generator = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(
			vanilla.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)), settings);
		random = RandomState.create(settings.value(), vanilla.lookupOrThrow(Registries.NOISE), SEED);
		pass = RoughPass.of(generator, random, -64, 320);
	}

	@Test
	void theGroundIsWhereTheGeneratorSaysItIs() {
		LevelHeightAccessor world = LevelHeightAccessor.create(-64, 384);
		double total = 0;
		int worst = 0, count = 0, within2 = 0;
		for (int i = 0; i < 400; i++) {
			// cell corners, spread over 20,000 blocks
			int x = (i * 53 - 10000) * 4, z = (i * 31 % 400 * 50 - 10000) * 4;
			int real = generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, world, random);
			int rough = (int) Math.round(pass.height(x, z));
			int off = Math.abs(real - rough);
			total += off;
			worst = Math.max(worst, off);
			within2 += off <= 2 ? 1 : 0;
			count++;
		}
		System.out.printf(java.util.Locale.ROOT, "FAR ROUGH HEIGHT: mean error %.2f blocks, worst %d, within 2 blocks at %d of %d cell corners%n",
			total / count, worst, within2, count);
		assertTrue(total / count < 4, "mean error " + total / count);
		assertTrue(within2 > count * 3 / 4, within2 + " of " + count + " within 2 blocks");
	}

	@Test
	void aTileIsWellFormedAndRough() {
		for (int chunk = 0; chunk < 50; chunk++) {
			FarTile tile = pass.tile(chunk * 37 - 900, chunk * 11 - 200, 5, materials);
			assertEquals(FarTile.KIND_ROUGH, tile.kind());
			assertEquals(0, tile.key().level());
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					assertTrue(tile.end(x, z) > tile.start(x, z), "a column with nothing in it");
					for (int i = tile.start(x, z); i < tile.end(x, z); i++) {
						long run = tile.run(i);
						assertTrue(FarTile.materialOf(run) < tile.materialCount());
						if (i > tile.start(x, z))
							assertTrue(FarTile.top(run) <= FarTile.bottom(tile.run(i - 1)), "runs highest first, not overlapping");
					}
					assertEquals(-64, FarTile.bottom(tile.run(tile.end(x, z) - 1)));
				}
		}
	}

	@Test
	void manyThreadsGiveWhatOneGives() throws Exception {
		int chunks = 400;
		FarTile[] alone = new FarTile[chunks];
		for (int i = 0; i < chunks; i++)
			alone[i] = pass.tile(i % 20 + 300, i / 20 - 700, 0, materials);
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Future<FarTile>> together = new ArrayList<>();
			for (int round = 0; round < 3; round++)
				for (int i = 0; i < chunks; i++) {
					int n = i;
					together.add(pool.submit(() -> pass.tile(n % 20 + 300, n / 20 - 700, 0, materials)));
				}
			for (int i = 0; i < together.size(); i++) {
				FarTile tile = together.get(i).get();
				assertArrayEquals(alone[i % chunks].runs(), tile.runs(), "chunk " + i % chunks);
				assertArrayEquals(alone[i % chunks].columnStarts(), tile.columnStarts());
				assertArrayEquals(alone[i % chunks].palette(), tile.palette());
			}
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void howFastItIs() throws Exception {
		for (int i = 0; i < 300; i++)
			pass.tile(i, 5000, 0, materials);
		int chunks = 1000;
		long start = System.nanoTime();
		for (int i = 0; i < chunks; i++)
			pass.tile(i % 40 - 3000, i / 40 + 2000, 0, materials);
		double oneThread = chunks * 1e9 / (System.nanoTime() - start);
		int threads = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		double together;
		try {
			List<Future<?>> all = new ArrayList<>();
			int each = 500;
			start = System.nanoTime();
			for (int thread = 0; thread < threads; thread++) {
				int t = thread;
				all.add(pool.submit(() -> {
					for (int i = 0; i < each; i++)
						pass.tile(i % 40 + t * 100, i / 40 - 6000, 0, materials);
				}));
			}
			for (Future<?> one : all)
				one.get();
			together = threads * each * 1e9 / (System.nanoTime() - start);
		} finally {
			pool.shutdownNow();
		}
		System.out.printf(java.util.Locale.ROOT, "FAR ROUGH BENCH: %.0f chunks a second on one thread, %.0f a second on %d threads%n", oneThread, together,
			threads);
		assertTrue(oneThread > 20, "rough tiles a second on one thread: " + oneThread);
	}
}
