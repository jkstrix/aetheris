package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.DlssJitter;
import com.comedymonkey.aetheris.gfx.vk.DlssQuality;
import com.comedymonkey.aetheris.gfx.vk.Ngx;
import com.comedymonkey.aetheris.gfx.vk.RayReconstruction;
import com.comedymonkey.aetheris.gfx.vk.SharedDevices;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The DLSS Ray Reconstruction spike's self-test (work list item 10; docs/analysis/2026-12-03-dlss-ray-reconstruction.md),
 * as {@link DlssCheck} is DLSS's: it proves, inside the game and on this machine, that ray reconstruction starts on a
 * Vulkan device of its own and denoises and brings up images shared with the game's OpenGL context. It runs beside the
 * cross-API checks only with {@code -Daetheris.dlssRayReconstruction=true} ({@link #wanted}), off by default, and only
 * when NVIDIA's nvngx_dlssd.dll is already in the mod's folder for NVIDIA's libraries: it never downloads anything, and
 * no download box offers the file. The switch does nothing else: nothing in the frame reads it, and DLSS, frame
 * generation and presenting are as they are without it.
 * <p>
 * With the file there it loads the libraries, asks NGX whether the card, driver and Windows can run ray reconstruction
 * (before NGX starts) and what Vulkan extensions it needs, makes a device with them, starts NGX, asks again (after), and
 * logs the render size of each mode for a 4K output. Then it denoises: the blocks {@link DlssCheck} draws, each pixel's
 * colour off by up to {@value #NOISE} of 255 in each channel, independently from pixel to pixel and frame to frame (the
 * guide's 3.5 asks for noise without correlation), with the blocks' own colour as the diffuse albedo, no specular albedo,
 * normals facing the camera with roughness 1 in their alpha, a flat depth and no motion, evaluated over
 * {@link #frames} jittered frames. Every output pixel well inside a block must come out within {@value #TOLERANCE} of the
 * block's colour, and the mean error over them be at most a quarter of the noise's reach: half what the noise alone
 * leaves, so that a picture merely brought up, noise and all, does not pass. Its version, video memory and the time of the
 * last evaluation are logged.
 * <p>
 * Called on the render thread. It leaves nothing behind but the unpacked library and NGX's own folder.
 */
final class RayReconstructionCheck {
	/** The switch: the self-test runs only with {@code -Daetheris.dlssRayReconstruction=true}. Read each time the checks run. */
	static final String SWITCH = "aetheris.dlssRayReconstruction";
	private static final int OUTPUT_WIDTH = 512, OUTPUT_HEIGHT = 288;
	/** How far each channel of a colour pixel is put off its block's colour, either way, of 255. */
	static final int NOISE = 24;
	/**
	 * How far an output pixel well inside a block may be from the block's colour, per channel, of 255: wider than DLSS's
	 * check allows ({@link DlssCheck#TOLERANCE}), as some of the noise may be left in a few pixels after so few frames.
	 * Faults this is for (an output not written, guides read wrongly, the picture shuffled) put pixels off by far more.
	 */
	static final int TOLERANCE = 20;
	/** What the output is cleared to first, so that an output never written cannot pass. */
	private static final int UNTOUCHED = 0xFFFF00FF;

	private RayReconstructionCheck() {}

	/** Whether the self-test is asked for. */
	static boolean wanted() {
		return Boolean.getBoolean(SWITCH);
	}

	/** What was found, as lines of text: whether ray reconstruction is available, and if it is, how each part went. */
	static List<String> run(GfxDevice gfx, Path gameDirectory, String modVersion) {
		List<String> lines = new ArrayList<>();
		// (NGX is not to be used from two threads at once: a start of DLSS's made aside is let finish first, as DLSS's check does)
		VulkanDevices.settle();
		Dlss.Libraries libraries;
		Dlss.Extensions extensions;
		try {
			libraries = Dlss.Libraries.load(gameDirectory, modVersion, Set.of(DlssFiles.Nvidia.RAY_RECONSTRUCTION));
			// (also NGX's answer, before it is started, to whether this card, driver and Windows can run it: Dlss.requirementProblem)
			extensions = libraries.extensions(DlssFiles.Nvidia.RAY_RECONSTRUCTION);
		} catch (Dlss.Unavailable e) {
			lines.add("DLSS Ray Reconstruction: not available (" + e.getMessage() + ")");
			return lines;
		}
		long start = System.nanoTime();
		VulkanDevice vulkan;
		try {
			vulkan = VulkanDevice.create(null, extensions.instance(), extensions.device());
		} catch (LinkageError | RuntimeException | OutOfMemoryError e) {
			lines.add("DLSS Ray Reconstruction: not available (a Vulkan device with the extensions it needs could not be made: " + e.getMessage() + ")");
			return lines;
		}
		try {
			Ngx ngx;
			try {
				ngx = Ngx.open(vulkan, libraries);
			} catch (Dlss.Unavailable e) {
				lines.add("DLSS Ray Reconstruction: not available (" + e.getMessage() + ")");
				return lines;
			}
			try {
				RayReconstruction reconstruction;
				try {
					reconstruction = RayReconstruction.on(ngx);
				} catch (Dlss.Unavailable e) {
					lines.add("DLSS Ray Reconstruction: not available (" + e.getMessage() + ")");
					return lines;
				}
				lines.add(String.format(Locale.ROOT, "DLSS Ray Reconstruction %s on %s, started in %.0f ms; NGX asked for instance extensions %s and device extensions %s",
					reconstruction.version(), vulkan.name(), (System.nanoTime() - start) / 1.0e6, extensions.instance(), extensions.device()));
				if (reconstruction.developmentBuild())
					lines.add("  NVIDIA's library is a development build, which draws its overlay and must not be shipped");
				lines.add("  render sizes for 3840x2160: " + renderSizes(reconstruction, 3840, 2160));
				lines.add(part("denoising and bringing up a noisy pattern from OpenGL, through the device link", () -> denoise(gfx, vulkan, reconstruction)));
			} finally {
				ngx.close();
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

	private static String renderSizes(RayReconstruction reconstruction, int width, int height) {
		List<String> said = new ArrayList<>();
		for (DlssQuality quality : DlssQuality.values()) {
			String size;
			try {
				Dlss.RenderSize found = reconstruction.optimalSettings(width, height, quality);
				size = found == null ? "not offered" : found.width() + "x" + found.height();
			} catch (IllegalStateException e) {
				size = "not answered (" + e.getMessage() + ")";
			}
			said.add(quality.name().toLowerCase(Locale.ROOT) + " " + size);
		}
		return String.join(", ", said);
	}

	/**
	 * How many frames are evaluated for a render and output size: two whole cycles of the jitter, each of at least 32
	 * phases (the RR guide's 3.6: "Use of many more jitter positions (at least 32) is also highly recommended").
	 */
	static int frames(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		return 2 * phases(renderWidth, renderHeight, outputWidth, outputHeight);
	}

	static int phases(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		return Math.max(32, DlssJitter.phaseCount(renderWidth, renderHeight, outputWidth, outputHeight));
	}

	private static String denoise(GfxDevice gfx, VulkanDevice vulkan, RayReconstruction reconstruction) {
		Dlss.RenderSize size = reconstruction.optimalSettings(OUTPUT_WIDTH, OUTPUT_HEIGHT, DlssQuality.PERFORMANCE);
		if (size == null)
			throw new IllegalStateException("DLSS Ray Reconstruction offers no performance mode for " + OUTPUT_WIDTH + "x" + OUTPUT_HEIGHT);
		int renderWidth = size.width(), renderHeight = size.height();
		ByteBuffer pixels = MemoryUtil.memAlloc(Math.max(renderWidth * renderHeight * 8, OUTPUT_WIDTH * OUTPUT_HEIGHT * 4));
		try (SharedDevices link = new SharedDevices(gfx, vulkan);
			DeviceLink.SharedTexture colour = shared(link, "colour", renderWidth, renderHeight, TextureFormat.RGBA8);
			DeviceLink.SharedTexture depth = shared(link, "depth", renderWidth, renderHeight, TextureFormat.DEPTH32F);
			DeviceLink.SharedTexture motion = shared(link, "motion", renderWidth, renderHeight, TextureFormat.RG16F);
			DeviceLink.SharedTexture diffuse = shared(link, "diffuse albedo", renderWidth, renderHeight, TextureFormat.RGBA8);
			DeviceLink.SharedTexture specular = shared(link, "specular albedo", renderWidth, renderHeight, TextureFormat.RGBA8);
			DeviceLink.SharedTexture normals = shared(link, "normals and roughness", renderWidth, renderHeight, TextureFormat.RGBA16F);
			DeviceLink.SharedTexture output = shared(link, "output", OUTPUT_WIDTH, OUTPUT_HEIGHT, TextureFormat.RGBA8);
			RayReconstruction.Feature feature = reconstruction.createFeature("DLSS Ray Reconstruction check", renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT,
				DlssQuality.PERFORMANCE, EnumSet.of(Dlss.Flag.MOTION_LOW_RES), true, true)) {
			List<DeviceLink.SharedTexture> all = List.of(colour, depth, motion, diffuse, specular, normals, output);
			int count = renderWidth * renderHeight;
			// once: no motion, no specular albedo, normals towards the camera with roughness 1, a flat depth, an output not written
			pixels.clear();
			for (int i = 0; i < count; i++)
				pixels.putInt(0);
			gfx.writeTexture(motion.onDrawing(), 0, pixels.flip());
			gfx.writeTexture(specular.onDrawing(), 0, pixels.rewind());
			pixels.clear();
			short zero = Float.floatToFloat16(0), one = Float.floatToFloat16(1);
			for (int i = 0; i < count; i++)
				pixels.putShort(zero).putShort(zero).putShort(one).putShort(one);
			gfx.writeTexture(normals.onDrawing(), 0, pixels.flip());
			try (GpuFramebuffer target = gfx.createFramebuffer(new FramebufferDesc("DLSS Ray Reconstruction check: depth", List.of(), depth.onDrawing()))) {
				gfx.clearDepth(target, 0.5f);
			}
			pixels.clear();
			for (int i = 0; i < OUTPUT_WIDTH * OUTPUT_HEIGHT; i++)
				pixels.putInt(UNTOUCHED);
			gfx.writeTexture(output.onDrawing(), 0, pixels.flip());

			// (no specular hit distance is given, so the camera's matrices are not read: each is the identity)
			float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
			int phases = phases(renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT), frames = frames(renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT);
			long recording = 0, began = System.nanoTime();
			for (int frame = 0; frame < frames; frame++) {
				float[] jitter = DlssJitter.offset(frame, phases);
				pixels.clear();
				pattern(pixels, renderWidth, renderHeight, jitter[0], jitter[1], -1);
				gfx.writeTexture(diffuse.onDrawing(), 0, pixels.flip());
				pixels.clear();
				pattern(pixels, renderWidth, renderHeight, jitter[0], jitter[1], frame);
				gfx.writeTexture(colour.onDrawing(), 0, pixels.flip());
				link.toSecond(all);
				long before = System.nanoTime();
				try {
					feature.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()),
						new RayReconstruction.Guides(Dlss.View.of(diffuse.onSecond()), Dlss.View.of(specular.onSecond()), Dlss.View.of(normals.onSecond()), null, null, null),
						identity, identity, jitter[0], jitter[1], 1, 1, 0, frame == 0);
				} finally {
					recording += System.nanoTime() - before;
					link.toDrawing(all);
				}
			}
			pixels.clear();
			gfx.readTexture(output.onDrawing(), 0, pixels);
			double frameMillis = (System.nanoTime() - began) / 1.0e6 / frames;
			String judged = judge(pixels, renderWidth, renderHeight, OUTPUT_WIDTH, OUTPUT_HEIGHT);
			return String.format(Locale.ROOT, "%dx%d to %dx%d over %d jittered frames with noise of up to %d, %s; the last evaluation took %.3f ms on the GPU, "
				+ "recording one %.3f ms of CPU time, a whole frame of the check %.2f ms; ray reconstruction holds %s of video memory", renderWidth, renderHeight, OUTPUT_WIDTH,
				OUTPUT_HEIGHT, frames, NOISE, judged, feature.lastGpuMillis(), recording / 1.0e6 / frames, frameMillis, megabytes(reconstruction.memoryBytes()));
		} finally {
			MemoryUtil.memFree(pixels);
		}
	}

	private static DeviceLink.SharedTexture shared(SharedDevices link, String what, int width, int height, TextureFormat format) {
		return link.createSharedTexture(TextureDesc.of("DLSS Ray Reconstruction check: " + what, width, height, format, MemoryCategory.FRAME));
	}

	/**
	 * The pattern as a frame drawn with this jitter sees it, as {@link DlssCheck#pattern} draws it, RGBA bytes with red
	 * lowest; with each channel put off by {@link #noise} for this frame, or without noise for a frame of -1 (the albedo).
	 */
	static void pattern(ByteBuffer into, int width, int height, float jitterX, float jitterY, int frame) {
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++) {
				int clean = DlssCheck.blockColour(Math.floorDiv((int) Math.floor(x + 0.5 - jitterX), DlssCheck.BLOCK),
					Math.floorDiv((int) Math.floor(y + 0.5 - jitterY), DlssCheck.BLOCK));
				if (frame < 0) {
					into.putInt(clean);
					continue;
				}
				int noisy = 0xFF000000;
				for (int channel = 0; channel < 3; channel++) {
					int value = (clean >>> 8 * channel & 0xFF) + noise(x, y, frame, channel);
					noisy |= Math.max(0, Math.min(255, value)) << 8 * channel;
				}
				into.putInt(noisy);
			}
	}

	/**
	 * How far one channel of one pixel is put off in one frame: -{@value #NOISE} to {@value #NOISE}, evenly, from a hash
	 * of the four (Wellons's lowbias32, nested), so that neighbouring pixels, frames and channels share nothing (the RR
	 * guide's 3.5: "Do use high quality hash functions and white noise").
	 */
	static int noise(int x, int y, int frame, int channel) {
		int hash = lowbias32(x + lowbias32(y + lowbias32(frame * 4 + channel)));
		return (int) Long.remainderUnsigned(Integer.toUnsignedLong(hash), 2 * NOISE + 1) - NOISE;
	}

	private static int lowbias32(int value) {
		value ^= value >>> 16;
		value *= 0x7feb352d;
		value ^= value >>> 15;
		value *= 0x846ca68b;
		value ^= value >>> 16;
		return value;
	}

	/**
	 * Holds the output to the pattern without noise, brought up: every output pixel at least
	 * {@value DlssCheck#EDGE_MARGIN} output pixels inside its block must be the block's colour within {@value #TOLERANCE}
	 * per channel, and the mean of the channels' error over them be at most a quarter of {@value #NOISE}.
	 *
	 * @return a description of how close it came
	 * @throws IllegalStateException naming the first pixel that is not, or saying the noise was left in
	 */
	static String judge(ByteBuffer pixels, int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		double scaleX = (double) renderWidth / outputWidth, scaleY = (double) renderHeight / outputHeight;
		long judged = 0, error = 0;
		int worst = 0;
		for (int y = 0; y < outputHeight; y++) {
			double renderY = (y + 0.5) * scaleY;
			if (edgeDistance(renderY) / scaleY < DlssCheck.EDGE_MARGIN)
				continue;
			for (int x = 0; x < outputWidth; x++) {
				double renderX = (x + 0.5) * scaleX;
				if (edgeDistance(renderX) / scaleX < DlssCheck.EDGE_MARGIN)
					continue;
				int expected = DlssCheck.blockColour((int) Math.floor(renderX / DlssCheck.BLOCK), (int) Math.floor(renderY / DlssCheck.BLOCK));
				int found = pixels.getInt((y * outputWidth + x) * 4);
				int most = 0;
				for (int shift = 0; shift < 24; shift += 8) {
					int off = Math.abs((expected >>> shift & 0xFF) - (found >>> shift & 0xFF));
					most = Math.max(most, off);
					error += off;
				}
				if (most > TOLERANCE)
					throw new IllegalStateException(String.format(Locale.ROOT, "output pixel %d, %d should be %08X and is %08X%s", x, y, expected, found,
						found == UNTOUCHED ? " (ray reconstruction did not write it)" : ""));
				judged++;
				worst = Math.max(worst, most);
			}
		}
		if (judged == 0)
			throw new IllegalStateException("no output pixel was far enough inside a block to judge");
		double mean = (double) error / (3 * judged);
		if (mean > NOISE / 4.0)
			throw new IllegalStateException(String.format(Locale.ROOT, "the noise was left in: a mean error of %.2f over %d pixels inside blocks, where at most %.2f "
				+ "is allowed (the noise alone leaves about %.1f)", mean, judged, NOISE / 4.0, NOISE / 2.0));
		return String.format(Locale.ROOT, "%d pixels inside blocks all within %d of 255 (worst %d, mean %.2f, where the noise alone leaves about %.1f)", judged, TOLERANCE,
			worst, mean, NOISE / 2.0);
	}

	/** How far a position in render pixels is from the nearest block edge, in render pixels. */
	private static double edgeDistance(double position) {
		double within = position - Math.floor(position / DlssCheck.BLOCK) * DlssCheck.BLOCK;
		return Math.min(within, DlssCheck.BLOCK - within);
	}

	private static String megabytes(long bytes) {
		return bytes < 0 ? "an amount NGX did not report" : String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0);
	}
}
