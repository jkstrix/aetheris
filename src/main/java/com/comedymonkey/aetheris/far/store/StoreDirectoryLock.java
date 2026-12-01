package com.comedymonkey.aetheris.far.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * One process may write a far-terrain folder; a second game with the same cache path must not corrupt region files.
 */
final class StoreDirectoryLock implements AutoCloseable {
	private final FileChannel channel;
	private final FileLock lock;

	private StoreDirectoryLock(FileChannel channel, FileLock lock) {
		this.channel = channel;
		this.lock = lock;
	}

	/** Takes the lock, or null when another process already holds it. */
	static StoreDirectoryLock tryAcquire(Path directory) {
		Path lockFile = directory.resolve(".store-lock");
		try {
			Files.createDirectories(directory);
			FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
			FileLock lock = channel.tryLock();
			if (lock == null) {
				channel.close();
				return null;
			}
			return new StoreDirectoryLock(channel, lock);
		} catch (IOException e) {
			return null;
		}
	}

	@Override
	public void close() {
		try {
			lock.release();
		} catch (IOException ignored) {
		}
		try {
			channel.close();
		} catch (IOException ignored) {
		}
	}
}