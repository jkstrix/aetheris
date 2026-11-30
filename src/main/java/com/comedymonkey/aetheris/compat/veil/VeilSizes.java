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
 * next wanted. Called here with the render size when the render scale comes into use or changes, and with the window's
 * size when it goes out of use, and never in a steady frame (it costs milliseconds). It is Veil's own path, but not one
 * of its published ones ({@code VeilRenderSystem.resize} is marked internal).
 * <p>
 * So that Veil's buffers can stay the render size for the whole frame, everything of Veil's that draws into them is
 * inside the part of the frame drawn at the render size: the world, the hand with Veil's first-person pass, and the
 * post-processing Veil runs after the entity outlines. What is left is the interface, where Veil's dynamic buffers must
 * be off: an item in a slot is drawn with a render type that would otherwise bind Veil's framebuffer over the render
 * size's textures. Veil switches them off itself when it draws the hand; {@link #worldSpanEnded} does it for a frame in
 * which there is no hand (third person, a spectator, the interface hidden).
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

	/**
	 * The part of the frame drawn at the render size is over. Veil's dynamic buffers are switched off until Veil switches
	 * them on again in the next frame's world (its hook before the translucent stage does), as its own first-person pass
	 * leaves them.
	 */
	public static void worldSpanEnded() {
		VeilRenderSystem.renderer().getDynamicBufferManger().setEnabled(false);
	}
}
