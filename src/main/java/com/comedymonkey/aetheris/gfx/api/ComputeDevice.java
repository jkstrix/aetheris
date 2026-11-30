package com.comedymonkey.aetheris.gfx.api;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * The part of a graphics device that needs no frame to draw into: buffers, textures, and compute shaders run over them.
 * It is what every device the engine has can do, whichever graphics API is underneath, so a pass written against it can
 * be placed on any of them (docs/architecture/00-rendering-architecture.md, section 9.1). The device that also draws
 * the frame is a {@link GfxDevice}.
 * <p>
 * The same shader source serves every device. A compute shader numbers its storage blocks, its sampled textures, its
 * images and its uniform block each from 0, as the bindings of a dispatch are numbered; a device whose API has one
 * numbering for them all moves each kind to a range of its own when it compiles the shader.
 * <p>
 * Every method must be called on the render thread.
 */
public interface ComputeDevice extends AutoCloseable {
	GpuBuffer createBuffer(BufferDesc desc);

	GpuTexture createTexture(TextureDesc desc);

	/**
	 * A device that is not also a {@link GfxDevice} takes compute programs only.
	 *
	 * @throws ShaderCompileException with the compiler's log when a stage doesn't compile or the program doesn't link
	 */
	GpuProgram createProgram(ProgramDesc desc);

	GpuSampler createSampler(SamplerDesc desc);

	/**
	 * Copies {@code data}'s remaining bytes into a {@link BufferUsage#DYNAMIC} buffer at {@code offset}. Dispatches made
	 * before this see what the buffer held before, and those made after see the new bytes.
	 */
	void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data);

	/**
	 * Runs a compute program with storage buffers, sampled textures, writable images and a uniform block, makes its writes
	 * visible to what follows, and leaves every piece of graphics state it touched as it found it. Everything bound must
	 * have been made by this device.
	 *
	 * @param uniforms a buffer made visible to the shader as uniform block 0, or null
	 */
	void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<TextureBinding> textures, List<ImageBinding> images,
		GpuBuffer uniforms, int groupsX, int groupsY, int groupsZ);

	/** Releases the device's own objects. Resources created from it must be closed first. */
	@Override
	void close();
}
