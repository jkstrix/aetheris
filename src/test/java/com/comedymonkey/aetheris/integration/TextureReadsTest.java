package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Textures read for their means without the render thread waiting (TextureReads, as TextureLooks uses it): what comes
 * back is the means reading the texels there and then gave, by the GPU's copy or from the CPU's image, and nothing is
 * left behind on the GPU.
 */
class TextureReadsTest {
	/** Red, green, blue and white quarters of an 8 by 8 texture, as 0xAABBGGRR ints. */
	private static int texel(int x, int y) {
		return x < 4 ? (y < 4 ? 0xFF0000FF : 0xFFFF0000) : (y < 4 ? 0xFF00FF00 : 0xFFFFFFFF);
	}

	private static ByteBuffer bytes(int width, int height) {
		ByteBuffer rgba = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				rgba.putInt((y * width + x) * 4, texel(x, y));
		return rgba;
	}

	private static float[] mean(TextureMeans means, float u0, float v0, float u1, float v1) {
		float[] out = new float[4];
		means.mean(u0, v0, u1, v1, out);
		return out;
	}

	/** Takes everything done, waiting a while for the worker. */
	private static Map<Object, TextureReads.Done> takeAll(TextureReads reads) throws InterruptedException {
		Map<Object, TextureReads.Done> done = new HashMap<>();
		for (int tries = 0; tries < 400 && reads.size() > 0; tries++) {
			reads.poll();
			reads.takeDone(done::put);
			if (reads.size() > 0)
				Thread.sleep(5);
		}
		return done;
	}

	@Test
	void aTextureCopiedByTheGpuComesBackOnceItsFenceHasPassedAsReadingItThenGave() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		GpuTexture texture = device.createTexture(TextureDesc.of("skin", 8, 8, TextureFormat.RGBA8, MemoryCategory.TEXTURE));
		device.texels.put(texture, bytes(8, 8));
		TextureReads reads = new TextureReads();
		Object tag = new Object();
		reads.readGpu("skin", tag, device, texture, 0, 8, 8);
		assertTrue(reads.reading("skin"));
		assertEquals(1, device.textureCopies, "copied into a buffer, not read there and then");
		Map<Object, TextureReads.Done> done = takeAll(reads);
		assertFalse(reads.reading("skin"));
		TextureReads.Done skin = done.get("skin");
		assertNotNull(skin);
		assertSame(tag, skin.tag(), "given back with what the caller knows the texture by");
		float[] expected = mean(TextureMeans.of(bytes(8, 8), 8, 8), 0, 0, 0.5f, 0.5f), found = mean(skin.means(), 0, 0, 0.5f, 0.5f);
		for (int c = 0; c < 4; c++)
			assertEquals(expected[c], found[c], 0);
		texture.close();
		assertTrue(device.leaked().isEmpty(), "its buffer and fence let go of: " + device.leaked());
	}

	@Test
	void aTextureWhoseTexelsAreOnTheCpuIsSummedFromThemAsTheGpusCopyOfThemWouldBe() throws InterruptedException {
		int[] texels = new int[64];
		for (int y = 0; y < 8; y++)
			for (int x = 0; x < 8; x++)
				texels[y * 8 + x] = texel(x, y);
		TextureReads reads = new TextureReads();
		reads.readCpu("map", "the map", texels, 8, 8);
		TextureReads.Done map = takeAll(reads).get("map");
		assertNotNull(map);
		TextureMeans expected = TextureMeans.of(bytes(8, 8), 8, 8);
		for (float[] corner : new float[][] {{0, 0, 0.5f, 0.5f}, {0.5f, 0, 1, 0.5f}, {0, 0.5f, 0.5f, 1}, {0, 0, 1, 1}}) {
			float[] want = mean(expected, corner[0], corner[1], corner[2], corner[3]), got = mean(map.means(), corner[0], corner[1], corner[2], corner[3]);
			for (int c = 0; c < 4; c++)
				assertEquals(want[c], got[c], 0, "the same means, byte for byte the same texels");
		}
	}

	@Test
	void aTextureWithNothingInItIsTakenAsOneThatCannotBeRead() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		GpuTexture empty = device.createTexture(TextureDesc.of("empty", 4, 4, TextureFormat.RGBA8, MemoryCategory.TEXTURE));
		TextureReads reads = new TextureReads();
		reads.readGpu("empty", null, device, empty, 0, 4, 4);
		assertSame(TextureMeans.NONE, takeAll(reads).get("empty").means(), "grey, kept whole, not all holes");
		empty.close();
	}

	@Test
	void forgettingGivesUpEveryReadAndLeavesNothingBehind() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		GpuTexture texture = device.createTexture(TextureDesc.of("skin", 8, 8, TextureFormat.RGBA8, MemoryCategory.TEXTURE));
		TextureReads reads = new TextureReads();
		reads.readGpu("one", null, device, texture, 0, 8, 8);
		reads.readCpu("two", null, new int[64], 8, 8);
		reads.forget();
		assertEquals(0, reads.size());
		Map<Object, TextureReads.Done> none = new HashMap<>();
		reads.takeDone(none::put);
		assertNull(none.get("one"));
		texture.close();
		assertTrue(device.leaked().isEmpty(), "nothing left behind: " + device.leaked());
	}
}
