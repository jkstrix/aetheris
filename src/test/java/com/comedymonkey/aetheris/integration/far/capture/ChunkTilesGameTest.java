package com.comedymonkey.aetheris.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.far.FarTile;

import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.MapColor;

/**
 * The whole way from the game's own block containers to a tile, with the game's real blocks: what each kind of block
 * becomes, and how long a chunk takes. Needs the game's registries, which the test launcher sets up; it has no world,
 * no tags and no textures, so colours here are the map colours a dedicated server would give.
 */
class ChunkTilesGameTest {
	private static final int MIN_SECTION = -4, SECTIONS = 24;
	private static final int WATER_COLOUR = 0x3F76E4;

	private static Holder<Biome> biome;
	private static IdMap<Holder<Biome>> biomeIds;

	@BeforeAll
	static void oneBiome() {
		biome = Holder.direct(new Biome.BiomeBuilder().temperature(0.8f).downfall(0.4f)
			.specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(WATER_COLOUR).waterFogColor(0).skyColor(0).build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build());
		biomeIds = new IdMap<>() {
			@Override
			public int getId(Holder<Biome> value) {
				return value == biome ? 0 : -1;
			}

			@Override
			public Holder<Biome> byId(int id) {
				return id == 0 ? biome : null;
			}

			@Override
			public int size() {
				return 1;
			}

			@Override
			public Iterator<Holder<Biome>> iterator() {
				return List.of(biome).iterator();
			}
		};
	}

	/** A chunk being put together for a test: blocks by world position, light worked out simply from what is above. */
	private static final class Chunk {
		final List<PalettedContainer<BlockState>> sections = new ArrayList<>();
		final boolean[] used = new boolean[SECTIONS];

		Chunk() {
			for (int i = 0; i < SECTIONS; i++)
				sections.add(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES));
		}

		void set(int x, int y, int z, BlockState state) {
			int section = (y >> 4) - MIN_SECTION;
			sections.get(section).set(x, y & 15, z, state);
			used[section] = true;
		}

		void fill(int x, int z, int fromY, int toY, BlockState state) {
			for (int y = fromY; y < toY; y++)
				set(x, y, z, state);
		}

		BlockState get(int x, int y, int z) {
			return sections.get((y >> 4) - MIN_SECTION).get(x, y & 15, z);
		}

		/** The chunk as capture's copy of it, with full sky light down to the first block that stops light and none under it. */
		ChunkSnapshot snapshot(FarMaterials materials) {
			ChunkSnapshot snapshot = new ChunkSnapshot();
			List<PalettedContainer<BlockState>> states = new ArrayList<>();
			List<PalettedContainer<Holder<Biome>>> biomes = new ArrayList<>();
			for (int i = 0; i < SECTIONS; i++) {
				states.add(used[i] ? sections.get(i).copy() : null);
				biomes.add(new PalettedContainer<>(biomeIds, biome, PalettedContainer.Strategy.SECTION_BIOMES));
			}
			snapshot.fillFrom(2, 5, MIN_SECTION, states, biomes, true, null, 77, FarTile.KIND_SEEN);
			LightColumns light = snapshot.light;
			for (int section = 0; section < SECTIONS; section++)
				light.setArray(LightColumns.SKY, section);
			light.setUniform(LightColumns.SKY, SECTIONS, 15);
			java.util.Arrays.fill(light.data(), light.offset(LightColumns.SKY, 0), light.offset(LightColumns.SKY, SECTIONS), (byte) 0);
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++)
					for (int y = (MIN_SECTION + SECTIONS) * 16 - 1; y >= MIN_SECTION * 16; y--) {
						if ((materials.token(get(x, y, z)) & TileBuilder.OPAQUE) != 0)
							break;
						int index = (y & 15) << 8 | z << 4 | x;
						light.data()[light.offset(LightColumns.SKY, (y >> 4) - MIN_SECTION) + (index >> 1)] |= (byte) (15 << ((index & 1) << 2));
					}
			return snapshot;
		}
	}

	private static List<String> column(FarTile tile, int x, int z) {
		List<String> runs = new ArrayList<>();
		for (int i = tile.start(x, z); i < tile.end(x, z); i++) {
			long run = tile.run(i);
			long material = tile.material(FarTile.materialOf(run));
			runs.add(String.format("%06X/%06X f%d e%d %d..%d sky%d", FarTile.topColour(material), FarTile.sideColour(material), FarTile.flags(material),
				FarTile.emission(material), FarTile.bottom(run), FarTile.top(run), FarTile.skyLight(run)));
		}
		return runs;
	}

	private static String colour(MapColor colour) {
		return String.format("%06X", colour.col);
	}

	@Test
	void whatTheGamesBlocksBecome() {
		FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
		Chunk chunk = new Chunk();
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				chunk.set(x, -64, z, Blocks.BEDROCK.defaultBlockState());
				chunk.fill(x, z, -63, 0, Blocks.DEEPSLATE.defaultBlockState());
				chunk.fill(x, z, 0, 60, Blocks.STONE.defaultBlockState());
				chunk.fill(x, z, 60, 63, Blocks.DIRT.defaultBlockState());
				chunk.set(x, 63, z, Blocks.GRASS_BLOCK.defaultBlockState());
			}
		// a tree, with a flower and a torch beside it
		chunk.fill(4, 4, 64, 68, Blocks.OAK_LOG.defaultBlockState());
		chunk.fill(4, 4, 68, 70, Blocks.OAK_LEAVES.defaultBlockState());
		chunk.fill(5, 4, 67, 69, Blocks.OAK_LEAVES.defaultBlockState());
		chunk.set(6, 64, 4, Blocks.POPPY.defaultBlockState());
		chunk.set(7, 64, 4, Blocks.TORCH.defaultBlockState());
		// snow lying on the grass, a glass block, a slab, a fence, a lamp that gives light
		chunk.set(1, 64, 9, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
		chunk.set(2, 64, 9, Blocks.GLASS.defaultBlockState());
		chunk.set(3, 64, 9, Blocks.OAK_SLAB.defaultBlockState());
		chunk.set(4, 64, 9, Blocks.OAK_FENCE.defaultBlockState());
		chunk.set(5, 64, 9, Blocks.GLOWSTONE.defaultBlockState());
		// a pond three deep with seagrass in it
		chunk.fill(12, 12, 61, 64, Blocks.WATER.defaultBlockState());
		chunk.set(12, 61, 12, Blocks.SEAGRASS.defaultBlockState());

		String stone = colour(MapColor.STONE), dirt = colour(MapColor.DIRT), grass = colour(MapColor.GRASS), deepslate = colour(MapColor.DEEPSLATE);
		FarTile tile = ChunkTiles.build(chunk.snapshot(materials), materials, new ChunkTiles.Scratch());
		assertEquals(77, tile.stamp());
		assertEquals(2, tile.key().x());
		assertEquals(5, tile.key().z());

		// plain ground: grass (green on top, earth at the side), a few blocks of true layers, and the rest as one run
		assertEquals(List.of(grass + "/" + dirt + " f0 e0 63..64 sky15", dirt + "/" + dirt + " f0 e0 60..63 sky0", stone + "/" + stone + " f0 e0 -64..60 sky0"),
			column(tile, 0, 0));
		// the tree: leaves marked as foliage, the trunk, the ground
		List<String> tree = column(tile, 4, 4);
		assertEquals(5, tree.size(), tree.toString());
		assertTrue(tree.get(0).contains(" f" + FarTile.MATERIAL_FOLIAGE + " e0 68..70 sky15"), tree.get(0));
		assertTrue(tree.get(1).contains(" f0 e0 64..68 "), tree.get(1));
		// beside the trunk: leaves, air, the ground lit through the leaves
		List<String> beside = column(tile, 5, 4);
		assertEquals(4, beside.size(), beside.toString());
		assertTrue(beside.get(0).contains(" 67..69 "), beside.get(0));
		assertTrue(beside.get(1).endsWith(" 63..64 sky15"), beside.get(1));
		// a flower, a torch and a fence are not there at all
		assertEquals(column(tile, 0, 0), column(tile, 6, 4));
		assertEquals(column(tile, 0, 0), column(tile, 7, 4));
		assertEquals(column(tile, 0, 0), column(tile, 4, 9));
		// snow takes the grass block's place: white, marked as snow, no higher than the ground was
		assertEquals("FFFFFF/FFFFFF f" + FarTile.MATERIAL_SNOW + " e0 63..64 sky15", column(tile, 1, 9).get(0));
		// glass and a slab are blocks, and built
		assertTrue(column(tile, 2, 9).get(0).contains(" f" + FarTile.MATERIAL_BUILT + " e0 64..65 "), column(tile, 2, 9).get(0));
		assertTrue(column(tile, 3, 9).get(0).contains(" f" + FarTile.MATERIAL_BUILT + " e0 64..65 "), column(tile, 3, 9).get(0));
		// glowstone gives off light
		assertTrue(column(tile, 5, 9).get(0).contains(" e15 64..65 "), column(tile, 5, 9).get(0));
		// the pond: seagrass is water; the water has the biome's colour and its bed is lit through it
		List<String> pond = column(tile, 12, 12);
		assertTrue(pond.get(0).contains(" f" + FarTile.MATERIAL_WATER + " e0 61..64 sky15"), pond.get(0));
		assertTrue(pond.get(1).startsWith(dirt + "/" + dirt + " f0 e0 60..61 sky15"), pond.get(1));
		// under everything the deepslate and bedrock are gone into the one run: nothing down there can be seen
		assertTrue(tile.runCount() < 256 * 4, "runs: " + tile.runCount());
		assertTrue(deepslate.length() == 6);
	}

	/**
	 * Blocks the game draws with their block entity's renderer (a chest, a bed) are left out as air is: one on the ground
	 * leaves the ground as it was, lit as open ground, and one in mid-air leaves nothing. A block with a block entity drawn
	 * with a model (a furnace) is kept, and a waterlogged chest is the water it holds. With block entities kept, as with
	 * -Daetheris.farBlockEntities=true, the chest is a block again.
	 */
	@Test
	void blocksDrawnByTheirBlockEntityAreLeftOut() {
		java.util.function.Function<FarMaterials, FarTile> build = materials -> {
			Chunk chunk = new Chunk();
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					chunk.fill(x, z, 0, 63, Blocks.STONE.defaultBlockState());
					chunk.set(x, 63, z, Blocks.GRASS_BLOCK.defaultBlockState());
				}
			chunk.set(1, 64, 1, Blocks.CHEST.defaultBlockState());
			chunk.set(2, 64, 1, Blocks.RED_BED.defaultBlockState());
			chunk.set(3, 70, 1, Blocks.CHEST.defaultBlockState());
			chunk.set(4, 64, 1, Blocks.FURNACE.defaultBlockState());
			chunk.set(5, 64, 1, Blocks.PLAYER_HEAD.defaultBlockState());
			chunk.set(6, 64, 1, Blocks.SHULKER_BOX.defaultBlockState());
			// a chest standing in a pond, waterlogged
			chunk.fill(8, 8, 61, 64, Blocks.WATER.defaultBlockState());
			chunk.set(8, 61, 8, Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.WATERLOGGED, true));
			return ChunkTiles.build(chunk.snapshot(materials), materials, new ChunkTiles.Scratch());
		};

		FarMaterials materials = new FarMaterials(MapColours.INSTANCE, false);
		for (BlockState drawnByItsEntity : List.of(Blocks.CHEST.defaultBlockState(), Blocks.RED_BED.defaultBlockState(), Blocks.SHULKER_BOX.defaultBlockState(),
			Blocks.PLAYER_HEAD.defaultBlockState(), Blocks.OAK_SIGN.defaultBlockState(), Blocks.WHITE_BANNER.defaultBlockState()))
			assertEquals(0, materials.token(drawnByItsEntity), drawnByItsEntity.toString());
		FarTile tile = build.apply(materials);
		List<String> ground = column(tile, 0, 0);
		assertEquals(ground, column(tile, 1, 1), "a chest on the ground leaves the ground, lit");
		assertEquals(ground, column(tile, 2, 1), "so does a bed");
		assertEquals(ground, column(tile, 3, 1), "a chest in mid-air leaves nothing");
		assertEquals(ground, column(tile, 5, 1), "a head");
		assertEquals(ground, column(tile, 6, 1), "a shulker box");
		List<String> furnace = column(tile, 4, 1);
		assertEquals(ground.size() + 1, furnace.size(), furnace.toString());
		assertTrue(furnace.get(0).contains(" 64..65 "), "a furnace is drawn with a model and kept: " + furnace);
		List<String> pond = column(tile, 8, 8);
		assertTrue(pond.get(0).contains(" f" + FarTile.MATERIAL_WATER + " e0 61..64 "), "the waterlogged chest is water: " + pond);

		FarTile kept = build.apply(new FarMaterials(MapColours.INSTANCE, true));
		List<String> chest = column(kept, 1, 1);
		assertTrue(chest.get(0).contains(" 64..65 "), "kept, the chest is a block: " + chest);
		assertTrue(column(kept, 3, 1).get(0).contains(" 70..71 "), "and the one in mid-air too: " + column(kept, 3, 1));
	}

	/** Sections of each form the game keeps them in read the same through the fast way as block by block. */
	@Test
	void everyFormOfSectionReadsTheSameAsBlockByBlock() {
		FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
		ChunkTiles.Scratch scratch = new ChunkTiles.Scratch();
		List<BlockState> every = new ArrayList<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY)
			every.add(state);
		// one state; a few (a short list); dozens (a hashed list); hundreds (no list: the game's own numbers)
		for (int kinds : new int[] {1, 2, 11, 16, 17, 200, 256, 257, 3000}) {
			PalettedContainer<BlockState> section = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
				PalettedContainer.Strategy.SECTION_STATES);
			java.util.Random random = new java.util.Random(kinds);
			for (int i = 0; i < 4096; i++)
				section.set(i & 15, i >> 8, i >> 4 & 15, kinds == 1 ? Blocks.STONE.defaultBlockState() : every.get(random.nextInt(kinds) * 7 % every.size()));
			ChunkSnapshot snapshot = new ChunkSnapshot();
			snapshot.fillFrom(0, 0, 0, List.of(section), List.of(new PalettedContainer<>(biomeIds, biome, PalettedContainer.Strategy.SECTION_BIOMES)), false,
				null, 0, FarTile.KIND_SEEN);
			// build once so that the scratch belongs to these materials, then read the section alone
			ChunkTiles.build(snapshot, materials, scratch);
			int all = ChunkTiles.read(section, scratch);
			for (int i = 0; i < 4096; i++) {
				int expected = materials.token(section.get(i & 15, i >> 8, i >> 4 & 15));
				assertEquals(expected, all >= 0 ? all : scratch.tokens[i], kinds + " kinds, block " + i);
			}
		}
		// a section that has only ever held one state is kept as that state alone, and read as one token
		PalettedContainer<BlockState> stone = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.STONE.defaultBlockState(),
			PalettedContainer.Strategy.SECTION_STATES);
		assertEquals(materials.token(Blocks.STONE.defaultBlockState()), ChunkTiles.read(stone, scratch));
	}

	/**
	 * How long a chunk takes to turn into a tile on one thread, for a chunk shaped like the overworld's: hills, earth
	 * over stone over deepslate, ores, caves, trees, a lake. Prints the figure; fails only if it is absurd. The figure
	 * is for the worker's part (blocks to tile); the copy the owning thread makes is timed beside it as the same
	 * container copies and the same amount of light.
	 */
	@Test
	void howLongAChunkTakes() {
		FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
		Chunk chunk = new Chunk();
		java.util.Random random = new java.util.Random(12345);
		BlockState[] ores = {Blocks.COAL_ORE.defaultBlockState(), Blocks.IRON_ORE.defaultBlockState(), Blocks.ANDESITE.defaultBlockState(),
			Blocks.GRANITE.defaultBlockState(), Blocks.DIORITE.defaultBlockState(), Blocks.GRAVEL.defaultBlockState()};
		for (int z = 0; z < 16; z++)
			for (int x = 0; x < 16; x++) {
				int surface = 66 + (int) (6 * Math.sin(x * 0.4) + 5 * Math.cos(z * 0.3));
				chunk.set(x, -64, z, Blocks.BEDROCK.defaultBlockState());
				chunk.fill(x, z, -63, 0, Blocks.DEEPSLATE.defaultBlockState());
				chunk.fill(x, z, 0, surface - 3, Blocks.STONE.defaultBlockState());
				chunk.fill(x, z, surface - 3, surface, Blocks.DIRT.defaultBlockState());
				chunk.set(x, surface, z, surface < 63 ? Blocks.SAND.defaultBlockState() : Blocks.GRASS_BLOCK.defaultBlockState());
				chunk.fill(x, z, surface + 1, 64, Blocks.WATER.defaultBlockState());
				for (int y = -60; y < surface - 4; y++) {
					int roll = random.nextInt(100);
					if (roll < 6)
						chunk.set(x, y, z, ores[random.nextInt(ores.length)]);
				}
				if (surface >= 64 && random.nextInt(10) == 0)
					chunk.set(x, surface + 1, z, Blocks.SHORT_GRASS.defaultBlockState());
			}
		// caves: a few tunnels through the stone
		for (int tunnel = 0; tunnel < 6; tunnel++) {
			int y = -50 + tunnel * 17, z = 2 + tunnel * 2;
			for (int x = 0; x < 16; x++)
				for (int dy = 0; dy < 4; dy++)
					for (int dz = 0; dz < 3; dz++)
						chunk.set(x, y + dy, z + dz, Blocks.AIR.defaultBlockState());
		}
		// trees
		for (int tree = 0; tree < 4; tree++) {
			int x = 3 + tree * 3, z = 3 + tree * 3;
			int ground = 66 + (int) (6 * Math.sin(x * 0.4) + 5 * Math.cos(z * 0.3));
			if (ground < 64)
				continue;
			chunk.fill(x, z, ground + 1, ground + 6, Blocks.OAK_LOG.defaultBlockState());
			for (int dz = -2; dz <= 2; dz++)
				for (int dx = -2; dx <= 2; dx++)
					if ((dx != 0 || dz != 0) && x + dx >= 0 && x + dx < 16 && z + dz >= 0 && z + dz < 16)
						chunk.fill(x + dx, z + dz, ground + 4, ground + 7, Blocks.OAK_LEAVES.defaultBlockState());
		}
		ChunkSnapshot snapshot = chunk.snapshot(materials);
		ChunkTiles.Scratch scratch = new ChunkTiles.Scratch();
		FarTile tile = null;
		for (int i = 0; i < 3000; i++)
			tile = ChunkTiles.build(snapshot, materials, scratch);
		int rounds = 3000;
		long start = System.nanoTime();
		for (int i = 0; i < rounds; i++)
			tile = ChunkTiles.build(snapshot, materials, scratch);
		double buildMicros = (System.nanoTime() - start) / 1000.0 / rounds;
		// the part of that which is reading the sections' blocks into tokens
		start = System.nanoTime();
		for (int i = 0; i < rounds; i++)
			for (PalettedContainer<BlockState> states : snapshot.states)
				if (states != null)
					ChunkTiles.read(states, scratch);
		double readMicros = (System.nanoTime() - start) / 1000.0 / rounds;

		// the owning thread's part: a copy of each section's container that is not all air, and of 25 sections of two kinds of light
		byte[] from = new byte[LightColumns.SECTION_BYTES], to = new byte[50 * LightColumns.SECTION_BYTES];
		int kept = 0;
		for (int warm = 0; warm < 2; warm++) {
			start = System.nanoTime();
			for (int i = 0; i < rounds; i++) {
				for (int section = 0; section < SECTIONS; section++)
					if (chunk.used[section])
						kept += chunk.sections.get(section).copy().getSerializedSize() > 0 ? 1 : 0;
				for (int section = 0; section < 50; section++)
					System.arraycopy(from, 0, to, section * LightColumns.SECTION_BYTES, LightColumns.SECTION_BYTES);
			}
		}
		double copyMicros = (System.nanoTime() - start) / 1000.0 / rounds;

		int usedSections = 0;
		for (boolean used : chunk.used)
			usedSections += used ? 1 : 0;
		System.out.printf(java.util.Locale.ROOT,
			"FAR CAPTURE BENCH: build %.1f us a chunk (of which reading blocks %.1f), copy %.1f us a chunk; %d sections with blocks, %d runs (%d before reducing), %d materials%n",
			buildMicros, readMicros, copyMicros, usedSections, tile.runCount(), scratch.builder.lastRawRunCount(), tile.materialCount());
		assertTrue(kept > 0);
		assertTrue(tile.runCount() > 256 && tile.runCount() < scratch.builder.lastRawRunCount());
		assertTrue(buildMicros < 20_000, "a chunk took " + buildMicros + " us");
	}
}
