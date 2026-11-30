package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.core.SelfChecks;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.ComputeDevice;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.gfx.vk.SharedDevices;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.graph.CompiledGraph;
import com.comedymonkey.aetheris.graph.RenderGraph;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Proves, on this machine and inside the game, that Vulkan and the game's OpenGL context can work on the same memory
 * (docs/architecture/10-phase-plan.md, Vulkan track). The engine's hardware ray tracing depends on every part of it:
 * <ol>
 * <li>a colour image, handed back and forth through semaphores, each API reading what the other wrote;</li>
 * <li>a depth image, the same, since the frame's depth is what the two sides most need to share;</li>
 * <li>a buffer, written by a Vulkan compute shader compiled from GLSL at run time and read by OpenGL, then the other
 * way round;</li>
 * <li>many hand-overs in a row, timed, to learn what sharing costs each frame;</li>
 * <li>a render graph of two compute passes, run with each pass on each of the two devices in turn: the same shader
 * sources, the same picture whichever device ran which (the phase plan's test of the Vulkan device, V1).</li>
 * </ol>
 * Called on the render thread. It leaves nothing behind.
 */
final class CrossApiCheck {
	private static final int SIZE = 64;
	/** Red, green, blue, alpha as bytes, red lowest: what each side writes for the other to find. */
	private static final int FROM_VULKAN = 0xFF4080C0, FROM_OPENGL = 0xFF20E060;
	private static final float DEPTH_FROM_VULKAN = 0.25f, DEPTH_FROM_OPENGL = 0.75f;
	private static final int HANDOVERS = 200;

	/**
	 * The two passes of the render graph part, written as the engine's compute shaders are: storage blocks, textures,
	 * images and the uniform block each numbered from 0, so that on a device with one numbering for them all they would
	 * collide if it did not move them apart. The first paints each pixel with where it is, from a storage block of
	 * steps; the second reads that and writes it turned about.
	 */
	private static final String PAINT_SOURCE = """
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
	private static final String TURN_SOURCE = """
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

	private CrossApiCheck() {}

	/** What was found, as lines of text: one per part, saying passed or how it failed. */
	static List<String> run(GfxDevice gfx) {
		List<String> lines = new ArrayList<>();
		if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			lines.add("sharing with Vulkan: not tested (only written for Windows so far)");
			return lines;
		}
		long start = System.nanoTime();
		VulkanDevice vulkan;
		try {
			// (no pipeline cache file: the check's one small shader is not worth keeping)
			vulkan = VulkanDevice.create(null);
		} catch (LinkageError | RuntimeException e) {
			lines.add("sharing with Vulkan: FAILED creating a Vulkan device, " + e.getMessage());
			return lines;
		}
		try {
			lines.add(String.format(Locale.ROOT, "Vulkan device created in %.0f ms, ray tracing switched %s",
				(System.nanoTime() - start) / 1.0e6, vulkan.rayTracing() ? "on" : "off (not offered)"));
			Gl46Sharing.clearErrors();
			lines.add(part("colour image through semaphores", () -> colour(vulkan)));
			lines.add(part("depth image", () -> depth(vulkan)));
			lines.add(part("buffer and run-time shader compile", () -> buffer(vulkan)));
			lines.add(part("hand-over cost", () -> timing(vulkan)));
			lines.add(part("render graph passes on either device", () -> graph(gfx, vulkan)));
			// -Daetheris.devTraceSpike=true measures what ray tracing terrain would cost here (gfx.vk.TraceSpike)
			if (Boolean.getBoolean("aetheris.devTraceSpike"))
				lines.addAll(com.comedymonkey.aetheris.gfx.vk.TraceSpike.run(vulkan, 3840, 2160));
			String error = Gl46Sharing.pendingError();
			if (error != null)
				lines.add("sharing with Vulkan: OpenGL raised error " + error);
		} finally {
			vulkan.close();
		}
		return lines;
	}

	private interface Part {
		/** @return a detail to report on success, or null */
		String run();
	}

	private static String part(String name, Part part) {
		try {
			String detail = part.run();
			return "  " + name + ": passed" + (detail == null ? "" : ", " + detail);
		} catch (LinkageError | RuntimeException e) {
			return "  " + name + ": FAILED, " + e.getMessage();
		}
	}

	private static String colour(VulkanDevice vulkan) {
		VulkanDevice.SharedImage image = vulkan.createSharedImage("cross-API check: colour", SIZE, SIZE, false);
		VulkanDevice.SharedSemaphore toOpenGl = vulkan.createSharedSemaphore("cross-API check: to OpenGL"), toVulkan = vulkan.createSharedSemaphore("cross-API check: to Vulkan");
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), SIZE, SIZE, false);
			Gl46Sharing.Semaphore vulkanDone = Gl46Sharing.importSemaphore(toOpenGl.windowsHandle());
			Gl46Sharing.Semaphore openGlDone = Gl46Sharing.importSemaphore(toVulkan.windowsHandle())) {
			vulkan.fill(image, channel(FROM_VULKAN, 0), channel(FROM_VULKAN, 8), channel(FROM_VULKAN, 16), channel(FROM_VULKAN, 24), null, toOpenGl);
			vulkanDone.waitFor(texture);
			expect("Vulkan wrote", FROM_VULKAN, "OpenGL read", texture.readPixel());

			texture.fill(FROM_OPENGL & 0xFF, FROM_OPENGL >> 8 & 0xFF, FROM_OPENGL >> 16 & 0xFF, FROM_OPENGL >>> 24, 0);
			openGlDone.signal(texture);
			expect("OpenGL wrote", FROM_OPENGL, "Vulkan read", vulkan.readPixel(image, toVulkan));
			return null;
		} finally {
			toOpenGl.close();
			toVulkan.close();
			image.close();
		}
	}

	private static String depth(VulkanDevice vulkan) {
		VulkanDevice.SharedImage image = vulkan.createSharedImage("cross-API check: depth", SIZE, SIZE, true);
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), SIZE, SIZE, true)) {
			// each side waits for the GPU here: the semaphore hand-over is proven by the colour part
			vulkan.fill(image, DEPTH_FROM_VULKAN, 0, 0, 0, null, null);
			expect("Vulkan wrote", Float.floatToIntBits(DEPTH_FROM_VULKAN), "OpenGL read", texture.readPixel());
			texture.fill(0, 0, 0, 0, DEPTH_FROM_OPENGL);
			Gl46Sharing.finish();
			expect("OpenGL wrote", Float.floatToIntBits(DEPTH_FROM_OPENGL), "Vulkan read", vulkan.readPixel(image, null));
			return null;
		} finally {
			image.close();
		}
	}

	private static String buffer(VulkanDevice vulkan) {
		int count = SelfChecks.COMPUTE_VALUES;
		VulkanDevice.SharedBuffer shared = vulkan.createSharedBuffer(
			new BufferDesc("cross-API check: buffer", (long) count * Integer.BYTES, BufferUsage.GPU_ONLY, MemoryCategory.STAGING));
		// the same shader source the OpenGL self-check runs, compiled here for Vulkan
		ByteBuffer spirv = VulkanShaderCompiler.compileCompute("selfcheck/compute", SelfChecks.COMPUTE_SOURCE);
		try (Gl46Sharing.Buffer buffer = Gl46Sharing.importBuffer(shared.memoryHandle(), shared.memoryBytes(), shared.sizeBytes())) {
			vulkan.runCompute(spirv, shared, 1);
			int[] seenByOpenGl = buffer.readInts(count);
			for (int i = 0; i < count; i++)
				expect("Vulkan's shader wrote value " + i + " as", i * 7 + 3, "OpenGL read", seenByOpenGl[i]);

			int[] written = new int[count];
			for (int i = 0; i < count; i++)
				written[i] = i * 5 + 1;
			buffer.writeInts(written);
			Gl46Sharing.finish();
			int[] seenByVulkan = vulkan.readInts(shared, count);
			for (int i = 0; i < count; i++)
				expect("OpenGL wrote value " + i + " as", written[i], "Vulkan read", seenByVulkan[i]);
			return spirv.remaining() + " bytes of SPIR-V";
		} finally {
			MemoryUtil.memFree(spirv);
			shared.close();
		}
	}

	/** The image goes Vulkan, OpenGL, Vulkan, OpenGL... with each side writing it, and neither waiting for the GPU. */
	private static String timing(VulkanDevice vulkan) {
		VulkanDevice.SharedImage image = vulkan.createSharedImage("cross-API check: hand-overs", SIZE, SIZE, false);
		VulkanDevice.SharedSemaphore toOpenGl = vulkan.createSharedSemaphore("cross-API check: to OpenGL"), toVulkan = vulkan.createSharedSemaphore("cross-API check: to Vulkan");
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), SIZE, SIZE, false);
			Gl46Sharing.Semaphore vulkanDone = Gl46Sharing.importSemaphore(toOpenGl.windowsHandle());
			Gl46Sharing.Semaphore openGlDone = Gl46Sharing.importSemaphore(toVulkan.windowsHandle())) {
			Gl46Sharing.finish();
			long start = System.nanoTime();
			for (int i = 0; i < HANDOVERS; i++) {
				vulkan.fill(image, 0, 0, 0, 1, i == 0 ? null : toVulkan, toOpenGl);
				vulkanDone.waitFor(texture);
				texture.fill(i & 0xFF, 0, 0, 255, 0);
				openGlDone.signal(texture);
			}
			long submitted = System.nanoTime();
			// the last write was OpenGL's: if every hand-over held, Vulkan now reads it
			int last = 0xFF000000 | (HANDOVERS - 1 & 0xFF);
			expect("OpenGL wrote last", last, "Vulkan read", vulkan.readPixel(image, toVulkan));
			long finished = System.nanoTime();
			return String.format(Locale.ROOT, "%.3f ms of CPU time per round trip over %d, and the GPU finished them all %.1f ms after the last",
				(submitted - start) / 1.0e6 / HANDOVERS, HANDOVERS, (finished - submitted) / 1.0e6);
		} finally {
			toOpenGl.close();
			toVulkan.close();
			image.close();
		}
	}

	/** What one device needs to run the two passes: made on it, from the same sources and the same bytes as the other's. */
	private static final class Passes implements AutoCloseable {
		final GpuProgram paint, turn;
		final GpuBuffer settings, steps;
		final GpuSampler nearest;

		Passes(ComputeDevice device, String name) {
			List<AutoCloseable> made = new ArrayList<>();
			try {
				made.add(paint = device.createProgram(ProgramDesc.compute("cross-API check: paint on " + name, PAINT_SOURCE)));
				made.add(turn = device.createProgram(ProgramDesc.compute("cross-API check: turn on " + name, TURN_SOURCE)));
				made.add(settings = device.createBuffer(new BufferDesc("cross-API check: settings on " + name, 16, BufferUsage.DYNAMIC, MemoryCategory.STAGING)));
				made.add(steps = device.createBuffer(new BufferDesc("cross-API check: steps on " + name, (long) SIZE * Float.BYTES, BufferUsage.DYNAMIC, MemoryCategory.STAGING)));
				made.add(nearest = device.createSampler(new SamplerDesc("cross-API check: nearest on " + name, false, SamplerDesc.Mips.NONE)));
				ByteBuffer bytes = MemoryUtil.memAlloc(SIZE * Float.BYTES);
				try {
					// (blue is painted as 128 of 255 and turned into 255 - 128)
					bytes.putFloat(0, 0).putFloat(4, 0).putFloat(8, 128 / 255.0f).putFloat(12, 1);
					device.writeBuffer(settings, 0, bytes.slice(0, 16));
					for (int i = 0; i < SIZE; i++)
						bytes.putFloat(i * Float.BYTES, i / 255.0f);
					device.writeBuffer(steps, 0, bytes);
				} finally {
					MemoryUtil.memFree(bytes);
				}
			} catch (RuntimeException | Error e) {
				close(made);
				throw e;
			}
		}

		@Override
		public void close() {
			close(List.of(paint, turn, settings, steps, nearest));
		}

		private static void close(List<? extends AutoCloseable> made) {
			for (AutoCloseable each : made) {
				try {
					each.close();
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}
		}
	}

	/**
	 * A render graph of two compute passes and a read-back, run four times: with each pass on the drawing device and on
	 * the Vulkan device. Every pixel must come out the same each time.
	 */
	private static String graph(GfxDevice gfx, VulkanDevice vulkan) {
		try (SharedDevices link = new SharedDevices(gfx, vulkan); Passes onOpenGl = new Passes(gfx, "OpenGL"); Passes onVulkan = new Passes(vulkan, "Vulkan")) {
			int shared = 0;
			for (RenderGraph.Side paintOn : RenderGraph.Side.values())
				for (RenderGraph.Side turnOn : RenderGraph.Side.values())
					shared += graphOnce(gfx, link, onOpenGl, onVulkan, paintOn, turnOn);
			return "4 placements of 2 passes gave the same picture, over " + shared + " textures on shared memory";
		}
	}

	/** @return how many of the graph's textures were on memory both devices use */
	private static int graphOnce(GfxDevice gfx, SharedDevices link, Passes onOpenGl, Passes onVulkan, RenderGraph.Side paintOn, RenderGraph.Side turnOn) {
		String placement = "with painting on " + name(paintOn) + " and turning on " + name(turnOn);
		RenderGraph.TextureSpec spec = new RenderGraph.TextureSpec(SIZE, SIZE, TextureFormat.RGBA8, MemoryCategory.FRAME);
		RenderGraph graph = new RenderGraph();
		RenderGraph.Resource painted = graph.texture("painted", spec), turned = graph.texture("turned", spec);
		ByteBuffer pixels = MemoryUtil.memAlloc(SIZE * SIZE * 4);
		try {
			graph.pass("paint").on(paintOn).writes(painted).executes(context -> {
				Passes passes = context.device() == gfx ? onOpenGl : onVulkan;
				context.device().dispatchCompute(passes.paint, List.of(new BufferBinding(0, passes.steps)), List.of(),
					List.of(new ImageBinding(0, context.texture(painted), 0)), passes.settings, SIZE / 8, SIZE / 8, 1);
			});
			graph.pass("turn").on(turnOn).reads(painted).writes(turned).executes(context -> {
				Passes passes = context.device() == gfx ? onOpenGl : onVulkan;
				context.device().dispatchCompute(passes.turn, List.of(), List.of(new TextureBinding(0, context.texture(painted), passes.nearest)),
					List.of(new ImageBinding(0, context.texture(turned), 0)), passes.settings, SIZE / 8, SIZE / 8, 1);
			});
			graph.pass("read back").reads(turned).sideEffect().executes(context -> gfx.readTexture(context.texture(turned), 0, pixels));
			CompiledGraph compiled = graph.compile();
			try (CompiledGraph.Textures textures = compiled.allocate(gfx, link)) {
				compiled.execute(textures, Map.of(), new CompiledGraph.PassListener() {
					@Override
					public void beginPass(String name) {}

					@Override
					public void endPass(String name) {}
				});
			}
			for (int y = 0; y < SIZE; y++)
				for (int x = 0; x < SIZE; x++)
					expect("pixel " + x + ", " + y + " " + placement + " should be", 0xFF000000 | 127 << 16 | x << 8 | y, "is", pixels.getInt((y * SIZE + x) * 4));
			return compiled.sharedTextureCount();
		} finally {
			MemoryUtil.memFree(pixels);
		}
	}

	private static String name(RenderGraph.Side side) {
		return side == RenderGraph.Side.DRAWING ? "OpenGL" : "Vulkan";
	}

	private static void expect(String wroteLabel, int wrote, String readLabel, int read) {
		if (wrote != read)
			throw new IllegalStateException(String.format(Locale.ROOT, "%s %08X and %s %08X", wroteLabel, wrote, readLabel, read));
	}

	private static float channel(int colour, int shift) {
		return (colour >>> shift & 0xFF) / 255.0f;
	}
}
