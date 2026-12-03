package com.comedymonkey.aetheris.gfx.gl46;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

/**
 * Copies the game's finished picture into a texture shared with another API, for that API to present
 * (present.VulkanPresenter). The copy is turned upside down on the way: OpenGL keeps a texture's first row at the
 * bottom of the picture, and a Vulkan swapchain shows its first row at the top, while a shared image is the same rows
 * in the same order for both.
 * <p>
 * It uses two framebuffers of its own by name (direct state access), so no binding the game relies on changes. The one
 * piece of the context's state a blit obeys that the game may have left set is the scissor test; it is switched off
 * for the copy and put back as it was.
 */
public final class Gl46FrameCopy implements AutoCloseable {
	private int read, draw;

	public Gl46FrameCopy() {
		read = GL45.glCreateFramebuffers();
		draw = GL45.glCreateFramebuffers();
	}

	/**
	 * Copies the whole of one texture into the whole of another, upside down, stretched if their sizes differ.
	 *
	 * @param source the texture the game shows (its main target's colour texture, as the game's blit to the window
	 *               reads it)
	 * @param target a colour texture on shared memory ({@link Gl46Sharing.Texture#id})
	 */
	public void copyFlipped(int source, int sourceWidth, int sourceHeight, int target, int targetWidth, int targetHeight) {
		// (attached afresh each time: the game remakes its target's texture on a resize, sometimes under the same name)
		GL45.glNamedFramebufferTexture(read, GL30.GL_COLOR_ATTACHMENT0, source, 0);
		GL45.glNamedFramebufferTexture(draw, GL30.GL_COLOR_ATTACHMENT0, target, 0);
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		if (scissor)
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
		boolean same = sourceWidth == targetWidth && sourceHeight == targetHeight;
		GL45.glBlitNamedFramebuffer(read, draw, 0, 0, sourceWidth, sourceHeight, 0, targetHeight, targetWidth, 0, GL11.GL_COLOR_BUFFER_BIT,
			same ? GL11.GL_NEAREST : GL11.GL_LINEAR);
		if (scissor)
			GL11.glEnable(GL11.GL_SCISSOR_TEST);
	}

	@Override
	public void close() {
		if (read != 0)
			GL30.glDeleteFramebuffers(read);
		if (draw != 0)
			GL30.glDeleteFramebuffers(draw);
		read = draw = 0;
	}
}
