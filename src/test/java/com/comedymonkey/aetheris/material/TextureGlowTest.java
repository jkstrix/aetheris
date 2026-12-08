package com.comedymonkey.aetheris.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * What a texture's glowing parts give (the setting Glowing Textures Give Light): the light the texture gives off as a
 * whole, and the light lent within it by its own relief.
 */
class TextureGlowTest {
	private static final int SIZE = 16;
	private static final int GREY = PbrAtlases.pixel(128, 128, 128, 255), ORANGE = PbrAtlases.pixel(255, 128, 0, 255);

	/** A specular pixel giving off light at a strength of 255ths (255 itself means none, as LabPBR has it). */
	private static int glowing(int strength) {
		return PbrAtlases.pixel(0, 10, 0, strength);
	}

	/** A normal map's pixel: leaning across and down by so many 127ths, at a height (255 the face, 0 a quarter block down). */
	private static int relief(int across, int down, int height) {
		return PbrAtlases.pixel(128 + across, 128 + down, 255, height);
	}

	private static int[] filled(int pixel) {
		int[] pixels = new int[SIZE * SIZE];
		Arrays.fill(pixels, pixel);
		return pixels;
	}

	/** Grey rock with a vein of orange down column 8, glowing at 200 of 255. */
	private static int[][] vein(boolean sunk) {
		int[] colour = filled(GREY), normal = filled(PbrAtlases.DEFAULT_NORMAL), specular = filled(PbrAtlases.DEFAULT_SPECULAR);
		for (int y = 0; y < SIZE; y++) {
			colour[y * SIZE + 8] = ORANGE;
			specular[y * SIZE + 8] = glowing(200);
			if (sunk) {
				// the vein lies low, and the rock either side of it leans in towards it
				normal[y * SIZE + 8] = relief(0, 0, 128);
				normal[y * SIZE + 7] = relief(90, 0, 200);
				normal[y * SIZE + 9] = relief(-90, 0, 200);
			}
		}
		return new int[][] {colour, normal, specular};
	}

	private static float red(int pixel) {
		return TextureGlow.lentBy(pixel & 255);
	}

	@Test
	void aTextureWithNothingGlowingGivesAndLendsNothing() {
		assertNull(TextureGlow.light(SIZE, SIZE, filled(GREY), filled(PbrAtlases.DEFAULT_SPECULAR)));
		assertNull(TextureGlow.lent(SIZE, SIZE, filled(GREY), filled(PbrAtlases.DEFAULT_NORMAL), filled(PbrAtlases.DEFAULT_SPECULAR)));
		assertEquals(0, TextureGlow.strength(PbrAtlases.DEFAULT_SPECULAR), "an alpha of 255 is no light, as LabPBR has it");
		assertEquals(200 / 255f, TextureGlow.strength(glowing(200)));
	}

	@Test
	void theLightGivenIsTheMeanOfWhatGlowsInItsColour() {
		int[][] vein = vein(false);
		TextureGlow.Light light = TextureGlow.light(SIZE, SIZE, vein[0], vein[2]);
		assertNotNull(light);
		// one column of sixteen, at 200 of 255, pure red at its brightest
		assertEquals(200 / 255f / 16, light.power(), 1e-5);
		assertEquals(1, light.red(), 1e-6);
		assertEquals(Math.pow(128 / 255.0, 2.2), light.green(), 1e-5);
		assertEquals(0, light.blue());
		// all of it white and at full strength: as much as a texture can give
		assertEquals(1, TextureGlow.light(SIZE, SIZE, filled(-1), filled(glowing(254))).power(), 0.01);
	}

	@Test
	void theGlowIsLentToThePixelsBesideItAndLessFartherOff() {
		int[][] vein = vein(false);
		int[] lent = TextureGlow.lent(SIZE, SIZE, vein[0], vein[1], vein[2]);
		assertNotNull(lent);
		int row = 8 * SIZE;
		assertTrue(red(lent[row + 7]) > 0.02f, "the rock beside the vein is lit: " + red(lent[row + 7]));
		assertTrue(red(lent[row + 7]) > red(lent[row + 6]) && red(lent[row + 6]) > red(lent[row + 5]), "and less the farther from it");
		assertEquals(red(lent[row + 7]), red(lent[row + 9]), 1e-6, "alike on both sides");
		assertEquals(0, lent[row + 8 - TextureGlow.reach(SIZE) - 1] & 0xFFFFFF, "and not at all beyond its reach");
		// in the vein's colour: orange, with no blue
		assertTrue((lent[row + 7] >>> 8 & 255) > 0 && (lent[row + 7] >>> 8 & 255) < (lent[row + 7] & 255));
		assertEquals(0, lent[row + 7] >>> 16 & 255);
		assertEquals(255, lent[row + 7] >>> 24);
		// the vein itself is drawn with its own light already: lent less by as much as it glows
		assertTrue(red(lent[row + 8]) < red(lent[row + 7]));
	}

	@Test
	void aSunkenVeinLightsTheWallsThatLeanTowardsItMost() {
		int[][] flat = vein(false), sunk = vein(true);
		int[] onFlat = TextureGlow.lent(SIZE, SIZE, flat[0], flat[1], flat[2]), onSunk = TextureGlow.lent(SIZE, SIZE, sunk[0], sunk[1], sunk[2]);
		int row = 8 * SIZE;
		assertTrue(red(onSunk[row + 7]) > 1.5f * red(onFlat[row + 7]), "the wall of the crack takes more than flat rock beside a flat vein: "
			+ red(onSunk[row + 7]) + " against " + red(onFlat[row + 7]));
		// a wall leaning away from the vein takes less than one leaning towards it
		int[] away = sunk[1].clone();
		for (int y = 0; y < SIZE; y++)
			away[y * SIZE + 7] = relief(-90, 0, 200);
		int[] turned = TextureGlow.lent(SIZE, SIZE, sunk[0], away, sunk[2]);
		assertTrue(red(turned[row + 7]) < 0.5f * red(onSunk[row + 7]));
	}

	@Test
	void theLightDoesNotGoRoundTheTexturesEdge() {
		int[] colour = filled(GREY), specular = filled(PbrAtlases.DEFAULT_SPECULAR);
		for (int y = 0; y < SIZE; y++) {
			colour[y * SIZE] = ORANGE;
			specular[y * SIZE] = glowing(200);
		}
		int[] lent = TextureGlow.lent(SIZE, SIZE, colour, filled(PbrAtlases.DEFAULT_NORMAL), specular);
		assertTrue(red(lent[8 * SIZE + 1]) > 0);
		assertEquals(0, lent[8 * SIZE + 15] & 0xFFFFFF);
	}

	@Test
	void whatIsKeptReadsBackAsTheLight() {
		for (float light : new float[] {0, 0.01f, 0.2f, 1, 3})
			assertEquals(light, TextureGlow.lentBy(TextureGlow.stored(light)), 0.02f + light * 0.02f);
		assertEquals(255, TextureGlow.stored(50));
		assertEquals(2, TextureGlow.reach(8));
		assertEquals(4, TextureGlow.reach(16));
		assertEquals(TextureGlow.MOST_REACH, TextureGlow.reach(512));
	}

	@Test
	void theAtlasesKeepTheLentLightAndHaveNoneByDefault() {
		assertTrue(!PbrAtlases.none().anyLent());
		assertEquals(1, PbrAtlases.none().lent().width());
		AtlasImage lent = new AtlasImage(16, 16, 1, PbrAtlases.NOTHING_LENT);
		int[][] vein = vein(false);
		int[] pixels = TextureGlow.lent(SIZE, SIZE, vein[0], vein[1], vein[2]);
		lent.place(0, 0, SIZE, SIZE, (x, y) -> pixels[y * SIZE + x], SIZE, SIZE);
		assertTrue(new PbrAtlases(new AtlasImage(1, 1, 1, 0), new AtlasImage(1, 1, 1, 0), 1, 1, 0, 0, lent).anyLent());
		assertTrue(Arrays.equals(pixels, lent.pixels(0, 0, SIZE, SIZE)), "a texture's pixels read back as placed");
	}
}
