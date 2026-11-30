package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * Fetches one file over HTTPS into a folder, on a thread of its own, and keeps it only if its SHA-256 is the expected
 * one: NVIDIA's DLSS library, once the player has said yes ({@link #ofNvidia}). It is written under another name while
 * it comes down and checked from disk once it is all there; only then is it moved to its own name. A cancel, a lost
 * connection, a file of the wrong size or contents, or a disk that will not take it leaves nothing behind but what was
 * there before.
 * <p>
 * Progress is read from any thread ({@link #progress}); the work itself never touches the game. The source of the bytes
 * is handed in, so that all of this is tested without a network.
 */
public final class DlssDownload {
	/** How far it has got. */
	public enum Stage { WAITING, DOWNLOADING, CHECKING, DONE, FAILED, CANCELLED }

	/** Why it failed. */
	public enum Failure {
		/** No connection could be made, or it was lost part of the way. */
		NO_CONNECTION,
		/** The server answered, but not with the file. */
		SERVER,
		/** The file that came was not the expected one (its size or SHA-256 differed). */
		MISMATCH,
		/** It could not be written to the disk. */
		WRITE
	}

	/**
	 * Where it is: its stage, the bytes come down so far and how many there are in all, and for a failure why, with the
	 * detail for the log.
	 */
	public record Progress(Stage stage, long done, long total, Failure failure, String detail) {
		/** How much of the file has come, from 0 to 1. */
		public double fraction() {
			if (total <= 0)
				return 0;
			return Math.min(1.0, Math.max(0.0, (double) done / total));
		}

		/** The same as a whole percentage, rounded down, so that 100 means all of it. */
		public int percent() {
			return (int) Math.floor(fraction() * 100 + 1e-9);
		}

		/** Whether it has stopped, one way or another. */
		public boolean finished() {
			return stage == Stage.DONE || stage == Stage.FAILED || stage == Stage.CANCELLED;
		}
	}

	/** A size in megabytes (of 1,048,576 bytes) to one decimal place, as a player reads it: "56.2". */
	public static String megabytes(long bytes) {
		return String.format(Locale.ROOT, "%.1f", bytes / 1_048_576.0);
	}

	/** Where the bytes come from: a stream and how long it says it is (-1 when it does not say). */
	public record Opened(InputStream in, long length) {}

	/** Opens the source once. A failure to connect is an IOException; the server's refusal is a {@link Refused}. */
	public interface Source {
		Opened open() throws IOException;
	}

	/** The server answered with something other than the file. */
	public static final class Refused extends IOException {
		private static final long serialVersionUID = 1L;

		public Refused(String message) {
			super(message);
		}
	}

	private static final int CHUNK = 1 << 16;

	private final Path target, part;
	private final String sha256;
	private final long expectedBytes;
	private final Source source;
	private volatile Progress progress;
	private volatile boolean cancelled;
	private volatile InputStream open;

	/**
	 * @param target        where the file is to end up; an existing file there is replaced only by a good download
	 * @param sha256        the SHA-256 it must have, lower-case hexadecimal
	 * @param expectedBytes its size in bytes
	 */
	public DlssDownload(Path target, String sha256, long expectedBytes, Source source) {
		this.target = target;
		this.part = target.resolveSibling(target.getFileName() + ".part");
		this.sha256 = sha256;
		this.expectedBytes = expectedBytes;
		this.source = source;
		this.progress = new Progress(Stage.WAITING, 0, expectedBytes, null, null);
	}

	/** NVIDIA's DLSS library, of the one pinned version, from NVIDIA's own repository into the mod's folder for it. */
	public static DlssDownload ofNvidia(DlssFiles files) {
		return of(files, DlssFiles.Nvidia.SUPER_RESOLUTION);
	}

	/** One of NVIDIA's libraries, of the one pinned version, from NVIDIA's own repository into the mod's folder for them. */
	public static DlssDownload of(DlssFiles files, DlssFiles.Nvidia library) {
		return new DlssDownload(files.file(library), library.sha256(), library.bytes(), () -> https(library.url()));
	}

	/** A GET over HTTPS, following redirects; nothing about the player is sent beyond what any request carries. */
	static Opened https(String url) throws IOException {
		HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
		HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", "Aetheris").GET().build();
		HttpResponse<InputStream> response;
		try {
			response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted while connecting", e);
		}
		if (response.statusCode() != 200) {
			response.body().close();
			throw new Refused("the server answered " + response.statusCode());
		}
		return new Opened(response.body(), response.headers().firstValueAsLong("Content-Length").orElse(-1));
	}

	/** Starts the download on a thread of its own and returns at once. */
	public void start() {
		Thread thread = new Thread(this::run, "Aetheris DLSS download");
		thread.setDaemon(true);
		thread.start();
	}

	/**
	 * Stops the download as soon as it can: a read in progress is broken off. What was written so far is deleted. Has no
	 * effect once the file is in place.
	 */
	public void cancel() {
		cancelled = true;
		InputStream in = open;
		if (in != null) {
			try {
				in.close();
			} catch (IOException e) {
				// (it is being given up on either way)
			}
		}
	}

	public Progress progress() {
		return progress;
	}

	/** Does the whole download on the calling thread. {@link #start} runs this on a thread of its own. */
	public void run() {
		try {
			progress = new Progress(Stage.DOWNLOADING, 0, expectedBytes, null, null);
			Opened opened;
			try {
				opened = source.open();
			} catch (Refused e) {
				fail(Failure.SERVER, e.getMessage());
				return;
			} catch (IOException e) {
				fail(cancelled ? null : Failure.NO_CONNECTION, String.valueOf(e.getMessage()));
				return;
			}
			if (opened.length() >= 0 && opened.length() != expectedBytes) {
				opened.in().close();
				fail(Failure.MISMATCH, "the server offered " + opened.length() + " bytes, not " + expectedBytes);
				return;
			}
			if (!copy(opened.in()))
				return;
			progress = new Progress(Stage.CHECKING, expectedBytes, expectedBytes, null, null);
			String found;
			try {
				found = DlssFiles.sha256(part);
			} catch (IOException e) {
				fail(Failure.WRITE, "the file could not be read back: " + e.getMessage());
				return;
			}
			if (cancelled) {
				fail(null, null);
				return;
			}
			if (!sha256.equals(found)) {
				fail(Failure.MISMATCH, "its SHA-256 is " + found + ", not " + sha256);
				return;
			}
			try {
				DlssFiles.moveIntoPlace(part, target);
			} catch (IOException e) {
				fail(Failure.WRITE, "it could not be put in place: " + e.getMessage());
				return;
			}
			progress = new Progress(Stage.DONE, expectedBytes, expectedBytes, null, null);
		} catch (IOException | RuntimeException e) {
			fail(Failure.WRITE, e.toString());
		}
	}

	/** Why a copy stopped short: a failure, or null for a cancel. */
	private record Stopped(Failure failure, String detail) {}

	/**
	 * Copies the stream into the part file. @return whether all of it came; when not, the failure is recorded (after the
	 * file is closed, so that it can be deleted)
	 */
	private boolean copy(InputStream in) throws IOException {
		Files.createDirectories(part.getParent());
		open = in;
		long done = 0;
		Stopped stopped = null;
		try (in; OutputStream out = Files.newOutputStream(part)) {
			byte[] buffer = new byte[CHUNK];
			// (a cancel that came while connecting is seen before anything is read)
			while (stopped == null && !cancelled) {
				int read;
				try {
					read = in.read(buffer);
				} catch (IOException e) {
					stopped = new Stopped(Failure.NO_CONNECTION, "the connection was lost after " + done + " bytes: " + e.getMessage());
					break;
				}
				if (read < 0 || cancelled)
					break;
				done += read;
				if (done > expectedBytes) {
					stopped = new Stopped(Failure.MISMATCH, "more than the expected " + expectedBytes + " bytes came");
					break;
				}
				try {
					out.write(buffer, 0, read);
				} catch (IOException e) {
					stopped = new Stopped(Failure.WRITE, e.getMessage());
					break;
				}
				progress = new Progress(Stage.DOWNLOADING, done, expectedBytes, null, null);
			}
		} catch (IOException e) {
			// closing the file failed: it cannot be trusted
			if (stopped == null)
				stopped = new Stopped(Failure.WRITE, e.getMessage());
		} finally {
			open = null;
		}
		if (cancelled) {
			fail(null, null);
			return false;
		}
		if (stopped == null && done < expectedBytes)
			stopped = new Stopped(Failure.NO_CONNECTION, "the download ended after " + done + " of " + expectedBytes + " bytes");
		if (stopped != null) {
			fail(stopped.failure(), stopped.detail());
			return false;
		}
		return true;
	}

	/**
	 * Records how it ended and deletes the part-written file.
	 *
	 * @param failure why, or null for a cancel
	 */
	private void fail(Failure failure, String detail) {
		try {
			Files.deleteIfExists(part);
		} catch (IOException e) {
			// a file that will not go is overwritten by the next try, and never loaded: only the finished name is
		}
		Progress now = progress;
		progress = failure == null ? new Progress(Stage.CANCELLED, now.done(), expectedBytes, null, null)
			: new Progress(Stage.FAILED, now.done(), expectedBytes, failure, detail);
	}
}
