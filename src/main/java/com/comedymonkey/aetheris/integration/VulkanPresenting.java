package com.comedymonkey.aetheris.integration;

import java.util.Locale;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.present.FullScreenHandover;
import com.comedymonkey.aetheris.present.PresentLifecycle;
import com.comedymonkey.aetheris.present.VulkanPresenter;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;

/**
 * Where the game's buffer swap reaches the Vulkan presenter (docs/phases/11-presenting-through-vulkan.md). While the
 * setting {@link AetherisConfig#PRESENT_THROUGH_VULKAN} is on and the engine is on, the finished picture is presented
 * through a Vulkan swapchain of the mod's own and OpenGL's swap is left out; otherwise, and the moment anything about
 * it fails, OpenGL swaps as it always does. A failure is logged in one line, and kept (shown by {@link #describe}) until
 * the setting or the engine is switched off and on again, which tries again.
 * <p>
 * Presenting through Vulkan stops when the engine is switched off (F10), so that switching off still gives the game
 * exactly as vanilla has it. Windows only: elsewhere the setting does nothing. Everything here runs on the render
 * thread, which is the thread that made the game's window and pumps its messages.
 */
public final class VulkanPresenting {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	private static final PresentLifecycle LIFECYCLE = new PresentLifecycle();
	private static VulkanPresenter presenter;
	/**
	 * Set while the presenter has been let go of for the shared device to be made again for another user: it keeps its
	 * place on the device and starts again at the next swap.
	 */
	private static boolean restarting;
	/** Set once the game's window is closing: nothing is made after that. */
	private static boolean windowClosing;
	/**
	 * The main target whose blit into the window's back buffer was left out this frame, with the size it was to be blitted
	 * at; null when the game blitted as it always does.
	 */
	private static RenderTarget blitLeftOut;
	private static int blitWidth, blitHeight;
	/** -Daetheris.backBufferAlways=true has the game blit into the back buffer while Vulkan presents, as it did before. */
	private static final boolean BACK_BUFFER_ALWAYS = Boolean.getBoolean("aetheris.backBufferAlways");
	/** Set once the game was told its full-screen window has the focus after all (focusInStep): logged once. */
	private static boolean focusCorrectedSaid;

	private VulkanPresenting() {}

	/**
	 * From the mixin, at the game's blit of its finished picture into the window's OpenGL back buffer, just before the
	 * swap. While Vulkan presents, that back buffer is never swapped, and the blit was a copy of the whole window for
	 * nothing every frame (review VK6): it is left out, and made at the swap only in a frame that OpenGL swaps after all
	 * (a present that fails, presenting stopping, the presenter let go of for the shared device to be made again). The
	 * presenter reads the main target itself, as the blit does. What the blit leaves set in OpenGL's state is set here
	 * anyway, so that the frame after starts from the state it always started from.
	 *
	 * @return true when the game is to blit as it always does
	 */
	public static boolean blitsToBackBuffer(RenderTarget target, int width, int height) {
		blitLeftOut = null;
		if (presenter == null || windowClosing || BACK_BUFFER_ALWAYS)
			return true;
		blitLeftOut = target;
		blitWidth = width;
		blitHeight = height;
		// (as RenderTarget._blitToScreen leaves them: no depth test, no blending, the window's viewport, all writable)
		GlStateManager._disableDepthTest();
		GlStateManager._disableBlend();
		GlStateManager._viewport(0, 0, width, height);
		GlStateManager._depthMask(true);
		GlStateManager._colorMask(true, true, true, true);
		return false;
	}

	/**
	 * From the mixin, at the game's buffer swap (RenderSystem.flipFrame), after the game has drawn its finished picture
	 * (into the window's back buffer, unless Vulkan is presenting it) and before it swaps.
	 *
	 * @return true when OpenGL is to swap as it always does; false when the picture was presented through Vulkan (or,
	 *         with the window minimised, not presented at all) and the swap is to be left out
	 */
	public static boolean openGlSwaps() {
		boolean swaps = decideSwap();
		RenderTarget leftOut = blitLeftOut;
		blitLeftOut = null;
		if (swaps && leftOut != null) {
			// OpenGL swaps this frame after all: its back buffer is given the picture the game's blit was to give it, as the
			// game gives it (the window's framebuffer bound, then the blit)
			leftOut.unbindWrite();
			leftOut.blitToScreen(blitWidth, blitHeight);
		}
		return swaps;
	}

	private static boolean decideSwap() {
		if (windowClosing)
			return true;
		boolean wanted = wanted();
		PresentLifecycle.Action action = LIFECYCLE.frame(wanted);
		if (!wanted && restarting) {
			// (let go of for another user's sake and not wanted again since: its place on the shared device is given up)
			restarting = false;
			VulkanDevices.release(VulkanDevices.PRESENTING);
		}
		// (with the setting off this is all that runs: OpenGL swaps, and where an earlier spell of presenting through Vulkan
		// had taken the full screen's popup style off the game's window, it is put back first: FullScreenHandover)
		if (action == PresentLifecycle.Action.NONE && presenter == null)
			return byOpenGl();
		if (action == PresentLifecycle.Action.STOP) {
			stop("Presenting through Vulkan has stopped; OpenGL presents");
			return byOpenGl();
		}
		Minecraft mc = Minecraft.getInstance();
		Window window = mc.getWindow();
		if (action == PresentLifecycle.Action.START)
			start(window);
		if (presenter == null)
			return byOpenGl();
		try {
			// frame generation started or stopped on the presenter as its setting is switched (FrameGenerating); when it
			// needs extensions the device was not made with, the presenter is made again on a device that has them
			if (!FrameGenerating.atSwap(presenter)) {
				// (one frame of OpenGL while the device is made again: the full-screen window is left as the hand-over set
				// it, so this swap does not take the monitor back)
				letGo();
				return true;
			}
			// minimised: nothing to present to, and nothing for OpenGL to show either
			if (GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_ICONIFIED) != 0)
				return false;
			RenderTarget main = mc.getMainRenderTarget();
			com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.PRESENTING);
			try {
				presenter.fullScreen(window.isFullscreen());
				VulkanPresenter.Outcome outcome = presenter.present(main.getColorTextureId(), main.width, main.height, window.getWidth(), window.getHeight(), mc.options.enableVsync().get());
				// (after the picture is in the Vulkan window: handing the monitor over before that would show it empty; with frame
				// generation on, PRESENTED is only handed to its presenting thread, which is let finish first)
				if (outcome == VulkanPresenter.Outcome.PRESENTED) {
					VulkanPresenter presenting = presenter;
					FullScreenHandover.afterPresented(window.getWindow(), FullScreenHandover.fullScreen(window.getWindow(), window.isFullscreen()),
						presenting::settlePresenting);
					focusInStep(mc, window);
				}
			} finally {
				com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.PRESENTING);
			}
			return false;
		} catch (RuntimeException | LinkageError e) {
			fail("while presenting", e);
			// the swap shows this frame's picture at once (blitted into the back buffer now, if the game's blit was left out)
			return byOpenGl();
		}
	}

	/**
	 * While the hand-over shows the full screen through the compositor, the game is never left believing its window lost
	 * the focus when the window has it. The hand-over hides a change of focus from the game (FullScreenHandover), and a
	 * focus given back while it hid it was never heard: the game then opened its pause menu again each time it was
	 * closed, until a switch away and back (the owner's report). One query a frame; nothing while the game is right.
	 */
	private static void focusInStep(Minecraft mc, Window window) {
		if (mc.isWindowActive() || !FullScreenHandover.composed())
			return;
		if (GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_FOCUSED) != GLFW.GLFW_TRUE)
			return;
		mc.setWindowActive(true);
		if (!focusCorrectedSaid) {
			focusCorrectedSaid = true;
			LOGGER.info("The game believed its full-screen window had lost the focus while it had it; it is told it has it. Logged once");
		}
	}

	/**
	 * OpenGL swaps this frame, and where Vulkan had taken the full screen's popup style off, it is put back first so the
	 * game's own full screen is as it was.
	 */
	private static boolean byOpenGl() {
		if (WINDOWS && !windowClosing) {
			Window window = Minecraft.getInstance().getWindow();
			FullScreenHandover.beforeOpenGlPresents(window.getWindow(), FullScreenHandover.fullScreen(window.getWindow(), window.isFullscreen()));
		}
		return true;
	}

	/** Whether presenting through Vulkan is asked for and possible now: the setting is on, the engine is on, and this is Windows. */
	static boolean wanted() {
		return WINDOWS && !windowClosing && AetherisConfig.SPEC.isLoaded() && AetherisConfig.PRESENT_THROUGH_VULKAN.get() && AetherisClient.controller() != null
			&& AetherisClient.controller().isActive();
	}

	private static void start(Window window) {
		try {
			long hwnd = GLFWNativeWin32.glfwGetWin32Window(window.getWindow());
			if (hwnd == 0)
				throw new IllegalStateException("GLFW gave no Windows handle for the game's window");
			// the device DLSS uses too, when it is on (VulkanDevices); made for presenting if it was not already, and with
			// what frame generation needs of it while that is switched on
			VulkanDevice.Extensions generation = FrameGenerating.extensions();
			VulkanDevice device;
			try {
				device = VulkanDevices.take(VulkanDevices.PRESENTING, VulkanDevice.Extensions.PRESENTATION.with(generation), VulkanPresenting::letGo);
			} catch (RuntimeException e) {
				if (generation.equals(VulkanDevice.Extensions.NONE))
					throw e;
				// (a device that cannot have frame generation's extensions must not keep presenting off)
				FrameGenerating.deviceRefused(e.getMessage());
				device = VulkanDevices.take(VulkanDevices.PRESENTING, VulkanDevice.Extensions.PRESENTATION, VulkanPresenting::letGo);
			}
			try {
				presenter = VulkanPresenter.create(device, hwnd, window.getWidth(), window.getHeight());
			} catch (RuntimeException | LinkageError e) {
				VulkanDevices.release(VulkanDevices.PRESENTING);
				throw e;
			}
			boolean again = restarting;
			restarting = false;
			LIFECYCLE.started();
			if (again)
				LOGGER.info("Presenting through Vulkan again, on the Vulkan device as it was made again");
			else
				LOGGER.info("Presenting through Vulkan, on a window over the game's; the surface offers {}", presenter.offered());
		} catch (RuntimeException | LinkageError e) {
			presenter = null;
			restarting = false;
			LIFECYCLE.failed(reason("could not start", e));
			LOGGER.warn("Presenting through Vulkan is not in effect: {}; OpenGL presents", LIFECYCLE.failure());
		}
	}

	/**
	 * The shared Vulkan device is to be made again for another of its users (DLSS asking for NGX's extensions): the
	 * presenter is closed at once, and made again on the new device at the next frame's swap. Not a failure. Until then
	 * OpenGL shows the picture, so nothing is left black.
	 */
	private static void letGo() {
		if (presenter == null)
			return;
		VulkanPresenter closing = presenter;
		presenter = null;
		try {
			closing.close();
		} catch (RuntimeException | LinkageError e) {
			LOGGER.warn("Letting go of the Vulkan presenter did not go cleanly: {}", e.toString());
		}
		LIFECYCLE.stopped();
		restarting = true;
	}

	/** Closes the presenter after a failure and keeps the reason: one line in the log says why. */
	private static void fail(String doing, Throwable error) {
		LIFECYCLE.failed(reason("failed " + doing, error));
		LOGGER.warn("Presenting through Vulkan is not in effect: {}; OpenGL presents again", LIFECYCLE.failure());
		closePresenter();
	}

	private static void stop(String message) {
		closePresenter();
		LOGGER.info(message);
	}

	/** Closes the presenter, if there is one, and lets go of the shared device: the last of its users closes it. */
	private static void closePresenter() {
		VulkanPresenter closing = presenter;
		presenter = null;
		restarting = false;
		if (closing == null)
			return;
		try {
			closing.close();
		} catch (RuntimeException | LinkageError e) {
			// (the window over the game's is gone whatever failed, so OpenGL's picture shows)
			LOGGER.warn("Letting go of the Vulkan presenter did not go cleanly: {}", e.toString());
		}
		VulkanDevices.release(VulkanDevices.PRESENTING);
	}

	/** From the mixin: the game's window is about to be destroyed. The presenter's surface and window must go first. */
	public static void windowClosing() {
		windowClosing = true;
		if (presenter != null) {
			closePresenter();
			LIFECYCLE.stopped();
		} else if (restarting) {
			restarting = false;
			VulkanDevices.release(VulkanDevices.PRESENTING);
		}
	}

	private static String reason(String what, Throwable error) {
		String message = error.getMessage();
		return what + ": " + (message == null || message.isBlank() ? error.getClass().getSimpleName() : message.lines().findFirst().orElse(""));
	}

	/** Whether Vulkan is presenting the game's picture now. */
	public static boolean presenting() {
		return presenter != null;
	}

	/** The presenter while Vulkan presents, for frame generation to give its frames to; null otherwise. */
	static VulkanPresenter presenter() {
		return presenter;
	}

	/**
	 * How presenting stands, as one line for the overlay and the dev report: who presents, the present mode and what the
	 * hand-over and presenting cost, or why Vulkan is not presenting although asked to.
	 */
	public static String describe() {
		if (presenter != null)
			return "Presenting: Vulkan, " + presenter.describe() + (FullScreenHandover.composed() ? "; full screen shown by the compositor" : "");
		if (!WINDOWS)
			return "Presenting: OpenGL (presenting through Vulkan is written for Windows only)";
		if (!AetherisConfig.SPEC.isLoaded() || !AetherisConfig.PRESENT_THROUGH_VULKAN.get())
			return "Presenting: OpenGL";
		if (LIFECYCLE.failure() != null)
			return "Presenting: OpenGL; through Vulkan is switched on but not in effect, as it " + LIFECYCLE.failure();
		return "Presenting: OpenGL (through Vulkan is switched on, and starts while Aetheris is on)";
	}
}
