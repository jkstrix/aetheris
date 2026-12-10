package com.comedymonkey.aetheris.integration;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.dlss.Dlss;
import com.comedymonkey.aetheris.dlss.DlssFiles;
import com.comedymonkey.aetheris.dlss.DlssQuality;
import com.comedymonkey.aetheris.dlss.RayReconstruction;
import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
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
 * <p>
 * With DLSS Ray Reconstruction (the setting, AetherisConfig.RAY_RECONSTRUCTION, while rays are traced) the same pictures
 * go to ray reconstruction in DLSS's place, with three more it reads beside them: the surfaces' diffuse and specular
 * albedo and their normals with roughness, written from the G-buffer by a second OpenGL pass
 * ({@link Upscaler#reconstructionGuides}). It denoises the traced light and brings the picture up in one; DLSS's own
 * feature is let go of while it runs, and made again when it stops. NVIDIA's library of it (nvngx_dlssd.dll) is checked
 * as DLSS's is, and NGX started again when the library came after it. When ray reconstruction cannot run, or fails, the
 * reason is logged once and DLSS goes on alone until the setting is switched off and on.
 * <p>
 * All on the render thread, but for its start, which may be made on a thread of its own ({@link #startAside}: review VK7)
 * and is then tied to OpenGL on the render thread ({@link #link}). Close it before the engine's device: its shared
 * pictures are charged to that device's budget.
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

	/** The engine's device it is tied to: given when it is tied to OpenGL (link), on the render thread. */
	private GfxDevice gfx;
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
	/** Ray reconstruction on NGX, once it has been asked for and could start; its feature; and why it may not, once it was refused. */
	private RayReconstruction reconstruction;
	private RayReconstruction.Feature reconstructing;
	private String reconstructionRefused;
	/** Whether ray reconstruction ran in the last frame (terrain.RawRays). */
	private boolean reconstructed;
	/** What ray reconstruction is told of the surfaces, at the render size, and the framebuffer that writes them; made with its first frame. */
	private DeviceLink.SharedTexture diffuse, specular, normals, hitDistance;
	private GpuFramebuffer guidesTarget;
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
		DlssUpscaling made = started(gameDirectory, modVersion, start);
		made.gfx = gfx;
		made.linkUp();
		made.logStarted(start, "");
		return made;
	}

	/**
	 * Starts DLSS as {@link #open} does, but for its tie to OpenGL, which {@link #link} then makes on the render thread: the
	 * libraries loaded, NGX asked what it needs of Vulkan, the shared device taken (made, when none is) and NGX started on
	 * it, which is the seconds of the start (review VK7: NGX's start took about 1.7 s of the 1.8 s on an RTX 5090, the
	 * first feature about 0.1 s). Made on a thread of its own by VulkanDevices.aside, while nothing else may touch the
	 * share or NGX (VulkanDevices.mayStartAside); nothing in it reads or writes OpenGL or the game.
	 *
	 * @throws Dlss.Unavailable as {@link #open}; nothing is left held
	 */
	static DlssUpscaling startAside(Path gameDirectory, String modVersion) throws Dlss.Unavailable {
		long start = System.nanoTime();
		DlssUpscaling made = started(gameDirectory, modVersion, start);
		made.startedAside = start;
		return made;
	}

	/** When the start made aside began, for its line in the log once it is tied to OpenGL; 0 for a start made here. */
	private long startedAside;
	/** How long each part of the start took, in milliseconds, for the log: the libraries, NGX's asking, the device, NGX. */
	private long librariesMillis, askedMillis, deviceMillis, ngxMillis;

	private static DlssUpscaling started(Path gameDirectory, String modVersion, long start) throws Dlss.Unavailable {
		Dlss.Libraries libraries = Dlss.Libraries.load(gameDirectory, modVersion);
		long loaded = System.nanoTime();
		VulkanDevice.Extensions extensions = VulkanDevices.ngxExtensions(libraries, DlssFiles.Nvidia.SUPER_RESOLUTION);
		DlssUpscaling made = new DlssUpscaling(null, libraries, extensions);
		made.librariesMillis = (loaded - start) / 1_000_000;
		made.askedMillis = (System.nanoTime() - loaded) / 1_000_000;
		made.takeVulkan();
		return made;
	}

	/**
	 * Ties DLSS started aside ({@link #startAside}) to the engine's OpenGL device, on the render thread; when the shared
	 * device was made again between, it is taken up again here as at a frame.
	 *
	 * @throws Dlss.Unavailable saying why not; nothing is left held
	 */
	void link(GfxDevice gfx) throws Dlss.Unavailable {
		this.gfx = gfx;
		if (vulkan == null)
			takeUp();
		else
			linkUp();
		logStarted(startedAside, ", started aside");
	}

	private void logStarted(long start, String how) {
		LOGGER.info("DLSS {} on {} is in use, started in {} ms{} (libraries {} ms, asking NGX {} ms, the Vulkan device {} ms, NGX {} ms)", dlss.version(), vulkan.name(),
			(System.nanoTime() - start) / 1_000_000, how, librariesMillis, askedMillis, deviceMillis, ngxMillis);
	}

	/**
	 * Takes the shared device and starts NGX on it, with the link to OpenGL.
	 *
	 * @throws Dlss.Unavailable saying why not; nothing is left held
	 */
	private void takeUp() throws Dlss.Unavailable {
		takeVulkan();
		linkUp();
	}

	/**
	 * Takes the shared device and starts NGX on it: everything of the start but the link to OpenGL, so that it may be made
	 * away from the render thread ({@link #startAside}).
	 *
	 * @throws Dlss.Unavailable saying why not; nothing is left held
	 */
	private void takeVulkan() throws Dlss.Unavailable {
		long start = System.nanoTime();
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
		long taken = System.nanoTime();
		deviceMillis = (taken - start) / 1_000_000;
		try {
			// (on NGX as it is started on the device for frame generation too: once for each device)
			dlss = Dlss.on(VulkanDevices.ngx(libraries));
			vulkan = device;
		} catch (Dlss.Unavailable | RuntimeException | Error e) {
			VulkanDevices.release(VulkanDevices.UPSCALING);
			if (e instanceof Dlss.Unavailable known)
				throw known;
			throw new Dlss.Unavailable("DLSS could not start on the Vulkan device: " + e.getMessage());
		}
		ngxMillis = (System.nanoTime() - taken) / 1_000_000;
	}

	/**
	 * Ties DLSS, started on the shared device, to the engine's OpenGL device (gfx), on the render thread.
	 *
	 * @throws Dlss.Unavailable saying why not; nothing is left held
	 */
	private void linkUp() throws Dlss.Unavailable {
		try {
			link = new SharedDevices(gfx, vulkan);
		} catch (RuntimeException | Error e) {
			Dlss started = dlss;
			dlss = null;
			vulkan = null;
			started.close();
			VulkanDevices.release(VulkanDevices.UPSCALING);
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
			reconstruction = null;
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
			if (feature == null || feature != evaluatedBy) {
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
		return frame(upscaler, frame, scene, null);
	}

	/**
	 * One frame, as {@link #frame(Upscaler, Upscaler.Frame, GpuTexture)}, by DLSS Ray Reconstruction in DLSS's place where
	 * it is given the surfaces and can run.
	 *
	 * @param surfaces the G-buffer's layers ray reconstruction's guides are made from (terrain.TerrainRenderer
	 *                 .reconstructionSurfaces), or null for DLSS
	 */
	GpuTexture frame(Upscaler upscaler, Upscaler.Frame frame, GpuTexture scene, Upscaler.Surfaces surfaces) {
		return frame(upscaler, frame, scene, surfaces, true);
	}

	/**
	 * As {@link #frame(Upscaler, Upscaler.Frame, GpuTexture, Upscaler.Surfaces)}, saying whether the finished picture is to
	 * be one that may be drawn into.
	 *
	 * @param own whether the finished picture returned will be drawn into (the finishing of the light ray reconstruction
	 *            made does): where it will not, what DLSS made is returned itself, with no copy of it made
	 *            (Upscaler.dlssOutput), and is not to be drawn into
	 */
	GpuTexture frame(Upscaler upscaler, Upscaler.Frame frame, GpuTexture scene, Upscaler.Surfaces surfaces, boolean own) {
		reconstructed = false;
		if (surfaces == null)
			reconstructionRefused = null;
		else if (reconstructionRefused == null && reconstruction == null)
			startReconstruction();
		boolean reconstruct = surfaces != null && reconstruction != null;
		if (vulkan == null) {
			try {
				takeUp();
			} catch (Dlss.Unavailable e) {
				throw new IllegalStateException("DLSS could not start again on the Vulkan device as it was made again: " + e.getMessage(), e);
			}
		}
		if (reconstruct && reconstruction == null) {
			// (the device was made again since: ray reconstruction is asked for again on the new one)
			startReconstruction();
			reconstruct = reconstruction != null;
		}
		ensureSizes(frame.renderWidth(), frame.renderHeight(), frame.outputWidth(), frame.outputHeight(), reconstruct);
		readTimes();
		upscaler.dlssPack(frame, packTarget, scene);
		if (reconstruct)
			upscaler.reconstructionGuides(frame, guidesTarget, scene, surfaces);
		List<DeviceLink.SharedTexture> handed = reconstruct ? withGuides() : all;
		WholeFrame.enter(WholeFrame.HAND_DLSS_OUT);
		link.toSecond(handed);
		WholeFrame.leave(WholeFrame.HAND_DLSS_OUT);
		try {
			if (reconstruct) {
				try {
					reconstructing.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()),
						new RayReconstruction.Guides(Dlss.View.of(diffuse.onSecond()), Dlss.View.of(specular.onSecond()), Dlss.View.of(normals.onSecond()), null,
							Dlss.View.of(hitDistance.onSecond()), null),
						surfaces.worldToView(), surfaces.viewToClip(), frame.jitterPixelX(), frame.jitterPixelY(), 1, 1, 0, frame.reset() || fresh);
					reconstructed = true;
				} catch (RuntimeException e) {
					// (refused: DLSS takes over from the next frame, and this frame's picture is left as it was)
					refuseReconstruction("it failed while running: " + e.getMessage());
				}
			} else
				feature.evaluate(Dlss.View.of(colour.onSecond()), Dlss.View.of(depth.onSecond()), Dlss.View.of(motion.onSecond()), Dlss.View.of(output.onSecond()), null,
				bias != null ? Dlss.View.of(bias.onSecond()) : null,
				// (the jitter as the engine has it, both signs as they are: tried on the card with each sign turned about, this
				// alone gave a picture that stands still, 0.1% of pixels changing from frame to frame against 12 to 26%)
				frame.jitterPixelX(), frame.jitterPixelY(), 1, 1, frame.reset() || fresh);
			// (ray reconstruction's evaluations are not timed for the ledger: its feature keeps only its last time)
			if (WholeFrame.on() && !reconstruct) {
				int at = feature.lastEvaluation() % Dlss.TIMED_EVALUATIONS;
				evaluatedFrame[at] = WholeFrame.frame();
				evaluation[at] = feature.lastEvaluation();
				evaluatedBy = feature;
			}
		} finally {
			WholeFrame.enter(WholeFrame.HAND_DLSS_BACK);
			link.toDrawing(handed);
			WholeFrame.leave(WholeFrame.HAND_DLSS_BACK);
		}
		fresh = false;
		return upscaler.dlssOutput(output.onDrawing(), frame.outputHandle(), scene != null, own);
	}

	/** The shared pictures and DLSS's feature, made again when either size changes. */
	private void ensureSizes(int renderWidth, int renderHeight, int outputWidth, int outputHeight, boolean reconstruct) {
		// (the feature wanted is made already, at these sizes: DLSS's, or ray reconstruction's in its place)
		boolean made = reconstruct ? reconstructing != null : feature != null;
		if (made && renderWidth == this.renderWidth && renderHeight == this.renderHeight && outputWidth == this.outputWidth && outputHeight == this.outputHeight)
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
		closeFeatures();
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
		if (reconstruct) {
			ensureGuides();
			// (roughness in the normals' alpha; the depth the depth buffer's, 0 to 1, as DLSS is given it)
			// (with the float scene holding light, it is given light, above 1 where it is, before bloom's glow and the fit: its
			// HDR flag, RR guide 3.1; terrain.TerrainRenderer.keepsLight)
			reconstructing = reconstruction.createFeature("DLSS Ray Reconstruction in the frame", renderWidth, renderHeight, outputWidth, outputHeight, quality,
				TerrainRenderer.sceneLightOn() ? EnumSet.of(Dlss.Flag.MOTION_LOW_RES, Dlss.Flag.HDR) : EnumSet.of(Dlss.Flag.MOTION_LOW_RES), true, true);
		} else
			feature = dlss.createFeature("DLSS in the frame", renderWidth, renderHeight, outputWidth, outputHeight, quality, EnumSet.of(Dlss.Flag.MOTION_LOW_RES));
		this.renderWidth = renderWidth;
		this.renderHeight = renderHeight;
		this.outputWidth = outputWidth;
		this.outputHeight = outputHeight;
		fresh = true;
		LOGGER.info("{}: {}x{} to {}x{}, {} mode", reconstruct ? "DLSS Ray Reconstruction" : "DLSS", renderWidth, renderHeight, outputWidth, outputHeight,
			quality.name().toLowerCase(java.util.Locale.ROOT));
	}

	/** DLSS's feature and ray reconstruction's, whichever is made. */
	private void closeFeatures() {
		if (feature != null) {
			Dlss.Feature closing = feature;
			feature = null;
			quietly("the DLSS feature", closing::close);
		}
		if (reconstructing != null) {
			RayReconstruction.Feature closing = reconstructing;
			reconstructing = null;
			quietly("the ray reconstruction feature", closing::close);
		}
	}

	/** The pictures ray reconstruction is told of the surfaces in, at the size the inputs were made at, and their framebuffer. */
	private void ensureGuides() {
		if (diffuse != null && diffuse.onDrawing().width() == madeRenderWidth && diffuse.onDrawing().height() == madeRenderHeight)
			return;
		closeGuides();
		diffuse = link.createSharedTexture(TextureDesc.of("DLSS Ray Reconstruction: diffuse albedo", madeRenderWidth, madeRenderHeight, TextureFormat.RGBA8, MemoryCategory.FRAME));
		specular = link.createSharedTexture(TextureDesc.of("DLSS Ray Reconstruction: specular albedo", madeRenderWidth, madeRenderHeight, TextureFormat.RGBA8, MemoryCategory.FRAME));
		normals = link.createSharedTexture(TextureDesc.of("DLSS Ray Reconstruction: normals and roughness", madeRenderWidth, madeRenderHeight, TextureFormat.RGBA16F,
			MemoryCategory.FRAME));
		// (how far each pixel's mirrored ray went, in blocks: RR guide 3.4.9)
		hitDistance = link.createSharedTexture(TextureDesc.of("DLSS Ray Reconstruction: specular hit distance", madeRenderWidth, madeRenderHeight, TextureFormat.R32F,
			MemoryCategory.FRAME));
		guidesTarget = gfx.createFramebuffer(new FramebufferDesc("DLSS Ray Reconstruction: what it is told of the surfaces", List.of(diffuse.onDrawing(), specular.onDrawing(),
			normals.onDrawing(), hitDistance.onDrawing()), null));
	}

	private void closeGuides() {
		if (guidesTarget != null) {
			GpuFramebuffer closing = guidesTarget;
			guidesTarget = null;
			quietly("ray reconstruction's guides' framebuffer", closing::close);
		}
		for (DeviceLink.SharedTexture each : new DeviceLink.SharedTexture[] {diffuse, specular, normals, hitDistance})
			if (each != null)
				quietly("a shared picture", each::close);
		diffuse = specular = normals = hitDistance = null;
	}

	/** Every picture handed to Vulkan with ray reconstruction: DLSS's and the guides. */
	private List<DeviceLink.SharedTexture> withGuides() {
		List<DeviceLink.SharedTexture> handed = new java.util.ArrayList<>(all);
		handed.add(diffuse);
		handed.add(specular);
		handed.add(normals);
		handed.add(hitDistance);
		return handed;
	}

	/**
	 * Starts ray reconstruction on NGX, on the device DLSS holds: NGX started again first when NVIDIA's library of it came
	 * after NGX started (the device is then made again, and taken up again here). Refused, the reason is logged once and
	 * DLSS goes on alone.
	 */
	private void startReconstruction() {
		try {
			if (!libraries.present().contains(DlssFiles.Nvidia.RAY_RECONSTRUCTION))
				throw new Dlss.Unavailable("NVIDIA's DLSS Ray Reconstruction library (" + DlssFiles.RECONSTRUCTION_NAME + ") is not in its folder");
			if (vulkan != null && VulkanDevices.startNgxAgainFor(DlssFiles.Nvidia.RAY_RECONSTRUCTION) && vulkan != null)
				letGo();
			if (vulkan == null)
				takeUp();
			reconstruction = RayReconstruction.on(VulkanDevices.ngx(libraries));
			LOGGER.info("DLSS Ray Reconstruction {} is in use in DLSS's place", reconstruction.version());
		} catch (Dlss.Unavailable | RuntimeException | LinkageError e) {
			refuseReconstruction(e.getMessage());
		}
	}

	private void refuseReconstruction(String why) {
		reconstruction = null;
		reconstructionRefused = why == null ? "it could not start" : why;
		if (reconstructing != null) {
			RayReconstruction.Feature closing = reconstructing;
			reconstructing = null;
			quietly("the ray reconstruction feature", closing::close);
		}
		LOGGER.warn("DLSS Ray Reconstruction is not in use: {}. DLSS goes on alone", reconstructionRefused);
	}

	private void releaseSized() {
		// (the GPU may still be at the last frame's upscale; the features' own releases wait too, and do not throw)
		closeFeatures();
		closeGuides();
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
		// (started aside and not yet tied to OpenGL, there is no link)
		if (link != null)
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

	/** Whether ray reconstruction may be used in DLSS's place: it has not been refused (it is started with its first frame). */
	boolean mayReconstruct() {
		return reconstructionRefused == null;
	}

	/** Whether ray reconstruction made the last frame's picture, in DLSS's place. */
	boolean reconstructed() {
		return reconstructed;
	}

	/** What it is doing, for the report: the sizes, the mode and how long the last upscale took on the GPU. */
	String describe() {
		if (dlss == null)
			return "DLSS, starting again on the Vulkan device as it was made again";
		if (reconstructing != null)
			return String.format(java.util.Locale.ROOT, "DLSS Ray Reconstruction %s, %s mode, %.3f ms GPU", reconstruction.version(), quality.name().toLowerCase(java.util.Locale.ROOT),
				reconstructing.lastGpuMillis());
		if (feature == null)
			return "DLSS " + dlss.version() + ", not yet run" + (reconstructionRefused != null ? " (ray reconstruction: " + reconstructionRefused + ")" : "");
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
