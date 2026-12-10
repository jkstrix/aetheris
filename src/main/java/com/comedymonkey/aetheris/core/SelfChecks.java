package com.comedymonkey.aetheris.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.CapabilityRequirements;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Proves, each time the engine switches on, that the things it depends on really work on this device and beside the
 * mods that are installed, so a problem is reported as a reason the engine is off instead of showing as wrong pictures
 * (docs/architecture/05-compatibility-layer.md, section 7).
 * <p>
 * Each check leaves nothing behind: what it creates, it closes.
 */
public final class SelfChecks {
	/** How many numbers the compute check writes. */
	public static final int COMPUTE_VALUES = 64;

	/** Writes 7i + 3 into each of a storage buffer's values: exercises compute shaders and storage buffers together. */
	public static final String COMPUTE_SOURCE = """
		#version 460 core
		layout(local_size_x = 64) in;
		layout(std430, binding = 0) buffer Values { uint values[]; };
		void main() {
			uint i = gl_GlobalInvocationID.x;
			values[i] = i * 7u + 3u;
		}
		""";

	/**
	 * The two passes of the render graph part of the start-up check of Vulkan and OpenGL working together
	 * (integration.CrossApiCheck), written as the engine's compute shaders are: storage blocks, textures, images and the
	 * uniform block each numbered from 0, so that on a device with one numbering for them all they would collide if it
	 * did not move them apart. The first paints each pixel with where it is, from a storage block of steps; the second
	 * reads that and writes it turned about. They are here, beside the compute check's, so that the build can compile
	 * them all for the mod's jar (gfx.vk.ShippedSpirv).
	 */
	public static final String CROSS_API_PAINT_SOURCE = """
		#version 460 core
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(std140, binding = 0) uniform Settings { vec4 tint; };
		layout(std430, binding = 0) readonly buffer Steps { float steps[]; };
		layout(rgba8, binding = 0) uniform writeonly image2D target;
		void main() {
			ivec2 at = ivec2(gl_GlobalInvocationID.xy);
			imageStore(target, at, vec4(steps[at.x], steps[at.y], tint.b, 1.0));
		}
		""";
	public static final String CROSS_API_TURN_SOURCE = """
		#version 460 core
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(std140, binding = 0) uniform Settings { vec4 tint; };
		layout(binding = 0) uniform sampler2D source;
		layout(rgba8, binding = 0) uniform writeonly image2D target;
		void main() {
			ivec2 at = ivec2(gl_GlobalInvocationID.xy);
			vec4 seen = texelFetch(source, at, 0);
			imageStore(target, at, vec4(seen.g, seen.r, tint.a - seen.b, 1.0));
		}
		""";

	private SelfChecks() {}

	/** @throws EngineException naming the first check that failed */
	public static void run(GfxDevice device, HostEnvironment host) {
		List<String> missing = CapabilityRequirements.missing(device.capabilities(), device.profile());
		if (!missing.isEmpty())
			throw new EngineException(ActivationBlocker.Kind.UNSUPPORTED_DEVICE,
				device.capabilities().renderer() + " (" + device.capabilities().api() + ") lacks " + String.join(", ", missing));
		// (a device for OpenGL 4.1 has no compute shaders and is never asked for one)
		if (device.profile() == CapabilityRequirements.Profile.GL46)
			compute(device);
		upload(device);
		sharedDepth(device, host.mainTarget());
	}

	/** A compute shader fills a storage buffer and the CPU reads back what it wrote. */
	private static void compute(GfxDevice device) {
		int bytes = COMPUTE_VALUES * Integer.BYTES;
		try (GpuBuffer values = device.createBuffer(new BufferDesc("selfcheck/compute", bytes, BufferUsage.DYNAMIC, MemoryCategory.STAGING));
			GpuProgram program = device.createProgram(ProgramDesc.compute("selfcheck/compute", COMPUTE_SOURCE))) {
			device.writeBuffer(values, 0, direct(bytes));
			device.dispatchCompute(program, List.of(new BufferBinding(0, values)), 1, 1, 1);
			ByteBuffer read = direct(bytes);
			device.readBuffer(values, 0, read);
			for (int i = 0; i < COMPUTE_VALUES; i++)
				if (read.getInt(i * Integer.BYTES) != i * 7 + 3)
					throw failed("compute shaders", "value " + i + " came back as " + read.getInt(i * Integer.BYTES) + ", not " + (i * 7 + 3));
		}
	}

	/** Bytes written through a mapped buffer arrive, by a GPU-side copy, in a buffer the CPU cannot write. */
	private static void upload(GfxDevice device) {
		int bytes = 256;
		try (GpuBuffer staging = device.createBuffer(new BufferDesc("selfcheck/staging", bytes, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING));
			GpuBuffer target = device.createBuffer(new BufferDesc("selfcheck/target", bytes, BufferUsage.GPU_ONLY, MemoryCategory.STAGING))) {
			ByteBuffer mapped = staging.mapped();
			for (int i = 0; i < bytes; i++)
				mapped.put(i, (byte) (i * 31 + 5));
			device.flushMapped(staging, 0, bytes);
			device.copyBuffer(staging, 0, target, 0, bytes);
			ByteBuffer read = direct(bytes);
			device.readBuffer(target, 0, read);
			for (int i = 0; i < bytes; i++)
				if (read.get(i) != (byte) (i * 31 + 5))
					throw failed("mapped buffer uploads", "byte " + i + " did not arrive");
		}
	}

	/**
	 * The game's depth buffer can be the depth of one of the engine's own framebuffers. The whole frame depends on this:
	 * the engine's terrain and everything the game and other mods draw are depth-tested against each other through it
	 * (docs/architecture/00-rendering-architecture.md, section 5.1).
	 */
	private static void sharedDepth(GfxDevice device, HostEnvironment.MainTarget main) {
		try (GpuTexture depth = device.importTexture("main depth", main.depthTextureHandle());
			GpuTexture color = device.createTexture(TextureDesc.of("selfcheck/color", depth.width(), depth.height(), TextureFormat.RGBA8, MemoryCategory.FRAME));
			GpuFramebuffer framebuffer = device.createFramebuffer(new FramebufferDesc("selfcheck/shared depth", List.of(color), depth))) {
			if (depth.format().kind() == TextureFormat.Kind.COLOR)
				throw failed("sharing the game's depth buffer", "the game's depth texture is not a depth format");
			if (!framebuffer.isComplete())
				throw failed("sharing the game's depth buffer", framebuffer.status() + " (depth is " + depth.format() + ", " + depth.width() + "x" + depth.height() + ")");
		}
	}

	private static ByteBuffer direct(int bytes) {
		return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
	}

	private static EngineException failed(String what, String detail) {
		return new EngineException(ActivationBlocker.Kind.ENGINE_ERROR, "self-check failed for " + what + ": " + detail);
	}
}
