package com.comedymonkey.aetheris.integration;

/**
 * Which of Aetheris's two modes draws the world (docs/research/2026-12-09-two-modes/05-plan.md). Both draw the frame
 * with OpenGL; they differ in whether Vulkan stands beside it.
 */
public enum Backend {
	/** Aetheris - Vulkan: ray tracing, DLSS, frame generation and presenting through Vulkan may be used, where the card has them. */
	VULKAN,
	/** Aetheris - OpenGL: no Vulkan device is made or asked about. Shadows are the shadow maps and upscaling is Aetheris's own. */
	OPENGL
}
