package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.glfw.GLFWNativeWin32;

import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.present.VulkanPresenter;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;

/**
 * Proves, on this machine and inside the game, that the finished picture can be presented through Vulkan over the
 * game's window (docs/phases/11-presenting-through-vulkan.md), beside the cross-API checks: a surface made on a window
 * over the game's, what it offers, a swapchain made, frames presented, and what a present costs.
 * <p>
 * It presents the picture the game last showed (the main target still holds it when the engine switches on, before the
 * new frame is drawn), so the screen does not change while it runs. Vertical sync is taken as off for it, so that the
 * time measured is the CPU's and not a wait for the screen. Then it reads one pixel, away from the corner, in the game's
 * picture and in the shared image from both APIs, and asks that all three agree: that proves the copy turned the
 * picture the right way up and that both APIs lay the shared image out alike.
 * <p>
 * Runs only when presenting through Vulkan is switched on, or asked for with {@code -Daetheris.devPresentCheck=true}:
 * with the setting off, the game's window is left exactly as it is. Called on the render thread. It leaves nothing
 * behind.
 */
final class PresentCheck {
	/**
	 * Frames presented. Each waited some 150 ms on the hand-over from OpenGL here (against 0.09 ms once presenting runs), so
	 * 30 held the game still for four to five seconds each time the engine came on: the owner's frozen red loading screen,
	 * and the frozen picture after switching to vanilla and back. Three are enough for what it proves.
	 */
	private static final int FRAMES = 3;
	/**
	 * Whether it has run in this game: once is enough, as it proves what this machine can do (the engine switched off and
	 * on ran it again every time). -Daetheris.presentCheckEveryTime=true runs it at every switch on, as before.
	 */
	private static boolean ran;
	private static final boolean EVERY_TIME = Boolean.getBoolean("aetheris.presentCheckEveryTime");

	private PresentCheck() {}

	static boolean wanted() {
		if (ran && !EVERY_TIME)
			return false;
		return Boolean.getBoolean("aetheris.devPresentCheck") || AetherisConfig.SPEC.isLoaded() && AetherisConfig.PRESENT_THROUGH_VULKAN.get();
	}

	/** What was found, as lines of text. */
	static List<String> run() {
		ran = true;
		List<String> lines = new ArrayList<>();
		if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
			lines.add("presenting through Vulkan: not tested (only written for Windows so far)");
			return lines;
		}
		Minecraft mc = Minecraft.getInstance();
		Window window = mc.getWindow();
		long hwnd = GLFWNativeWin32.glfwGetWin32Window(window.getWindow());
		long start = System.nanoTime();
		// (a device of the check's own, made for presenting and closed after it: the game's shared device is not touched)
		VulkanDevice device;
		VulkanPresenter presenter;
		try {
			device = VulkanDevice.create(null, VulkanDevice.Extensions.PRESENTATION);
		} catch (RuntimeException | LinkageError e) {
			lines.add("presenting through Vulkan: FAILED making the device, " + e.getMessage());
			return lines;
		}
		try {
			presenter = VulkanPresenter.create(device, hwnd, window.getWidth(), window.getHeight());
		} catch (RuntimeException | LinkageError e) {
			device.close();
			lines.add("presenting through Vulkan: FAILED making the window over the game's or its surface, " + e.getMessage());
			return lines;
		}
		try {
			lines.add(String.format(Locale.ROOT, "presenting through Vulkan: surface made on a window over the game's (%dx%d) in %.0f ms; it offers %s", window.getWidth(),
				window.getHeight(), (System.nanoTime() - start) / 1.0e6, presenter.offered()));
			RenderTarget main = mc.getMainRenderTarget();
			int shown = 0;
			long presenting = System.nanoTime();
			for (int i = 0; i < FRAMES; i++)
				if (presenter.present(main.getColorTextureId(), main.width, main.height, window.getWidth(), window.getHeight(), false) == VulkanPresenter.Outcome.PRESENTED)
					shown++;
			long took = System.nanoTime() - presenting;
			if (shown == 0) {
				lines.add("  swapchain: FAILED, no frame was presented (" + presenter.describe() + ")");
			} else {
				lines.add(String.format(Locale.ROOT, "  swapchain made and %d of %d frames presented: %s; %.3f ms of CPU a frame in all", shown, FRAMES, presenter.describe(),
					took / 1.0e6 / FRAMES));
				int[] read = presenter.readBackForCheck(main.getColorTextureId());
				// (the game's own picture is compared only when it is the window's size; otherwise the copy stretches it)
				boolean sameSize = main.width == window.getWidth() && main.height == window.getHeight();
				boolean passed = read[3] == read[4] && (!sameSize || read[2] == read[3]);
				lines.add(String.format(Locale.ROOT, "  hand-over: %s, the pixel at %d, %d from the top left is %08X in the game's picture%s, %08X in the shared image as OpenGL reads it and %08X as Vulkan does",
					passed ? "passed" : "FAILED", read[0], read[1], read[2], sameSize ? "" : " (not compared: another size)", read[3], read[4]));
			}
		} catch (RuntimeException | LinkageError e) {
			lines.add("  presenting: FAILED, " + e.getMessage());
		} finally {
			try {
				presenter.close();
			} catch (RuntimeException e) {
				lines.add("  closing: FAILED, " + e.getMessage());
			} finally {
				device.close();
			}
		}
		return lines;
	}
}
