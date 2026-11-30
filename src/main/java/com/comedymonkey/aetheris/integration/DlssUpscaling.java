package com.comedymonkey.aetheris.integration;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssQuality;
import com.comedymonkey.aetheris.gfx.vk.SharedDevices;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.upscale.Upscaler;

/**
 * DLSS in the frame (stage N2 of docs/architecture/13-upscaling-and-frame-generation.md): the world, drawn at the render
 * size with jitter, is brought up to the window's size by NVIDIA's DLSS in place of the engine's own temporal upscaler.
 * <p>
 * It runs on a Vulkan device of its own, made with the extensions NGX asks for, tied to the engine's OpenGL device
 * ({@link SharedDevices}). Four pictures are on memory both use: the colour, depth and motion DLSS reads, at the render
 * size, and the colour it writes, at the window's. Each frame OpenGL writes the first three in one pass
 * ({@link Upscaler#dlssPack}), the frame's work is handed to Vulkan, DLSS is run, the work is handed back, and OpenGL
 * copies the fourth into the window's colour.
 * <p>
 * The colour is the frame's as it is after tone mapping, 0 to 1, so DLSS is made without its high-dynamic-range flag
 * (docs/phases/11-upscaling.md says why and what it costs).
 * <p>
 * All on the render thread. Close it before the engine's device: its shared pictures are charged to that device's budget.
 */
final class DlssUpscaling implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final Dlss dlss;
	private final SharedDevices link;
	private DeviceLink.SharedTexture colour, depth, motion, output;
	private List<DeviceLink.SharedTexture> all = List.of();
	private GpuFramebuffer packTarget;
	private Dlss.Feature feature;
	private DlssQuality quality;
	private int renderWidth, renderHeight, outputWidth, outputHeight;
	private boolean fresh;
	private boolean closed;

	private DlssUpscaling(GfxDevice gfx, VulkanDevice vulkan, Dlss dlss, SharedDevices link) {
		this.gfx = gfx;
		this.vulkan = vulkan;
		this.dlss = dlss;
		this.link = link;
	}

	/**
	 * Starts DLSS: loads the mod's own library and NVIDIA's from the game's folder, makes the Vulkan device and ties it to
	 * the engine's. Takes seconds the first time (NVIDIA's library loads its model); nothing is downloaded here.
	 *
	 * @throws Dlss.Unavailable with the reason in a player's words, when either library is missing or refused, the card
	 *                          cannot run it, or the device cannot be made
	 */
	static DlssUpscaling open(GfxDevice gfx, Path gameDirectory, String modVersion) throws Dlss.Unavailable {
		long start = System.nanoTime();
		Dlss.Libraries libraries = Dlss.Libraries.load(gameDirectory, modVersion);
		Dlss.Extensions extensions = libraries.extensions();
		VulkanDevice vulkan;
		try {
			vulkan = VulkanDevice.create(null, extensions.instance(), extensions.device());
		} catch (LinkageError | RuntimeException e) {
			throw new Dlss.Unavailable("a Vulkan device with the extensions DLSS needs could not be made: " + e.getMessage());
		}
		Dlss dlss = null;
		try {
			dlss = Dlss.open(vulkan, libraries);
			SharedDevices link = new SharedDevices(gfx, vulkan);
			LOGGER.info("DLSS {} on {} is in use, started in {} ms", dlss.version(), vulkan.name(), (System.nanoTime() - start) / 1_000_000);
			return new DlssUpscaling(gfx, vulkan, dlss, link);
		} catch (Dlss.Unavailable | RuntimeException | Error e) {
			if (dlss != null)
				dlss.close();
			vulkan.close();
			if (e instanceof Dlss.Unavailable known)
				throw known;
			throw new Dlss.Unavailable("DLSS could not be tied to the game's OpenGL: " + e.getMessage());
		}
	}

	/** The DLSS mode whose render size is nearest this one: the modes are named by how much smaller the world is drawn. */
	static DlssQuality qualityFor(int renderWidth, int outputWidth) {
		double ratio = (double) outputWidth / renderWidth;
		DlssQuality nearest = DlssQuality.DLAA;
		for (DlssQuality each : new DlssQuality[] {DlssQuality.DLAA, DlssQuality.QUALITY, DlssQuality.BALANCED, DlssQuality.PERFORMANCE})
			if (Math.abs(each.ratio() - ratio) < Math.abs(nearest.ratio() - ratio))
				nearest = each;
		return nearest;
	}

	/**
	 * One frame: the world brought up to the window's size by DLSS and put into the window's colour.
	 *
	 * @param frame as the engine's own temporal upscaler is given it; its jitter is in pixels of the render size
	 * @throws RuntimeException when DLSS or the hand-over fails; the caller stops using DLSS
	 */
	void frame(Upscaler upscaler, Upscaler.Frame frame) {
		ensureSizes(frame.renderWidth(), frame.renderHeight(), frame.outputWidth(), frame.outputHeight());
		upscaler.dlssPack(frame, packTarget);
		link.toSecond(all);
		try {
			feature.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()), null,
				// (the jitter as the engine has it, both signs as they are: tried on the card with each sign turned about, this
				// alone gave a picture that stands still, 0.1% of pixels changing from frame to frame against 12 to 26%)
				frame.jitterPixelX(), frame.jitterPixelY(), 1, 1, frame.reset() || fresh);
		} finally {
			link.toDrawing(all);
		}
		fresh = false;
		upscaler.dlssOutput(output.onDrawing(), frame.outputHandle());
	}

	/** The shared pictures and DLSS's feature, made again when either size changes. */
	private void ensureSizes(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		if (feature != null && renderWidth == this.renderWidth && renderHeight == this.renderHeight && outputWidth == this.outputWidth && outputHeight == this.outputHeight)
			return;
		releaseSized();
		colour = link.createSharedTexture(TextureDesc.of("DLSS: colour in", renderWidth, renderHeight, TextureFormat.RGBA8, MemoryCategory.FRAME));
		depth = link.createSharedTexture(TextureDesc.of("DLSS: depth", renderWidth, renderHeight, TextureFormat.R32F, MemoryCategory.FRAME));
		motion = link.createSharedTexture(TextureDesc.of("DLSS: motion", renderWidth, renderHeight, TextureFormat.RG16F, MemoryCategory.FRAME));
		output = link.createSharedTexture(TextureDesc.of("DLSS: colour out", outputWidth, outputHeight, TextureFormat.RGBA8, MemoryCategory.FRAME));
		all = List.of(colour, depth, motion, output);
		packTarget = gfx.createFramebuffer(new FramebufferDesc("DLSS: what it is given", List.of(colour.onDrawing(), depth.onDrawing(), motion.onDrawing()), null));
		quality = qualityFor(renderWidth, outputWidth);
		feature = dlss.createFeature("DLSS in the frame", renderWidth, renderHeight, outputWidth, outputHeight, quality, EnumSet.of(Dlss.Flag.MOTION_LOW_RES));
		this.renderWidth = renderWidth;
		this.renderHeight = renderHeight;
		this.outputWidth = outputWidth;
		this.outputHeight = outputHeight;
		fresh = true;
		LOGGER.info("DLSS: {}x{} to {}x{}, {} mode", renderWidth, renderHeight, outputWidth, outputHeight, quality.name().toLowerCase(java.util.Locale.ROOT));
	}

	private void releaseSized() {
		if (feature != null) {
			// (the GPU may still be at the last frame's upscale)
			vulkan.waitIdle();
			feature.close();
			feature = null;
		}
		if (packTarget != null) {
			packTarget.close();
			packTarget = null;
		}
		for (DeviceLink.SharedTexture each : all)
			each.close();
		all = List.of();
		colour = depth = motion = output = null;
	}

	/** What it is doing, for the report: the sizes, the mode and how long the last upscale took on the GPU. */
	String describe() {
		if (feature == null)
			return "DLSS " + dlss.version() + ", not yet run";
		return String.format(java.util.Locale.ROOT, "DLSS %s, %s mode, %.3f ms GPU", dlss.version(), quality.name().toLowerCase(java.util.Locale.ROOT), feature.lastGpuMillis());
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		try {
			releaseSized();
			link.close();
			dlss.close();
		} finally {
			vulkan.close();
		}
	}
}
