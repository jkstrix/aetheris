package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;

/** The mean colour and cover of any rectangle of a texture (TextureMeans), which the ray tracer is told a quad looks like. */
class TextureMeansTest {
	/** A texture of {@code width} by {@code height} texels, each given by {@code texel(x, y)} as 0xAABBGGRR. */
	private static TextureMeans texture(int width, int height, IntBinaryOperator texel) {
		ByteBuffer rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				rgba.putInt((y * width + x) * 4, texel.applyAsInt(x, y));
		return TextureMeans.of(rgba, width, height);
	}

	private static float[] mean(TextureMeans means, float u0, float v0, float u1, float v1) {
		float[] out = new float[4];
		means.mean(u0, v0, u1, v1, out);
		return out;
	}

	private static void assertMean(float red, float green, float blue, float covered, float[] found, String what) {
		assertEquals(red, found[0], 2e-3, what + ": red");
		assertEquals(green, found[1], 2e-3, what + ": green");
		assertEquals(blue, found[2], 2e-3, what + ": blue");
		assertEquals(covered, found[3], 2e-3, what + ": covered");
	}

	@Test
	void eachQuarterOfATextureHasItsOwnColourAndTheWholeTheMean() {
		// red, green, blue and white quarters (top left, top right, bottom left, bottom right; v is 0 at the top)
		TextureMeans quarters = texture(8, 8, (x, y) -> x < 4 ? (y < 4 ? 0xFF0000FF : 0xFFFF0000) : (y < 4 ? 0xFF00FF00 : 0xFFFFFFFF));
		assertMean(1, 0, 0, 1, mean(quarters, 0, 0, 0.5f, 0.5f), "top left");
		assertMean(0, 1, 0, 1, mean(quarters, 0.5f, 0, 1, 0.5f), "top right");
		assertMean(0, 0, 1, 1, mean(quarters, 0, 0.5f, 0.5f, 1), "bottom left");
		assertMean(1, 1, 1, 1, mean(quarters, 0.5f, 0.5f, 1, 1), "bottom right");
		assertMean(0.5f, 0.5f, 0.5f, 1, mean(quarters, 0, 0, 1, 1), "all of it");
		assertMean(1, 0, 0, 1, mean(quarters, 0.5f, 0.5f, 0, 0), "a rectangle given either way round");
	}

	@Test
	void transparentTexelsGiveNoColourOnlyLessCover() {
		// a leaf: green where it is, nothing (transparent black) between
		TextureMeans leaf = texture(4, 4, (x, y) -> (x + y) % 2 == 0 ? 0xFF00C000 : 0);
		assertMean(0, 0xC0 / 255f, 0, 0.5f, mean(leaf, 0, 0, 1, 1), "half covered, and green, not dark green");
		float[] none = mean(texture(4, 4, (x, y) -> 0), 0, 0, 1, 1);
		assertEquals(0, none[3], 0, "nothing covered");
		// a texel half see-through counts half
		assertMean(1, 1, 1, 128 / 255f, mean(texture(2, 2, (x, y) -> 0x80FFFFFF), 0, 0, 1, 1), "half see-through");
	}

	@Test
	void aRectangleSmallerThanATexelIsTheTexelItIsInAndOneOutsideIsKeptToTheEdge() {
		TextureMeans quarters = texture(8, 8, (x, y) -> x < 4 ? 0xFF0000FF : 0xFF00FF00);
		assertMean(1, 0, 0, 1, mean(quarters, 0.1f, 0.1f, 0.1f, 0.1f), "a point");
		assertMean(0, 1, 0, 1, mean(quarters, 1.5f, 0.5f, 2, 0.6f), "past the right edge: its last texels");
		assertMean(1, 0, 0, 1, mean(quarters, -1, 0, -0.5f, 1), "past the left: its first");
		assertMean(0.5f, 0.5f, 0, 1, mean(quarters, Float.NaN, 0, 1, 1), "no number: all of it");
	}

	@Test
	void aLargeTextureIsAveragedDownAndKeepsItsMeans() {
		// 1024 across: four times the most a side, so a table of 256; left half red, right half blue, a white row at the top
		int side = TextureMeans.MOST_SIDE * 4;
		TextureMeans large = texture(side, side, (x, y) -> y < 8 ? 0xFFFFFFFF : x < side / 2 ? 0xFF0000FF : 0xFFFF0000);
		assertMean(1, 0, 0, 1, mean(large, 0, 0.5f, 0.5f, 1), "the left half, under the top");
		assertMean(0, 0, 1, 1, mean(large, 0.5f, 0.5f, 1, 1), "the right half");
		assertMean(1, 1, 1, 1, mean(large, 0, 0, 1, 8f / side), "the top row, two texels of the table");
		// and one whose sides do not divide: 300 by 10, averaged by two
		TextureMeans odd = texture(300, 10, (x, y) -> x < 150 ? 0xFF0000FF : 0xFF00FF00);
		assertMean(1, 0, 0, 1, mean(odd, 0, 0, 0.5f, 1), "the left of an odd one");
		assertMean(0, 1, 0, 1, mean(odd, 0.5f, 0, 1, 1), "its right");
	}

	@Test
	void whatCannotBeReadIsAMidGreyAndWhatHasNoTextureIsWhite() {
		assertMean(0.6f, 0.6f, 0.6f, 1, mean(TextureMeans.NONE, 0, 0, 1, 1), "unread");
		assertMean(1, 1, 1, 1, mean(TextureMeans.WHITE, 0.2f, 0.3f, 0.4f, 0.5f), "no texture");
		assertMean(0.6f, 0.6f, 0.6f, 1, mean(TextureMeans.of(ByteBuffer.allocateDirect(0), 0, 0), 0, 0, 1, 1), "an empty texture");
	}
}
