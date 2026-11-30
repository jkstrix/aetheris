package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Where DLSS's two libraries live on a player's machine, and the checks made on them before anything loads them
 * (docs/architecture/13-upscaling-and-frame-generation.md, stage N1):
 * <ul>
 * <li>The mod's own bridge to NGX, {@value #NATIVE_NAME}, travels inside the mod's jar and is unpacked to
 * {@code <game>/aetheris/native/}, replaced whenever its bytes differ from the jar's. It is loaded only from there, and
 * only after its bytes have been found to be the jar's.</li>
 * <li>NVIDIA's {@value #NVIDIA_NAME} is never in the jar. It is in {@code <game>/aetheris/nvidia/}, fetched from
 * NVIDIA's own repository with the player's consent ({@link DlssDownload}) or put there by hand, and it is used only if
 * its SHA-256 is the one pinned here: version {@value #NVIDIA_VERSION}, the version this bridge was built and tested
 * with. A file of any other content is refused, signed by NVIDIA or not (docs/phases/11-dlss-bridge.md says why).</li>
 * </ul>
 * Nothing here unpacks, downloads or loads anything until it is asked to: with DLSS never switched on, none of it runs.
 */
public final class DlssFiles {
	/** NVIDIA's DLSS library: the file NGX looks for in the folders it is given. */
	public static final String NVIDIA_NAME = "nvngx_dlss.dll";
	/** The one version of it the mod takes. */
	public static final String NVIDIA_VERSION = "310.9.16";
	/** Its size in bytes, as NVIDIA publishes it. */
	public static final long NVIDIA_BYTES = 58_956_912L;
	/**
	 * Its SHA-256, computed from the file in NVIDIA's DLSS SDK at tag v310.9.16 (lib/Windows_x86_64/rel). Nothing loads
	 * a file whose hash is not this.
	 */
	public static final String NVIDIA_SHA256 = "d00b5b0ab29c3ca101b70c3a5ecb3a01b7ef33766a3383a28a18623083e6123e";
	/**
	 * Where it comes from: NVIDIA's own public repository on GitHub, at the release's tag (which names commit 9981c63),
	 * not a branch that moves.
	 */
	public static final String NVIDIA_URL = "https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/lib/Windows_x86_64/rel/nvngx_dlss.dll";
	/** NVIDIA's licence for it, at the same tag. */
	public static final String NVIDIA_LICENCE_URL = "https://github.com/NVIDIA/DLSS/blob/v310.9.16/LICENSE.txt";

	/** The mod's own bridge to NGX. */
	public static final String NATIVE_NAME = "aetheris_dlss.dll";
	/** Where the build puts the bridge inside the jar: a folder that is not a package, so any of the mod's code can read it. */
	static final String NATIVE_RESOURCE = "/aetheris-native/" + NATIVE_NAME;

	private final Path root;

	/** @param gameDirectory the game's folder, in which the mod keeps its own in {@code aetheris/} */
	public DlssFiles(Path gameDirectory) {
		this.root = gameDirectory.resolve("aetheris");
	}

	/** Where the mod's own bridge is unpacked to. */
	public Path nativeFolder() {
		return root.resolve("native");
	}

	/** Where NVIDIA's library is kept, and the folder NGX is told to look in. */
	public Path nvidiaFolder() {
		return root.resolve("nvidia");
	}

	public Path nvidiaFile() {
		return nvidiaFolder().resolve(NVIDIA_NAME);
	}

	/** Where NGX may write its logs and other files of its own (the DLSS programming guide requires a folder it can write). */
	public Path ngxDataFolder() {
		return root.resolve("ngx");
	}

	/** What is in the folder where NVIDIA's library should be. */
	public enum NvidiaState {
		/** The pinned version: ready to use. */
		READY,
		/** No file. */
		MISSING,
		/** A file whose SHA-256 is not the pinned one: refused. */
		WRONG,
		/** A file that could not be read. */
		UNREADABLE
	}

	/** Looks at NVIDIA's library where it should be, reading the whole file to hash it when it is there. */
	public NvidiaState nvidiaState() {
		Path file = nvidiaFile();
		if (!Files.isRegularFile(file))
			return NvidiaState.MISSING;
		try {
			return NVIDIA_SHA256.equals(sha256(file)) ? NvidiaState.READY : NvidiaState.WRONG;
		} catch (IOException e) {
			return NvidiaState.UNREADABLE;
		}
	}

	/** Why DLSS cannot be used, for a state other than {@link NvidiaState#READY}, in words a player can read; null for ready. */
	public String nvidiaProblem(NvidiaState state) {
		return switch (state) {
			case READY -> null;
			case MISSING -> "NVIDIA's DLSS library (" + NVIDIA_NAME + ") is not in " + nvidiaFolder() + " yet";
			case WRONG -> "the " + NVIDIA_NAME + " in " + nvidiaFolder() + " is not version " + NVIDIA_VERSION
				+ ", the one Aetheris is made for (its contents do not match); delete it and let Aetheris fetch the right one";
			case UNREADABLE -> "the " + NVIDIA_NAME + " in " + nvidiaFolder() + " could not be read";
		};
	}

	/**
	 * Puts the bridge from the jar in the native folder unless the same bytes are there already, and returns where it is.
	 * A file of other bytes (an older version of the mod's, or anything else) is replaced. The new file is written whole
	 * under another name and then moved into place, so a half-written bridge is never left where it is loaded from.
	 *
	 * @param jarBytes the bridge as the jar holds it
	 * @throws IOException when it could not be written, with the reason
	 */
	public Path unpackNative(byte[] jarBytes) throws IOException {
		Path folder = nativeFolder();
		Path target = folder.resolve(NATIVE_NAME);
		if (Files.isRegularFile(target) && sha256(target).equals(sha256(jarBytes)))
			return target;
		Files.createDirectories(folder);
		Path part = folder.resolve(NATIVE_NAME + ".part");
		try {
			Files.write(part, jarBytes);
			moveIntoPlace(part, target);
		} finally {
			Files.deleteIfExists(part);
		}
		return target;
	}

	/** The bridge as the jar holds it, or null when this build of the mod was made without it. */
	static byte[] nativeFromJar() throws IOException {
		try (InputStream in = DlssFiles.class.getResourceAsStream(NATIVE_RESOURCE)) {
			return in == null ? null : in.readAllBytes();
		}
	}

	/** Moves a finished file over the one it replaces, in one step where the file system can. */
	static void moveIntoPlace(Path from, Path to) throws IOException {
		try {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/** A file's SHA-256, as lower-case hexadecimal. */
	public static String sha256(Path file) throws IOException {
		MessageDigest digest = digest();
		byte[] buffer = new byte[1 << 16];
		try (InputStream in = Files.newInputStream(file)) {
			for (int read; (read = in.read(buffer)) > 0;)
				digest.update(buffer, 0, read);
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	static String sha256(byte[] bytes) {
		return HexFormat.of().formatHex(digest().digest(bytes));
	}

	static MessageDigest digest() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			// every Java runtime has SHA-256
			throw new IllegalStateException(e);
		}
	}

	/** Whether this is a system DLSS can run on at all: 64-bit Windows on an Intel or AMD processor. */
	public static boolean platformSupported() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
		return os.contains("win") && (arch.equals("amd64") || arch.equals("x86_64"));
	}
}
