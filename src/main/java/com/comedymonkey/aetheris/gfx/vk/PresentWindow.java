package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.system.windows.User32.CreateWindowEx;
import static org.lwjgl.system.windows.User32.DefWindowProc;
import static org.lwjgl.system.windows.User32.DestroyWindow;
import static org.lwjgl.system.windows.User32.HTTRANSPARENT;
import static org.lwjgl.system.windows.User32.RegisterClassEx;
import static org.lwjgl.system.windows.User32.SWP_NOACTIVATE;
import static org.lwjgl.system.windows.User32.SWP_NOMOVE;
import static org.lwjgl.system.windows.User32.SWP_NOZORDER;
import static org.lwjgl.system.windows.User32.SetWindowPos;
import static org.lwjgl.system.windows.User32.UnregisterClass;
import static org.lwjgl.system.windows.User32.WM_ERASEBKGND;
import static org.lwjgl.system.windows.User32.WM_NCHITTEST;
import static org.lwjgl.system.windows.User32.WS_CHILD;
import static org.lwjgl.system.windows.User32.WS_EX_NOPARENTNOTIFY;
import static org.lwjgl.system.windows.User32.WS_VISIBLE;

import java.util.concurrent.atomic.AtomicInteger;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.WNDCLASSEX;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.system.windows.WindowProc;

/**
 * A child window laid exactly over the game window's client area, for a Vulkan swapchain to present to. Windows only.
 * <p>
 * Why a window of its own: the game's window has the game's OpenGL context on it, and Vulkan refuses a swapchain on a
 * window "already associated with a non-Vulkan graphics API surface" (the specification of vkCreateSwapchainKHR, which
 * says VK_ERROR_NATIVE_WINDOW_IN_USE_KHR must then be returned); GLFW's own documentation of glfwCreateWindowSurface
 * says the same of any window made with a client API. A child window has no pixel format and no other API on it.
 * <p>
 * It takes no input and never has the focus. To every hit test it answers "transparent", which Windows documents as
 * meaning the mouse message goes on "to underlying windows in the same thread until one of them returns a code that is
 * not HTTRANSPARENT" (WM_NCHITTEST): the game's window, made on the same thread, so the game gets every click, every
 * move and the cursor shape as if this window were not there. Nothing ever gives it the keyboard's focus: GLFW gives it
 * to its own window. It does not erase its background, so Windows paints nothing over what Vulkan presents.
 * <p>
 * Its messages are dispatched by the game's own message loop (GLFW polls on the render thread, which made this window),
 * which is also where the Vulkan specification asks calls on its swapchain to be made, since they may send it messages.
 * Its parent, made by GLFW with WS_CLIPCHILDREN (GLFW's win32_window.c), never draws over it.
 */
final class PresentWindow implements AutoCloseable {
	/** Each window has a class of its own name, so that a class can never be registered twice in one run of the game. */
	private static final AtomicInteger MADE = new AtomicInteger();

	private final long hwnd, module;
	private final String className;
	private final WindowProc procedure;
	private int width, height;
	private boolean closed;

	private PresentWindow(long hwnd, long module, String className, WindowProc procedure, int width, int height) {
		this.hwnd = hwnd;
		this.module = module;
		this.className = className;
		this.procedure = procedure;
		this.width = width;
		this.height = height;
	}

	/**
	 * Makes the window, shown, at the top left of the parent's client area and of the size given. Call on the thread that
	 * made the parent.
	 *
	 * @param parent the game window's handle
	 * @throws IllegalStateException when Windows refuses, with its error number
	 */
	static PresentWindow create(long parent, int width, int height) {
		long module = WinBase.GetModuleHandle((CharSequence) null);
		String className = "AetherisVulkanPresent" + MADE.incrementAndGet();
		WindowProc procedure = WindowProc.create((window, message, wParam, lParam) -> {
			if (message == WM_NCHITTEST)
				return HTTRANSPARENT;
			// (nothing is painted; Vulkan's picture covers the whole window)
			if (message == WM_ERASEBKGND)
				return 1;
			return DefWindowProc(window, message, wParam, lParam);
		});
		try (MemoryStack stack = MemoryStack.stackPush()) {
			WNDCLASSEX described = WNDCLASSEX.calloc(stack)
				.cbSize(WNDCLASSEX.SIZEOF)
				.lpfnWndProc(procedure)
				.hInstance(module)
				.lpszClassName(stack.UTF16(className));
			if (RegisterClassEx(described) == 0) {
				int error = WinBase.getLastError();
				procedure.free();
				throw new IllegalStateException("Windows would not register the presenting window's class (error " + error + ")");
			}
		}
		long hwnd = CreateWindowEx(WS_EX_NOPARENTNOTIFY, className, "Aetheris", WS_CHILD | WS_VISIBLE, 0, 0, Math.max(1, width), Math.max(1, height), parent, 0, module, 0);
		if (hwnd == 0) {
			int error = WinBase.getLastError();
			UnregisterClass(className, module);
			procedure.free();
			throw new IllegalStateException("Windows would not make the presenting window (error " + error + ")");
		}
		// and shown at once, its frame worked out again, rather than left for Windows to compose when it next recomposes the
		// game's window (the owner's frozen loading screen, cleared by switching away and back)
		SetWindowPos(hwnd, 0, 0, 0, 0, 0, SWP_NOMOVE | org.lwjgl.system.windows.User32.SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | org.lwjgl.system.windows.User32.SWP_SHOWWINDOW
			| org.lwjgl.system.windows.User32.SWP_FRAMECHANGED);
		return new PresentWindow(hwnd, module, className, procedure, width, height);
	}

	long hwnd() {
		return hwnd;
	}

	/**
	 * Gives the window the parent's client size, when that has changed.
	 *
	 * @throws IllegalStateException when Windows refuses
	 */
	void fit(int newWidth, int newHeight) {
		if (newWidth == width && newHeight == height)
			return;
		if (!SetWindowPos(hwnd, 0, 0, 0, Math.max(1, newWidth), Math.max(1, newHeight), SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE))
			throw new IllegalStateException("Windows would not resize the presenting window (error " + WinBase.getLastError() + ")");
		width = newWidth;
		height = newHeight;
	}

	/**
	 * Ways of asking Windows to show this window over the game's (the owner: after the engine is switched off and on, the
	 * screen keeps OpenGL's last picture, the game running underneath, until switching away and back). For finding which
	 * works, from -Daetheris.presentNudge (VulkanPresenting); names joined by commas: parentframe (the game's window's frame
	 * worked out again), childcycle (this window hidden and shown), redraw (the game's window and its children redrawn),
	 * dwmflush (waits for the compositor). Unknown names are passed over.
	 */
	void nudge(String modes, long parent) {
		for (String mode : modes.split(","))
			switch (mode.trim()) {
				case "parentframe" -> SetWindowPos(parent, 0, 0, 0, 0, 0,
					SWP_NOMOVE | org.lwjgl.system.windows.User32.SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | org.lwjgl.system.windows.User32.SWP_FRAMECHANGED);
				case "childcycle" -> {
					org.lwjgl.system.windows.User32.ShowWindow(hwnd, org.lwjgl.system.windows.User32.SW_HIDE);
					org.lwjgl.system.windows.User32.ShowWindow(hwnd, org.lwjgl.system.windows.User32.SW_SHOWNA);
				}
				case "redraw" -> {
					// RedrawWindow(parent, no rectangle, no region, RDW_INVALIDATE | RDW_ERASE | RDW_ALLCHILDREN | RDW_UPDATENOW | RDW_FRAME)
					long redraw = org.lwjgl.system.windows.User32.getLibrary().getFunctionAddress("RedrawWindow");
					if (redraw != 0)
						org.lwjgl.system.JNI.callPPPI(parent, 0L, 0L, 0x1 | 0x4 | 0x80 | 0x100 | 0x400, redraw);
				}
				case "dwmflush" -> {
					try (org.lwjgl.system.SharedLibrary dwm = org.lwjgl.system.Library.loadNative(PresentWindow.class, "org.lwjgl", "dwmapi")) {
						long flush = dwm.getFunctionAddress("DwmFlush");
						if (flush != 0)
							org.lwjgl.system.JNI.callI(flush);
					}
				}
				case "overlay" -> showOverlay(parent, false);
				case "cover" -> showOverlay(parent, true);
				case "resize" -> {
					// the game's window a pixel wider and back: OpenGL's surface changes size, which Windows cannot keep showing
					// straight to the monitor
					try (MemoryStack stack = MemoryStack.stackPush()) {
						org.lwjgl.system.windows.RECT rect = org.lwjgl.system.windows.RECT.calloc(stack);
						if (org.lwjgl.system.windows.User32.GetWindowRect(parent, rect)) {
							int w = rect.right() - rect.left(), h = rect.bottom() - rect.top();
							int flags = SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE;
							SetWindowPos(parent, 0, 0, 0, w + 1, h, flags);
							SetWindowPos(parent, 0, 0, 0, w, h, flags);
						}
					}
				}
				default -> {
				}
			}
	}

	/** A small window of no consequence laid over the game's for a moment (overlay), or 0. */
	private long overlay;

	/**
	 * Lays a small window over the game window's corner, on top of everything and taking no input or focus, until
	 * {@link #hideOverlay}. Switching away and back, which the owner found brings the presenting window to the screen, does
	 * the same: a window over the game's makes Windows compose the screen again, where it had been showing the game
	 * window's last OpenGL picture straight to the monitor (the screen captured through the compositor showed the new
	 * picture all along).
	 */
	private void showOverlay(long parent, boolean whole) {
		if (overlay != 0)
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			org.lwjgl.system.windows.POINT corner = org.lwjgl.system.windows.POINT.calloc(stack);
			org.lwjgl.system.windows.User32.ClientToScreen(parent, corner);
			// whole: over all of the game window's client area, as the switcher of switching away and back covers the screen,
			// and all but wholly see-through (1 of 255) so that nothing of it shows; else a small square in the corner
			int extra = whole ? org.lwjgl.system.windows.User32.WS_EX_LAYERED : 0;
			overlay = CreateWindowEx(org.lwjgl.system.windows.User32.WS_EX_TOPMOST | org.lwjgl.system.windows.User32.WS_EX_TOOLWINDOW
				| org.lwjgl.system.windows.User32.WS_EX_NOACTIVATE | org.lwjgl.system.windows.User32.WS_EX_TRANSPARENT | extra, className, "",
				org.lwjgl.system.windows.User32.WS_POPUP, corner.x(), corner.y(), whole ? Math.max(1, width) : 16, whole ? Math.max(1, height) : 16, 0, 0, module, 0);
			if (overlay == 0)
				return;
			if (whole)
				org.lwjgl.system.windows.User32.SetLayeredWindowAttributes(overlay, 0, (byte) 1, org.lwjgl.system.windows.User32.LWA_ALPHA);
			org.lwjgl.system.windows.User32.ShowWindow(overlay, org.lwjgl.system.windows.User32.SW_SHOWNOACTIVATE);
		}
	}

	/** Takes away the window {@link #showOverlay} laid over the game's, if there is one. */
	void hideOverlay() {
		if (overlay == 0)
			return;
		org.lwjgl.system.windows.User32.DestroyWindow(overlay);
		overlay = 0;
	}

	/** Destroys the window: the game's own window shows again where it was. */
	@Override
	public void close() {
		if (closed)
			return;
		hideOverlay();
		closed = true;
		DestroyWindow(hwnd);
		UnregisterClass(className, module);
		procedure.free();
	}
}
