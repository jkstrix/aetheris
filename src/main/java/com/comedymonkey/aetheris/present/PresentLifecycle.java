package com.comedymonkey.aetheris.present;

/**
 * Whether the finished picture is presented through Vulkan, from frame to frame: started when it is wanted, stopped
 * when it no longer is, and after a failure left on OpenGL, with the reason kept, until it stops being wanted (the
 * setting is switched off, or the engine is) and is wanted again, which tries again. The same rule the engine's own
 * switch follows ({@code core.EngineController}). Plain values only, so it is tested without a graphics card.
 * Not thread-safe.
 */
public final class PresentLifecycle {
	/** What the caller is to do this frame. */
	public enum Action {
		NONE,
		/** Make the presenter. */
		START,
		/** Close the presenter: OpenGL presents again. */
		STOP
	}

	private boolean running;
	private String failure;

	/**
	 * Called once a frame, before the frame is presented.
	 *
	 * @param wanted whether presenting through Vulkan is asked for and possible: the setting is on, the engine is on, and
	 *               this is Windows
	 */
	public Action frame(boolean wanted) {
		if (!wanted) {
			failure = null;
			if (running) {
				running = false;
				return Action.STOP;
			}
			return Action.NONE;
		}
		if (running || failure != null)
			return Action.NONE;
		return Action.START;
	}

	/** The presenter was made. */
	public void started() {
		running = true;
		failure = null;
	}

	/**
	 * Making or running the presenter failed and it has been closed: OpenGL presents until presenting is no longer
	 * wanted and is wanted again.
	 */
	public void failed(String reason) {
		running = false;
		failure = reason;
	}

	/** The presenter was closed for a reason that is not a failure (the game is closing). */
	public void stopped() {
		running = false;
	}

	/** Whether Vulkan is presenting. */
	public boolean running() {
		return running;
	}

	/** Why presenting through Vulkan is not in effect although wanted, or null when nothing has failed. */
	public String failure() {
		return failure;
	}
}
