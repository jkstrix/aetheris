package com.comedymonkey.worldrender.core;

/**
 * The player's settings, as the engine reads them each frame.
 *
 * @param enabled      use the engine; false is vanilla rendering
 * @param vramBudgetMb how much video memory the engine may use, in megabytes; 0 lets the engine choose
 * @param gpuDebug     name GPU objects and passes for graphics debuggers
 */
public record EngineSettings(boolean enabled, int vramBudgetMb, boolean gpuDebug) {
	/** What applies before the player's settings have been read: vanilla rendering. */
	public static final EngineSettings OFF = new EngineSettings(false, 0, false);
}
