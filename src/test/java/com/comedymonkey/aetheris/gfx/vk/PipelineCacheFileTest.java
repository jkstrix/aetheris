package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pipeline cache kept between runs: what is given to the driver, and how the file is written. */
class PipelineCacheFileTest {
	private static final int NVIDIA = 0x10DE, CARD = 0x2B85;
	private static final byte[] UUID = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

	@TempDir
	Path folder;

	/** Cache data as a driver writes it: the version-one header in the machine's byte order, then its own bytes. */
	private static byte[] cache(int headerBytes, int version, int vendor, int device, byte[] uuid, int bodyBytes) {
		ByteBuffer data = ByteBuffer.allocate(PipelineCacheFile.HEADER_BYTES + bodyBytes).order(ByteOrder.nativeOrder());
		data.putInt(headerBytes).putInt(version).putInt(vendor).putInt(device).put(uuid);
		for (int i = 0; i < bodyBytes; i++)
			data.put((byte) (i * 31));
		return data.array();
	}

	private static byte[] ours(int bodyBytes) {
		return cache(PipelineCacheFile.HEADER_BYTES, PipelineCacheFile.VERSION_ONE, NVIDIA, CARD, UUID, bodyBytes);
	}

	@Test
	void dataWrittenForThisCardAndDriverIsTaken() {
		assertTrue(PipelineCacheFile.matches(ours(100), NVIDIA, CARD, UUID));
		assertTrue(PipelineCacheFile.matches(ours(0), NVIDIA, CARD, UUID), "a header and nothing more is still well formed");
	}

	@Test
	void dataFromAnotherCardOrDriverOrCutShortIsNotGivenToTheDriver() {
		byte[] otherDriver = UUID.clone();
		otherDriver[15] ^= 1;
		assertFalse(PipelineCacheFile.matches(ours(100), NVIDIA, CARD, otherDriver), "the driver was updated: its cache identifier changed");
		assertFalse(PipelineCacheFile.matches(ours(100), 0x1002, CARD, UUID), "another vendor's card");
		assertFalse(PipelineCacheFile.matches(ours(100), NVIDIA, CARD + 1, UUID), "another card");
		assertFalse(PipelineCacheFile.matches(cache(32, 2, NVIDIA, CARD, UUID, 100), NVIDIA, CARD, UUID), "a header version this was not written for");
		assertFalse(PipelineCacheFile.matches(cache(16, 1, NVIDIA, CARD, UUID, 100), NVIDIA, CARD, UUID), "a header that says it is smaller than a header");
		assertFalse(PipelineCacheFile.matches(cache(1000, 1, NVIDIA, CARD, UUID, 100), NVIDIA, CARD, UUID), "a header longer than the data");
		assertFalse(PipelineCacheFile.matches(cache(-1, 1, NVIDIA, CARD, UUID, 100), NVIDIA, CARD, UUID), "a header size beyond any int");
		byte[] cut = new byte[20];
		System.arraycopy(ours(100), 0, cut, 0, cut.length);
		assertFalse(PipelineCacheFile.matches(cut, NVIDIA, CARD, UUID), "cut short inside the header");
		assertFalse(PipelineCacheFile.matches(new byte[0], NVIDIA, CARD, UUID));
	}

	@Test
	void whatIsWrittenIsReadBackWholeIntoAFolderMadeForIt() throws IOException {
		Path file = folder.resolve("aetheris").resolve("vulkan-pipeline-cache.bin");
		byte[] data = ours(5000);
		PipelineCacheFile.write(file, data);
		assertArrayEquals(data, PipelineCacheFile.read(file, NVIDIA, CARD, UUID));
		try (Stream<Path> left = Files.list(file.getParent())) {
			assertEquals(1, left.count(), "no part-written file is left beside it");
		}
	}

	@Test
	void writingAgainReplacesTheOldData() throws IOException {
		Path file = folder.resolve("cache.bin");
		PipelineCacheFile.write(file, ours(5000));
		byte[] newer = ours(40);
		PipelineCacheFile.write(file, newer);
		assertArrayEquals(newer, PipelineCacheFile.read(file, NVIDIA, CARD, UUID));
	}

	@Test
	void noFileOrAForeignOneGivesNothing() throws IOException {
		assertNull(PipelineCacheFile.read(folder.resolve("absent.bin"), NVIDIA, CARD, UUID));
		Path file = folder.resolve("cache.bin");
		PipelineCacheFile.write(file, ours(100));
		assertNull(PipelineCacheFile.read(file, NVIDIA, CARD + 1, UUID), "written on another card: read as no cache at all");
		Files.write(file, new byte[] {1, 2, 3});
		assertNull(PipelineCacheFile.read(file, NVIDIA, CARD, UUID), "not cache data at all");
	}
}
