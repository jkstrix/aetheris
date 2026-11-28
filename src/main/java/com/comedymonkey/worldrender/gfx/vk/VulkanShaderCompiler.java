package com.comedymonkey.worldrender.gfx.vk;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryUtil;

/**
 * Turns the engine's GLSL into SPIR-V, the form Vulkan takes shaders in, at run time (the shaderc library). The same
 * shader sources then serve both graphics APIs (docs/architecture/03-shader-architecture.md, section 8).
 */
public final class VulkanShaderCompiler {
	private VulkanShaderCompiler() {}

	/**
	 * Compiles a compute shader.
	 *
	 * @param name   the shader's name, for error messages
	 * @param source complete GLSL, already preprocessed
	 * @return the SPIR-V, in memory the caller frees with {@link MemoryUtil#memFree}
	 * @throws IllegalStateException with the compiler's message when it doesn't compile
	 */
	public static ByteBuffer compileCompute(String name, String source) {
		long compiler = shaderc_compiler_initialize();
		if (compiler == 0)
			throw new IllegalStateException("the shader compiler would not start");
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
		// off the stack: a shader source can be larger than the scratch stack
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
		ByteBuffer nameBytes = MemoryUtil.memUTF8(name);
		ByteBuffer entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, shaderc_glsl_compute_shader, nameBytes, entry, options);
			if (result == 0)
				throw new IllegalStateException(name + ": the shader compiler returned nothing");
			if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success)
				throw new IllegalStateException(name + " did not compile for Vulkan:\n" + shaderc_result_get_error_message(result));
			ByteBuffer spirv = shaderc_result_get_bytes(result);
			// the result's own memory goes when it is released
			ByteBuffer copy = MemoryUtil.memAlloc(spirv.remaining());
			copy.put(spirv).flip();
			return copy;
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(nameBytes);
			MemoryUtil.memFree(sourceBytes);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
