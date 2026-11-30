package com.comedymonkey.aetheris.gfx.vk;

import java.util.List;

/**
 * Several of NVIDIA's files fetched one after the other, on one thread of their own, as one download to a player: the
 * bar fills over all of them together, and the first that fails or is cancelled stops the rest (whatever came before it
 * is kept, each file having been checked on its own). For frame generation switched on with DLSS's file missing too:
 * the box then says plainly that there are two files (integration.DlssDownloadScreen).
 * <p>
 * Progress is read from any thread ({@link #progress}).
 */
public final class DlssDownloads {
	private final List<DlssDownload> downloads;
	private volatile int current;
	private volatile boolean cancelled, ended;

	/** @param downloads in the order they are to come, none started */
	public DlssDownloads(List<DlssDownload> downloads) {
		if (downloads.isEmpty())
			throw new IllegalArgumentException("nothing to download");
		this.downloads = List.copyOf(downloads);
	}

	/** NVIDIA's libraries named, each of the one pinned version, from NVIDIA's own repository. */
	public static DlssDownloads of(DlssFiles files, List<DlssFiles.Nvidia> libraries) {
		return new DlssDownloads(libraries.stream().map(library -> DlssDownload.of(files, library)).toList());
	}

	/** Starts them on a thread of their own and returns at once. */
	public void start() {
		Thread thread = new Thread(this::run, "Aetheris DLSS download");
		thread.setDaemon(true);
		thread.start();
	}

	/** Does every download on the calling thread, one after the other, stopping at the first that does not end done. */
	public void run() {
		try {
			for (int i = 0; i < downloads.size(); i++) {
				current = i;
				if (cancelled)
					return;
				DlssDownload download = downloads.get(i);
				download.run();
				if (download.progress().stage() != DlssDownload.Stage.DONE)
					return;
			}
		} finally {
			ended = true;
		}
	}

	/** Stops as soon as it can: the download running is broken off, and those after it are not begun. */
	public void cancel() {
		cancelled = true;
		downloads.get(current).cancel();
	}

	/** Which of them is coming now (or ended the run), counting from 0. */
	public int current() {
		return current;
	}

	public int count() {
		return downloads.size();
	}

	/**
	 * Where they are, as one download: the bytes come so far of all of them together, the stage of the one coming now
	 * (done only once the last is), and for a failure or a cancel that one's reason.
	 */
	public DlssDownload.Progress progress() {
		int at = current;
		long done = 0, total = 0;
		for (int i = 0; i < downloads.size(); i++) {
			DlssDownload.Progress each = downloads.get(i).progress();
			total += each.total();
			done += i < at ? each.total() : i == at ? each.done() : 0;
		}
		DlssDownload.Progress now = downloads.get(at).progress();
		DlssDownload.Stage stage = now.stage();
		boolean last = at == downloads.size() - 1;
		if (ended) {
			// (stopped between two files by a cancel: the one not begun is still waiting)
			if (cancelled && stage != DlssDownload.Stage.FAILED && !(last && stage == DlssDownload.Stage.DONE))
				stage = DlssDownload.Stage.CANCELLED;
		} else if (stage == DlssDownload.Stage.DONE && !last || stage == DlssDownload.Stage.WAITING && at > 0) {
			// (one finished while later ones are still to come is still downloading, to the player)
			stage = DlssDownload.Stage.DOWNLOADING;
		}
		return new DlssDownload.Progress(stage, done, total, now.failure(), now.detail());
	}
}
