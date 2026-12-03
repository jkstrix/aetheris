package com.comedymonkey.aetheris.integration;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.DlssQuality;
import com.comedymonkey.aetheris.gfx.vk.SharedDevices;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.comedymonkey.aetheris.upscale.Upscaler;

/**
 * DLSS in the frame (stage N2 of docs/architecture/13-upscaling-and-frame-generation.md): the world, drawn at the render
 * size with jitter, is brought up to the window's size by NVIDIA's DLSS in place of the engine's own temporal upscaler.
 * <p>
 * It runs on the Vulkan device it shares with presenting through Vulkan ({@link VulkanDevices}), made with the extensions
 * NGX asks for, tied to the engine's OpenGL device ({@link SharedDevices}). Four pictures are on memory both use: the
 * colour, depth and motion DLSS reads, at the render size, and the colour it writes, at the window's. Each frame OpenGL
 * writes the first three in one pass ({@link Upscaler#dlssPack}), the frame's work is handed to Vulkan, DLSS is run, the
 * work is handed back, and OpenGL copies the fourth into the window's colour.
 * <p>
 * When the shared device is to be made again for another of its users (frame generation switched on needing extensions
 * the device was not made with, which asking them ahead avoids when NVIDIA's library of it was already in its folder),
 * this lets go of everything it made on it at once and takes the new device up again at its next frame: NGX is started
 * again there and DLSS's feature made again, which is a reset of its history.
 * <p>
 * The colour is the frame's as it is after tone mapping, 0 to 1, so DLSS is made without its high-dynamic-range flag
 * (docs/phases/11-upscaling.md says why and what it costs).
 * <p>
 * With the float scene (review SH15; terrain.TerrainRenderer.sceneFloatOn) the colour DLSS reads and the colour it writes
 * are shared in sixteen-bit floats, not eight bits: DLSS is then given the world's finished picture as the float scene
 * holds it, still 0 to 1 and so still without the high-dynamic-range flag, uncut, and what it makes goes into the
 * upscaler's finished picture in floats, for motion blur and the last cut to eight bits (upscale.Upscaler.quantise). The
 * formats are NGX's to be told, picture by picture, so nothing native changes. Frames that do not take the float scene
 * give it the frame's eight bits in those floats, which is the same picture.
 * <p>
 * All on the render thread. Close it before the engine's device: its shared pictures are charged to that device's budget.
 */
final class DlssUpscaling implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/**
	 * Whether DLSS is told which pixels have only the camera's motion (review VK9): the motion pass marks every pixel the
	 * engine did not draw itself (creatures, block entities, particles, other mods' moving parts, and the engine's water and
	 * glass), whose vector is the camera's and is wrong where the thing itself moved, and DLSS is given that mark as its
	 * mask for leaning on this frame's colour (pInBiasCurrentColorMask), which the bridge left empty. Less trailing behind
	 * walking creatures and turning machinery; but at those pixels DLSS keeps less history, so they may shimmer more where
	 * they stand still (signs, chests, item frames) and so may water. One more output of the packing pass and one more
	 * shared picture at the render size, 4 bytes a pixel (8 MB at 2560x1440 drawn whole). On by default: the owner looked
	 * with DLSS on and approved it (2026-12-02); {@code -Daetheris.dlssBiasMask=false} gives DLSS no mask, as before. Read
	 * once.
	 */
	static final boolean BIAS_MASK = Boolean.parseBoolean(System.getProperty("aetheris.dlssBiasMask", "true"));
	/** The format of the colour DLSS reads and writes: sixteen-bit floats with the float scene (review SH15), eight bits otherwise. */
	private static final TextureFormat COLOUR = TerrainRenderer.sceneFloatOn() ? TextureFormat.RGBA16F : TextureFormat.RGBA8;

	private final GfxDevice gfx;
	private final Dlss.Libraries libraries;
	private final VulkanDevice.Extensions extensions;
	/** What lives on the shared device: null while it is let go of, until the next frame takes the device up again. */
	private VulkanDevice vulkan;
	private Dlss dlss;
	private SharedDevices link;
	private DeviceLink.SharedTexture colour, depth, motion, output;
	/** Where the packing pass marks the pixels DLSS is to lean on this frame's colour at (BIAS_MASK); null while that is off. */
	private DeviceLink.SharedTexture bias;
	private List<DeviceLink.SharedTexture> all = List.of();
	private GpuFramebuffer packTarget;
	/** The sizes the shared pictures were made at: the largest render size asked for since, and the window's (VK8). */
	private int madeRenderWidth, madeRenderHeight, madeOutputWidth, madeOutputHeight;
	private Dlss.Feature feature;
	private DlssQuality quality;
	private int renderWidth, renderHeight, outputWidth, outputHeight;
	private boolean fresh;
	private boolean closed;

	private DlssUpscaling(GfxDevice gfx, Dlss.Libraries libraries, VulkanDevice.Extensions extensions) {
		this.gfx = gfx;
		this.libraries = libraries;
		this.extensions = extensions;
	}

	/**
	 * Starts DLSS: loads the mod's own library and NVIDIA's from the game's folder, takes the shared Vulkan device (made
	 * with NGX's extensions if it was not) and ties it to the engine's. Takes seconds the first time (NVIDIA's library
	 * loads its model); nothing is downloaded here.
	 *
	 * @throws Dlss.Unavailable with the reason in a player's words, when either library is missing or refused, the card
	 *                          cannot run it, or the device cannot be made
	 */
	static DlssUpscaling open(GfxDevice gfx, Path gameDirectory, String modVersion) throws Dlss.Unavailable {
		long start = System.nanoTime();
		Dlss.Libraries libraries = Dlss.Libraries.load(gameDirectory, modVersion);
		DlssUpscaling made = new DlssUpscaling(gfx, libraries, VulkanDevices.ngxExtensions(libraries, DlssFiles.Nvidia.SUPER_RESOLUTION));
		made.takeUp();
		LOGGER.info("DLSS {} on {} is in use, started in {} ms", made.dlss.version(), made.vulkan.name(), (System.nanoTime() - start) / 1_000_000);
		return made;
	}

	/**
	 * Takes the shared device and starts NGX on it, with the link to OpenGL.
	 *
	 * @throws Dlss.Unavailable saying why not; nothing is left held
	 */
	private void takeUp() throws Dlss.Unavailable {
		VulkanDevice device;
		try {
			// (with presenting through Vulkan switched on too, the device is made fit for it from the first, so that the
			// presenter starting a moment later does not have it made again)
			VulkanDevice.Extensions wanted = VulkanPresenting.wanted() ? extensions.with(VulkanDevice.Extensions.PRESENTATION) : extensions;
			try {
				device = VulkanDevices.take(VulkanDevices.UPSCALING, wanted, this::letGo);
			} catch (RuntimeException e) {
				if (wanted == extensions)
					throw e;
				// (a device that cannot present must not keep DLSS off: DLSS works without presenting)
				wanted = extensions;
				device = VulkanDevices.take(VulkanDevices.UPSCALING, extensions, this::letGo);
			}
			// (NGX started for frame generation before the library of DLSS was downloaded cannot run DLSS: started again,
			// on a device made anew, which this takes at once)
			if (VulkanDevices.startNgxAgainFor(DlssFiles.Nvidia.SUPER_RESOLUTION))
				device = VulkanDevices.take(VulkanDevices.UPSCALING, wanted, this::letGo);
		} catch (LinkageError | RuntimeException e) {
			throw new Dlss.Unavailable("a Vulkan device with the extensions DLSS needs could not be made: " + e.getMessage());
		}
		Dlss started = null;
		try {
			// (on NGX as it is started on the device for frame generation too: once for each device)
			started = Dlss.on(VulkanDevices.ngx(libraries));
			link = new SharedDevices(gfx, device);
			dlss = started;
			vulkan = device;
		} catch (Dlss.Unavailable | RuntimeException | Error e) {
			if (started != null)
				started.close();
			VulkanDevices.release(VulkanDevices.UPSCALING);
			if (e instanceof Dlss.Unavailable known)
				throw known;
			throw new Dlss.Unavailable("DLSS could not be tied to the game's OpenGL: " + e.getMessage());
		}
	}

	/**
	 * The shared device is to be made again for another of its users: everything made on it goes now (NGX's instance,
	 * which frame generation shares, goes with the device), and the device is taken up again at the next frame. Its place
	 * on the device is kept.
	 */
	private void letGo() {
		if (vulkan == null)
			return;
		try {
			letGoOfEverything();
		} finally {
			link = null;
			dlss = null;
			vulkan = null;
		}
		LOGGER.info("DLSS has let go of the Vulkan device, which is being made again; it starts again on the new one at the next frame");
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
	 * @throws RuntimeException when DLSS or the hand-over fails, or the device cannot be taken up again after it was
	 *                          made again; the caller stops using DLSS
	 */
	/**
	 * For the whole frame's ledger (diag.WholeFrame): the frame each of the last few evaluations was made in, 0 for none to
	 * read, with the evaluation's number and the feature that made them.
	 */
	private final long[] evaluatedFrame = new long[Dlss.TIMED_EVALUATIONS];
	private final int[] evaluation = new int[Dlss.TIMED_EVALUATIONS];
	private Object evaluatedBy;

	/**
	 * Gives the ledger the GPU time of each evaluation that has run since it was last asked, as the frame it was made in;
	 * one whose timestamps the next evaluation will take the place of, still not run, is given up. Never waits.
	 */
	private void readTimes() {
		for (int at = 0; at < evaluatedFrame.length; at++) {
			if (evaluatedFrame[at] == 0)
				continue;
			if (feature != evaluatedBy) {
				evaluatedFrame[at] = 0;
				continue;
			}
			double millis = feature.gpuMillis(evaluation[at]);
			if (!Double.isNaN(millis))
				WholeFrame.vulkan(evaluatedFrame[at], WholeFrame.VK_DLSS, (long) (millis * 1.0e6));
			if (!Double.isNaN(millis) || feature.lastEvaluation() + 1 - evaluation[at] >= Dlss.TIMED_EVALUATIONS)
				evaluatedFrame[at] = 0;
		}
	}

	void frame(Upscaler upscaler, Upscaler.Frame frame) {
		frame(upscaler, frame, null);
	}

	/**
	 * One frame, as {@link #frame(Upscaler, Upscaler.Frame)}, from the float scene where it is given one (review SH15): DLSS
	 * reads it in place of the frame's colour, and what it makes goes into the upscaler's finished picture in floats, not
	 * the window's colour.
	 *
	 * @param scene the world's finished picture in floats at the render size (terrain.TerrainRenderer.finishedScene), or
	 *              null for the frame's colour
	 * @return the finished picture in floats; null when DLSS read the frame's colour and wrote the window's
	 */
	GpuTexture frame(Upscaler upscaler, Upscaler.Frame frame, GpuTexture scene) {
		if (vulkan == null) {
			try {
				takeUp();
			} catch (Dlss.Unavailable e) {
				throw new IllegalStateException("DLSS could not start again on the Vulkan device as it was made again: " + e.getMessage(), e);
			}
		}
		ensureSizes(frame.renderWidth(), frame.renderHeight(), frame.outputWidth(), frame.outputHeight());
		readTimes();
		upscaler.dlssPack(frame, packTarget, scene);
		WholeFrame.enter(WholeFrame.HAND_DLSS_OUT);
		link.toSecond(all);
		WholeFrame.leave(WholeFrame.HAND_DLSS_OUT);
		try {
			feature.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()), null,
				bias != null ? Dlss.View.of(bias.onSecond()) : null,
				// (the jitter as the engine has it, both signs as they are: tried on the card with each sign turned about, this
				// alone gave a picture that stands still, 0.1% of pixels changing from frame to frame against 12 to 26%)
				frame.jitterPixelX(), frame.jitterPixelY(), 1, 1, frame.reset() || fresh);
			if (WholeFrame.on()) {
				int at = feature.lastEvaluation() % Dlss.TIMED_EVALUATIONS;
				evaluatedFrame[at] = WholeFrame.frame();
				evaluation[at] = feature.lastEvaluation();
				evaluatedBy = feature;
			}
		} finally {
			WholeFrame.enter(WholeFrame.HAND_DLSS_BACK);
			link.toDrawing(all);
			WholeFrame.leave(WholeFrame.HAND_DLSS_BACK);
		}
		fresh = false;
		return upscaler.dlssOutput(output.onDrawing(), frame.outputHandle(), scene != null);
	}

	/** The shared pictures and DLSS's feature, made again when either size changes. */
	private void ensureSizes(int renderWidth, int renderHeight, int outputWidth, int outputHeight) {
		if (feature != null && renderWidth == this.renderWidth && renderHeight == this.renderHeight && outputWidth == this.outputWidth && outputHeight == this.outputHeight)
			return;
		// The pictures shared with Vulkan are made again only when the window's size changes or the world is drawn larger
		// than they are; a smaller render size is written into their corner and DLSS told its size (the render subrect).
		// NVIDIA's OpenGL keeps about the whole of each texture made on shared memory after it is deleted, so every set
		// made again at a change of render scale was memory lost for the session (review VK8). The feature itself is
		// Vulkan's alone and is made again at any change.
		// (the inputs and the output are kept apart: a change of window size makes only the output again, which DLSS writes
		// whole, with no subrect of its own)
		boolean inputsFit = colour != null && renderWidth <= madeRenderWidth && renderHeight <= madeRenderHeight;
		boolean outputFits = output != null && outputWidth == madeOutputWidth && outputHeight == madeOutputHeight;
		if (feature != null) {
			Dlss.Feature closing = feature;
			feature = null;
			quietly("the DLSS feature", closing::close);
		}
		if (!inputsFit) {
			int keepWidth = madeRenderWidth, keepHeight = madeRenderHeight;
			closeInputs();
			madeRenderWidth = Math.max(renderWidth, keepWidth);
			madeRenderHeight = Math.max(renderHeight, keepHeight);
			colour = link.createSharedTexture(TextureDesc.of("DLSS: colour in", madeRenderWidth, madeRenderHeight, COLOUR, MemoryCategory.FRAME));
			depth = link.createSharedTexture(TextureDesc.of("DLSS: depth", madeRenderWidth, madeRenderHeight, TextureFormat.R32F, MemoryCategory.FRAME));
			motion = link.createSharedTexture(TextureDesc.of("DLSS: motion", madeRenderWidth, madeRenderHeight, TextureFormat.RG16F, MemoryCategory.FRAME));
			// (and the mask of pixels to lean on this frame's colour at, review VK9: the packing pass's fourth output)
			bias = BIAS_MASK ? link.createSharedTexture(TextureDesc.of("DLSS: lean on this frame", madeRenderWidth, madeRenderHeight, TextureFormat.R32F, MemoryCategory.FRAME))
				: null;
			packTarget = gfx.createFramebuffer(new FramebufferDesc("DLSS: what it is given", bias != null
				? List.of(colour.onDrawing(), depth.onDrawing(), motion.onDrawing(), bias.onDrawing()) : List.of(colour.onDrawing(), depth.onDrawing(), motion.onDrawing()), null));
		}
		if (!outputFits) {
			if (output != null) {
				DeviceLink.SharedTexture closing = output;
				output = null;
				quietly("DLSS's output", closing::close);
			}
			madeOutputWidth = outputWidth;
			madeOutputHeight = outputHeight;
			output = link.createSharedTexture(TextureDesc.of("DLSS: colour out", outputWidth, outputHeight, COLOUR, MemoryCategory.FRAME));
		}
		all = bias != null ? List.of(colour, depth, motion, bias, output) : List.of(colour, depth, motion, output);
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
			// (the GPU may still be at the last frame's upscale; the feature's own release waits too, and does not throw)
			Dlss.Feature closing = feature;
			feature = null;
			quietly("the DLSS feature", closing::close);
		}
		closeInputs();
		if (output != null) {
			DeviceLink.SharedTexture closing = output;
			output = null;
			quietly("DLSS's output", closing::close);
		}
		all = List.of();
	}

	/** The three pictures DLSS is given, and the framebuffer that writes them. */
	private void closeInputs() {
		if (packTarget != null) {
			GpuFramebuffer closing = packTarget;
			packTarget = null;
			quietly("the packed input", closing::close);
		}
		for (DeviceLink.SharedTexture each : new DeviceLink.SharedTexture[] {colour, depth, motion, bias})
			if (each != null)
				quietly("a shared picture", each::close);
		colour = depth = motion = bias = null;
	}

	/**
	 * Everything DLSS holds on the device, each step tried whatever the one before did: once something has gone wrong on
	 * the device, a throw from one step must not leave the OpenGL textures, the link or NGX's feature behind.
	 */
	private void letGoOfEverything() {
		releaseSized();
		quietly("the link between the devices", link::close);
		quietly("DLSS", dlss::close);
	}

	private static void quietly(String what, Runnable letGo) {
		try {
			letGo.run();
		} catch (RuntimeException e) {
			LOGGER.warn("Letting go of {} for DLSS failed: {}", what, e.toString());
		}
	}

	/** What it is doing, for the report: the sizes, the mode and how long the last upscale took on the GPU. */
	String describe() {
		if (dlss == null)
			return "DLSS, starting again on the Vulkan device as it was made again";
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
			if (vulkan != null)
				letGoOfEverything();
		} finally {
			vulkan = null;
			link = null;
			dlss = null;
			// (the last user of the shared device closes it)
			VulkanDevices.release(VulkanDevices.UPSCALING);
		}
	}
}
