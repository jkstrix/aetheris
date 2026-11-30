package com.comedymonkey.aetheris.compat.veil;

import foundry.veil.api.client.render.VeilRenderSystem;

/**
 * Keeps Veil's screen-sized buffers at the size of whatever the main target is at the moment, while the world is drawn
 * at a render size smaller than the window (stage U3, integration.RenderSize).
 * <p>
 * Veil sizes them only when the window is resized: its mixin into {@code GameRenderer.resize} calls
 * {@code VeilRenderSystem.resize} with the main target's size, which (VeilRenderer.resize, Veil 4.3.2) remakes every
 * framebuffer whose definition has no fixed size ({@code veil:light} and {@code veil:post}), gives its dynamic buffers
 * (albedo, normal, light, debug) storage of the new size and drops the framebuffers it had made over them and the main
 * target's textures, and drops its first-person and bloom framebuffers, which it makes again from the main target when
 * next wanted. Called here with the render size as the world starts and with the window's size as it ends, that same
 * path makes everything of Veil's agree with the main target in each part of the frame. It is Veil's own path, but not
 * one of its published ones ({@code VeilRenderSystem.resize} is marked internal).
 * <p>
 * LOADING. Names Veil's classes, so it is reached only behind the test that Veil is installed (integration.RenderSize);
 * a failure to link is caught there and render scale is then not used for the session.
 */
public final class VeilSizes {
	private VeilSizes() {}

	/** Has Veil size its screen-sized buffers to this many pixels across and up. */
	public static void resize(int width, int height) {
		VeilRenderSystem.resize(width, height);
	}
}
