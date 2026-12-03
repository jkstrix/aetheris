package com.comedymonkey.aetheris.present;

import static org.lwjgl.system.windows.User32.CreateWindowEx;
import static org.lwjgl.system.windows.User32.DestroyWindow;
import static org.lwjgl.system.windows.User32.GetWindowRect;
import static org.lwjgl.system.windows.User32.GWL_STYLE;
import static org.lwjgl.system.windows.User32.GetWindowLongPtr;
import static org.lwjgl.system.windows.User32.SWP_FRAMECHANGED;
import static org.lwjgl.system.windows.User32.SWP_NOACTIVATE;
import static org.lwjgl.system.windows.User32.SWP_NOMOVE;
import static org.lwjgl.system.windows.User32.SWP_NOSIZE;
import static org.lwjgl.system.windows.User32.SWP_NOZORDER;
import static org.lwjgl.system.windows.User32.SetWindowLongPtr;
import static org.lwjgl.system.windows.User32.SetWindowPos;
import static org.lwjgl.system.windows.User32.WS_EX_TOOLWINDOW;
import static org.lwjgl.system.windows.User32.WS_EX_TOPMOST;
import static org.lwjgl.system.windows.User32.WS_POPUP;
import static org.lwjgl.system.windows.User32.WS_VISIBLE;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWWindowFocusCallback;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.RECT;
import org.lwjgl.system.windows.User32;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives the monitor back to the desktop compositor when Vulkan starts presenting in the game's full screen, and puts
 * the window back as it was when OpenGL presents again.
 * <p>
 * The game's full screen is a borderless popup ({@code WS_POPUP} from GLFW's {@code glfwSetWindowMonitor}). With
 * NVIDIA's present method at Auto, that window's OpenGL swap is shown straight to the monitor, past the compositor.
 * The Vulkan window is a child of it, and a child cannot take that over (a swapchain made application-controlled was
 * refused, Vulkan error -3). So once OpenGL stops swapping, the monitor keeps OpenGL's last picture. The picture is
 * there the whole time: a capture through the compositor shows it. Switching away and back shows it too, because that
 * deactivates the game's window and the driver lets go of the monitor.
 * <p>
 * What is done here is that, and only that. Once each time Vulkan presents in full screen, a window is put in front of
 * the game's, which deactivates it, and the compositor is given a frame to take the monitor. The popup style is then
 * taken off, so the driver does not take the monitor back when the game's window is brought to the front (it takes it
 * on a swap, and OpenGL is not swapping). When OpenGL presents again the style is put back, and full screen is as
 * vanilla has it. Redrawing, and a window put on top that was not allowed to activate, were tried: neither deactivates
 * the game's window, so the driver never let go.
 * <p>
 * {@code -Daetheris.composeFullScreen=false} leaves this out. Windows only, and the render thread's alone: it is the
 * thread that made the game's window. Nothing here calls Vulkan. A hand-over that fails is tried again the next time
 * Vulkan presents after OpenGL has (the engine switched off and on, say), and the monitor is handed over again if
 * GLFW puts the popup style back (a change of the full-screen video mode).
 */
public final class FullScreenHandover {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** {@code -Daetheris.composeFullScreen=false} leaves the hand-over out. */
	private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("aetheris.composeFullScreen"));
	/** The style bits Windows keeps in the low half of what {@code GetWindowLongPtr} returns for {@code GWL_STYLE}. */
	private static final long STYLE_BITS = 0xFFFF_FFFFL;
	/**
	 * How long to leave the game's window deactivated, so the driver lets go of the monitor before it is brought back. One
	 * frame: long enough for the hand-over, and nothing like the stall of presenting's old start-up check.
	 */
	private static final long HANDOVER_MILLIS = 16;

	private static final Decision DECISION = new Decision();
	/** Whether the popup bit was taken off the game's window by the hand-over (it is put back when OpenGL presents again). */
	private static boolean popupCleared;
	private static boolean failureSaid;
	/** Set once the game's window was actually deactivated, which is what lets the compositor take the monitor. */
	private static boolean showing;

	private FullScreenHandover() {}

	/**
	 * After a frame was presented through Vulkan. The first such frame of a spell of full screen hands the monitor to
	 * the compositor.
	 *
	 * @param glfwWindow the game's window
	 * @param fullScreen whether the game's window is full screen now: the game asks for it and GLFW has put the window on
	 *                   a monitor ({@link #fullScreen}), not only the game's setting, which turns a frame early
	 * @param settle     run before the monitor is handed over, to let what was handed to frame generation's presenting
	 *                   thread be presented first, so the compositor is not shown an empty Vulkan window and nothing
	 *                   presents while the window's style changes
	 */
	public static void afterPresented(long glfwWindow, boolean fullScreen, Runnable settle) {
		if (ENABLED)
			act(glfwWindow, fullScreen, true, settle);
	}

	/**
	 * Before a frame OpenGL will swap, when Vulkan has stopped presenting and the game is staying with OpenGL. A frame
	 * OpenGL swaps in passing, while Vulkan is about to present again, is not this.
	 *
	 * @param glfwWindow the game's window
	 * @param fullScreen whether the game is full screen
	 */
	public static void beforeOpenGlPresents(long glfwWindow, boolean fullScreen) {
		if (ENABLED)
			act(glfwWindow, fullScreen, false, null);
	}

	/**
	 * Whether the game's window is full screen now: the game asks for it and GLFW has put it on a monitor. The game's own
	 * setting turns as F11 is pressed, a frame before GLFW changes the window (Window.updateDisplay, after the swap), so
	 * on that alone the hand-over ran on the window still in a window and the full screen that followed was never handed
	 * over.
	 */
	public static boolean fullScreen(long glfwWindow, boolean asked) {
		return asked && glfwWindow != 0 && GLFW.glfwGetWindowMonitor(glfwWindow) != 0;
	}

	/** Whether the game's full screen is being shown by the compositor for Vulkan. */
	public static boolean composed() {
		return showing;
	}

	private static void act(long glfwWindow, boolean fullScreen, boolean vulkanPresents, Runnable settle) {
		long hwnd = glfwWindow == 0 ? 0 : GLFWNativeWin32.glfwGetWin32Window(glfwWindow);
		// (the popup style put back on a window the hand-over had composed: GLFW does so when the full-screen video mode
		// changes, glfwSetWindowMonitor again; the monitor is then handed over again)
		boolean popupBack = vulkanPresents && fullScreen && DECISION.composed() && hwnd != 0 && hasPopup(GetWindowLongPtr(hwnd, GWL_STYLE));
		switch (DECISION.frame(fullScreen, vulkanPresents, popupBack)) {
			case COMPOSE -> {
				// A failure of the hand-over must not stop presenting: the picture is already in the Vulkan window, and
				// switching away and back still shows it.
				try {
					if (settle != null)
						settle.run();
					DECISION.composed(hwnd != 0 && handOver(glfwWindow, hwnd));
				} catch (RuntimeException | LinkageError e) {
					// (the popup style put back if it was taken off before the failure: OpenGL's full screen stays as vanilla's)
					if (hwnd != 0)
						restore(hwnd);
					showing = false;
					DECISION.composed(false);
					LOGGER.warn("The full screen could not be given to the compositor ({}); if the picture stays on OpenGL's last frame, switch away and back", e.toString());
				}
			}
			case RESTORE -> {
				if (hwnd != 0)
					restore(hwnd);
				showing = false;
				DECISION.composed(false);
			}
			case NONE -> {
				if (!fullScreen) {
					// (the game left full screen, and GLFW set the window's style itself)
					popupCleared = false;
					showing = false;
				}
			}
		}
	}

	/**
	 * Deactivates the game's window, so the driver lets go of the monitor, then takes off the popup style before the
	 * window is brought back to the front.
	 *
	 * @return whether the popup style was taken off (it is put back when OpenGL presents again)
	 */
	private static boolean handOver(long glfwWindow, long hwnd) {
		// GLFW iconifies a full-screen window that loses the focus, and the game pauses for it: neither is told of this one,
		// and after it the game is told whether its window has the focus (below). The key and mouse button callbacks are left on:
		// GLFW releases held keys when its window loses the focus, and it drops a release for a key it already counts as
		// released, so keeping the game from hearing these releases would leave a key held through this pressed for good.
		// What it costs: a key held through the hand-over is released and comes back with the key's next repeat; a held
		// mouse button is released.
		boolean iconify = GLFW.glfwGetWindowAttrib(glfwWindow, GLFW.GLFW_AUTO_ICONIFY) == GLFW.GLFW_TRUE;
		GLFW.glfwSetWindowAttrib(glfwWindow, GLFW.GLFW_AUTO_ICONIFY, GLFW.GLFW_FALSE);
		GLFWWindowFocusCallback focus = GLFW.glfwSetWindowFocusCallback(glfwWindow, null);
		long cover = 0;
		try {
			cover = cover(hwnd);
			boolean released = cover != 0 && deactivate(hwnd, cover);
			if (!released && !failureSaid) {
				failureSaid = true;
				LOGGER.warn("The full screen could not be given to the compositor (the game's window stayed in front); if the picture stays on OpenGL's last frame, switch away and back");
			}
			boolean cleared = clearPopup(hwnd);
			// (left deactivated for a frame, so the driver finishes letting go before the window is brought back)
			if (released)
				waitForTheMonitor();
			showing = released && cleared;
			if (showing) {
				failureSaid = false;
				LOGGER.info("The full screen is shown by the compositor while Vulkan presents, so the monitor is not left on OpenGL's last picture");
			}
			return cleared;
		} finally {
			if (cover != 0)
				DestroyWindow(cover);
			// The game's window brought to the front again, whatever happened above: the cover may have taken the focus even
			// where the hand-over is counted as failed (the foreground window read as none mid-change).
			if (cover != 0)
				bringBack(hwnd);
			GLFW.glfwSetWindowFocusCallback(glfwWindow, focus);
			if (iconify)
				GLFW.glfwSetWindowAttrib(glfwWindow, GLFW.GLFW_AUTO_ICONIFY, GLFW.GLFW_TRUE);
			// The game is told whether its window has the focus as the window has it now. Windows may finish giving the focus
			// back while the callback was detached (the message dispatched inside bringBack, and so never heard), or after
			// it, when the foreground window reads as none mid-change: telling the game it lost the focus on that reading, as
			// this first did, left it believing so after the window had it again, and it opened its pause menu again each
			// time it was closed, until a switch away and back (the owner's report). A focus given later still reaches the
			// game through its own callback.
			if (focus != null)
				focus.invoke(glfwWindow, GLFW.glfwGetWindowAttrib(glfwWindow, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE);
		}
	}

	/**
	 * Puts the game's window in front again; when SetForegroundWindow is refused, as switching to it does
	 * (SwitchToThisWindow).
	 *
	 * @return whether it is in front
	 */
	private static boolean bringBack(long hwnd) {
		if (foregroundWindow() == hwnd)
			return true;
		foreground(hwnd);
		if (foregroundWindow() != hwnd) {
			long fn = User32.getLibrary().getFunctionAddress("SwitchToThisWindow");
			if (fn != 0)
				JNI.callPV(hwnd, 1, fn);
			GLFW.glfwPollEvents();
		}
		return foregroundWindow() == hwnd;
	}

	/**
	 * A one-pixel window over the game's corner, which can be brought in front of it. It is one pixel so nothing of it
	 * shows. It is not no-activate: a window that cannot be activated never deactivates the game's, which is the whole of
	 * the point. 0 when Windows refuses.
	 */
	private static long cover(long hwnd) {
		int x = 0, y = 0;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			RECT rect = RECT.calloc(stack);
			if (GetWindowRect(hwnd, rect)) {
				x = rect.left();
				y = rect.top();
			}
		}
		return CreateWindowEx(WS_EX_TOPMOST | WS_EX_TOOLWINDOW, "Static", "", WS_POPUP | WS_VISIBLE, x, y, 1, 1, 0, 0, 0, 0);
	}

	/** Puts {@code cover} in front, which deactivates {@code game}. Messages posted for that are dispatched. */
	private static boolean deactivate(long game, long cover) {
		allowForeground();
		foreground(cover);
		if (foregroundWindow() == game) {
			// (SetForegroundWindow is refused while a lock is held; this is the same hand-over switching away makes)
			long fn = User32.getLibrary().getFunctionAddress("SwitchToThisWindow");
			if (fn != 0)
				JNI.callPV(cover, 1, fn);
		}
		pump();
		long front = foregroundWindow();
		return front != 0 && front != game;
	}

	/**
	 * Lets this process put a window of its own in front, which a foreground lock would otherwise refuse. This process
	 * only (not ASFW_ANY, which let every process on the machine take the foreground from the game).
	 */
	private static void allowForeground() {
		long fn = User32.getLibrary().getFunctionAddress("AllowSetForegroundWindow");
		if (fn != 0)
			JNI.callPI((int) ProcessHandle.current().pid(), fn);
	}

	private static boolean foreground(long hwnd) {
		long fn = User32.getLibrary().getFunctionAddress("SetForegroundWindow");
		return fn != 0 && JNI.callPI(hwnd, fn) != 0;
	}

	private static long foregroundWindow() {
		long fn = User32.getLibrary().getFunctionAddress("GetForegroundWindow");
		return fn == 0 ? 0 : JNI.callP(fn);
	}

	/**
	 * Dispatches what Windows has sent and posted for the change of active window, through GLFW's own loop (a loop of
	 * its own here took every message of the thread, a quit request included, past GLFW). The focus callback is detached
	 * meanwhile (handOver); the game's other callbacks run as they do each frame.
	 */
	private static void pump() {
		GLFW.glfwPollEvents();
	}

	/** Leaves the game's window deactivated for one frame, and dispatches what Windows posts for that. */
	private static void waitForTheMonitor() {
		try {
			Thread.sleep(HANDOVER_MILLIS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		pump();
	}

	/** Takes {@code WS_POPUP} off the game's window, so a later swap is not shown straight to the monitor. */
	private static boolean clearPopup(long hwnd) {
		long style = styleBits(GetWindowLongPtr(hwnd, GWL_STYLE));
		if (!hasPopup(style))
			return true;
		SetWindowLongPtr(hwnd, GWL_STYLE, composedStyle(style));
		SetWindowPos(hwnd, 0, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
		boolean cleared = !hasPopup(styleBits(GetWindowLongPtr(hwnd, GWL_STYLE)));
		popupCleared |= cleared;
		return cleared;
	}

	/**
	 * Puts {@code WS_POPUP} back on the game's window, where the hand-over took it off, so OpenGL's full screen is as
	 * vanilla has it. Only that bit is put back, into the style as it is now: the other bits may have changed since
	 * (minimised by switching away, for one) and are left as they are.
	 */
	private static void restore(long hwnd) {
		if (!popupCleared)
			return;
		popupCleared = false;
		long current = styleBits(GetWindowLongPtr(hwnd, GWL_STYLE));
		if (hasPopup(current))
			return;
		SetWindowLongPtr(hwnd, GWL_STYLE, restoredStyle(current));
		SetWindowPos(hwnd, 0, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
	}

	/** The style in the low 32 bits, so a sign-extended {@code WS_POPUP} compares as the bit it is. */
	static long styleBits(long style) {
		return style & STYLE_BITS;
	}

	static boolean hasPopup(long style) {
		return (styleBits(style) & Integer.toUnsignedLong(WS_POPUP)) != 0;
	}

	static long composedStyle(long style) {
		return styleBits(style) & ~Integer.toUnsignedLong(WS_POPUP);
	}

	/** The style as it is, with {@code WS_POPUP} put back on it. */
	static long restoredStyle(long style) {
		return styleBits(style) | Integer.toUnsignedLong(WS_POPUP);
	}

	/**
	 * When to hand the monitor over and when to put the window back, from one frame to the next. The hand-over is once
	 * each spell of presenting through Vulkan in full screen, not every frame. Not thread-safe.
	 */
	static final class Decision {
		/** What to do with the game's full-screen window this frame. */
		enum Action {
			NONE,
			/** Deactivate it and take the popup style off. */
			COMPOSE,
			/** Put the popup style back. */
			RESTORE
		}

		private boolean attempted;
		private boolean composed;

		/**
		 * @param popupBack whether the popup style is back on a window the hand-over had composed (GLFW put it back when the
		 *                  full-screen video mode changed): handed over again
		 */
		Action frame(boolean fullScreen, boolean vulkanPresents, boolean popupBack) {
			if (!fullScreen) {
				// (the game left full screen and set the window's style itself)
				attempted = false;
				composed = false;
				return Action.NONE;
			}
			if (vulkanPresents && (!attempted || composed && popupBack)) {
				attempted = true;
				return Action.COMPOSE;
			}
			if (!vulkanPresents) {
				// OpenGL presents: the next spell of Vulkan presenting hands over again, whether this one's hand-over worked or
				// failed (a failure was otherwise never tried again in the same full screen, F10 off and on freezing again)
				attempted = false;
				if (composed)
					return Action.RESTORE;
			}
			return Action.NONE;
		}

		Action frame(boolean fullScreen, boolean vulkanPresents) {
			return frame(fullScreen, vulkanPresents, false);
		}

		void composed(boolean value) {
			composed = value;
		}

		boolean composed() {
			return composed;
		}
	}
}
