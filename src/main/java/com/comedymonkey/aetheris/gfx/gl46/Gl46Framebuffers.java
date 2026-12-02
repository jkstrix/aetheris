package com.comedymonkey.aetheris.gfx.gl46;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

/** Framebuffers that are not the engine's own, as OpenGL has them: for the dev tools' reports. */
public final class Gl46Framebuffers {
	private Gl46Framebuffers() {}

	/**
	 * What a framebuffer has attached for depth, stencil and its first colour, as OpenGL has it: the kind of object, its
	 * number, its format as the driver names it, its size and samples. For finding out why two framebuffers will not
	 * copy to one another.
	 */
	public static String describe(int framebuffer) {
		StringBuilder all = new StringBuilder("framebuffer " + framebuffer + ", status 0x" + Integer.toHexString(GL45.glCheckNamedFramebufferStatus(framebuffer, GL30.GL_FRAMEBUFFER)));
		int[] points = {GL30.GL_DEPTH_ATTACHMENT, GL30.GL_STENCIL_ATTACHMENT, GL30.GL_COLOR_ATTACHMENT0};
		String[] names = {"depth", "stencil", "colour 0"};
		for (int i = 0; i < points.length; i++) {
			int kind = GL45.glGetNamedFramebufferAttachmentParameteri(framebuffer, points[i], GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
			all.append("; ").append(names[i]).append(": ");
			if (kind == GL11.GL_NONE) {
				all.append("nothing");
				continue;
			}
			int name = GL45.glGetNamedFramebufferAttachmentParameteri(framebuffer, points[i], GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
			if (kind == GL30.GL_RENDERBUFFER)
				all.append("renderbuffer ").append(name).append(", 0x").append(Integer.toHexString(GL45.glGetNamedRenderbufferParameteri(name, GL30.GL_RENDERBUFFER_INTERNAL_FORMAT)))
					.append(", ").append(GL45.glGetNamedRenderbufferParameteri(name, GL30.GL_RENDERBUFFER_WIDTH)).append("x")
					.append(GL45.glGetNamedRenderbufferParameteri(name, GL30.GL_RENDERBUFFER_HEIGHT)).append(", samples ")
					.append(GL45.glGetNamedRenderbufferParameteri(name, GL30.GL_RENDERBUFFER_SAMPLES));
			else
				all.append("texture ").append(name).append(", 0x").append(Integer.toHexString(GL45.glGetTextureLevelParameteri(name, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT)))
					.append(", ").append(GL45.glGetTextureLevelParameteri(name, 0, GL11.GL_TEXTURE_WIDTH)).append("x")
					.append(GL45.glGetTextureLevelParameteri(name, 0, GL11.GL_TEXTURE_HEIGHT)).append(", depth bits ")
					.append(GL45.glGetTextureLevelParameteri(name, 0, GL14.GL_TEXTURE_DEPTH_SIZE)).append(", stencil bits ")
					.append(GL45.glGetTextureLevelParameteri(name, 0, GL30.GL_TEXTURE_STENCIL_SIZE));
		}
		return all.toString();
	}
}
