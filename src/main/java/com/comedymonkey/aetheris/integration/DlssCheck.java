package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssJitter;
import com.comedymonkey.aetheris.gfx.vk.DlssQuality;
import com.comedymonkey.aetheris.gfx.vk.SharedDevices;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Proves, inside the game and on this machine, that DLSS runs on the mod's Vulkan device on images shared with the
 * game's OpenGL context (stage N1 of docs/architecture/13-upscaling-and-frame-generation.md). Beside the cross-API
 * checks, and like them run when the engine switches on, but only when NVIDIA's DLSS library is already in the game's
 * folder: it never downloads anything. Without that file it says in one line that DLSS is not available, and does
 * nothing else (in particular, it unpacks nothing).
 * <p>
 * With the file there it loads both libraries, makes a Vulkan device with the extensions NGX asks for, starts NGX, and
 * runs DLSS in performance mode from a small render size to a larger output: textures made through the device link, a
 * pattern of flat-coloured blocks written from OpenGL each frame with that frame's jitter, a flat depth and no motion,
 * evaluated for one full jitter cycle with the work handed to Vulkan and back each frame as the frame will. The output
 * is read back by OpenGL and every pixel well inside a block must be that block's colour within {@value #TOLERANCE}
 * of 255 in each channel. DLSS's version, its video memory and the time each evaluation takes are logged.
 * <p>
 * Called on the render thread. It leaves nothing behind but the unpacked library and NGX's own folder.
 */
final class DlssCheck {
	/** The output size: small enough to be quick, and above DLSS's least output of 64x32 (programming guide, section 5.3). */
	private static final int OUTPUT_WIDTH = 512, OUTPUT_HEIGHT = 288;
	/** Each block of the pattern is this many render pixels across. */
	static final int BLOCK = 16;
	/** Output pixels within this many of a block's edge are not judged: edges are where jitter and reconstruction show. */
	static final int EDGE_MARGIN = 3;
	/**
	 * How far an output pixel well inside a block may be from the block's colour, per channel, of 255. A flat area in
	 * must come out flat: what is allowed for is DLSS's 8-bit working precision on colour that is not high dynamic range
	 * (section 3.1.2) and some reconstruction ringing reaching in from the edges. Faults this check is for (a wrong
	 * layout or format, blocks shuffled as the earlier sharing fault shuffled them, a black or untouched output, the
	 * wrong scale) put pixels off by a hundred or more.
	 */
	static final int TOLERANCE = 16;
	/** What the output is cleared to first, so that an output DLSS never wrote cannot pass. */
	private static final int UNTOUCHED = 0xFFFF00FF;

	private DlssCheck() {}

	/** What was found, as lines of text: whether DLSS is available, and if it is, how each part went. */
	static List<String> run(GfxDevice gfx, Path gameDirectory, String modVersion) {
		List<String> lines = new ArrayList<>();
		// (NGX is not to be used from two threads at once: a start of DLSS's made aside is let finish first, VulkanDevices.aside)
		VulkanDevices.settle();
		Dlss.Libraries libraries;
		Dlss.Extensions extensions;
		try {
			libraries = Dlss.Libraries.load(gameDirectory, modVersion);
			extensions = libraries.extensions();
		} catch (Dlss.Unavailable e) {
			lines.add("DLSS: not available (" + e.getMessage() + ")");
			return lines;
		}
		long start = System.nanoTime();
		VulkanDevice vulkan;
		try {
			vulkan = VulkanDevice.create(null, extensions.instance(), extensions.device());
		} catch (LinkageError | RuntimeException | OutOfMemoryError e) {
			lines.add("DLSS: not available (a Vulkan device with the extensions DLSS needs could not be made: " + e.getMessage() + ")");
			return lines;
		}
		try {
			Dlss dlss;
			try {
				dlss = Dlss.open(vulkan, libraries);
			} catch (Dlss.Unavailable e) {
				lines.add("DLSS: not available (" + e.getMessage() + ")");
				return lines;
			}
			try {
				lines.add(String.format(Locale.ROOT, "DLSS %s on %s, started in %.0f ms; NGX asked for instance extensions %s and device extensions %s",
					dlss.version(), vulkan.name(), (System.nanoTime() - start) / 1.0e6, extensions.instance(), extensions.device()));
				if (dlss.developmentBuild())
					lines.add("  NVIDIA's library is a development build, which draws a watermark and must not be shipped");
				lines.add("  render sizes for 3840x2160: " + renderSizes(dlss, 3840, 2160));
				lines.add(part("upscale of a pattern from OpenGL, through the device link", () -> upscale(gfx, vulkan, dlss)));
			} finally {
				dlss.close();
			}
		} finally {
			vulkan.close();
		}
		return lines;
	}

	private interface Part {
		String run();
	}

	private static String part(String name, Part part) {
		try {
			return "  " + name + ": passed, " + part.run();
		} catch (LinkageError | RuntimeException e) {
			return "  " + name + ": FAILED, " + e.getMessage();
		}
	}

	private static String renderSizes(Dlss dlss, int width, int height) {
		List<String> said = new ArrayList<>();
		for (DlssQuality quality : DlssQuality.values()) {
			Dlss.RenderSize size = dlss.optimalSettings(width, height, quality);
			said.add(quality.name().toLowerCase(Locale.ROOT) + " " + (size == null ? "not offered" : size.width() + "x" + size.height()));
		}
		return String.join(", ", said);
	}

	private static String upscale(GfxDevice gfx, VulkanDevice vulkan, Dlss dlss) {
		Dlss.RenderSize size = dlss.optimalSettings(OUTPUT_WIDTH, OUTPUT_HEIGHT, DlssQuality.PERFORMANCE);
		if (size == null)
			throw new IllegalStateException("DLSS offers no performance mode for " + OUTPUT_WIDTH + "x" + OUTPUT_HEIGHT);
		int renderWidth = size.width(), renderHeight = size.height();
		ByteBuffer pixels = MemoryUtil.memAlloc(Math.max(renderWidth * renderHeight, OUTPUT_WIDTH * OUTPUT_HEIGHT) * 4);
		try (SharedDevices link = new SharedDevices(gfx, vulkan);
			DeviceLink.SharedTexture colour = link.createSharedTexture(TextureDesc.of("DLSS check: colour", renderWidth, renderHeight, TextureFormat.RGBA8, MemoryCategory.FRAME));
			DeviceLink.SharedTexture depth = link.createSharedTexture(TextureDesc.of("DLSS check: depth", renderWidth, renderHeight, TextureFormat.DEPTH32F, MemoryCategory.FRAME));
			DeviceLink.SharedTexture motion = link.createSharedTexture(TextureDesc.of("DLSS check: motion", renderWidth, renderHeight, TextureFormat.RG16F, MemoryCategory.FRAME));
			DeviceLink.SharedTexture output = link.createSharedTexture(TextureDesc.of("DLSS check: output", OUTPUT_WIDTH, OUTPUT_HEIGHT, TextureFormat.RGBA8, MemoryCategory.FRAME));
			Dlss.Feature feature = dlss.createFeature("DLSS check", renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT, DlssQuality.PERFORMANCE,
				EnumSet.of(Dlss.Flag.MOTION_LOW_RES))) {
			List<DeviceLink.SharedTexture> all = List.of(colour, depth, motion, output);
			// once: no motion, a flat depth halfway out, and an output DLSS has not written
			pixels.clear();
			for (int i = 0; i < renderWidth * renderHeight; i++)
				pixels.putInt(0);
			gfx.writeTexture(motion.onDrawing(), 0, pixels.flip());
			try (GpuFramebuffer target = gfx.createFramebuffer(new FramebufferDesc("DLSS check: depth", List.of(), depth.onDrawing()))) {
				gfx.clearDepth(target, 0.5f);
			}
			pixels.clear();
			for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++)
				pixels.putInt(UNTOUCHED);
			gfx.writeTexture(output.onDrawing(), 0, pixels.flip());

			int phases = DlssJitter.phaseCount(renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT);
			long recording = 0, frames = System.nanoTime();
			for (int frame = 0; frame < phases; frame++) {
				float[] jitter = DlssJitter.offset(frame, phases);
				pixels.clear();
				pattern(pixels, renderWidth, renderHeight, jitter[0], jitter[1]);
				gfx.writeTexture(colour.onDrawing(), 0, pixels.flip());
				link.toSecond(all);
				long before = System.nanoTime();
				try {
					feature.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()), null,
						jitter[0], jitter[1], 1, 1, frame == 0);
				} finally {
					recording += System.nanoTime() - before;
					link.toDrawing(all);
				}
			}
			pixels.clear();
			gfx.readTexture(output.onDrawing(), 0, pixels);
			double frameMillis = (System.nanoTime() - frames) / 1.0e6 / phases;
			String judged = judge(pixels, renderWidth, renderHeight);
			return String.format(Locale.ROOT, "%dx%d to %dx%d over %d jittered frames, %s; the last evaluation took %.3f ms on the GPU, recording one %.3f ms of CPU time, "
				+ "a whole frame of the check %.2f ms; DLSS holds %s of video memory", renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT, phases, judged,
				feature.lastGpuMillis(), recording / 1.0e6 / phases, frameMillis, megabytes(dlss.memoryBytes()));
		} finally {
			MemoryUtil.memFree(pixels);
		}
	}

	/**
	 * The pattern as a frame drawn with this jitter sees it: each render pixel takes the colour of the block its jittered
	 * centre falls in, the picture moved by the jitter (right and down for positive offsets), RGBA bytes with red lowest.
	 */
	static void pattern(ByteBuffer into, int width, int height, float jitterX, float jitterY) {
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++)
				into.putInt(blockColour(Math.floorDiv((int) Math.floor(x + 0.5 - jitterX), BLOCK), Math.floorDiv((int) Math.floor(y + 0.5 - jitterY), BLOCK)));
	}

	/** Each block's own colour: neighbours differ in every channel, and no channel is near 0 or 255. */
	static int blockColour(int blockX, int blockY) {
		int red = 32 + 48 * Math.floorMod(blockX, 5), green = 32 + 48 * Math.floorMod(blockY, 5), blue = 64 + 64 * Math.floorMod(blockX + 2 * blockY, 3);
		return 0xFF000000 | blue << 16 | green << 8 | red;
	}

	/**
	 * Holds the output to the pattern scaled up: every output pixel at least {@value #EDGE_MARGIN} output pixels inside
	 * its block must be the block's colour within {@value #TOLERANCE} per channel.
	 *
	 * @return a description of how close it came
	 * @throws IllegalStateException naming the first pixel that is not
	 */
	static String judge(ByteBuffer pixels, int renderWidth, int renderHeight) {
		double scaleX = (double) renderWidth / OUTPUT_WIDTH, scaleY = (double) renderHeight / OUTPUT_HEIGHT;
		long judged = 0, error = 0;
		int worst = 0;
		for (int y = 0; y < OUTPUT_HEIGHT; y++) {
			double renderY = (y + 0.5) * scaleY;
			if (edgeDistance(renderY) / scaleY < EDGE_MARGIN)
				continue;
			for (int x = 0; x < OUTPUT_WIDTH; x++) {
				double renderX = (x + 0.5) * scaleX;
				if (edgeDistance(renderX) / scaleX < EDGE_MARGIN)
					continue;
				int expected = blockColour((int) Math.floor(renderX / BLOCK), (int) Math.floor(renderY / BLOCK));
				int found = pixels.getInt((y * OUTPUT_WIDTH + x) * 4);
				int off = 0;
				for (int shift = 0; shift < 24; shift += 8)
					off = Math.max(off, Math.abs((expected >>> shift & 0xFF) - (found >>> shift & 0xFF)));
				if (off > TOLERANCE)
					throw new IllegalStateException(String.format(Locale.ROOT, "output pixel %d, %d should be %08X and is %08X%s", x, y, expected, found,
						found == UNTOUCHED ? " (DLSS did not write it)" : ""));
				judged++;
				error += off;
				worst = Math.max(worst, off);
			}
		}
		if (judged == 0)
			throw new IllegalStateException("no output pixel was far enough inside a block to judge");
		return String.format(Locale.ROOT, "%d pixels inside blocks all within %d of 255 (worst %d, mean %.2f)", judged, TOLERANCE, worst, (double) error / judged);
	}

	/** How far a position in render pixels is from the nearest block edge, in render pixels. */
	private static double edgeDistance(double position) {
		double within = position - Math.floor(position / BLOCK) * BLOCK;
		return Math.min(within, BLOCK - within);
	}

	private static String megabytes(long bytes) {
		return bytes < 0 ? "an amount NGX did not report" : String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0);
	}
}
