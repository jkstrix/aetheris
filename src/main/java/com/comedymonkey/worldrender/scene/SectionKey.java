package com.comedymonkey.worldrender.scene;

/**
 * A section of the world (16 blocks cubed) named by one number: its three section coordinates packed together. The
 * packing is the same as Minecraft's own, so the two can be passed back and forth unchanged, but the engine's core
 * reads it through this class and not through Minecraft's.
 */
public final class SectionKey {
	private SectionKey() {}

	public static long pack(int x, int y, int z) {
		return ((long) x & 0x3FFFFF) << 42 | ((long) y & 0xFFFFF) | ((long) z & 0x3FFFFF) << 20;
	}

	public static int x(long key) {
		return (int) (key >> 42);
	}

	public static int y(long key) {
		return (int) (key << 44 >> 44);
	}

	public static int z(long key) {
		return (int) (key << 22 >> 42);
	}
}
