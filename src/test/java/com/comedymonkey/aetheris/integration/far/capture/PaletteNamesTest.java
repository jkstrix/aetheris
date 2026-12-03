package com.comedymonkey.aetheris.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nullable;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What palette entries stand for, kept by name so that stored far terrain can be coloured again after the textures
 * change: names of block states there and back, a tile coloured with one resource pack given another's colours, what is
 * left alone, and the file there and back.
 */
class PaletteNamesTest {
	private static MappedRegistry<Biome> world;
	private static Holder<Biome> warm, cold, elsewhere;

	private static Biome biome(float temperature) {
		return new Biome.BiomeBuilder().temperature(temperature).downfall(0.4f)
			.specialEffects(new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0x3F76E4).waterFogColor(0).skyColor(0).build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
	}

	private static ResourceKey<Biome> key(String name) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("test", name));
	}

	@BeforeAll
	static void biomes() {
		world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		warm = world.register(key("warm"), biome(0.9f), RegistrationInfo.BUILT_IN);
		cold = world.register(key("cold"), biome(0.1f), RegistrationInfo.BUILT_IN);
		// a biome of another world, which this one does not have
		MappedRegistry<Biome> other = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		elsewhere = other.register(key("elsewhere"), biome(0.5f), RegistrationInfo.BUILT_IN);
	}

	/** Colours from a table, as a resource pack's textures would give them: grass is tinted by its biome's temperature. */
	private static final class Pack implements FarMaterials.Colours {
		final Map<Block, Integer> colours = new HashMap<>();

		Pack with(Block block, int colour) {
			colours.put(block, colour);
			return this;
		}

		@Override
		public long colours(BlockState state, @Nullable Holder<Biome> biome) {
			int colour = colours.getOrDefault(state.getBlock(), 0x808080);
			if (biome != null)
				colour += (int) (biome.value().getBaseTemperature() * 100);
			return FarMaterials.colours(colour, colour ^ 0x010101);
		}

		@Override
		public boolean tinted(BlockState state) {
			return state.is(Blocks.GRASS_BLOCK);
		}
	}

	/** A tile whose columns have one run each, of the palette's entries in turn. */
	private static FarTile tile(long... palette) {
		int[] starts = new int[FarTile.COLUMNS + 1];
		long[] runs = new long[FarTile.COLUMNS];
		for (int i = 0; i < FarTile.COLUMNS; i++) {
			starts[i] = i;
			runs[i] = FarTile.run(60, 64, i % palette.length, 15, 0);
		}
		starts[FarTile.COLUMNS] = FarTile.COLUMNS;
		return new FarTile(new FarTileKey(0, 1, 2), starts, runs, palette, 5, FarTile.KIND_SEEN);
	}

	/** The builder's key for a material in a biome (TileBuilder.lastPaletteKeys). */
	private static long key(FarMaterials materials, BlockState state, @Nullable Holder<Biome> biome) {
		int material = TileBuilder.materialOf(materials.token(state));
		return (long) (biome == null ? 0 : materials.biomeIndex(biome) + 1) << 32 | material;
	}

	@Test
	void blockStatesAreNamedAndFoundAgain() {
		assertEquals("minecraft:stone", PaletteNames.stateName(Blocks.STONE.defaultBlockState()));
		BlockState lit = Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.LIT, true);
		String name = PaletteNames.stateName(lit);
		assertTrue(name.startsWith("minecraft:furnace[") && name.contains("lit=true"), name);
		assertSame(lit, PaletteNames.parseState(name));
		assertSame(Blocks.STONE.defaultBlockState(), PaletteNames.parseState("minecraft:stone"));
		assertNull(PaletteNames.parseState("nomod:nothing"), "a block this game does not have");
		assertNull(PaletteNames.parseState("minecraft:air"));
		// a value the block does not take, or a property it does not have, leaves the rest of the state
		assertSame(Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.FACING, net.minecraft.core.Direction.EAST),
			PaletteNames.parseState("minecraft:furnace[facing=east,lit=maybe,colour=red]"));
	}

	/**
	 * A tile stored with one resource pack's colours is given another's as it is read: each entry by the block and biome
	 * it was made from. With the textures it was made with it is handed on untouched. A blend of tints (no one block and
	 * biome make it) and an entry never named keep their colours.
	 */
	@Test
	void aTileStoredWithOnePacksColoursTakesAnothersWhenRead() {
		BlockState stone = Blocks.STONE.defaultBlockState(), grass = Blocks.GRASS_BLOCK.defaultBlockState();
		FarMaterials first = new FarMaterials(new Pack().with(Blocks.STONE, 0x777777).with(Blocks.GRASS_BLOCK, 0x40A040));
		long blend = FarTile.material(0x41A141, 0x41A141, 0, 0), unknown = FarTile.material(0x010203, 0x010203, 0, 0);
		long stoneEntry = first.material(stone, null), warmGrass = first.material(grass, warm), coldGrass = first.material(grass, cold);
		FarTile stored = tile(stoneEntry, warmGrass, coldGrass, blend, unknown);
		PaletteNames names = new PaletteNames(null);
		// the blend is reported as its own cell's biome, as the builder does; the last entry is not reported at all
		names.record(stored, new long[] { key(first, stone, null), key(first, grass, warm), key(first, grass, cold), key(first, grass, warm) }, first);
		assertEquals(3, names.size());
		assertArrayEquals(new String[] { "minecraft:grass_block", "test:warm" }, names.names(warmGrass));
		assertNull(names.names(blend), "a blend is not named");

		assertFalse(names.recolourWith(first, world), "the same textures change nothing");
		assertSame(stored, names.recolour(stored));

		FarMaterials second = new FarMaterials(new Pack().with(Blocks.STONE, 0x999999).with(Blocks.GRASS_BLOCK, 0x30C030));
		assertTrue(names.recolourWith(second, world));
		assertEquals(3, names.changedCount());
		FarTile read = names.recolour(stored);
		assertEquals(second.material(stone, null), read.material(0));
		assertEquals(second.material(grass, warm), read.material(1));
		assertEquals(second.material(grass, cold), read.material(2));
		assertEquals(blend, read.material(3));
		assertEquals(unknown, read.material(4));
		assertSame(stored.runs(), read.runs(), "only the palette is new");
		assertEquals(stored.stamp(), read.stamp());
		assertEquals(stoneEntry, stored.material(0), "the stored tile itself is not changed");

		FarTile neverNamed = tile(unknown);
		assertSame(neverNamed, names.recolour(neverNamed));
		assertNull(names.recolour(null));
		assertFalse(names.recolourWith(second, world), "worked out again with the same textures: no change");
		// and back to the first pack: the tiles are as they were stored
		assertTrue(names.recolourWith(first, world));
		assertSame(stored, names.recolour(stored));
	}

	/** An entry whose biome this world does not have, or whose block this game does not have, keeps its colour. */
	@Test
	void whatThisWorldDoesNotKnowKeepsItsColour() {
		BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
		FarMaterials first = new FarMaterials(new Pack().with(Blocks.GRASS_BLOCK, 0x40A040));
		long far = first.material(grass, elsewhere);
		PaletteNames names = new PaletteNames(null);
		names.record(far, grass, elsewhere);
		assertEquals(1, names.size());
		names.recolourWith(new FarMaterials(new Pack().with(Blocks.GRASS_BLOCK, 0x30C030)), world);
		assertEquals(0, names.changedCount());
		// and a biome with no name cannot be found again, so is not kept
		names.record(FarTile.material(1, 1, 0, 0), grass, Holder.direct(biome(0.3f)));
		assertEquals(1, names.size());
	}

	@Test
	void whatIsKeptIsBounded() {
		PaletteNames names = new PaletteNames(null);
		BlockState stone = Blocks.STONE.defaultBlockState();
		for (int i = 0; i < PaletteNames.MOST_ENTRIES + 10; i++)
			names.record(FarTile.material(i, i, 0, 0), stone, null);
		assertEquals(PaletteNames.MOST_ENTRIES, names.size());
		// the first name for an entry stays
		names.record(FarTile.material(5, 5, 0, 0), Blocks.DIRT.defaultBlockState(), null);
		assertEquals("minecraft:stone", names.names(FarTile.material(5, 5, 0, 0))[0]);
	}

	@Test
	void namesAreKeptOnDiskAndReadBack(@TempDir Path folder) throws IOException {
		Path file = folder.resolve("far").resolve("palette-names.bin");
		PaletteNames names = new PaletteNames(file);
		BlockState lit = Blocks.FURNACE.defaultBlockState().setValue(FurnaceBlock.LIT, true);
		long stone = FarTile.material(0x777777, 0x777777, 0, 0), furnace = FarTile.material(0x555555, 0x666666, 16, 13),
			grass = FarTile.material(0x40A040, 0x806040, 0, 0);
		names.record(stone, Blocks.STONE.defaultBlockState(), null);
		names.record(furnace, lit, null);
		names.record(grass, Blocks.GRASS_BLOCK.defaultBlockState(), warm);
		assertTrue(names.dirty());
		names.save();
		assertFalse(names.dirty());
		assertTrue(Files.isRegularFile(file));
		assertFalse(Files.exists(file.resolveSibling("palette-names.bin.partial")));

		PaletteNames again = new PaletteNames(file);
		again.load();
		assertEquals(3, again.size());
		assertArrayEquals(new String[] { "minecraft:stone", null }, again.names(stone));
		assertArrayEquals(new String[] { PaletteNames.stateName(lit), null }, again.names(furnace));
		assertArrayEquals(new String[] { "minecraft:grass_block", "test:warm" }, again.names(grass));
		assertFalse(again.dirty(), "nothing new has been learnt");

		// what is known in this game stays as it is; what the file adds is added
		PaletteNames merged = new PaletteNames(file);
		merged.record(stone, Blocks.DIRT.defaultBlockState(), null);
		merged.load();
		assertEquals("minecraft:dirt", merged.names(stone)[0]);
		assertEquals(3, merged.size());

		// a file that is not one is left, and nothing is known from it
		Files.write(file, new byte[] { 1, 2, 3, 4, 5 });
		PaletteNames broken = new PaletteNames(file);
		broken.load();
		assertEquals(0, broken.size());
		// no file at all is nothing
		PaletteNames none = new PaletteNames(folder.resolve("none.bin"));
		none.load();
		assertEquals(0, none.size());
	}

	/** The whole way from the game's blocks: a chunk built into a tile, and what its entries stand for named from it. */
	@Test
	void aBuiltTilesEntriesAreNamed() {
		FarMaterials materials = new FarMaterials(MapColours.INSTANCE);
		TileBuilder builder = new TileBuilder();
		int stone = materials.token(Blocks.STONE.defaultBlockState()), dirt = materials.token(Blocks.DIRT.defaultBlockState());
		builder.begin(0, 16, new TileBuilder.Light() {
			@Override
			public int sky(int x, int y, int z) {
				return 15;
			}

			@Override
			public int block(int x, int y, int z) {
				return 0;
			}
		}, (x, y, z) -> 0);
		int[] tokens = new int[4096];
		for (int i = 0; i < 4096; i++)
			tokens[i] = (i >> 8) < 8 ? stone : (i >> 8) < 10 ? dirt : 0;
		builder.section(tokens);
		FarTile tile = builder.finish(new FarTileKey(0, 0, 0), 1, FarTile.KIND_SEEN, true, materials::material);
		PaletteNames names = new PaletteNames(null);
		names.record(tile, builder.lastPaletteKeys(), materials);
		assertEquals(2, names.size());
		assertEquals("minecraft:stone", names.names(materials.material(Blocks.STONE.defaultBlockState(), null))[0]);
		assertEquals("minecraft:dirt", names.names(materials.material(Blocks.DIRT.defaultBlockState(), null))[0]);
	}
}
