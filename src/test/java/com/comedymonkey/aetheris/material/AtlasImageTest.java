package com.comedymonkey.aetheris.material;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AtlasImageTest {
	private static final int DEFAULT = PbrAtlases.pixel(128, 128, 255, 255);

	@Test
	void startsAsTheDefaultAtEveryLevel() {
		AtlasImage image = new AtlasImage(8, 4, 3, DEFAULT);
		assertEquals(3, image.levelCount());
		assertEquals(8 * 4 * 4, image.level(0).capacity());
		assertEquals(4 * 2 * 4, image.level(1).capacity());
		assertEquals(2 * 1 * 4, image.level(2).capacity());
		for (int level = 0; level < 3; level++)
			for (int i = 0; i < image.level(level).capacity(); i += 4)
				assertEquals(DEFAULT, image.level(level).getInt(i));
	}

	@Test
	void aMapIsDrawnInItsTexturesPlaceAndNowhereElse() {
		AtlasImage image = new AtlasImage(8, 8, 1, DEFAULT);
		// a 4x4 texture at (4, 2), whose map says where each pixel came from
		image.place(4, 2, 4, 4, (x, y) -> PbrAtlases.pixel(x, y, 7, 9), 4, 4);
		assertEquals(PbrAtlases.pixel(0, 0, 7, 9), image.level(0).getInt((2 * 8 + 4) * 4));
		assertEquals(PbrAtlases.pixel(3, 3, 7, 9), image.level(0).getInt((5 * 8 + 7) * 4));
		assertEquals(DEFAULT, image.level(0).getInt((2 * 8 + 3) * 4), "the pixel to its left is untouched");
		assertEquals(DEFAULT, image.level(0).getInt((6 * 8 + 4) * 4), "and the one below");
		assertEquals(1, image.placedCount());
	}

	@Test
	void aMapOfAnotherSizeIsFittedToTheTexture() {
		AtlasImage image = new AtlasImage(4, 4, 1, DEFAULT);
		// a 2x2 map stretched over a 4x4 texture: each of its pixels covers a 2x2 block
		image.place(0, 0, 4, 4, (x, y) -> PbrAtlases.pixel(x * 100, y * 100, 0, 255), 2, 2);
		assertEquals(PbrAtlases.pixel(0, 0, 0, 255), image.level(0).getInt((1 * 4 + 1) * 4));
		assertEquals(PbrAtlases.pixel(100, 0, 0, 255), image.level(0).getInt((1 * 4 + 2) * 4));
		assertEquals(PbrAtlases.pixel(100, 100, 0, 255), image.level(0).getInt((3 * 4 + 3) * 4));

		// an 8x8 map shrunk onto a 4x4 texture: every other pixel
		AtlasImage shrunk = new AtlasImage(4, 4, 1, DEFAULT);
		shrunk.place(0, 0, 4, 4, (x, y) -> PbrAtlases.pixel(x, y, 0, 255), 8, 8);
		assertEquals(PbrAtlases.pixel(6, 2, 0, 255), shrunk.level(0).getInt((1 * 4 + 3) * 4));
	}

	@Test
	void smallerLevelsAverageWithinATextureAndLeaveItsNeighbourAlone() {
		AtlasImage image = new AtlasImage(8, 4, 3, DEFAULT);
		// two 4x4 textures side by side: one all 40, one all 200
		image.place(0, 0, 4, 4, (x, y) -> PbrAtlases.pixel(40, 40, 40, 40), 4, 4);
		image.place(4, 0, 4, 4, (x, y) -> PbrAtlases.pixel(x < 2 ? 100 : 200, 200, 200, 200), 4, 4);
		image.buildLevels();
		// level 1 is 4x2: each texture is 2x2 there
		assertEquals(PbrAtlases.pixel(40, 40, 40, 40), image.level(1).getInt((0 * 4 + 1) * 4), "the first texture's right-hand pixel is still 40");
		assertEquals(PbrAtlases.pixel(100, 200, 200, 200), image.level(1).getInt((0 * 4 + 2) * 4));
		assertEquals(PbrAtlases.pixel(200, 200, 200, 200), image.level(1).getInt((1 * 4 + 3) * 4));
		// level 2 is 2x1: one pixel a texture, the average of its four
		assertEquals(PbrAtlases.pixel(40, 40, 40, 40), image.level(2).getInt(0));
		assertEquals(PbrAtlases.pixel(150, 200, 200, 200), image.level(2).getInt(4));
	}

	/**
	 * A specular map's glow is kept as a strength, none being 0, before the smaller levels are made: so one glowing pixel
	 * among three that do not is a quarter of its strength there, not LabPBR's "just under 255", which glows strongly (the
	 * owner, 2026-12-08: "Emissive textures that are far or at too steep an angle look funny").
	 */
	@Test
	void aGlowKeptAsAStrengthAveragesToItsShareInTheSmallerLevels() {
		AtlasImage image = new AtlasImage(4, 2, 2, PbrAtlases.DEFAULT_SPECULAR);
		// a 2x2 texture: one pixel glowing at 200, three not at all; the other half of the image holds no texture
		image.place(0, 0, 2, 2, (x, y) -> PbrAtlases.pixel(0, 10, 0, x == 0 && y == 0 ? 200 : 255), 2, 2);
		image.glowAsStrength();
		image.buildLevels();
		assertEquals(200, image.level(0).getInt(0) >>> 24, "a glowing pixel keeps its strength");
		assertEquals(0, image.level(0).getInt(4) >>> 24, "one that does not glow is none");
		assertEquals(0, image.level(0).getInt(2 * 4) >>> 24, "and so is where no texture is");
		assertEquals(50, image.level(1).getInt(0) >>> 24, "a quarter of the texture glowing is a quarter of the strength");
		assertEquals(0, image.level(1).getInt(4) >>> 24, "where no texture is, none at the smaller level too");
		assertEquals(200, image.leastAlphaPlaced(), "what the maps placed said is still known");
		assertEquals(0, PbrAtlases.none().specular().level(0).getInt(0) >>> 24, "no maps at all: nothing glows");
	}
}
