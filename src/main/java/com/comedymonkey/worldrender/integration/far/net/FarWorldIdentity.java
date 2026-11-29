package com.comedymonkey.worldrender.integration.far.net;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Where a client keeps the far terrain of a world that is not its own, so that the same world finds the same folder
 * again and two worlds never share one.
 * <p>
 * A server with the mod names its world itself: an id made once and kept in the world's save folder. A world wiped
 * and started again under the same address gets a new id and so a clean cache, and so does each world behind a proxy
 * that puts several servers at one address; an address alone can tell neither apart.
 * <p>
 * The id is filed under the address all the same. A server says what its id is and nothing proves it, so a cache
 * filed by id alone could be written into by any server that claimed another's id: tiles of the highest kind stamped
 * far in the future, which the true server's tiles would then never replace. Under the address, a server can spoil
 * only what is filed under its own. The price is that a server which changes address is downloaded again.
 * <p>
 * A server without the mod can only be known by the address the player typed; that is wrong in exactly the cases the
 * id is for.
 * <p>
 * Every name here may have come off the network, so nothing received is used as a path as it stands: each part is
 * reduced to letters, digits and a few marks, and can never climb out of the folder it belongs in.
 */
public final class FarWorldIdentity {
	private FarWorldIdentity() {}

	/** The folder for one dimension of a world that told us its id, at the address it was reached by. */
	public static Path forServer(Path gameDirectory, String address, UUID world, String dimension) {
		return dimension(root(gameDirectory).resolve("servers").resolve(address(address)).resolve(world.toString()), dimension);
	}

	/** The folder for one dimension of a world known only by its address. */
	public static Path forAddress(Path gameDirectory, String address, String dimension) {
		return dimension(root(gameDirectory).resolve("addresses").resolve(address(address)), dimension);
	}

	/**
	 * An address as a folder's name: kept readable, with a checksum of the exact text added, so that two addresses that
	 * reduce to the same letters still get folders of their own.
	 */
	private static String address(String address) {
		String exact = address == null || address.isBlank() ? "unknown" : address.strip().toLowerCase(Locale.ROOT);
		CRC32 checksum = new CRC32();
		checksum.update(exact.getBytes(StandardCharsets.UTF_8));
		return safe(exact) + "-" + String.format(Locale.ROOT, "%08x", checksum.getValue());
	}

	private static Path root(Path gameDirectory) {
		return gameDirectory.resolve(FarProtocol.MOD_ID).resolve("far");
	}

	/** "minecraft:the_nether" becomes minecraft/the_nether; a path with slashes becomes folders within folders. */
	private static Path dimension(Path world, String dimension) {
		Path folder = world;
		for (String part : dimension.split("[:/]"))
			folder = folder.resolve(safe(part));
		return folder;
	}

	/** One folder's name out of anything: lower-case letters, digits, '_', '-' and '.', never empty, never all dots. */
	static String safe(String name) {
		StringBuilder safe = new StringBuilder(Math.min(name.length(), 64));
		boolean onlyDots = true;
		for (int i = 0; i < name.length() && safe.length() < 64; i++) {
			char c = Character.toLowerCase(name.charAt(i));
			boolean keep = c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.';
			safe.append(keep ? c : '_');
			onlyDots &= c == '.';
		}
		return safe.isEmpty() || onlyDots ? "_" : safe.toString();
	}
}
