package com.comedymonkey.aetheris.upscale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/** What bringing the world up to the window's size costs in passes, with each setting (stages U3 and U4). */
class UpscalerTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	/** At the window's size there is nothing to do; drawn smaller, one smooth stretch into the window's colour. */
	@Test
	void aStretchOnlyWhenTheWorldIsDrawnSmaller() {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
		try (Upscaler upscaler = new Upscaler(fake, SHADERS)) {
			assertFalse(upscaler.resolve(5, 320, 240, 6, 320, 240));
			assertEquals(0, fake.fullscreenDraws, "the same size: nothing drawn");
			assertTrue(upscaler.resolve(5, 160, 120, 6, 320, 240));
			assertEquals(1, fake.fullscreenDraws);
			assertTrue(upscaler.resolve(5, 160, 120, 6, 320, 240));
			assertEquals(2, fake.fullscreenDraws);
			assertEquals(2, upscaler.passes());
		}
		assertEquals(java.util.List.of(), fake.leaked().stream().filter(label -> !label.startsWith("texture upscale/")).toList(),
			"nothing of the upscaler's own is left open (the game's textures it imported are the game's)");
	}
}
