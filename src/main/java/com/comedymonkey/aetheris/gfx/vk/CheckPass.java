package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * The start-up check of sharing between Vulkan and OpenGL (integration.CrossApiCheck), remembered as passed for one card
 * and one driver build, so that it is not run again at every switch-on of the engine.
 * <p>
 * Why: the check makes a whole Vulkan device, compiles shaders, hands an image over two hundred times and runs a render
 * graph four times. It proved the design and found a layout fault once; on a card and driver where it has passed, the
 * next run can only find the same, and its result is logged, not acted on. A new driver is what could change the
 * answer, so the pass is keyed by the card and by the driver's version and pipeline cache identifier (which changes
 * with every driver build, and is what the pipeline cache file is keyed by), and by the check's own version, raised
 * whenever what it checks changes. {@code -Daetheris.crossApiCheck=always} runs it whatever the record says.
 * <p>
 * The record is one line of text in a file of its own, written whole under another name and then put in place.
 */
public final class CheckPass {
	/** Raised when the check checks something new, so that every machine runs it once more. */
	static final int CHECK_VERSION = 1;

	private CheckPass() {}

	/** What identifies a card and a driver build for the check. */
	static String key(int vendorId, int deviceId, int driverVersion, byte[] cacheUuid) {
		return String.format(Locale.ROOT, "check %d, vendor %04x, device %04x, driver %08x, cache %s", CHECK_VERSION, vendorId, deviceId, driverVersion,
			HexFormat.of().formatHex(cacheUuid));
	}

	/** Whether the check is to run even when it passed before on this card and driver. */
	public static boolean forced() {
		return "always".equalsIgnoreCase(System.getProperty("aetheris.crossApiCheck", ""));
	}

	/** Whether the record says the check passed with this key; a missing or unreadable record says it did not. */
	public static boolean passedBefore(Path file, String key) {
		if (key == null || key.isEmpty())
			return false;
		try {
			return Files.isRegularFile(file) && Files.size(file) < 4096 && Files.readString(file, StandardCharsets.UTF_8).strip().equals(key);
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	/** Whether the check's lines report every part passed: no part failed and OpenGL raised no error. */
	public static boolean passed(List<String> lines) {
		boolean anyPassed = false;
		for (String line : lines) {
			if (line.contains("FAILED") || line.contains("raised error") || line.contains("not tested"))
				return false;
			anyPassed |= line.contains(": passed");
		}
		return anyPassed;
	}

	/** Records that the check passed with this key, replacing what was recorded before. */
	public static void record(Path file, String key) throws IOException {
		Path folder = file.toAbsolutePath().getParent();
		Files.createDirectories(folder);
		Path partial = Files.createTempFile(folder, file.getFileName().toString(), ".partial");
		try {
			Files.writeString(partial, key + System.lineSeparator(), StandardCharsets.UTF_8);
			try {
				Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(partial);
		}
	}
}
