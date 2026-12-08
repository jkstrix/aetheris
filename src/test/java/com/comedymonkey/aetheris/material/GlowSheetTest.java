package com.comedymonkey.aetheris.material;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The glowing parts of textures, as drawn again over items and armour (GlowSheet). */
class GlowSheetTest {
	private static int specular(int alpha) {
		return PbrAtlases.pixel(0, 0, 0, alpha);
	}

	@Test
	void aPixelGlowsInItsOwnColourByTheStrengthItsSpecularMapGives() {
		int colour = PbrAtlases.pixel(200, 100, 50, 255);
		// (LabPBR: 255 is no glow at all, 254 the strongest)
		assertEquals(0, GlowSheet.texel(colour, specular(255)));
		assertEquals(colour, GlowSheet.texel(colour, specular(254)));
		assertEquals(PbrAtlases.pixel(100, 50, 25, 255), GlowSheet.texel(colour, specular(127)));
		assertEquals(0, GlowSheet.texel(colour, specular(0)), "a strength of nothing is clear");
	}

	@Test
	void aPixelThatIsNotThereDoesNotGlow() {
		assertEquals(0, GlowSheet.texel(PbrAtlases.pixel(200, 100, 50, 10), specular(254)));
		assertEquals(0, GlowSheet.texel(PbrAtlases.pixel(0, 0, 0, 255), specular(254)), "black gives off nothing, and leaves no mark");
	}

	@Test
	void aTextureWithNothingGlowingHasNoGlow() {
		int colour = PbrAtlases.pixel(255, 255, 255, 255);
		assertNull(GlowSheet.glow(new int[] {colour, colour}, new int[] {specular(255), specular(255)}));
		assertArrayEquals(new int[] {0, colour}, GlowSheet.glow(new int[] {colour, colour}, new int[] {specular(255), specular(254)}));
	}

	@Test
	void texturesAreLaidOutApartWithinTheSheet() {
		int[] widths = {16, 32, 16, 64, 16, 16, 128, 16}, heights = {16, 32, 16, 64, 16, 32, 128, 16};
		GlowSheet.Layout layout = GlowSheet.pack(widths, heights, 4096);
		assertEquals(Integer.bitCount(layout.width()), 1, "a power of two wide");
		for (int i = 0; i < widths.length; i++) {
			GlowSheet.Place a = layout.places()[i];
			assertNotNull(a);
			assertEquals(widths[i], a.width());
			assertEquals(heights[i], a.height());
			assertTrue(a.x() >= GlowSheet.BETWEEN && a.y() >= GlowSheet.BETWEEN && a.x() + a.width() + GlowSheet.BETWEEN <= layout.width()
				&& a.y() + a.height() + GlowSheet.BETWEEN <= layout.height(), "within the sheet, clear of its edge");
			for (int j = 0; j < i; j++) {
				GlowSheet.Place b = layout.places()[j];
				boolean apart = a.x() >= b.x() + b.width() + GlowSheet.BETWEEN || b.x() >= a.x() + a.width() + GlowSheet.BETWEEN
					|| a.y() >= b.y() + b.height() + GlowSheet.BETWEEN || b.y() >= a.y() + a.height() + GlowSheet.BETWEEN;
				assertTrue(apart, i + " and " + j + " lie on one another");
			}
		}
		assertTrue((long) layout.width() * layout.height() < 4L * (128 * 128 + 64 * 64 + 32 * 32 + 16 * 32 + 4 * 16 * 16), "not far larger than what it holds");
	}

	@Test
	void whatDoesNotFitIsLeftOutAndTheRestKept() {
		GlowSheet.Layout layout = GlowSheet.pack(new int[] {16, 200, 16}, new int[] {16, 16, 200}, 64);
		assertNotNull(layout.places()[0]);
		assertNull(layout.places()[1], "wider than the sheet may be");
		assertNull(layout.places()[2], "taller than the sheet may be");
		assertTrue(layout.width() <= 64 && layout.height() <= 64);
		assertEquals(0, GlowSheet.pack(new int[0], new int[0], 64).places().length);
	}
}
