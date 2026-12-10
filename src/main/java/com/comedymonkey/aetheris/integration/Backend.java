package com.comedymonkey.aetheris.integration;

/**
 * Which of Aetheris's two modes draws the world (docs/research/2026-12-09-two-modes/05-plan.md). Both draw the frame
 * with OpenGL; they differ in whether Vulkan stands beside it.
 */
public enum Backend {
	/** Aetheris - Vulkan: ray tracing, DLSS, frame generation and presenting through Vulkan may be used, where the card has them. */
	VULKAN,
	/** Aetheris - OpenGL: no Vulkan device is made or asked about. Shadows are the shadow maps and upscaling is Aetheris's own. */
	OPENGL;

	/**
	 * Whether the frame is drawn by the device for OpenGL 4.1 (gfx.gl41): always on a Mac, which has no newer OpenGL, and
	 * on any machine with {@code -Daetheris.gl41=true}, for trying that device where it can be compared with the other.
	 * Vulkan is then not used, whatever the setting says. Read once.
	 */
	public static final boolean GL41 = Boolean.getBoolean("aetheris.gl41")
		|| System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac");
}
