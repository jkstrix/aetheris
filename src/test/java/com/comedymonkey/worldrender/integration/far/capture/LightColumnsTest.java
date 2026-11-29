package com.comedymonkey.worldrender.integration.far.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LightColumnsTest {
	/** Writes one block's light into a section of the copy, as the game packs it: half a byte a block, y then z then x. */
	private static void put(LightColumns light, int layer, int section, int x, int y, int z, int value) {
		int index = y << 8 | z << 4 | x;
		int at = light.offset(layer, section) + (index >> 1);
		int shift = (index & 1) << 2;
		light.data()[at] = (byte) (light.data()[at] & ~(15 << shift) | value << shift);
		light.setArray(layer, section);
	}

	@Test
	void readsABlocksLightFromItsSection() {
		LightColumns light = new LightColumns();
		light.reset(-4, 25, true);
		put(light, LightColumns.SKY, 6, 3, 5, 9, 11);
		put(light, LightColumns.SKY, 6, 4, 5, 9, 7);
		put(light, LightColumns.BLOCK, 6, 3, 5, 9, 14);
		// section 6 from the bottom of a world that starts at section -4 is blocks 32 to 47
		assertEquals(11, light.sky(3, 37, 9));
		assertEquals(7, light.sky(4, 37, 9));
		assertEquals(0, light.sky(5, 37, 9));
		assertEquals(14, light.block(3, 37, 9));
		assertEquals(0, light.block(4, 37, 9));
	}

	@Test
	void aSectionWithOneValueThroughout() {
		LightColumns light = new LightColumns();
		light.reset(0, 5, true);
		light.setUniform(LightColumns.SKY, 2, 15);
		light.setUniform(LightColumns.BLOCK, 2, 4);
		assertEquals(15, light.sky(0, 40, 0));
		assertEquals(4, light.block(15, 47, 15));
	}

	@Test
	void absentSkyLightIsThatOfTheBottomOfTheNearestSectionAbove() {
		LightColumns light = new LightColumns();
		light.reset(0, 6, true);
		put(light, LightColumns.SKY, 4, 2, 0, 2, 9);
		put(light, LightColumns.SKY, 4, 2, 7, 2, 3);
		// sections 1 to 3 have no light of their own
		assertEquals(9, light.sky(2, 20, 2));
		assertEquals(9, light.sky(2, 63, 2));
		assertEquals(0, light.sky(3, 20, 2));
		// nothing above section 5: open sky
		assertEquals(15, light.sky(2, 85, 2));
	}

	@Test
	void outsideTheWorld() {
		LightColumns light = new LightColumns();
		light.reset(-4, 25, true);
		assertEquals(15, light.sky(0, 400, 0));
		assertEquals(0, light.sky(0, -100, 0));
		assertEquals(0, light.block(0, 400, 0));
		assertEquals(0, light.block(0, -100, 0));
	}

	@Test
	void aDimensionWithNoSkyHasNoSkyLight() {
		LightColumns light = new LightColumns();
		light.reset(0, 17, false);
		assertEquals(0, light.sky(0, 300, 0));
		assertEquals(0, light.sky(0, 30, 0));
	}

	@Test
	void usedAgainItForgetsTheLastChunk() {
		LightColumns light = new LightColumns();
		light.reset(0, 5, true);
		put(light, LightColumns.SKY, 1, 0, 0, 0, 2);
		put(light, LightColumns.BLOCK, 1, 0, 0, 0, 13);
		light.reset(0, 5, true);
		assertEquals(15, light.sky(0, 16, 0));
		assertEquals(0, light.block(0, 16, 0));
	}
}
