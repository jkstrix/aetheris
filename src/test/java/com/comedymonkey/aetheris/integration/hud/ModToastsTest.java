package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Another mod's toast on the card: only its background is left out, and only its dark words are lightened. */
class ModToastsTest {
	@Test
	void aTextureOverTheWholeToastIsItsBackground() {
		assertTrue(ModToasts.covers(0, 0, 160, 32, 160, 32));
		assertTrue(ModToasts.covers(1, 1, 159, 31, 160, 32));
		assertFalse(ModToasts.covers(8, 8, 24, 24, 160, 32), "its item's picture is its own");
		assertFalse(ModToasts.covers(3, 28, 157, 29, 160, 32), "a progress bar is its own");
	}

	@Test
	void nothingIsLeftOutOutsideAModsToast() {
		assertFalse(ModToasts.leaveOut(0, 0, 160, 32));
		assertEquals(0xFF000000, ModToasts.text(0xFF000000));
	}

	@Test
	void darkWordsAreLightenedAndLightOnesKept() {
		assertEquals(0xFFFFFFFF, ModToasts.lighten(0xFFFFFFFF));
		assertEquals(0xFFFFFF00, ModToasts.lighten(0xFFFFFF00), "the game's yellow title reads as it is");
		int black = ModToasts.lighten(0xFF000000);
		assertTrue((black & 0xFF) > 180, "black becomes light: " + Integer.toHexString(black));
		int purple = ModToasts.lighten(0xFF500050);
		assertTrue((purple >> 16 & 0xFF) > (purple >> 8 & 0xFF), "the recipe toast's purple keeps its hue: " + Integer.toHexString(purple));
		assertEquals(0, ModToasts.lighten(0x00000000) & 0xFF000000, "an alpha of none (the font's opaque) is kept");
	}
}
