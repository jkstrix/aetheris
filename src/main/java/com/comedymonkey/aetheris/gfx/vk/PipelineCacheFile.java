package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * The driver's pipeline cache, kept in a file between runs, so that after a restart the tracer's pipeline is built from
 * machine code the driver already made instead of compiling the shader for the card again.
 * <p>
 * What is in the file is the driver's own, but it begins with a header (the Vulkan specification's
 * VkPipelineCacheHeaderVersionOne, 32 bytes in the machine's byte order) saying which card and which driver build wrote
 * it: the cache's identifier changes whenever the driver does. Data whose header does not name this card and this
 * driver, or that is cut short or absurdly large, is not given to the driver at all. Drivers are required to refuse
 * such data themselves, but checking first costs nothing and does not depend on every driver getting that right.
 * <p>
 * A file is written whole under another name and then put in place, so a game that stops while writing leaves the
 * previous file or none, never half of one.
 */
final class PipelineCacheFile {
	/** The size of the version-one header, and the version number it carries. */
	static final int HEADER_BYTES = 32, VERSION_ONE = 1;
	/** The most that is read or written. The tracer's cache is far smaller; a larger file is not ours. */
	static final int MOST_BYTES = 64 << 20;

	private PipelineCacheFile() {}

	/**
	 * The cache data in a file, if it was written for this card by this driver.
	 *
	 * @param uuid the device's pipeline cache identifier, 16 bytes
	 * @return the data, or null when there is no file or it is not for this card and driver
	 * @throws IOException when the file is there and can't be read
	 */
	static byte[] read(Path file, int vendorId, int deviceId, byte[] uuid) throws IOException {
		if (!Files.isRegularFile(file) || Files.size(file) > MOST_BYTES)
			return null;
		byte[] data = Files.readAllBytes(file);
		return matches(data, vendorId, deviceId, uuid) ? data : null;
	}

	/** Whether cache data begins with a whole version-one header naming this card and this driver's cache. */
	static boolean matches(byte[] data, int vendorId, int deviceId, byte[] uuid) {
		if (data.length < HEADER_BYTES || data.length > MOST_BYTES || uuid.length != 16)
			return false;
		ByteBuffer header = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
		long headerBytes = Integer.toUnsignedLong(header.getInt(0));
		if (headerBytes < HEADER_BYTES || headerBytes > data.length)
			return false;
		if (header.getInt(4) != VERSION_ONE || header.getInt(8) != vendorId || header.getInt(12) != deviceId)
			return false;
		return Arrays.equals(data, 16, 32, uuid, 0, 16);
	}

	/**
	 * Writes cache data to a file, making its folder if need be, and replacing what was there only once the new data is
	 * all written.
	 */
	static void write(Path file, byte[] data) throws IOException {
		if (data.length > MOST_BYTES)
			throw new IOException("pipeline cache of " + data.length + " bytes is larger than the " + MOST_BYTES + " kept");
		Path folder = file.toAbsolutePath().getParent();
		Files.createDirectories(folder);
		Path partial = Files.createTempFile(folder, file.getFileName().toString(), ".partial");
		try {
			Files.write(partial, data);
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
