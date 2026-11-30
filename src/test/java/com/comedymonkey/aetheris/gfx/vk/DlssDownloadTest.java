package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Fetching NVIDIA's library: progress, the checks on what comes, and that nothing part-written is ever left behind. */
class DlssDownloadTest {
	@TempDir
	Path folder;

	private static byte[] bytes(int count, int seed) {
		byte[] made = new byte[count];
		for (int i = 0; i < count; i++)
			made[i] = (byte) (i * 31 + seed);
		return made;
	}

	private List<Path> files() throws IOException {
		try (Stream<Path> listed = Files.list(folder)) {
			return listed.toList();
		}
	}

	private Path target() {
		return folder.resolve("nvngx_dlss.dll");
	}

	private DlssDownload download(byte[] expected, DlssDownload.Source source) {
		return new DlssDownload(target(), DlssFiles.sha256(expected), expected.length, source);
	}

	@Test
	void progressIsTheShareOfBytesComeAndReadsAsAPlayerWould() {
		DlssDownload.Progress half = new DlssDownload.Progress(DlssDownload.Stage.DOWNLOADING, 29_478_456, 58_956_912, null, null);
		assertEquals(0.5, half.fraction(), 1e-12);
		assertEquals(50, half.percent());
		assertEquals("28.1", DlssDownload.megabytes(half.done()));
		assertEquals("56.2", DlssDownload.megabytes(half.total()));
		// one byte short of all of it is not yet 100 per cent
		assertEquals(99, new DlssDownload.Progress(DlssDownload.Stage.DOWNLOADING, 58_956_911, 58_956_912, null, null).percent());
		assertEquals(100, new DlssDownload.Progress(DlssDownload.Stage.CHECKING, 58_956_912, 58_956_912, null, null).percent());
		// nothing known of the size, and more than the size, both stay within the bar
		assertEquals(0, new DlssDownload.Progress(DlssDownload.Stage.DOWNLOADING, 10, 0, null, null).fraction());
		assertEquals(1, new DlssDownload.Progress(DlssDownload.Stage.DOWNLOADING, 20, 10, null, null).fraction());
		assertFalse(half.finished());
		assertTrue(new DlssDownload.Progress(DlssDownload.Stage.CANCELLED, 0, 10, null, null).finished());
	}

	@Test
	void theRightFileIsKeptUnderItsNameAndNothingElse() throws IOException {
		byte[] file = bytes(300_000, 1);
		DlssDownload download = download(file, () -> new DlssDownload.Opened(new ByteArrayInputStream(file), file.length));
		download.run();
		assertEquals(DlssDownload.Stage.DONE, download.progress().stage());
		assertArrayEquals(file, Files.readAllBytes(target()));
		assertEquals(List.of(target()), files());
	}

	@Test
	void aFileOfTheRightSizeAndWrongContentsIsRefusedAndDeleted() throws IOException {
		byte[] expected = bytes(200_000, 1), wrong = bytes(200_000, 2);
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(wrong), wrong.length));
		download.run();
		assertEquals(DlssDownload.Stage.FAILED, download.progress().stage());
		assertEquals(DlssDownload.Failure.MISMATCH, download.progress().failure());
		assertEquals(List.of(), files());
	}

	@Test
	void aFileThatGoesOnPastItsSizeIsRefusedWithoutWaitingForTheEnd() throws IOException {
		byte[] expected = bytes(100_000, 1), longer = bytes(500_000, 1);
		// (the source does not say how long it is, so only counting finds out)
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(longer), -1));
		download.run();
		assertEquals(DlssDownload.Failure.MISMATCH, download.progress().failure());
		assertEquals(List.of(), files());
	}

	@Test
	void aServerOfferingTheWrongSizeIsRefusedBeforeAnythingIsWritten() throws IOException {
		byte[] expected = bytes(100_000, 1);
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(expected), 99_999));
		download.run();
		assertEquals(DlssDownload.Failure.MISMATCH, download.progress().failure());
		assertEquals(List.of(), files());
	}

	@Test
	void aDownloadThatStopsShortIsALostConnectionAndLeavesNothing() throws IOException {
		byte[] expected = bytes(100_000, 1);
		byte[] half = java.util.Arrays.copyOf(expected, 50_000);
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(half), -1));
		download.run();
		assertEquals(DlssDownload.Failure.NO_CONNECTION, download.progress().failure());
		assertEquals(List.of(), files());
	}

	@Test
	void noConnectionAndARefusingServerAreToldApart() throws IOException {
		byte[] expected = bytes(1000, 1);
		DlssDownload offline = download(expected, () -> {
			throw new IOException("no route to host");
		});
		offline.run();
		assertEquals(DlssDownload.Failure.NO_CONNECTION, offline.progress().failure());
		DlssDownload refused = download(expected, () -> {
			throw new DlssDownload.Refused("the server answered 404");
		});
		refused.run();
		assertEquals(DlssDownload.Failure.SERVER, refused.progress().failure());
		assertEquals(List.of(), files());
	}

	@Test
	void cancellingPartWayLeavesNoPartWrittenFile() throws IOException {
		byte[] expected = bytes(1_000_000, 1);
		AtomicReference<DlssDownload> self = new AtomicReference<>();
		// a source that is cancelled from outside once a third of the file has come, as the box's Cancel button does
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(new InputStream() {
			private final ByteArrayInputStream in = new ByteArrayInputStream(expected);
			private int given;

			@Override
			public int read() {
				return in.read();
			}

			@Override
			public int read(byte[] into, int offset, int length) {
				if (given > expected.length / 3)
					self.get().cancel();
				int read = in.read(into, offset, Math.min(length, 4096));
				given += Math.max(0, read);
				return read;
			}
		}, expected.length));
		self.set(download);
		download.run();
		assertEquals(DlssDownload.Stage.CANCELLED, download.progress().stage());
		assertTrue(download.progress().done() > 0 && download.progress().done() < expected.length, "it was cancelled part of the way");
		assertEquals(List.of(), files());
	}

	@Test
	void cancellingWhileAReadIsBlockedBreaksTheReadOffAndLeavesNothing() throws Exception {
		byte[] expected = bytes(100_000, 1);
		Object gate = new Object();
		// a stream that gives some bytes and then hangs, as a stalled connection does, until it is closed
		InputStream stalled = new InputStream() {
			private int given;
			private boolean closed;

			@Override
			public int read() {
				throw new UnsupportedOperationException();
			}

			@Override
			public int read(byte[] into, int offset, int length) throws IOException {
				if (given < 10_000) {
					int read = Math.min(length, 10_000 - given);
					System.arraycopy(expected, given, into, offset, read);
					given += read;
					return read;
				}
				synchronized (gate) {
					while (!closed) {
						try {
							gate.wait();
						} catch (InterruptedException e) {
							throw new IOException(e);
						}
					}
				}
				throw new IOException("closed");
			}

			@Override
			public void close() {
				synchronized (gate) {
					closed = true;
					gate.notifyAll();
				}
			}
		};
		DlssDownload download = download(expected, () -> new DlssDownload.Opened(stalled, expected.length));
		download.start();
		long until = System.nanoTime() + 5_000_000_000L;
		while (download.progress().done() < 10_000 && System.nanoTime() < until)
			Thread.sleep(5);
		download.cancel();
		while (!download.progress().finished() && System.nanoTime() < until)
			Thread.sleep(5);
		assertEquals(DlssDownload.Stage.CANCELLED, download.progress().stage());
		assertEquals(List.of(), files());
	}

	@Test
	void aWrongFileAlreadyThereIsReplacedOnlyByAGoodDownload() throws IOException {
		byte[] expected = bytes(50_000, 1), old = bytes(40_000, 9);
		Files.write(target(), old);
		DlssDownload failing = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(bytes(50_000, 3)), 50_000));
		failing.run();
		assertEquals(DlssDownload.Failure.MISMATCH, failing.progress().failure());
		assertArrayEquals(old, Files.readAllBytes(target()), "a failed download leaves what was there");
		DlssDownload good = download(expected, () -> new DlssDownload.Opened(new ByteArrayInputStream(expected), expected.length));
		good.run();
		assertEquals(DlssDownload.Stage.DONE, good.progress().stage());
		assertArrayEquals(expected, Files.readAllBytes(target()));
		assertEquals(List.of(target()), files());
	}

	@Test
	void nvidiasDownloadIsPinnedToOneFileFromNvidiasOwnRepository() {
		assertTrue(DlssFiles.NVIDIA_URL.startsWith("https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/"), DlssFiles.NVIDIA_URL);
		assertTrue(DlssFiles.NVIDIA_URL.endsWith("/lib/Windows_x86_64/rel/nvngx_dlss.dll"), DlssFiles.NVIDIA_URL);
		assertEquals(64, DlssFiles.NVIDIA_SHA256.length());
		assertTrue(DlssFiles.NVIDIA_SHA256.matches("[0-9a-f]+"));
	}
}
