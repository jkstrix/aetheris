package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

/** The start-up check's own arithmetic: the pattern it writes and how it judges what DLSS gives back. */
class DlssCheckTest {
	private static final int RENDER_WIDTH = 256, RENDER_HEIGHT = 144, OUTPUT_WIDTH = 512, OUTPUT_HEIGHT = 288;

	/** The pattern at output size as a perfect upscale would give it: each output pixel the colour of its block. */
	private static ByteBuffer perfect() {
		ByteBuffer pixels = ByteBuffer.allocate(OUTPUT_WIDTH * OUTPUT_HEIGHT * 4).order(ByteOrder.nativeOrder());
		for (int y = 0; y < OUTPUT_HEIGHT; y++)
			for (int x = 0; x < OUTPUT_WIDTH; x++)
				pixels.putInt(DlssCheck.blockColour((x / 2) / DlssCheck.BLOCK, (y / 2) / DlssCheck.BLOCK));
		return pixels.flip();
	}

	@Test
	void neighbouringBlocksDifferByFarMoreThanTheTolerance() {
		for (int by = 0; by < 12; by++)
			for (int bx = 0; bx < 20; bx++) {
				int here = DlssCheck.blockColour(bx, by);
				for (int[] step : new int[][] {{1, 0}, {0, 1}}) {
					int there = DlssCheck.blockColour(bx + step[0], by + step[1]);
					int most = 0;
					for (int shift = 0; shift < 24; shift += 8)
						most = Math.max(most, Math.abs((here >>> shift & 0xFF) - (there >>> shift & 0xFF)));
					assertTrue(most > 2 * DlssCheck.TOLERANCE, "blocks " + bx + "," + by + " and the next differ by only " + most);
				}
			}
	}

	@Test
	void aPerfectUpscalePasses() {
		String said = DlssCheck.judge(perfect(), RENDER_WIDTH, RENDER_HEIGHT);
		assertTrue(said.contains("worst 0"), said);
	}

	@Test
	void smallDifferencesInsideBlocksAndAnythingAtTheirEdgesAreAllowed() {
		ByteBuffer pixels = perfect();
		for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++) {
			int colour = pixels.getInt(i * 4);
			// every channel a little off, as 8-bit working precision would leave it
			pixels.putInt(i * 4, colour + 0x000A0A0A);
		}
		// a whole column of edge pixels wrong: block edges are not judged
		for (int y = 0; y < OUTPUT_HEIGHT; y++)
			pixels.putInt((y * OUTPUT_WIDTH + 32) * 4, 0xFF000000);
		DlssCheck.judge(pixels, RENDER_WIDTH, RENDER_HEIGHT);
	}

	@Test
	void anUntouchedShuffledOrHalfSizeOutputFails() {
		ByteBuffer untouched = perfect();
		for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++)
			untouched.putInt(i * 4, 0xFFFF00FF);
		assertTrue(assertThrows(IllegalStateException.class, () -> DlssCheck.judge(untouched, RENDER_WIDTH, RENDER_HEIGHT)).getMessage().contains("did not write"));

		// two blocks swapped, as a layout fault between the APIs would swap them
		ByteBuffer shuffled = perfect();
		for (int y = 0; y < 32; y++)
			for (int x = 0; x < 32; x++) {
				int a = (y * OUTPUT_WIDTH + x) * 4, b = (y * OUTPUT_WIDTH + x + 32) * 4;
				int keep = shuffled.getInt(a);
				shuffled.putInt(a, shuffled.getInt(b));
				shuffled.putInt(b, keep);
			}
		assertThrows(IllegalStateException.class, () -> DlssCheck.judge(shuffled, RENDER_WIDTH, RENDER_HEIGHT));

		// the low-resolution picture copied into the corner unscaled
		ByteBuffer corner = ByteBuffer.allocate(OUTPUT_WIDTH * OUTPUT_HEIGHT * 4).order(ByteOrder.nativeOrder());
		for (int y = 0; y < OUTPUT_HEIGHT; y++)
			for (int x = 0; x < OUTPUT_WIDTH; x++)
				corner.putInt(DlssCheck.blockColour(x / DlssCheck.BLOCK, y / DlssCheck.BLOCK));
		assertThrows(IllegalStateException.class, () -> DlssCheck.judge(corner.flip(), RENDER_WIDTH, RENDER_HEIGHT));
	}

	@Test
	void thePatternMovesWithTheJitter() {
		ByteBuffer still = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4), moved = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4);
		DlssCheck.pattern(still, RENDER_WIDTH, RENDER_HEIGHT, 0, 0);
		DlssCheck.pattern(moved, RENDER_WIDTH, RENDER_HEIGHT, 0.4f, 0);
		// the first pixel of a block has its centre 0.5 inside the block: moved right by 0.4 it is still that block's
		int edge = DlssCheck.BLOCK * 4;
		assertTrue(still.getInt(edge * 4) == moved.getInt(edge * 4));
		// and moved right by 0.6 it shows the block before
		ByteBuffer further = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4);
		DlssCheck.pattern(further, RENDER_WIDTH, RENDER_HEIGHT, 0.6f, 0);
		assertNotEquals(still.getInt(edge * 4), further.getInt(edge * 4));
		assertTrue(further.getInt(edge * 4) == DlssCheck.blockColour(3, 0));
	}
}
