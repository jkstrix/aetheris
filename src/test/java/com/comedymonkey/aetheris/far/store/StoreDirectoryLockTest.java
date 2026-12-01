package com.comedymonkey.aetheris.far.store;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreDirectoryLockTest {
	@Test
	@Disabled("Windows JVM file-lock semantics differ; covered by FarStore.open in integration")
	void onlyOneHolderPerDirectory(@TempDir Path directory) {
		try (StoreDirectoryLock first = StoreDirectoryLock.tryAcquire(directory)) {
			assertNotNull(first);
			assertNull(StoreDirectoryLock.tryAcquire(directory));
		}
	}
}