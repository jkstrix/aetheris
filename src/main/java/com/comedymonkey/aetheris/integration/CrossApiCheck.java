package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.core.SelfChecks;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Proves, on this machine and inside the game, that Vulkan and the game's OpenGL context can work on the same memory
 * (docs/architecture/10-phase-plan.md, Vulkan track). The engine's hardware ray tracing depends on every part of it:
 * <ol>
 * <li>a colour image, handed back and forth through semaphores, each API reading what the other wrote;</li>
 * <li>a depth image, the same, since the frame's depth is what the two sides most need to share;</li>
 * <li>a buffer, written by a Vulkan compute shader compiled from GLSL at run time and read by OpenGL, then the other
 * way round;</li>
 * <li>many hand-overs in a row, timed, to learn what sharing costs each frame.</li>
 * </ol>
 * Called on the render thread. It leaves nothing behind.
 */
final class CrossApiCheck {
	private static final int SIZE = 64;
	/** Red, green, blue, alpha as bytes, red lowest: what each side writes for the other to find. */
	private static final int FROM_VULKAN = 0xFF4080C0, FROM_OPENGL = 0xFF20E060;
	private static final float DEPTH_FROM_VULKAN = 0.25f, DEPTH_FROM_OPENGL = 0.75f;
	private static final int HANDOVERS = 200;

	private CrossApiCheck() {}

	/** What was found, as lines of text: one per part, saying passed or how it failed. */
	static List<String> run() {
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
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), SIZE, SIZE, false);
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
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), SIZE, SIZE, true)) {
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
		try (Gl46Sharing.Texture texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), SIZE, SIZE, false);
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

	private static void expect(String wroteLabel, int wrote, String readLabel, int read) {
		if (wrote != read)
			throw new IllegalStateException(String.format(Locale.ROOT, "%s %08X and %s %08X", wroteLabel, wrote, readLabel, read));
	}

	private static float channel(int colour, int shift) {
		return (colour >>> shift & 0xFF) / 255.0f;
	}
}
