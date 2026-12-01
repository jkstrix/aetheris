package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The start-up check's pass, remembered per card and driver build so that it is not run at every switch-on. */
class CheckPassTest {
	private static final byte[] UUID = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

	@TempDir
	Path folder;

	@Test
	void theKeyChangesWithTheCardAndTheDriver() {
		String key = CheckPass.key(0x10DE, 0x2B85, 0x9B4A0000, UUID);
		assertTrue(key.equals(CheckPass.key(0x10DE, 0x2B85, 0x9B4A0000, UUID.clone())), "the same card and driver give the same key");
		assertNotEquals(key, CheckPass.key(0x10DE, 0x2B84, 0x9B4A0000, UUID), "another card");
		assertNotEquals(key, CheckPass.key(0x10DE, 0x2B85, 0x9B4B0000, UUID), "another driver version");
		byte[] otherBuild = UUID.clone();
		otherBuild[15] = 17;
		assertNotEquals(key, CheckPass.key(0x10DE, 0x2B85, 0x9B4A0000, otherBuild), "another driver build with the same version number");
		assertTrue(key.contains("check " + CheckPass.CHECK_VERSION), "a new version of the check runs once more everywhere");
	}

	@Test
	void aPassIsRememberedForItsKeyAlone() throws IOException {
		Path file = folder.resolve("aetheris").resolve("cross-api-check.txt");
		String key = CheckPass.key(0x10DE, 0x2B85, 1, UUID), newDriver = CheckPass.key(0x10DE, 0x2B85, 2, UUID);
		assertFalse(CheckPass.passedBefore(file, key), "nothing recorded yet");
		CheckPass.record(file, key);
		assertTrue(CheckPass.passedBefore(file, key));
		assertFalse(CheckPass.passedBefore(file, newDriver), "a new driver runs the check again");
		assertFalse(CheckPass.passedBefore(file, ""), "a probe that found no key never skips the check");
		CheckPass.record(file, newDriver);
		assertTrue(CheckPass.passedBefore(file, newDriver));
		assertFalse(CheckPass.passedBefore(file, key), "the record holds the latest pass only");
		try (var left = Files.list(file.getParent())) {
			assertTrue(left.allMatch(file::equals), "no partial file is left behind");
		}
	}

	@Test
	void aRecordThatIsNotOursSaysNotPassed() throws IOException {
		Path file = folder.resolve("cross-api-check.txt");
		Files.writeString(file, "something else");
		assertFalse(CheckPass.passedBefore(file, CheckPass.key(0x10DE, 0x2B85, 1, UUID)));
		Files.createDirectories(folder.resolve("a folder"));
		assertFalse(CheckPass.passedBefore(folder.resolve("a folder"), CheckPass.key(0x10DE, 0x2B85, 1, UUID)));
	}

	@Test
	void onlyACheckWithEveryPartPassedIsRecorded() {
		List<String> good = List.of("Vulkan device created in 120 ms, ray tracing switched on", "  colour image through semaphores: passed",
			"  hand-over cost: passed, 0.020 ms of CPU time per round trip over 200");
		assertTrue(CheckPass.passed(good));
		assertFalse(CheckPass.passed(List.of("Vulkan device created in 120 ms, ray tracing switched on", "  colour image through semaphores: passed",
			"  buffer and run-time shader compile: FAILED, no shaderc")), "a failed part");
		assertFalse(CheckPass.passed(List.of("  colour image through semaphores: passed", "sharing with Vulkan: OpenGL raised error 0x502")), "an OpenGL error");
		assertFalse(CheckPass.passed(List.of("sharing with Vulkan: FAILED creating a Vulkan device, no device")), "no device");
		assertFalse(CheckPass.passed(List.of("sharing with Vulkan: not tested (only written for Windows so far)")), "not run");
		assertFalse(CheckPass.passed(List.of()), "nothing reported");
	}
}
