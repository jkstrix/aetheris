package com.comedymonkey.aetheris.terrain;

/**
 * Whether smooth see-through surfaces other than water (stained glass, ice) are given mirrored rays of their own with the
 * late rays ({@link SunTracer#setLateMirrors}), while traced reflections are on: the nearest such surface at each pixel
 * mirrors what its ray found (shaders/trace/seethrough.frag, trace/late.comp, terrain/forward.frag), where it searched the
 * screen before, and found pieces of the wrong things there once the pack made glass smooth. The setting Glass Reflections
 * (integration.AetherisConfig.GLASS_MIRRORS) switches it, told here each frame; {@code -Daetheris.glassMirrors=false}
 * still leaves them to the screen whatever the setting says. Read on the render thread.
 */
public final class GlassMirrors {
	/** {@code -Daetheris.glassMirrors=false}. Read once. */
	private static final boolean HELD_OFF = "false".equals(System.getProperty("aetheris.glassMirrors"));
	/** The setting as last told; on until told, as it is by default. */
	private static volatile boolean wanted = true;

	private GlassMirrors() {}

	/** Whether glass is given mirrored rays now. */
	public static boolean on() {
		return wanted && !HELD_OFF;
	}

	/** The setting, told each frame by the client. */
	public static void set(boolean on) {
		wanted = on;
	}
}
