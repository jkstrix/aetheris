package com.comedymonkey.aetheris.gfx.vk;

import com.comedymonkey.aetheris.gfx.api.GpuProgram;

/**
 * A compute program made from the engine's GLSL: its pipeline, and the layout of the one descriptor set it binds,
 * read from the compiled shader. Both belong to the device and are shared with any other program of the same shader.
 */
public final class Program extends Resource implements GpuProgram {
	final DescriptorLayout layout;
	final ComputePipeline pipeline;

	Program(VulkanDevice owner, VulkanResources.Entry entry, DescriptorLayout layout, ComputePipeline pipeline) {
		super(owner, entry);
		this.layout = layout;
		this.pipeline = pipeline;
	}
}
