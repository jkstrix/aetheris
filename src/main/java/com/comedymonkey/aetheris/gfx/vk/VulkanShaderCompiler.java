package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryUtil;

/**
 * Turns the engine's GLSL into SPIR-V, the form Vulkan takes shaders in (the shaderc library). The same shader sources
 * then serve both graphics APIs (docs/architecture/03-shader-architecture.md, section 8).
 * <p>
 * Shaderc is not in the mod's jar. The build compiles the shaders a game needs with this class (ShippedSpirv, which
 * the engine asks instead of this), so in a built jar it is never reached for them; in a dev run it compiles the dev
 * variants that are not shipped. Called where shaderc is missing, it throws a {@link LinkageError}.
 */
public final class VulkanShaderCompiler {
	/**
	 * Where each kind of binding begins in a shader compiled by {@link #compileEngineCompute}. The engine's shaders number
	 * their storage blocks, sampled textures, images and uniform blocks each from 0, which OpenGL keeps apart and Vulkan
	 * does not: a descriptor set has one numbering. So each kind is moved to a range of its own, and binding N of a kind
	 * is found at that kind's base plus N.
	 */
	public static final int STORAGE_BASE = 0, TEXTURE_BASE = 32, IMAGE_BASE = 64, UNIFORM_BASE = 96;

	private VulkanShaderCompiler() {}

	/**
	 * Compiles a compute shader written for Vulkan: its bindings are numbered as it numbers them.
	 *
	 * @param name   the shader's name, for error messages
	 * @param source complete GLSL, already preprocessed
	 * @return the SPIR-V, in memory the caller frees with {@link MemoryUtil#memFree}
	 * @throws IllegalStateException with the compiler's message when it doesn't compile
	 */
	public static ByteBuffer compileCompute(String name, String source) {
		return compile(name, source, false);
	}

	/**
	 * Compiles a compute shader written as the engine's are for either graphics API, with each kind of binding numbered
	 * from 0: the kinds are moved apart ({@link #STORAGE_BASE} and the rest).
	 *
	 * @param name   the shader's name, for error messages
	 * @param source complete GLSL, already preprocessed
	 * @return the SPIR-V, in memory the caller frees with {@link MemoryUtil#memFree}
	 * @throws IllegalStateException with the compiler's message when it doesn't compile
	 */
	public static ByteBuffer compileEngineCompute(String name, String source) {
		return compile(name, source, true);
	}

	private static ByteBuffer compile(String name, String source, boolean moveKindsApart) {
		long compiler = shaderc_compiler_initialize();
		if (compiler == 0)
			throw new IllegalStateException("the shader compiler would not start");
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
		if (moveKindsApart) {
			shaderc_compile_options_set_binding_base(options, shaderc_uniform_kind_storage_buffer, STORAGE_BASE);
			// (a texture with its sampler, as GLSL's sampler2D is, counts as a texture; a sampler alone goes with them)
			shaderc_compile_options_set_binding_base(options, shaderc_uniform_kind_texture, TEXTURE_BASE);
			shaderc_compile_options_set_binding_base(options, shaderc_uniform_kind_sampler, TEXTURE_BASE);
			shaderc_compile_options_set_binding_base(options, shaderc_uniform_kind_image, IMAGE_BASE);
			shaderc_compile_options_set_binding_base(options, shaderc_uniform_kind_buffer, UNIFORM_BASE);
		}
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
