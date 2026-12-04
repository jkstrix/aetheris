package com.comedymonkey.aetheris.integration.far.gen;

import java.util.HashMap;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.integration.far.capture.FarMaterials;
import com.comedymonkey.aetheris.integration.far.capture.PaletteNames;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * A fast first guess at a chunk nobody has generated: the shape of the ground from the world's own terrain noise, a
 * plausible top for each column, water where the ground is under the sea. Made on a worker thread, without the
 * game's chunk system and without touching the server thread. The tile is {@link FarTile#KIND_ROUGH}, so any real tile
 * for the same chunk replaces it and it never replaces a real one.
 * <p>
 * Only for worlds whose generator is the game's noise generator ({@link NoiseBasedChunkGenerator}, which data pack
 * terrain mods also use), without a ceiling. For anything else {@link #of} answers null and there is no rough pass for
 * that dimension.
 * <p>
 * <b>Over a void</b> (a dimension with no sky and no ceiling: the End), the ground is not a height but islands floating
 * over nothing, each with an underside: the terrain function is asked down the whole of each corner's column at every
 * cell's height, each column of the chunk takes it from the four corners round it, and every stretch where it is solid
 * is a run of the world's own stone (end stone), unlit as the End's real tiles are ({@link #floatingTile}; the owner,
 * 2026-12-04: far terrain in the End showed only places that had been generated).
 *
 * <h2>How the height is found</h2>
 * The generator works its terrain out at the corners of cells 4 blocks wide and 8 high and fills in between. This
 * asks the same terrain function (the noise router's final density) at every other corner: 3 by 3 columns for a chunk,
 * 8 blocks apart (5 by 5 was measured too: a third of the speed for little that shows from far away).
 * In each, the game's own cheap estimate of the surface (initial density without jaggedness, as
 * NoiseChunk.computePreliminarySurfaceLevel uses it) says where to look, the final density is then asked at a few
 * heights round there, and the ground is where it changes from air to solid, placed between the two heights by how
 * strongly each said so. Columns between corners take their height from the four corners round them.
 *
 * <h2>What it gets wrong</h2>
 * No trees, plants, structures, caves, overhangs, ores or lakes above sea level. Heights between cell corners are a
 * straight fill-in over 8 blocks, so small bumps and hollows are smoothed away. The top block is a guess: sand at the water's
 * edge and under shallow water, gravel under deep water, snow where the biome is cold enough at that height, grass
 * (in the biome's colour) everywhere else, stone beneath. Deserts, badlands and bare peaks are therefore green until
 * the real chunk arrives. Water is always at sea level.
 */
public final class RoughPass {
	/** The value over which the game's surface estimate counts a point as inside the ground (NoiseChunk.computePreliminarySurfaceLevel). */
	private static final double ESTIMATE_SOLID = 0.390625;
	/** Columns asked of the terrain function along each side of a chunk, and how far apart they are: every other cell corner. */
	private static final int CORNERS = 3, STEP = 8;

	private final DensityFunction estimate, density;
	private final BiomeSource biomes;
	private final Climate.Sampler climate;
	private final int minY, topY, cellHeight, seaLevel;
	private final BlockState stone, water;
	/** Whether the ground is islands over a void (the End), made by {@link #floatingTile}. */
	private final boolean floating;

	private RoughPass(NoiseBasedChunkGenerator generator, RandomState random, int levelMinY, int levelMaxY, boolean floating) {
		this.floating = floating;
		NoiseGeneratorSettings settings = generator.generatorSettings().value();
		NoiseRouter router = random.router();
		this.estimate = router.initialDensityWithoutJaggedness();
		this.density = router.finalDensity();
		this.biomes = generator.getBiomeSource();
		this.climate = random.sampler();
		this.minY = Math.max(levelMinY, settings.noiseSettings().minY());
		this.topY = Math.min(levelMaxY, settings.noiseSettings().minY() + settings.noiseSettings().height());
		this.cellHeight = settings.noiseSettings().getCellHeight();
		this.seaLevel = settings.seaLevel();
		this.stone = settings.defaultBlock();
		this.water = settings.defaultFluid();
	}

	/** The rough pass for a world, or null if it has none. Server thread (it reads the world's generator once). */
	public static RoughPass of(ServerLevel level) {
		ChunkGenerator generator = level.getChunkSource().getGenerator();
		if (!(generator instanceof NoiseBasedChunkGenerator noise) || level.dimensionType().hasCeiling())
			return null;
		return new RoughPass(noise, level.getChunkSource().randomState(), level.getMinBuildHeight(), level.getMaxBuildHeight(),
			!level.dimensionType().hasSkyLight());
	}

	/** A chunk's rough tile. Any thread; uses nothing that is not its own or the generator's unchanging parts. */
	public FarTile tile(int chunkX, int chunkZ, long stamp, FarMaterials materials) {
		return tile(chunkX, chunkZ, stamp, materials, null);
	}

	/**
	 * As {@link #tile(int, int, long, FarMaterials)}, keeping what each palette entry was made from in names as well (null
	 * for not), so that the tile can be coloured again once it is stored.
	 */
	public FarTile tile(int chunkX, int chunkZ, long stamp, FarMaterials materials, PaletteNames names) {
		if (floating)
			return floatingTile(chunkX, chunkZ, stamp, materials, names);
		double[] heights = new double[CORNERS * CORNERS];
		@SuppressWarnings("unchecked")
		Holder<Biome>[] biome = (Holder<Biome>[]) new Holder<?>[CORNERS * CORNERS];
		int baseX = chunkX << 4, baseZ = chunkZ << 4;
		for (int cz = 0; cz < CORNERS; cz++)
			for (int cx = 0; cx < CORNERS; cx++) {
				int x = baseX + cx * STEP, z = baseZ + cz * STEP;
				double height = height(x, z);
				heights[cz * CORNERS + cx] = height;
				int at = (int) Math.max(height, seaLevel);
				biome[cz * CORNERS + cx] = biomes.getNoiseBiome(x >> 2, at >> 2, z >> 2, climate);
			}
		HashMap<Long, Integer> entries = new HashMap<>();
		long[] palette = new long[8];
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * 3];
		int count = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				starts[z * 16 + x] = count;
				int cx = x >> 3, cz = z >> 3;
				double fx = (x & 7) / 8.0, fz = (z & 7) / 8.0;
				double north = heights[cz * CORNERS + cx] + (heights[cz * CORNERS + cx + 1] - heights[cz * CORNERS + cx]) * fx;
				double south = heights[(cz + 1) * CORNERS + cx] + (heights[(cz + 1) * CORNERS + cx + 1] - heights[(cz + 1) * CORNERS + cx]) * fx;
				int top = (int) Math.round(north + (south - north) * fz);
				if (top <= minY)
					continue;
				top = Math.min(top, 4000);
				Holder<Biome> in = biome[(z + 4 >> 3) * CORNERS + (x + 4 >> 3)];
				int light = 15;
				if (top < seaLevel) {
					long entry = materials.material(water, in);
					Integer index = entries.get(entry);
					if (index == null) {
						if (names != null)
							names.record(entry, water, in);
						if (entries.size() == palette.length)
							palette = java.util.Arrays.copyOf(palette, palette.length * 2);
						index = entries.size();
						palette[index] = entry;
						entries.put(entry, index);
					}
					runs[count++] = FarTile.run(top, seaLevel, index, 15, 0);
					light = Math.max(0, 15 - (seaLevel - top));
				}
				BlockState cover;
				boolean tinted = false;
				if (top < seaLevel - 6)
					cover = Blocks.GRAVEL.defaultBlockState();
				else if (top <= seaLevel + 1)
					cover = Blocks.SAND.defaultBlockState();
				else if (in.value().coldEnoughToSnow(pos.set(baseX + x, top, baseZ + z)))
					cover = Blocks.SNOW_BLOCK.defaultBlockState();
				else {
					cover = Blocks.GRASS_BLOCK.defaultBlockState();
					tinted = true;
				}
				for (int part = 0; part < 2; part++) {
					int bottom = part == 0 ? top - 1 : minY, upper = part == 0 ? top : top - 1;
					if (upper <= bottom)
						continue;
					long entry = part == 0 ? materials.material(cover, tinted ? in : null) : materials.material(stone, null);
					Integer index = entries.get(entry);
					if (index == null) {
						if (names != null)
							names.record(entry, part == 0 ? cover : stone, part == 0 && tinted ? in : null);
						if (entries.size() == palette.length)
							palette = java.util.Arrays.copyOf(palette, palette.length * 2);
						index = entries.size();
						palette[index] = entry;
						entries.put(entry, index);
					}
					runs[count++] = FarTile.run(bottom, upper, index, part == 0 ? light : 0, 0);
				}
			}
		starts[FarTile.COLUMNS] = count;
		return new FarTile(new FarTileKey(0, chunkX, chunkZ), starts, java.util.Arrays.copyOf(runs, count), java.util.Arrays.copyOf(palette, entries.size()),
			stamp, FarTile.KIND_ROUGH);
	}

	/** The height of the ground at a cell corner: one above its highest solid block, as a fraction; the world's bottom if there is none. */
	double height(int x, int z) {
		// the game's own estimate first, in coarse steps and then cell by cell
		int coarse = cellHeight * 4;
		int y = topY;
		while (y > minY && estimate.compute(new DensityFunction.SinglePointContext(x, y, z)) <= ESTIMATE_SOLID)
			y -= coarse;
		if (y <= minY)
			return minY;
		int guess = y;
		for (int up = y + cellHeight; up < y + coarse && up <= topY; up += cellHeight)
			if (estimate.compute(new DensityFunction.SinglePointContext(x, up, z)) > ESTIMATE_SOLID)
				guess = up;
		// then the real terrain function round there: up to open air, then down to ground
		int air = Math.min(topY, Math.floorDiv(guess, cellHeight) * cellHeight + 2 * cellHeight);
		double airValue = density.compute(new DensityFunction.SinglePointContext(x, air, z));
		for (int tries = 0; airValue > 0 && air < topY && tries < 12; tries++) {
			air += 2 * cellHeight;
			airValue = density.compute(new DensityFunction.SinglePointContext(x, air, z));
		}
		if (airValue > 0)
			return air;
		for (int ground = air - cellHeight; ground >= minY; ground -= cellHeight) {
			double value = density.compute(new DensityFunction.SinglePointContext(x, ground, z));
			if (value > 0)
				// between the two corners the density runs straight; the ground is where it crosses nothing
				return ground + cellHeight * value / (value - airValue);
			airValue = value;
			if (air - ground > 24 * cellHeight)
				break;
		}
		return minY;
	}

	/**
	 * A chunk's rough tile over a void (see the class comment): every stretch of each column where the terrain function,
	 * taken from the four corners round it, is solid, as a run of the world's stone, highest first.
	 */
	private FarTile floatingTile(int chunkX, int chunkZ, long stamp, FarMaterials materials, PaletteNames names) {
		int levels = (topY - minY) / cellHeight + 1;
		double[] values = new double[CORNERS * CORNERS * levels];
		int baseX = chunkX << 4, baseZ = chunkZ << 4;
		for (int cz = 0; cz < CORNERS; cz++)
			for (int cx = 0; cx < CORNERS; cx++) {
				int x = baseX + cx * STEP, z = baseZ + cz * STEP, at = (cz * CORNERS + cx) * levels;
				for (int k = 0; k < levels; k++)
					values[at + k] = density.compute(new DensityFunction.SinglePointContext(x, minY + k * cellHeight, z));
			}
		long entry = materials.material(stone, null);
		if (names != null)
			names.record(entry, stone, null);
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS * 2];
		int count = 0;
		double[] column = new double[levels];
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				starts[z * 16 + x] = count;
				int cx = x >> 3, cz = z >> 3;
				double fx = (x & 7) / 8.0, fz = (z & 7) / 8.0;
				int a = (cz * CORNERS + cx) * levels, b = a + levels, c = ((cz + 1) * CORNERS + cx) * levels, d = c + levels;
				for (int k = 0; k < levels; k++) {
					double north = values[a + k] + (values[b + k] - values[a + k]) * fx, south = values[c + k] + (values[d + k] - values[c + k]) * fx;
					column[k] = north + (south - north) * fz;
				}
				// down the column, each solid stretch from where it turns solid to where it turns to air, placed between the
				// two heights by how strongly each said so
				for (int k = levels - 1; k >= 0; k--) {
					if (column[k] <= 0)
						continue;
					int topK = k;
					while (k > 0 && column[k - 1] > 0)
						k--;
					double top = topK == levels - 1 ? topY : minY + topK * cellHeight + cellHeight * column[topK] / (column[topK] - column[topK + 1]);
					double bottom = k == 0 ? minY : minY + k * cellHeight - cellHeight * column[k] / (column[k] - column[k - 1]);
					int upper = (int) Math.round(top), lower = (int) Math.round(bottom);
					if (upper <= lower)
						continue;
					if (count == runs.length)
						runs = java.util.Arrays.copyOf(runs, runs.length * 2);
					runs[count++] = FarTile.run(lower, upper, 0, 0, 0);
				}
			}
		starts[FarTile.COLUMNS] = count;
		return new FarTile(new FarTileKey(0, chunkX, chunkZ), starts, java.util.Arrays.copyOf(runs, count), new long[] {entry}, stamp, FarTile.KIND_ROUGH);
	}

	/** The rough pass over a generator and its noise, for a world from this y up to (not including) that one. For tests. */
	static RoughPass of(NoiseBasedChunkGenerator generator, RandomState random, int minY, int maxY) {
		return new RoughPass(generator, random, minY, maxY, false);
	}

	/** As {@link #of(NoiseBasedChunkGenerator, RandomState, int, int)}, over a void (the End). For tests. */
	static RoughPass floating(NoiseBasedChunkGenerator generator, RandomState random, int minY, int maxY) {
		return new RoughPass(generator, random, minY, maxY, true);
	}
}
