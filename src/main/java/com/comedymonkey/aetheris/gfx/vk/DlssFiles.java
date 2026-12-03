package com.comedymonkey.aetheris.gfx.vk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where DLSS's libraries live on a player's machine, and the checks made on them before anything loads them
 * (docs/architecture/13-upscaling-and-frame-generation.md, stages N1 and F1):
 * <ul>
 * <li>The mod's own bridge to NGX, {@value #NATIVE_NAME}, travels inside the mod's jar and is unpacked to
 * {@code <game>/aetheris/native/}, replaced whenever its bytes differ from the jar's. It is loaded only from there, and
 * only after its bytes have been found to be the jar's.</li>
 * <li>NVIDIA's own libraries ({@link Nvidia}: {@value #NVIDIA_NAME} for DLSS, {@value #GENERATION_NAME} for DLSS Frame
 * Generation, {@value #RECONSTRUCTION_NAME} for DLSS Ray Reconstruction) are never in the jar. They are in
 * {@code <game>/aetheris/nvidia/}, fetched from NVIDIA's own repository with the player's consent ({@link DlssDownload})
 * or put there by hand (ray reconstruction's only by hand, as yet), and each is used only if its SHA-256 is the one
 * pinned here: version {@value #NVIDIA_VERSION}, the version this bridge was built and tested with. A file of any other
 * content is refused, signed by NVIDIA or not (docs/phases/11-dlss-bridge.md says why), with one exception for the
 * developer: with {@code -Daetheris.ngxDevelopmentLibraries=true} the development builds in the same SDK are taken too,
 * by their own pinned SHA-256, for NVIDIA's on-screen debugging aids (docs/phases/12-frame-generation.md).</li>
 * </ul>
 * Nothing here unpacks, downloads or loads anything until it is asked to: with DLSS and frame generation never switched
 * on, none of it runs.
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
	/** NVIDIA's DLSS Frame Generation library, of the same version and from the same tag. */
	public static final String GENERATION_NAME = "nvngx_dlssg.dll";
	/** Its size in bytes (the SDK's file; NVIDIA's repository offered the same length to a HEAD request on 2026-11-30). */
	public static final long GENERATION_BYTES = 7_506_544L;
	/** Its SHA-256, computed from the file in NVIDIA's DLSS SDK at tag v310.9.16 (lib/Windows_x86_64/rel). */
	public static final String GENERATION_SHA256 = "8d59d49b36410dd6b62fef2503a5871d347415bd85d943fa0848563a95dd50c7";
	/**
	 * NVIDIA's DLSS Ray Reconstruction library, of the same version and from the same tag (the RR guide, section 2.1:
	 * "In the case of DLSS Ray Reconstruction, it is nvngx_dlssd.dll"). Nothing in the game asks for it yet: only the
	 * spike's self-test, with {@code -Daetheris.dlssRayReconstruction=true} (integration.RayReconstructionCheck), and only
	 * when the file is already in its folder. No download box offers it.
	 */
	public static final String RECONSTRUCTION_NAME = "nvngx_dlssd.dll";
	/** Its size in bytes (the SDK's file at tag v310.9.16). */
	public static final long RECONSTRUCTION_BYTES = 48_343_664L;
	/** Its SHA-256, computed from the file in NVIDIA's DLSS SDK at tag v310.9.16 (lib/Windows_x86_64/rel). */
	public static final String RECONSTRUCTION_SHA256 = "b49435ae346f227feafe7bbe937d88277ea0ee7323975ec06488f377fdb46cee";
	/** Whether the developer has asked for NVIDIA's development builds to be taken as well ({@link Nvidia#developmentSha256}). */
	static final boolean DEVELOPMENT_LIBRARIES = Boolean.getBoolean("aetheris.ngxDevelopmentLibraries");

	/** NVIDIA's libraries, each a file of its own, each for one feature of NGX's. */
	public enum Nvidia {
		/** DLSS Super Resolution, the upscaler. */
		SUPER_RESOLUTION(NVIDIA_NAME, "DLSS", NVIDIA_BYTES, NVIDIA_SHA256, "90f2f70d4d48978e0314900e85ef2e74dc79113c0a4e6b9841a1e50a1bf2b940",
			NgxBridge.FEATURE_SUPER_RESOLUTION),
		/** DLSS Frame Generation. */
		FRAME_GENERATION(GENERATION_NAME, "DLSS Frame Generation", GENERATION_BYTES, GENERATION_SHA256,
			"b49508de88b4c590a84f56128871d784cb87aaa2d32a0258f7786fffaf837fdc", NgxBridge.FEATURE_FRAME_GENERATION),
		/**
		 * DLSS Ray Reconstruction: denoising and upscaling in one (the spike; docs/analysis/2026-12-03-dlss-ray-
		 * reconstruction.md). Not asked ahead of the shared device's making (integration.VulkanDevices.AHEAD), and in no
		 * download box.
		 */
		RAY_RECONSTRUCTION(RECONSTRUCTION_NAME, "DLSS Ray Reconstruction", RECONSTRUCTION_BYTES, RECONSTRUCTION_SHA256,
			"c81bbf920c5cc710ca07b304ba1994ab5f8b003892c8f1d07e411850480f2120", NgxBridge.FEATURE_RAY_RECONSTRUCTION);

		private final String fileName, feature, sha256, developmentSha256;
		private final long bytes;
		private final int ngxFeature;

		Nvidia(String fileName, String feature, long bytes, String sha256, String developmentSha256, int ngxFeature) {
			this.fileName = fileName;
			this.feature = feature;
			this.bytes = bytes;
			this.sha256 = sha256;
			this.developmentSha256 = developmentSha256;
			this.ngxFeature = ngxFeature;
		}

		/** The file's name, which is what NGX looks for. */
		public String fileName() {
			return fileName;
		}

		/** The feature it is, as a player knows it: "DLSS", "DLSS Frame Generation". */
		public String feature() {
			return feature;
		}

		/** Its size in bytes, as NVIDIA publishes it. */
		public long bytes() {
			return bytes;
		}

		/** The SHA-256 of the pinned release build, lower-case hexadecimal. */
		public String sha256() {
			return sha256;
		}

		/**
		 * The SHA-256 of NVIDIA's development build of the same version (lib/Windows_x86_64/dev in the SDK), which draws a
		 * watermark and NVIDIA's debugging aids and must never be shipped. Taken only with
		 * {@code -Daetheris.ngxDevelopmentLibraries=true}, and never downloaded.
		 */
		public String developmentSha256() {
			return developmentSha256;
		}

		/** Where it comes from: NVIDIA's own public repository, at the release's tag (which names commit 9981c63). */
		public String url() {
			return "https://raw.githubusercontent.com/NVIDIA/DLSS/v" + NVIDIA_VERSION + "/lib/Windows_x86_64/rel/" + fileName;
		}

		/** NGX's number for the feature (NVSDK_NGX_Feature). */
		int ngxFeature() {
			return ngxFeature;
		}

		/** Whether a file of this hash is to be used. */
		boolean accepts(String hash) {
			return sha256.equals(hash) || DEVELOPMENT_LIBRARIES && developmentSha256.equals(hash);
		}
	}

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
		return file(Nvidia.SUPER_RESOLUTION);
	}

	/** Where one of NVIDIA's libraries should be. */
	public Path file(Nvidia library) {
		return nvidiaFolder().resolve(library.fileName());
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

	/** Looks at NVIDIA's DLSS library where it should be, reading the whole file to hash it when it is there. */
	public NvidiaState nvidiaState() {
		return state(Nvidia.SUPER_RESOLUTION);
	}

	/** The libraries of NVIDIA that have a file where it should be, whatever is in it. */
	public java.util.Set<Nvidia> present() {
		java.util.EnumSet<Nvidia> there = java.util.EnumSet.noneOf(Nvidia.class);
		for (Nvidia library : Nvidia.values())
			if (Files.isRegularFile(file(library)))
				there.add(library);
		return there;
	}

	/**
	 * Looks at one of NVIDIA's libraries where it should be, reading the whole file to hash it when it is there. This is
	 * the check made before the library is loaded, so it always reads the file.
	 */
	public NvidiaState state(Nvidia library) {
		Path file = file(library);
		if (!Files.isRegularFile(file))
			return NvidiaState.MISSING;
		try {
			return library.accepts(hashAndRemember(file)) ? NvidiaState.READY : NvidiaState.WRONG;
		} catch (IOException e) {
			return NvidiaState.UNREADABLE;
		}
	}

	/**
	 * As {@link #state}, except that a file hashed before and not changed since (the same size and the same time of its
	 * last change) is not read again. For the settings screen, which asks at every click of the switch and again when the
	 * download box closes: reading NVIDIA's 59 MB file each time was a tenth of a second or more of the render thread.
	 * Nothing loads a library on this answer alone: loading checks with {@link #state}.
	 */
	public NvidiaState knownState(Nvidia library) {
		Path file = file(library);
		if (!Files.isRegularFile(file))
			return NvidiaState.MISSING;
		try {
			return library.accepts(knownSha256(file)) ? NvidiaState.READY : NvidiaState.WRONG;
		} catch (IOException e) {
			return NvidiaState.UNREADABLE;
		}
	}

	/** The hashes of files read before, by where they are, with their size and time of last change when they were read. */
	private static final Map<Path, Hashed> HASHED = new ConcurrentHashMap<>();

	private record Hashed(long bytes, FileTime changed, String sha256) {}

	/**
	 * A file's SHA-256, read again only when its size or time of last change is not what it was when it was last read.
	 * (Its attributes are taken before it is read, so a file changed while being read is read again next time.)
	 */
	static String knownSha256(Path file) throws IOException {
		BasicFileAttributes seen = Files.readAttributes(file, BasicFileAttributes.class);
		Hashed known = HASHED.get(file.toAbsolutePath().normalize());
		if (known != null && known.bytes() == seen.size() && known.changed().equals(seen.lastModifiedTime()))
			return known.sha256();
		return hashAndRemember(file, seen);
	}

	/** A file's SHA-256, always read, and remembered for {@link #knownSha256}. */
	private static String hashAndRemember(Path file) throws IOException {
		return hashAndRemember(file, Files.readAttributes(file, BasicFileAttributes.class));
	}

	private static String hashAndRemember(Path file, BasicFileAttributes seen) throws IOException {
		String hash = sha256(file);
		HASHED.put(file.toAbsolutePath().normalize(), new Hashed(seen.size(), seen.lastModifiedTime(), hash));
		return hash;
	}

	/** Why DLSS cannot be used, for a state other than {@link NvidiaState#READY}, in words a player can read; null for ready. */
	public String nvidiaProblem(NvidiaState state) {
		return problem(Nvidia.SUPER_RESOLUTION, state);
	}

	/** Why one of NVIDIA's libraries cannot be used, for a state other than ready, in words a player can read; null for ready. */
	public String problem(Nvidia library, NvidiaState state) {
		String name = library.fileName();
		return switch (state) {
			case READY -> null;
			case MISSING -> "NVIDIA's " + library.feature() + " library (" + name + ") is not in " + nvidiaFolder() + " yet";
			case WRONG -> "the " + name + " in " + nvidiaFolder() + " is not version " + NVIDIA_VERSION
				+ ", the one Aetheris is made for (its contents do not match); delete it and let Aetheris fetch the right one";
			case UNREADABLE -> "the " + name + " in " + nvidiaFolder() + " could not be read";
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
