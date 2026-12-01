package com.comedymonkey.aetheris.integration;

import java.util.Locale;
import java.util.Set;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.FrameGeneration;
import com.comedymonkey.aetheris.gfx.vk.GenerationCamera;
import com.comedymonkey.aetheris.gfx.vk.Ngx;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanPresenter;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/**
 * DLSS Frame Generation in the frame (docs/architecture/13-upscaling-and-frame-generation.md, stage F1;
 * docs/phases/12-frame-generation.md): while the setting {@link AetherisConfig#FRAME_GENERATION} is on and the finished
 * picture is presented through Vulkan, NVIDIA's frame generation makes a frame between each two the game draws, and the
 * presenter shows both.
 * <p>
 * This is where the game's frame reaches it:
 * <ul>
 * <li>at the end of the world pass of the frame's main view ({@link #levelDrawn}), the world's depth is kept, since the
 * game clears the depth before it draws the hand;</li>
 * <li>once the world has been brought up to the window's size and before the game draws the interface
 * ({@link #worldFinished}), the frame as it is then is copied as the frame before the interface, depth and motion are
 * written turned over at the render size, and the camera of this frame and the last is worked out from the engine's
 * matrices;</li>
 * <li>at the buffer swap, the presenter generates from all of that and shows the two frames ({@link VulkanPresenting}).</li>
 * </ul>
 * In a frame with a screen open (the pause menu, the inventory, chat: the interface covers or blurs the world) or no world
 * drawn, nothing is given and the presenter shows the real frame alone; the frame after starts frame generation's
 * history again.
 * <p>
 * Starting it: NVIDIA's nvngx_dlssg.dll must be in the game's folder (the video settings screen offers to download it),
 * the shared Vulkan device must have the extensions NGX asks for (it is made again with them if not), NGX must say frame
 * generation is available on this card (an RTX 40-series or newer), and the presenter must make what it needs. A failure
 * at any point is logged once and kept, and the real frames are presented alone, until the setting is switched off and
 * on. Render thread only.
 */
final class FrameGenerating {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** How far the camera may move in one frame before the frame is taken to show another place (a teleport). */
	private static final double TELEPORT_BLOCKS = 8;

	/** NVIDIA's libraries and what NGX asks of Vulkan for frame generation: found once, when it is first wanted. */
	private static Dlss.Libraries libraries;
	private static VulkanDevice.Extensions extensions;
	/** Why frame generation is not in effect though switched on, in a player's words; kept until the setting is switched off. */
	private static String refused;
	/** The frame the world's depth was last kept in, and the camera's place and world at the last frame given. */
	private static long keptFrame = Long.MIN_VALUE;
	private static double lastX = Double.NaN, lastY, lastZ;
	private static ClientLevel lastLevel;
	private static final Matrix4f current = new Matrix4f(), previous = new Matrix4f();
	private static final double[] moved = new double[3];

	private FrameGenerating() {}

	/** Whether frame generation is switched on and could run: presenting through Vulkan is wanted (Windows, the engine on). */
	static boolean wanted() {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.FRAME_GENERATION.get() && VulkanPresenting.wanted();
	}

	/** Whether frame generation is running on the presenter now. */
	static boolean active() {
		VulkanPresenter presenter = VulkanPresenting.presenter();
		return presenter != null && presenter.generating();
	}

	/**
	 * The extensions frame generation needs of the shared device, for presenting to ask for beside its own; none while it
	 * is not wanted or cannot be had. Finding them the first time loads the libraries and asks NGX (a moment's work).
	 */
	static VulkanDevice.Extensions extensions() {
		if (!wanted() || refused != null)
			return VulkanDevice.Extensions.NONE;
		if (extensions == null) {
			try {
				Minecraft mc = Minecraft.getInstance();
				libraries = Dlss.Libraries.load(mc.gameDirectory.toPath(), modVersion(), Set.of(DlssFiles.Nvidia.FRAME_GENERATION));
				// (asked once a session: when the shared device was made with them ahead, this is the same answer again)
				extensions = VulkanDevices.ngxExtensions(libraries, DlssFiles.Nvidia.FRAME_GENERATION);
			} catch (Dlss.Unavailable | LinkageError | RuntimeException e) {
				refuse(e.getMessage());
				return VulkanDevice.Extensions.NONE;
			}
		}
		return extensions;
	}

	/**
	 * At each buffer swap with the presenter running: frame generation started on it when switched on, stopped when
	 * switched off.
	 *
	 * @return false when the presenter must be made again on a device with frame generation's extensions first (the
	 *         caller lets it go, and it starts again on the next frame with them)
	 */
	static boolean atSwap(VulkanPresenter presenter) {
		if (!AetherisConfig.SPEC.isLoaded() || !AetherisConfig.FRAME_GENERATION.get()) {
			refused = null;
			if (presenter.generating()) {
				presenter.stopGeneration();
				LOGGER.info("Frame generation has stopped; the real frames are presented alone");
			}
			return true;
		}
		if (presenter.generating() || refused != null)
			return true;
		VulkanDevice.Extensions needed = extensions();
		if (refused != null)
			return true;
		if (!VulkanDevices.share().made().covers(needed))
			return false;
		// (NGX started for DLSS before the library of frame generation was downloaded cannot run it: started again, which
		// closes the presenter with the device; it starts again at the next swap, and frame generation with it)
		if (VulkanDevices.startNgxAgainFor(DlssFiles.Nvidia.FRAME_GENERATION))
			return false;
		VulkanDevice device = VulkanDevices.share().device();
		try {
			long start = System.nanoTime();
			Ngx ngx = VulkanDevices.ngx(libraries);
			FrameGeneration generation = FrameGeneration.on(ngx);
			presenter.onGenerationFailed(FrameGenerating::failedWhileRunning);
			presenter.startGeneration(generation);
			keptFrame = Long.MIN_VALUE;
			lastLevel = null;
			LOGGER.info("DLSS Frame Generation {} on {} is in use, started in {} ms; one frame made between each two drawn (the card could make up to {}); conventions: {}",
				libraries.version(DlssFiles.Nvidia.FRAME_GENERATION), device.name(), (System.nanoTime() - start) / 1_000_000, generation.mostBetween(),
				GenerationCamera.conventions());
		} catch (Dlss.Unavailable | LinkageError | RuntimeException e) {
			refuse(e.getMessage());
		}
		return true;
	}

	/** The shared device could not be made with frame generation's extensions; presenting goes on without them. */
	static void deviceRefused(String why) {
		refuse("a Vulkan device with the extensions DLSS Frame Generation needs could not be made: " + why);
	}

	private static void refuse(String why) {
		refused = why == null || why.isBlank() ? "it could not start" : why;
		LOGGER.warn("Frame generation is not in effect: {}. The real frames are presented alone", refused);
	}

	/** From the presenter: frame generation failed while running and has been let go of. One line says why. */
	private static void failedWhileRunning(String why) {
		refused = "it failed while running: " + why;
		LOGGER.warn("Frame generation is not in effect: {}. The real frames are presented alone", refused);
	}

	/** A frame of the game starts. */
	static void frameStarted() {
		VulkanPresenter presenter = VulkanPresenting.presenter();
		if (presenter != null)
			presenter.frameStarted();
	}

	/**
	 * The game has drawn the world of a view: for the frame's main view (the first of the frame), its depth is kept for
	 * frame generation, before the game clears it for the hand.
	 */
	static void levelDrawn(Engine engine, long depthHandle, int renderWidth, int renderHeight) {
		if (!active() || engine.frames() == keptFrame)
			return;
		keptFrame = engine.frames();
		engine.upscaler().frameGenerationWorldDepth(depthHandle, renderWidth, renderHeight, keptFrame);
	}

	/**
	 * The game has drawn the hands and is about to draw the screen's overlays: their depth is kept for frame generation.
	 * The main target names, as its depth now, the depth the hands were drawn into: its own, or with Veil installed, Veil's
	 * first-person framebuffer's, while that is bound (as integration.MotionBlurring reads it for the same reason).
	 */
	static void handsDrawn(Engine engine) {
		VulkanPresenter presenter = VulkanPresenting.presenter();
		if (presenter == null || !presenter.generating())
			return;
		// (imported afresh each frame: Veil makes its framebuffer again when the main target's size changes, and an
		// identifier can come back naming another texture; closing the import only forgets it)
		GpuTexture depth = engine.device().importTexture("frame generation/the hands' depth, as drawn", Minecraft.getInstance().getMainRenderTarget().getDepthTextureId());
		try {
			engine.upscaler().frameGenerationHandDepth(depth, engine.frames());
		} finally {
			depth.close();
		}
	}

	/**
	 * The world has been brought up to the window's size and the interface is next: everything frame generation is given
	 * is written, and the presenter told so.
	 *
	 * @param depthHandle the frame's depth now (after the hand), at the render size
	 * @param mainColour  the main target's colour, at the window's size, as it is before the interface
	 * @param jitterClipX this frame's jitter in OpenGL's clip space for each unit of w; 0 in a frame not shifted
	 */
	static void worldFinished(Engine engine, long depthHandle, int renderWidth, int renderHeight, int mainColour, int mainWidth, int mainHeight, float jitterClipX,
		float jitterClipY) {
		VulkanPresenter presenter = VulkanPresenting.presenter();
		if (presenter == null || !presenter.generating())
			return;
		Minecraft mc = Minecraft.getInstance();
		TerrainRenderer renderer = engine.terrainRenderer();
		GpuTexture motion = renderer.motionVectors();
		// (a screen over the world, or no motion: the real frame alone this time, and the history starts again after)
		if (mc.screen != null || mc.level == null || motion == null || !renderer.frameViews(current, previous, moved))
			return;
		try {
			if (!presenter.generationInputs(renderWidth, renderHeight))
				return;
			presenter.captureHudless(mainColour, mainWidth, mainHeight);
			engine.upscaler().frameGenerationPack(depthHandle, motion, renderWidth, renderHeight, presenter.generationDepthTexture(), presenter.generationMotionTexture(),
				presenter.generationMakings(), engine.frames());
			Camera camera = mc.gameRenderer.getMainCamera();
			Vec3 at = camera.getPosition();
			boolean reset = mc.level != lastLevel || Double.isNaN(lastX) || Math.abs(at.x - lastX) + Math.abs(at.y - lastY) + Math.abs(at.z - lastZ) > TELEPORT_BLOCKS;
			lastX = at.x;
			lastY = at.y;
			lastZ = at.z;
			lastLevel = mc.level;
			Vector3f right = new Vector3f(camera.getLeftVector()).negate();
			GenerationCamera frame = GenerationCamera.of(current, previous, (float) moved[0], (float) moved[1], (float) moved[2], camera.rotation(), at.x, at.y, at.z,
				camera.getUpVector(), right, camera.getLookVector(), jitterClipX, jitterClipY, renderWidth, renderHeight);
			presenter.generationReady(frame, reset);
		} catch (RuntimeException e) {
			failedWhileRunning("what it is given could not be written: " + e.getMessage());
			presenter.stopGeneration();
		}
	}

	/** Why frame generation is not in effect though switched on, for the settings screen and the report; null when there is nothing to say. */
	static String refused() {
		return AetherisConfig.SPEC.isLoaded() && AetherisConfig.FRAME_GENERATION.get() ? refused : null;
	}

	/**
	 * How frame generation stands, as one line for the overlay and the dev report: frames drawn and shown a second,
	 * whether generated frames are being shown, the GPU time of generation, and how long real frames are held back.
	 */
	static String describe() {
		if (!AetherisConfig.SPEC.isLoaded() || !AetherisConfig.FRAME_GENERATION.get())
			return "Frame generation: off";
		VulkanPresenter presenter = VulkanPresenting.presenter();
		if (presenter != null && presenter.generating()) {
			boolean showing = presenter.generatedPerSecond() > 0;
			return String.format(Locale.ROOT,
				"Frame generation: on; %.0f frames a second drawn, %.0f shown, %.0f of them generated (%s); generation %.3f ms GPU; real frames held back %.2f ms after they are handed over (CPU, the delay it adds before presenting)",
				presenter.drawnPerSecond(), presenter.shownPerSecond(), presenter.generatedPerSecond(), showing ? "generated frames are being shown" : "no generated frames shown",
				presenter.generationGpuMillis(), presenter.heldBackMillis());
		}
		if (refused != null)
			return "Frame generation: switched on but not in effect, as " + refused;
		if (!VulkanPresenting.wanted())
			return "Frame generation: switched on, waiting for presenting through Vulkan (it needs Present through Vulkan, Windows and Aetheris on)";
		return "Frame generation: switched on, starting";
	}

	private static String modVersion() {
		return net.neoforged.fml.ModList.get().getModContainerById(AetherisClient.MOD_ID).map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
	}
}
