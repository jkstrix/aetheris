package com.comedymonkey.aetheris.gfx.gl46;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.NVXGPUMemoryInfo;

/**
 * What OpenGL itself says of the graphics card, for when Vulkan is not asked (Aetheris - OpenGL) or is not there: the
 * settings' suggestion for a card needs its name and memory whichever mode draws. Asked on the thread that draws, with
 * the game's context current; no device need have been made.
 */
public final class OpenGlCard {
	private OpenGlCard() {}

	/** The card's name as its OpenGL driver gives it, empty when it gives none. */
	public static String name() {
		String name = GL11.glGetString(GL11.GL_RENDERER);
		return name == null ? "" : name;
	}

	/** The card's own memory in megabytes, 0 when the driver has no way to say (only NVIDIA's has: GL_NVX_gpu_memory_info). */
	public static long memoryMb() {
		if (!GL.getCapabilities().GL_NVX_gpu_memory_info)
			return 0;
		return GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX) / 1024L;
	}
}
