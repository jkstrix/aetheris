package com.comedymonkey.aetheris.gfx.vk;

/**
 * Exclusive full screen held by the presenter's swapchain while the game is full screen, decided on plain values
 * (VK_EXT_full_screen_exclusive, application-controlled): when to acquire it, when to let go of it, when to try again,
 * and whether Vulkan presents this frame or OpenGL does.
 * <p>
 * Why: the game's full screen is OpenGL's exclusive full screen, and while it is, Windows shows the game window's own
 * picture straight to the monitor. With NVIDIA's present method at Auto, the Vulkan window over it never took the
 * screen over, so the monitor kept OpenGL's last picture, frozen, until switching away and back. A swapchain made
 * application-controlled takes the screen over when it acquires exclusive full screen.
 * <p>
 * The safety net: while the swapchain is application-controlled and does not hold exclusive full screen (refused, lost
 * to another window, let go of when the game's window lost the focus), Vulkan presents nothing and OpenGL swaps as the
 * game always does, so the picture on the screen is always the live one. It is tried for again at once when the window
 * gets the focus back, and otherwise after a second, then two, four and at most eight seconds while it keeps failing,
 * so that a driver that grants it and takes it away again does not switch the screen's mode every second.
 * <p>
 * While the swapchain is not application-controlled (the game in a window, the switch off, or the surface not offering
 * it), none of this applies and Vulkan presents as before. Nothing here calls Vulkan, so it is tested without a
 * graphics card. Not thread-safe: the render thread's alone.
 */
final class ExclusiveMode {
	/** How long after the first failure it is tried again. */
	static final long FIRST_RETRY_NANOS = 1_000_000_000L;
	/** The longest wait between tries while it keeps failing. */
	static final long LONGEST_RETRY_NANOS = 8_000_000_000L;

	/** What to do with exclusive full screen now. */
	enum Step {
		NONE,
		/** Ask Vulkan for it (vkAcquireFullScreenExclusiveModeEXT). */
		ACQUIRE,
		/** Let go of it (vkReleaseFullScreenExclusiveModeEXT). */
		RELEASE
	}

	/** Whether the swapchain there is was made application-controlled. */
	private boolean controlled;
	private boolean held;
	/** Whether the game's window has the focus and is not minimised, as last told. */
	private boolean focused = true;
	/** Whether it is to be tried at the next chance, without waiting for {@link #retryAt}. */
	private boolean due;
	private long retryAt;
	private long interval = FIRST_RETRY_NANOS;
	/** The Vulkan result of the last refusal said in the log since it was last held or the focus came back; 0 for none. */
	private int refusalSaid;
	private long refusals;
	/**
	 * Whether a swapchain could not be made application-controlled at all (the driver refused it as the swapchain was made:
	 * the owner's NVIDIA card, Vulkan error -3, the presenting window being a child of the game's, which Windows does not
	 * let hold exclusive full screen). From then on it is not asked for again, and OpenGL presents while the game is full
	 * screen: the swapchain is made without it ({@link #madeFullScreenWithout}).
	 */
	private boolean unmakeable;

	/**
	 * Called every frame, minimised or not, before anything else is done with the swapchain.
	 *
	 * @param fullScreen whether the game is full screen
	 * @param focused    whether the game's window has the focus and is not minimised
	 * @return {@link Step#RELEASE} when it is held and must be let go of now: the game has left full screen (let go of
	 *         before the swapchain is made again to refuse it), or the window has lost the focus
	 */
	Step screen(boolean fullScreen, boolean focused) {
		if (focused && !this.focused) {
			// (the window has the focus back, after switching away and back: tried at once, and patiently again after)
			due = true;
			interval = FIRST_RETRY_NANOS;
			refusalSaid = 0;
		}
		this.focused = focused;
		if (held && (!fullScreen || !focused))
			return Step.RELEASE;
		return Step.NONE;
	}

	/**
	 * Before a frame is handed over, once the swapchain is made for it.
	 *
	 * @return {@link Step#ACQUIRE} when it is to be asked for now
	 */
	Step beforeFrame(long now) {
		if (!controlled || held || !focused || unmakeable)
			return Step.NONE;
		return due || now - retryAt >= 0 ? Step.ACQUIRE : Step.NONE;
	}

	/**
	 * A swapchain was made. A hold passes from the swapchain retired to the one made in its place, which Vulkan does by
	 * itself (vkCreateSwapchainKHR); it is let go of first whenever the new one is not application-controlled.
	 *
	 * @param applicationControlled whether it was made application-controlled
	 */
	void made(boolean applicationControlled) {
		controlled = applicationControlled;
		if (!applicationControlled)
			held = false;
		else if (!held)
			due = true;
	}

	/** Making a swapchain application-controlled was refused: see {@link #unmakeable}. */
	void unmakeable() {
		unmakeable = true;
		held = false;
		due = false;
	}

	/** Whether making a swapchain application-controlled was refused. */
	boolean isUnmakeable() {
		return unmakeable;
	}

	/**
	 * A swapchain was made without exclusive full screen while the game is full screen and it cannot be had: OpenGL
	 * presents while this lasts ({@link #vulkanPresents} false), and nothing is asked for.
	 */
	void madeFullScreenWithout() {
		controlled = true;
		held = false;
		due = false;
	}

	/** There is no swapchain any more (making one failed, or the presenter is closing): nothing is held. */
	void gone() {
		controlled = false;
		held = false;
	}

	/** Vulkan granted it. */
	void acquired() {
		held = true;
		due = false;
		refusalSaid = 0;
	}

	/**
	 * Vulkan refused it: OpenGL presents, and it is tried again later.
	 *
	 * @param result Vulkan's result
	 * @return whether to say so in the log: not when the same refusal was said already since it was last held or the
	 *         focus came back
	 */
	boolean refused(int result, long now) {
		held = false;
		waitToRetry(now);
		refusals++;
		if (result == refusalSaid)
			return false;
		refusalSaid = result;
		return true;
	}

	/**
	 * Vulkan said it was lost (VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT): OpenGL presents, and it is tried again
	 * later.
	 *
	 * @return whether it had been held (several presents on their way may each say so: said once)
	 */
	boolean lost(long now) {
		if (!held)
			return false;
		held = false;
		waitToRetry(now);
		return true;
	}

	/** It was let go of; tried for again when the focus comes back or the swapchain is made again. */
	void released() {
		held = false;
		due = false;
	}

	private void waitToRetry(long now) {
		due = false;
		retryAt = now + interval;
		interval = Math.min(interval * 2, LONGEST_RETRY_NANOS);
	}

	/** Whether Vulkan presents this frame: always while the swapchain is not application-controlled, else only while held. */
	boolean vulkanPresents() {
		return !controlled || held;
	}

	boolean controlled() {
		return controlled;
	}

	boolean held() {
		return held;
	}

	/** How many times it was refused. */
	long refusals() {
		return refusals;
	}
}
