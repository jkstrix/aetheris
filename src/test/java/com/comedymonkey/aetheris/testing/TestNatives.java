package com.comedymonkey.aetheris.testing;

import org.lwjgl.system.MemoryUtil;

/**
 * Gets LWJGL's native library loaded for the unit tests, which have two copies of LWJGL's classes: the game's (in the
 * launcher's own layer, which the engine's classes and the tests use) and a second on the plain class path, which the
 * Vulkan binding and shaderc are loaded with. Each copy loads lwjgl.dll for itself, and Java refuses to load the one
 * file into two class loaders ("already loaded in another classloader"). So the game's copy loads it first, from where
 * it always does, and the second is sent to a folder of its own for its copy of the file.
 * <p>
 * In the game there is one class loader for all of it and none of this is needed.
 */
public final class TestNatives {
	private static boolean ready;

	private TestNatives() {}

	/** To be called before anything of shaderc's or the Vulkan binding's is touched; once is enough, more is harmless. */
	public static synchronized void ready() {
		if (ready)
			return;
		// the game's copy first
		MemoryUtil.memFree(MemoryUtil.memAlloc(1));
		String libraryPath = System.getProperty("org.lwjgl.librarypath"), extractTo = System.getProperty("org.lwjgl.system.SharedLibraryExtractDirectory");
		System.clearProperty("org.lwjgl.librarypath");
		System.setProperty("org.lwjgl.system.SharedLibraryExtractDirectory", "lwjgl_aetheris_tests");
		try {
			Class.forName("org.lwjgl.util.shaderc.Shaderc", true, TestNatives.class.getClassLoader());
		} catch (ClassNotFoundException e) {
			throw new IllegalStateException("shaderc is not on the tests' class path", e);
		} finally {
			restore("org.lwjgl.librarypath", libraryPath);
			restore("org.lwjgl.system.SharedLibraryExtractDirectory", extractTo);
		}
		ready = true;
	}

	private static void restore(String key, String value) {
		if (value == null)
			System.clearProperty(key);
		else
			System.setProperty(key, value);
	}
}
