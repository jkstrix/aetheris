package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.dlss.DlssFiles;

/**
 * The ray reconstruction spike's self-test, all that needs no graphics card: its switch, the noise it puts on the
 * pattern, and how it judges what comes back (a picture denoised passes, one merely brought up with its noise does not).
 */
class RayReconstructionCheckTest {
	private static final int RENDER_WIDTH = 256, RENDER_HEIGHT = 144, OUTPUT_WIDTH = 512, OUTPUT_HEIGHT = 288;

	@Test
	void theSwitchIsOffByDefaultAndTheSharedDeviceNeverAsksForRayReconstruction() {
		assertEquals("aetheris.dlssRayReconstruction", RayReconstructionCheck.SWITCH);
		String was = System.clearProperty(RayReconstructionCheck.SWITCH);
		try {
			assertFalse(RayReconstructionCheck.wanted());
			System.setProperty(RayReconstructionCheck.SWITCH, "true");
			assertTrue(RayReconstructionCheck.wanted());
		} finally {
			if (was == null)
				System.clearProperty(RayReconstructionCheck.SWITCH);
			else
				System.setProperty(RayReconstructionCheck.SWITCH, was);
		}
		// ray reconstruction runs on the device DLSS, presenting and frame generation share, so its needs are asked ahead too
		assertTrue(VulkanDevices.AHEAD.contains(DlssFiles.Nvidia.RAY_RECONSTRUCTION));
		assertTrue(VulkanDevices.AHEAD.contains(DlssFiles.Nvidia.SUPER_RESOLUTION) && VulkanDevices.AHEAD.contains(DlssFiles.Nvidia.FRAME_GENERATION));
	}

	@Test
	void theNoiseIsEvenCentredAndSharedByNoNeighbourFrameOrChannel() {
		int n = RayReconstructionCheck.NOISE;
		long sum = 0, absolute = 0, count = 0, sideBySide = 0, frameToFrame = 0, channelToChannel = 0;
		int least = Integer.MAX_VALUE, most = Integer.MIN_VALUE;
		for (int y = 0; y < 64; y++)
			for (int x = 0; x < 64; x++) {
				int here = RayReconstructionCheck.noise(x, y, 7, 0);
				least = Math.min(least, here);
				most = Math.max(most, here);
				sum += here;
				absolute += Math.abs(here);
				count++;
				sideBySide += (long) here * RayReconstructionCheck.noise(x + 1, y, 7, 0);
				frameToFrame += (long) here * RayReconstructionCheck.noise(x, y, 8, 0);
				channelToChannel += (long) here * RayReconstructionCheck.noise(x, y, 7, 1);
			}
		assertEquals(-n, least);
		assertEquals(n, most);
		assertEquals(0, (double) sum / count, 1.0);
		assertEquals(n / 2.0, (double) absolute / count, 1.0);
		// correlations near 0, against a variance of about n * n / 3
		double variance = n * (n + 1) / 3.0;
		assertEquals(0, sideBySide / (double) count / variance, 0.06);
		assertEquals(0, frameToFrame / (double) count / variance, 0.06);
		assertEquals(0, channelToChannel / (double) count / variance, 0.06);
	}

	@Test
	void thePatternIsTheBlocksWithoutNoiseForTheAlbedoAndWithItForTheColour() {
		ByteBuffer albedo = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4), colour = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4);
		RayReconstructionCheck.pattern(albedo, RENDER_WIDTH, RENDER_HEIGHT, 0, 0, -1);
		RayReconstructionCheck.pattern(colour, RENDER_WIDTH, RENDER_HEIGHT, 0, 0, 3);
		int differ = 0;
		for (int i = 0; i < RENDER_WIDTH * RENDER_HEIGHT; i++) {
			int clean = albedo.getInt(i * 4), noisy = colour.getInt(i * 4);
			int x = i % RENDER_WIDTH, y = i / RENDER_WIDTH;
			assertEquals(DlssCheck.blockColour(x / DlssCheck.BLOCK, y / DlssCheck.BLOCK), clean);
			for (int shift = 0; shift < 24; shift += 8)
				assertTrue(Math.abs((clean >>> shift & 0xFF) - (noisy >>> shift & 0xFF)) <= RayReconstructionCheck.NOISE);
			if (clean != noisy)
				differ++;
		}
		assertTrue(differ > RENDER_WIDTH * RENDER_HEIGHT * 9 / 10, "nearly every pixel is off somewhere");
	}

	@Test
	void enoughFramesForTheGuidesJitter() {
		assertEquals(32, RayReconstructionCheck.phases(RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT));
		assertEquals(64, RayReconstructionCheck.frames(RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT));
		// ultra performance's ratio of 3 asks for more than 32 already (8 times the square of the ratio)
		assertEquals(72, RayReconstructionCheck.phases(1280, 720, 3840, 2160));
	}

	/** The pattern at output size as a perfect denoise and upscale would give it. */
	private static ByteBuffer perfect() {
		ByteBuffer pixels = ByteBuffer.allocate(OUTPUT_WIDTH * OUTPUT_HEIGHT * 4).order(ByteOrder.nativeOrder());
		for (int y = 0; y < OUTPUT_HEIGHT; y++)
			for (int x = 0; x < OUTPUT_WIDTH; x++)
				pixels.putInt(DlssCheck.blockColour((x / 2) / DlssCheck.BLOCK, (y / 2) / DlssCheck.BLOCK));
		return pixels.flip();
	}

	@Test
	void aDenoisedPicturePassesAndOneBroughtUpWithItsNoiseDoesNot() {
		assertTrue(RayReconstructionCheck.judge(perfect(), RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT).contains("worst 0"));

		// a little left over everywhere, as a few frames' denoising may leave it
		ByteBuffer nearly = perfect();
		for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++)
			nearly.putInt(i * 4, nearly.getInt(i * 4) + 0x00040404);
		RayReconstructionCheck.judge(nearly, RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT);

		// the noisy frame brought up by doubling its pixels: within the tolerance pixel by pixel at most places, but the
		// noise is all still there, so the mean gives it away (or a pixel off by more than the tolerance does)
		ByteBuffer noisy = ByteBuffer.allocate(RENDER_WIDTH * RENDER_HEIGHT * 4).order(ByteOrder.nativeOrder());
		RayReconstructionCheck.pattern(noisy, RENDER_WIDTH, RENDER_HEIGHT, 0, 0, 5);
		ByteBuffer doubled = ByteBuffer.allocate(OUTPUT_WIDTH * OUTPUT_HEIGHT * 4).order(ByteOrder.nativeOrder());
		for (int y = 0; y < OUTPUT_HEIGHT; y++)
			for (int x = 0; x < OUTPUT_WIDTH; x++)
				doubled.putInt(noisy.getInt(((y / 2) * RENDER_WIDTH + x / 2) * 4));
		doubled.flip();
		assertThrows(IllegalStateException.class, () -> RayReconstructionCheck.judge(doubled, RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT));

		// the noise at a third of its reach, everywhere: still too much on the mean, though no pixel is past the tolerance
		ByteBuffer third = perfect();
		for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++) {
			int off = (i % 2 == 0 ? 1 : -1) * (RayReconstructionCheck.NOISE / 3 + 1);
			int colour = third.getInt(i * 4), moved = 0xFF000000;
			for (int shift = 0; shift < 24; shift += 8)
				moved |= ((colour >>> shift & 0xFF) + off) << shift;
			third.putInt(i * 4, moved);
		}
		String said = assertThrows(IllegalStateException.class, () -> RayReconstructionCheck.judge(third, RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT))
			.getMessage();
		assertTrue(said.contains("noise was left in"), said);

		ByteBuffer untouched = perfect();
		for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++)
			untouched.putInt(i * 4, 0xFFFF00FF);
		assertTrue(assertThrows(IllegalStateException.class, () -> RayReconstructionCheck.judge(untouched, RENDER_WIDTH, RENDER_HEIGHT, OUTPUT_WIDTH, OUTPUT_HEIGHT))
			.getMessage().contains("did not write"));
	}
}
