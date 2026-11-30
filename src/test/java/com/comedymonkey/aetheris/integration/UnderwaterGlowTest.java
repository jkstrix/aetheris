package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UnderwaterGlowTest {
	/** A pixel as NativeImage has it: alpha, blue, green, red from the top byte down. */
	private static int pixel(int red, int green, int blue, int alpha) {
		return alpha << 24 | blue << 16 | green << 8 | red;
	}

	@Test
	void theDrownedsEyesAndMouthGlowAndItsSkinDoesNot() {
		// the colours of the game's own texture: the eyes and mouth (8FF1D7, 65E0DD, 31ADB7), the skin round them (317088, 27514B)
		assertTrue(DrownedGlow.glows(9, 12, 64, 64, pixel(0x8F, 0xF1, 0xD7, 255)));
		assertTrue(DrownedGlow.glows(11, 13, 64, 64, pixel(0x65, 0xE0, 0xDD, 255)));
		assertTrue(DrownedGlow.glows(10, 15, 64, 64, pixel(0x31, 0xAD, 0xB7, 255)));
		assertFalse(DrownedGlow.glows(8, 12, 64, 64, pixel(0x31, 0x70, 0x88, 255)));
		assertFalse(DrownedGlow.glows(8, 8, 64, 64, pixel(0x27, 0x51, 0x4B, 255)));
	}

	@Test
	void onlyTheHeadGlowsWhateverTheTexturesSize() {
		int bright = pixel(0x8F, 0xF1, 0xD7, 255);
		assertTrue(DrownedGlow.glows(31, 15, 64, 64, bright), "the last pixel of the head");
		assertFalse(DrownedGlow.glows(32, 8, 64, 64, bright), "the hat, beside the head");
		assertFalse(DrownedGlow.glows(8, 16, 64, 64, bright), "the body, under the head");
		// (a resource pack's texture at four times the size has its head in the same share of it)
		assertTrue(DrownedGlow.glows(127, 63, 256, 256, bright));
		assertFalse(DrownedGlow.glows(128, 63, 256, 256, bright));
		assertFalse(DrownedGlow.glows(40, 64, 256, 256, bright));
	}

	@Test
	void aPixelThatIsNotThereDoesNotGlow() {
		assertFalse(DrownedGlow.glows(9, 12, 64, 64, pixel(0x8F, 0xF1, 0xD7, 0)));
	}

	@Test
	void aGlowSquidGoesDarkWhenHurtAndBrightensOverTenTicks() {
		assertEquals(1.0, CreatureLights.strength(0), 1e-9);
		assertEquals(0.5, CreatureLights.strength(5), 1e-9);
		assertEquals(0.0, CreatureLights.strength(10), 1e-9);
		assertEquals(0.0, CreatureLights.strength(100), 1e-9, "hurt a moment ago: dark for a hundred ticks");
	}
}
