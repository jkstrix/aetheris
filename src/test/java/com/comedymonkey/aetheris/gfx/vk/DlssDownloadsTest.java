package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** NVIDIA's files fetched one after the other as one download, and frame generation's file pinned as DLSS's is. */
class DlssDownloadsTest {
	@TempDir
	Path folder;

	private static byte[] bytes(int count, int seed) {
		byte[] made = new byte[count];
		for (int i = 0; i < count; i++)
			made[i] = (byte) (i * 17 + seed);
		return made;
	}

	private DlssDownload download(String name, byte[] expected, DlssDownload.Source source) {
		return new DlssDownload(folder.resolve(name), DlssFiles.sha256(expected), expected.length, source);
	}

	private static DlssDownload.Source serving(byte[] bytes, AtomicInteger opened) {
		return () -> {
			opened.incrementAndGet();
			return new DlssDownload.Opened(new ByteArrayInputStream(bytes), bytes.length);
		};
	}

	@Test
	void bothFilesComeInTurnAndTheBarIsOverBothTogether() throws IOException {
		byte[] first = bytes(30_000, 1), second = bytes(10_000, 2);
		AtomicInteger opened = new AtomicInteger();
		DlssDownloads downloads = new DlssDownloads(List.of(download("nvngx_dlss.dll", first, serving(first, opened)),
			download("nvngx_dlssg.dll", second, serving(second, opened))));
		DlssDownload.Progress before = downloads.progress();
		assertEquals(DlssDownload.Stage.WAITING, before.stage());
		assertEquals(40_000, before.total());
		assertEquals(0, before.done());
		downloads.run();
		DlssDownload.Progress after = downloads.progress();
		assertEquals(DlssDownload.Stage.DONE, after.stage());
		assertEquals(40_000, after.done());
		assertEquals(100, after.percent());
		assertEquals(2, opened.get());
		assertArrayEquals(first, Files.readAllBytes(folder.resolve("nvngx_dlss.dll")));
		assertArrayEquals(second, Files.readAllBytes(folder.resolve("nvngx_dlssg.dll")));
	}

	@Test
	void theFirstToFailStopsTheRestAndSaysWhy() throws IOException {
		byte[] first = bytes(5_000, 3), second = bytes(5_000, 4);
		AtomicInteger opened = new AtomicInteger();
		DlssDownloads downloads = new DlssDownloads(List.of(download("nvngx_dlss.dll", first, serving(bytes(5_000, 9), opened)),
			download("nvngx_dlssg.dll", second, serving(second, opened))));
		downloads.run();
		DlssDownload.Progress progress = downloads.progress();
		assertEquals(DlssDownload.Stage.FAILED, progress.stage());
		assertEquals(DlssDownload.Failure.MISMATCH, progress.failure());
		assertEquals(0, downloads.current());
		assertEquals(1, opened.get(), "the second was never asked for");
		assertFalse(Files.exists(folder.resolve("nvngx_dlssg.dll")));
	}

	@Test
	void aFirstFileThatCameWholeIsKeptWhenTheSecondFails() throws IOException {
		byte[] first = bytes(5_000, 5), second = bytes(5_000, 6);
		DlssDownloads downloads = new DlssDownloads(List.of(download("nvngx_dlss.dll", first, serving(first, new AtomicInteger())),
			download("nvngx_dlssg.dll", second, () -> {
				throw new DlssDownload.Refused("the server answered 404");
			})));
		downloads.run();
		assertEquals(DlssDownload.Stage.FAILED, downloads.progress().stage());
		assertEquals(DlssDownload.Failure.SERVER, downloads.progress().failure());
		assertEquals(1, downloads.current());
		assertEquals(5_000, downloads.progress().done());
		assertArrayEquals(first, Files.readAllBytes(folder.resolve("nvngx_dlss.dll")));
	}

	@Test
	void aCancelDuringTheFirstLeavesNothingAndTheSecondNeverBegins() throws Exception {
		byte[] first = bytes(200_000, 7), second = bytes(1_000, 8);
		AtomicInteger opened = new AtomicInteger();
		DlssDownloads[] holder = new DlssDownloads[1];
		InputStream slow = new InputStream() {
			private int given;

			@Override
			public int read() {
				return given++ < first.length ? first[given - 1] & 0xFF : -1;
			}

			@Override
			public int read(byte[] into, int offset, int length) {
				// (a cancel comes once a little has arrived)
				if (given > 10_000)
					holder[0].cancel();
				int count = Math.min(length, 4_096);
				for (int i = 0; i < count; i++)
					into[offset + i] = (byte) read();
				return count;
			}
		};
		holder[0] = new DlssDownloads(List.of(download("nvngx_dlss.dll", first, () -> new DlssDownload.Opened(slow, first.length)),
			download("nvngx_dlssg.dll", second, serving(second, opened))));
		holder[0].run();
		assertEquals(DlssDownload.Stage.CANCELLED, holder[0].progress().stage());
		assertNull(holder[0].progress().failure());
		assertEquals(0, opened.get());
		try (var listed = Files.list(folder)) {
			assertEquals(0, listed.count(), "nothing part-written is left");
		}
	}

	@Test
	void frameGenerationsFileIsPinnedAsDlsssIsFromTheSameTag() {
		DlssFiles.Nvidia generation = DlssFiles.Nvidia.FRAME_GENERATION;
		assertEquals("nvngx_dlssg.dll", generation.fileName());
		assertEquals("https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/lib/Windows_x86_64/rel/nvngx_dlssg.dll", generation.url());
		assertEquals(DlssFiles.NVIDIA_URL, DlssFiles.Nvidia.SUPER_RESOLUTION.url());
		assertEquals(7_506_544L, generation.bytes());
		assertTrue(generation.sha256().matches("[0-9a-f]{64}"));
		assertFalse(generation.sha256().equals(DlssFiles.Nvidia.SUPER_RESOLUTION.sha256()));
		// the development builds are never taken unless the developer asks, and never downloaded
		assertFalse(generation.accepts(generation.developmentSha256()));
		assertTrue(generation.accepts(generation.sha256()));
		assertEquals(folder.resolve("aetheris").resolve("nvidia").resolve("nvngx_dlssg.dll"), new DlssFiles(folder).file(generation));
		assertEquals(DlssFiles.GENERATION_BYTES, DlssDownload.of(new DlssFiles(folder), generation).progress().total());
	}
}
