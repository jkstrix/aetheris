package com.comedymonkey.worldrender.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.far.FarTile;

class MaterialRulesTest {
	@Test
	void shapesThatAreBlocks() {
		assertEquals(TileBuilder.FULL, MaterialRules.kind(1, 1, 0), "a cube");
		assertEquals(TileBuilder.FULL, MaterialRules.kind(0.5, 1, 0), "a bottom slab");
		assertEquals(TileBuilder.FULL, MaterialRules.kind(0.5, 1, 0.5), "a top slab");
		assertEquals(TileBuilder.FULL, MaterialRules.kind(0.75, 1, 0), "stairs");
		assertEquals(TileBuilder.FULL, MaterialRules.kind(0.875 * 0.875 * 0.875, 0.875 * 0.875, 0), "a chest");
		assertEquals(TileBuilder.FULL, MaterialRules.kind(0.875 * 0.875, 0.875 * 0.875, 0), "a cactus");
	}

	@Test
	void shapesThatAreCovers() {
		assertEquals(TileBuilder.COVER, MaterialRules.kind(0.125, 1, 0), "one layer of snow");
		assertEquals(TileBuilder.COVER, MaterialRules.kind(0.0625, 1, 0), "a carpet");
		assertEquals(TileBuilder.COVER, MaterialRules.kind(0.125, 1, 0), "a rail");
		assertEquals(TileBuilder.COVER, MaterialRules.kind(0.1875, 1, 0), "a closed trapdoor on the floor");
	}

	@Test
	void shapesThatAreLeftOut() {
		assertEquals(0, MaterialRules.kind(0, 0, 0), "no shape at all");
		assertEquals(0, MaterialRules.kind(0.25 * 0.25, 0.25 * 0.25, 0), "a fence post");
		assertEquals(0, MaterialRules.kind(0.125 * 0.625 * 0.125, 0.125 * 0.125, 0), "a torch");
		assertEquals(0, MaterialRules.kind(0.75 * 0.75, 0.75 * 0.75, 0), "sugar cane");
		assertEquals(0, MaterialRules.kind(0.1875, 0.1875, 0), "a door");
		assertEquals(0, MaterialRules.kind(0.1875, 1, 0.8125), "a trapdoor at the top of its block");
		assertEquals(0, MaterialRules.kind(0.875 * 0.875 * 0.0625, 0.875 * 0.875, 0), "a pressure plate");
		assertEquals(0, MaterialRules.kind(0.8 * 0.8 * 0.8, 0.64, 0), "a flower");
	}

	@Test
	void liquids() {
		assertEquals(FarTile.MATERIAL_WATER, MaterialRules.flags("water", MaterialRules.IS_WATER));
		assertEquals(FarTile.MATERIAL_LIQUID, MaterialRules.flags("lava", MaterialRules.IS_OTHER_LIQUID));
		// a liquid is nothing else, whatever its name says
		assertEquals(FarTile.MATERIAL_LIQUID, MaterialRules.flags("molten_glass", MaterialRules.IS_OTHER_LIQUID));
	}

	@Test
	void foliageByWhatTheGameSaysAndByName() {
		assertEquals(FarTile.MATERIAL_FOLIAGE, MaterialRules.flags("oak_leaves", MaterialRules.IS_LEAVES));
		assertEquals(FarTile.MATERIAL_FOLIAGE, MaterialRules.flags("palm_leaves", 0));
		assertEquals(0, MaterialRules.flags("oak_log", 0));
	}

	@Test
	void snowAndIce() {
		assertEquals(FarTile.MATERIAL_SNOW, MaterialRules.flags("snow", MaterialRules.IS_SNOW_OR_ICE));
		assertEquals(FarTile.MATERIAL_SNOW, MaterialRules.flags("blue_ice", 0));
		assertEquals(FarTile.MATERIAL_SNOW, MaterialRules.flags("powder_snow", 0));
		// "ice" inside another word is not ice
		assertEquals(0, MaterialRules.flags("lattice", 0));
		assertEquals(0, MaterialRules.flags("spice_ore", 0));
	}

	@Test
	void built() {
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("oak_planks", MaterialRules.IS_BUILT));
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("stone_bricks", 0));
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("white_stained_glass", 0));
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("andesite_casing", 0));
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("polished_granite", 0));
		assertEquals(FarTile.MATERIAL_BUILT, MaterialRules.flags("rail", 0));
		assertEquals(0, MaterialRules.flags("stone", 0));
		assertEquals(0, MaterialRules.flags("grass_block", 0));
		assertEquals(0, MaterialRules.flags("terracotta", 0));
		assertEquals(0, MaterialRules.flags("sand", 0));
		// "cut" and "rail" as parts of other words are not
		assertEquals(0, MaterialRules.flags("cutlery_ore", 0));
		assertEquals(0, MaterialRules.flags("trail_moss", 0));
	}

	@Test
	void snowOnABuiltThingIsBoth() {
		assertEquals(FarTile.MATERIAL_SNOW | FarTile.MATERIAL_BUILT, MaterialRules.flags("snow_bricks", 0));
	}
}
