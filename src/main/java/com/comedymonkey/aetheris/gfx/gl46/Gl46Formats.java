package com.comedymonkey.aetheris.gfx.gl46;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;

import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;

/** The engine's formats and stages as OpenGL's constants, and back. */
final class Gl46Formats {
	private Gl46Formats() {}

	static int internalFormat(TextureFormat format) {
		return switch (format) {
			case RGBA8 -> GL11.GL_RGBA8;
			case RGBA8_SRGB -> GL21.GL_SRGB8_ALPHA8;
			case RGB10_A2 -> GL11.GL_RGB10_A2;
			case R11G11B10F -> GL30.GL_R11F_G11F_B10F;
			case RGBA16F -> GL30.GL_RGBA16F;
			case RGBA32F -> GL30.GL_RGBA32F;
			case R32F -> GL30.GL_R32F;
			case RG32F -> GL30.GL_RG32F;
			case RG16F -> GL30.GL_RG16F;
			case R8UI -> GL30.GL_R8UI;
			case RG32UI -> GL30.GL_RG32UI;
			case DEPTH24 -> GL14.GL_DEPTH_COMPONENT24;
			case DEPTH32F -> GL30.GL_DEPTH_COMPONENT32F;
			case DEPTH24_STENCIL8 -> GL30.GL_DEPTH24_STENCIL8;
			case DEPTH32F_STENCIL8 -> GL30.GL_DEPTH32F_STENCIL8;
		};
	}

	static int shaderType(ShaderStage stage) {
		return switch (stage) {
			case VERTEX -> GL20.GL_VERTEX_SHADER;
			case FRAGMENT -> GL20.GL_FRAGMENT_SHADER;
			case COMPUTE -> GL43.GL_COMPUTE_SHADER;
		};
	}

	/**
	 * The engine format closest to an existing texture's. Someone else's texture may have been made with an unsized
	 * format (Minecraft's depth buffer is), so depth textures are told apart by what they actually store: whether
	 * there are stencil bits, and whether depth is floating point.
	 */
	static TextureFormat describe(int texture) {
		int depthBits = GL45.glGetTextureLevelParameteri(texture, 0, GL14.GL_TEXTURE_DEPTH_SIZE);
		if (depthBits > 0) {
			boolean stencil = GL45.glGetTextureLevelParameteri(texture, 0, GL30.GL_TEXTURE_STENCIL_SIZE) > 0;
			boolean floating = GL45.glGetTextureLevelParameteri(texture, 0, GL30.GL_TEXTURE_DEPTH_TYPE) == GL11.GL_FLOAT;
			if (stencil)
				return floating ? TextureFormat.DEPTH32F_STENCIL8 : TextureFormat.DEPTH24_STENCIL8;
			return floating ? TextureFormat.DEPTH32F : TextureFormat.DEPTH24;
		}
		int internal = GL45.glGetTextureLevelParameteri(texture, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
		for (TextureFormat format : TextureFormat.values())
			if (format.kind() == TextureFormat.Kind.COLOR && internalFormat(format) == internal)
				return format;
		// any other colour layout: the engine only ever attaches or samples it, for which RGBA8 describes it well enough
		return TextureFormat.RGBA8;
	}

	static String framebufferStatus(int status) {
		return switch (status) {
			case GL30.GL_FRAMEBUFFER_COMPLETE -> "complete";
			case GL30.GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT -> "an attachment is incomplete";
			case GL30.GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT -> "no attachments";
			case GL30.GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER -> "a draw buffer has no attachment";
			case GL30.GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER -> "the read buffer has no attachment";
			case GL30.GL_FRAMEBUFFER_UNSUPPORTED -> "this combination of formats is not supported";
			case GL30.GL_FRAMEBUFFER_INCOMPLETE_MULTISAMPLE -> "attachments differ in sample count";
			default -> "status 0x" + Integer.toHexString(status);
		};
	}
}
